# Development scripts

- `readme_smoke.py` compiles the usage example from the project README, checks
  Java 11 bytecode compatibility and reads the generated DOCX. Run it after
  building the JAR and `target/runtime-classpath.txt` as in the CI workflow.
- `table_benchmark.sh` runs the table conversion benchmark described below.
- `bash scripts/table_benchmark_smoke.sh` checks the wrapper and the warmup
  logic. Run it from a Git checkout with the release tags available. It accepts
  local edits and creates its test worktrees inside a temporary clone.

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
invalid arguments, all six cases and the warmup rule with synthetic timings.
Linux also checks conversion with `v2.0.0`, rejection of `v1.0.0`, revision
labels, JVM options and failures for broken converters. There are no speed thresholds.

## Compare revisions

Pass the path to another checkout to build its converter with the current
benchmark. The example uses `v2.3.0`, which predates the benchmark. Other
revisions need the same Maven layout as this project, the append overload of
`convert` and the `Texts` and `TextBlock` APIs in docx4j 17.3.6. The v1.x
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

The script always prints separate revisions. `Commit` covers the converter
inputs copied for Maven (`src/main/`, `pom.xml`, `.mvn/` and `mvnw`).
`Benchmark scripts` covers `table_benchmark.sh`, `TableConversionBenchmark.java`
and `BenchmarkWarmup.java`. Tracked changes, untracked files and ignored inputs
add `-dirty` to the corresponding label. Converter symlinks are copied by value
and mark the build dirty because Git tracks only the link. Broken links stop the
build. The build and revision check both omit `.DS_Store`, `*.swp`, `*.swo` and
`*~`. A source archive or a repository without commits gets the label `unknown`.
A parent repository supplies the revision only if it tracks the project's inputs.

## What the numbers mean

Each round appends a plain 10 × 10 control table and a 100 × 10 table after
0, 500 and 1,000 numbered paragraphs. The workload isolates basic cell rendering.
It excludes CSS, borders and merged cells. Each conversion uses a fresh converter
and document. Only `convert(html, document)` is timed. During the first warmup
of each case, the benchmark checks prefix order and text, table dimensions and
cell text in memory. This keeps text extraction out of the measurement rounds.
It allows at most one empty paragraph after the table. Failure indices start at zero.

`BENCHMARK_JAVA_OPTS` replaces the default `-Xms512m -Xmx512m` with a whitespace-separated
list of JVM options. Set `BENCHMARK_JAVA_OPTS=''` to use the JVM's own heap defaults.
The benchmark JVM and its startup checks ignore `JAVA_OPTS`, `JDK_JAVA_OPTIONS`,
`JAVA_TOOL_OPTIONS` and `_JAVA_OPTIONS`. Maven still inherits these variables for
settings such as proxies and truststores. The output includes the effective
benchmark JVM arguments and collector names.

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
- The second median uses only samples with no observed garbage collection. The
  fraction shows how many qualified. An empty subset gives `n/a`. The script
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
