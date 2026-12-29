from io import BytesIO
from pathlib import Path
import subprocess
from tempfile import TemporaryDirectory
import unittest
from unittest.mock import patch
import xml.etree.ElementTree as ET
import zipfile

from readme_smoke import (build_paths, check_bytecode, check_docx, check_installation,
                          check_java, fenced_blocks, main, release_version, usage_source)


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
    def check(self, readme=README, version="2.10.0", changelog=CHANGELOG, release_tag=None, tag_date=None):
        check_installation(readme, changelog, "example", "lib", version, release_tag, tag_date)

    def test_highest_dated_release_and_next_snapshot(self):
        self.check()
        self.check(version="2.11.0-SNAPSHOT")

    def test_empty_tag_and_date_are_treated_as_unset(self):
        self.check(release_tag="", tag_date="")

    def test_release_tag_matches_exact_release_version(self):
        self.check(release_tag="v2.10.0", tag_date="2026-02-01")
        for tag in ("v2.9.0", "2.10.0", "v2.010.0", "v2.10.0-rc1"):
            with self.subTest(tag=tag), self.assertRaisesRegex(RuntimeError, "Release tag"):
                self.check(release_tag=tag, tag_date="2026-02-01")

    def test_tag_and_date_must_be_supplied_together(self):
        for tag, date in (("v2.10.0", None), ("v2.10.0", ""), (None, "2026-02-01"), ("", "2026-02-01")):
            for version in ("2.10.0", "2.11.0-SNAPSHOT"):
                with self.subTest(tag=tag, date=date, version=version):
                    with self.assertRaisesRegex(RuntimeError, "RELEASE_TAG and RELEASE_TAG_DATE"):
                        self.check(version=version, release_tag=tag, tag_date=date)

    def test_wrong_tag_reported_before_wrong_date(self):
        with self.assertRaisesRegex(RuntimeError, "Release tag"):
            self.check(release_tag="v2.9.0", tag_date="2026-01-01")

    def test_main_checks_release_tag_and_date_from_environment(self):
        with TemporaryDirectory() as directory:
            root = Path(directory)
            (root / "README.md").write_text(README + "```java\npublic class Main {}\n```", encoding="utf-8")
            (root / "CHANGELOG.md").write_text(CHANGELOG, encoding="utf-8")
            (root / "pom.xml").write_text("<project><groupId>example</groupId><artifactId>lib</artifactId>"
                                          "<version>2.10.0</version></project>", encoding="utf-8")
            with patch("readme_smoke.__file__", root / "scripts" / "readme_smoke.py"):
                for tag, date, error in (("v2.9.0", "2026-02-01", "Release tag"),
                                         ("v2.10.0", "2026-01-31", "UTC tag date")):
                    with self.subTest(tag=tag), patch.dict("os.environ", RELEASE_TAG=tag, RELEASE_TAG_DATE=date):
                        self.assertRaisesRegex(RuntimeError, error, main)

    def test_snapshot_cannot_be_tagged(self):
        self.check(version="2.11.0-SNAPSHOT", release_tag="")
        for tag in ("v2.10.0", "v2.11.0", "v2.11.0-SNAPSHOT"):
            with self.subTest(tag=tag), self.assertRaisesRegex(RuntimeError, "Set the POM to a release version"):
                self.check(version="2.11.0-SNAPSHOT", release_tag=tag, tag_date="2026-02-01")

    def test_release_tag_requires_dated_heading(self):
        with self.assertRaisesRegex(RuntimeError, "dated release"):
            self.check(README.replace("2.10.0", "2.11.0"), version="2.11.0",
                       release_tag="v2.11.0", tag_date="2026-03-01")

    def test_release_tag_requires_all_three_dependencies(self):
        for prefix, error in (("<version>", "Maven version"),
                              ("'example:lib:", "groovy"),
                              ('"example:lib:', "kotlin")):
            with self.subTest(prefix=prefix), self.assertRaisesRegex(RuntimeError, error):
                stale = README.replace(f"{prefix}2.10.0", f"{prefix}2.9.0")
                self.check(stale, release_tag="v2.10.0", tag_date="2026-02-01")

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


class ReleaseTest(unittest.TestCase):
    def test_tag_date_is_for_the_selected_release_only(self):
        self.assertEqual("2.9.0", release_version(CHANGELOG, "2.9.0", "2026-01-01"))
        for date in ("2025-12-31", "2026-01-02"):
            with self.subTest(date=date), self.assertRaisesRegex(RuntimeError, "UTC tag date"):
                release_version(CHANGELOG, "2.9.0", date)

    def test_missing_major_cannot_fall_back_to_an_older_major(self):
        log = "## 3.0.0 — 2025-04-01\n## 1.5.0 — 2025-01-01"
        with self.assertRaisesRegex(RuntimeError, r"must follow dated release 3\.0\.0"):
            release_version(log, "2.0.0-SNAPSHOT")

    def test_new_minor_on_current_major_must_follow_latest_release(self):
        log = "## 2.5.0 — 2025-04-01\n## 2.3.1 — 2025-01-01"
        with self.assertRaisesRegex(RuntimeError, r"must follow dated release 2\.5\.0"):
            release_version(log, "2.4.0-SNAPSHOT")

    def test_new_minor_on_older_major(self):
        log = ("## 3.0.0 — 2025-04-01\n## 2.5.0 — 2025-03-01\n"
               "## 2.3.1 — 2025-02-01\n## 2.3.0 — 2025-01-01")
        self.assertEqual("2.3.1", release_version(log, "2.4.0-SNAPSHOT"))
        self.assertEqual("3.0.0", release_version(log, "4.0.0-SNAPSHOT"))
        with self.assertRaisesRegex(RuntimeError, "must follow"):
            release_version(log, "2.3.1-SNAPSHOT")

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
    @patch.dict("os.environ", EXPECTED_JAVA="11")
    @patch("readme_smoke.subprocess.run")
    def test_runtime_and_compiler(self, run):
        for tool, banner in (("java", 'openjdk version "11.0.24"'), ("javac", "javac 11.0.24")):
            run.return_value.stdout = banner
            check_java(tool)
            run.assert_called_with([tool, "-version"], check=True, timeout=30, text=True,
                                   stdout=subprocess.PIPE, stderr=subprocess.STDOUT)
            for bad in (banner.replace("11", "17"), "unknown"):
                run.return_value.stdout = bad
                with self.assertRaisesRegex(RuntimeError, f"Expected Java 11 for {tool}"):
                    check_java(tool)
