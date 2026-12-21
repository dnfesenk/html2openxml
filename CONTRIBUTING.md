# Contributing to html2openxml

Use Maven and **JDK 17 or later** to build and test the library. The library targets Java 11
bytecode. The tests target Java 17 because [JUnit 6](https://junit.org/) requires Java 17 or later.

Run the unit tests from the repository root with `mvn clean test`.

## Continuous Integration

To run the full build and check the [README example](README.md#usage), set `JAVA_HOME` to
your build JDK and run these commands from the repository root. The smoke check requires Python 3
and a full JDK with `javac`.

```sh
mvn --batch-mode --no-transfer-progress clean verify \
  org.apache.maven.plugins:maven-dependency-plugin:3.7.0:build-classpath \
  -DincludeScope=runtime -Dmdep.outputFile=target/runtime-classpath.txt
python3 scripts/readme_smoke.py
```

To check the Java 11 runtime locally, run the Maven command on JDK 17 or later, then set
`JAVA_HOME` to JDK 11 before running the Python command.

[The smoke check](scripts/readme_smoke.py) verifies that every class in the packaged library
has a bytecode major version of 55 or lower. It compiles the first Java block under `## Usage`
with `javac --release 11`, runs `Main` against the packaged JAR and its runtime dependencies,
and checks that `output.docx` contains exactly `Hello, world!` as document text.

The [GitHub Actions workflow](.github/workflows/ci.yml) runs on pull requests, pushes to `main`,
tags matching `v*` and manual runs. Each job runs Maven verification, builds the runtime classpath
and checks the README example on the indicated runtime.

| README runtime | Build JDK | JUnit suite |
| --- | --- | --- |
| Java 11 | JDK 17 | Skipped with `-DskipTests` |
| Java 17 | JDK 17 | Full suite |
| Java 25 | JDK 25 | Full suite |

The Java 11 job switches to JDK 11 after the build to compile and run the example.
CI runs without the release profile or publishing credentials.

## Publishing

Releases use the [Sonatype Central Portal Maven plugin](https://central.sonatype.org/publish/publish-portal-maven/)
through the `release` profile in [pom.xml](pom.xml). For a signed deployment, configure a local
GPG signing key and add a server entry for your Portal token under `<servers>` in your Maven
`settings.xml`. Keep credentials out of the repository.

```xml
<server>
  <id>central</id>
  <username>${env.CENTRAL_TOKEN_USERNAME}</username>
  <password>${env.CENTRAL_TOKEN_PASSWORD}</password>
</server>
```

To build a local bundle without signing or uploading, run the following command.

```sh
mvn -Prelease deploy -Dcentral.skipUpload=true -Dgpg.skip=true
```

For a signed deployment, run `mvn -Prelease deploy`. This uploads the bundle for validation.
Because `autoPublish` is disabled, complete publication in the Central Portal.
Normal `mvn verify` builds require neither publishing credentials nor a GPG key.
