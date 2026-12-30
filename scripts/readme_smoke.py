#!/usr/bin/env python3
"""Verify installation coordinates, Java 11 bytecode, the Usage example and DOCX output."""

import argparse
import os
import shutil
from datetime import datetime, timezone
from pathlib import Path
import re
import subprocess
import sys
import tempfile
import xml.etree.ElementTree as ET
import zipfile
import zlib


W = "{http://schemas.openxmlformats.org/wordprocessingml/2006/main}"
CONTENT_TYPES = "{http://schemas.openxmlformats.org/package/2006/content-types}"
RELATIONSHIPS = "{http://schemas.openxmlformats.org/package/2006/relationships}"
MAIN_TYPE = "application/vnd.openxmlformats-officedocument.wordprocessingml.document.main+xml"
OFFICE_DOCUMENT = "http://schemas.openxmlformats.org/officeDocument/2006/relationships/officeDocument"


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

        # Only block comments may span lines. Inline code can contain literal <!--.
        while comment or line.lstrip().startswith("<!--"):
            if not comment:
                line = line.lstrip()[4:]
            _, end, line = line.partition("-->")
            comment = not end
            if comment:
                break
        if comment:
            continue
        opening = re.match(r"^ {0,3}(`{3,}|~{3,})(.*)", line)
        if opening and not (opening[1][0] == "`" and "`" in opening[2]):
            fence, info = opening.groups()
            words = info.partition("{")[0].lower().split()
            language = words[0] if words else ""
            lines = []
            continue
        heading = re.match(r"^ {0,3}(##?)\s+(.+)", line.rstrip())
        if heading:
            yield "heading", heading[1], re.sub(r"\s+#+$", "", heading[2])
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


def release_version(changelog, version, tag_date=None):
    pattern = (r"(?:\[v?(\d+\.\d+\.\d+)\]|v?(\d+\.\d+\.\d+))"
               r" +[—-] +(Unreleased|\d{4}-\d{2}-\d{2})")
    releases = []
    previous = None
    today = datetime.now(timezone.utc).date()
    for kind, level, title in markdown_blocks(changelog):
        if kind != "heading" or level != "##":
            continue
        match = re.fullmatch(pattern, title)
        standalone = title in ("Unreleased", "[Unreleased]")
        if releases and (standalone or (match and match[3] == "Unreleased")):
            raise RuntimeError("Unreleased headings must come before all dated releases")
        if standalone:
            continue
        if not match:
            raise RuntimeError(f"Invalid changelog heading: {title}")
        linked, plain, date = match.groups()
        label = linked or plain
        number = tuple(map(int, label.split(".")))
        if label != ".".join(map(str, number)):
            raise RuntimeError(f"Leading zero in changelog version {label}")
        if previous is not None and number >= previous:
            raise RuntimeError(f"Expected unique descending changelog versions at {label}")
        previous = number
        if date == "Unreleased":
            continue
        try:
            tagged = datetime.strptime(date, "%Y-%m-%d").date()
        except ValueError as error:
            raise RuntimeError(f"Invalid changelog date {date}") from error
        if tagged > today:
            raise RuntimeError(f"Future changelog date {date}")
        if label == version and tag_date is not None and date != tag_date:
            raise RuntimeError(f"Changelog date {date} for {version} must match UTC tag date {tag_date}")
        releases.append(number)
    if not releases:
        raise RuntimeError("CHANGELOG.md needs a dated release heading")

    pom = re.fullmatch(r"((?:0|[1-9]\d*)(?:\.(?:0|[1-9]\d*)){2})(-SNAPSHOT)?", version)
    if not pom:
        raise RuntimeError(f"Expected POM version X.Y.Z or X.Y.Z-SNAPSHOT, got {version}")
    current = tuple(map(int, pom[1].split(".")))
    # A maintenance branch can contain changelog entries from newer release lines.
    latest = next((v for v in releases if v[:2] == current[:2]), releases[0])
    if latest[0] > current[0]:
        # Only an older major can start a new minor below the latest dated release.
        latest = next((v for v in releases if v[0] == current[0] and v < current), latest)
    release = ".".join(map(str, latest))
    if pom[2]:
        if current <= latest:
            raise RuntimeError(f"Snapshot {version} must follow dated release {release}")
    elif current != latest:
        raise RuntimeError(f"Expected POM version {version} to match a dated release")
    return release


