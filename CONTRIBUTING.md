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
python3 -B -m unittest discover -s scripts &&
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
    py -3 -B -m unittest discover -s scripts
    if ($LASTEXITCODE -ne 0) { throw "Python tests failed" }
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
`v*` or `[0-9]*`, and manual triggers. Each job runs `mvn verify`, builds the runtime classpath,
and sets `EXPECTED_JAVA` for the smoke check. The Java 17 job runs the Python tests before Maven.

On tag runs, CI requires an annotated `vX.Y.Z` tag. A numeric tag without the `v` also triggers
CI so it fails the name check. The version must match the POM, all three README dependencies
and a dated changelog heading. The heading date must match the tagger's timestamp in UTC.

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
must match it or be a newer `X.Y.Z-SNAPSHOT`. For a new series, the snapshot must follow
the highest dated release overall and the README must use that release. Only when a newer
major has shipped can a new minor use the highest lower release of the same major.
For example, after `3.0.0` ships, `2.4.0-SNAPSHOT` can use `2.3.1` even if `2.5.0` exists.

## Publishing (maintainers)

CI and ordinary `mvn verify` builds need no signing key or publishing credentials.
The `release` profile in [pom.xml](pom.xml) uses the
[Central Portal Maven plugin](https://central.sonatype.org/publish/publish-portal-maven/).

### Before your first release

Configure your GPG signing key and record its full fingerprint. Publish the public key to a
[keyserver supported by Central](https://central.sonatype.org/publish/requirements/gpg/#distributing-your-public-key).
For example, replace `FINGERPRINT` with the full fingerprint in
`gpg --keyserver hkps://keyserver.ubuntu.com --send-keys FINGERPRINT`.
From an empty keyring, run `gpg --keyserver hkps://keyserver.ubuntu.com --recv-keys FINGERPRINT`
and confirm that `gpg --fingerprint FINGERPRINT` shows the same fingerprint.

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
   python3 scripts/check_central.py && mvn -Prelease clean deploy -Dcentral.skipUpload=true
   ```

   The dry run skips upload and cannot authenticate the token. Check its expiration in the
   Portal. If you have a previous deployment ID, you can test authentication by
   [querying its status](https://central.sonatype.org/publish/publish-portal-api/#verify-status-of-the-deployment).
   Keep the authorization header out of logs, command arguments and shell history.

   Confirm that Maven created a fresh bundle and skipped the upload. Maven's offline mode
   (`-o`) skips bundle creation. Extract `target/central-publishing/central-bundle.zip` into
   an empty directory. For the POM and each JAR (library, sources and Javadoc), run
   `gpg --status-fd=1 --verify FILE.asc FILE`. Require a valid signature and compare the
   first fingerprint on each `VALIDSIG` line with the published signing key's full fingerprint.
3. Push the release branch and wait for all three [CI jobs](#continuous-integration) to pass
   on the release commit. Use **Run workflow** on that branch if needed. Confirm that
   `git status --porcelain` is still empty and recheck the UTC date. If the date changed,
   update the heading and commit it. Repeat the checks and signed dry run for any new commit.
   Create an annotated tag on the verified commit with `git tag -a vX.Y.Z -m "Release vX.Y.Z"`,
   push the tag and wait for tag CI to pass. Lightweight tags have no creation timestamp.
   If a fix requires a new commit, follow [Abandoned tags](#abandoned-tags).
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
`Abandoned vX.Y.Z`, the reason and the replacement tag. Move the notes to the replacement
version and include the sentence “vX.Y.Z was tagged but never published.” Remove the abandoned
version's heading and restart the checklist with the new version and tag.
