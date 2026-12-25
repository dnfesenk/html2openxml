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

javac -d "$tmp/test" scripts/BenchmarkWarmup.java scripts/BenchmarkWarmupTest.java
java -cp "$tmp/test" BenchmarkWarmupTest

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
    for prefix in 0 500 1000; do
      grep -q "^${rows}x10, $prefix prefix paragraphs: median " "$log" ||
        fail "Missing ${rows}x10 result with $prefix prefix paragraphs"
    done
  done
  [[ $(grep -c '^  Median without observed GC' "$log") == 6 ]] || fail "Missing GC results"
}

unset BENCHMARK_JAVA_OPTS
export JAVA_TOOL_OPTIONS=-Dleak.probe=1
fixed='-Xms512m -Xmx512m -Dbenchmark.measurements=5 -Dbenchmark.warmups=1'
BENCHMARK_JAVA_OPTS="$fixed" run_cases "$head" "$head"
expect_line 'Per case: 1 warmup, 5 measurements'
expect_line 'JVM options: [-Xms512m, -Xmx512m, -Dbenchmark.measurements=5, -Dbenchmark.warmups=1]'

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

echo '/src/main/resources/probe.swf' >> "$repo/.git/info/exclude"
touch "$before/src/main/resources/probe.swf"
git -C "$before" check-ignore -q src/main/resources/probe.swf
BENCHMARK_JAVA_OPTS="$fixed" run_cases "$scripts" "$base-dirty" "$before"

mv "$before/src/main/resources/probe.swf" "$tmp/"
touch "$before/src/main/untracked-probe"
echo '// Local benchmark edit' >> "$repo/scripts/TableConversionBenchmark.java"
BENCHMARK_JAVA_OPTS='' run_cases "$head-dirty" "$base-dirty" "$before"
expect_line 'JVM options: []'
grep -Fxq keep "$before/target/keep-probe" || fail "The benchmark removed existing build output"
[[ ! -e "$before/target/classes" ]] || fail "The benchmark built in the converter checkout"
