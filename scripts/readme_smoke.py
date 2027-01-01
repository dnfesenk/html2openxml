#!/usr/bin/env python3
"""Verify installation coordinates, Java 11 bytecode and DOCX output from the README examples."""

import argparse
import os
import posixpath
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
RELS_TYPE = "application/vnd.openxmlformats-package.relationships+xml"
OFFICE_TYPE = "application/vnd.openxmlformats-officedocument."
MAIN_TYPE = OFFICE_TYPE + "wordprocessingml.document.main+xml"
OFFICE_REL = "http://schemas.openxmlformats.org/officeDocument/2006/relationships/"
OFFICE_DOCUMENT = OFFICE_REL + "officeDocument"
XML_WHITESPACE = " \t\r\n"
XML_SPACE = "{http://www.w3.org/XML/1998/namespace}space"
DIAGNOSTIC = "failed-readme-output.docx"

# Relationship type -> content type and XML root for the example's supporting parts.
RELATED_PARTS = {
    OFFICE_REL + "header": (OFFICE_TYPE + "wordprocessingml.header+xml", W + "hdr"),
    OFFICE_REL + "footer": (OFFICE_TYPE + "wordprocessingml.footer+xml", W + "ftr"),
    OFFICE_REL + "styles": (OFFICE_TYPE + "wordprocessingml.styles+xml", W + "styles"),
    OFFICE_REL + "settings": (OFFICE_TYPE + "wordprocessingml.settings+xml", W + "settings"),
    OFFICE_REL + "numbering": (OFFICE_TYPE + "wordprocessingml.numbering+xml", W + "numbering"),
    OFFICE_REL + "theme": (OFFICE_TYPE + "theme+xml", "{http://schemas.openxmlformats.org/drawingml/2006/main}theme"),
    OFFICE_REL + "extended-properties": (
        OFFICE_TYPE + "extended-properties+xml",
        "{http://schemas.openxmlformats.org/officeDocument/2006/extended-properties}Properties"),
    "http://schemas.openxmlformats.org/package/2006/relationships/metadata/core-properties": (
        "application/vnd.openxmlformats-package.core-properties+xml",
        "{http://schemas.openxmlformats.org/package/2006/metadata/core-properties}coreProperties"),
}


def possible_setext_title(line):
    """Exclude common blocks that can precede a horizontal rule."""
    if not re.match(r"^ {0,3}[^\s>]", line):
        return False
    title = line.strip()
    # Link and footnote definitions or HTML can start their own blocks.
    if re.match(r"\[[^\]]+\]:|<[/?!A-Za-z]", title):
        return False
    # Empty ATX headings and list items have no title text.
    return not re.fullmatch(r"#{1,6}|[-+*]|[0-9]{1,9}[.)]", title)


def starts_html_block(line, paragraph_start):
    """Common block tags can interrupt prose. Other tags must stand alone at a paragraph boundary."""
    if re.match(r"^ {0,3}</?(?:p|center|div|h[1-6]|ul|ol|dl|summary|section)(?=[ \t/>]|$)", line, re.I):
        return True
    tag = r" {0,3}</?[A-Za-z][A-Za-z0-9-]*(?:[ \t][^<>]*)?/?>[ \t]*"
    return paragraph_start and re.fullmatch(tag, line) is not None


