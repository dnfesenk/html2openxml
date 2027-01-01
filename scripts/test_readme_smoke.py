from contextlib import contextmanager
from io import BytesIO, StringIO
import os
from pathlib import Path
import shutil
import subprocess
import sys
import tempfile
import unittest
from unittest.mock import patch
import xml.etree.ElementTree as ET
import zipfile
import zlib

from readme_smoke import (build_directory, check_bytecode, check_contract_classpath, check_docx, check_fragment_docx,
                          check_installation, check_java, expected_java, fenced_blocks, fragment_source, main,
                          release_version, run_contract, runtime_jars, usage_source)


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


@contextmanager
def smoke_project(build="", contract_jar="target/lib-2.10.0.jar"):
    with tempfile.TemporaryDirectory() as directory:
        root = Path(directory).resolve()
        (root / "README.md").write_text(
            README + "```java\npublic class Main {}\n```\n"
            "## Inserting HTML fragments\n```java\nvar example = 1;\n```\n", encoding="utf-8")
        (root / "CHANGELOG.md").write_text(CHANGELOG, encoding="utf-8")
        contract = root / "examples/contract"
        contract.mkdir(parents=True)
        (contract / "README.md").write_text(
            '## Build and run\n\n```sh\n'
            f'classpath="target/contract:{contract_jar}:$(cat target/runtime-classpath.txt)"\n```\n',
            encoding="utf-8")
        (root / "pom.xml").write_text(
            "<project><groupId>example</groupId><artifactId>lib</artifactId>"
            f"<version>2.10.0</version>{build}</project>", encoding="utf-8")
        with patch("readme_smoke.__file__", root / "scripts" / "readme_smoke.py"):
            yield root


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
        with smoke_project():
            for tag, date, error in (("v2.9.0", "2026-02-01", "Release tag"),
                                     ("v2.10.0", "2026-01-31", "UTC tag date")):
                env = {"RELEASE_TAG": tag, "RELEASE_TAG_DATE": date}
                with self.subTest(tag=tag), patch.dict(os.environ, env, clear=True):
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

    def test_maven_doctype(self):
        for doctype in ("<!DOCTYPE dependency>", '<!DOCTYPE dependency [<!ENTITY id "lib">]>'):
            with self.subTest(doctype=doctype), self.assertRaisesRegex(RuntimeError, "DOCTYPE"):
                self.check(README.replace("<dependency>", doctype + "\n<dependency>"))

    def test_maven_xml_declaration_and_processing_instructions(self):
        for instruction in ('<?xml version="1.0"?>', '<?example value?>'):
            with self.subTest(instruction=instruction), self.assertRaisesRegex(RuntimeError, "XML declaration"):
                self.check(README.replace("<dependency>", instruction + "\n<dependency>"))

    def test_maven_entity_references(self):
        for reference in ("&#108;ib", "&#x6c;ib", "&id;"):
            with self.subTest(reference=reference), self.assertRaisesRegex(RuntimeError, "entity"):
                self.check(README.replace(">lib<", f">{reference}<"))

    def test_maven_comments_do_not_trigger_literal_checks(self):
        comment = "<!-- JDK 11 & later\n<?xml version=\"1.0\"?> and <!DOCTYPE dependency> -->"
        readme = README.replace("<dependency>", comment + "\n<dependency>")
        readme = readme.replace("<version>", "<!-- &id; --><version>")
        self.check(readme)
        with self.assertRaisesRegex(RuntimeError, "entity"):
            self.check(readme.replace(">lib<", ">&#108;ib<"))
        with self.assertRaisesRegex(RuntimeError, "Invalid README Maven dependency XML"):
            self.check(README.replace("<version>", "<!-- invalid -- comment --><version>"))

    def test_maven_rejects_non_xml_whitespace(self):
        for char in ("\u00a0", "\u2028", "\u2029", "\u0085", "\f"):
            for tag in ("<dependency>", "<groupId>", "</artifactId>", "<version>", "</dependency>"):
                with self.subTest(char=char, tag=tag), self.assertRaisesRegex(RuntimeError, "Maven"):
                    self.check(README.replace(tag, char + tag))

    def test_readme_line_endings(self):
        for end in ("\r\n", "\r", "\n"):
            with self.subTest(end=end):
                self.check(README.replace("\n", end))

    def test_gradle_rejects_nonbreaking_space_indentation(self):
        for language, start in (("groovy", "implementation '"), ("kotlin", "implementation(")):
            with self.subTest(language=language), self.assertRaisesRegex(RuntimeError, language):
                self.check(README.replace(start, "\u00a0" + start))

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

    def test_readme_subheadings_and_rules_do_not_end_usage(self):
        for text in ("### Example", "#### Example\n---", "Notes\n\n---", "- Item\n---",
                     "----\n----", "* * *", "> Quote\n---", "    Code\n---",
                     "- a\n\n  more\n---", '<p align="center">Title</p>\n---', "<br>\n---",
                     "[ref]: https://example.org\n---", "[^1]: Note\n---", "###\n---", "-\n---",
                     "+\n---", "*\n---", "1.\n---", "2)\n---", "</p>\n---",
                     '<?xml version="1.0"?>\n---', "<!DOCTYPE html>\n---"):
            with self.subTest(text=text):
                readme = f"## Usage\n{text}\n\n```java\nexample\n```"
                self.assertEqual([("java", "example\n")], fenced_blocks(readme, "Usage"))

    def test_level_one_headings_end_but_do_not_start_sections(self):
        readme = ("# Usage\n```java\ntitle\n```\n"
                  "## Usage\n```java\nok\n```\n"
                  "# Next\n```java\nother\n```")
        self.assertEqual([("java", "ok\n")], fenced_blocks(readme, "Usage"))

    def test_setext_headings_before_and_inside_sections(self):
        for text, line in (("Usage\n---", 1), ("Installation\n===", 1), ("## Usage\nExample\n  ---", 2)):
            with self.subTest(text=text), self.assertRaisesRegex(
                    RuntimeError, rf"README\.md line {line}: .*setext.*##"):
                fenced_blocks(text, "Usage")
        with self.assertRaisesRegex(RuntimeError, "setext.*Use # for a title"):
            fenced_blocks("Title\n===", "Usage")

    def test_setext_underline_with_trailing_whitespace(self):
        for underline in ("--- ", "===\t"):
            with self.subTest(underline=underline), self.assertRaisesRegex(RuntimeError, "line 2: .*setext"):
                fenced_blocks(f"## Usage\nNext\n{underline}\n", "Usage")

    def test_raw_html_blocks(self):
        for tag in ("<pre>", '   <PRE class="code">', "<script>", "<details>",
                    '<div align="center">', '<div\n  align="center">', '<div\talign="center">',
                    "<table>", "<style>", "<textarea>"):
            with self.subTest(tag=tag), self.assertRaisesRegex(RuntimeError, r"README\.md line 1: .*raw HTML"):
                fenced_blocks(f"{tag}\n## Usage\n", "Usage")

    def test_raw_html_lookalikes(self):
        for text in ("Supports `<table>` and <div> text", "    <div>", "    <br>", "<https://example.org>",
                     "Paragraph\n<br>", "<!--\n<br>\n-->"):
            with self.subTest(text=text):
                self.assertEqual([], fenced_blocks(f"## Usage\n\n{text}\n## Next", "Usage"))

    def test_blank_line_after_html_before_heading(self):
        logo = '<p align="center">\n  <img src="logo.png">\n</p>'
        for html in (logo, "<br>", "<h3>Title</h3>", "</div>", "<div/>", '<img src="logo.png">',
                     "Paragraph\n<p>Notes</p>"):
            line = html.count("\n") + 2
            with self.subTest(html=html):
                with self.assertRaisesRegex(RuntimeError, rf"README\.md line {line}: .*blank line after.*HTML"):
                    fenced_blocks(f"{html}\n## Usage", "Usage")
                self.assertEqual([], fenced_blocks(f"{html}\n \t\n## Usage", "Usage"))

    def test_blank_line_after_html_before_fence(self):
        for fence in ("```", "~~~"):
            with self.subTest(fence=fence):
                example = f"{fence}java\nok\n{fence}"
                with self.assertRaisesRegex(RuntimeError, "line 4: .*blank line after.*HTML"):
                    fenced_blocks(f"## Usage\n<br>\n---\n{example}", "Usage")
                readme = f"## Usage\n<br>\n---\n\n{example}"
                self.assertEqual([("java", "ok\n")], fenced_blocks(readme, "Usage"))

    def test_blank_line_after_html_before_release(self):
        with self.assertRaisesRegex(RuntimeError, r"CHANGELOG\.md line 2: .*blank line after.*HTML"):
            release_version("<p>Notes</p>\n" + CHANGELOG, "2.10.0")

    def test_tab_indented_closing_fence(self):
        for closing in ("\t```", "  \t```` "):
            with self.subTest(closing=closing), self.assertRaisesRegex(RuntimeError, "line 4.*tab.*closing fence"):
                fenced_blocks(f"## Usage\n```java\nexample\n{closing}", "Usage")

    def test_fences_in_lists(self):
        for block in ("- ```java", "1. ~~~java", "* Example\n  ```java", "10) Example\n\n    ~~~java",
                      "+ ```java", "-\t```java", "  - Example\n    ```java", "- Example\n  <!-- note -->\n  ```java"):
            with self.subTest(block=block), self.assertRaisesRegex(RuntimeError, "outside lists"):
                fenced_blocks(f"## Usage\n{block}\n", "Usage")

    def test_top_level_fences_after_lists(self):
        for start in ("```java", "<!-- note -->\n  ```java"):
            with self.subTest(start=start):
                readme = f"## Usage\n- Example\n  continued\n\n{start}\nok\n```"
                self.assertEqual([("java", "ok\n")], fenced_blocks(readme, "Usage"))

    def test_list_boundaries(self):
        for block in ("Steps:\n- Example\n  ```java", "Steps:\n1. Example\n   ```java",
                      "1. First\n2. Second\n   ```java\nok\n   ```", "- Example\n\t```java",
                      "- a\n  <!-- x\ny\n  -->\n  ```java\n  ok\n  ```"):
            with self.subTest(block=block), self.assertRaisesRegex(RuntimeError, "outside lists"):
                fenced_blocks(f"## Usage\n{block}\n", "Usage")
        for before in ("- a\n  - b\n    - c\n", "- Item\n  ---", "- ## Next\n", "> ## Next\n"):
            with self.subTest(before=before):
                readme = f"## Usage\n{before}\n```java\nok\n```"
                self.assertEqual([("java", "ok\n")], fenced_blocks(readme, "Usage"))

    def test_nested_list_items(self):
        readme = "## Usage\n- Parent\n  - Child\n\n  More about parent\n---\n```java\nok\n```"
        self.assertEqual([("java", "ok\n")], fenced_blocks(readme, "Usage"))
        for block in ("- a\n  - b\n\n  ```java", "- a\n    - b\n\n      ```java"):
            with self.subTest(block=block), self.assertRaisesRegex(RuntimeError, "outside lists"):
                fenced_blocks(f"## Usage\n{block}\n", "Usage")

    def test_indented_top_level_fences(self):
        for before, indent in (("- ", 2), ("1. Example", 2), ("-\tItem", 2), ("Introduction\n8. Then:", 3)):
            with self.subTest(before=before):
                fence = " " * indent + "```"
                readme = f"## Usage\n{before}\n\n{fence}java\nok\n{fence}"
                self.assertEqual([("java", "ok\n")], fenced_blocks(readme, "Usage"))

    def test_validate_later_sections_without_collecting_their_examples(self):
        readme = "## Usage\n```java\nfirst\n```\n## Next\n"
        for suffix, error in (("<details>", "raw HTML"), ("Title\n===", "setext"),
                              ("~~~java", "Unclosed code fence"), ("<!--", "Unclosed HTML comment")):
            with self.subTest(suffix=suffix), self.assertRaisesRegex(RuntimeError, f"line 6: .*{error}"):
                fenced_blocks(readme + suffix, "Usage")
        later = "```java\nother\n```\n## Usage\n```java\nlater\n```"
        self.assertEqual([("java", "first\n")], fenced_blocks(readme + later, "Usage"))

    def test_quoted_fences(self):
        for quoted in ("> ```java", "  > > ~~~text", "- > ```java", "- Example\n\n  > ```java"):
            with self.subTest(quoted=quoted), self.assertRaisesRegex(RuntimeError, "outside block quotes"):
                self.check(README.replace("## Usage", quoted + "\n## Usage"))
        for text in ("> ```inline```", ">     ```literal"):
            with self.subTest(text=text):
                self.assertEqual([], fenced_blocks(f"## Usage\n{text}", "Usage"))

    def test_nonbreaking_spaces_are_not_markdown_delimiters(self):
        with self.assertRaisesRegex(RuntimeError, "section not found"):
            fenced_blocks("##\u00a0Usage", "Usage")
        for closing in ("\u00a0```", "```\u00a0"):
            with self.subTest(closing=closing), self.assertRaisesRegex(RuntimeError, "Unclosed code fence"):
                fenced_blocks(f"## Usage\n```java\n{closing}", "Usage")

    def test_markdown_lookalikes_inside_fences_and_comments(self):
        literal = "<pre>\n<!-->\n<!--->\n    <!--\n-->## Usage\nExample\n---\n- ```java\n"
        text = "<!--\n<pre>\n\t~~~\nExample\n---\n- ```java\n-->\n## Usage\n~~~html\n" + literal + "~~~"
        self.assertEqual([("html", literal)], fenced_blocks(text, "Usage"))

    def test_indented_comment_opener_inside_comment(self):
        text = "<!--\n    <!-- example\n-->\n## Usage\n```java\nok\n```"
        self.assertEqual([("java", "ok\n")], fenced_blocks(text, "Usage"))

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
        for closing in ("", "    ```"):
            with self.subTest(closing=closing), self.assertRaisesRegex(
                    RuntimeError, r"README\.md line 2: Unclosed code fence"):
                fenced_blocks(f"## Usage\n```java\nexample\n{closing}", "Usage")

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


