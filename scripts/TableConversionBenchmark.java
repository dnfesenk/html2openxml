import com.denisfesenko.converter.HtmlToOpenXMLConverter;
import org.docx4j.model.text.TextBlock;
import org.docx4j.model.text.Texts;
import org.docx4j.openpackaging.exceptions.InvalidFormatException;
import org.docx4j.openpackaging.packages.WordprocessingMLPackage;

import java.lang.management.GarbageCollectorMXBean;
import java.lang.management.ManagementFactory;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Random;
import java.util.stream.Collectors;

/** Local benchmark for appending a table to an existing document. See scripts/README.md. */
public class TableConversionBenchmark {
    private static final int COLUMNS = 10;
    private static final int SHUFFLE_SEED = 26;
    private static final int WARMUP_WINDOW = 5;
    private static final int MAX_ROUNDS = 100_000;
    private static final List<GarbageCollectorMXBean> COLLECTORS = ManagementFactory.getGarbageCollectorMXBeans();

    private final int rows;
    private final int prefixSize;
    private final String html;
    private final long[] samples;
    private final long[] samplesWithoutGc;
    private final List<CollectorStats> collectors = new ArrayList<>();
    private final long[] warmupSamples = new long[WARMUP_WINDOW];
    private long previousMedian;
    private int withoutGc;

    private TableConversionBenchmark(int rows, int prefixSize, int measurements) {
        this.rows = rows;
        this.prefixSize = prefixSize;
        samples = new long[measurements];
        samplesWithoutGc = new long[measurements];
        for (var collector : COLLECTORS) {
            collectors.add(new CollectorStats(collector));
        }
        String row = "<tr>" + "<td>cell</td>".repeat(COLUMNS) + "</tr>";
        html = "<table>" + row.repeat(rows) + "</table>";
    }

    public static void main(String[] args) throws InvalidFormatException {
        if (args.length != 1 || args[0].isBlank()) {
            throw new IllegalArgumentException("Pass the Git commit being benchmarked");
        }
        int measurements;
        int warmupLimit;
        try {
            measurements = rounds("benchmark.measurements", 21, 5);
            warmupLimit = rounds("benchmark.warmups", 90, 1);
        } catch (IllegalArgumentException e) {
            System.err.println(e.getMessage());
            System.exit(2);
            return;
        }
        System.out.println("Commit: " + args[0]);
        System.out.println("JDK: " + System.getProperty("java.vendor") + " " + Runtime.version());
        System.out.println("JVM options: " + ManagementFactory.getRuntimeMXBean().getInputArguments());
        System.out.printf("OS: %s %s, %s, %d available processors%n", System.getProperty("os.name"),
                System.getProperty("os.version"), System.getProperty("os.arch"),
                Runtime.getRuntime().availableProcessors());
        System.out.println("GC: " + COLLECTORS.stream().map(GarbageCollectorMXBean::getName)
                .collect(Collectors.joining(", ")));

        var cases = new ArrayList<TableConversionBenchmark>();
        for (int rows : List.of(10, 100)) {
            for (int prefix : List.of(0, 500, 1000)) {
                cases.add(new TableConversionBenchmark(rows, prefix, measurements));
            }
        }

        int warmups = warmUp(cases, warmupLimit);
        System.out.printf("Per case: %d warmup%s, %d measurements%n", warmups, warmups == 1 ? "" : "s", measurements);

        // Restart the sequence so the measured order is independent of warmup duration.
        var order = new ArrayList<>(cases);
        var random = new Random(SHUFFLE_SEED);
        for (int i = 0; i < measurements; i++) {
            Collections.shuffle(order, random);
            for (var benchmark : order) {
                benchmark.samples[i] = benchmark.convertOnce(true);
            }
        }

        printResults(cases);
    }

