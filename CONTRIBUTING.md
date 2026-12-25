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

## README example conventions

Keep the exact `## Installation` and `## Usage` headings. Installation must contain exactly three fenced examples.

- Use one `xml` block containing a single dependency with only `groupId`, `artifactId`, and `version`.
- In the `groovy` block, include `mavenCentral()` and one `implementation 'group:artifact:version'`.
- In the `kotlin` block, include `mavenCentral()` and one `implementation("group:artifact:version")`.

All three examples must use the POM's `groupId` and `artifactId`. The version is the highest dated
release in the changelog (`## X.Y.Z — YYYY-MM-DD`). An `Unreleased` entry does not count.
The POM version must match that release or specify a newer `X.Y.Z-SNAPSHOT`.

## Local checks

Run commands from the repository root. For unit tests alone, run `mvn clean test` on JDK 17 or later.

Replace the example JDK paths with your own. First run the Python tests for the
[README checker](scripts/test_readme_smoke.py), then build on JDK 17 or later.
Run the [smoke check](scripts/readme_smoke.py) with Python 3 and JDK 11 including `javac`.

### POSIX shell

```sh
python3 -m unittest discover -s scripts -p 'test_readme_smoke.py' &&
JAVA_HOME=/path/to/jdk-17 mvn --batch-mode --no-transfer-progress clean verify \
  org.apache.maven.plugins:maven-dependency-plugin:3.7.0:build-classpath \
  -DincludeScope=runtime -Dmdep.outputFile=target/runtime-classpath.txt &&
  JAVA_HOME=/path/to/jdk-11 python3 scripts/readme_smoke.py
```

### Windows PowerShell

We haven't tested these commands on Windows. If the Python launcher is unavailable,
replace `py -3` with `python` and make sure it runs Python 3.

```powershell
$previousJavaHome = $env:JAVA_HOME
try {
    py -3 -m unittest discover -s scripts -p 'test_readme_smoke.py'
    if ($LASTEXITCODE -ne 0) { throw "README tests failed" }
    $env:JAVA_HOME = 'C:\Java\jdk-17'
    mvn clean verify org.apache.maven.plugins:maven-dependency-plugin:3.7.0:build-classpath '-DincludeScope=runtime' '-Dmdep.outputFile=target/runtime-classpath.txt'
    if ($LASTEXITCODE -ne 0) { throw "Maven verification failed" }
    $env:JAVA_HOME = 'C:\Java\jdk-11'
    py -3 scripts/readme_smoke.py
    if ($LASTEXITCODE -ne 0) { throw "README smoke check failed" }
} finally {
    $env:JAVA_HOME = $previousJavaHome
}
```

### What the smoke check verifies

If `JAVA_HOME` is unset, the script uses `java` and `javac` from `PATH`. Set `EXPECTED_JAVA`
to the intended major version to check both tools. CI sets this variable for each job.

- Base classes in the library and runtime JARs must have bytecode major version 55 (Java 11)
  or lower. The check skips module descriptors and multi-release overrides.
- The [Usage example](README.md#usage) compiles with `javac --release 11` and runs in headless
  mode against the packaged JAR and its runtime dependencies. The resulting `output.docx`
  contains exactly one paragraph reading `Hello, world!`.

CI compiles the example directly. The Maven and Gradle launch commands in the README
remain unverified by CI. Checking availability on Maven Central is a manual release step.

## Continuous integration

The [workflow](.github/workflows/ci.yml) defines the JDK matrix below. It runs on pull requests, pushes to `main`, tags matching
`v*`, and manual triggers. Each job runs `mvn verify`, builds the runtime classpath, and runs
the smoke check with the JDK listed under **Smoke check runtime**.

| Python checker tests before Maven | Build JDK | JUnit suite | Smoke check runtime |
| --- | --- | --- | --- |
| Skipped | JDK 17 | Skipped with `-DskipTests` | JDK 11 after the build |
| Full suite | JDK 17 | Full suite | JDK 17 |
| Skipped | JDK 25 | Full suite | JDK 25 |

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

1. On a release branch, set the version in `pom.xml`, all three README dependencies, and
   the dated changelog heading. Run the [local checks](#local-checks). Don't merge the branch
   into `main` until the artifact is available on Maven Central.
2. With JDK 17 or later, run `mvn -Prelease deploy -Dcentral.skipUpload=true -Dgpg.skip=true`.
   Inspect the unsigned bundle at `target/central-publishing/central-bundle.zip`.
3. Tag the release commit as `vX.Y.Z`, push the tag, and wait for tag CI to pass.
4. From a clean checkout of that tag, export the token variables and run `mvn -Prelease deploy`
   to sign and upload the release. Wait for validation.
   - If validation fails, drop the failed deployment in the Portal and fix the cause.
     If the fix needs a new commit, use a new version and tag. Remove the abandoned
     dated heading and move its notes to the new release. Update the POM and README
     and repeat the checks. Leave existing tags intact.
5. Because `autoPublish` is disabled, publish manually in the Central Portal after validation.
   Verify that Maven Central serves both the POM and JAR before merging. Use a merge commit
   to preserve the tagged commit, then run `git fetch origin main --tags` and
   `git merge-base --is-ancestor vX.Y.Z origin/main` to confirm it is on `main`.
6. In a follow-up change, set the POM to the next development version (`X.Y.Z-SNAPSHOT`).
   Leave the README dependencies at the published version.
