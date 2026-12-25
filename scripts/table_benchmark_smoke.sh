#!/usr/bin/env bash
# Check the wrapper's contract without asserting anything about execution speed.
set -euo pipefail
cd "$(dirname "$0")/.."
sh -n scripts/table_benchmark.sh
tmp=$(mktemp -d)
log="$tmp/benchmark.log"
# All worktrees and their Git metadata belong to a disposable clone under tmp.
trap 'rm -rf "$tmp"' EXIT

fail() {
  echo "$*" >&2
  exit 1
}

reject() {
  local expected=$1 rc=0
  shift
  ./scripts/table_benchmark.sh "$@" > "$log" 2>&1 || rc=$?
  if [[ $rc != 2 ]] || ! grep -Fxq "$expected" "$log"; then
    cat "$log" >&2
    fail "Expected exit 2 and '$expected', got exit $rc"
  fi
}

if [[ ${RUNNER_OS:-} != Windows ]]; then
  for tag in v1.0.0 v2.0.0; do
    git rev-parse -q --verify "refs/tags/$tag^{commit}" >/dev/null ||
      fail "Missing $tag. Run git fetch --tags (add --unshallow for a shallow clone)."
  done
fi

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

expect_line() {
  grep -Fxq "$1" "$log" || fail "Expected '$1' in the benchmark output"
}

head=$(git rev-parse HEAD)
wrapper=./scripts/table_benchmark.sh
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
  BENCHMARK_JAVA_OPTS="$fixed -Duser.language=ar -Duser.country=EG" run_cases "$head" "$head"
)
expect_line 'JVM options: [-Xms512m, -Xmx512m, -Dbenchmark.measurements=5, -Dbenchmark.warmups=1, -Duser.language=ar, -Duser.country=EG]'

# Run the longer comparison checks once, on Linux.
if [[ ${RUNNER_OS:-} == Windows ]]; then
  exit 0
fi
repo="$tmp/fixtures"
before="$tmp/before"
git clone --quiet --local --no-hardlinks --no-checkout . "$repo"
git -C "$repo" worktree add --detach "$tmp/legacy" v1.0.0
reject 'This benchmark requires html2openxml v2.x with docx4j Texts. Version 1.x is unsupported.' "$tmp/legacy"

git -C "$repo" worktree add --detach "$before" v2.0.0
base=$(git -C "$before" rev-parse HEAD)
mkdir -p "$before/target"
echo keep > "$before/target/keep-probe"
touch "$before/src/main/.DS_Store" "$before/src/main/.probe.swp" "$before/src/main/.probe.swo" "$before/src/main/probe~"

# Use the current harness, including local edits, in an isolated fixture.
git -C "$repo" checkout --quiet --detach "$head"
cp scripts/{table_benchmark.sh,TableConversionBenchmark.java,BenchmarkWarmup.java} "$repo/scripts/"
wrapper="$repo/scripts/table_benchmark.sh"
scripts=$head
if [[ -n $(git -C "$repo" status --porcelain -- scripts) ]]; then
  scripts="$head-dirty"
fi
run_cases "$scripts" "$base" "$before"
expect_line 'JVM options: [-Xms512m, -Xmx512m]'
grep -Eq '^Warmup: adaptive \((stable|not stable)\)$' "$log" || fail "Missing adaptive warmup status"
grep -Eq '^Per case: ([3-8][05]|90) warmups, 21 measurements$' "$log" || fail "Unexpected adaptive round count"

(
  cd "$repo"
  exclude=$(git rev-parse --git-path info/exclude)
  mkdir -p "$(dirname "$exclude")"
  echo '/src/main/resources/probe.swf' >> "$exclude"
)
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

# An untracked archive inside the fixture repository must not inherit its HEAD.
archive="$repo/archive"
mkdir "$archive"
git archive v2.0.0 | tar -x -C "$archive"
sed 's#</modelVersion>#&<!-- Previous release: <version>1.0.0</version> -->#' "$archive/pom.xml" > "$tmp/pom.xml"
mv "$tmp/pom.xml" "$archive/pom.xml"
cat > "$archive/mvnw" <<'WRAPPER'
#!/bin/sh
set -eu
case "$JAVA_TOOL_OPTIONS $JDK_JAVA_OPTIONS $_JAVA_OPTIONS $JAVA_OPTS" in
  *-Dprobe.tool=1*-Dprobe.jdk=1*-Dprobe.legacy=1*-Dprobe.java=1*) exec mvn "$@" ;;
  *) echo "Maven lost inherited JVM options" >&2; exit 1 ;;
esac
WRAPPER
chmod +x "$archive/mvnw"
BENCHMARK_JAVA_OPTS="$fixed" run_cases "$head-dirty" unknown "$archive"

# Only Java expands @files, so this exercises the Java round check independently.
echo '-Dbenchmark.measurements=4' > "$archive/src/main/rounds.args"
BENCHMARK_JAVA_OPTS=@src/main/rounds.args \
  reject "benchmark.measurements must be between 5 and 100000, got 4" "$archive"

# Even a committed link can point at contents that Git does not track.
ln -s "$tmp/resource" "$archive/src/main/resources/linked"
reject "Cannot resolve converter symlink: src/main/resources/linked" "$archive"
touch "$tmp/resource"
git -C "$archive" init -q
git -C "$archive" add -- pom.xml mvnw src
git -C "$archive" -c user.name=Fixture -c user.email=test@example.invalid commit -q --no-gpg-sign -m 'Linked resource'
BENCHMARK_JAVA_OPTS="$fixed" run_cases "$head-dirty" "$(git -C "$archive" rev-parse HEAD)-dirty" "$archive"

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
expect_failure() {
  local rc=0
  BENCHMARK_JAVA_OPTS="$fixed" "$wrapper" "$archive" > "$log" 2>&1 || rc=$?
  if [[ $rc != 1 ]] || ! grep -Fq "$1" "$log"; then
    cat "$log" >&2
    fail "Expected exit 1 and '$1', got exit $rc"
  fi
}
expect_failure 'paragraphs followed by a table'
echo 'package com.denisfesenko.converter; public class HtmlToOpenXMLConverter {}' > "$stub"
expect_failure 'Benchmark compilation failed'
