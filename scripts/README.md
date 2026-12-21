# Table conversion benchmark

Run the benchmark from the repository root with Git, Maven and JDK 17 or later on
`PATH`. If you set `JAVA_HOME`, use the same JDK for Maven, `javac` and `java`.

```sh
./scripts/table_benchmark.sh
```

The script runs `mvn clean compile`, resolves the runtime dependencies and compiles
the benchmark separately into `target/benchmark`. It runs only on demand and stays
out of the library JAR and CI.

Each round converts both table sizes after 0 and 1,000 numbered paragraphs. The
10 × 10 table is the control. Each conversion uses a fresh converter and document.
Only `convert(html, document)` is timed. HTML generation and document setup happen
before the timer starts. Afterward, the benchmark checks the prefix text and order,
table dimensions and cell text in memory. It writes no DOCX files.

## Baseline

The medians below come from 21 measurements per case after 30 warmup rounds on
commit `ee92dc771f6b2365166aa84bc71a3198a87239e2` (2.3.0 converter). The run used
an Apple M3 Pro, macOS 26.6.2 arm64, Amazon Corretto 17.0.20.1+12-LTS,
`-Xms512m -Xmx512m` and Maven 3.9.9.

| Table | 0 paragraphs | 1,000 paragraphs |
| --- | ---: | ---: |
| 10 × 10 | 0.542 ms | 1.217 ms |
| 100 × 10 | 2.311 ms | 10.121 ms |

For comparisons, rerun both revisions on the same idle machine with the same JDK
and JVM options. The script prints the commit and marks tracked changes with
`-dirty`. These timings are machine-specific and have no pass/fail threshold.