PARAGRAPH = "<w:p><w:r><w:t>Hello, world!</w:t></w:r></w:p>"
DOCX = {
    "[Content_Types].xml": """<Types xmlns="http://schemas.openxmlformats.org/package/2006/content-types">
        <Default Extension="rels" ContentType="application/vnd.openxmlformats-package.relationships+xml"/>
        <Override PartName="/word/document.xml"
            ContentType="application/vnd.openxmlformats-officedocument.wordprocessingml.document.main+xml"/>
    </Types>""",
    "_rels/.rels": """<Relationships xmlns="http://schemas.openxmlformats.org/package/2006/relationships">
        <Relationship Id="rId1" Target="word/document.xml"
            Type="http://schemas.openxmlformats.org/officeDocument/2006/relationships/officeDocument"/>
    </Relationships>""",
    "word/document.xml": f"""<w:document xmlns:w="http://schemas.openxmlformats.org/wordprocessingml/2006/main">
        <w:body>{PARAGRAPH}</w:body>
    </w:document>""",
}


STYLES = ("word/styles.xml", "http://schemas.openxmlformats.org/officeDocument/2006/relationships/styles",
          "application/vnd.openxmlformats-officedocument.wordprocessingml.styles+xml",
          '<styles xmlns="http://schemas.openxmlformats.org/wordprocessingml/2006/main"/>')
THEME = ("word/theme/theme1.xml", "http://schemas.openxmlformats.org/officeDocument/2006/relationships/theme",
         "application/vnd.openxmlformats-officedocument.theme+xml",
         '<theme xmlns="http://schemas.openxmlformats.org/drawingml/2006/main"/>')


