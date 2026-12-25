# Contributing to html2openxml

Use **JDK 17 or later** and Maven (3.9 or later recommended). The library targets Java 11
bytecode, but the tests target Java 17 because [JUnit 6](https://junit.org/) requires it.

## Submitting changes

1. Link an existing issue or describe the problem and expected behavior in your pull request.
2. Create a branch from `main`. Keep changes focused and add regression tests for bug fixes.
3. Update the README and [changelog](CHANGELOG.md) for user-visible changes.
4. Run the [local checks](#local-checks). Include results and any skipped checks in the pull request.
   Use `Closes #123` only for issues the change resolves.
5. Check that you can contribute the changes under the project's [MIT license](LICENSE).

## Local checks

Run commands from the repository root. For unit tests alone, run `mvn clean test` on JDK 17 or later.

The [smoke check](scripts/readme_smoke.py) needs Python 3 and a full JDK. It verifies that every
library class has bytecode major version 55 (Java 11) or lower. Keep the exact `## Usage` heading
in the [README](README.md#usage). The script compiles the first Java block there with
`javac --release 11`, runs `Main` in headless mode against the packaged JAR and its runtime
dependencies, and checks that `output.docx` contains one paragraph and exactly `Hello, world!`.

For the full build, replace the example JDK paths below with your own. Build on JDK 17 or later,
then switch to JDK 11 for the smoke check. Without `JAVA_HOME`, the script uses `java` and
`javac` from `PATH`.

### POSIX shell

```sh
export JAVA_HOME=/path/to/jdk-17
mvn --batch-mode --no-transfer-progress clean verify \
  org.apache.maven.plugins:maven-dependency-plugin:3.7.0:build-classpath \
  -DincludeScope=runtime -Dmdep.outputFile=target/runtime-classpath.txt
JAVA_HOME=/path/to/jdk-11 python3 scripts/readme_smoke.py
```

### Windows PowerShell

```powershell
$env:JAVA_HOME = 'C:\Java\jdk-17'
mvn clean verify org.apache.maven.plugins:maven-dependency-plugin:3.7.0:build-classpath '-DincludeScope=runtime' '-Dmdep.outputFile=target/runtime-classpath.txt'
$env:JAVA_HOME = 'C:\Java\jdk-11'
py -3 scripts/readme_smoke.py
$env:JAVA_HOME = 'C:\Java\jdk-17'
```

## Continuous integration

[GitHub Actions](.github/workflows/ci.yml) runs on pull requests, pushes to `main`, tags matching
`v*`, and manual triggers. Each job runs `mvn verify`, builds the runtime classpath, and runs
the smoke check with the JDK in the last column.

| Build JDK | JUnit suite | README example runtime |
| --- | --- | --- |
| JDK 17 | Skipped with `-DskipTests` | JDK 11 after the build |
| JDK 17 | Full suite | JDK 17 |
| JDK 25 | Full suite | JDK 25 |

## Publishing (maintainers)

CI and ordinary `mvn verify` builds need no signing key or publishing credentials.
The `release` profile in [pom.xml](pom.xml) uses the
[Central Portal Maven plugin](https://central.sonatype.org/publish/publish-portal-maven/).

1. Update the version in `pom.xml`, all three README dependency examples, and the changelog.
   Run the [local checks](#local-checks) and confirm CI passes for the release commit.
2. With `JAVA_HOME` set to JDK 17 or later, run the tests and build an unsigned bundle locally
   with `mvn -Prelease deploy -Dcentral.skipUpload=true -Dgpg.skip=true`.
   Inspect `target/central-publishing/central-bundle.zip`. This command skips upload.
3. Configure your GPG signing key. Generate a user token in the Central Portal account settings.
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

4. Run `mvn -Prelease deploy` to sign and upload the release. Wait for validation and publish
   the validated deployment manually in the Central Portal because `autoPublish` is disabled.
5. Confirm the version is available on Maven Central and tag the release commit as `vX.Y.Z`.
