#!/usr/bin/env python3
"""Verify installation coordinates, Java 11 bytecode, the Usage example and DOCX output."""

import os
from datetime import datetime
from pathlib import Path
import re
import subprocess
import tempfile
import xml.etree.ElementTree as ET
import zipfile


def markdown_blocks(text):
    """Yield visible headings and fenced examples, preserving comments inside code."""
    fence = None
    comment = False
    for line in text.splitlines():
        if fence:
            closing = line.strip()
            if closing.startswith(fence) and not closing.strip(fence[0]) and not line.startswith("    "):
                yield "code", language, "\n".join(lines) + "\n"
                fence = None
            else:
                lines.append(line)
            continue

        if comment:
            comment = "-->" not in line
            continue
        opening = re.match(r"^ {0,3}(`{3,}|~{3,})(.*)", line)
        if opening and not (opening[1][0] == "`" and "`" in opening[2]):
            fence, info = opening.groups()
            words = info.partition("{")[0].lower().split()
            language = words[0] if words else ""
            lines = []
            continue
        line = re.sub(r"<!--.*?-->", "", line)
        if "<!--" in line:
            comment = True
            line = line.partition("<!--")[0]
        heading = re.match(r"^ {0,3}(##?)\s+(.+)", line.rstrip())
        if heading:
            yield "heading", heading[1], heading[2]
    if fence:
        raise RuntimeError("Unclosed code fence")
    if comment:
        raise RuntimeError("Unclosed HTML comment")


def fenced_blocks(readme, heading):
    active = False
    result = []
    for kind, label, content in markdown_blocks(readme):
        if kind == "heading":
            if active:
                break
            active = label == "##" and content == heading
        elif active:
            result.append((label, content))
    if not active:
        raise RuntimeError(f"README {heading} section not found")
    return result


def release_version(changelog, version):
    pattern = (r"(?:\[v?(\d+\.\d+\.\d+)\]|v?(\d+\.\d+\.\d+))"
               r" +[—-] +(Unreleased|\d{4}-\d{2}-\d{2})")
    releases = []
    for kind, level, title in markdown_blocks(changelog):
        if kind != "heading" or level != "##" or not re.match(r"\[?v?\d", title):
            continue
        match = re.fullmatch(pattern, title)
        if not match:
            raise RuntimeError(f"Invalid changelog heading: {title}")
        linked, plain, date = match.groups()
        if date == "Unreleased":
            continue
        try:
            datetime.strptime(date, "%Y-%m-%d")
        except ValueError as error:
            raise RuntimeError(f"Invalid changelog date {date}") from error
        releases.append(linked or plain)
    if not releases:
        raise RuntimeError("CHANGELOG.md needs a dated release heading")

    def numbers(value):
        return tuple(map(int, value.split(".")))

    latest = max(releases, key=numbers)
    snapshot = re.fullmatch(r"(\d+\.\d+\.\d+)-SNAPSHOT", version)
    if snapshot:
        if numbers(snapshot[1]) <= numbers(latest):
            raise RuntimeError(f"Snapshot {version} must be newer than {latest}")
    elif version != latest:
        raise RuntimeError(f"Expected POM version {version} to match dated release {latest}")
    return latest


def check_installation(readme, changelog, group, artifact, version):
    examples = fenced_blocks(readme, "Installation")
    if sorted(lang for lang, _ in examples) != ["groovy", "kotlin", "xml"]:
        raise RuntimeError("Expected exactly one xml, groovy and kotlin installation example")
    examples = dict(examples)
    release = release_version(changelog, version)
    try:
        xml = ET.fromstring(examples["xml"].strip())
    except ET.ParseError as error:
        raise RuntimeError(f"Invalid README Maven dependency XML: {error}") from error
    expected = {"groupId": group, "artifactId": artifact, "version": release}
    if xml.tag != "dependency" or sorted(child.tag for child in xml) != sorted(expected):
        raise RuntimeError("Expected only groupId, artifactId and version in Maven dependency")
    if (xml.text or "").strip() or any((node.tail or "").strip() for node in xml):
        raise RuntimeError("Unexpected text in Maven dependency")
    for child in xml:
        if len(child) or (child.text or "").strip() != expected[child.tag]:
            raise RuntimeError(f"Unexpected Maven {child.tag} in README")

    coordinate = f"{group}:{artifact}:{release}"
    for language, declaration in (
        ("groovy", f"implementation '{coordinate}'"),
        ("kotlin", f'implementation("{coordinate}")'),
    ):
        # These are complete snippets with only two blocks, not arbitrary build files.
        block = re.sub(r"/\*.*?\*/|//[^\n]*", "", examples[language], flags=re.DOTALL)
        pattern = (r"\s*repositories\s*\{\s*mavenCentral\(\)\s*\}\s*"
                   r"dependencies\s*\{\s*" + re.escape(declaration) + r"\s*\}\s*")
        if not re.fullmatch(pattern, block):
            raise RuntimeError(f"Expected only Maven Central and {declaration} in {language}")


