#!/usr/bin/env python3
"""Verify installation coordinates, Java 11 bytecode, the Usage example and DOCX output."""

import os
from datetime import datetime
from pathlib import Path
import re
import struct
import subprocess
import tempfile
import xml.etree.ElementTree as ET
import zipfile


def fenced_blocks(readme, heading):
    """Read fenced examples under a level-two heading, ignoring headings in code."""
    active = False
    fence = None
    result = []
    for line in readme.splitlines():
        if fence:
            closing = line.rstrip().lstrip(" ")
            if closing.startswith(fence) and not closing.strip(fence[0]) and not line.startswith("    "):
                if active:
                    result.append((language, "\n".join(lines) + "\n"))
                fence = None
            else:
                lines.append(line)
            continue

        opening = re.match(r"^ {0,3}(`{3,}|~{3,})(.*)", line)
        if opening:
            fence, info = opening.groups()
            language = info.partition("{")[0].lower().split()
            language = language[0] if language else ""
            lines = []
        elif re.match(r"^##?\s", line):
            if active:
                break
            active = line.rstrip() == f"## {heading}"
    if fence:
        raise RuntimeError(f"Unclosed code fence while reading README {heading}")
    if not active:
        raise RuntimeError(f"README {heading} section not found")
    return result


def release_version(changelog, version):
    pattern = r"^## (?:\[v?(\d+\.\d+\.\d+)\]|v?(\d+\.\d+\.\d+)) +[—-] +(\d{4}-\d{2}-\d{2})[ \t]*$"
    releases = []
    for linked, plain, date in re.findall(pattern, changelog, re.MULTILINE):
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
    for child in xml:
        if len(child) or (child.text or "").strip() != expected[child.tag]:
            raise RuntimeError(f"Unexpected Maven {child.tag} in README")

    coordinate = f"{group}:{artifact}:{release}"
    for language, declaration in (
        ("groovy", f"implementation '{coordinate}'"),
        ("kotlin", f'implementation("{coordinate}")'),
    ):
        block = examples[language]
        if not re.search(r"(?m)^\s*repositories\s*\{\s*mavenCentral\(\)\s*}", block):
            raise RuntimeError(f"Missing Maven Central repository in {language} example")
        lines = [line.strip() for line in block.splitlines() if line.strip().startswith("implementation")]
        if block.count(f"{group}:{artifact}:") != 1 or lines != [declaration]:
            raise RuntimeError(f"Expected one {language} declaration: {declaration}")


def main():
    root = Path(__file__).resolve().parent.parent
    readme = (root / "README.md").read_text(encoding="utf-8")
    examples = [code for lang, code in fenced_blocks(readme, "Usage") if lang == "java"]
    if not examples:
        raise RuntimeError("README Usage Java example not found")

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

    jar = root / "target" / f"{artifact}-{version}.jar"
    classpath_file = root / "target" / "runtime-classpath.txt"
    if not jar.is_file() or not classpath_file.is_file():
        raise RuntimeError("Build the JAR and target/runtime-classpath.txt before running this check")

    # Check every library class, not just the classes reached by the example.
    with zipfile.ZipFile(jar) as archive:
        classes = [name for name in archive.namelist() if name.endswith(".class")]
        if not classes:
            raise RuntimeError("Packaged library contains no classes")
        for name in classes:
            header = archive.read(name)[:8]
            magic, _, major = struct.unpack(">IHH", header)
            if magic != 0xCAFEBABE or major > 55:
                raise RuntimeError(f"{name} is not Java 11 compatible (major={major})")

    java_home = os.environ.get("JAVA_HOME")
    java = str(Path(java_home) / "bin" / "java") if java_home else "java"
    javac = str(Path(java_home) / "bin" / "javac") if java_home else "javac"
    classpath = os.pathsep.join((str(jar), classpath_file.read_text(encoding="utf-8").strip()))
    subprocess.run([java, "-version"], check=True)
    with tempfile.TemporaryDirectory(prefix="html2openxml-readme-") as work:
        work_dir = Path(work)
        source = work_dir / "Main.java"
        source.write_text(examples[0], encoding="utf-8")
        subprocess.run([javac, "--release", "11", "-encoding", "UTF-8", "-cp", classpath,
                        "-d", work, str(source)], check=True)
        subprocess.run([java, "-Djava.awt.headless=true", "-cp", os.pathsep.join((work, classpath)),
                        "Main"], cwd=work, check=True)
        # A caught Docx4JException can leave the process exit code at zero.
        with zipfile.ZipFile(work_dir / "output.docx") as archive:
            document = ET.fromstring(archive.read("word/document.xml"))
        word_ns = {"w": "http://schemas.openxmlformats.org/wordprocessingml/2006/main"}
        # Usage promises one editable paragraph, including no extra blank paragraphs.
        paragraphs = document.findall("w:body/w:p", word_ns)
        if len(paragraphs) != 1 or len(document.findall(".//w:p", word_ns)) != 1:
            raise RuntimeError("Expected a single top-level DOCX paragraph")
        text = "".join(node.text or "" for node in document.findall(".//w:t", word_ns))
        if text != "Hello, world!":
            raise RuntimeError(f"Unexpected DOCX text: {text!r}")
    print("PASS: installation coordinates and changelog, bytecode <= 55, Java 11 compilation and DOCX content")


if __name__ == "__main__":
    main()
