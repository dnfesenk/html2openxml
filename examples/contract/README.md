# Fill a Word contract with HTML

**Unreleased.** Build this checkout to try `replaceContentControl`. The published
2.3.0 JAR lacks this API. Use the locally built JAR even if the filenames match.

[FillContract.java](FillContract.java) loads an existing lighting survey agreement,
fills two Rich Text Content Controls and saves a separate copy. The template owns
the company letterhead, title, introduction, signature lines and footer. The HTML
supplies the editable clauses and fees for this project. Both companies are fictitious.

| Word Tag | Word Title | HTML input |
| --- | --- | --- |
| `contract_terms` | Service terms | [Scope, numbered obligations and checklist link](terms.html) |
| `payment_schedule` | Fees and dates | [Invoice terms and milestone table](payments.html) |

## Build and run

Use a POSIX shell from the repository root. Keep the same shell for all steps.
You need Maven (3.9 recommended) and JDK 17 or later for the build. The example
compiles for Java 11. Maven may download plugins and dependencies on the first
build. All document inputs are local. The converter stores the example.org link
without opening it.

### 1. Package the library and resolve its runtime dependencies

```sh
mvn --batch-mode --no-transfer-progress clean verify \
  org.apache.maven.plugins:maven-dependency-plugin:3.7.0:build-classpath \
  -DincludeScope=runtime -Dmdep.outputFile=target/runtime-classpath.txt
```

### 2. Compile the example against the local JAR

```sh
mkdir -p target/contract
classpath="target/contract:target/html2openxml-2.3.0.jar:$(cat target/runtime-classpath.txt)"
javac --release 11 -encoding UTF-8 -cp "$classpath" -d target/contract examples/contract/*.java
```

### 3. Generate the blank agreement

```sh
java -cp "$classpath" CreateTemplate target/contract
```

Open `target/contract/template.docx` to see the two prompts between the introduction
and signatures. [CreateTemplate.java](CreateTemplate.java) uses docx4j to build
this A4 document and define its Word styles. Skip this command if you already
have a template. Copy it to `target/contract/template.docx` after building.

### 4. Fill both controls

```sh
java -cp "$classpath" FillContract target/contract
```

Open **`target/contract/contract.docx`**. Edit the HTML and rerun just step 4 to
regenerate the filled copy. The original `template.docx` stays unchanged.
Keep any files you want to retain outside `target/`. Maven's `clean` deletes it,
and rerunning step 3 overwrites the generated template.

## Create the controls in Microsoft Word

In desktop Word for Windows, start with a copy of your agreement in `.docx` format.

1. [Enable the Developer tab](https://support.microsoft.com/en-us/word/show-the-developer-tab-in-word)
   under **File → Options → Customize Ribbon → Main Tabs**.
2. Turn on **Home → ¶**. In the main body, between the introduction and signatures,
   put a prompt such as `[Insert service terms]` on its own paragraph. Keep it
   outside tables, text boxes and other controls.
3. Select the **entire paragraph including its final ¶**. Choose
   **Developer → Controls → Rich Text Content Control**. Selecting only the words
   can create an inline control. The converter needs a block that wraps the paragraph.
4. Select the control and open **Developer → Properties**. Set **Tag** to
   `contract_terms` and **Title** to `Service terms`. Leave both locking options
   and the option to remove the control after editing unchecked.
5. Repeat with a separate paragraph below the first control. Use Tag
   `payment_schedule` and Title `Fees and dates`. Save and close the document.

**Tag** is the exact lookup key, including capitalization and spaces. **Title**
is the label Word shows to editors. You can translate the title without changing
the Java code. See Microsoft's [guide to content controls](https://support.microsoft.com/en-us/word/about-content-controls).

If a tag looks right but lookup fails, inspect `word/document.xml` inside a copy
of the DOCX ZIP archive. A block-level `w:sdt` is a direct child of `w:body`.
Its `w:sdtContent` contains a `w:p`. An inline `w:sdt` sits inside a `w:p`.

## Choose the insertion method

| Method | Where the HTML goes |
| --- | --- |
| `convert(html)` | Creates a new Word document. |
| `convert(html, document)` | Appends to the main body, after the signatures in this template. |
| `convertFragment(html, document)` (unreleased) | Returns paragraphs and tables. You choose the insertion point in the same package's main part. |
| `replaceContentControl(document, tag, html)` (unreleased) | Replaces everything inside one matching control in place. The control remains available for future fills. |

Each tag must identify one unlocked, unbound, top-level rich text control.
Missing, blank or duplicate tags and incompatible types such as plain text
are rejected. The search skips inline or nested controls, controls in table
cells, headers and footers. Text tokens such as `{{contract_terms}}` do not match.

Keep section breaks, locked controls and bookmarks referenced from elsewhere
outside the replacement. Keep fields and range markers together. An empty
fragment leaves one empty paragraph. Tables and images use the first section's
width. See the [full replacement rules](../../README.md#replacing-a-word-content-control)
and [supported HTML](../../README.md#supported-html-elements).

If rendering fails, that control keeps its previous content. Earlier successful
calls still apply in memory, and conversion can add package resources even on
failure. The example saves only after both calls succeed.

## Automated checks

After step 1, use Python 3.12 or later and a full JDK to run the repository checks.

```sh
python3 -B -m unittest discover -s scripts
python3 scripts/readme_smoke.py
```

The smoke check compiles and runs all three examples against the packaged JAR.
It generates fresh files in a temporary directory, checks the template bytes
and validates the DOCX packages. [CheckContract](../../scripts/CheckContract.java)
reopens both with docx4j. It compares each control's paragraphs with its HTML
in order, including every list item and table cell, checks the link target and
compares the surrounding document, control properties, header and footer.
These checks expect the supplied example inputs.

## Visual checklist for Word or LibreOffice Writer

Open the two files side by side in print layout. Check the following separately
from the automated tests.

- [ ] Both documents open without a repair prompt. The Northbank header, teal
      rule, title, introduction and confidential footer match.
- [ ] Only the template shows the two bracketed prompts. In the filled copy,
      each section appears once between the introduction and signatures.
- [ ] Each list starts at 1. The checklist link points to `https://example.org/survey`
      and **five business days** is bold.
- [ ] The three milestones fit the page. The fees align on the right and the
      total excluding VAT is **EUR 6,000**.
- [ ] The Signatures heading, company names, lines and roles stay together on
      one page, even when extra clauses push the section onto the next page.
- [ ] In Word, click each filled block and confirm its Tag in **Developer → Properties**.
      Use a copy for editing tests. Other editors may handle Word controls differently.
