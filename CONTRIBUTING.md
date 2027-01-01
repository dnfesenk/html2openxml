# Contributing to html2openxml

To build and test the library, use **JDK 17 or later** and Maven (3.9 or later recommended). The library targets Java 11
bytecode, but the tests target Java 17 because [JUnit 6](https://junit.org/) requires it.

## Submitting changes

1. Create a branch from `main`. Keep changes focused and add regression tests for bug fixes.
2. Update the README and [changelog](CHANGELOG.md) for user-visible changes.
   Follow the [README example conventions](#readme-example-conventions).
3. Run the [local checks](#local-checks).
4. Confirm that you can contribute the changes under the project's [MIT license](LICENSE).
5. In your pull request, link an existing issue, or describe the problem and the expected behavior.
   Use `Closes #123` only when the change fully resolves the issue. Report check results and list any checks you skipped.

## Local checks

The minimum for local checks is **Python 3.12**, the only Python version CI tests.
When discovery finds no tests, `unittest` reports success on older versions of Python
and exits with status 5 starting in Python 3.12.

Use Maven and JDK 17 or later for the build and a full JDK 11, including `javac`,
for the [smoke check](scripts/readme_smoke.py). Run commands
from the repository root and replace the example JDK paths with your own. For Java unit
tests alone, run `mvn clean test` on JDK 17 or later.

If `JAVA_HOME` is unset, the script uses `java` and `javac` from `PATH`. Set `EXPECTED_JAVA`
to a major version of 11 or later (for example, `11`) to confirm that both tools report it.
If `EXPECTED_JAVA` is unset or blank, the script warns for each tool and marks the version
as unchecked on the `PASS` line. In this mode it still rejects detected versions below 11,
including legacy `1.8` output, but continues with a warning if it cannot recognize the version.

### POSIX shell

```sh
python3 -c 'import sys; sys.version_info >= (3, 12) or sys.exit("Use Python 3.12 or later")' &&
python3 -B -m unittest discover -s scripts &&
JAVA_HOME=/path/to/jdk-17 mvn --batch-mode --no-transfer-progress clean verify \
  org.apache.maven.plugins:maven-dependency-plugin:3.7.0:build-classpath \
  -DincludeScope=runtime '-Dmdep.outputFile=${project.build.directory}/runtime-classpath.txt' &&
  EXPECTED_JAVA=11 JAVA_HOME=/path/to/jdk-11 python3 scripts/readme_smoke.py
```

### Windows PowerShell

We haven't tested these commands on Windows. If the Python launcher is unavailable,
replace `py -3` with `python` throughout.

```powershell
$previousJavaHome = $env:JAVA_HOME
$previousExpectedJava = $env:EXPECTED_JAVA
try {
    py -3 -c 'import sys; sys.exit(sys.version_info < (3, 12))'
    if ($LASTEXITCODE -ne 0) { throw "Use Python 3.12 or later" }
    py -3 -B -m unittest discover -s scripts
    if ($LASTEXITCODE -ne 0) { throw "Python tests failed" }
    $env:JAVA_HOME = 'C:\Java\jdk-17'
    mvn clean verify org.apache.maven.plugins:maven-dependency-plugin:3.7.0:build-classpath '-DincludeScope=runtime' '-Dmdep.outputFile=${project.build.directory}/runtime-classpath.txt'
    if ($LASTEXITCODE -ne 0) { throw "Maven verification failed" }
    $env:JAVA_HOME = 'C:\Java\jdk-11'
    $env:EXPECTED_JAVA = '11'
    py -3 scripts/readme_smoke.py
    if ($LASTEXITCODE -ne 0) { throw "README smoke check failed" }
} finally {
    $env:JAVA_HOME = $previousJavaHome
    $env:EXPECTED_JAVA = $previousExpectedJava
}
```

### What the smoke check verifies

- The check compares the installation examples with the POM and changelog using the
  [README example conventions](#readme-example-conventions).
- It checks bytecode in the library JAR and its runtime dependency JARs for major version
  55 (Java 11) or lower. It checks the library's module descriptor and skips dependency
  module descriptors. Multi-release overrides above Java 11 are skipped.
- It compiles the first [Usage example](README.md#usage) with `javac --release 11`, runs
  it in headless mode, and checks the DOCX relationships and their internal targets.
  Every part must have a content type. XML parts must be well-formed and omit DOCTYPE
  declarations. The checker compares the content type and XML root of supporting
  parts such as styles and settings with their relationship types.
  The body must contain one plain paragraph reading `Hello, world!`
  and may end with page layout properties. If a text node starts or ends with a space,
  use `xml:space="preserve"`.
- It compiles and runs the [fragment example](README.md#inserting-html-fragments)
  with the imports from Usage. It checks the DOCX package, the four paragraphs
  in order and the `Heading2` style on the inserted heading.
- It checks the [contract example](examples/contract/) classpath against the local
  JAR name from the POM, including any `-SNAPSHOT` suffix. It runs the example with
  a temporary output directory and checks that the template file stays unchanged.
  [CheckContract](scripts/CheckContract.java)
  reopens both files with docx4j and checks the two controls, HTML content, list,
  table, link and surrounding contract, including the header and footer.

## Continuous integration

The [workflow](.github/workflows/ci.yml) runs on pull requests, pushes to `main`, tags matching
`v*` or `[0-9]*`, and manual triggers. All jobs use the [minimum Python version](#local-checks).
The `Python checker tests` job runs the README and release checker tests independently of Maven.
Each Java job runs `mvn verify`, builds the runtime classpath and sets `EXPECTED_JAVA`
for the smoke check.

On tag runs, CI requires an annotated `vX.Y.Z` tag. A numeric tag without the `v` also triggers
CI and fails tag validation. The version must match the POM, all three README dependencies
and a dated changelog heading. The heading date must match the tagger's timestamp in UTC.
For local checks, supply `RELEASE_TAG` and `RELEASE_TAG_DATE` together or leave both unset.

| Smoke check runtime | Build JDK | JUnit suite |
| --- | --- | --- |
| Java 11 | JDK 17 | Skipped with `-DskipTests` |
| Java 17 | JDK 17 | Full suite |
| Java 25 | JDK 25 | Full suite |

CI compiles all three examples with `javac`. It does not exercise the Maven or Gradle launch commands.
If execution or DOCX validation fails after the example creates a file, look for
`failed-readme-output.docx` in the job's test reports artifact. Each smoke run clears
the default `target/` copy before reading the POM and the configured copy once its
location is known. Run `python3 scripts/readme_smoke.py --build-directory` to print
that location without deleting the file. Use a literal build directory or a path
starting with `${project.basedir}/` or `${basedir}/`. Avoid artifact glob characters
(`*`, `?`, `[`) in the path.

## README example conventions

The smoke checker scans the full text of [README.md](README.md),
[examples/contract/README.md](examples/contract/README.md) and [CHANGELOG.md](CHANGELOG.md)
for the same limited Markdown subset. It flags common unsupported forms, but it
cannot detect every case.

- In the main README, use top-level `## Installation`, `## Usage` and `## Inserting HTML fragments`
  headings. In the contract README, keep `## Build and run`. In both READMEs, the next
  `#` or `##` heading ends the section. Use `###` for subsections.
  Setext headings (underlined with `=` or `-`) are unsupported. The checker only
  flags simple single-line titles.
- Keep code blocks outside lists and block quotes. Open a fence with at least three
  backticks or tildes and a language name. Close it with at least as many of the same character.
  Indent fences with zero to three spaces. Tab-indented closing fences are unsupported.
- Keep block comments outside lists. Start them with `<!--` after at most three
  spaces. Avoid `<!-->`, `<!--->` and openers indented by four or more spaces.
  Leave only spaces or tabs after `-->` on its line. GitHub treats the rest of that
  line as part of the HTML block, so start any following Markdown on a new line.
- Use Markdown for layout and fenced code for HTML examples. The checker rejects
  raw HTML blocks starting with `<pre>`, `<script>`, `<style>`, `<textarea>`, `<div>`,
  `<details>` or `<table>`. Leave a blank line after other raw HTML blocks so
  GitHub renders the following headings and examples as Markdown.

Keep the first Java example under Usage in the default package with a public class
named `Main`. The first Java block under Inserting HTML fragments runs inside a
method that declares `throws Docx4JException` and must write `with-fragment.docx`.

In the contract README, put exactly one unindented `classpath=` line in a fenced
code block labeled `sh` under `## Build and run`. Use this exact form, replacing
`X.Y.Z` with the local POM version, including any `-SNAPSHOT` suffix.

```sh
classpath="target/contract:target/html2openxml-X.Y.Z.jar:$(cat target/runtime-classpath.txt)"
```

Installation must contain exactly three fenced examples.

- The `xml` block must contain a single `dependency` with only `groupId`, `artifactId`, and
  `version` children. Use literal coordinates and omit attributes, XML declarations,
  processing instructions, DOCTYPE declarations and entity references. XML comments
  are allowed. Use ordinary spaces or tabs for indentation and avoid nonbreaking spaces.
- Both Gradle examples must contain only `repositories { mavenCentral() }` followed by
  `dependencies { ... }`. Keep the exact declaration and quotes for each DSL.
  - In `groovy`, use `implementation 'group:artifact:version'`.
  - In `kotlin`, use `implementation("group:artifact:version")`.

All three examples must use the POM's `groupId` and `artifactId`. List changelog versions
once each in descending numeric order as `## X.Y.Z — YYYY-MM-DD` using the UTC tag date.
For pending changes, put a single `## Unreleased` heading before all dated releases.
Use this form on maintenance branches where a higher version has already shipped.
A versioned heading like `## 2.4.0 — Unreleased` also works if it preserves descending
order and precedes every dated release. Omit leading zeros and future dates.

The main README must use the highest dated version in the POM's `X.Y` series. The POM version
must match it or be a newer `X.Y.Z-SNAPSHOT`. For a new series, the snapshot must follow
the highest dated release overall and the README must use that release. Only when a newer
major has shipped can a new minor use the highest lower release of the same major.
For example, after `3.0.0` ships, `2.4.0-SNAPSHOT` can use `2.3.1` even if `2.5.0` exists.

## Publishing (maintainers)

CI and ordinary `mvn verify` builds need no signing key or publishing credentials.
The `release` profile in [pom.xml](pom.xml) uses the
[Central Portal Maven plugin](https://central.sonatype.org/publish/publish-portal-maven/).

### Before your first release

Configure GPG to sign with the **primary key**. [Central cannot verify signatures made
with a signing subkey](https://central.sonatype.org/publish/requirements/gpg/#delete-a-sub-key).
Replace `FINGERPRINT` throughout with the primary key's full uppercase fingerprint without
spaces. Keep the quoted `!` in both Maven signing commands to
[select that exact key](https://www.gnupg.org/documentation/manuals/gnupg/Specify-a-User-ID.html)
even when a signing subkey is available.

Publish the public key to a
[supported keyserver](https://central.sonatype.org/publish/requirements/gpg/#distributing-your-public-key)
with `gpg --keyserver hkps://keyserver.ubuntu.com --send-keys FINGERPRINT`.
Fetch it into a temporary keyring and confirm the displayed fingerprint matches.
The example uses the [system resolver](https://www.gnupg.org/documentation/manuals/gnupg/Dirmngr-Options.html)
to avoid `keyserver receive failed: Invalid argument` observed on macOS.

```sh
(
  set -e
  GNUPGHOME=$(mktemp -d)
  export GNUPGHOME
  trap 'gpgconf --kill all; rm -rf "$GNUPGHOME"' EXIT
  printf '%s\n' standard-resolver > "$GNUPGHOME/dirmngr.conf"
  gpg --keyserver hkps://keyserver.ubuntu.com --recv-keys FINGERPRINT
  gpg --fingerprint FINGERPRINT
)
```

If `--send-keys` fails with the same error, add `standard-resolver` on its own line to
`dirmngr.conf` in your usual GnuPG directory (`gpgconf --list-dirs homedir`). Preserve
the existing settings. Run `gpgconf --kill dirmngr` and retry the upload of the public key.

Generate a user token in the Central Portal account settings.
Export the token username as `CENTRAL_TOKEN_USERNAME` and the token password as
`CENTRAL_TOKEN_PASSWORD` in the deployment shell. Keep both values out of the repository.
Add this `central` server entry under `<servers>` in `~/.m2/settings.xml`.

```xml
<server>
  <id>central</id>
  <username>${env.CENTRAL_TOKEN_USERNAME}</username>
  <password>${env.CENTRAL_TOKEN_PASSWORD}</password>
</server>
```

### Release checklist

Use a POSIX shell at the repository root. Replace `X.Y.Z` and the JDK path below.
Stop on any failure. Wait until Maven Central serves the release before merging into `main`.

1. On a release branch, set `pom.xml` and all three README dependencies to `X.Y.Z`.
   Update the local JAR path in the [contract example](examples/contract/README.md)
   to `target/html2openxml-X.Y.Z.jar`. When releasing the template API, update the
   unreleased labels in both READMEs and the note about the published 2.3.0 JAR.
   **Before tagging**, commit these changes with the changelog heading `## X.Y.Z — YYYY-MM-DD`.
   Use the UTC calendar date on which you create the tag (`date -u +%Y-%m-%d`). The ordinary
   future-date check catches a local date ahead of UTC but misses stale or earlier dates.
   Run the [local checks](#local-checks), then check the proposed tag and date explicitly
   while the JAR and runtime classpath are still available.

   ```sh
   RELEASE_TAG=vX.Y.Z RELEASE_TAG_DATE=$(date -u +%Y-%m-%d) \
     EXPECTED_JAVA=11 JAVA_HOME=/path/to/jdk-11 python3 scripts/readme_smoke.py
   ```

2. Confirm that `git status --porcelain` prints nothing. In the deployment shell with JDK 17
   or later, use the same `~/.m2/settings.xml` for the dry run and upload. The
   [local check](scripts/check_central.py) verifies the `central` entry and checks that both
   referenced variables are exported and nonempty without printing their values.

   ```sh
   python3 scripts/check_central.py &&
     mvn -Prelease clean deploy -Dcentral.skipUpload=true -Dgpg.keyname='FINGERPRINT!'
   ```

   The dry run skips upload and cannot authenticate the token. Check its expiration in the
   Portal. If you have a previous deployment ID, you can test authentication by
   [querying its status](https://central.sonatype.org/publish/publish-portal-api/#verify-status-of-the-deployment).
   Keep the authorization header out of logs, command arguments and shell history.

   Confirm that Maven created a fresh bundle and skipped the upload. Maven's offline mode
   (`-o`) skips bundle creation. Verify the POM and all three JARs against the primary key.

   ```sh
   (
     set -e
     bundle=$(mktemp -d)
     trap 'rm -rf "$bundle"' EXIT
     unzip -q target/central-publishing/central-bundle.zip -d "$bundle"
     base="$bundle/com/denisfesenko/html2openxml/X.Y.Z/html2openxml-X.Y.Z"
     for file in "$base.pom" "$base.jar" "$base-sources.jar" "$base-javadoc.jar"; do
       report=$(gpg --batch --status-fd=1 --verify "$file.asc" "$file")
       signer=$(printf '%s\n' "$report" | awk '$2 == "VALIDSIG" { print $3 }')
       if [ "$signer" != FINGERPRINT ]; then
         echo "Unexpected signer for $file" >&2
         exit 1
       fi
     done
     echo "All signatures verified"
   )
   ```

3. Push the release branch. In **Actions → CI → Run workflow**, select that branch and
   start a manual run. Confirm its full commit SHA matches `git rev-parse HEAD` and wait
   for all [CI jobs](#continuous-integration) to pass. Pull request CI tests the
   [merge commit](https://docs.github.com/en/actions/reference/workflows-and-actions/events-that-trigger-workflows#pull_request)
   and cannot replace this run.

   Confirm that `git status --porcelain` is still empty and `date -u +%Y-%m-%d` matches
   the changelog heading. If the date changed, update the heading and commit it. For any
   new commit, repeat steps 1 and 2, then restart step 3 from the push and manual CI run.

   Create the local annotated tag with `git tag -a vX.Y.Z -m "Release vX.Y.Z"`. **Before
   pushing**, check its type, target commit and UTC date. Substitute the full SHA from the
   passing manual run for `COMMIT_SHA` and the heading date for `YYYY-MM-DD`.

   ```sh
   format='%(objecttype) %(*objectname) %(taggerdate:format-local:%Y-%m-%d)'
   actual=$(TZ=UTC git for-each-ref --format="$format" refs/tags/vX.Y.Z) &&
     test "$actual" = "tag COMMIT_SHA YYYY-MM-DD" && echo "Tag verified"
   ```

   Stop unless you see `Tag verified`. You may delete a tag you have **never pushed** with
   `git tag -d vX.Y.Z` and correct the problem. Once the check passes, push only that tag
   with `git push --no-follow-tags origin refs/tags/vX.Y.Z` and wait for tag CI to pass.
   After the tag is pushed, follow [Abandoned tags](#abandoned-tags) if a fix needs a new commit.
4. From a clean checkout of that tag, recheck the token settings in the upload shell,
   sign and upload the release.

   ```sh
   python3 scripts/check_central.py && mvn -Prelease deploy -Dgpg.keyname='FINGERPRINT!'
   ```

   Maven signs a new bundle for upload. In this checkout, rerun the signature loop from
   step 2 on that bundle with the same primary fingerprint. Require `All signatures verified`
   and successful Portal validation before publishing.
   If either check fails, drop the deployment in the Portal and fix the cause.
   If the fix requires a new commit, follow [Abandoned tags](#abandoned-tags).
5. Because `autoPublish` is disabled, publish manually in the Central Portal after validation.
   Verify that Maven Central serves both the POM and JAR.
6. Merge the release branch with a merge commit to preserve the tag. Run
   `git fetch origin main --tags` and `git merge-base --is-ancestor vX.Y.Z origin/main`
   to confirm that the tagged commit is on `main`.
7. Create a GitHub release from the existing tag with the corresponding changelog notes.
8. In a follow-up change, set the POM to the next development version (`X.Y.Z-SNAPSHOT`).
   Update the [contract example](examples/contract/README.md) classpath to use
   `target/html2openxml-X.Y.Z-SNAPSHOT.jar` and rerun the smoke check after rebuilding.
   Leave the README dependencies at the published version.

### Abandoned tags

Leave the pushed tag `vA.B.C` intact. Never move, delete or reuse it, and never create a
GitHub release for it. Record `Abandoned vA.B.C`, the reason and the replacement tag
`vX.Y.Z` in the release pull request or tracking issue. Move the notes to the replacement
version and include the sentence “vA.B.C was tagged but never published.” Remove the
abandoned version's heading and restart the checklist with the new version and tag.
