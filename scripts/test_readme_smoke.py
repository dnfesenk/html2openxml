from io import BytesIO, StringIO
import os
from pathlib import Path
import subprocess
import tempfile
import unittest
from unittest.mock import patch
import xml.etree.ElementTree as ET
import zipfile

from readme_smoke import (build_paths, check_bytecode, check_docx, check_installation,
                          check_java, fenced_blocks, release_version, runtime_jars, usage_source)


CHANGELOG = """## 2.11.0 — Unreleased
## [v2.10.0] — 2026-02-01
## 2.9.0 — 2026-01-01
"""
README = """## Installation
```xml
<dependency>
  <groupId> example </groupId>
  <artifactId>lib</artifactId>
  <version>2.10.0</version>
</dependency>
```
~~~Groovy {title="Gradle"}
repositories { mavenCentral() }
dependencies {
    implementation 'example:lib:2.10.0'
}
~~~
```kotlin
repositories { mavenCentral() }
dependencies {
    implementation("example:lib:2.10.0")
}
```
## Usage
"""


class InstallationTest(unittest.TestCase):
    def check(self, readme=README, version="2.10.0", changelog=CHANGELOG):
        check_installation(readme, changelog, "example", "lib", version)

    def test_highest_dated_release_and_next_snapshot(self):
        self.check()
        self.check(version="2.11.0-SNAPSHOT")

    def test_reject_invalid_versions(self):
        for version in ("2.10.0-SNAPSHOT", "2.9.0-SNAPSHOT", "2.11.0", "2.11.0-RC1", "2.11"):
            with self.subTest(version=version), self.assertRaisesRegex(RuntimeError, "Snapshot|Expected POM"):
                self.check(version=version)

    def test_unreleased_is_not_a_release(self):
        with self.assertRaisesRegex(RuntimeError, "dated release"):
            self.check(changelog="## 2.10.0 — Unreleased")
        with self.assertRaisesRegex(RuntimeError, "Unexpected Maven version"):
            self.check(README.replace("2.10.0", "2.11.0"), "2.11.0-SNAPSHOT")

    def test_malformed_or_modified_dependency(self):
        for extra in ("<scope>test</scope>", "<optional>true</optional>", "<broken>", "<version/>"):
            with self.subTest(extra=extra), self.assertRaisesRegex(RuntimeError, "Maven"):
                self.check(README.replace("</dependency>", extra + "</dependency>"))

    def test_xml_attributes(self):
        for name in ("dependency", "version"):
            with self.assertRaisesRegex(RuntimeError, "attributes"):
                self.check(README.replace(f"<{name}>", f'<{name} extra="yes">'))

    def test_extra_gradle_coordinates_and_missing_repository(self):
        for config in ("api", "compileOnly", "runtimeOnly", "testImplementation"):
            with self.subTest(config=config), self.assertRaisesRegex(RuntimeError, "Maven Central"):
                self.check(README.replace("dependencies {", f"dependencies {{\n{config}('example:lib:1')", 1))
        with self.assertRaisesRegex(RuntimeError, "Maven Central"):
            self.check(README.replace("mavenCentral()", "mavenLocal()"))

    def test_extra_fences(self):
        for info in ("", "sh", "kts", "gradle"):
            with self.subTest(info=info), self.assertRaisesRegex(RuntimeError, "Expected exactly one"):
                self.check(README.replace("## Usage", f"  ~~~{info}\nexample:lib:1\n  ~~~"))

    def test_headings_inside_fences(self):
        text = "~~~sh\n## Usage\n~~~\n## Usage  \n  ```JAVA {title=test}\n## text\n  ```"
        self.assertEqual([("java", "## text\n")], fenced_blocks(text, "Usage"))

    def test_hidden_headings_and_inline_backticks(self):
        hidden = "<!--\n## Usage\n-->\n```code``` text\n"
        self.assertEqual([("java", "ok\n")], fenced_blocks(
            hidden + "## Usage\n```\tjava\nok\n```\t", "Usage"))
        future = "## 9.0.0 — 2030-01-01"
        self.check(changelog=f"<!--\n{future}\n-->\n~~~\n{future}\n~~~\n{CHANGELOG}")

    def test_missing_or_unclosed_example(self):
        with self.assertRaisesRegex(RuntimeError, "section not found"):
            fenced_blocks("<!--\n## Usage\n-->", "Usage")
        with self.assertRaisesRegex(RuntimeError, "Unclosed code fence"):
            fenced_blocks("## Usage\n```java\n", "Usage")

    def test_invalid_changelog_date(self):
        with self.assertRaisesRegex(RuntimeError, "Invalid changelog date"):
            self.check(changelog=CHANGELOG.replace("2026-02-01", "2026-13-01"))

    def test_ambiguous_release_headings(self):
        for title in ("2.11.0 – 2026-04-01", "[2.11.0](url) — 2026-04-01"):
            with self.subTest(title=title), self.assertRaisesRegex(RuntimeError, "Invalid changelog heading"):
                self.check(changelog=CHANGELOG + "## " + title)

    def test_gradle_declaration_drift(self):
        for replacement in ('implementation("example:lib:2.9.0")', 'api("example:lib:2.10.0")'):
            with self.subTest(replacement=replacement), self.assertRaisesRegex(RuntimeError, "kotlin"):
                self.check(README.replace('implementation("example:lib:2.10.0")', replacement))

    def test_gradle_structure(self):
        for original, replacement in (
            ("dependencies {", "other {"),
            ("repositories { mavenCentral() }", "/* repositories { mavenCentral() } */"),
            ("repositories {", "repositories { mavenLocal() }\nrepositories {"),
        ):
            with self.subTest(replacement=replacement), self.assertRaisesRegex(RuntimeError, "groovy"):
                self.check(README.replace(original, replacement, 1))

    def test_stray_xml_text(self):
        for tag in ("<dependency>", "</version>"):
            with self.subTest(tag=tag), self.assertRaisesRegex(RuntimeError, "Unexpected text"):
                self.check(README.replace(tag, tag + "oops"))