def docx_with_part(name, relationship, media_type, xml):
    override = f'<Override PartName="/{name}" ContentType="{media_type}"/>'
    types = DOCX["[Content_Types].xml"].replace("</Types>", override + "</Types>")
    parts = {**DOCX, "[Content_Types].xml": types, name: xml}
    if name.startswith("word/"):
        target = name.partition("/")[2]
        parts["word/_rels/document.xml.rels"] = (
            '<Relationships xmlns="http://schemas.openxmlformats.org/package/2006/relationships">'
            f'<Relationship Id="rId1" Target="{target}" Type="{relationship}"/></Relationships>')
    else:
        rel = f'<Relationship Id="rId2" Target="{name}" Type="{relationship}"/>'
        parts["_rels/.rels"] = DOCX["_rels/.rels"].replace("</Relationships>", rel + "</Relationships>")
    return parts


def docx_with_styles():
    return docx_with_part(*STYLES)


class DocxTest(unittest.TestCase):
    def test_fragment_insertion_checks_order_count_and_heading(self):
        heading = '<w:pPr><w:pStyle w:val="Heading2"/></w:pPr>'
        paragraphs = "".join(PARAGRAPH.replace("Hello, world!", text)
                             for text in ("Before", "Details", "In the middle", "After"))
        paragraphs = paragraphs.replace("<w:r><w:t>Details", heading + "<w:r><w:t>Details")

        def check(content):
            xml = DOCX["word/document.xml"].replace(PARAGRAPH, content)
            check_fragment_docx(archive({**DOCX, "word/document.xml": xml}))

        check(paragraphs)
        check(paragraphs + "<w:sectPr/>")
        for invalid in (paragraphs.replace("Details", "After"), paragraphs + PARAGRAPH,
                        paragraphs.replace("Heading2", "Heading1"), paragraphs.replace(heading, "")):
            with self.subTest(invalid=invalid), self.assertRaises(RuntimeError):
                check(invalid)

    def check_change(self, part, original, replacement):
        self.assertIn(original, DOCX[part])
        check_docx(archive({**DOCX, part: DOCX[part].replace(original, replacement)}))

    def test_missing_docx(self):
        with self.assertRaisesRegex(RuntimeError, "did not create"):
            check_docx(Path(__file__) / "output.docx")

    def test_required_parts(self):
        for part in DOCX:
            for contents in (None, "<broken", DOCX[part].replace("schemas.openxmlformats.org", "wrong")):
                with self.subTest(part=part, contents=contents):
                    parts = DOCX.copy()
                    if contents is None:
                        del parts[part]
                    else:
                        parts[part] = contents
                    with self.assertRaises(RuntimeError) as caught:
                        check_docx(archive(parts))
                    self.assertIn(part, str(caught.exception))

    def test_part_root_names(self):
        parts = docx_with_styles()
        for name in ("[Content_Types].xml", "_rels/.rels", "word/_rels/document.xml.rels", "word/document.xml"):
            root = ET.fromstring(parts[name])
            root.tag += "Wrong"
            with self.subTest(name=name), self.assertRaisesRegex(RuntimeError, "Unexpected root element"):
                check_docx(archive({**parts, name: ET.tostring(root)}))

    def test_main_document_content_type(self):
        for original, replacement in (("/word/document.xml", "/word/styles.xml"),
                                      ("document.main+xml", "styles+xml"),
                                      ("<Override ", "<Default ")):
            with self.subTest(original=original), self.assertRaisesRegex(RuntimeError, "content type"):
                self.check_change("[Content_Types].xml", original, replacement)
        with self.assertRaisesRegex(RuntimeError, "main document content type"):
            self.check_change("[Content_Types].xml", '<Override PartName="/word/document.xml"',
                              '<Default Extension="xml"')

    def test_relationship_content_type(self):
        for original, replacement in (('Extension="rels"', 'Extension="xml"'),
                                      ("relationships+xml", "wrong+xml")):
            with self.subTest(original=original), self.assertRaisesRegex(RuntimeError, "rels content type"):
                self.check_change("[Content_Types].xml", original, replacement)
        override = '<Override PartName="/_rels/.rels" ContentType="application/xml"/>'
        with self.assertRaisesRegex(RuntimeError, "Invalid .rels content type"):
            self.check_change("[Content_Types].xml", "</Types>", override + "</Types>")

    def test_all_parts_need_a_content_type(self):
        parts = docx_with_styles()
        types = DOCX["[Content_Types].xml"]
        for declaration in ("", '<Default Extension="bin" ContentType="application/octet-stream"/>',
                            '<Override PartName="/word/styles.xml" ContentType=" "/>'):
            with self.subTest(declaration=declaration):
                parts["[Content_Types].xml"] = types.replace("</Types>", declaration + "</Types>")
                with self.assertRaisesRegex(RuntimeError, "content type.*styles.xml"):
                    check_docx(archive(parts))
        parts["[Content_Types].xml"] = types.replace(
            "</Types>", '<Default Extension="XML" '
            'ContentType="application/vnd.openxmlformats-officedocument.wordprocessingml.styles+xml"/></Types>')
        check_docx(archive(parts))

    def test_xml_and_binary_parts_without_xml_extension(self):
        parts = {**DOCX, "word/data.bin": b"\xff\x00"}
        for content_type in ("application/octet-stream", "application/xml", "application/example+xml",
                             "application/xml; charset=utf-8"):
            entry = f'<Default Extension="bin" ContentType="{content_type}"/>'
            parts["[Content_Types].xml"] = DOCX["[Content_Types].xml"].replace("</Types>", entry + "</Types>")
            with self.subTest(content_type=content_type):
                if content_type == "application/octet-stream":
                    check_docx(archive(parts))
                else:
                    with self.assertRaisesRegex(RuntimeError, "Cannot read DOCX part word/data.bin"):
                        check_docx(archive(parts))

    def test_invalid_content_type_registrations(self):
        for extra, error in (
            ("<Unknown/>", "Unexpected element in DOCX content types"),
            ('<Default Extension=" " ContentType="application/xml"/>', "content type extension"),
            ('<Override PartName="/word/missing.xml" ContentType="application/xml"/>', "missing.xml"),
            # Dropping the first character still names an existing part.
            ('<Override PartName="xword/document.xml" ContentType="application/xml"/>', "missing part"),
        ):
            with self.subTest(extra=extra), self.assertRaisesRegex(RuntimeError, error):
                self.check_change("[Content_Types].xml", "</Types>", extra + "</Types>")

    def test_malformed_related_xml(self):
        parts = docx_with_styles()
        for xml in ("<broken", '<?xml version="1.0" encoding="unknown-encoding"?><styles/>'):
            with self.subTest(xml=xml), self.assertRaisesRegex(RuntimeError, "Cannot read DOCX part word/styles.xml"):
                check_docx(archive({**parts, "word/styles.xml": xml}))

    def test_xml_extension_requires_well_formed_xml_even_with_text_content_type(self):
        types = DOCX["[Content_Types].xml"].replace(
            "</Types>", '<Override PartName="/word/styles.xml" ContentType="text/plain"/></Types>')
        with self.assertRaisesRegex(RuntimeError, "Cannot read DOCX part word/styles.xml"):
            check_docx(archive({**DOCX, "[Content_Types].xml": types, "word/styles.xml": "junk"}))

    def test_supporting_relationships_require_matching_type_and_root(self):
        # Keep the expected relationship URIs independent of the checker's table.
        for name, relationship, media_type, xml in (
            STYLES,
            ("word/settings.xml", "http://schemas.openxmlformats.org/officeDocument/2006/relationships/settings",
             "application/vnd.openxmlformats-officedocument.wordprocessingml.settings+xml",
             '<settings xmlns="http://schemas.openxmlformats.org/wordprocessingml/2006/main"/>'),
            ("word/numbering.xml", "http://schemas.openxmlformats.org/officeDocument/2006/relationships/numbering",
             "application/vnd.openxmlformats-officedocument.wordprocessingml.numbering+xml",
             '<numbering xmlns="http://schemas.openxmlformats.org/wordprocessingml/2006/main"/>'),
            THEME,
            ("docProps/app.xml", "http://schemas.openxmlformats.org/officeDocument/2006/relationships/extended-properties",
             "application/vnd.openxmlformats-officedocument.extended-properties+xml",
             '<Properties xmlns="http://schemas.openxmlformats.org/officeDocument/2006/extended-properties"/>'),
            ("docProps/core.xml", "http://schemas.openxmlformats.org/package/2006/relationships/metadata/core-properties",
             "application/vnd.openxmlformats-package.core-properties+xml",
             '<coreProperties xmlns="http://schemas.openxmlformats.org/package/2006/metadata/core-properties"/>'),
        ):
            with self.subTest(name=name):
                parts = docx_with_part(name, relationship, media_type, xml)
                check_docx(archive(parts))
                types = parts["[Content_Types].xml"].replace(media_type, "application/xml")
                with self.assertRaisesRegex(RuntimeError, "content type.*" + name):
                    check_docx(archive({**parts, "[Content_Types].xml": types}))
                with self.assertRaisesRegex(RuntimeError, "root element.*" + name):
                    check_docx(archive({**parts, name: "<wrong/>"}))

    def test_docx_doctype(self):
        parts = docx_with_styles()
        declaration = '<!DOCTYPE w:document [<!ENTITY h "Hello, world!">]>'
        xml = declaration + parts["word/document.xml"].replace("Hello, world!", "&h;")
        for encoding in ("utf-8", "utf-16"):
            with self.subTest(encoding=encoding), self.assertRaisesRegex(RuntimeError, "document.xml.*DOCTYPE"):
                check_docx(archive({**parts, "word/document.xml": xml.encode(encoding)}))
        with self.assertRaisesRegex(RuntimeError, "styles.xml.*DOCTYPE"):
            check_docx(archive({**parts, "word/styles.xml": "<!DOCTYPE styles><styles/>"}))

    def test_duplicate_parts(self):
        for name in ("word/document.xml", "WORD/document.xml"):
            with self.subTest(name=name):
                docx = archive(DOCX)
                with zipfile.ZipFile(docx, "a") as package:
                    if name in DOCX:
                        with self.assertWarns(UserWarning):
                            package.writestr(name, DOCX["word/document.xml"])
                    else:
                        package.writestr(name, DOCX["word/document.xml"])
                with self.assertRaisesRegex(RuntimeError, "Duplicate DOCX part"):
                    check_docx(docx)

    def test_main_document_relationship(self):
        self.check_change("_rels/.rels", 'Target="word', 'TargetMode="Internal" Target="/word')
        for original, replacement in (("word/document.xml", "_rels/.rels"),
                                      ('/officeDocument"', '/other"'),
                                      ("<Relationship ", '<Relationship TargetMode="External" '),
                                      ('Id="rId1"', ""), ('Id="rId1"', 'Id="  "')):
            with self.subTest(replacement=replacement), self.assertRaisesRegex(RuntimeError, "relationship"):
                self.check_change("_rels/.rels", original, replacement)

    def test_main_document_relationship_must_be_at_package_root(self):
        parts = DOCX.copy()
        parts["word/_rels/document.xml.rels"] = parts.pop("_rels/.rels").replace(
            'Target="word/document.xml"', 'Target="/word/document.xml"')
        with self.assertRaisesRegex(RuntimeError, "officeDocument relationship.*_rels/.rels"):
            check_docx(archive(parts))

    def test_document_relationships(self):
        name = "word/_rels/document.xml.rels"
        parts = docx_with_styles()
        rels = parts[name]
        check_docx(archive(parts))
        check_docx(archive({**parts, name: rels.replace("styles.xml", "../word/styles.xml")}))
        external = ('<Relationship Id="rId2" TargetMode="External" Target="https://example.org/" '
                    'Type="http://schemas.openxmlformats.org/officeDocument/2006/relationships/hyperlink"/>')
        with_link = rels.replace("</Relationships>", external + "</Relationships>")
        check_docx(archive({**parts, name: with_link}))
        image = ('<Relationship Id="rId2" Target="media/missing.png" '
                 'Type="http://schemas.openxmlformats.org/officeDocument/2006/relationships/image"/>')
        with_image = rels.replace("</Relationships>", image + "</Relationships>")
        for invalid, error in (("<broken", "document.xml.rels"),
                               (with_image, "missing part word/media/missing.png"),
                               (with_link.replace(' TargetMode="External"', ""), "Invalid internal.*target"),
                               (rels.replace("<Relationship ", "<Other "), "Invalid DOCX relationship"),
                               (rels.replace("Type=", "Other="), "Invalid DOCX relationship"),
                               (rels.replace("styles.xml", " "), "Missing relationship target"),
                               (rels.replace("styles.xml", "missing.xml"), "missing.xml"),
                               (rels.replace("<Relationship ", '<Relationship TargetMode="External" '),
                                "External relationship"),
                               (rels.replace("rId1", " "), "relationship Id"),
                               (rels.replace('Target="styles.xml"', 'TargetMode="Bad" Target="styles.xml"'),
                                "TargetMode")):
            with self.subTest(error=error), self.assertRaisesRegex(RuntimeError, error):
                check_docx(archive({**parts, name: invalid}))
        root = ET.fromstring(rels)
        root.append(root[0])
        with self.assertRaisesRegex(RuntimeError, "relationship Id"):
            check_docx(archive({**parts, name: ET.tostring(root)}))

    def test_nested_relationships_resolve_relative_to_the_source_part(self):
        parts = docx_with_part(*THEME)
        parts["[Content_Types].xml"] = parts["[Content_Types].xml"].replace(
            "</Types>", '<Default Extension="png" ContentType="image/png"/></Types>')
        parts["word/theme/_rels/theme1.xml.rels"] = """
            <Relationships xmlns="http://schemas.openxmlformats.org/package/2006/relationships">
                <Relationship Id="rId1" Target="../media/logo.png"
                    Type="http://schemas.openxmlformats.org/officeDocument/2006/relationships/image"/>
            </Relationships>"""
        check_docx(archive({**parts, "word/media/logo.png": b"image"}))
        with self.assertRaisesRegex(RuntimeError, "theme1.xml.rels targets missing part word/media/logo.png"):
            check_docx(archive(parts))

    def test_invalid_internal_targets_before_normalization(self):
        parts = docx_with_styles()
        name = "word/_rels/document.xml.rels"
        for target in ("//word/styles.xml", "styles.xml/", "/word//styles.xml", "/../word/styles.xml"):
            with self.subTest(target=target), self.assertRaisesRegex(RuntimeError, "Invalid internal.*target"):
                check_docx(archive({**parts, name: parts[name].replace("styles.xml", target)}))

    def test_duplicate_registrations(self):
        for part, index, error in (("[Content_Types].xml", 0, "duplicate content type extension.*rels"),
                                   ("[Content_Types].xml", 1, "Duplicate DOCX content type override.*document.xml"),
                                   ("_rels/.rels", 0, "relationship")):
            root = ET.fromstring(DOCX[part])
            copy = ET.fromstring(ET.tostring(root[index]))
            if part == "_rels/.rels":
                copy.set("Id", "rId2")
            root.append(copy)
            with self.subTest(part=part, index=index), self.assertRaisesRegex(RuntimeError, error):
                check_docx(archive({**DOCX, part: ET.tostring(root)}))

    def test_docx_content(self):
        check_docx(archive(DOCX))
        self.check_change("word/document.xml", PARAGRAPH, PARAGRAPH + "<w:sectPr/>")
        self.check_change("word/document.xml", "<w:t>Hello, world!",
                          '<w:t xml:space="preserve">Hello, </w:t></w:r><w:r><w:t>world!')
        with self.assertRaisesRegex(RuntimeError, "Unexpected DOCX text"):
            self.check_change("word/document.xml", PARAGRAPH, "<w:p/>")
        for extra in (PARAGRAPH, "<w:tbl/>", "<w:sdt/>", f"<w:tbl>{PARAGRAPH}</w:tbl>"):
            with self.subTest(extra=extra), self.assertRaisesRegex(RuntimeError, "single top-level"):
                self.check_change("word/document.xml", PARAGRAPH, PARAGRAPH + extra)
        with self.assertRaisesRegex(RuntimeError, "single top-level"):
            self.check_change("word/document.xml", PARAGRAPH, f"<w:p>{PARAGRAPH}</w:p>")

    def test_unexpected_document_content(self):
        for tag, extra in (("</w:document>", "<w:body/>"), ("</w:p>", "<w:hyperlink/>"),
                           ("<w:r>", "<w:pPr/>"), ("<w:t>", "<w:rPr/>"),
                           ("</w:r>", "<w:drawing/>"), ("</w:r>", "<w:br/>"),
                           ("</w:r>", "<w:tab/>"), ("</w:t>", "<w:br/>"),
                           ("</w:r>", "stray text"), ("<w:r>", "stray text"), ("<w:p>", "stray text")):
            with self.subTest(tag=tag, extra=extra), self.assertRaisesRegex(RuntimeError, "Unexpected DOCX"):
                self.check_change("word/document.xml", tag, extra + tag)

    def test_nonbreaking_space_outside_docx_text(self):
        for tag in ("<w:p>", "</w:t>"):
            with self.subTest(tag=tag), self.assertRaisesRegex(RuntimeError, "Unexpected DOCX text"):
                self.check_change("word/document.xml", tag, tag + "\u00a0")

    def test_split_text_requires_preserved_spaces(self):
        for split in ("Hello, </w:t><w:t>world!", "Hello,</w:t><w:t> world!",
                      'Hello,</w:t><w:t xml:space="default"> world!'):
            with self.subTest(split=split), self.assertRaisesRegex(RuntimeError, "xml:space"):
                self.check_change("word/document.xml", "Hello, world!", split)

    def test_section_layout_only(self):
        layout = "<w:pgSz/><w:pgMar/><w:cols><w:col/></w:cols><w:docGrid/>"
        self.check_change("word/document.xml", PARAGRAPH, PARAGRAPH + f"<w:sectPr>{layout}</w:sectPr>")
        for extra in ("<w:headerReference/>", "<w:drawing/>", "<w:pgSz><w:br/></w:pgSz>"):
            with self.subTest(extra=extra), self.assertRaisesRegex(RuntimeError, "Unexpected DOCX"):
                self.check_change("word/document.xml", PARAGRAPH, PARAGRAPH + f"<w:sectPr>{extra}</w:sectPr>")


