import unittest

from readme_smoke import check_installation, fenced_blocks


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
            with self.subTest(version=version), self.assertRaises(RuntimeError):
                self.check(version=version)

    def test_unreleased_is_not_a_release(self):
        with self.assertRaisesRegex(RuntimeError, "dated release"):
            self.check(changelog="## 2.10.0 — Unreleased")
        with self.assertRaises(RuntimeError):
            self.check(README.replace("2.10.0", "2.11.0"), "2.11.0-SNAPSHOT")

    def test_malformed_or_modified_dependency(self):
        for extra in ("<scope>test</scope>", "<optional>true</optional>", "<broken>", "<version/>"):
            with self.subTest(extra=extra), self.assertRaisesRegex(RuntimeError, "Maven"):
                self.check(README.replace("</dependency>", extra + "</dependency>"))

    def test_extra_gradle_coordinates_and_missing_repository(self):
        for config in ("api", "compileOnly", "runtimeOnly", "testImplementation"):
            with self.subTest(config=config), self.assertRaises(RuntimeError):
                self.check(README.replace("dependencies {", f"dependencies {{\n{config}('example:lib:1')", 1))
        with self.assertRaisesRegex(RuntimeError, "Maven Central"):
            self.check(README.replace("mavenCentral()", "mavenLocal()"))

    def test_extra_fences(self):
        for info in ("", "sh", "kts", "gradle"):
            with self.subTest(info=info), self.assertRaises(RuntimeError):
                self.check(README.replace("## Usage", f"  ~~~{info}\nexample:lib:1\n  ~~~"))

    def test_headings_inside_fences(self):
        text = "~~~sh\n## Usage\n~~~\n## Usage  \n  ```JAVA {title=test}\n## text\n  ```"
        self.assertEqual([("java", "## text\n")], fenced_blocks(text, "Usage"))
