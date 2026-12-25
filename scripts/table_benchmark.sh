#!/bin/sh
set -eu

if [ "$#" -gt 1 ]; then
  echo "Usage: $0 [converter-checkout]" >&2
  exit 2
fi

# A worktree has a .git file. Source archives have neither a file nor a directory.
revision() {
  if [ ! -e .git ]; then
    echo unknown
    return
  fi
  commit=$(git rev-parse --verify HEAD) || return
  changes=$(git status --porcelain --untracked-files=normal -- "$@") || return
  if [ -n "$changes" ]; then
    commit="$commit-dirty"
  fi
  echo "$commit"
}

root=$(CDPATH= cd "$(dirname "$0")/.." && pwd)
CDPATH= cd "${1:-$root}"
if [ "$PWD" = "$root" ]; then
  converter=$(revision pom.xml .mvn src scripts)
else
  harness=$(cd "$root" && revision scripts)
  echo "Benchmark scripts: $harness"
  converter=$(revision pom.xml .mvn src)
fi

# Start with fresh classes and keep the checkout's target/ intact.
work=$(mktemp -d "${TMPDIR:-/tmp}/html2openxml.XXXXXXXX")
trap 'rm -rf "$work"' EXIT
cp -R pom.xml src "$root/scripts/TableConversionBenchmark.java" "$work/"
if [ -d .mvn ]; then
  cp -R .mvn "$work/"
fi

case "$(uname -s)" in
  MINGW*|MSYS*|CYGWIN*) sep=';' ;;
  *) sep=':' ;;
esac

# Leave the build directory before the exit trap removes it, including on Windows.
(
  cd "$work"
  mvn --show-version --batch-mode --no-transfer-progress compile \
    org.apache.maven.plugins:maven-dependency-plugin:3.7.0:build-classpath \
    -DincludeScope=runtime -Dmdep.outputFile=target/runtime-classpath.txt "-Dmdep.pathSeparator=$sep"

  classpath="target/classes$sep$(cat target/runtime-classpath.txt)"
  bin=${JAVA_HOME:+$JAVA_HOME/bin/}
  "${bin}javac" -version --release 11 -cp "$classpath" -d target/benchmark TableConversionBenchmark.java
  JDK_JAVA_OPTIONS="${JAVA_OPTS:--Xms512m -Xmx512m} ${JDK_JAVA_OPTIONS:-}" \
    "${bin}java" -cp "target/benchmark$sep$classpath" TableConversionBenchmark "$converter"
)
