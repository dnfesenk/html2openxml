#!/bin/sh
set -eu
set -f  # Split option lists on whitespace without expanding file names.

if [ "$#" -gt 1 ] || { [ "$#" -eq 1 ] && [ -z "$1" ]; }; then
  echo "Usage: $0 [converter-checkout]" >&2
  exit 2
fi

# Use a checkout's HEAD only if Git tracks at least one of the relevant inputs.
revision() {
  if [ ! -e .git ] && ! git rev-parse --is-inside-work-tree >/dev/null 2>&1; then
    echo unknown
    return
  fi
  commit=$(git rev-parse --verify --quiet HEAD) || {
    [ "$?" -eq 1 ] || return 1
    echo unknown
    return
  }
  tracked=$(git ls-files -- "$@") || return
  if [ -z "$tracked" ]; then
    echo unknown
    return
  fi
  changes=$(git status --porcelain --untracked-files=all --ignored=traditional -- "$@" \
    ':(exclude)**/.DS_Store' ':(exclude)**/*.swp' ':(exclude)**/*.swo' ':(exclude)**/*~') || return
  if [ -n "$changes" ]; then
    commit="$commit-dirty"
  fi
  echo "$commit"
}

git_error() {
  echo "Cannot determine Git revision in $1. Check repository ownership and access." >&2
  exit 2
}

invocation=$(pwd -P)
script=$0
while [ -L "$script" ]; do
  link=$(readlink "$script")
  case "$link" in
    /*) script=$link ;;
    *) script="$(dirname "$script")/$link" ;;
  esac
done
root=$(CDPATH= cd -P "$(dirname "$script")/.." && pwd -P)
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
harness=$(cd "$root" && revision scripts/table_benchmark.sh scripts/TableConversionBenchmark.java \
  scripts/BenchmarkWarmup.java scripts/BenchmarkPom.java) || git_error "$root"
echo "Benchmark scripts: $harness"

# Java expands @files. Check round counts given directly on the command line here.
options=${BENCHMARK_JAVA_OPTS-"-Xms512m -Xmx512m"}
set -- $options
for option do
  property=${option%%=*}
  case "$property" in
    -version|--version|-fullversion|-help|--help|-h|'-?'|-X|--help-extra|--dry-run|--list-modules|--validate-modules|-d|--describe-module|-Xshare:dump)
      echo "BENCHMARK_JAVA_OPTS cannot include $option because it skips the benchmark." >&2
      exit 2 ;;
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

# Maven may need inherited proxy or truststore options. Isolate the benchmark's
# compiler, JVM and probes without changing the Maven environment.
benchmark_jdk() (
  tool=$1
  shift
  unset JAVA_OPTS JDK_JAVA_OPTIONS JAVA_TOOL_OPTIONS _JAVA_OPTIONS
  exec "${JAVA_HOME:+$JAVA_HOME/bin/}$tool" "$@"
)
if ! settings=$(benchmark_jdk java -XshowSettings:properties -version 2>&1); then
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
  if command -v cygpath >/dev/null 2>&1; then
    JAVA_HOME=$(cygpath -u "$JAVA_HOME")
  fi
fi
if [ -z "$JAVA_HOME" ] || [ ! -x "$JAVA_HOME/bin/javac" ] || [ ! -x "$JAVA_HOME/bin/java" ]; then
  echo "Set JAVA_HOME to a JDK 11 or later (found '$JAVA_HOME')." >&2
  exit 2
fi
export JAVA_HOME
# A successful launcher exit does not guarantee main ran, e.g. --help in an @file.
pom="$(pwd -P)/pom.xml"
if probe=$(cd "$invocation" && benchmark_jdk java "$@" "$root/scripts/BenchmarkPom.java" "$pom" 2>&1); then
  if ! printf '%s\n' "$probe" | tr -d '\r' | grep -Fxq 'Benchmark preflight OK'; then
    echo "BENCHMARK_JAVA_OPTS stopped Java before running the benchmark." >&2
    exit 2
  fi
else
  status=$?
  printf '%s\n' "$probe" | tr -d '\r' >&2
  if [ "$status" -ne 2 ]; then
    echo "Cannot start Java with BENCHMARK_JAVA_OPTS='$options'" >&2
  fi
  exit 2
fi
case " $options " in
  *' -Xmx'*) ;;
  *) echo "BENCHMARK_JAVA_OPTS replaces the default heap. Check the effective -Xmx for comparisons." >&2 ;;
esac

case "$(uname -s)" in
  MINGW*|MSYS*|CYGWIN*) sep=';'; cpu=${PROCESSOR_IDENTIFIER:-} ;;
  Darwin*) sep=':'; cpu=$(sysctl -n machdep.cpu.brand_string 2>/dev/null || true) ;;
  Linux*) sep=':'; cpu=$(sed -n 's/^model name[[:space:]]*: //p' /proc/cpuinfo | head -n 1) ;;
  *) sep=':'; cpu='' ;;
esac
echo "CPU: ${cpu:-unknown}"

# Start with fresh classes and keep the checkout's target/ intact.
work=$(mktemp -d "${TMPDIR:-/tmp}/html2openxml.XXXXXXXX")
work=$(CDPATH= cd -P "$work" && pwd -P)
trap 'rm -rf "$work"' EXIT
trap 'exit 129' HUP
trap 'exit 130' INT
trap 'exit 143' TERM
# Use the same inputs for the revision label and the isolated Maven build.
copy_converter() {
  wrapper_jar=.mvn/wrapper/maven-wrapper.jar
  if [ -f "$wrapper_jar" ] && git check-ignore -q -- "$wrapper_jar" 2>/dev/null; then
    # Keep the cached download for offline builds but exclude it from the dirty label.
    converter=$(revision "$@" ":(exclude)$wrapper_jar") || git_error "$PWD"
  else
    converter=$(revision "$@") || git_error "$PWD"
  fi
  mkdir -p "$work/src"
  for entry do
    [ -e "$entry" ] || [ -L "$entry" ] || continue
    # Git tracks a link's destination string, not the contents copied through it.
    links=$(find "$entry" -type l -print -quit)
    if [ -n "$links" ]; then
      if ! broken=$(find -L "$entry" -type l -print -quit) || [ -n "$broken" ]; then
        echo "Cannot resolve converter symlink: ${broken:-$entry}" >&2
        exit 2
      fi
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
elif ! command -v mvn >/dev/null 2>&1; then
  echo "Maven is missing. Install mvn on PATH or provide an executable mvnw in the converter checkout." >&2
  exit 127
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
    exit 1
  fi

  classpath="target/classes$sep$(cat target/runtime-classpath.txt)"
  if ! benchmark_jdk javac -version -cp "$classpath" -d target/benchmark BenchmarkWarmup.java TableConversionBenchmark.java; then
    echo "Benchmark compilation failed. If APIs are missing, check for the v2.x append API and docx4j Texts/TextBlock." >&2
    exit 1
  fi
)

# Resolve @files, recordings and logs relative to the caller, just like the probe.
target=$work/target
if [ "$sep" = ';' ]; then target=$(cygpath -m "$target"); fi
classpath="$target/benchmark$sep$target/classes$sep$(cat "$work/target/runtime-classpath.txt")"
cd "$invocation"
benchmark_jdk java "$@" -cp "$classpath" TableConversionBenchmark "$converter"
