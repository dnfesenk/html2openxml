#!/usr/bin/env bash
# Check the wrapper's contract without asserting anything about execution speed.
set -euo pipefail
cd "$(dirname "$0")/.."
sh -n scripts/table_benchmark.sh
tmp=$(mktemp -d)
log="$tmp/benchmark.log"
wrapper=./scripts/table_benchmark.sh
# All worktrees and their Git metadata belong to a disposable clone under tmp.
trap 'rm -rf "$tmp"' EXIT

fail() {
  echo "$*" >&2
  exit 1
}

reject() {
  local expected=$1 rc=0
  shift
  "$wrapper" "$@" > "$log" 2>&1 || rc=$?
  if [[ $rc != 2 ]] || ! grep -Fxq "$expected" "$log"; then
    cat "$log" >&2
    fail "Expected exit 2 and '$expected', got exit $rc"
  fi
}

command -v mvn >/dev/null || fail "The smoke test requires mvn on PATH."
for tag in v1.0.0 v2.0.0; do
  git rev-parse -q --verify "refs/tags/$tag^{commit}" >/dev/null ||
    fail "Missing $tag. Run git fetch --tags (add --unshallow for a shallow clone)."
done

bin=${JAVA_HOME:+$JAVA_HOME/bin/}
"${bin}javac" -d "$tmp/test" scripts/BenchmarkWarmup.java scripts/BenchmarkWarmupTest.java
"${bin}java" -cp "$tmp/test" BenchmarkWarmupTest

mkdir "$tmp/empty"
reject 'Usage: ./scripts/table_benchmark.sh [converter-checkout]' ''
reject "Cannot open converter directory: $tmp/missing" "$tmp/missing"
reject "Expected an html2openxml checkout with pom.xml and src/main in $tmp/empty" "$tmp/empty"
BENCHMARK_JAVA_OPTS=-Dbenchmark.measurements=4 \
  reject "benchmark.measurements must be an integer between 5 and 100000, got '4'"
BENCHMARK_JAVA_OPTS=-Dbenchmark.warmups=abc \
  reject "benchmark.warmups must be an integer between 1 and 100000, got 'abc'"
BENCHMARK_JAVA_OPTS=-Dbenchmark.measurements=100001 \
  reject "benchmark.measurements must be an integer between 5 and 100000, got '100001'"
BENCHMARK_JAVA_OPTS=-Xmx512 reject "Cannot start Java with BENCHMARK_JAVA_OPTS='-Xmx512'"
for option in -version --help --dry-run; do
  BENCHMARK_JAVA_OPTS="$option" reject "BENCHMARK_JAVA_OPTS cannot include $option because it skips the benchmark."
done
(
  wrapper="$PWD/scripts/table_benchmark.sh"
  cd "$tmp"
  echo --help > help.args
  BENCHMARK_JAVA_OPTS=@help.args reject "BENCHMARK_JAVA_OPTS stopped Java before running the benchmark."
  echo keep > existing.csv
  for output in existing.csv missing/results.csv; do
    BENCHMARK_JAVA_OPTS="-Dbenchmark.output=$output" \
      reject "benchmark.output must name a new file in an existing directory"
  done
  grep -Fxq keep existing.csv || fail "Existing CSV was overwritten"
)

expect_line() {
  grep -Fxq "$1" "$log" || fail "Expected '$1' in the benchmark output"
}