class ArtifactTest(unittest.TestCase):
    def test_contract_readme_errors_identify_the_file_and_required_markup(self):
        with smoke_project() as root:
            readme = root / "examples/contract/README.md"
            valid = readme.read_text(encoding="utf-8")
            for text, message in (
                    (valid + "<details>\n", "line 6: raw HTML"),
                    (valid.replace("Build and run", "Run"), "## Build and run section not found"),
                    (valid.replace("```sh", "```bash"), "classpath=.*sh fence"),
                    (valid.replace("classpath=", "  classpath="), "unindented classpath=")):
                with self.subTest(text=text):
                    readme.write_text(text, encoding="utf-8")
                    with self.assertRaisesRegex(RuntimeError, rf"^examples/contract/README\.md.*{message}"):
                        check_contract_classpath(root, root / "target/lib-2.10.0.jar")

    @patch.dict(os.environ, clear=True)
    def test_contract_classpath_tracks_local_snapshot_instead_of_published_release(self):
        with smoke_project() as root:
            pom = root / "pom.xml"
            pom.write_text(pom.read_text().replace("2.10.0", "2.11.0-SNAPSHOT"), encoding="utf-8")
            target = root / "target"
            target.mkdir()
            (target / "lib-2.11.0-SNAPSHOT.jar").write_bytes(
                archive({"A.class": bytes.fromhex("cafebabe00000037")}).getvalue())
            (target / "runtime-classpath.txt").touch()
            with self.assertRaisesRegex(RuntimeError, "examples/contract/README.md.*lib-2.11.0-SNAPSHOT.jar"):
                main()

    @patch("readme_smoke.subprocess.run")
    def test_contract_preserves_template_and_keeps_failed_output(self, run):
        with tempfile.TemporaryDirectory() as directory:
            work = Path(directory)
            diagnostic = work / "failed.docx"
            template = work / "template.docx"
            output = work / "contract.docx"
            original = archive(DOCX).getvalue()

            def generate(command, **kwargs):
                if command[-2] == "CreateTemplate":
                    template.write_bytes(original)
                elif command[-2] == "FillContract":
                    output.write_bytes(archive(docx_with_styles()).getvalue())
                    if overwrite:
                        template.write_bytes(b"overwritten")
                elif command[-2] == "CheckContract":
                    raise subprocess.CalledProcessError(1, command)

            run.side_effect = generate
            overwrite = True
            with self.assertRaisesRegex(RuntimeError, "modified template"):
                run_contract(work, work, ["java"], diagnostic)
            self.assertEqual(b"overwritten", diagnostic.read_bytes())
            diagnostic.unlink()
            overwrite = False
            with self.assertRaises(subprocess.CalledProcessError):
                run_contract(work, work, ["java"], diagnostic)
            self.assertEqual(output.read_bytes(), diagnostic.read_bytes())

    def test_class_headers(self):
        header = bytes.fromhex("cafebabe00000037")
        check_bytecode(archive({"A.class": header, "module-info.class": header,
                                "META-INF/versions/17/A.class": b""}), require_classes=True)
        with self.assertRaisesRegex(RuntimeError, "Invalid class header"):
            check_bytecode(archive({"A.class": header[:6]}))
        with self.assertRaisesRegex(RuntimeError, "major=61"):
            check_bytecode(archive({"B.class": header[:7] + b"="}))

    def test_java_11_overrides_and_module_descriptors(self):
        check_bytecode(archive({"A.class": bytes.fromhex("cafebabe00000037"),
                                "META-INF/versions/12/module-info.class": b""}), require_classes=True)
        with self.assertRaisesRegex(RuntimeError, "No base classes"):
            check_bytecode(archive({"module-info.class": bytes.fromhex("cafebabe00000037")}), True)
        for version in (9, 10, 11):
            with self.subTest(version=version), self.assertRaisesRegex(RuntimeError, "major=61"):
                check_bytecode(archive({f"META-INF/versions/{version}/B.class":
                                        bytes.fromhex("cafebabe0000003d")}))

    def test_build_directory(self):
        root = Path("repo")
        self.assertEqual(root / "target", build_directory(root, ET.fromstring("<project/>")))
        pom = ET.fromstring("<project><build><directory> out </directory></build></project>")
        self.assertEqual(root / "out", build_directory(root, pom))
        pom.find("build/directory").text = "../out"
        self.assertEqual(Path("out"), build_directory(root, pom))
        pom.find("build/directory").text = r"build\out"
        self.assertEqual(root / "build/out", build_directory(root, pom))
        for base in ("${project.basedir}", "${basedir}"):
            pom.find("build/directory").text = base + "/out"
            self.assertEqual(root / "out", build_directory(root, pom))
        pom.find("build/directory").text = "${unknown}/out"
        with self.assertRaisesRegex(RuntimeError, "literal Maven"):
            build_directory(root, pom)

    def test_build_directory_cannot_be_an_artifact_glob(self):
        for directory in ("out*", "out?", "out[1]"):
            pom = ET.fromstring(f"<project><build><directory>{directory}</directory></build></project>")
            with self.subTest(directory=directory), self.assertRaisesRegex(RuntimeError, "glob"):
                build_directory(Path("repo"), pom)

    def test_directory_lookup_preserves_default_diagnostic(self):
        with smoke_project() as root, patch("sys.stdout", new_callable=StringIO) as stdout:
            diagnostic = root / "target/failed-readme-output.docx"
            diagnostic.parent.mkdir()
            diagnostic.write_bytes(b"failed DOCX")
            main(show_build_directory=True)
            self.assertEqual(str(diagnostic.parent), stdout.getvalue().strip())
            self.assertEqual(b"failed DOCX", diagnostic.read_bytes())

    def test_build_directory_cli_and_normal_run(self):
        build = "<build><directory>${project.basedir}/build/../my output</directory></build>"
        with smoke_project(build) as root:
            script = root / "scripts/readme_smoke.py"
            script.parent.mkdir()
            shutil.copyfile(Path(__file__).with_name("readme_smoke.py"), script)
            diagnostic = root / "my output/failed-readme-output.docx"
            diagnostic.parent.mkdir()
            diagnostic.touch()
            command = [sys.executable, str(script)]
            env = dict(os.environ, EXPECTED_JAVA="11", RELEASE_TAG="", RELEASE_TAG_DATE="")
            info = subprocess.run(command + ["--build-directory"], capture_output=True, text=True, env=env)
            self.assertEqual(0, info.returncode, info.stderr)
            self.assertEqual(str(diagnostic.parent), info.stdout.strip())
            self.assertTrue(diagnostic.exists())
            result = subprocess.run(command, capture_output=True, text=True, env=env)
            self.assertNotEqual(0, result.returncode)
            self.assertIn("Generate the runtime classpath", result.stderr)
            self.assertFalse(diagnostic.exists())

    @patch.dict(os.environ, clear=True)
    def test_clean_custom_build_directory_needs_no_previous_diagnostic(self):
        with smoke_project("<build><directory>out</directory></build>") as root:
            with self.assertRaisesRegex(RuntimeError, "Generate the runtime classpath") as caught:
                main()
            self.assertIn(str(root / "out/runtime-classpath.txt"), str(caught.exception))

    def test_custom_diagnostic_removed_before_java_and_pom_checks(self):
        invalid_name = "<finalName>${project.artifactId}</finalName>"
        for java, final_name, error in (("8", "", "EXPECTED_JAVA"), ("11", invalid_name, "literal Maven finalName")):
            build = f"<build><directory>out</directory>{final_name}</build>"
            with self.subTest(error=error), smoke_project(build) as root:
                diagnostic = root / "out/failed-readme-output.docx"
                diagnostic.parent.mkdir()
                diagnostic.touch()
                with patch.dict(os.environ, EXPECTED_JAVA=java, clear=True), self.assertRaisesRegex(RuntimeError, error):
                    main()
                self.assertFalse(diagnostic.exists())

    def test_stale_default_diagnostic_removed_when_build_directory_unknown(self):
        for content, error in (("<invalid", ET.ParseError), (None, FileNotFoundError),
                               ("<project><build><directory>${unknown}</directory></build></project>", RuntimeError)):
            with self.subTest(content=content), smoke_project() as root:
                pom = root / "pom.xml"
                if content is None:
                    pom.unlink()
                else:
                    pom.write_text(content, encoding="utf-8")
                diagnostic = root / "target/failed-readme-output.docx"
                diagnostic.parent.mkdir()
                diagnostic.touch()
                with self.assertRaises(error):
                    main()
                self.assertFalse(diagnostic.exists())

    @patch.dict(os.environ, clear=True)
    def test_stale_diagnostic_removed_before_pom_checks(self):
        with smoke_project("<build><finalName>${project.artifactId}</finalName></build>") as root:
            diagnostic = root / "target/failed-readme-output.docx"
            diagnostic.parent.mkdir()
            diagnostic.touch()
            with self.assertRaisesRegex(RuntimeError, "literal Maven finalName"):
                main()
            self.assertFalse(diagnostic.exists())

    def test_build_directory_must_fit_one_ci_output_line(self):
        for directory in (" ", "out\nother=value", "out&#13;other=value"):
            with self.subTest(directory=directory), self.assertRaisesRegex(RuntimeError, "single-line"):
                with smoke_project(f"<build><directory>{directory}</directory></build>"):
                    main(show_build_directory=True)

    @patch.dict(os.environ, EXPECTED_JAVA="11", clear=True)
    @patch("readme_smoke.check_java")
    @patch("readme_smoke.subprocess.run")
    def test_only_keep_current_failed_docx_in_reported_directory(self, run, _check_java):
        build = "<build><directory>out/my build</directory><finalName>custom</finalName></build>"
        with smoke_project(build, "out/my build/custom.jar") as root, patch("sys.stdout", new_callable=StringIO) as stdout:
            directory = root / "out/my build"
            directory.mkdir(parents=True)
            diagnostic = directory / "failed-readme-output.docx"
            diagnostic.write_bytes(b"old")
            main(show_build_directory=True)
            self.assertEqual(str(directory), stdout.getvalue().strip())
            self.assertEqual(b"old", diagnostic.read_bytes())
            (directory / "custom.jar").write_bytes(archive({"A.class": bytes.fromhex("cafebabe00000037")}).getvalue())
            (directory / "runtime-classpath.txt").touch()

            def generate_output(command, **kwargs):
                if command[-1] == "Main":
                    self.assertFalse(diagnostic.exists())
                    (Path(kwargs["cwd"]) / "output.docx").write_bytes(output)
                    if failure:
                        raise failure

            run.side_effect = generate_output
            incomplete = archive({"word/document.xml": DOCX["word/document.xml"]}).getvalue()
            for output, failure, error in ((incomplete, None, RuntimeError),
                                           (b"not a zip", None, zipfile.BadZipFile),
                                           (b"crash", subprocess.CalledProcessError(1, "java"),
                                            subprocess.CalledProcessError),
                                           (b"timeout", subprocess.TimeoutExpired("java", 300),
                                            subprocess.TimeoutExpired)):
                with self.subTest(error=error):
                    with self.assertRaises(error):
                        main()
                    self.assertEqual(output, diagnostic.read_bytes())

            def fail_fragment(command, **kwargs):
                if command[-1] == "Main":
                    (Path(kwargs["cwd"]) / "output.docx").write_bytes(archive(DOCX).getvalue())
                elif command[-1] == "FragmentExample":
                    (Path(kwargs["cwd"]) / "with-fragment.docx").write_bytes(b"invalid fragment")

            run.side_effect = fail_fragment
            with self.assertRaises(zipfile.BadZipFile):
                main()
            self.assertTrue(diagnostic.is_file())
            self.assertEqual(b"invalid fragment", diagnostic.read_bytes())
            run.side_effect = None
            with self.assertRaisesRegex(RuntimeError, "did not create"):
                main()
            self.assertFalse(diagnostic.exists())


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

    def test_validate_library_module_descriptors(self):
        self.dependency.write_bytes(archive({}).getvalue())
        header = bytes.fromhex("cafebabe00000037")
        for name in ("module-info.class", "META-INF/versions/11/module-info.class"):
            for data, error in ((b"", "Invalid class header"), (bytes.fromhex("cafebabe0000003d"), "major=61")):
                with self.subTest(name=name, error=error):
                    self.jar.write_bytes(archive({"A.class": header, name: data}).getvalue())
                    with self.assertRaisesRegex(RuntimeError, error) as caught:
                        runtime_jars(self.jar, self.classpath)
                    self.assertIn(name, str(caught.exception))

    def test_skip_dependency_module_descriptors(self):
        self.dependency.write_bytes(archive({"module-info.class": b"",
                                             "META-INF/versions/11/module-info.class": b""}).getvalue())
        self.assertEqual([self.jar, self.dependency], runtime_jars(self.jar, self.classpath))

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

    def test_damaged_deflate_data(self):
        with zipfile.ZipFile(self.dependency, "w", zipfile.ZIP_DEFLATED) as jar:
            jar.writestr("B.class", bytes.fromhex("cafebabe00000037"))
        data = bytearray(self.dependency.read_bytes())
        # The entry has no extra fields. Set the first DEFLATE block type to reserved.
        data[data.index(b"B.class") + len(b"B.class")] |= 0b110
        self.dependency.write_bytes(data)
        with self.assertRaisesRegex(RuntimeError, r"Invalid JAR: .*dependency\.jar") as caught:
            runtime_jars(self.jar, self.classpath)
        self.assertIsInstance(caught.exception.__cause__, zlib.error)

    def test_unsupported_compression(self):
        data = bytearray(archive({"B.class": b""}).getvalue())
        # Set an unknown compression method in the local header and central directory.
        data[8] = data[data.index(b"PK\x01\x02") + 10] = 255
        self.dependency.write_bytes(data)
        with self.assertRaisesRegex(RuntimeError, r"Invalid JAR: .*dependency\.jar") as caught:
            runtime_jars(self.jar, self.classpath)
        self.assertIsInstance(caught.exception.__cause__, NotImplementedError)