def markdown_blocks(text, *, document, other_headings=False):
    """Yield visible headings and fenced examples, preserving comments inside code."""
    fence = None
    comment = False
    html_block = False
    list_indents = [0]
    # Only check for single-line setext headings at the start of a paragraph.
    paragraph_start = True
    underline = re.compile(r" {0,3}(?:=+|-+)[ \t]*")
    # splitlines() would turn invalid characters inside snippets into newlines.
    source = re.split(r"\r\n|\r|\n", text)
    for index, line in enumerate(source):
        location = f"{document} line {index + 1}"
        if fence:
            closing = line.strip(" \t")
            if closing.startswith(fence) and not closing.strip(fence[0]) and not line.startswith("    "):
                if re.match(r" *\t", line):
                    raise RuntimeError(f"{location}: replace tab indentation on the closing fence with 0–3 spaces")
                yield "code", language, "\n".join(lines) + "\n"
                fence = None
                paragraph_start = True
            else:
                lines.append(line)
            continue

        # Track list content columns so dedenting can return to a parent item.
        expanded = line.expandtabs(4)
        was_in_list = len(list_indents) > 1
        if not comment and expanded.strip(" "):
            indent = len(expanded) - len(expanded.lstrip(" "))
            while list_indents[-1] > indent:
                list_indents.pop()
        list_indent = list_indents[-1]

        # GitHub includes the whole closing line in the HTML block.
        stripped = line.lstrip(" \t")
        if not comment and stripped.startswith("<!--"):
            if not re.match(r"^ {0,3}<!--", line):
                raise RuntimeError(f"{location}: move HTML comments outside lists and indent with at most "
                                   "three spaces. Use fenced code to display a literal comment")
            if stripped.startswith(("<!-->", "<!--->")):
                raise RuntimeError(f"{location}: unsupported HTML comment opener. Use <!-- note -->")
            line = stripped[4:]
            comment = True
            comment_location = location
        if comment:
            _, end, tail = line.partition("-->")
            if tail.strip(" \t"):
                raise RuntimeError(f"{location}: move text after --> to a new line")
            comment = not end
            paragraph_start = True
            continue

        if re.match(r"^ {0,3}<(pre|script|style|textarea|div|details|table)(?=[ \t>]|$)", line, re.I):
            raise RuntimeError(f"{location}: raw HTML blocks are unsupported. "
                               "Use Markdown for layout or fenced code for HTML examples")

        # These HTML blocks end at a blank line, even if the tag has already closed.
        if not line.strip(" \t"):
            html_block = False
        elif not list_indent and starts_html_block(line, paragraph_start):
            html_block = True

        # A horizontal rule can resemble a list marker or the title above an underline.
        if re.fullmatch(r" {0,3}([-*_])(?:[ \t]*\1){2,}[ \t]*", line):
            paragraph_start = True
            continue

        # Only an ordered list starting at 1 can interrupt a paragraph.
        item = re.match(r"^ {0,3}(?:[-+*]|([0-9]{1,9})[.)]) +(?=\S)", expanded[list_indent:])
        if item and (paragraph_start or was_in_list or item[1] in (None, "1")):
            list_indent += item.end()
            list_indents.append(list_indent)
        content = expanded[list_indent:]
        quote = re.match(r"^ {0,3}>(?: {0,4}>)* ?", content)
        if quote:
            content = content[quote.end():]
        opening = re.match(r"^ {0,3}(`{3,}|~{3,})(.*)", content)
        if opening and opening[1][0] == "`" and "`" in opening[2]:
            opening = None
        heading = re.match(r"^ {0,3}(#{1,6})[ \t]+(.+)", line.rstrip(" \t"))
        if html_block and (heading or opening):
            raise RuntimeError(f"{location}: leave a blank line after the HTML block")
        if opening:
            if quote:
                raise RuntimeError(f"{location}: put fenced code blocks outside block quotes")
            if list_indent:
                raise RuntimeError(f"{location}: put fenced code blocks outside lists")
            fence, info = opening.groups()
            fence_location = location
            words = info.partition("{")[0].lower().split()
            language = words[0] if words else ""
            lines = []
            continue
        if heading:
            if other_headings or len(heading[1]) <= 2:
                yield "heading", heading[1], re.sub(r"[ \t]+#+$", "", heading[2])
        elif (paragraph_start and not item and index + 1 < len(source)
              and underline.fullmatch(source[index + 1]) and source[index + 1].startswith(" " * list_indent)
              and possible_setext_title(line)):
            if not other_headings:
                raise RuntimeError(f"{location}: unsupported setext heading. "
                                   "Use # for a title, ## for a section or ### for a subsection")
            yield "heading", "setext", line.strip()
        paragraph_start = not line.strip() or bool(heading) or bool(underline.fullmatch(line))
    if fence:
        raise RuntimeError(f"{fence_location}: Unclosed code fence. Indent the closing fence with 0–3 spaces")
    if comment:
        raise RuntimeError(f"{comment_location}: Unclosed HTML comment")


