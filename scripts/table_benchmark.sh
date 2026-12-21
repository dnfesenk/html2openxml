#!/bin/sh
set -eu
cd "$(dirname "$0")/.."

commit=$(git rev-parse HEAD)
git diff --quiet HEAD || commit="$commit-dirty"

mvn --batch-mode --no-transfer-progress clean compile \
  org.apache.maven.plugins:maven-dependency-plugin:3.7.0:build-classpath \
  -DincludeScope=runtime -Dmdep.outputFile=target/runtime-classpath.txt

classpath="target/classes:$(cat target/runtime-classpath.txt)"
javac --release 11 -cp "$classpath" -d target/benchmark scripts/TableConversionBenchmark.java
java -Xms512m -Xmx512m -cp "target/benchmark:$classpath" TableConversionBenchmark "$commit"