class ReleaseTest(unittest.TestCase):
    def test_unsupported_markdown_in_changelog(self):
        for text, line, error in (("<pre>\n## 2.10.0 — 2026-02-01\n</pre>", 1, "raw HTML"),
                                  ("- ```text\n## 2.10.0 — 2026-02-01\n  ```", 1, "outside lists"),
                                  ("```\nexample\n\t```\n## 2.10.0 — 2026-02-01", 3, "closing fence")):
            with self.subTest(text=text), self.assertRaisesRegex(
                    RuntimeError, rf"CHANGELOG\.md line {line}: .*{error}"):
                release_version(text, "2.10.0")

    def test_paragraph_continuation_is_not_a_standalone_heading(self):
        for first in ("Changes marked", "- Changes marked", "> Changes marked"):
            with self.subTest(first=first):
                log = CHANGELOG + f"\n{first}\nUnreleased\n---\n"
                self.assertEqual("2.10.0", release_version(log, "2.10.0"))

    def test_underlined_unreleased_at_start_of_new_paragraph(self):
        for separator in ("", "\n", "Notes\n---\n", "Notes\n~~~\nexample\n~~~\n",
                          "Notes\n<!-- note -->\n", "Notes\n<!--\nnote\n-->\n",
                          "Notes\n===\n", "Notes\n--\n", "Notes\n___\n"):
            with self.subTest(separator=separator), self.assertRaisesRegex(RuntimeError, "## Unreleased"):
                release_version(CHANGELOG + separator + "Unreleased\n---\n", "2.10.0")
        with self.assertRaisesRegex(RuntimeError, "## Unreleased"):
            release_version(CHANGELOG + "- \n\n  Unreleased\n---\n", "2.10.0")

    def test_indented_code_before_rule_is_not_a_changelog_heading(self):
        for text in ("Unreleased", "2.9.0 — 2026-01-01"):
            with self.subTest(text=text):
                log = CHANGELOG + f"\n    {text}\n---\n"
                self.assertEqual("2.10.0", release_version(log, "2.10.0"))
                with self.assertRaisesRegex(RuntimeError, "##"):
                    release_version(CHANGELOG + f"\n   {text}\n---\n", "2.10.0")

    def test_maintenance_unreleased_heading(self):
        newest = "## 3.0.0 — 2025-02-01\n"
        previous = "## 2.3.1 — 2025-01-01"
        pending = "## 2.3.2 — Unreleased\n"
        self.assertEqual("2.3.1", release_version("## Unreleased\n" + newest + previous, "2.3.2-SNAPSHOT"))
        for log in (newest + pending + previous, pending + newest + previous):
            with self.subTest(log=log), self.assertRaisesRegex(RuntimeError, "## Unreleased"):
                release_version(log, "2.3.2-SNAPSHOT")

    def test_reject_wrong_dated_heading_styles(self):
        for heading in ("# 3.0.0 — 2026-03-01", "### [v3.0.0] - 2026-03-01",
                        "3.0.0 — 2026-03-01\n---", "3.0.0 — 2026-03-01\n==="):
            with self.subTest(heading=heading), self.assertRaisesRegex(RuntimeError, "## .*3.0.0"):
                release_version(f"{heading}\n## Unreleased\n## 2.10.0 — 2026-02-01", "2.10.0")

    def test_reject_wrong_unreleased_heading_styles(self):
        for heading in ("# Unreleased", "### Unreleased", "#### [Unreleased]", "Unreleased\n---",
                        "[Unreleased]\n===", "### 2.11.0 — Unreleased"):
            with self.subTest(heading=heading), self.assertRaisesRegex(RuntimeError, "## Unreleased"):
                release_version(f"{heading}\n## 2.10.0 — 2026-02-01", "2.10.0")
        for hidden in ("~~~\n### Unreleased\n~~~", "<!--\nUnreleased\n---\n-->"):
            self.assertEqual("2.10.0", release_version(CHANGELOG + hidden, "2.10.0"))

    def test_duplicate_standalone_unreleased(self):
        for second in ("Unreleased", "[Unreleased]"):
            with self.subTest(second=second), self.assertRaisesRegex(RuntimeError, "one .*Unreleased"):
                release_version(f"## Unreleased\n## {second}\n" + CHANGELOG, "2.10.0")

    def test_unreleased_must_precede_all_dated_releases(self):
        dated = "## 2.10.0 — 2026-02-01\n"
        for heading in ("Unreleased", "[Unreleased]", "2.9.0 — Unreleased", "[v2.9.0] - Unreleased"):
            with self.subTest(heading=heading), self.assertRaisesRegex(RuntimeError, "Unreleased.*before"):
                release_version(dated + f"## {heading}\n## 2.8.0 — 2025-01-01", "2.10.0")
        for heading in ("Unreleased", "[Unreleased]", "[v2.11.0] - Unreleased"):
            with self.subTest(heading=heading):
                self.assertEqual("2.10.0", release_version(f"## {heading}\n" + dated, "2.10.0"))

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
    def test_fragment_snippet_uses_imports_from_usage(self):
        usage = "import java.io.File;\npublic class Main {}"
        section = "## Inserting HTML fragments\n"
        snippet = 'var output = new File("with-fragment.docx");'
        source = fragment_source(section + "```java\n" + snippet + "\n```", usage)
        self.assertIn("import java.io.File;", source)
        self.assertIn(snippet, source)
        self.assertNotIn("class Main", source)
        with self.assertRaisesRegex(RuntimeError, "fragment Java example"):
            fragment_source(section, usage)

    def test_comments_and_closing_hashes(self):
        readme = "Literal `<!--`\n   <!--\n## Hidden\n--> \t\n## Usage ##\n```java\npublic class Main {}\n```"
        self.assertEqual("public class Main {}\n", usage_source(readme))
        with self.assertRaisesRegex(RuntimeError, r"README\.md line 2: Unclosed HTML comment"):
            fenced_blocks("Notes\n<!--\n## Usage", "Usage")

    def test_text_after_block_comment_close(self):
        for comment in ("<!-- note -->", "<!--\n## Hidden\n-->"):
            for suffix in ("## Usage ##", " ```java", " text"):
                with self.subTest(comment=comment, suffix=suffix), self.assertRaisesRegex(
                        RuntimeError, "after -->.*new line"):
                    fenced_blocks(comment + suffix, "Usage")
        with self.assertRaisesRegex(RuntimeError, "line 2.*after -->"):
            release_version("<!--\n-->## 2.10.0 — 2026-02-01", "2.10.0")

    def test_unsupported_comment_openers(self):
        for opener, error in (("<!-->", "unsupported HTML comment opener"),
                              ("  <!--->", "unsupported HTML comment opener"),
                              ("    <!--", "at most three spaces"), ("\t<!--", "at most three spaces")):
            with self.subTest(opener=opener), self.assertRaisesRegex(RuntimeError, f"line 1: .*{error}"):
                fenced_blocks(f"{opener}\n## Hidden\n-->\n## Usage", "Usage")

    def test_invalid_entry_point(self):
        for source in ("package p;\npublic class Main {}", "public class Example {}"):
            with self.subTest(source=source), self.assertRaisesRegex(RuntimeError, "default package"):
                usage_source(f"## Usage\n```java\n{source}\n```")
        with self.assertRaisesRegex(RuntimeError, "Java example not found"):
            usage_source("## Usage")