def fenced_blocks(readme, heading, *, document="README.md"):
    """Validate the whole README, collecting examples only from the first matching section."""
    active = False
    result = None
    for kind, label, content in markdown_blocks(readme, document=document):
        if kind == "heading":
            active = result is None and label == "##" and content == heading
            if active:
                result = []
        elif active:
            result.append((label, content))
    if result is None:
        raise RuntimeError(f"{document}: ## {heading} section not found")
    return result


def release_version(changelog, version, tag_date=None):
    pattern = (r"(?:\[v?(\d+\.\d+\.\d+)\]|v?(\d+\.\d+\.\d+))"
               r" +[—-] +(Unreleased|\d{4}-\d{2}-\d{2})")
    releases = []
    previous = None
    seen_standalone = False
    today = datetime.now(timezone.utc).date()
    for kind, level, title in markdown_blocks(changelog, document="CHANGELOG.md", other_headings=True):
        if kind != "heading":
            continue
        match = re.fullmatch(pattern, title)
        standalone = title in ("Unreleased", "[Unreleased]")
        unreleased = standalone or (match and match[3] == "Unreleased")
        if unreleased and (level != "##" or releases):
            raise RuntimeError("Use ## Unreleased before all dated releases")
        if level != "##":
            if match:
                raise RuntimeError(f"Use ## for dated changelog headings: {title}")
            continue
        if standalone:
            if seen_standalone:
                raise RuntimeError("Expected only one standalone ## Unreleased heading")
            seen_standalone = True
            continue
        if not match:
            raise RuntimeError(f"Invalid changelog heading: {title}")
        linked, plain, date = match.groups()
        label = linked or plain
        number = tuple(map(int, label.split(".")))
        if label != ".".join(map(str, number)):
            raise RuntimeError(f"Leading zero in changelog version {label}")
        if previous is not None and number >= previous:
            hint = ". Use ## Unreleased for pending maintenance changes" if not releases else ""
            raise RuntimeError(f"Expected unique descending changelog versions at {label}{hint}")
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
    dependency = examples["xml"].strip(XML_WHITESPACE)
    # Ignore comments for the literal checks, but parse the original snippet below.
    markup = re.sub(r"<!--.*?-->", "", dependency, flags=re.DOTALL)
    if "<?" in markup:
        raise RuntimeError("Omit XML declarations and processing instructions from the Maven dependency")
    if "<!DOCTYPE" in markup or "&" in markup:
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
    if (xml.text or "").strip(XML_WHITESPACE) or any((node.tail or "").strip(XML_WHITESPACE) for node in xml):
        raise RuntimeError("Unexpected text in Maven dependency")
    for child in xml:
        if len(child) or (child.text or "").strip(XML_WHITESPACE) != expected[child.tag]:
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
        if not re.fullmatch(pattern, block, flags=re.ASCII):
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


class DocxTreeBuilder(ET.TreeBuilder):
    def doctype(self, name, pubid, system):
        # Stop before entity expansion, regardless of the XML encoding.
        raise ET.ParseError("DOCTYPE is not allowed in DOCX parts")


def docx_part(archive, name, root_tag=None):
    try:
        root = ET.fromstring(archive.read(name), parser=ET.XMLParser(target=DocxTreeBuilder()))
    except (ET.ParseError, LookupError, ValueError) as error:
        raise RuntimeError(f"Cannot read DOCX part {name}: {error}") from error
    if root_tag is not None and root.tag != root_tag:
        raise RuntimeError(f"Unexpected root element in DOCX part {name}: {root.tag}")
    return root