head=$(git rev-parse HEAD)
run_cases() {
  local scripts=$1 converter=$2 label
  shift 2
  "$wrapper" "$@" | tr -d '\r' | tee "$log"
  for label in "Benchmark scripts: $scripts" "Commit: $converter"; do
    # Local edits are allowed only on the initial run. Fixture labels stay exact.
    if [[ $# == 0 && ${GITHUB_ACTIONS:-} != true ]] && grep -Fxq "$label-dirty" "$log"; then
      echo "Testing local changes ($label-dirty)"
    else
      expect_line "$label"
    fi
  done
  for rows in 10 100; do
    grep -q "^${rows}x10, 0 prefix paragraphs: median .* (1\.00x vs 0)" "$log" ||
      fail "Wrong zero-prefix ratio for ${rows}x10"
    for prefix in 0 500 1000; do
      grep -q "^${rows}x10, $prefix prefix paragraphs: median " "$log" ||
        fail "Missing ${rows}x10 result with $prefix prefix paragraphs"
    done
  done
  [[ $(grep -Ec '^  Median without observed GC \([0-9]+/[0-9]+\)' "$log") == 6 ]] || fail "Missing GC results"
  if [[ " ${BENCHMARK_JAVA_OPTS:-} " == *' -Dbenchmark.warmups=1 '* ]]; then
    expect_line 'Warmup: fixed'
    expect_line 'Per case: 1 warmup, 5 measurements'
  fi
}

unset BENCHMARK_JAVA_OPTS
export JAVA_TOOL_OPTIONS="${JAVA_TOOL_OPTIONS:-} -Dprobe.tool=1"
export JDK_JAVA_OPTIONS="${JDK_JAVA_OPTIONS:-} -Dprobe.jdk=1"
export _JAVA_OPTIONS="${_JAVA_OPTIONS:-} -Dprobe.legacy=1"
export JAVA_OPTS="${JAVA_OPTS:-} -Dprobe.java=1"
fixed='-Xms512m -Xmx512m -Dbenchmark.measurements=5 -Dbenchmark.warmups=1'
(
  # setup-java puts the selected JDK on PATH on both runners.
  if [[ ${GITHUB_ACTIONS:-} == true ]]; then unset JAVA_HOME; fi
  wrapper="$PWD/scripts/table_benchmark.sh"
  cd "$tmp"
  BENCHMARK_JAVA_OPTS="$fixed -Duser.language=ar -Duser.country=EG -Dbenchmark.output=results.csv" \
    run_cases "$head" "$head"
)
expect_line 'JVM options: [-Xms512m, -Xmx512m, -Dbenchmark.measurements=5, -Dbenchmark.warmups=1, -Duser.language=ar, -Duser.country=EG, -Dbenchmark.output=results.csv]'
awk -F, '
  NR == 1 { if ($9 != "median_ms") exit 1; next }
  NF != 14 || $5 != 1 || $6 != 5 || ($4 == 0 && $12 != 1) { exit 1 }
  {
    for (i = 7; i <= 11; i++) {
      if ($i !~ /^[0-9]+\.[0-9]+$/ || (i > 7 && $i + 0 < $(i-1) + 0)) exit 1
    }
  }
  END { if (NR != 7) exit 1 }
' "$tmp/results.csv" || fail "Missing or invalid CSV results"

repo="$tmp/fixtures"
git clone --quiet --local --no-hardlinks --no-checkout . "$repo"
git -C "$repo" worktree add --detach "$tmp/legacy" v1.0.0
reject 'This benchmark requires html2openxml v2.x with docx4j Texts. Version 1.x is unsupported.' "$tmp/legacy"

# Use the current harness, including local edits, in an isolated fixture.
git -C "$repo" checkout --quiet --detach "$head"
cp scripts/{table_benchmark.sh,TableConversionBenchmark.java,BenchmarkWarmup.java,BenchmarkPom.java} "$repo/scripts/"
wrapper="$repo/scripts/table_benchmark.sh"
scripts=$head
if [[ -n $(git -C "$repo" status --porcelain -- scripts) ]]; then
  scripts="$head-dirty"
fi

# An untracked archive inside the fixture repository must not inherit its HEAD.
archive="$repo/archive"
mkdir "$archive"
git archive v2.0.0 | tar -x -C "$archive"
awk '
  { print }
  /<modelVersion>/ {
    print "<!-- <version>1.0.0</version> -->"
    print "<dependencyManagement><dependencies><dependency>"
    print "<groupId>test</groupId><artifactId>probe</artifactId><version>1.0</version>"
    print "</dependency></dependencies></dependencyManagement>"
  }
' "$archive/pom.xml" > "$tmp/pom.xml"
mv "$tmp/pom.xml" "$archive/pom.xml"
mkdir -p "$archive/.mvn/wrapper"
echo '/.mvn/wrapper/maven-wrapper.jar' >> "$archive/.gitignore"
echo cached > "$archive/.mvn/wrapper/maven-wrapper.jar"
cat > "$archive/mvnw" <<'WRAPPER'
#!/bin/sh
set -eu
grep -Fxq cached .mvn/wrapper/maven-wrapper.jar || { echo "Missing cached wrapper JAR" >&2; exit 1; }
case "$JAVA_TOOL_OPTIONS $JDK_JAVA_OPTIONS $_JAVA_OPTIONS $JAVA_OPTS" in
  *-Dprobe.tool=1*-Dprobe.jdk=1*-Dprobe.legacy=1*-Dprobe.java=1*) ;;
  *) echo "Maven lost inherited JVM options" >&2; exit 1 ;;
