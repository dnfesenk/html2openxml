<!-- Verified 2027-01-01 against fe2b7cc. -->

# html2openxml

Java library that converts HTML to Word (DOCX) using jsoup and docx4j. Published to Maven Central.
Library code targets Java 11, tests target Java 17. The roadmap lives in GitHub issues.

## Policy

- Never push to `main`; it only accepts pull requests. Branch as `type/issue-slug`, for example `fix/66-readme-markdown`.
- The maintainer does releases. Never push tags, run `mvn -Prelease deploy` or create GitHub releases.
- Never move, delete or reuse a pushed tag. Follow "Abandoned tags" in `CONTRIBUTING.md`.
- Do not remove or change public or protected signatures in 2.x. Add an overload or deprecate instead.
  Issue #59 tracks the decision on a possible 3.0.

## Where things are

- Opening a pull request or running the full checks: follow `CONTRIBUTING.md`.
- Editing `README.md`, `examples/contract/README.md` or `CHANGELOG.md`: read "README example conventions" in
  `CONTRIBUTING.md` first. `scripts/readme_smoke.py` parses these files, then compiles and runs their Java examples.
- Changing the version: follow "Release checklist" in `CONTRIBUTING.md`.
- Editing `scripts/*benchmark*` or measuring table performance: read `scripts/README.md`.
- Changing handler callbacks, table cells or XPath behavior: read "Custom Tag Handlers" in `README.md`.
  It is the public contract, so update it with the code.
- HTML traversal: `src/main/java/com/denisfesenko/converter/HtmlToOpenXMLConverter.java`.
  Output scoping: `ConversionOutput.java` in the same package.

## Running and verifying

- Iterate with `mvn test -Dtest=ClassName` on JDK 17 or later.
- Before `scripts/readme_smoke.py`, run the full Maven command from "Local checks" in `CONTRIBUTING.md`.
  Plain `mvn clean verify` deletes `target/runtime-classpath.txt`, which the script needs.
- Run the smoke check on JDK 11 with `EXPECTED_JAVA=11`. Without the variable the Java version goes unchecked.

## Reviewing

- Write pull request review results to `pr<number>-review.md` in the repository root, in English. Write each later
  round to a new file (`-v2`, `-v3`) and keep the earlier ones. Never commit these files.
- Start with the PR link, branch, head commit and review method, then a summary that says whether it is ready to merge.
- In later rounds, state next whether each finding from the previous round is fixed.
- Group findings by lens with IDs such as `A1`, `E1` and `V1`. Give each a `file:line`, the problem, how it was
  reproduced or confirmed, and a fix. Do not pad the list; say when a lens found nothing.
- End with the checks that were run and the findings as JSON. Use existing `pr*-review*.md` files as a model.

## Conventions that differ from defaults

- Put pending changelog entries under a single `## Unreleased` heading above all dated releases. Create it if
  missing; never add entries to a released version.
- Register a built-in handler in `TagHandlerFactory`. If it only formats runs, also add it to `BUILT_IN_FORMATTING`
  in `HtmlToOpenXMLConverter`, otherwise it runs as a custom handler.
- Write paragraphs and runs through `RunUtils`, not a cached body list, so output reaches the current fragment or cell.
- Classes in `internal` are public only for cross-package access. Mark them `@hidden` and keep them out of the docs.
- Test changes to DOCX output after saving and reloading. In `converter` tests use `DocxTestSupport.roundTrip`.

## Known pitfalls

- Handler instances are shared between threads. Keep per-conversion state out of their fields.
- An XPath query can rebuild the JAXB tree. Fetch paragraphs and runs again before writing to them.
- The output key is duplicated in `RunUtils`, `ConversionOutput` and `HandlerContext`. Change all three together.
- Never leave the document root cleared. docx4j's `getContent()` then silently reloads the saved document.
