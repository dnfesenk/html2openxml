# Table conversion benchmark

Run from the repository root with a POSIX shell and **JDK 11 or later**.
Use Git for a checkout and install Maven if the converter has no executable
`mvnw`. Set `JAVA_HOME` to choose a JDK. Otherwise the script finds the JDK
behind `java` on `PATH` and uses it for Maven, `javac` and the benchmark.

```sh
./scripts/table_benchmark.sh
```

The script builds in a temporary directory and leaves your `target/` intact.
With dependencies already cached, use `MAVEN_ARGS=-o` to run Maven offline.
The benchmark stays out of the library JAR. On Java 11, CI checks the shell
syntax and runs the script with one warmup and five measurements per case.
It checks the commit, round counts and all six cases without any speed threshold.

## Compare revisions

Pass the path to another checkout to build its converter with the current
benchmark. This works with the v2.x releases starting at `v2.0.0`, including
versions that predate the benchmark. The script needs the append overload of
`convert` and the `Texts` and `TextBlock` APIs in docx4j 17.3.6. The v1.x
release uses docx4j 11.4.9 and lacks these text APIs.

Use the same idle machine, JDK, heap and round counts. Alternate the releases
to see whether a difference persists as the machine warms up.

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

The commit label includes `-dirty` for tracked changes, untracked files and
ignored files under `src/`, `pom.xml`, `.mvn/`, `mvnw` or the benchmark's `scripts/`.
With separate checkouts the script reports the two revisions independently.
A source archive without Git metadata gets the label `unknown`. Git errors in
a checkout stop the run.

## What the numbers mean

Each round appends a plain 10 × 10 control table and a 100 × 10 table after
0, 500 and 1,000 numbered paragraphs. The workload isolates basic cell rendering.
It excludes CSS, borders and merged cells. Each conversion uses a fresh converter
and document. Only `convert(html, document)` is timed. Afterward the benchmark
checks prefix order and text, table dimensions and cell text in memory. It allows
at most one empty paragraph after the table. Failure indices start at zero.

`BENCHMARK_JAVA_OPTS` replaces the default `-Xms512m -Xmx512m` with a whitespace-separated
list of JVM options. Set `BENCHMARK_JAVA_OPTS=''` to use the JVM's own heap defaults.
The benchmark JVM ignores `JAVA_OPTS`, `JDK_JAVA_OPTIONS`, `JAVA_TOOL_OPTIONS` and
`_JAVA_OPTIONS`. The output includes the effective JVM arguments and collector names.

- The benchmark shuffles cases with a fixed seed and restarts the sequence for
  measurements. By default it warms up for 30 to 90 rounds. Every five rounds it
  compares each case's median with the previous five. All six medians must change
  by at most 10% for two consecutive comparisons. It warns if this hasn't happened
  by round 90. Set `-Dbenchmark.warmups=N` for a fixed count of at least one.
- Each case gets 21 measurements by default. Set `-Dbenchmark.measurements=N` for
  any count of at least five. The median averages the middle pair for even counts.
- Times are in milliseconds. Each ratio uses the zero-prefix median for that table
  size. Min, p25, p75 and max show the spread. The GC figures count samples with
  a collection and sum changes in the JVM's collection time counters around the
  measured conversions. These counters are approximate. All samples contribute
  to the results, including those with GC.

## Illustrative baseline

These three runs used the converter from `v2.3.0` (`f8ba875`) on an Apple M3 Pro
with macOS 26.6.2 arm64, Amazon Corretto 17.0.20.1+12-LTS and Maven 3.9.9.
Each run used 30 warmups, 21 measurements per case and a 512 MiB heap.
Each cell shows the median and the p25–p75 interval in milliseconds.

| Table | Prefix paragraphs | Run 1 | Run 2 | Run 3 |
| --- | ---: | ---: | ---: | ---: |
| 10 × 10 | 0 | 0.374 (0.357–0.440) | 0.446 (0.401–0.519) | 0.338 (0.309–0.377) |
| 10 × 10 | 500 | 0.786 (0.750–0.820) | 0.863 (0.833–0.930) | 0.724 (0.666–0.772) |
| 10 × 10 | 1,000 | 1.261 (1.191–1.288) | 1.279 (1.205–1.356) | 1.132 (1.103–1.177) |
| 100 × 10 | 0 | 2.410 (2.295–2.558) | 2.538 (2.387–2.743) | 1.987 (1.952–2.079) |
| 100 × 10 | 500 | 6.444 (6.319–6.599) | 6.633 (6.332–7.123) | 5.901 (5.848–6.080) |
| 100 × 10 | 1,000 | 10.767 (10.533–10.813) | 10.917 (10.597–11.638) | 10.074 (9.957–10.237) |

With the same converter, run 3 medians were 8–24% lower than run 2. The cause
wasn't measured. A single 15% difference falls within the variation seen here.
Compare repeated pairs for each case before attributing a change to the code.