    private static void printResults(List<TableConversionBenchmark> cases) {
        var baselines = new HashMap<Integer, Double>();
        for (var benchmark : cases) {
            Arrays.sort(benchmark.samples);
            if (benchmark.prefixSize == 0) {
                baselines.put(benchmark.rows, percentileMs(benchmark.samples, 0.5));
            }
        }
        for (var benchmark : cases) {
            Double baseline = baselines.get(benchmark.rows);
            if (baseline == null || baseline <= 0) {
                throw benchmark.failure("missing or zero median for the matching zero-prefix case");
            }
            long[] samples = benchmark.samples;
            double median = percentileMs(samples, 0.5);
            System.out.printf(Locale.ROOT, "%s: median %.3f ms (%.2fx vs 0), "
                            + "min %.3f, p25 %.3f, p75 %.3f, max %.3f ms%n",
                    benchmark, median, median / baseline, percentileMs(samples, 0),
                    percentileMs(samples, 0.25), percentileMs(samples, 0.75), percentileMs(samples, 1));
            long[] subset = Arrays.copyOf(benchmark.samplesWithoutGc, benchmark.withoutGc);
            Arrays.sort(subset);
            System.out.printf("  Median without observed GC (%d/%d): %s%n", subset.length, samples.length,
                    subset.length == 0 ? "n/a" : String.format(Locale.ROOT, "%.3f ms", percentileMs(subset, 0.5)));
            for (var collector : benchmark.collectors) {
                collector.print();
            }
        }
    }

    private static int rounds(String property, int fallback, int minimum) {
        String value = System.getProperty(property);
        if (value == null) {
            return fallback;
        }
        int count;
        try {
            count = Integer.parseInt(value);
        } catch (NumberFormatException e) {
            throw new IllegalArgumentException(property + " must be an integer, got '" + value + "'");
        }
        if (count < minimum || count > MAX_ROUNDS) {
            throw new IllegalArgumentException(property + " must be between " + minimum + " and " + MAX_ROUNDS
                    + ", got " + count);
        }
        return count;
    }

    private static int warmUp(List<TableConversionBenchmark> cases, int limit) throws InvalidFormatException {
        boolean adaptive = System.getProperty("benchmark.warmups") == null;
        int stableWindows = 0;
        var order = new ArrayList<>(cases);
        var random = new Random(SHUFFLE_SEED);
        for (int round = 0; round < limit; round++) {
            Collections.shuffle(order, random);
            for (var benchmark : order) {
                benchmark.warmupSamples[round % WARMUP_WINDOW] = benchmark.convertOnce(false);
            }
            int completed = round + 1;
            if (adaptive && completed % WARMUP_WINDOW == 0) {
                boolean stable = true;
                for (var benchmark : order) {
                    stable &= benchmark.stableWarmup();
                }
                stableWindows = stable ? stableWindows + 1 : 0;
                if (completed >= 30 && stableWindows >= 2) {
                    System.out.println("Warmup: adaptive (stable)");
                    return completed;
                }
            }
        }
        System.out.println(adaptive ? "Warmup: adaptive (not stable)" : "Warmup: fixed");
        return limit;
    }

    private boolean stableWarmup() {
        Arrays.sort(warmupSamples);
        long median = warmupSamples[WARMUP_WINDOW / 2];
        boolean stable = Math.abs(median - previousMedian) <= Math.max(previousMedian * 0.10, 20_000);
        previousMedian = median;
        return stable;
    }

    // Linearly interpolate between adjacent sorted samples, including the middle pair for even counts.
    private static double percentileMs(long[] samples, double fraction) {
        double index = fraction * (samples.length - 1);
        long lower = samples[(int) index];
        long upper = samples[(int) Math.ceil(index)];
        return (lower + (upper - lower) * (index - (int) index)) / 1_000_000.0;
    }

    // Cycle and pause counters can overlap. Keep each MXBean's measurements separate.
    private static final class CollectorStats {
        private final GarbageCollectorMXBean bean;
        private long countBefore;
        private long timeBefore;
        private int affectedSamples;
        private long millis;

        CollectorStats(GarbageCollectorMXBean bean) {
            this.bean = bean;
        }

        void start() {
            countBefore = bean.getCollectionCount();
            timeBefore = bean.getCollectionTime();
        }

