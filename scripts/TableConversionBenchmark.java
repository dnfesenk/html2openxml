import com.denisfesenko.converter.HtmlToOpenXMLConverter;
import org.docx4j.model.text.TextBlock;
import org.docx4j.model.text.Texts;
import org.docx4j.openpackaging.exceptions.InvalidFormatException;
import org.docx4j.openpackaging.packages.WordprocessingMLPackage;

import java.io.BufferedWriter;
import java.io.IOException;
import java.lang.management.GarbageCollectorMXBean;
import java.lang.management.ManagementFactory;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.nio.file.attribute.BasicFileAttributes;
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
    private static final List<GarbageCollectorMXBean> COLLECTORS = ManagementFactory.getGarbageCollectorMXBeans();
    private static final List<GarbageCollectorMXBean> SAMPLE_FILTERS = sampleFilters(COLLECTORS);
    private static final boolean GC_COUNTS_AVAILABLE = !SAMPLE_FILTERS.isEmpty()
            && SAMPLE_FILTERS.stream().allMatch(bean -> bean.getCollectionCount() >= 0);

    private final int rows;
    private final int prefixSize;
    private final String html;
    private final long[] samples;
    private final long[] samplesWithoutGc;
    private final List<CollectorStats> collectors = new ArrayList<>();
    private final BenchmarkWarmup warmup = new BenchmarkWarmup();
    private int withoutGc;

    TableConversionBenchmark(int rows, int prefixSize, int measurements) {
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

    public static void main(String[] args) throws InvalidFormatException, IOException {
        int measurements;
        int warmupLimit;
        Path output;
        try {
            if (args.length < 1 || args.length > 2 || args[0].isBlank()) {
                throw new IllegalArgumentException("Usage: TableConversionBenchmark <commit> [scripts-commit]");
            }
            measurements = BenchmarkPom.rounds("benchmark.measurements", 21, 5);
            warmupLimit = BenchmarkPom.rounds("benchmark.warmups", BenchmarkWarmup.MAX_ADAPTIVE_ROUNDS, 1);
            output = BenchmarkPom.outputPath();
        } catch (IllegalArgumentException e) {
            System.err.println(e.getMessage());
            System.exit(2);
            return;
        }
        String scripts = args.length > 1 ? args[1] : "unknown";
        if (output == null) {
            run(args[0], scripts, measurements, warmupLimit, null);
            return;
        }
        try (var csv = new CsvReservation(output)) {
            BufferedWriter writer;
            try {
                writer = csv.open();
            } catch (IOException e) {
                System.err.println("Cannot create benchmark.output at " + output);
                System.err.println(e.getMessage());
                System.exit(2);
                return;
            }
            run(args[0], scripts, measurements, warmupLimit, writer);
        }
        System.out.println("CSV: " + output);
    }

    static final class CsvReservation implements AutoCloseable {
        private final Path output;
        private final Thread hook = new Thread(this::onShutdown, "benchmark-csv-cleanup");
        private BufferedWriter writer;
        private BasicFileAttributes reservation;

        CsvReservation(Path output) {
            this.output = output;
        }

        // The hook must see either a failed open or a fully identified reservation.
        synchronized BufferedWriter open() throws IOException {
            Runtime.getRuntime().addShutdownHook(hook);
            writer = Files.newBufferedWriter(output, StandardOpenOption.CREATE_NEW);
            reservation = Files.readAttributes(output, BasicFileAttributes.class, LinkOption.NOFOLLOW_LINKS);
            return writer;
        }

        private void onShutdown() {
            try {
                finish();
            } catch (IOException e) {
                System.err.println("Cannot clean up " + output + ": " + e.getMessage());
            }
        }

        private synchronized void finish() throws IOException {
            if (writer == null) {
                return;
            }
            writer.close();
            writer = null;
            if (reservation != null) {
                deleteEmptyReservation(output, reservation);
            }
        }

        @Override
        public void close() throws IOException {
            try {
                finish();
            } finally {
                try {
                    Runtime.getRuntime().removeShutdownHook(hook);
                } catch (IllegalStateException ignored) {
                    // Shutdown already started. finish() is safe to call from both threads.
                }
            }
        }
    }

    // The caller may have moved or replaced the file while the benchmark ran.
    private static void deleteEmptyReservation(Path output, BasicFileAttributes reservation) throws IOException {
        var current = Files.readAttributes(output, BasicFileAttributes.class, LinkOption.NOFOLLOW_LINKS);
        boolean sameFile = reservation.fileKey() != null
                ? reservation.fileKey().equals(current.fileKey())
                : reservation.creationTime().equals(current.creationTime());
        if (sameFile && current.isRegularFile() && current.size() == 0) {
            Files.deleteIfExists(output);
        }
    }

    private static void run(String commit, String scripts, int measurements, int warmupLimit, BufferedWriter csv)
            throws InvalidFormatException, IOException {
        String jdk = System.getProperty("java.vendor") + " " + Runtime.version();
        var options = ManagementFactory.getRuntimeMXBean().getInputArguments();
        var heap = ManagementFactory.getMemoryMXBean().getHeapMemoryUsage();
        var names = COLLECTORS.stream().map(GarbageCollectorMXBean::getName).collect(Collectors.toList());
        System.out.println("Commit: " + commit);
        System.out.println("JDK: " + jdk);
        System.out.println("JVM options: " + options);
        System.out.printf(Locale.ROOT, "Heap: initial %d bytes, max %d bytes%n", heap.getInit(), heap.getMax());
        if (options.stream().noneMatch(arg -> arg.startsWith("-Xms"))
                || options.stream().noneMatch(arg -> arg.startsWith("-Xmx")) || heap.getInit() != heap.getMax()) {
            System.err.println("For comparable runs, set -Xms and -Xmx to the same value.");
        }
        System.out.printf(Locale.ROOT, "OS: %s %s, %s, %d available processors%n", System.getProperty("os.name"),
                System.getProperty("os.version"), System.getProperty("os.arch"),
                Runtime.getRuntime().availableProcessors());
        System.out.println("GC: " + String.join(", ", names));
        if (SAMPLE_FILTERS.size() < COLLECTORS.size()) {
            System.out.println("GC filtering uses pause counters. Allocation stalls may go undetected.");
        }

        var cases = new ArrayList<TableConversionBenchmark>();
        for (int rows : List.of(10, 100)) {
            for (int prefix : List.of(0, 500, 1000)) {
                cases.add(new TableConversionBenchmark(rows, prefix, measurements));
            }
        }

        int warmups = warmUp(cases, warmupLimit);
        System.out.printf(Locale.ROOT, "Per case: %d warmup%s, %d measurements%n",
                warmups, warmups == 1 ? "" : "s", measurements);

        // Restart the sequence so the measured order is independent of warmup duration.
        var order = new ArrayList<>(cases);
        var random = new Random(SHUFFLE_SEED);
        for (int i = 0; i < measurements; i++) {
            Collections.shuffle(order, random);
            for (var benchmark : order) {
                benchmark.convertOnce(i, true);
            }
        }
        // Keep document retention and text extraction out of every measured round.
        for (var benchmark : cases) {
            benchmark.checkConversion();
        }
        String metadata = String.join(",", csvField(scripts), csvField(jdk), Long.toString(heap.getInit()),
                Long.toString(heap.getMax()), csvField(String.join(" | ", names)));
        printResults(cases, commit, warmups, csv, metadata);
    }

    private static String csvField(String value) {
        if (value.matches("[A-Za-z0-9.-]+")) {
            return value;
        }
        return "\"" + value.replace("\"", "\"\"") + "\"";
    }

    private static void printResults(List<TableConversionBenchmark> cases, String commit, int warmups,
                                     BufferedWriter csv, String metadata) throws IOException {
        if (csv != null) {
            csv.write("commit,rows,columns,prefix_paragraphs,warmups,measurements,min_ms,p25_ms,median_ms,p75_ms,max_ms,"
                    + "ratio_vs_0,samples_without_gc,median_without_gc_ms,"
                    + "scripts_commit,jdk,heap_initial_bytes,heap_max_bytes,collectors");
            csv.newLine();
        }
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
            double min = percentileMs(samples, 0);
            double p25 = percentileMs(samples, 0.25);
            double median = percentileMs(samples, 0.5);
            double p75 = percentileMs(samples, 0.75);
            double max = percentileMs(samples, 1);
            System.out.printf(Locale.ROOT, "%s: median %.3f ms (%.2fx vs 0), "
                            + "min %.3f, p25 %.3f, p75 %.3f, max %.3f ms%n",
                    benchmark, median, median / baseline, min, p25, p75, max);
            long[] subset = Arrays.copyOf(benchmark.samplesWithoutGc, benchmark.withoutGc);
            Arrays.sort(subset);
            String filtered = subset.length < 3 ? "" : String.format(Locale.ROOT, "%.3f", percentileMs(subset, 0.5));
            System.out.printf(Locale.ROOT, "  Median without observed GC (%d/%d): %s%n", subset.length, samples.length,
                    filtered.isEmpty() ? "n/a (fewer than 3 samples)" : filtered + " ms");
            for (var collector : benchmark.collectors) {
                System.out.println(collector.report());
            }
            if (csv != null) {
                csv.write(String.format(Locale.ROOT, "%s,%d,%d,%d,%d,%d,%.3f,%.3f,%.3f,%.3f,%.3f,%.2f,%d,%s,%s%n",
                        csvField(commit), benchmark.rows, COLUMNS, benchmark.prefixSize, warmups, samples.length,
                        min, p25, median, p75, max, median / baseline, subset.length, filtered, metadata));
            }
        }
    }

    private static int warmUp(List<TableConversionBenchmark> cases, int limit) throws InvalidFormatException {
        boolean adaptive = System.getProperty("benchmark.warmups") == null;
        if (adaptive && !GC_COUNTS_AVAILABLE) {
            System.out.println("GC counters unavailable. Adaptive warmup uses all samples.");
        }
        var order = new ArrayList<>(cases);
        var random = new Random(SHUFFLE_SEED);
        for (int round = 0; round < limit; round++) {
            Collections.shuffle(order, random);
            boolean stable = true;
            for (var benchmark : order) {
                benchmark.convertOnce(round, false);
                stable &= benchmark.warmup.stable();
            }
            if (adaptive && stable) {
                System.out.println("Warmup: adaptive (stable)");
                return round + 1;
            }
        }
        System.out.println(adaptive ? "Warmup: adaptive (not stable)" : "Warmup: fixed");
        return limit;
    }

    private static double percentileMs(long[] samples, double fraction) {
        return BenchmarkWarmup.percentile(samples, samples.length, fraction) / 1_000_000.0;
    }

    // ZGC and Shenandoah can report a concurrent cycle and its pauses separately.
    // A cycle alone does not establish that the application thread paused.
    static List<GarbageCollectorMXBean> sampleFilters(List<GarbageCollectorMXBean> beans) {
        var names = beans.stream().map(GarbageCollectorMXBean::getName).collect(Collectors.toSet());
        return beans.stream().filter(bean -> !bean.getName().endsWith(" Cycles")
                || !names.contains(bean.getName().replaceFirst(" Cycles$", " Pauses"))).collect(Collectors.toList());
    }

    static final class CollectorStats {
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

        boolean finishWithoutGc(boolean measured) {
            long time = bean.getCollectionTime();
            long count = bean.getCollectionCount();
            boolean countKnown = countBefore >= 0 && count >= countBefore;
            boolean timeKnown = timeBefore >= 0 && time >= timeBefore;
            boolean changed = count > countBefore || (timeKnown && time > timeBefore);
            if (measured) {
                if (!timeKnown) {
                    millis = -1;
                } else if (millis >= 0) {
                    millis += time - timeBefore;
                }
                if (!countKnown) {
                    affectedSamples = -1;
                } else if (changed && affectedSamples >= 0) {
                    affectedSamples++;
                }
            }
            return countKnown && !changed;
        }

        String report() {
            return String.format(Locale.ROOT, "  %s: affected samples %s, collection time %s", bean.getName(),
                    affectedSamples < 0 ? "n/a" : affectedSamples, millis < 0 ? "n/a" : millis + " ms");
        }
    }

    private WordprocessingMLPackage newDocument() throws InvalidFormatException {
        var document = WordprocessingMLPackage.createPackage();
        var main = document.getMainDocumentPart();
        for (int i = 0; i < prefixSize; i++) {
            main.addParagraphOfText("prefix " + i);
        }
        return document;
    }

    private void checkConversion() throws InvalidFormatException {
        var document = newDocument();
        new HtmlToOpenXMLConverter().convert(html, document);
        validate(document);
    }

    private void convertOnce(int round, boolean measured) throws InvalidFormatException {
        var converter = new HtmlToOpenXMLConverter();
        var document = newDocument();

        for (var collector : collectors) {
            collector.start();
        }
        long start = System.nanoTime();
        converter.convert(html, document);
        long elapsed = System.nanoTime() - start;

        boolean noGc = !SAMPLE_FILTERS.isEmpty();
        for (var collector : collectors) {
            if (!collector.finishWithoutGc(measured) && SAMPLE_FILTERS.contains(collector.bean)) {
                noGc = false;
            }
        }
        if (measured) {
            samples[round] = elapsed;
            if (noGc) {
                samplesWithoutGc[withoutGc++] = elapsed;
            }
        } else {
            warmup.record(elapsed, noGc || !GC_COUNTS_AVAILABLE);
            // Validate each workload before measuring, keeping text extraction out of the sample loop.
            if (round == 0) {
                validate(document);
            }
        }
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

    void validate(WordprocessingMLPackage document) {
        var blocks = Texts.of(document).blocks().stream()
                .filter(block -> block.getStory() == TextBlock.Story.MAIN).collect(Collectors.toList());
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
