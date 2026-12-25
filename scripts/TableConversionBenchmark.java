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
import java.util.List;
import java.util.Locale;
import java.util.Random;

/** Local benchmark for appending a table to an existing document. See scripts/README.md. */
public class TableConversionBenchmark {
    private static final int COLUMNS = 10;
    private static final int SHUFFLE_SEED = 26;
    private static final int WARMUP_WINDOW = 5;
    private static final List<GarbageCollectorMXBean> COLLECTORS = ManagementFactory.getGarbageCollectorMXBeans();

    private final int rows;
    private final int prefixSize;
    private final String html;
    private final long[] samples;
    private final long[] warmupSamples = new long[WARMUP_WINDOW];
    private long previousMedian;
    private int samplesWithGc;

    private TableConversionBenchmark(int rows, int prefixSize, int measurements) {
        this.rows = rows;
        this.prefixSize = prefixSize;
        samples = new long[measurements];
        String row = "<tr>" + "<td>cell</td>".repeat(COLUMNS) + "</tr>";
        html = "<table>" + row.repeat(rows) + "</table>";
    }

    public static void main(String[] args) throws InvalidFormatException {
        if (args.length != 1 || args[0].isBlank()) {
            throw new IllegalArgumentException("Pass the Git commit being benchmarked");
        }
        int measurements = rounds("benchmark.measurements", 21, 5);
        System.out.println("Commit: " + args[0]);
        System.out.println("JDK: " + System.getProperty("java.vendor") + " " + Runtime.version());
        System.out.println("JVM options: " + ManagementFactory.getRuntimeMXBean().getInputArguments());

        var cases = new ArrayList<TableConversionBenchmark>();
        for (int rows : List.of(10, 100)) {
            for (int prefix : List.of(0, 500, 1000)) {
                cases.add(new TableConversionBenchmark(rows, prefix, measurements));
            }
        }

        int warmups = warmUp(cases);
        System.out.printf("Per case: %d warmups, %d measurements%n", warmups, measurements);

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
        double baseline = 0;
        for (var benchmark : cases) {
            Arrays.sort(benchmark.samples);
            double median = benchmark.percentileMs(0.5);
            if (benchmark.prefixSize == 0) {
                baseline = median;
            }
            System.out.printf(Locale.ROOT, "%s: median %.3f ms (%.2fx vs 0), "
                            + "min %.3f, p25 %.3f, p75 %.3f, max %.3f ms, samples with GC: %s%n",
                    benchmark, median, median / baseline, benchmark.percentileMs(0),
                    benchmark.percentileMs(0.25), benchmark.percentileMs(0.75), benchmark.percentileMs(1),
                    benchmark.samplesWithGc < 0 ? "n/a" : benchmark.samplesWithGc);
        }
    }

    private static int rounds(String property, int fallback, int minimum) {
        int count = Integer.parseInt(System.getProperty(property, Integer.toString(fallback)));
        if (count < minimum) {
            throw new IllegalArgumentException(property + " must be at least " + minimum + ", got " + count);
        }
        return count;
    }

    private static int warmUp(List<TableConversionBenchmark> cases) throws InvalidFormatException {
        boolean adaptive = System.getProperty("benchmark.warmups") == null;
        int limit = rounds("benchmark.warmups", 90, 1);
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
                if (completed >= 30 && stable) {
                    return completed;
                }
            }
        }
        if (adaptive) {
            System.err.println("Warmup medians still varied by over 10% at " + limit + " rounds.");
        }
        return limit;
    }

    private boolean stableWarmup() {
        Arrays.sort(warmupSamples);
        long median = warmupSamples[WARMUP_WINDOW / 2];
        boolean stable = Math.abs(median - previousMedian) <= previousMedian * 0.10;
        previousMedian = median;
        return stable;
    }

    // Linearly interpolate between adjacent sorted samples, including the middle pair for even counts.
    private double percentileMs(double fraction) {
        double index = fraction * (samples.length - 1);
        long lower = samples[(int) index];
        long upper = samples[(int) Math.ceil(index)];
        return (lower + (upper - lower) * (index - (int) index)) / 1_000_000.0;
    }

    private static long collections() {
        if (COLLECTORS.isEmpty()) {
            return -1;
        }
        long total = 0;
        for (var collector : COLLECTORS) {
            long count = collector.getCollectionCount();
            if (count < 0) {
                return -1;
            }
            total += count;
        }
        return total;
    }

    private long convertOnce(boolean measured) throws InvalidFormatException {
        var converter = new HtmlToOpenXMLConverter();
        var document = WordprocessingMLPackage.createPackage();
        var main = document.getMainDocumentPart();
        for (int i = 0; i < prefixSize; i++) {
            main.addParagraphOfText("prefix " + i);
        }

        long before = collections();
        long start = System.nanoTime();
        converter.convert(html, document);
        long elapsed = System.nanoTime() - start;
        long after = collections();

        if (measured) {
            if (before < 0 || after < 0) {
                samplesWithGc = -1;
            } else if (after > before && samplesWithGc >= 0) {
                samplesWithGc++;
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
        for (int i = prefixSize + 1; i < blocks.size(); i++) {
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
