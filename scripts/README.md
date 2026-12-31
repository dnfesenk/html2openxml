# Development scripts

- `readme_smoke.py` checks Java 11 bytecode compatibility, compiles and runs the
  README's [Usage](../README.md#usage) and [fragment](../README.md#inserting-html-fragments)
  examples, and validates both DOCX files. Run it after
  building the JAR and `runtime-classpath.txt` in the Maven build directory
  as described in the [local checks](../CONTRIBUTING.md#local-checks).
- `table_benchmark.sh` runs the table conversion benchmark described below.
- `bash scripts/table_benchmark_smoke.sh` checks the wrapper, statistics and
  conversion results. It requires `mvn` on `PATH` and Git tags `v1.0.0` and
  `v2.0.0`. It accepts local edits and uses a temporary clone for fixtures.

## Table conversion benchmark

Run from the repository root with a POSIX shell and **JDK 11 or later**.
Use Git for a checkout and install Maven if the converter has no executable
`mvnw`. Maven prints its version in the build log. Set `JAVA_HOME` to choose a JDK.
Otherwise the script finds the JDK behind `java` on `PATH` and uses it for Maven,
`javac` and the benchmark.

```sh
./scripts/table_benchmark.sh
```

The script copies the Maven build inputs into a temporary directory and leaves
your `target/` intact. Run the script online once for **each revision** before using
`MAVEN_ARGS=-o`. Maven needs the revision's dependencies and build plugins,
including `maven-dependency-plugin:3.7.0`, in its local cache.

The benchmark stays out of the library JAR. The benchmark workflow checks the
current revision on Java 11 under Linux and Windows (Git Bash). Both jobs test
invalid arguments, all six cases, CSV output, rejection of `v1.0.0` and conversion
with `v2.0.0`. Both also check synthetic timings, GC counters, document validation,
revision labels, a test Maven wrapper with a cached JAR and failures for broken
converters. Linux additionally checks symlinks and runs ZGC on JDK 25.
There are no speed thresholds.

## Compare revisions

Pass the path to another checkout to build its converter with the current
benchmark. The example uses `v2.3.0`, which predates the benchmark. Other
revisions need the same Maven layout as this project, a literal project version
of 2 or later in `pom.xml`, the append overload of `convert` and the `Texts` and
`TextBlock` APIs in docx4j 17.3.6. The version check runs before Maven and
cannot resolve inherited versions or properties such as `${revision}`. The v1.x
release uses docx4j 11.4.9 and lacks these text APIs.

Use the same idle machine, JDK and heap. A plain run adapts its warmup length
to the observed timings. The recipe below **disables adaptive warmup** so both
revisions get the same 30 warmup rounds as the illustrative baseline. Alternate
the releases to see whether a difference persists as the machine warms up.

```sh
git worktree add --detach ../html2openxml-before v2.3.0
opts='-Xms512m -Xmx512m -Dbenchmark.warmups=30 -Dbenchmark.measurements=21'
for i in 1 2 3; do
  echo "Pair $i"
  BENCHMARK_JAVA_OPTS="$opts" ./scripts/table_benchmark.sh ../html2openxml-before
  BENCHMARK_JAVA_OPTS="$opts" ./scripts/table_benchmark.sh
done
git worktree remove ../html2openxml-before
```

The script prints the Git HEAD of each checkout. A documentation-only commit
also changes this identifier. For `Commit`, the script checks the converter
inputs copied for Maven (`src/main/`, `pom.xml`, `.mvn/` and `mvnw`).
For `Benchmark scripts`, it checks `table_benchmark.sh`, `BenchmarkPom.java`,
`TableConversionBenchmark.java` and `BenchmarkWarmup.java`. Tracked changes,
untracked files and ignored inputs add `-dirty` to the corresponding label.
Inputs marked `assume-unchanged` or `skip-worktree` also trigger `-dirty`
because Git can hide local edits to those files.
The script copies a cached `.mvn/wrapper/maven-wrapper.jar` for offline builds.
It excludes this JAR from the dirty check only when Git ignores it.
Converter symlinks are copied by value
and mark the build dirty because Git tracks only the link. Broken links stop the
build. The build and revision check both omit `.DS_Store`, `*.swp`, `*.swo` and
`*~`. The label is `unknown` without a commit or when Git tracks none of the
relevant inputs, including an untracked archive inside another checkout.

## What the numbers mean

Each round appends a plain 10 × 10 control table and a 100 × 10 table after
0, 500 and 1,000 numbered paragraphs. The workload isolates basic cell rendering.
It excludes CSS, borders and merged cells. Each conversion uses a fresh converter
and document. Only `convert(html, document)` is timed. Allocations made while
preparing the prefix can still cause GC during conversion, especially with a
large prefix. The benchmark checks the first warmup document for each case.
After all measurements, it repeats each case once without timing and validates
that fresh document. No measured document is kept for later validation.
The extra pass contributes to neither timings nor GC statistics.
It checks the main document body's prefix order and text, table dimensions
and cell text. It allows at most one empty paragraph after the table.
Failure indices start at zero.

`BENCHMARK_JAVA_OPTS` replaces the default `-Xms512m -Xmx512m` with a whitespace-separated
list of JVM options. Set `BENCHMARK_JAVA_OPTS=''` to use the JVM's own heap defaults.
Keep both heap flags when adding options such as CSV output for comparisons.
The script rejects launcher options such as `-version` and `--help` and reserves
the classpath and entry point for the benchmark.
The benchmark JVM, its startup checks and the benchmark's `javac` invocation ignore
`JAVA_OPTS`, `JDK_JAVA_OPTIONS`, `JAVA_TOOL_OPTIONS` and `_JAVA_OPTIONS`.
Maven still inherits these variables for settings such as proxies and truststores.
The output includes the effective JVM arguments, initial and maximum heap sizes
and collector names.

Relative paths for JVM options, including `@files`, GC logs and JFR recordings,
resolve from the directory where you invoke the script. The JVM startup check
also reads these options and can create a separate log. The script compiles
and runs the check on the selected JDK before Maven. It validates the POM,
the output path and round counts, including values supplied in an `@file`.

To save one CSV row per case, pass `-Dbenchmark.output=results.csv`. Choose a
new file in an existing directory for each run. The script checks the path
before Maven runs. The benchmark reserves the file before warmup and writes
the rows after validation. On failure, Ctrl-C or SIGTERM, the benchmark removes
its own empty reservation. It keeps nonempty files and replacements. SIGKILL
prevents the JVM from running its shutdown hook.
The CSV includes both revisions, JDK, initial and maximum heap sizes in bytes,
collector names, round counts, timings in milliseconds, ratios and the sample
count and median after GC filtering.

```sh
BENCHMARK_JAVA_OPTS='-Xms512m -Xmx512m -Dbenchmark.output=results.csv' ./scripts/table_benchmark.sh
```

- The benchmark shuffles cases with a fixed seed and restarts the sequence for
  measurements. By default it warms up for 30 to 90 rounds. Each group of five
  rounds needs at least three samples without observed GC per case to compute
  a median. Fewer samples break that case's streak. If GC counters are
  unavailable, the benchmark reports this and uses all samples for warmup.
  For two consecutive groups, all six medians must stay close to both the
  previous group's median and the median at the start of the streak. Each
  comparison allows the larger of 10% of its reference value and 20 µs.
  If this hasn't happened by round 90, the log shows
  `Warmup: adaptive (not stable)`. Set `-Dbenchmark.warmups=N` for a fixed count
  from 1 to 100,000.
- Each case gets 21 measurements by default. Set `-Dbenchmark.measurements=N` for
  a count from 5 to 100,000. The median averages the middle pair for even counts.
- Times are in milliseconds. Each ratio uses the zero-prefix median for that table
  size. Min, p25, p75 and max show the spread. All samples contribute to the main
  median and ratios.
- When the JVM reports matching `Cycles` and `Pauses` counters for a concurrent
  collector, only the pause counter filters warmup samples and the second
  median. For other collectors, any observed collection excludes the sample.
  Allocation stalls can escape the pause counters. The fraction shows how many
  samples qualified. With fewer than three, the filtered median is `n/a` in the
  console and blank in the CSV. The script
  reports affected samples and elapsed collection time separately for each JVM
  collector. Its counters are approximate and may cover overlapping cycles and
  pauses, so adding their times could count the same interval twice.

## Illustrative baseline

These three runs used the converter from `v2.3.0` (`f8ba875`) on an Apple M3 Pro
with macOS 26.6.2 arm64, Amazon Corretto 17.0.20.1+12-LTS and Maven 3.9.9.
Each run used 30 warmups, 21 measurements per case and a 512 MiB heap.
Each cell shows the median and the p25–p75 interval in milliseconds.

| Table | Prefix paragraphs | Run 1 | Run 2 | Run 3 |
| --- | ---: | ---: | ---: | ---: |
| 10 × 10 | 0 | 0.337 (0.315–0.352) | 0.333 (0.308–0.358) | 0.348 (0.310–0.401) |
| 10 × 10 | 500 | 0.751 (0.714–0.779) | 0.749 (0.699–0.790) | 0.743 (0.717–0.864) |
| 10 × 10 | 1,000 | 1.181 (1.156–1.220) | 1.126 (1.114–1.169) | 1.205 (1.147–1.302) |
| 100 × 10 | 0 | 2.008 (1.951–2.097) | 2.042 (1.975–2.087) | 2.068 (2.002–2.255) |
| 100 × 10 | 500 | 6.041 (5.832–6.268) | 5.901 (5.775–5.956) | 6.025 (5.974–6.177) |
| 100 × 10 | 1,000 | 10.256 (10.162–10.347) | 10.196 (10.099–10.254) | 10.187 (10.112–10.663) |

The same converter produced medians from 1.126 to 1.205 ms for the 10 × 10
case after 1,000 paragraphs, a difference of about 7%. For the 100 × 10 case
with the same prefix, the spread was under 1%. Compare repeated pairs for
each workload before attributing a difference to the code.
