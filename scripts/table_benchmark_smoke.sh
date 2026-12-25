#!/usr/bin/env bash
# Check the wrapper's contract without asserting anything about execution speed.
set -euo pipefail
cd "$(dirname "$0")/.."
sh -n scripts/table_benchmark.sh
tmp=$(mktemp -d)
log="$tmp/benchmark.log"
before="$tmp/before"
cleanup() {
  if [[ -f "$before/.git" ]]; then
    git worktree remove --force "$before"
  fi
  rm -rf "$tmp"
}
trap cleanup EXIT

reject() {
  local expected=$1 rc=0
  shift
  ./scripts/table_benchmark.sh "$@" > "$log" 2>&1 || rc=$?
  if [[ $rc != 2 ]] || ! grep -Fxq "$expected" "$log"; then
    cat "$log" >&2
    echo "Expected exit 2 and '$expected', got exit $rc" >&2
    exit 1
  fi
}

reject 'Usage: ./scripts/table_benchmark.sh [converter-checkout]' ''
BENCHMARK_JAVA_OPTS=-Dbenchmark.measurements=4 \
  reject "benchmark.measurements must be an integer between 5 and 100000, got '4'"
BENCHMARK_JAVA_OPTS=-Dbenchmark.warmups=abc \
  reject "benchmark.warmups must be an integer between 1 and 100000, got 'abc'"
BENCHMARK_JAVA_OPTS=-Dbenchmark.measurements=100001 \
  reject "benchmark.measurements must be an integer between 5 and 100000, got '100001'"

head=$(git rev-parse HEAD)
run_cases() {
  local expected=$1
  shift
  ./scripts/table_benchmark.sh "$@" | tr -d '\r' | tee "$log"
  grep -Fxq "Benchmark scripts: $head" "$log"
  grep -Fxq "Commit: $expected" "$log"
  for rows in 10 100; do
    for prefix in 0 500 1000; do
      grep -q "^${rows}x10, $prefix prefix paragraphs: median " "$log"
    done
  done
  [[ $(grep -c '^  Median without observed GC' "$log") == 6 ]]
}

export BENCHMARK_JAVA_OPTS='-Xms512m -Xmx512m -Dbenchmark.measurements=5'
fixed="$BENCHMARK_JAVA_OPTS -Dbenchmark.warmups=1"
BENCHMARK_JAVA_OPTS="$fixed" run_cases "$head"
grep -Fxq 'Per case: 1 warmup, 5 measurements' "$log"

# Run the longer comparison and adaptive checks once, on Linux.
if [[ ${RUNNER_OS:-} == Windows ]]; then
  exit 0
fi
git worktree add --detach "$before" v2.0.0
base=$(git -C "$before" rev-parse HEAD)
touch "$before/src/main/.DS_Store" "$before/src/main/.probe.swp"
BENCHMARK_JAVA_OPTS="$fixed" run_cases "$base" "$before"

touch "$before/src/main/untracked-probe"
run_cases "$base-dirty" "$before"
grep -Eq '^Warmup: adaptive \((stable|not stable)\)$' "$log"
grep -Eq '^Per case: ([3-8][05]|90) warmups, 5 measurements$' "$log"