esac
count=0
for arg do
  if [ "$arg" = -Dprobe.maven=1 ]; then count=$((count + 1)); fi
done
if [ "$count" != 1 ] || [ -n "${MAVEN_ARGS-}" ]; then
  echo "Expected MAVEN_ARGS exactly once" >&2
  exit 1
fi
mvn "$@"
if [ ! -d "$BENCHMARK_TEST_BUILD/classes" ]; then
  cp -R target/classes target/runtime-classpath.txt "$BENCHMARK_TEST_BUILD/"
fi
WRAPPER
chmod +x "$archive/mvnw"
export MAVEN_ARGS="${MAVEN_ARGS:-} -Dprobe.maven=1"
export BENCHMARK_TEST_BUILD="$tmp"
BENCHMARK_JAVA_OPTS="$fixed" run_cases "$scripts" unknown "$archive"

# Reuse the fixture's compiled converter and dependencies for deterministic checks.
(
  src="$PWD/scripts"
  cd "$tmp"
  case "$(uname -s)" in MINGW*|MSYS*|CYGWIN*) sep=';' ;; *) sep=':' ;; esac
  classpath="classes$sep$(cat runtime-classpath.txt)"
  "${bin}javac" -cp "$classpath" -d test "$src"/{BenchmarkWarmup,TableConversionBenchmark,TableConversionBenchmarkTest}.java
  "${bin}java" -cp "test$sep$classpath" TableConversionBenchmarkTest
)

# Run the longer comparison checks once, on Linux.
if [[ ${RUNNER_OS:-} == Windows ]]; then
  exit 0
fi
ln -s fixtures/scripts/table_benchmark.sh "$tmp/run"
wrapper="$tmp/run"
before="$tmp/before"

git -C "$repo" worktree add --detach "$before" v2.0.0
base=$(git -C "$before" rev-parse HEAD)
mkdir -p "$before/target"
echo keep > "$before/target/keep-probe"
touch "$before/src/main/.DS_Store" "$before/src/main/.probe.swp" "$before/src/main/.probe.swo" "$before/src/main/probe~"

mkdir -p "$before/.mvn/wrapper"
(
  cd "$repo"
  exclude=$(git rev-parse --git-path info/exclude)
  mkdir -p "$(dirname "$exclude")"
  printf '%s\n' '/.mvn/wrapper/maven-wrapper.jar' '/src/main/resources/probe.swf' >> "$exclude"
)
touch "$before/.mvn/wrapper/maven-wrapper.jar"
run_cases "$scripts" "$base" "$before"
expect_line 'JVM options: [-Xms512m, -Xmx512m]'
grep -Eq '^Warmup: adaptive \((stable|not stable)\)$' "$log" || fail "Missing adaptive warmup status"
grep -Eq '^Per case: ([3-8][05]|90) warmups, 21 measurements$' "$log" || fail "Unexpected adaptive round count"

