from io import BytesIO
import unittest
import zipfile

from readme_smoke import check_bytecode, check_docx, check_installation, fenced_blocks


CHANGELOG = """## 2.11.0 — Unreleased
## 2.9.0 — 2026-01-01
## [v2.10.0] — 2026-02-01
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