def archive(entries):
    stream = BytesIO()
    with zipfile.ZipFile(stream, "w") as output:
        for name, data in entries.items():
            output.writestr(name, data)
    return stream


class ArtifactTest(unittest.TestCase):
    def test_class_headers(self):
        header = bytes.fromhex("cafebabe00000037")
        check_bytecode(archive({"A.class": header, "module-info.class": b"",
                                "META-INF/versions/17/A.class": b""}), require_classes=True)
        with self.assertRaisesRegex(RuntimeError, "Invalid class header"):
            check_bytecode(archive({"A.class": header[:6]}))
        with self.assertRaisesRegex(RuntimeError, "major=61"):
            check_bytecode(archive({"B.class": header[:7] + b"="}))

    def test_docx_content(self):
        def document(body):
            xml = ('<w:document xmlns:w="http://schemas.openxmlformats.org/wordprocessingml/2006/main">'
                   f'<w:body>{body}</w:body></w:document>')
            return archive({"word/document.xml": xml})

        paragraph = "<w:p><w:r><w:t>Hello, world!</w:t></w:r></w:p>"
        check_docx(document(paragraph))
        with self.assertRaisesRegex(RuntimeError, "single top-level"):
            check_docx(document(paragraph * 2))
        with self.assertRaisesRegex(RuntimeError, "Unexpected DOCX text"):
            check_docx(document("<w:p/>"))
        for extra in ("<w:tbl/>", "<w:sdt/>", f"<w:tbl>{paragraph}</w:tbl>"):
            with self.subTest(extra=extra), self.assertRaisesRegex(RuntimeError, "single top-level"):
                check_docx(document(paragraph + extra))
        check_docx(document(paragraph + "<w:sectPr/>"))
        with self.assertRaisesRegex(RuntimeError, "single top-level"):
            check_docx(document(f"<w:p>{paragraph}</w:p>"))

    def test_missing_docx(self):
        with self.assertRaisesRegex(RuntimeError, "did not create"):
            check_docx(Path(__file__) / "output.docx")

    def test_java_11_overrides_and_module_descriptors(self):
        with self.assertRaisesRegex(RuntimeError, "No base classes"):
            check_bytecode(archive({"module-info.class": b"", "other/module-info.class": b""}), True)
        for version in (9, 10, 11):
            with self.subTest(version=version), self.assertRaisesRegex(RuntimeError, "major=61"):
                check_bytecode(archive({f"META-INF/versions/{version}/B.class":
                                        bytes.fromhex("cafebabe0000003d")}))

    def test_build_paths(self):
        root = Path("repo")
        pom = ET.fromstring("<project><build><directory>out</directory><finalName>x</finalName></build></project>")
        self.assertEqual((root / "out/x.jar", root / "out/runtime-classpath.txt"),
                         build_paths(root, pom, "lib", "1"))
        pom.find("build/directory").text = "${project.basedir}/out"
        with self.assertRaisesRegex(RuntimeError, "literal Maven"):
            build_paths(root, pom, "lib", "1")