def check_installation(readme, changelog, group, artifact, version, release_tag=None, tag_date=None):
    if bool(release_tag) != bool(tag_date):
        raise RuntimeError("Set RELEASE_TAG and RELEASE_TAG_DATE together or leave both unset")
    if release_tag and version.endswith("-SNAPSHOT"):
        raise RuntimeError(f"Release tag {release_tag!r} cannot target snapshot {version}. "
                           "Set the POM to a release version first.")
    if release_tag and release_tag != f"v{version}":
        raise RuntimeError(f"Release tag {release_tag!r} must be 'v' followed by the POM version ({version})")
    release = release_version(changelog, version, tag_date or None)
    if release_tag and version != release:
        raise RuntimeError(f"Release tag {release_tag!r} must match dated changelog release {release}")

    examples = fenced_blocks(readme, "Installation")
    if sorted(lang for lang, _ in examples) != ["groovy", "kotlin", "xml"]:
        raise RuntimeError("Expected exactly one xml, groovy and kotlin installation example")
    examples = dict(examples)
    dependency = examples["xml"].strip()
    # Check the literal snippet before the XML parser expands references.
    if "<!DOCTYPE" in dependency or "&" in dependency:
        raise RuntimeError("Maven dependency must not use a DOCTYPE or entity references")
    try:
        xml = ET.fromstring(dependency)
    except ET.ParseError as error:
        raise RuntimeError(f"Invalid README Maven dependency XML: {error}") from error
    expected = {"groupId": group, "artifactId": artifact, "version": release}
    if xml.tag != "dependency" or sorted(child.tag for child in xml) != sorted(expected):
        raise RuntimeError("Expected only groupId, artifactId and version in Maven dependency")
    if xml.attrib or any(child.attrib for child in xml):
        raise RuntimeError("Unexpected Maven dependency attributes")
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
    """The library must contain base classes and pass checks on its module descriptor."""
    count = 0
    with zipfile.ZipFile(jar) as archive:
        for name in archive.namelist():
            descriptor = name.rsplit("/", 1)[-1] == "module-info.class"
            if not name.endswith(".class") or (descriptor and not require_classes):
                continue
            override = re.match(r"META-INF/versions/(\d+)/", name)
            if override and int(override[1]) > 11:
                continue
            with archive.open(name) as entry:
                header = entry.read(8)
            if len(header) != 8 or header[:4] != b"\xca\xfe\xba\xbe":
                raise RuntimeError(f"Invalid class header in {jar}: {name}")
            major = int.from_bytes(header[6:], "big")
            if major > 55:
                raise RuntimeError(f"{jar}: {name} requires newer Java (major={major})")
            if not override and not descriptor:
                count += 1
    if require_classes and not count:
        raise RuntimeError(f"No base classes in {jar}")


def runtime_jars(jar, classpath_file):
    if not classpath_file.is_file():
        raise RuntimeError(f"Generate the runtime classpath at {classpath_file}")
    entries = classpath_file.read_text(encoding="utf-8").split(os.pathsep)
    jars = [jar]
    jars.extend(Path(item.strip()).resolve() for item in entries if item.strip())
    for path in jars:
        if not path.is_file():
            if path.exists():
                raise RuntimeError(f"Not a JAR file: {path}")
            raise RuntimeError(f"Missing JAR: {path}")
        try:
            check_bytecode(path, require_classes=path == jar)
        except (zipfile.BadZipFile, zlib.error, NotImplementedError) as error:
            raise RuntimeError(f"Invalid JAR: {path} ({error})") from error
    return jars