        boolean finishWithoutGc() {
            long time = bean.getCollectionTime();
            long count = bean.getCollectionCount();
            if (timeBefore < 0 || time < timeBefore) {
                millis = -1;
            } else if (millis >= 0) {
                millis += time - timeBefore;
            }
            if (countBefore < 0 || count < countBefore) {
                affectedSamples = -1;
                return false;
            }
            if (count > countBefore || (timeBefore >= 0 && time > timeBefore)) {
                if (affectedSamples >= 0) {
                    affectedSamples++;
                }
                return false;
            }
            return true;
        }

        void print() {
            System.out.printf("  %s: affected samples %s, collection time %s%n", bean.getName(),
                    affectedSamples < 0 ? "n/a" : affectedSamples, millis < 0 ? "n/a" : millis + " ms");
        }
    }

    private long convertOnce(boolean measured) throws InvalidFormatException {
        var converter = new HtmlToOpenXMLConverter();
        var document = WordprocessingMLPackage.createPackage();
        var main = document.getMainDocumentPart();
        for (int i = 0; i < prefixSize; i++) {
            main.addParagraphOfText("prefix " + i);
        }

        for (var collector : collectors) {
            collector.start();
        }
        long start = System.nanoTime();
        converter.convert(html, document);
        long elapsed = System.nanoTime() - start;

        if (measured) {
            boolean noGc = !collectors.isEmpty();
            for (var collector : collectors) {
                noGc &= collector.finishWithoutGc();
            }
            if (noGc) {
                samplesWithoutGc[withoutGc++] = elapsed;
            }
        }
        validate(Texts.of(document).blocks());
        return elapsed;
    }

    @Override
    public String toString() {
        return rows + "x" + COLUMNS + ", " + prefixSize + " prefix paragraphs";
    }

    private IllegalStateException failure(String message) {
        return new IllegalStateException(this + ": " + message);
    }

    private static String describe(TextBlock block) {
        return block.getKind() == TextBlock.Kind.PARAGRAPH ? "paragraph '" + block.getText() + "'"
                : block.getKind().toString();
    }

    private void validate(List<TextBlock> blocks) {
        if (blocks.size() <= prefixSize) {
            throw failure("expected " + prefixSize + " paragraphs followed by a table, got "
                    + blocks.size() + " blocks");
        }
        for (int i = 0; i < prefixSize; i++) {
            TextBlock block = blocks.get(i);
            if (block.getKind() != TextBlock.Kind.PARAGRAPH || !("prefix " + i).equals(block.getText())) {
                throw failure("block " + i + ": expected paragraph 'prefix " + i + "', got " + describe(block));
            }
        }
        var table = blocks.get(prefixSize);
        if (table.getKind() != TextBlock.Kind.TABLE) {
            throw failure("block " + prefixSize + ": expected table, got " + describe(table));
        }
        int trailing = blocks.size() - prefixSize - 1;
        if (trailing > 1) {
            throw failure("expected at most one empty paragraph after table, got " + trailing + " blocks");
        }
        if (trailing == 1) {
            int i = prefixSize + 1;
            var block = blocks.get(i);
            if (block.getKind() != TextBlock.Kind.PARAGRAPH || !block.getText().isEmpty()) {
                throw failure("block " + i + ": expected empty paragraph after table, got " + describe(block));
            }
        }

        var tableRows = table.getRows();
        if (tableRows.size() != rows) {
            throw failure("expected " + rows + " rows, got " + tableRows.size());
        }
        for (int r = 0; r < rows; r++) {
            var cells = tableRows.get(r).getCells();
            if (cells.size() != COLUMNS) {
                throw failure("row " + r + ": expected " + COLUMNS + " cells, got " + cells.size());
            }
            for (int c = 0; c < COLUMNS; c++) {
                var content = cells.get(c).getBlocks();
                if (content.size() != 1) {
                    throw failure("row " + r + ", cell " + c + ": expected 1 block, got " + content.size());
                }
                var block = content.get(0);
                if (block.getKind() != TextBlock.Kind.PARAGRAPH || !"cell".equals(block.getText())) {
                    throw failure("row " + r + ", cell " + c + ": expected paragraph 'cell', got " + describe(block));
                }
            }
        }
    }
}
