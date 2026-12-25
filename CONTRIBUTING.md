# Contributing to html2openxml

To build and test the library, use **JDK 17 or later** and Maven (3.9 or later recommended). The library targets Java 11
bytecode, but the tests target Java 17 because [JUnit 6](https://junit.org/) requires it.

## Submitting changes

1. In your pull request, link an existing issue or describe the problem and expected behavior.
   Use `Closes #123` only when the change fully resolves the issue.
2. Create a branch from `main`. Keep changes focused and add regression tests for bug fixes.
3. Update the README and [changelog](CHANGELOG.md) for user-visible changes.
   Keep the exact `## Installation` and `## Usage` headings. Under Installation, keep one
   XML dependency and one single-line `implementation` string per Gradle DSL in fenced
   `xml`, `groovy`, and `kotlin` blocks. CI runs the first Java block under Usage.
4. Run the [local checks](#local-checks). Report the results and any checks you skipped.
5. Check that you can contribute the changes under the project's [MIT license](LICENSE).

## Local checks

Run commands from the repository root. For unit tests alone, run `mvn clean test` on JDK 17 or later.

To run all local checks, replace the JDK paths below with your own. Build on JDK 17 or later,
then switch to JDK 11 for the [smoke check](scripts/readme_smoke.py). It requires Python 3
and a full JDK. If `JAVA_HOME` isn't set, the script uses `java` and `javac` from `PATH`.

### POSIX shell

```sh
export JAVA_HOME=/path/to/jdk-17
mvn --batch-mode --no-transfer-progress clean verify \
  org.apache.maven.plugins:maven-dependency-plugin:3.7.0:build-classpath \
  -DincludeScope=runtime -Dmdep.outputFile=target/runtime-classpath.txt &&
  JAVA_HOME=/path/to/jdk-11 python3 scripts/readme_smoke.py
```

### Windows PowerShell

If the Python launcher is unavailable, replace `py -3` with `python` for Python 3.

```powershell
$previousJavaHome = $env:JAVA_HOME
try {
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

- All three installation examples use the POM group and artifact and the latest stable
  `## X.Y.Z` release in the changelog. Stable POM versions must match that release too.
- Every library class has bytecode major version 55 (Java 11) or lower.
- The [Usage example](README.md#usage) compiles with `javac --release 11` and runs in headless
  mode against the packaged JAR and its runtime dependencies. The resulting `output.docx`
  contains exactly one paragraph reading `Hello, world!`.

## Continuous integration

The [workflow](.github/workflows/ci.yml) defines the JDK matrix below. It runs on pull requests, pushes to `main`, tags matching
`v*`, and manual triggers. Each job runs `mvn verify`, builds the runtime classpath, and runs
the smoke check with the JDK listed under **Smoke check runtime**.

| Build JDK | JUnit suite | Smoke check runtime |
| --- | --- | --- |
| JDK 17 | Skipped with `-DskipTests` | JDK 11 after the build |
| JDK 17 | Full suite | JDK 17 |
| JDK 25 | Full suite | JDK 25 |

## Publishing (maintainers)

CI and ordinary `mvn verify` builds need no signing key or publishing credentials.
The `release` profile in [pom.xml](pom.xml) uses the
[Central Portal Maven plugin](https://central.sonatype.org/publish/publish-portal-maven/).

### Before your first release

Configure your GPG signing key. Generate a user token in the Central Portal account settings.
Export the token username as `CENTRAL_TOKEN_USERNAME` and the token password as
`CENTRAL_TOKEN_PASSWORD` in the deployment shell. Keep both values out of the repository.
Add the server ID `central` under `<servers>` in `~/.m2/settings.xml`.

```xml
<server>
  <id>central</id>
  <username>${env.CENTRAL_TOKEN_USERNAME}</username>
  <password>${env.CENTRAL_TOKEN_PASSWORD}</password>
</server>
```

### Release checklist

1. Update the version in `pom.xml`, all three README dependencies, and the changelog heading
   (`## X.Y.Z`). Run the [local checks](#local-checks) and confirm CI passes on the release commit.
2. With JDK 17 or later, run `mvn -Prelease deploy -Dcentral.skipUpload=true -Dgpg.skip=true`.
   This runs tests and builds an unsigned bundle without uploading it.
   Inspect `target/central-publishing/central-bundle.zip`.
3. Tag the release commit as `vX.Y.Z`, push the tag, and wait for tag CI to pass.
4. From a clean checkout of that tag, export the token variables and run `mvn -Prelease deploy`
   to sign and upload the release. Because `autoPublish` is disabled, wait for validation to
   finish, then publish manually in the Central Portal.
5. Confirm that the version is available on Maven Central.