class RuntimeJarsTest(unittest.TestCase):
    def setUp(self):
        work = tempfile.TemporaryDirectory()
        self.addCleanup(work.cleanup)
        root = Path(work.name).resolve()
        self.jar = root / "library.jar"
        self.jar.write_bytes(archive({"A.class": bytes.fromhex("cafebabe00000037")}).getvalue())
        self.dependency = root / "dependency.jar"
        self.classpath = root / "runtime-classpath.txt"
        self.classpath.write_text(str(self.dependency), encoding="utf-8")

    def test_reject_java_17_dependency(self):
        self.dependency.write_bytes(archive({"B.class": bytes.fromhex("cafebabe0000003d")}).getvalue())
        with self.assertRaisesRegex(RuntimeError, r"dependency\.jar: B\.class .*major=61"):
            runtime_jars(self.jar, self.classpath)

    def test_ignore_blank_and_trailing_entries(self):
        self.dependency.write_bytes(archive({}).getvalue())
        root = self.dependency.parent
        path = root / ".." / root.name / self.dependency.name
        entries = ["", " \t", f" {path} \t", ""]
        self.classpath.write_text(os.pathsep.join(entries), encoding="utf-8")
        self.assertEqual([self.jar, self.dependency], runtime_jars(self.jar, self.classpath))

    def test_missing_classpath(self):
        self.classpath.unlink()
        with self.assertRaisesRegex(RuntimeError, r"Generate the runtime classpath at .*runtime-classpath\.txt"):
            runtime_jars(self.jar, self.classpath)

    def test_empty_library(self):
        self.jar.write_bytes(archive({}).getvalue())
        with self.assertRaisesRegex(RuntimeError, r"No base classes in .*library\.jar"):
            runtime_jars(self.jar, self.classpath)

    def test_missing_dependency(self):
        with self.assertRaisesRegex(RuntimeError, r"Missing JAR: .*dependency\.jar"):
            runtime_jars(self.jar, self.classpath)

    def test_directory_dependency(self):
        self.dependency.mkdir()
        with self.assertRaisesRegex(RuntimeError, r"Not a JAR file: .*dependency\.jar"):
            runtime_jars(self.jar, self.classpath)

    def test_corrupt_dependency(self):
        self.dependency.write_bytes(b"not a zip")
        with self.assertRaisesRegex(RuntimeError, r"Invalid JAR: .*dependency\.jar"):
            runtime_jars(self.jar, self.classpath)


class ReleaseTest(unittest.TestCase):
    def test_maintenance_branch(self):
        log = "## 3.0.0 — 2025-01-01\n## 2.3.1 — 2025-02-01\n## 2.3.0 — 2024-12-01"
        for version in ("2.3.1", "2.3.2-SNAPSHOT"):
            self.assertEqual("2.3.1", release_version(log, version))
        with self.assertRaisesRegex(RuntimeError, "Expected POM"):
            release_version(log, "2.3.0")

    def test_invalid_release_headings(self):
        for label in ("Version 3.0.0", "V3.0.0", "Release 3.0.0", "03.0.0"):
            with self.subTest(label=label), self.assertRaisesRegex(RuntimeError, "heading|Leading zero"):
                release_version(f"## {label} — 2025-01-01\n" + CHANGELOG, "2.10.0")
        for version in ("2.9.0", "2.10.1"):
            with self.subTest(version=version), self.assertRaisesRegex(RuntimeError, "descending"):
                release_version(CHANGELOG + f"## {version} — 2025-01-01", "2.10.0")
        with self.assertRaisesRegex(RuntimeError, "Future"):
            release_version("## 3.0.0 — 9999-12-31", "3.0.0")


