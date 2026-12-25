# Table conversion benchmark

Run from the repository root with a POSIX shell, Maven and **JDK 11 or later**.
Git is required when running from a checkout.
Set `JAVA_HOME` to use the same JDK for Maven, `javac` and `java`. Otherwise the
script uses the tools on `PATH`. Check the versions in the output before comparing runs.

```sh
./scripts/table_benchmark.sh
```

The script builds a temporary copy of the converter and removes it on exit.
Your JARs and reports in `target/` stay intact. The benchmark stays out of the
library JAR. CI checks that it compiles on JDK 11 and runs no timed conversions.

## Compare revisions

Use the same script and Java source for both runs. The optional directory argument
selects the converter to build, so even a revision without the benchmark works.
For example, compare the 2.3.0 release with the current working tree on the same
idle machine, using a fixed warmup count and heap size.

```sh
git worktree add --detach ../html2openxml-before v2.3.0
opts='-Xms512m -Xmx512m -Dbenchmark.warmups=30 -Dbenchmark.measurements=21'
JAVA_OPTS="$opts" ./scripts/table_benchmark.sh ../html2openxml-before
JAVA_OPTS="$opts" ./scripts/table_benchmark.sh
git worktree remove ../html2openxml-before
```

Repeat both runs to see how much the medians vary. The commit label includes
`-dirty` for tracked or untracked changes under `src/`, `pom.xml`, `.mvn/` or the
benchmark's `scripts/`. With a separate checkout the script prints the benchmark
and converter revisions separately. A source archive without Git metadata gets
the label `unknown`. Git errors in a checkout stop the run.

## What the numbers mean

Each round appends a plain 10 × 10 control table and a 100 × 10 table after
0, 500 and 1,000 numbered paragraphs. The workload isolates basic cell rendering.
It excludes CSS, borders and merged cells. Each conversion uses a fresh converter
and document. Only `convert(html, document)` is timed. Afterward the benchmark
checks prefix order and text, table dimensions and cell text in memory. It allows
empty paragraphs after the table. Failure indices start at zero.

The default heap is `-Xms512m -Xmx512m`. Set `JAVA_OPTS` to replace these options
as in the example above. The benchmark shuffles cases with a fixed seed each round
and restarts the sequence for measurements.

- By default, warmup takes 30 to 90 rounds. Every five rounds the benchmark compares
  each case's median with the previous five. It stops warming up when all six change
  by at most 10% and warns if they still vary at 90 rounds. Set `-Dbenchmark.warmups=N`
  for a fixed count of at least one.
- Each case gets 21 measurements by default. Set `-Dbenchmark.measurements=N` for
  any count of at least five. The median averages the middle pair for even counts.
- Times are in milliseconds. The ratio compares each median with the same table
  after zero paragraphs. Min, p25, p75 and max show the spread. The GC count shows
  how many samples saw a collection counter increase around conversion. All samples
  contribute to the results. There is no timing threshold for passing.

## Illustrative baseline

These three runs used the converter from `v2.3.0` (`f8ba875`) on an Apple M3 Pro
with macOS 26.6.2 arm64, Amazon Corretto 17.0.20.1+12-LTS and Maven 3.9.9.
Each run used the settings above with 30 warmups, 21 measurements per case
and a 512 MiB heap. All values below are in milliseconds.

| Table | Prefix paragraphs | Run 1 median | Run 1 p25–p75 | Run 2 median | Run 3 median |
| --- | ---: | ---: | ---: | ---: | ---: |
| 10 × 10 | 0 | 0.374 | 0.357–0.440 | 0.446 | 0.338 |
| 10 × 10 | 500 | 0.786 | 0.750–0.820 | 0.863 | 0.724 |
| 10 × 10 | 1,000 | 1.261 | 1.191–1.288 | 1.279 | 1.132 |
| 100 × 10 | 0 | 2.410 | 2.295–2.558 | 2.538 | 1.987 |
| 100 × 10 | 500 | 6.444 | 6.319–6.599 | 6.633 | 5.901 |
| 100 × 10 | 1,000 | 10.767 | 10.533–10.813 | 10.917 | 10.074 |