def check_internal_target(name, target, rel_type, parts):
    if "//" in target or target.endswith("/") or target.startswith("/../"):
        raise RuntimeError(f"Invalid internal relationship target in {name}: {target}")
    # word/_rels/document.xml.rels resolves paths relative to word/document.xml.
    base = posixpath.dirname(posixpath.dirname(name))
    part = posixpath.normpath(posixpath.join(base, target)).lstrip("/")
    if part not in parts:
        raise RuntimeError(f"DOCX relationship in {name} targets missing part {part}")
    if rel_type in RELATED_PARTS:
        expected_type, expected_root = RELATED_PARTS[rel_type]
        media_type, root_tag = parts[part]
        if media_type != expected_type:
            raise RuntimeError(f"Unexpected content type for {part}: {media_type}")
        if root_tag != expected_root:
            raise RuntimeError(f"Unexpected root element in DOCX part {part}: {root_tag}")


def check_relationships(archive, parts):
    main = []
    for name in sorted(parts):
        if not name.lower().endswith(".rels"):
            continue
        rels = docx_part(archive, name, RELATIONSHIPS + "Relationships")
        ids = set()
        for rel in rels:
            rel_type = rel.get("Type", "")
            if rel.tag != RELATIONSHIPS + "Relationship" or not rel_type.strip():
                raise RuntimeError(f"Invalid DOCX relationship in {name}")
            identifier = rel.get("Id", "").strip()
            if not identifier or identifier in ids:
                raise RuntimeError(f"Missing or duplicate relationship Id in {name}")
            ids.add(identifier)
            mode = rel.get("TargetMode", "Internal")
            if mode not in ("Internal", "External"):
                raise RuntimeError(f"Invalid relationship TargetMode in {name}")
            target = rel.get("Target", "")
            if not target.strip():
                raise RuntimeError(f"Missing relationship target in {name}")
            if mode == "Internal":
                check_internal_target(name, target, rel_type, parts)
            elif rel_type in RELATED_PARTS:
                raise RuntimeError(f"External relationship for DOCX supporting part in {name}: {rel_type}")
            if name == "_rels/.rels" and rel_type == OFFICE_DOCUMENT:
                main.append(rel)
    if (len(main) != 1 or main[0].get("TargetMode", "Internal") != "Internal"
            or main[0].get("Target") not in ("word/document.xml", "/word/document.xml")):
        raise RuntimeError("Expected one internal officeDocument relationship to word/document.xml in _rels/.rels")


def check_content_types(archive, parts):
    """Return each part's media type and the root tag of any supporting XML part."""
    types = docx_part(archive, "[Content_Types].xml", CONTENT_TYPES + "Types")
    defaults = {}
    overrides = {}
    for node in types:
        content_type = node.get("ContentType", "").strip()
        if node.tag == CONTENT_TYPES + "Default":
            extension = node.get("Extension", "").strip().lower()
            if not extension or extension in defaults:
                raise RuntimeError(f"Missing or duplicate content type extension: {extension!r}")
            defaults[extension] = content_type
        elif node.tag == CONTENT_TYPES + "Override":
            path = node.get("PartName", "")
            if not path.startswith("/") or path[1:] not in parts:
                raise RuntimeError(f"DOCX content type override names a missing part: {path}")
            if path in overrides:
                raise RuntimeError(f"Duplicate DOCX content type override for {path}")
            overrides[path] = content_type
        else:
            raise RuntimeError(f"Unexpected element in DOCX content types: {node.tag}")

    if defaults.get("rels") != RELS_TYPE:
        raise RuntimeError("Expected one default .rels content type in [Content_Types].xml")
    if overrides.get("/word/document.xml") != MAIN_TYPE:
        raise RuntimeError("Expected one DOCX main document content type for /word/document.xml")

    metadata = {}
    for name in sorted(parts):
        _, dot, suffix = posixpath.basename(name).rpartition(".")
        extension = suffix.lower() if dot else ""
        content_type = overrides.get("/" + name, defaults.get(extension))
        if not content_type:
            raise RuntimeError(f"Missing DOCX content type for {name}")
        # Relationships and the main document have their own structural checks.
        media_type = content_type.partition(";")[0].strip().lower()
        root_tag = None
        if extension == "rels":
            if content_type != RELS_TYPE:
                raise RuntimeError(f"Invalid .rels content type for {name}")
        elif name != "word/document.xml" and (extension == "xml" or media_type.endswith(("+xml", "/xml"))):
            root_tag = docx_part(archive, name).tag
        metadata[name] = (media_type, root_tag)
    return metadata