def check_bytecode(jar, require_classes=False):
    count = 0
    with zipfile.ZipFile(jar) as archive:
        for name in archive.namelist():
            if (not name.endswith(".class") or name.startswith("META-INF/versions/")
                    or name == "module-info.class"):
                continue
            with archive.open(name) as entry:
                header = entry.read(8)
            if len(header) != 8 or header[:4] != b"\xca\xfe\xba\xbe":
                raise RuntimeError(f"Invalid class header in {jar}: {name}")
            major = int.from_bytes(header[6:], "big")
            if major > 55:
                raise RuntimeError(f"{jar}: {name} requires newer Java (major={major})")
            count += 1
    if require_classes and not count:
        raise RuntimeError(f"No base classes in {jar}")


def check_docx(path):
    with zipfile.ZipFile(path) as archive:
        document = ET.fromstring(archive.read("word/document.xml"))
    ns = {"w": "http://schemas.openxmlformats.org/wordprocessingml/2006/main"}
    paragraphs = document.findall("w:body/w:p", ns)
    if len(paragraphs) != 1 or len(document.findall(".//w:p", ns)) != 1:
        raise RuntimeError("Expected a single top-level DOCX paragraph")
    text = "".join(node.text or "" for node in paragraphs[0].findall(".//w:t", ns))
    if text != "Hello, world!":
        raise RuntimeError(f"Unexpected DOCX text: {text!r}")


def check_java(tool):
    result = subprocess.run([tool, "-version"], check=True, timeout=30, text=True,
                            stdout=subprocess.PIPE, stderr=subprocess.STDOUT)
    print(result.stdout.strip())
    expected = os.environ.get("EXPECTED_JAVA")
    match = re.search(r'(?:version "|javac )(\d+)', result.stdout)
    if expected and (not match or match[1] != expected):
        raise RuntimeError(f"Expected Java {expected} for {tool}")


def main():
    root = Path(__file__).resolve().parent.parent
    readme = (root / "README.md").read_text(encoding="utf-8")
    examples = [code for lang, code in fenced_blocks(readme, "Usage") if lang == "java"]
    if not examples:
        raise RuntimeError("README Usage Java example not found")

    if re.search(r"(?m)^\s*package\s+", examples[0]) or not re.search(
            r"(?m)^\s*public\s+class\s+Main\b", examples[0]):
        raise RuntimeError("Usage must define public class Main in the default package")

    pom = ET.parse(root / "pom.xml").getroot()
    coordinates = []
    for key in ("groupId", "artifactId", "version"):
        value = pom.findtext(f"{{*}}{key}", "").strip()
        if not value:
            raise RuntimeError(f"Expected an explicit project {key} in pom.xml")
        coordinates.append(value)
    group, artifact, version = coordinates
    changelog = (root / "CHANGELOG.md").read_text(encoding="utf-8")
    check_installation(readme, changelog, group, artifact, version)

    build = pom.findtext("{*}build/{*}directory", "target")
    name = pom.findtext("{*}build/{*}finalName", f"{artifact}-{version}")
    jar = root / build / f"{name}.jar"
    classpath_file = root / "target" / "runtime-classpath.txt"
    if not classpath_file.is_file():
        raise RuntimeError(f"Generate the runtime classpath at {classpath_file}")
    entries = classpath_file.read_text(encoding="utf-8").strip().split(os.pathsep)
    dependencies = [Path(item).resolve() for item in entries if item.strip()]
    if not dependencies:
        raise RuntimeError(f"Empty runtime classpath in {classpath_file}")
    for path in [jar, *dependencies]:
        if not path.is_file():
            raise RuntimeError(f"Missing JAR: {path}")
        check_bytecode(path, require_classes=path == jar)

    java_home = os.environ.get("JAVA_HOME")
    java = str(Path(java_home) / "bin" / "java") if java_home else "java"
    javac = str(Path(java_home) / "bin" / "javac") if java_home else "javac"
    classpath = os.pathsep.join(map(str, [jar, *dependencies]))
    check_java(java)
    check_java(javac)
    with tempfile.TemporaryDirectory(prefix="html2openxml-readme-") as work:
        work_dir = Path(work)
        source = work_dir / "Main.java"
        source.write_text(examples[0], encoding="utf-8")
        subprocess.run([javac, "--release", "11", "-encoding", "UTF-8", "-cp", classpath,
                        "-d", work, str(source)], check=True, timeout=300)
        subprocess.run([java, "-Djava.awt.headless=true", "-cp", os.pathsep.join((work, classpath)),
                        "Main"], cwd=work, check=True, timeout=300)
        check_docx(work_dir / "output.docx")
    print("PASS: installation coordinates and changelog, bytecode <= 55, Java 11 compilation and DOCX content")


if __name__ == "__main__":
    main()