class JavaVersionTest(unittest.TestCase):
    def setUp(self):
        stdout = patch("sys.stdout", new_callable=StringIO)
        self.stdout = stdout.start()
        self.addCleanup(stdout.stop)

    def test_expected_java(self):
        for env, expected in (({}, ""), ({"EXPECTED_JAVA": "  "}, ""), ({"EXPECTED_JAVA": " 11\t"}, "11")):
            with self.subTest(env=env), patch.dict(os.environ, env, clear=True):
                self.assertEqual(expected, expected_java())

    @patch("readme_smoke.subprocess.run")
    def test_unset_or_blank_expected_java_warns(self, run):
        for tool, banner, detected in (
            ("java", 'openjdk version "17.0.12"', "17"),
            ("javac", "javac 11.0.24", "11"),
            ("java", "unknown", "unrecognized"),
        ):
            run.return_value.stdout = banner
            with self.subTest(banner=banner), patch("sys.stderr", new_callable=StringIO) as warnings:
                check_java(tool, "")
                self.assertIn("EXPECTED_JAVA unset or blank", warnings.getvalue())
                self.assertIn(f"Version not verified for {tool} (detected: {detected})", warnings.getvalue())

    @patch("readme_smoke.subprocess.run")
    def test_matching_java_flushes_banner_without_warning(self, run):
        run.return_value.stdout = 'openjdk version "11.0.24"'
        with patch("sys.stderr", new_callable=StringIO) as warnings, patch.object(self.stdout, "flush") as flush:
            check_java("java", "11")
            flush.assert_called_once_with()
        self.assertEqual("", warnings.getvalue())

    @patch("readme_smoke.subprocess.run")
    @patch("readme_smoke.runtime_jars")
    def test_invalid_expected_java_fails_before_jar_or_tool_checks(self, jars, run):
        with smoke_project() as root:
            diagnostic = root / "target/failed-readme-output.docx"
            diagnostic.parent.mkdir()
            for value in ("11.0.24", "8", "9", "10"):
                with self.subTest(value=value), patch.dict(os.environ, EXPECTED_JAVA=value):
                    diagnostic.touch()
                    with self.assertRaisesRegex(RuntimeError, "EXPECTED_JAVA must be a major version of 11 or later"):
                        main()
                    self.assertFalse(diagnostic.exists())
        jars.assert_not_called()
        run.assert_not_called()

    @patch("readme_smoke.subprocess.run")
    def test_tool_startup_errors(self, run):
        message = "Cannot run javac.*launch failed.*full JDK"
        for error in (FileNotFoundError, NotADirectoryError, PermissionError):
            run.side_effect = error("launch failed")
            with self.subTest(error=error), self.assertRaisesRegex(RuntimeError, message):
                check_java("javac", "11")
        run.side_effect = subprocess.TimeoutExpired(["javac", "-version"], 30)
        with self.assertRaisesRegex(RuntimeError, "javac -version timed out after 30 seconds"):
            check_java("javac", "11")
        run.side_effect = subprocess.CalledProcessError(1, ["java", "-version"], output="JVM startup failed\n")
        with self.assertRaisesRegex(RuntimeError, "java -version failed.*exit 1.*JVM startup failed"):
            check_java("java", "11")

    @patch("readme_smoke.check_fragment_docx")
    @patch("readme_smoke.check_docx")
    @patch("readme_smoke.subprocess.run")
    def test_pass_line_and_both_version_checks(self, run, docx, fragment_docx):
        with smoke_project() as root:
            target = root / "target"
            target.mkdir()
            dependency = target / "dependency.jar"
            dependency.write_bytes(archive({}).getvalue())
            (target / "runtime-classpath.txt").write_text(str(dependency), encoding="utf-8")
            library = target / "lib-2.10.0.jar"
            library.write_bytes(archive({"A.class": bytes.fromhex("cafebabe00000037")}).getvalue())
            diagnostic = target / "failed-readme-output.docx"

            def execute(command, **kwargs):
                if command[-1] == "-version":
                    banner = 'openjdk version "11"' if command[0] == "java" else "javac 11"
                    return subprocess.CompletedProcess(command, 0, banner)
                if command[-2] in ("CreateTemplate", "FillContract"):
                    filename = "template.docx" if command[-2] == "CreateTemplate" else "contract.docx"
                    (Path(command[-1]) / filename).write_bytes(archive(DOCX).getvalue())

            run.side_effect = execute
            for env, unchecked in (({}, True), ({"EXPECTED_JAVA": " "}, True), ({"EXPECTED_JAVA": " 11 "}, False)):
                run.reset_mock()
                docx.reset_mock()
                fragment_docx.reset_mock()
                with self.subTest(env=env), patch.dict(os.environ, env, clear=True):
                    diagnostic.touch()
                    with patch("sys.stderr", StringIO()) as warnings:
                        main()
                    self.assertFalse(diagnostic.exists())
                    self.assertEqual(2 if unchecked else 0, warnings.getvalue().count("WARNING"))
                    docx.assert_called_once()
                    fragment_docx.assert_called_once()
                    self.assertEqual("with-fragment.docx", fragment_docx.call_args.args[0].name)
                    commands = [call.args[0] for call in run.call_args_list]
                    self.assertEqual([["java", "-version"], ["javac", "-version"]], commands[:2])
                    compile_cmd, run_cmd, fragment_cmd, *contract_cmds = commands[2:]
                    self.assertEqual(["Main.java", "FragmentExample.java", "CreateTemplate.java",
                                      "FillContract.java", "CheckContract.java"],
                                     [Path(p).name for p in compile_cmd[-5:]])
                    self.assertEqual(("Main", "FragmentExample"), (run_cmd[-1], fragment_cmd[-1]))
                    self.assertEqual(["CreateTemplate", "FillContract", "CheckContract"],
                                     [command[-2] for command in contract_cmds])
                    for command in commands[2:]:
                        classpath = command[command.index("-cp") + 1].split(os.pathsep)
                        self.assertEqual([str(library), str(dependency)], classpath[-2:])
                    summary = self.stdout.getvalue().splitlines()[-1]
                    self.assertTrue(summary.startswith("PASS:"))
                    self.assertEqual(unchecked, "(Java version unchecked)" in summary)

    @patch("readme_smoke.subprocess.run")
    def test_legacy_java(self, run):
        for tool, banner in (("java", 'java version "1.8.0_411"'), ("javac", "javac 1.8.0_411")):
            run.return_value.stdout = banner
            for expected in ("", "11"):
                with self.subTest(tool=tool, expected=expected):
                    with self.assertRaisesRegex(RuntimeError, rf"Legacy Java 1\.8 detected for {tool}\. Java 11"):
                        check_java(tool, expected)

    @patch("readme_smoke.subprocess.run")
    def test_java_9_and_10_are_too_old(self, run):
        for tool, banner, version in (("java", 'openjdk version "9"', "9"), ("javac", "javac 10.0.2", "10")):
            run.return_value.stdout = banner
            for expected in ("", version):
                with self.subTest(tool=tool, expected=expected):
                    with self.assertRaisesRegex(RuntimeError, f"Java {version}.*{tool}.*Java 11"):
                        check_java(tool, expected)

    @patch("readme_smoke.subprocess.run")
    def test_runtime_and_compiler(self, run):
        for tool, banner in (("java", 'openjdk version "11.0.24"'), ("javac", "javac 11.0.24")):
            run.return_value.stdout = banner
            check_java(tool, "11")
            run.assert_called_with([tool, "-version"], check=True, timeout=30, text=True,
                                   stdout=subprocess.PIPE, stderr=subprocess.STDOUT)
            for bad, detected in ((banner.replace("11", "17"), "17"), ("unknown", "unrecognized")):
                run.return_value.stdout = bad
                with self.assertRaisesRegex(RuntimeError, f"Expected Java 11 for {tool}, detected {detected}"):
                    check_java(tool, "11")