def check_docx_package(archive):
    names = [entry.filename for entry in archive.infolist() if not entry.is_dir()]
    if len({name.casefold() for name in names}) != len(names):
        raise RuntimeError("Duplicate DOCX part name")
    parts = set(names) - {"[Content_Types].xml"}
    metadata = check_content_types(archive, parts)
    check_relationships(archive, metadata)


def read_document(path):
    if isinstance(path, Path) and not path.is_file():
        raise RuntimeError(f"README example did not create {path}")
    with zipfile.ZipFile(path) as archive:
        check_docx_package(archive)
        document = docx_part(archive, "word/document.xml", W + "document")
    if [node.tag for node in document] != [W + "body"]:
        raise RuntimeError("Unexpected DOCX structure: expected one document body")
    return document


def check_fragment_docx(path):
    body = read_document(path)[0]
    paragraphs = list(body)
    if paragraphs and paragraphs[-1].tag == W + "sectPr":
        paragraphs.pop()
    if len(paragraphs) != 4 or any(p.tag != W + "p" for p in paragraphs):
        raise RuntimeError("Expected four top-level DOCX paragraphs after fragment insertion")
    texts = ["".join(t.text or "" for t in p.iter(W + "t")) for p in paragraphs]
    if texts != ["Before", "Details", "In the middle", "After"]:
        raise RuntimeError(f"Unexpected fragment paragraph order or text: {texts!r}")
    style = paragraphs[1].find(f"{W}pPr/{W}pStyle")
    if style is None or style.get(W + "val") != "Heading2":
        raise RuntimeError("Expected the inserted heading to use Heading2")


def check_docx(path):
    document = read_document(path)
    body = document[0]
    tags = [node.tag for node in body]
    if tags not in ([W + "p"], [W + "p", W + "sectPr"]):
        raise RuntimeError("Expected a single top-level DOCX paragraph and optional section properties")
    if len(list(document.iter(W + "p"))) != 1:
        raise RuntimeError("Expected a single top-level DOCX paragraph")

    # The example has plain text and optional page layout, with no other content.
    allowed = {
        W + "p": (W + "r",),
        W + "r": (W + "t",),
        W + "sectPr": (W + "pgSz", W + "pgMar", W + "cols", W + "docGrid"),
        W + "cols": (W + "col",),
    }
    texts = []
    for node in document.iter():
        if node is not document and node is not body:
            for child in node:
                if child.tag not in allowed.get(node.tag, ()):
                    raise RuntimeError(f"Unexpected DOCX content: {child.tag}")
        value = node.text or ""
        if node.tag == W + "t":
            if value != value.strip(XML_WHITESPACE) and node.get(XML_SPACE) != "preserve":
                raise RuntimeError('DOCX text with edge whitespace requires xml:space="preserve"')
            texts.append(value)
        elif value.strip(XML_WHITESPACE):
            raise RuntimeError("Unexpected DOCX text outside the paragraph's w:t elements")
        if (node.tail or "").strip(XML_WHITESPACE):
            raise RuntimeError("Unexpected DOCX text between elements")
    text = "".join(texts)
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


def fragment_source(readme, usage):
    blocks = fenced_blocks(readme, "Inserting HTML fragments")
    snippet = next((code for lang, code in blocks if lang == "java"), None)
    if not snippet:
        raise RuntimeError("README fragment Java example not found")
    imports = "\n".join(re.findall(r"(?m)^[ \t]*import[ \t]+[^;\n]+;", usage))
    return (imports + "\npublic class FragmentExample {\n"
            "    public static void main(String[] args) throws Docx4JException {\n"
            + snippet + "\n    }\n}\n")


def build_directory(root, pom):
    build = pom.findtext("{*}build/{*}directory", "target").strip().replace("\\", "/")
    build = re.sub(r"^\$\{(?:project\.)?basedir\}(?=/|$)", ".", build)
    if "${" in build:
        raise RuntimeError("Use a literal Maven build directory or a path relative to ${project.basedir}")
    if not build or "\n" in build or "\r" in build:
        raise RuntimeError("Expected a nonempty, single-line Maven build directory")
    if any(char in build for char in "*?["):
        raise RuntimeError("Maven build directory must not contain artifact glob characters (* ? [)")
    return Path(os.path.normpath(root / build))