def docx_part(archive, name, root_tag):
    try:
        root = ET.fromstring(archive.read(name))
    except (KeyError, ET.ParseError) as error:
        raise RuntimeError(f"Cannot read DOCX part {name}: {error}") from error
    if root.tag != root_tag:
        raise RuntimeError(f"Unexpected root element in DOCX part {name}: {root.tag}")
    return root


def check_docx_package(archive):
    types = docx_part(archive, "[Content_Types].xml", CONTENT_TYPES + "Types")
    overrides = [node.get("ContentType") for node in types.findall(CONTENT_TYPES + "Override")
                 if node.get("PartName") == "/word/document.xml"]
    if overrides != [MAIN_TYPE]:
        raise RuntimeError("Expected one DOCX main document content type for /word/document.xml")

    rels = docx_part(archive, "_rels/.rels", RELATIONSHIPS + "Relationships")
    main = [rel for rel in rels.findall(RELATIONSHIPS + "Relationship") if rel.get("Type") == OFFICE_DOCUMENT]
    if (len(main) != 1 or not main[0].get("Id", "").strip()
            or main[0].get("TargetMode", "Internal") != "Internal"
            or main[0].get("Target") not in ("word/document.xml", "/word/document.xml")):
        raise RuntimeError("Expected one internal officeDocument relationship to word/document.xml")


def check_docx(path):
    if isinstance(path, Path) and not path.is_file():
        raise RuntimeError(f"README example did not create {path}")
    with zipfile.ZipFile(path) as archive:
        check_docx_package(archive)
        document = docx_part(archive, "word/document.xml", W + "document")
    if [node.tag for node in document] != [W + "body"]:
        raise RuntimeError("Unexpected DOCX structure: expected one document body")
    body = document[0]
    tags = [node.tag for node in body]
    if tags not in ([W + "p"], [W + "p", W + "sectPr"]):
        raise RuntimeError("Expected a single top-level DOCX paragraph and optional section properties")
    if len(list(document.iter(W + "p"))) != 1:
        raise RuntimeError("Expected a single top-level DOCX paragraph")

    # The plain README paragraph may split its text across runs and text nodes.
    paragraph = body[0]
    allowed_child = {W + "p": W + "r", W + "r": W + "t", W + "t": None}
    for node in paragraph.iter():
        for child in node:
            if child.tag != allowed_child[node.tag]:
                raise RuntimeError(f"Unexpected DOCX paragraph content: {child.tag}")
    text_nodes = set(paragraph.iter(W + "t"))
    for node in document.iter():
        if (node not in text_nodes and (node.text or "").strip()) or (node.tail or "").strip():
            raise RuntimeError("Unexpected DOCX text outside the paragraph's w:t elements")
    text = "".join(node.text or "" for node in paragraph.iter(W + "t"))
    if text != "Hello, world!":
        raise RuntimeError(f"Unexpected DOCX text: {text!r}")


def expected_java():
    expected = os.environ.get("EXPECTED_JAVA", "").strip()
    if expected and (not re.fullmatch(r"[1-9][0-9]*", expected) or int(expected) < 11):
        raise RuntimeError(f"EXPECTED_JAVA must be a major version of 11 or later, got {expected!r}")
    return expected


def check_java(tool, expected):
    try:
        result = subprocess.run([tool, "-version"], check=True, timeout=30, text=True,
                                stdout=subprocess.PIPE, stderr=subprocess.STDOUT)
    except OSError as error:
        raise RuntimeError(f"Cannot run {tool}: {error}. "
                           "A full JDK is required. Check JAVA_HOME and PATH.") from error
    except subprocess.TimeoutExpired as error:
        raise RuntimeError(f"{tool} -version timed out after {error.timeout} seconds. "
                           "Check your JDK.") from error
    except subprocess.CalledProcessError as error:
        output = (error.stdout or "").strip()
        raise RuntimeError(f"{tool} -version failed (exit {error.returncode}): {output}") from error
    print(result.stdout.strip(), flush=True)
    match = re.search(r'(?:version "|javac )(1\.\d+|\d+)', result.stdout)
    detected = match[1] if match else "unrecognized"
    if match and int(detected.partition(".")[0]) < 11:
        prefix = "Legacy " if detected.startswith("1.") else ""
        raise RuntimeError(f"{prefix}Java {detected} detected for {tool}. Java 11 or later is required")
    if expected and detected != expected:
        raise RuntimeError(f"Expected Java {expected} for {tool}, detected {detected}")
    if not expected:
        print(f"WARNING: EXPECTED_JAVA unset or blank. Version not verified for {tool} "
              f"(detected: {detected})", file=sys.stderr)