touch "$before/src/main/resources/probe.swf"
git -C "$before" check-ignore -q src/main/resources/probe.swf
echo '// Local warmup edit' >> "$repo/scripts/BenchmarkWarmup.java"
BENCHMARK_JAVA_OPTS="$fixed" run_cases "$head-dirty" "$base-dirty" "$before"
cp scripts/BenchmarkWarmup.java "$repo/scripts/"

mv "$before/src/main/resources/probe.swf" "$tmp/"
touch "$before/src/main/untracked-probe"
echo '// Local benchmark edit' >> "$repo/scripts/TableConversionBenchmark.java"
BENCHMARK_JAVA_OPTS='' run_cases "$head-dirty" "$base-dirty" "$before"
expect_line 'JVM options: []'
grep -Fxq keep "$before/target/keep-probe" || fail "The benchmark removed existing build output"
[[ ! -e "$before/target/classes" ]] || fail "The benchmark built in the converter checkout"

# Only Java expands @files, so this exercises the Java round check independently.
(
  cd "$tmp"
  echo '-Dbenchmark.measurements=4' > rounds.args
  BENCHMARK_JAVA_OPTS=@rounds.args \
    reject "benchmark.measurements must be between 5 and 100000, got 4" "$archive"
)

git -C "$archive" init -q
BENCHMARK_JAVA_OPTS="$fixed" run_cases "$head-dirty" unknown "$archive"
git -C "$archive" -c user.name=Fixture -c user.email=test@example.invalid commit -q --no-gpg-sign --allow-empty -m 'No inputs'
BENCHMARK_JAVA_OPTS="$fixed" run_cases "$head-dirty" unknown "$archive"

# Even a committed link can point at contents that Git does not track.
ln -s "$tmp/resource" "$archive/src/main/resources/linked"
reject "Cannot resolve converter symlink: src/main/resources/linked" "$archive"
touch "$tmp/resource"
git -C "$archive" add -- pom.xml mvnw src
git -C "$archive" -c user.name=Fixture -c user.email=test@example.invalid commit -q --no-gpg-sign -m 'Linked resource'
BENCHMARK_JAVA_OPTS="$fixed" run_cases "$head-dirty" "$(git -C "$archive" rev-parse HEAD)-dirty" "$archive"

expect_failure() {
  local rc=0
  BENCHMARK_JAVA_OPTS="$fixed" "$wrapper" "$archive" > "$log" 2>&1 || rc=$?
  if [[ $rc != 1 ]] || ! grep -Fq "$1" "$log"; then
    cat "$log" >&2
    fail "Expected exit 1 and '$1', got exit $rc"
  fi
}

# Corrupt only the untimed pass after six cases x (one warmup + five measurements).
converter="$archive/src/main/java/com/denisfesenko/converter/HtmlToOpenXMLConverter.java"
awk '
  { print }
  /public class HtmlToOpenXMLConverter / { print "    private static int tables;" }
  /public WordprocessingMLPackage convert\(String html, / {
    print "        if (html.startsWith(\"<table>\") && ++tables > 36) html = html.replaceFirst(\"cell\", \"late\");"
  }
' "$converter" > "$tmp/late.java"
mv "$tmp/late.java" "$converter"
expect_failure "expected paragraph 'cell', got paragraph 'late'"
expect_line 'Per case: 1 warmup, 5 measurements'

# Exercise validation and compilation errors against an isolated converter stub.
mv "$archive/src/main/java" "$tmp/real-sources"
mkdir "$archive/src/main/java"
stub="$archive/src/main/java/HtmlToOpenXMLConverter.java"
cat > "$stub" <<'JAVA'
package com.denisfesenko.converter;
public class HtmlToOpenXMLConverter {
    public void convert(String html, Object document) {}
}
JAVA
expect_failure 'paragraphs followed by a table'
echo 'package com.denisfesenko.converter; public class HtmlToOpenXMLConverter {}' > "$stub"
expect_failure 'Benchmark compilation failed'