def check_contract_classpath(root, jar):
    document = "examples/contract/README.md"
    readme = (root / document).read_text(encoding="utf-8")
    blocks = fenced_blocks(readme, "Build and run", document=document)
    assignments = [line for lang, code in blocks if lang == "sh"
                   for line in code.splitlines() if line.startswith("classpath=")]
    if len(assignments) != 1:
        raise RuntimeError(f"{document}: Expected exactly one unindented classpath= line "
                           "in an sh fence under ## Build and run")
    local_jar = Path(os.path.relpath(jar, root)).as_posix()
    expected = f'classpath="target/contract:{local_jar}:$(cat target/runtime-classpath.txt)"'
    if assignments[0] != expected:
        raise RuntimeError(f"{document}: Expected this exact line under ## Build and run: {expected}")


def run_contract(root, work, java_command, diagnostic):
    template = work / "template.docx"
    output = work / "contract.docx"
    original = None

    def run(entry):
        subprocess.run([*java_command, entry, str(work)], cwd=root, check=True, timeout=300)

    try:
        run("CreateTemplate")
        read_document(template)
        original = template.read_bytes()
        run("FillContract")
        if template.read_bytes() != original:
            raise RuntimeError("FillContract modified template.docx")
        read_document(output)
        run("CheckContract")
    except Exception:
        if template.is_file() and (not output.is_file() or template.read_bytes() != original):
            shutil.copyfile(template, diagnostic)
        elif output.is_file():
            shutil.copyfile(output, diagnostic)
        raise


def main(show_build_directory=False):
    root = Path(__file__).resolve().parent.parent
    if not show_build_directory:
        (root / "target" / DIAGNOSTIC).unlink(missing_ok=True)
    pom = ET.parse(root / "pom.xml").getroot()
    build = build_directory(root, pom)
    if show_build_directory:
        print(build)
        return
    diagnostic = build / DIAGNOSTIC
    if build != root / "target":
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
    fragment = fragment_source(readme, example)
    changelog = (root / "CHANGELOG.md").read_text(encoding="utf-8")
    check_installation(readme, changelog, group, artifact, version,
                       release_tag=os.environ.get("RELEASE_TAG"), tag_date=os.environ.get("RELEASE_TAG_DATE"))

    jars = runtime_jars(build / f"{name}.jar", build / "runtime-classpath.txt")
    check_contract_classpath(root, jars[0])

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
        fragment_file = work_dir / "FragmentExample.java"
        fragment_file.write_text(fragment, encoding="utf-8")
        contract = root / "examples" / "contract"
        subprocess.run([javac, "--release", "11", "-encoding", "UTF-8", "-cp", classpath,
                        "-d", work, str(source), str(fragment_file), str(contract / "CreateTemplate.java"),
                        str(contract / "FillContract.java"), str(root / "scripts" / "CheckContract.java")],
                       check=True, timeout=300)
        java_command = [java, "-Djava.awt.headless=true", "-cp", os.pathsep.join((work, classpath))]
        for entry, filename, check in (("Main", "output.docx", check_docx),
                                       ("FragmentExample", "with-fragment.docx", check_fragment_docx)):
            output = work_dir / filename
            output.unlink(missing_ok=True)
            try:
                subprocess.run([*java_command, entry], cwd=work, check=True, timeout=300)
                check(output)
            except Exception:
                if output.is_file():
                    shutil.copyfile(output, diagnostic)
                raise
        run_contract(root, work_dir, java_command, diagnostic)
    note = "" if expected else " (Java version unchecked)"
    print("PASS: installation coordinates and changelog, bytecode <= 55, "
          f"Java 11 compilation and DOCX content for Usage, fragment insertion and contract replacement{note}")


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--build-directory", action="store_true", help="Print the Maven build directory and exit")
    main(show_build_directory=parser.parse_args().build_directory)