def usage_source(readme):
    examples = [code for lang, code in fenced_blocks(readme, "Usage") if lang == "java"]
    if not examples:
        raise RuntimeError("README Usage Java example not found")

    if re.search(r"(?m)^\s*package\s+", examples[0]) or not re.search(
            r"(?m)^\s*public\s+class\s+Main\b", examples[0]):
        raise RuntimeError("Usage must define public class Main in the default package")

    return examples[0]


def build_directory(root, pom):
    build = pom.findtext("{*}build/{*}directory", "target").strip()
    if "${" in build:
        raise RuntimeError("Use a literal Maven build directory for the smoke check")
    if not build or "\n" in build or "\r" in build:
        raise RuntimeError("Expected a nonempty, single-line Maven build directory")
    return root / build


def main(show_build_directory=False):
    root = Path(__file__).resolve().parent.parent
    pom = ET.parse(root / "pom.xml").getroot()
    build = build_directory(root, pom)
    if show_build_directory:
        print(build)
        return
    diagnostic = build / "failed-readme-output.docx"
    diagnostic.unlink(missing_ok=True)

    expected = expected_java()
    coordinates = []
    for key in ("groupId", "artifactId", "version"):
        value = pom.findtext(f"{{*}}{key}", "").strip()
        if not value:
            raise RuntimeError(f"Expected an explicit project {key} in pom.xml")
        coordinates.append(value)
    group, artifact, version = coordinates
    name = pom.findtext("{*}build/{*}finalName", f"{artifact}-{version}").strip()
    if "${" in name:
        raise RuntimeError("Use a literal Maven finalName for the smoke check")

    readme = (root / "README.md").read_text(encoding="utf-8")
    example = usage_source(readme)
    changelog = (root / "CHANGELOG.md").read_text(encoding="utf-8")
    check_installation(readme, changelog, group, artifact, version,
                       release_tag=os.environ.get("RELEASE_TAG"), tag_date=os.environ.get("RELEASE_TAG_DATE"))

    jars = runtime_jars(build / f"{name}.jar", build / "runtime-classpath.txt")

    java_home = os.environ.get("JAVA_HOME")
    java = str(Path(java_home) / "bin" / "java") if java_home else "java"
    javac = str(Path(java_home) / "bin" / "javac") if java_home else "javac"
    classpath = os.pathsep.join(map(str, jars))
    check_java(java, expected)
    check_java(javac, expected)
    with tempfile.TemporaryDirectory(prefix="html2openxml-readme-") as work:
        work_dir = Path(work)
        source = work_dir / "Main.java"
        source.write_text(example, encoding="utf-8")
        subprocess.run([javac, "--release", "11", "-encoding", "UTF-8", "-cp", classpath,
                        "-d", work, str(source)], check=True, timeout=300)
        subprocess.run([java, "-Djava.awt.headless=true", "-cp", os.pathsep.join((work, classpath)),
                        "Main"], cwd=work, check=True, timeout=300)
        output = work_dir / "output.docx"
        try:
            check_docx(output)
        except Exception:
            if output.is_file():
                shutil.copyfile(output, diagnostic)
            raise
    note = "" if expected else " (Java version unchecked)"
    print("PASS: installation coordinates and changelog, bytecode <= 55, "
          f"Java 11 compilation and DOCX content{note}")


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--build-directory", action="store_true", help="Print the Maven build directory and exit")
    main(show_build_directory=parser.parse_args().build_directory)
