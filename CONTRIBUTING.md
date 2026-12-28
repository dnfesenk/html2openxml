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

For all checks, use Python 3.8 or later, Maven, JDK 17 or later for the build, and a full
JDK 11, including `javac`, for the [smoke check](scripts/readme_smoke.py). Run commands
from the repository root and replace the example JDK paths with your own. For Java unit
tests alone, run `mvn clean test` on JDK 17 or later.

If `JAVA_HOME` is unset, the script uses `java` and `javac` from `PATH`. Set `EXPECTED_JAVA`
to the intended major version (for example, `11`) to confirm that both tools report it.

### POSIX shell

```sh
python3 -m unittest discover -s scripts -p 'test_readme_smoke.py' &&
JAVA_HOME=/path/to/jdk-17 mvn --batch-mode --no-transfer-progress clean verify \
  org.apache.maven.plugins:maven-dependency-plugin:3.7.0:build-classpath \
  -DincludeScope=runtime -Dmdep.outputFile=target/runtime-classpath.txt &&
  EXPECTED_JAVA=11 JAVA_HOME=/path/to/jdk-11 python3 scripts/readme_smoke.py
```

### Windows PowerShell

We haven't tested these commands on Windows. If the Python launcher is unavailable,
replace `py -3` with `python` and make sure that `python` runs Python 3.8 or later.

```powershell
$previousJavaHome = $env:JAVA_HOME
$previousExpectedJava = $env:EXPECTED_JAVA
try {
    py -3 -m unittest discover -s scripts -p 'test_readme_smoke.py'
    if ($LASTEXITCODE -ne 0) { throw "README tests failed" }
    $env:JAVA_HOME = 'C:\Java\jdk-17'
    mvn clean verify org.apache.maven.plugins:maven-dependency-plugin:3.7.0:build-classpath '-DincludeScope=runtime' '-Dmdep.outputFile=target/runtime-classpath.txt'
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
  55 (Java 11) or lower. It skips module descriptors and overrides for Java versions above 11.
- It compiles the first [Usage example](README.md#usage) with `javac --release 11`, runs
  it in headless mode, and confirms that the only content in the document body is one
  paragraph reading `Hello, world!`.

## Continuous integration

The [workflow](.github/workflows/ci.yml) runs on pull requests, pushes to `main`, tags matching
`v*`, and manual triggers. Each job runs `mvn verify`, builds the runtime classpath, and
sets `EXPECTED_JAVA` for the smoke check. The Java 17 job runs the
[Python tests](scripts/test_readme_smoke.py) before Maven. On `v*` tags, the smoke check
also requires the tag to match the release version in the POM, all three README dependencies
and a dated changelog heading. To check a proposed tag locally, set `RELEASE_TAG=vX.Y.Z`
when running the smoke check.

| Smoke check runtime | Build JDK | JUnit suite | Python tests |
| --- | --- | --- | --- |
| Java 11 | JDK 17 | Skipped with `-DskipTests` | Skipped |
| Java 17 | JDK 17 | Full suite | Run |
| Java 25 | JDK 25 | Full suite | Skipped |

CI compiles the example with `javac`. It does not exercise the Maven or Gradle launch commands.
If DOCX validation fails, check the job's test reports artifact for `failed-readme-output.docx`.

## README example conventions

Use top-level `## Installation` and `## Usage` headings and fenced code blocks outside lists.
The checker does not support setext headings or list nesting. Keep the first Java example
under Usage in the default package with a public class named `Main`.

Installation must contain exactly three fenced examples.

- The `xml` block must contain a single `dependency` with only `groupId`, `artifactId`, and
  `version` children. Omit XML attributes.
- Both Gradle examples must contain only `repositories { mavenCentral() }` followed by
  `dependencies { ... }`. Keep the exact declaration and quotes for each DSL.
  - In `groovy`, use `implementation 'group:artifact:version'`.
  - In `kotlin`, use `implementation("group:artifact:version")`.

All three examples must use the POM's `groupId` and `artifactId`. List changelog versions
once each in descending numeric order as `## X.Y.Z — YYYY-MM-DD` using the UTC tag date.
Use `Unreleased` instead of a date for pending changes. Omit leading zeros and future dates.

The README must use the highest dated version in the POM's `X.Y` series. The POM version
must match it or be a newer `X.Y.Z-SNAPSHOT`. For a snapshot on a new minor line, use the
highest dated version below it with the same major. For example, `2.4.0-SNAPSHOT` can use
`2.3.1` even after `3.0.0` ships. A snapshot starting a new major must follow the highest
dated release overall and the README must use that release.

## Publishing (maintainers)

CI and ordinary `mvn verify` builds need no signing key or publishing credentials.
The `release` profile in [pom.xml](pom.xml) uses the
[Central Portal Maven plugin](https://central.sonatype.org/publish/publish-portal-maven/).

### Before your first release

Configure your GPG signing key. Generate a user token in the Central Portal account settings.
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

1. On a release branch, set `pom.xml` and all three README dependencies to `X.Y.Z`.
   **Before tagging**, commit these changes with the changelog heading `## X.Y.Z — YYYY-MM-DD`.
   Use the UTC calendar date on which you create the tag (`date -u +%Y-%m-%d`). A local date
   ahead of UTC will fail the future-date check. Run the [local checks](#local-checks).
   Wait until the artifact is available on Maven Central before merging into `main`.
2. In the deployment shell with JDK 17 or later, check that both token variables are exported
   before the signed dry run. This command checks for missing values without printing them.
   It skips the upload, so it cannot authenticate the token.

   ```sh
   python3 -c '
   import os
   for name in ("CENTRAL_TOKEN_USERNAME", "CENTRAL_TOKEN_PASSWORD"):
       if not os.environ.get(name, "").strip():
           raise SystemExit(f"Missing or empty {name}")
   ' && mvn -Prelease deploy -Dcentral.skipUpload=true
   ```

   Stop on any failure. Confirm that Maven created a fresh bundle and skipped the upload.
   Maven's offline mode (`-o`) skips bundle creation. Check `target/central-publishing/central-bundle.zip`
   for the POM, library, sources and Javadoc JARs and their `.asc` signatures.
3. Recheck the UTC date. If it changed, update the heading, commit and repeat the checks
   and signed dry run. Tag the verified commit as `vX.Y.Z`, push the tag and wait for tag CI
   to pass. If a fix requires a new commit, follow [Abandoned tags](#abandoned-tags).
4. From a clean checkout of that tag with the token variables exported, run
   `mvn -Prelease deploy` to sign and upload the release. Wait for validation.
   If validation fails, drop the failed deployment in the Portal and fix the cause.
   If the fix requires a new commit, follow [Abandoned tags](#abandoned-tags).
5. Because `autoPublish` is disabled, publish manually in the Central Portal after validation.
   Verify that Maven Central serves both the POM and JAR.
6. Merge the release branch with a merge commit to preserve the tag. Run
   `git fetch origin main --tags` and `git merge-base --is-ancestor vX.Y.Z origin/main`
   to confirm that the tagged commit is on `main`.
7. Create a GitHub release from the existing tag with the corresponding changelog notes.
8. In a follow-up change, set the POM to the next development version (`X.Y.Z-SNAPSHOT`).
   Leave the README dependencies at the published version.

### Abandoned tags

Leave the original tag intact. Never move, delete or reuse it, and never create a GitHub
release for it. Mark it in the release pull request or tracking issue with
`Abandoned vX.Y.Z`, the reason and the replacement tag. Move the notes to the new version,
remove the abandoned changelog heading and restart the checklist with the new version and tag.
