#!/bin/sh
set -eu
set -f  # Split option lists on whitespace without expanding file names.

if [ "$#" -gt 1 ] || { [ "$#" -eq 1 ] && [ -z "$1" ]; }; then
  echo "Usage: $0 [converter-checkout]" >&2
  exit 2
fi

# A converter can also live in a subdirectory of a larger Git checkout.
revision() {
  if [ ! -e .git ] && ! git rev-parse --is-inside-work-tree >/dev/null 2>&1; then
    echo unknown
    return
  fi
  commit=$(git rev-parse --verify HEAD) || return
  changes=$(git status --porcelain --untracked-files=all --ignored=traditional -- "$@" \
    ':(exclude)**/.DS_Store' ':(exclude)**/*.swp' ':(exclude)**/*.swo' ':(exclude)**/*~') || return
  if [ -n "$changes" ]; then
    commit="$commit-dirty"
  fi
  echo "$commit"
}

root=$(CDPATH= cd -P "$(dirname "$0")/.." && pwd -P)
checkout=${1-"$root"}
case "$checkout" in -*) checkout="./$checkout" ;; esac
if ! CDPATH= cd -P "$checkout" 2>/dev/null; then
  echo "Cannot open converter directory: $checkout" >&2
  exit 2
fi
if [ ! -f pom.xml ] || [ ! -d src/main ]; then
  echo "Expected an html2openxml checkout with pom.xml and src/main in $checkout" >&2
  exit 2
fi
# Avoid resolving the legacy release's build extensions, even offline. The
# benchmark compilation below checks the actual APIs for other POM layouts.
if tr -d '[:space:]' < pom.xml | sed 's/<properties>.*//;s/<dependencies>.*//;s/<build>.*//' | grep -q '<version>1\.'; then
  echo "This benchmark requires html2openxml v2.x with docx4j Texts. Version 1.x is unsupported." >&2
  exit 2
fi
harness=$(cd "$root" && revision scripts/table_benchmark.sh scripts/TableConversionBenchmark.java scripts/BenchmarkWarmup.java)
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

# Validate the same options and environment that the benchmark JVM will use.
unset JAVA_OPTS JDK_JAVA_OPTIONS JAVA_TOOL_OPTIONS _JAVA_OPTIONS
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
if ! "$JAVA_HOME/bin/java" "$@" -version >/dev/null 2>&1; then
  echo "Cannot start Java with BENCHMARK_JAVA_OPTS='$options'" >&2
  exit 2
fi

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
# Use the same inputs for the revision label and the isolated Maven build.
copy_converter() {
  converter=$(revision "$@")
  mkdir -p "$work/src"
  for entry do
    [ -e "$entry" ] || [ -L "$entry" ] || continue
    # Git tracks a link's destination string, not the contents copied through it.
    links=$(find "$entry" -type l -print -quit)
    if [ -n "$links" ]; then
      case "$converter" in unknown|*-dirty) ;; *) converter="$converter-dirty" ;; esac
    fi
    cp -RL "$entry" "$work/$entry"
  done
  find "$work" -type f \( -name .DS_Store -o -name '*.swp' -o -name '*.swo' -o -name '*~' \) -delete
}
copy_converter pom.xml .mvn mvnw src/main
cp "$root/scripts/TableConversionBenchmark.java" "$root/scripts/BenchmarkWarmup.java" "$work/"
maven=mvn
if [ -x "$work/mvnw" ]; then
  maven=./mvnw
fi

# Leave the build directory before the exit trap removes it, including on Windows.
(
  cd "$work"
  # Maven 3.9+ reads MAVEN_ARGS itself. Pass it exactly once on all versions.
  maven_args=${MAVEN_ARGS-}
  unset MAVEN_ARGS
  if ! "$maven" $maven_args --show-version --batch-mode --no-transfer-progress compile \
    org.apache.maven.plugins:maven-dependency-plugin:3.7.0:build-classpath \
    -DincludeScope=runtime -Dmdep.outputFile=target/runtime-classpath.txt "-Dmdep.pathSeparator=$sep"; then
    echo "Maven build failed. Check the error above, the converter revision (v2.x required) and the offline cache." >&2
    exit 2
  fi

  classpath="target/classes$sep$(cat target/runtime-classpath.txt)"
  if ! "$JAVA_HOME/bin/javac" -version -cp "$classpath" -d target/benchmark BenchmarkWarmup.java TableConversionBenchmark.java; then
    echo "Benchmark compilation failed. If APIs are missing, check for the v2.x append API and docx4j Texts/TextBlock." >&2
    exit 2
  fi
  "$JAVA_HOME/bin/java" "$@" -cp "target/benchmark$sep$classpath" TableConversionBenchmark "$converter"
)
