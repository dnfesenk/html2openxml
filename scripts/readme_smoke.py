#!/usr/bin/env python3
"""Compile the actual README Usage example for Java 11 and execute the packaged library."""

import os
from pathlib import Path
import re
import struct
import subprocess
import tempfile
import xml.etree.ElementTree as ET
import zipfile


def section(readme, heading):
    pattern = rf"^## {re.escape(heading)}[ \t]*\n(.*?)(?=^## |\Z)"
    match = re.search(pattern, readme, re.MULTILINE | re.DOTALL)
    if not match:
        raise RuntimeError(f"README {heading} section not found")
    return match.group(1)


def blocks(content, language):
    pattern = rf"^```{language}[ \t]*\n(.*?)^```[ \t]*$"
    return re.findall(pattern, content, re.MULTILINE | re.DOTALL)


def check_installation(readme, changelog, group, artifact, version):
    installation = section(readme, "Installation")
    releases = re.findall(r"^## (\d+\.\d+\.\d+)(?=\s|$)", changelog, re.MULTILINE)
    if not releases:
        raise RuntimeError("CHANGELOG.md needs a stable release heading")
    # Development builds keep pointing readers at the latest stable release.
    if re.fullmatch(r"\d+\.\d+\.\d+", version) and version != releases[0]:
        raise RuntimeError(f"Expected latest CHANGELOG.md release to be {version}")
    expected = (group, artifact, releases[0])
    dependencies = blocks(installation, "xml")
    if len(dependencies) != 1:
        raise RuntimeError("Expected one Maven dependency block under Installation")
    xml = ET.fromstring(dependencies[0])
    if xml.tag != "dependency" or xml.findall(".//dependency"):
        raise RuntimeError("Expected a single Maven dependency")
    for key, value in zip(("groupId", "artifactId", "version"), expected):
        if [node.text for node in xml.findall(key)] != [value]:
            raise RuntimeError(f"Expected Maven {key} {value} in README")

    coordinate = ":".join(expected)
    for language, expected_line in (
        ("groovy", f"implementation '{coordinate}'"),
        ("kotlin", f'implementation("{coordinate}")'),
    ):
        declarations = [
            line.strip()
            for block in blocks(installation, language)
            for line in block.splitlines()
            if line.strip().startswith("implementation")
        ]
        if declarations != [expected_line]:
            raise RuntimeError(f"Expected one {language} declaration: {expected_line}")


def main():
    root = Path(__file__).resolve().parent.parent
    readme = (root / "README.md").read_text(encoding="utf-8")
    examples = blocks(section(readme, "Usage"), "java")
    if not examples:
        raise RuntimeError("README Usage Java example not found")

    pom = ET.parse(root / "pom.xml").getroot()
    coordinates = []
    for key in ("groupId", "artifactId", "version"):
        value = pom.findtext(f"{{http://maven.apache.org/POM/4.0.0}}{key}", "").strip()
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
        paragraphs = document.findall(".//w:p", word_ns)
        if len(paragraphs) != 1:
            raise RuntimeError(f"Expected one DOCX paragraph, found {len(paragraphs)}")
        text = "".join(node.text or "" for node in document.findall(".//w:t", word_ns))
        if text != "Hello, world!":
            raise RuntimeError(f"Unexpected DOCX text: {text!r}")
    print("PASS: library bytecode <= 55; README compiles with --release 11 and produces a readable DOCX")


if __name__ == "__main__":
    main()
