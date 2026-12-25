#!/bin/sh
set -eu
set -f  # Split option lists on whitespace without expanding file names.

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
  changes=$(git status --porcelain --untracked-files=normal --ignored=matching -- "$@") || return
  if [ -n "$changes" ]; then
    commit="$commit-dirty"
  fi
  echo "$commit"
}

root=$(CDPATH= cd -P "$(dirname "$0")/.." && pwd -P)
checkout=${1-"$root"}
case "$checkout" in -*) checkout="./$checkout" ;; esac
CDPATH= cd -P "$checkout"
if [ ! -f pom.xml ] || [ ! -d src/main ]; then
  echo "Expected an html2openxml checkout with pom.xml and src/main in $checkout" >&2
  exit 2
fi
# The 1.x POM pulls docx4j 11 through its JAXB implementation.
if grep -A 1 '<artifactId>docx4j-JAXB-ReferenceImpl</artifactId>' pom.xml | grep -q '<version>11\.'; then
  echo "This benchmark requires html2openxml v2.x with docx4j Texts. Version 1.x is unsupported." >&2
  exit 2
fi
if [ "$(pwd -P)" = "$root" ]; then
  converter=$(revision pom.xml .mvn mvnw src scripts)
else
  harness=$(cd "$root" && revision scripts)
  echo "Benchmark scripts: $harness"
  converter=$(revision pom.xml .mvn mvnw src)
fi

# Reject malformed round counts before spending time on Maven.
options=${BENCHMARK_JAVA_OPTS-"-Xms512m -Xmx512m"}
set -- $options
for option do
  property=${option%%=*}
  case "$property" in
    -Dbenchmark.warmups) minimum=1 ;;
    -Dbenchmark.measurements) minimum=5 ;;
    *) continue ;;
  esac
  count=${option#*=}
  if ! { [ "$count" -ge "$minimum" ] && [ "$count" -le 2147483647 ]; } 2>/dev/null; then
    echo "${property#-D} must be an integer of at least $minimum, got '$count'" >&2
    exit 2
  fi
done

# Pin Maven, javac and the benchmark to the JDK selected by JAVA_HOME or java on PATH.
if [ -z "${JAVA_HOME:-}" ]; then
  JAVA_HOME=$(java -XshowSettings:properties -version 2>&1 | sed -n 's/^ *java.home = //p' | tr -d '\r')
fi
if [ -z "$JAVA_HOME" ] || [ ! -x "$JAVA_HOME/bin/javac" ] || [ ! -x "$JAVA_HOME/bin/java" ]; then
  echo "Set JAVA_HOME to a JDK 11 or later (found '$JAVA_HOME')." >&2
  exit 2
fi
export JAVA_HOME

case "$(uname -s)" in
  MINGW*|MSYS*|CYGWIN*) sep=';'; cpu=${PROCESSOR_IDENTIFIER:-} ;;
  Darwin*) sep=':'; cpu=$(sysctl -n machdep.cpu.brand_string 2>/dev/null || true) ;;
  Linux*) sep=':'; cpu=$(sed -n 's/^model name[[:space:]]*: //p' /proc/cpuinfo | head -n 1) ;;
  *) sep=':'; cpu='' ;;
esac
if [ -n "$cpu" ]; then
  echo "CPU: $cpu"
fi

# Start with fresh classes and keep the checkout's target/ intact.
work=$(mktemp -d "${TMPDIR:-/tmp}/html2openxml.XXXXXXXX")
trap 'rm -rf "$work"' EXIT
trap 'exit 129' HUP
trap 'exit 130' INT
trap 'exit 143' TERM
cp -R pom.xml src "$root/scripts/TableConversionBenchmark.java" "$work/"
if [ -d .mvn ]; then
  cp -R .mvn "$work/"
fi
maven=mvn
if [ -x mvnw ]; then
  cp mvnw "$work/"
  maven=./mvnw
fi

# Leave the build directory before the exit trap removes it, including on Windows.
(
  cd "$work"
  # Maven 3.9+ reads MAVEN_ARGS itself. Pass it exactly once on all versions.
  maven_args=${MAVEN_ARGS-}
  unset MAVEN_ARGS
  "$maven" $maven_args --show-version --batch-mode --no-transfer-progress compile \
    org.apache.maven.plugins:maven-dependency-plugin:3.7.0:build-classpath \
    -DincludeScope=runtime -Dmdep.outputFile=target/runtime-classpath.txt "-Dmdep.pathSeparator=$sep"

  classpath="target/classes$sep$(cat target/runtime-classpath.txt)"
  "$JAVA_HOME/bin/javac" -version --release 11 -cp "$classpath" -d target/benchmark TableConversionBenchmark.java
  unset JAVA_OPTS JDK_JAVA_OPTIONS JAVA_TOOL_OPTIONS _JAVA_OPTIONS
  "$JAVA_HOME/bin/java" "$@" -cp "target/benchmark$sep$classpath" TableConversionBenchmark "$converter"
)
