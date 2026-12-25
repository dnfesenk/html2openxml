#!/bin/sh
set -eu
set -f  # Split option lists on whitespace without expanding file names.

if [ "$#" -gt 1 ] || { [ "$#" -eq 1 ] && [ -z "$1" ]; }; then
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
  changes=$(git status --porcelain --untracked-files=all --ignored=traditional -- "$@" \
    ':(exclude)**/.DS_Store' ':(exclude)**/*.sw?' ':(exclude)**/*~') || return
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
# Avoid resolving the legacy release's build extensions, even offline. The
# benchmark compilation below checks the actual APIs for other POM layouts.
if tr -d '[:space:]' < pom.xml | grep -q '<artifactId>html2openxml</artifactId><version>1\.'; then
  echo "This benchmark requires html2openxml v2.x with docx4j Texts. Version 1.x is unsupported." >&2
  exit 2
fi
harness=$(cd "$root" && revision scripts/table_benchmark.sh scripts/TableConversionBenchmark.java)
converter=$(revision pom.xml .mvn mvnw src/main)
echo "Benchmark scripts: $harness"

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
  if ! { [ "$count" -ge "$minimum" ] && [ "$count" -le 100000 ]; } 2>/dev/null; then
    echo "${property#-D} must be an integer between $minimum and 100000, got '$count'" >&2
    exit 2
  fi
done

# Pin Maven, javac and the benchmark to the JDK selected by JAVA_HOME or java on PATH.
if ! settings=$("${JAVA_HOME:+$JAVA_HOME/bin/}java" -XshowSettings:properties -version 2>&1); then
  echo "Cannot start Java. Set JAVA_HOME to a JDK 11 or later." >&2
  exit 2
fi
spec=$(printf '%s\n' "$settings" | sed -n 's/^ *java\.specification\.version = //p' | tr -d '\r')
if ! [ "$spec" -ge 11 ] 2>/dev/null; then
  echo "This benchmark requires JDK 11 or later (found Java '$spec')." >&2
  exit 2
fi
if [ -z "${JAVA_HOME:-}" ]; then
  JAVA_HOME=$(printf '%s\n' "$settings" | sed -n 's/^ *java\.home = //p' | tr -d '\r')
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
# Include the checkout's other build inputs, even when they live outside src/.
# Use the working files so staged and unstaged changes both reach Maven.
(
  set +f
  for entry in * .[!.]* ..?*; do
    [ -e "$entry" ] || continue
    case "$entry" in
      .git|target|.DS_Store|*.sw?|*~|"${work##*/}") continue ;;
      pom.xml|src|.mvn|mvnw) ;;
      *)
        if [ -e .git ]; then
          tracked=$(git ls-files -- "$entry")
          [ -n "$tracked" ] || continue
        fi
        ;;
    esac
    cp -R "./$entry" "$work/"
  done
)
cp "$root/scripts/TableConversionBenchmark.java" "$work/"
maven=mvn
if [ -x mvnw ]; then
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
  if ! "$JAVA_HOME/bin/javac" -version --release 11 -cp "$classpath" -d target/benchmark TableConversionBenchmark.java; then
    echo "Check converter compatibility. The benchmark requires the v2.x append API and docx4j Texts/TextBlock." >&2
    exit 2
  fi
  unset JAVA_OPTS JDK_JAVA_OPTIONS JAVA_TOOL_OPTIONS _JAVA_OPTIONS
  "$JAVA_HOME/bin/java" "$@" -cp "target/benchmark$sep$classpath" TableConversionBenchmark "$converter"
)