class UsageTest(unittest.TestCase):
    def test_comments_and_closing_hashes(self):
        readme = "Literal `<!--`\n<!--\n## Hidden\n-->## Usage ##\n```java\npublic class Main {}\n```"
        self.assertEqual("public class Main {}\n", usage_source(readme))
        with self.assertRaisesRegex(RuntimeError, "Unclosed HTML"):
            fenced_blocks("<!--\n## Usage", "Usage")

    def test_invalid_entry_point(self):
        for source in ("package p;\npublic class Main {}", "public class Example {}"):
            with self.subTest(source=source), self.assertRaisesRegex(RuntimeError, "default package"):
                usage_source(f"## Usage\n```java\n{source}\n```")
        with self.assertRaisesRegex(RuntimeError, "Java example not found"):
            usage_source("## Usage")


class JavaVersionTest(unittest.TestCase):
    def setUp(self):
        stdout = patch("sys.stdout", new_callable=StringIO)
        stdout.start()
        self.addCleanup(stdout.stop)

    @patch("readme_smoke.subprocess.run")
    def test_unset_or_blank_expected_java_warns(self, run):
        for tool, banner, detected in (
            ("java", 'openjdk version "17.0.12"', "17"),
            ("javac", "javac 11.0.24", "11"),
            ("java", "unknown", "unrecognized"),
        ):
            run.return_value.stdout = banner
            for env in ({}, {"EXPECTED_JAVA": "  "}):
                with self.subTest(env=env, banner=banner), patch.dict(os.environ, env, clear=True):
                    with patch("sys.stderr", new_callable=StringIO) as warnings:
                        self.assertFalse(check_java(tool))
                    self.assertIn("EXPECTED_JAVA unset or blank", warnings.getvalue())
                    self.assertIn(f"Version not verified for {tool} (detected: {detected})", warnings.getvalue())

    @patch.dict("os.environ", EXPECTED_JAVA=" 11\t")
    @patch("readme_smoke.subprocess.run")
    def test_strip_expected_java(self, run):
        run.return_value.stdout = 'openjdk version "11.0.24"'
        with patch("sys.stderr", new_callable=StringIO) as warnings:
            self.assertTrue(check_java("java"))
        self.assertEqual("", warnings.getvalue())

    @patch.dict("os.environ", EXPECTED_JAVA="11.0.24")
    @patch("readme_smoke.subprocess.run")
    def test_expected_java_must_be_a_major_version(self, run):
        run.return_value.stdout = 'openjdk version "11.0.24"'
        with self.assertRaisesRegex(RuntimeError, r"EXPECTED_JAVA must be a major version.*11\.0\.24"):
            check_java("java")

    @patch("readme_smoke.subprocess.run")
    def test_legacy_java(self, run):
        for tool, banner in (("java", 'java version "1.8.0_411"'), ("javac", "javac 1.8.0_411")):
            run.return_value.stdout = banner
            for env in ({}, {"EXPECTED_JAVA": "11"}):
                with self.subTest(tool=tool, env=env), patch.dict(os.environ, env, clear=True):
                    with self.assertRaisesRegex(RuntimeError, rf"Legacy Java 1\.8 detected for {tool}\. Java 11"):
                        check_java(tool)

    @patch.dict("os.environ", clear=True)
    @patch("readme_smoke.subprocess.run")
    def test_java_9_and_10_are_too_old(self, run):
        for tool, banner, version in (("java", 'openjdk version "9"', 9), ("javac", "javac 10.0.2", 10)):
            run.return_value.stdout = banner
            with self.subTest(tool=tool), self.assertRaisesRegex(RuntimeError, f"Java {version}.*{tool}.*Java 11"):
                check_java(tool)

    @patch.dict("os.environ", EXPECTED_JAVA="11")
    @patch("readme_smoke.subprocess.run")
    def test_runtime_and_compiler(self, run):
        for tool, banner in (("java", 'openjdk version "11.0.24"'), ("javac", "javac 11.0.24")):
            run.return_value.stdout = banner
            check_java(tool)
            run.assert_called_with([tool, "-version"], check=True, timeout=30, text=True,
                                   stdout=subprocess.PIPE, stderr=subprocess.STDOUT)
            for bad, detected in ((banner.replace("11", "17"), "17"), ("unknown", "unrecognized")):
                run.return_value.stdout = bad
                with self.assertRaisesRegex(RuntimeError, f"Expected Java 11 for {tool}, detected {detected}"):
                    check_java(tool)
