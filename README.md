# html2openxml

Convert HTML to editable Word documents (`.docx`) in Java. In the converted document,
you can navigate by heading, renumber lists, follow links, and edit table cells.
The converter uses [jsoup](https://jsoup.org/) to parse HTML and [docx4j](https://www.docx4java.org/)
to create Word documents.

[Try the live demo](https://html2openxml-demo.herokuapp.com/) to edit sample HTML and download the resulting `.docx` file.

[![Maven Central](https://img.shields.io/maven-central/v/com.denisfesenko/html2openxml)](https://central.sonatype.com/artifact/com.denisfesenko/html2openxml)
[![CI](https://github.com/dnfesenk/html2openxml/actions/workflows/ci.yml/badge.svg)](https://github.com/dnfesenk/html2openxml/actions/workflows/ci.yml)

## Table of Contents

- [Installation](#installation)
- [Usage](#usage)
- [Inserting HTML fragments](#inserting-html-fragments)
- [Filling a Word contract template (unreleased)](examples/contract/)
- [Inline CSS](#inline-css)
- [Attribute Validation](#attribute-validation)
- [Supported HTML Elements](#supported-html-elements)
- [Images](#images)
- [Custom Tag Handlers](#custom-tag-handlers)
- [Limitations](#limitations)
- [Contributing](#contributing)
- [License](#license)

## Installation

The library runs on **Java 11 or later** and is available from
[Maven Central](https://central.sonatype.com/artifact/com.denisfesenko/html2openxml).

[CI](CONTRIBUTING.md#continuous-integration) uses `javac --release 11` to compile the
Usage, fragment and contract examples against the JAR built from the current source. It runs
them with `java` on Java 11, 17, and 25 without using the [Maven or Gradle launch commands](#usage).

The snippets assume a Java project. For Java 11, set
`<maven.compiler.release>11</maven.compiler.release>` in Maven's `<properties>`
with Maven Compiler Plugin 3.6 or later.

In Gradle, apply the Java plugin. To compile and run with JDK 11, use
`java { toolchain { languageVersion.set(JavaLanguageVersion.of(11)) } }` and install
JDK 11 locally or [configure a toolchain resolver](https://docs.gradle.org/current/userguide/toolchains.html#sub:download_repositories)
to download it. To target Java 11 while running on a newer JDK, set
[`options.release = 11`](https://docs.gradle.org/current/userguide/toolchains.html#sec:release-flag-toolchain)
on the `JavaCompile` tasks instead.

<!-- CI checks the xml, groovy, and kotlin dependency blocks under ## Installation. -->

For **Maven**, add this dependency to the project's top-level `<dependencies>` in `pom.xml`.

```xml
<dependency>
  <groupId>com.denisfesenko</groupId>
  <artifactId>html2openxml</artifactId>
  <version>2.3.0</version>
</dependency>
```

For **Gradle** (Groovy DSL), add Maven Central and the dependency to `build.gradle`.

```groovy
repositories {
    mavenCentral()
}

dependencies {
    implementation 'com.denisfesenko:html2openxml:2.3.0'
}
```

For **Gradle** (Kotlin DSL), add the following to `build.gradle.kts`.

```kotlin
repositories {
    mavenCentral()
}

dependencies {
    implementation("com.denisfesenko:html2openxml:2.3.0")
}
```

If you manage repositories in `settings.gradle` or `settings.gradle.kts`, configure
`mavenCentral()` there and omit the project-level `repositories` block.

Before upgrading, check the [changelog](CHANGELOG.md) for compatibility notes.

## Usage

This example converts the HTML paragraph `<p>Hello, world!</p>` into a Word document.
Save it as `src/main/java/Main.java` in your project. Because `Main` is in the
default package, leave out `module-info.java` for this example.

<!-- CI compiles and runs the first Java block under the exact heading ## Usage. -->
```java
import com.denisfesenko.converter.HtmlToOpenXMLConverter;
import org.docx4j.openpackaging.exceptions.Docx4JException;
import org.docx4j.openpackaging.packages.WordprocessingMLPackage;

import java.io.File;

public class Main {
    public static void main(String[] args) {
        String htmlContent = "<html><body><p>Hello, world!</p></body></html>";
        try {
            HtmlToOpenXMLConverter converter = new HtmlToOpenXMLConverter();
            WordprocessingMLPackage wordDocument = converter.convert(htmlContent);

            File outputFile = new File("output.docx");
            wordDocument.save(outputFile);
        } catch (Docx4JException e) {
            e.printStackTrace();
        }
    }
}
```

Using Java 11 or later, run `Main` from your IDE or with your build tool.

- In **Maven**, run `mvn compile org.codehaus.mojo:exec-maven-plugin:3.5.0:java -Dexec.mainClass=Main`.
- In **Gradle**, add the following settings to your build script, merging the plugin into
  any existing `plugins` block. This syntax works in both the Groovy and Kotlin DSLs.

```kotlin
plugins {
    id("application")
}

application {
    mainClass.set("Main")
}
```

Run `./gradlew run` with the Gradle wrapper or `gradle run` with a local installation.

On success, the program saves `output.docx` to its working directory. Open it to see one
editable paragraph that reads **Hello, world!**.

The example catches `Docx4JException` and prints a stack trace, so the process can exit
with status 0 even if conversion or saving fails. For automation, let the exception propagate from `main`.

The Java snippets in later sections are fragments. They assume the imports above and
a method that declares `throws Docx4JException`.

## Inserting HTML fragments

Use `convertFragment` to choose where paragraphs and tables go in an existing
document. This example requires the **unreleased** API. It inserts two blocks
between the original paragraphs.

```java
var converter = new HtmlToOpenXMLConverter();
var target = converter.convert("<p>Before</p><p>After</p>");
var blocks = converter.convertFragment("<h2>Details</h2><p>In the middle</p>", target);
target.getMainDocumentPart().getContent().addAll(1, blocks);
target.save(new File("with-fragment.docx"));
```

Each call returns a new mutable list in document order. Even leading inline text
starts in the fragment, leaving the existing body and its last paragraph unchanged.
Only the empty string skips parsing and returns an empty list without invoking
handlers. Whitespace alone can produce a paragraph containing a space, just as
with `convert`. A comment alone produces no blocks by default, but a custom
`body` handler still runs on the body that jsoup creates. Passing `null` for either
argument throws `NullPointerException`. A package without a main document part
raises `IllegalArgumentException` even for empty input.

The converter sizes table columns from the first section's writable width and
limits embedded images to that width. Without section settings it uses docx4j's
default page dimensions. If the page size omits the width, it uses the default
paper width with the section's margins. A missing width in a later section
doesn't change which section controls layout. Neither fallback adds or edits
section settings. Layout can initialize a new main part's empty document and body.

Insert the blocks only in the **main document part of the same package**. The converter
adds styles, numbering, images and link relationships there as needed. The list holds
mutable JAXB objects. Convert again for a second insertion. If conversion fails or
you decide against inserting the blocks, resources can remain in the package.
Embedded images still count toward the document limit. Discard the package if
you need to undo those changes.

To keep adjacent tables separate in Word, leave a paragraph between them.
After an XPath query, a table can be wrapped in a `JAXBElement`. Use
`org.docx4j.XmlUtils.unwrap(block)` before checking its type.

**Transform the HTML once before calling the converter.** Top-level fragment
rendering bypasses `convert(String, WordprocessingMLPackage)`, but each table cell
calls it, including nested cells. Applying the same transformation in both overrides
can escape or replace cell text repeatedly. See
[handlers in fragments and table cells](#handlers-in-fragments-and-table-cells)
for the temporary body and document metadata rules.

### Replacing a Word content control

[Run the contract example](examples/contract/) to fill two controls with numbered
clauses and a payment table. It includes a template generator, local HTML files
and instructions for creating the controls in Word.

The **unreleased** `replaceContentControl(document, tag, html)` method fills one
Rich Text Content Control directly in the main document body. Use the **Tag** field
in Word's control properties. Matching includes case and spaces and ignores the
title (alias). Nested controls, table cells, headers, footers and inline placeholders
are outside the search.

Before rendering, the converter rejects blank tags, missing or duplicate matches,
data bindings and other control types. Prepare the template as follows.

- Clear both locking options in Word's properties for the target and any controls
  inside it. Even a deletion-only lock (`sdtLocked`) prevents replacement.
  A `w:lock` without a value defaults to unlocked.
- Keep section breaks outside the target. Keep complex fields intact, including
  their separators. Put both ends of each bookmark, comment range, permission
  range, tracked move range or custom XML revision range inside the target or
  both outside. The converter rejects section breaks and unmatched markers
  inside the target. If a revision crosses the boundary, accept or reject
  the change in Word, or adjust the control to include or exclude it entirely.
- Keep the source and destination of a tracked move together, both inside or
  both outside the target. The converter checks each range independently, so
  it can remove a complete source range while leaving the destination outside.
- Replacement removes bookmarks inside the target. Keep bookmarks used by
  cross-references or internal links elsewhere in the document outside the
  target so those references continue to work.

The method calls the public [`convertFragment`](#inserting-html-fragments) and
checks the live target again before replacing its entire content container.
Transform the HTML once and follow the [handler rules](#handlers-in-fragments-and-table-cells).
Handler exceptions propagate unchanged. If rendering fails, the original content
and placeholder state remain intact.

After success, fetch the content list again. The old list is detached. The control
keeps its properties except for the placeholder display flag. The converter leaves
the control's formatting in place without copying it to the new runs. An empty
fragment leaves one empty paragraph.

Tables and images use the first section's width even when the control is in a later
section. The package can retain styles, numbering, images and relationships after
success or failure. Images from earlier replacements still count toward the document
limit, so repeated replacements can reach that limit.

## Inline CSS

Since 2.1.0, the converter supports inline text styles, including styles that rich text editors commonly produce.
This HTML produces a centered paragraph in 12-point purple text with “emphasis” in bold italics.

```html
<p style="text-align:center;color:rebeccapurple;font-size:12pt">
  Regular <span style="font-weight:700;font-style:italic">emphasis</span>
</p>
```

| Property | Supported values |
| --- | --- |
| `color` | `#RGB`, `#RRGGBB`, `rgb(r,g,b)` and the 148 CSS named colors |
| `font-size` | Positive decimal `px` or `pt` values; 16px = 12pt |
| `font-weight` | `normal`, `bold`, and 100–900 in steps of 100; 600 and above become bold |
| `font-style` | `normal`, `italic`, `oblique` (rendered as italic) |
| `text-align` | `left`, `right`, `center`, `justify` on explicit and implicit paragraphs |

Text properties inherit from ancestors, including table and cell styles. An inner declaration
can override an outer one; `normal` clears inherited bold or italic. Semantic tags and CSS are
applied from outer elements to inner elements, with CSS taking priority over the same element's
legacy attributes or semantic formatting. For example, `<b style="font-weight:normal">` is not bold,
while a nested `<b>` inside an element with `font-weight:normal` is bold. Paragraph alignment also
inherits from styled block ancestors; an explicit paragraph `align` overrides inherited alignment,
and a valid `text-align` on that paragraph overrides `align`. Bare text in block elements and
cells also inherits alignment without a `<p>` wrapper. This example centers the text in
the table cell and right-aligns the text in the `<div>`.

```html
<table><tr><td style="text-align:center">Centered cell text</td></tr></table>
<div style="text-align:right">Right-aligned text</div>
```

Text in separate block elements starts separate paragraphs, so alignment does not leak between
adjacent or nested blocks. This also applies when a cell contains only an image, an image before
text, or a leading `<br>`. A `text-align` on an inline `<span>` does not realign the paragraph.

Declarations accept property/value case and surrounding whitespace, and do not require a trailing
semicolon; the last declaration of each property is used. Unsupported values are ignored, preserving
inherited values, in both validation modes. This is a limited parser: external stylesheets, selectors,
`!important`, relative font sizes, font-size keywords and relative weights (`bolder`/`lighter`) are
not supported. Pixel/point sizes are rounded to Word half-points and capped at 3276 half-points
(1638pt), including legacy `<font size>` values. In 2.0.x use `<font color size>`,
`<b>`, `<i>` and `<p align>` instead. The demo supports the formatting described here.

## Attribute Validation

Since 2.1.0, the default converter ignores unknown paragraph
`align` and cell `merge` values while preserving their text and other supported formatting:

```java
var converter = new HtmlToOpenXMLConverter(); // lenient by default
var document = converter.convert("<p align='middle'>Text is preserved</p>");
```

To retain the validation behavior of 2.0.x, enable strict validation. With strict validation,
converting the same `align='middle'` paragraph throws `IllegalArgumentException`.

```java
var converter = new HtmlToOpenXMLConverter(true); // strictValidation
converter.convert("<p align='middle'>Text</p>"); // throws IllegalArgumentException
```

Custom handlers can be combined with either mode using
`new HtmlToOpenXMLConverter(customHandlers, true)` (strict) or
`new HtmlToOpenXMLConverter(customHandlers, false)` (lenient). The existing map-only constructor
is lenient in 2.1.0. The mode applies to built-in paragraph and table handlers, including conversions
inside nested table cells. Custom handlers retain their own validation behavior and their exceptions
are propagated. Standalone `ParagraphHandler()` and `TableHandler()` retain strict behavior;
use their boolean constructors to configure replacements explicitly.

This option only controls unknown `align` and `merge` values. Image validation, resource limits,
custom-handler failures and document-writing errors remain enforced in both modes. Strict mode
does not validate arbitrary HTML or all CSS properties.

## Supported HTML Elements
**html2openxml** supports the following HTML elements:
- `<h1>`–`<h6>` - Word heading paragraphs. Existing heading styles in DOCX templates
  supply the formatting, including styles with localized IDs. Headings containing only
  whitespace, Unicode format characters, or line breaks are skipped. Headings with images,
  horizontal rules, or page breaks (`<pb>`) are retained and can appear blank in Word's
  navigation pane.
- `<p>` - Paragraph; `align="left|right|center|justify"` and `style="text-indent:10px"`
- `<b>`, `<strong>` - Bold
- `<i>`, `<em>` - Italic
- `<u>` - Underline
- `<sub>` - Subscript
- `<sup>` - Superscript
- `<ul>`, `<ol>`, `<li>` - Native Word lists, including nested lists and lists in table cells.
  Ordered lists support `start` and `type="1|a|A|i|I"`. Starts are clamped to zero for decimal lists and to one for alphabetic and Roman lists.
  Malformed or out-of-range starts default to one. Reversed lists currently use ascending
  numbering. Nesting deeper than nine levels stays at the ninth Word level.
  Tables inside list items keep their normal table alignment. A positive `text-indent`
  on the first paragraph of a list item can shift its marker.
- `<a href="…">` - External Word hyperlinks for absolute HTTP, HTTPS, and mailto addresses.
  Spaces and common invalid URL characters are percent-encoded, and internationalized web
  hosts are converted to ASCII. Tabs and line breaks are removed from addresses. Relative URLs,
  fragment-only links, and unsupported schemes remain ordinary text. Link runs reuse the
  template's Hyperlink character style, including localized IDs, unless they already have a
  character style. Explicit inline formatting is preserved.
- `<table>` - Table; percentage `width` and `style="border:none"` for no borders
- `<tr>` - Table Row
- `<td>`, `<th>` - Table cells; `th` does not automatically add bold or centered text
- `<font>` - Text color and size; `size` is measured in pixels, with an optional `px` suffix
- `<span>` - Background colors and, since 2.1.0, inline text styles
- `<hr>` - Horizontal rule
- `<pb>` - Page Break
- `<br>` - Line Break
- `<img>` - Embedded PNG, JPEG or GIF from a Base64 data URI

Inline table/cell `width` percentages and paragraph `text-indent` pixels are parsed independently of
whitespace, property/unit case and a trailing semicolon; the last declaration wins.

Paragraph `align` accepts `left`, `right`, `center` and `justify`. Cells accept the custom
attribute `merge="restart|continue"` for vertical merging. In 2.0.x, unknown values raise
`IllegalArgumentException`. Since 2.1.0, they are ignored by default and rejected only in
[strict mode](#attribute-validation).
Since 2.0.1, these values accept surrounding whitespace and any letter case.
In 2.0.0 they are case-sensitive.

In 2.0.0, borderless tables require the exact substring `border: none;` (case-insensitive).
Since 2.0.1, `border` is parsed like other inline properties, so `border:none`
works without spaces or a trailing semicolon, and the last declaration wins.
This changes conflicting declarations: `border: none; border: 1px solid` is borderless in 2.0.0
but has borders in 2.0.1. See the [2.0.1 release notes](CHANGELOG.md).
Only the value `none` is recognized; `border:0` and `border:none !important` are not supported.
Use a standalone `border:none` declaration (or `border: none;` for 2.0.0).

`<font size="16">` and `<font size="16px">` both mean 16 pixels (12 points), **not** the legacy
HTML font-size scale of 1–7. Use explicit `px` for clarity. In 2.0.x, inline CSS `color`,
`font-size` and `text-align` are not supported; since 2.1.0 see [Inline CSS](#inline-css).

Only first-row cell widths define the table column grid. Place percentage widths on that row;
widths on later rows do not redefine the grid.

Table cells support HTML `rowspan` together with `colspan`. A `rowspan` of zero extends
through the remaining rows in the current row group (`thead`, `tbody` or `tfoot`).
Positive values are capped at 65,534 and stop at the last existing row in the group.
An effective span of more than one row takes precedence over the custom `merge` setting on that cell.
If a `colspan` would overlap an active `rowspan`, the cell moves right to the next available
range of columns, and skipped columns outside the active spans are filled with empty cells.

Table spans follow HTML integer parsing. Leading ASCII whitespace and an optional plus sign are
accepted, and parsing stops at the first character after the digits. For example, `+2` and
`2px` both parse as two. Missing, negative, or unparseable values use a span of one.
For `colspan`, zero also uses one column and values above 1000 are clamped to 1000.
Conversion throws `IllegalArgumentException` if the number of rows multiplied by the widest row's
column count (including spans) exceeds 100,000.

Colors in `<font color>`, `<span style="background-color: ...">` and table cells support
`#RGB`, `#RRGGBB`, `rgb(r, g, b)` and all 148 CSS named colors (case-insensitive).
Unsupported colors are ignored, preserving inherited formatting.

## Images

Since 2.0.0, the library supports inline images from Base64 data URIs, including images in table cells.
Replace `...` with the Base64 data for a PNG to insert a 200-pixel-wide image between “Before” and “after”.

```html
<p>Before <img src="data:image/png;base64,..." width="200" alt="Chart"> after</p>
```

PNG, JPEG (`image/jpeg` or `image/jpg`) and GIF are supported. Base64 whitespace is allowed.
The `width` and `height` attributes accept pixels, including decimal values and an optional `px` suffix.
When one dimension is omitted, the aspect ratio is preserved. Without dimensions, the original pixel size
is used at 96 DPI. Images wider than the writable page area are scaled down proportionally.
The `alt` attribute is stored as the image description.

If an image uses a remote URL, a local path, or an unsupported format, the converter
inserts its `alt` text instead. If `alt` is absent, the converter inserts nothing.
Malformed Base64, unrecognized image bytes or a MIME type that disagrees with the image data cause
`IllegalArgumentException`. Failures while embedding a valid image retain their runtime exception,
or are wrapped in `IllegalStateException` for checked docx4j exceptions.

Embedded images are limited to **10 MiB of decoded bytes per image** and **50 MiB of embedded
image data per document** by default. The document budget counts existing image parts, including
images in table cells and images added by earlier conversions or loaded from DOCX. It counts stored
binary data, not decoded pixels. Each new image is checked against the budget before Base64 decoding;
invalid image data does not consume budget. Failed document operations can leave image parts in the
package, and these parts still count toward the limit. This limit does not make conversion transactional.

For supported Base64 image data URIs, both URI length (including whitespace) and decoded size are
checked before decoding. The URI character limit is twice the padded Base64 length of the per-image
byte limit, plus 128 characters for the header. Unsupported sources, including long URLs and paths,
continue to use `alt` text.

Import `java.util.Map` and `com.denisfesenko.handler.ImageHandler` to override the budgets.
This example allows 5 MiB per image and 20 MiB per document.

```java
var converter = new HtmlToOpenXMLConverter(Map.of("img", new ImageHandler(5 * 1024 * 1024, 20L * 1024 * 1024)));
```

Both limits must be positive. The one-argument constructor changes only the per-image
limit and keeps the default document budget. Oversized inputs raise `IllegalArgumentException`.
Configuring `ImageHandler` this way keeps built-in cell rendering and preserves the XPath
binder. An `ImageHandler` subclass is treated as a custom handler.

## Custom Tag Handlers

To support custom tags, implement `TagHandler` and register your implementation with the converter.
Import `java.util.Map`, `com.denisfesenko.core.TagHandler`, and `org.jsoup.nodes.Node`.

```java
TagHandler customTagHandler = new TagHandler() {
    @Override
    public void handleTag(Node node, WordprocessingMLPackage wordMLPackage) {
        //Custom implementation
    }

    @Override
    public boolean isRepeatable() {
        return true;
    }
};

HtmlToOpenXMLConverter converter = new HtmlToOpenXMLConverter(Map.of("custom-tag", customTagHandler));
```
Legacy repeatable handlers run once per text node, including when the same handler is registered for nested tags.
For example, converting `<custom-tag>Hello</custom-tag>` calls `customTagHandler.handleTag`
once with the `TextNode` containing `Hello`.

Handlers that need inherited properties can override `handleTag(Node, List<Node>, WordprocessingMLPackage)`;
the source elements are provided from outermost to innermost.

The tag name `html2openxml-inherited-style` is reserved for internal cell-style wrappers and
cannot be registered as a custom handler (case-insensitive). These wrappers carry inherited CSS
without invoking user handlers for `div` or re-running handlers from outside a table.

### Handlers in fragments and table cells

Fetch the main part and its current content from the supplied package on each call.
Direct writes, `RunUtils` and nested `convert` calls contribute to the visible fragment
or cell. Writing through a cached reference can change the original document or a
detached body. Allocate bookmark IDs across the entire document, including fragments
awaiting insertion. Use the package from one thread at a time.

- **`convertFragment`**, including on converter subclasses, gives handlers a temporary
  document with the background, `mc:Ignorable` and its namespace bindings. Edits to
  these properties are discarded, including in nested cells. If inserted blocks need
  additional ignorable prefixes, set `mc:Ignorable` and the corresponding namespace
  bindings on the target document itself outside the handler. Use
  `org.docx4j.jaxb.McSourceBindings.set(root, bindings)` with the target's JAXB
  document root and a map of prefixes to namespace URIs. Include existing bindings
  in the map because `set` replaces them.
- **`convert`** on the built-in converter gives cell handlers a temporary document
  with the same properties. It applies edits and removals when a handler returns
  successfully.
- **`convert` on a converter subclass** keeps changes to the background, `mc:Ignorable`
  and its namespace bindings when the cell succeeds, including changes made after
  an XPath query rebuilds the document. If you replace the document root in either
  converter, carry over these properties to keep them.

For layout, the temporary body gets a copy of the **first section's** settings.
Tables and images use the original section's width even within a handler that
edits the copy or adds a section break to the fragment or cell. Edits to the
copy are discarded. Change the target's sections outside handlers and avoid
editing live sections through the shared document model.
If you fill in a missing width on the existing first section, the converter uses
it on the next call without a refresh. For other section changes, or after an XPath
query rebuilds the document tree, call `document.getDocumentModel().refresh()` before
the next conversion. This includes adding a section break to a paragraph after
docx4j cached an empty section list. Without a refresh, cell handlers, tables
and images can still use the default page dimensions.

If a section contains `w:pgSz` without `w:w`, docx4j can fail to build or refresh
its model directly. A failed refresh can leave the cached section list incomplete.
When the target body defines the final section, the converter searches the
original document for the first section if the cache is empty or contains only
a different section. It skips this search while a temporary body is visible.
This search can repeat until a refresh succeeds. The fallback leaves the XML
unchanged. Supply any missing widths and refresh before reading dimensions
directly from docx4j, since its cache can still contain the fallback width.

Every `HtmlToOpenXMLConverter` subclass retains the per-cell body copy, even if it inherits
`convert` unchanged. This lets overrides write directly to the main part. During
`convert`, edits to the original body section can persist. When the first section
is defined in a preceding paragraph, overrides temporarily see a copy of that section
in the body. Edits to this copy or to section settings on a replacement tree,
including one rebuilt by XPath, are discarded.

Adding or replacing the main part in a fragment or cell throws `IllegalStateException`.
If the handler itself throws, its exception propagates. Discard the package after a main
part replacement because restoring the original shortcut cannot undo relationship changes.

Never clear the main document root with `setJaxbElement(null)`. Leaving it cleared raises
`IllegalStateException`. The same check applies when accessing blocks through `RunUtils`,
rendering a table or embedding an image directly, or starting another conversion.
Calling docx4j's `getContent()` directly on a cleared part can
reload the saved document into the fragment or cell before the converter can detect the change.

If a cell fails, the converter restores the enclosing body and omits the unfinished table.
During `convert`, content appended before the table remains. Earlier handlers' changes
to the background and `mc:Ignorable` can also remain, along with styles, numbering,
images and relationships. Those images still count toward the document limit.
Discard the package if you need a rollback.

### XPath queries

The built-in converter preserves the docx4j XPath binder for plain cells and for
instances of the library's built-in handler classes. Running a custom handler in a
fragment or cell resets the binder. Subclasses of handlers count as custom handlers.

Starting with the unreleased fix, every `HtmlToOpenXMLConverter` subclass resets the
binder on entry to and exit from each cell, even if it inherits `convert` unchanged.
Each custom handler starts with a fresh view of the current cell, including
paragraphs added since the previous handler. After the cell returns or throws,
the next query sees the enclosing body again. In 2.3.0, a query with an
existing binder can edit a preceding paragraph instead of the cell with either
value of `refreshXmlFirst`.

After a reset, even a query with `refreshXmlFirst=false` can invalidate references
obtained before conversion. In a cell override, `super.convert()` resets the binder
before returning, so the next query includes paragraphs added during conversion.
Fetch paragraphs and runs again before writing to them. For direct access, read
`wordMLPackage.getMainDocumentPart().getContent()` after `super.convert()`.
Edits through stale references can be lost.

Running XPath in every callback can rebuild the growing fragment or cell on each call. Total
query time can grow quadratically with the number of blocks. For frequent reads,
iterate over the current content list or query once after conversion.

To edit the first paragraph after appending a table, use the paragraph returned by
the new query. This example uses the converter registered above in a method that
declares `throws Exception`.

```java
var document = converter.convert("<p>Summary</p>");
converter.convert("<table><tr><td><custom-tag>cell</custom-tag></td></tr></table>", document);
var main = document.getMainDocumentPart();
var paragraphs = main.getJAXBNodesViaXPath("//w:p", false);
var first = (org.docx4j.wml.P) paragraphs.get(0);
first.getContent().addAll(main.createParagraphOfText(" (updated)").getContent());
```

A docx4j XPath query can rebuild the JAXB document tree. After a query, retrieve the current
paragraph or run again before writing to it. You can append blocks at the end. If a handler
uses XPath in a link or list item, avoid inserting blocks before existing ones, removing blocks
or replacing them. This applies to all handlers in that link or item. These edits can disrupt
link boundaries, image formatting and list numbering. Inside a link, append to the current
paragraph in place. Replacing it with a copy can include earlier text or hyperlinks in the new link.

Repeated queries with `refreshXmlFirst=false` can miss later edits. Calling
`getJAXBNodesViaXPath` twice with `refreshXmlFirst=true` can throw a `NullPointerException` in JAXB.
These limitations apply between binder resets, including repeated queries in a single
handler or on the same side of `super.convert()` in a cell override. When `convert`
appends directly to the document outside a table, handlers and overrides can share
the same binder across calls. Read the current content list directly to see the latest blocks.

## Limitations

- The converter supports a [subset of HTML](#supported-html-elements). Use
  [custom tag handlers](#custom-tag-handlers) to support additional markup.
- The converter reads [CSS](#inline-css) only from inline `style` attributes. It ignores
  `<style>` blocks, class and ID selectors, and external stylesheets. CSS positioning and
  flexbox are unsupported.
- Embed [images](#images) as Base64 data URIs.

## Contributing

Use **JDK 17 or later** to build from source and run the unit tests. See the
[local checks](CONTRIBUTING.md#local-checks) for the full verification steps.

### Continuous integration

See the [CI test matrix and README smoke checks](CONTRIBUTING.md#continuous-integration).

### Publishing

See the [signing setup and release checklist](CONTRIBUTING.md#publishing-maintainers).

## License

html2openxml is released under the [MIT License](LICENSE).
