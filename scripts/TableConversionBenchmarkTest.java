import com.denisfesenko.converter.HtmlToOpenXMLConverter;
import org.docx4j.openpackaging.exceptions.InvalidFormatException;
import org.docx4j.openpackaging.packages.WordprocessingMLPackage;

import javax.management.ObjectName;
import java.lang.management.GarbageCollectorMXBean;
import java.util.List;

/** Checks benchmark bookkeeping and validation without relying on JVM timing. */
public class TableConversionBenchmarkTest {
    public static void main(String[] args) throws InvalidFormatException {
        // A NUL cannot be passed through the shell, but every file system rejects it.
        System.setProperty("benchmark.output", "invalid\0file.csv");
        try {
            BenchmarkPom.outputPath();
            throw new AssertionError("Accepted an invalid CSV path");
        } catch (IllegalArgumentException e) {
            check(e.getMessage().startsWith("Invalid benchmark.output:"), e.getMessage());
        } finally {
            System.clearProperty("benchmark.output");
        }

        var cycles = new Collector("ZGC Cycles");
        var pauses = new Collector("ZGC Pauses");
        var other = new Collector("G1 Young Generation");
        check(TableConversionBenchmark.sampleFilters(List.of(cycles, pauses, other)).equals(List.of(pauses, other)),
                "paired cycle counter excluded");
        check(TableConversionBenchmark.sampleFilters(List.of(cycles)).equals(List.of(cycles)),
                "keep a counter with no matching pause bean");

        var stats = new TableConversionBenchmark.CollectorStats(pauses);
        stats.start();
        check(stats.finishWithoutGc(true), "unchanged counters");
        stats.start();
        pauses.count++;
        check(!stats.finishWithoutGc(true), "sub-millisecond pause");
        stats.start();
        pauses.time++;
        check(!stats.finishWithoutGc(false), "elapsed time changed during warmup");
        check(stats.report().equals("  ZGC Pauses: affected samples 1, collection time 0 ms"),
                "warmup counters must not affect the report");
        stats.start();
        pauses.count += 2;
        pauses.time += 7;
        check(!stats.finishWithoutGc(true), "multiple pauses in a sample");
        check(stats.report().equals("  ZGC Pauses: affected samples 2, collection time 7 ms"),
                "count each affected sample once and accumulate elapsed time");
        pauses.count = -1;
        pauses.time = -1;
        stats.start();
        check(!stats.finishWithoutGc(true), "unknown count");
        check(stats.report().equals("  ZGC Pauses: affected samples n/a, collection time n/a"),
                "unknown counters");

        String cell = "<td>cell</td>";
        String row = "<tr>" + cell.repeat(10) + "</tr>";
        String table = "<table>" + row.repeat(2) + "</table>";
        var benchmark = new TableConversionBenchmark(2, 0, 5);
        var converter = new HtmlToOpenXMLConverter();
        benchmark.validate(converter.convert(table));
        reject(benchmark, converter.convert("<table>" + row + "</table>"), "expected 2 rows, got 1");
        String narrow = table.replace(cell.repeat(10), cell.repeat(9));
        reject(benchmark, converter.convert(narrow), "row 0: expected 10 cells, got 9");
        reject(benchmark, converter.convert(table.replaceFirst("cell", "wrong")), "cell 0: expected paragraph 'cell'");
        String twoBlocks = table.replaceFirst(cell, "<td><p>cell</p><p>extra</p></td>");
        reject(benchmark, converter.convert(twoBlocks), "cell 0: expected 1 block, got 2");
        var extra = converter.convert(table);
        extra.getMainDocumentPart().getContent().subList(1, extra.getMainDocumentPart().getContent().size()).clear();
        extra.getMainDocumentPart().addParagraphOfText("extra");
        reject(benchmark, extra, "expected empty paragraph after table");
        extra.getMainDocumentPart().addParagraphOfText("extra");
        reject(benchmark, extra, "expected at most one empty paragraph");

        var prefixed = new TableConversionBenchmark(2, 2, 5);
        var document = WordprocessingMLPackage.createPackage();
        var main = document.getMainDocumentPart();
        main.addParagraphOfText("prefix 0");
        main.addParagraphOfText("prefix 1");
        reject(prefixed, document, "expected 2 paragraphs followed by a table");
        converter.convert(table, document);
        prefixed.validate(document);
        java.util.Collections.swap(main.getContent(), 0, 1);
        reject(prefixed, document, "expected paragraph 'prefix 0'");
    }

    private static void reject(TableConversionBenchmark benchmark, WordprocessingMLPackage document, String expected) {
        try {
            benchmark.validate(document);
            throw new AssertionError("Missing failure for " + expected);
        } catch (IllegalStateException e) {
            check(e.getMessage().contains(expected), e.getMessage());
        }
    }

    private static void check(boolean condition, String message) {
        if (!condition) throw new AssertionError(message);
    }

    private static final class Collector implements GarbageCollectorMXBean {
        final String name;
        long count;
        long time;

        Collector(String name) { this.name = name; }

        public String getName() { return name; }
        public long getCollectionCount() { return count; }
        public long getCollectionTime() { return time; }
        public boolean isValid() { return true; }
        public String[] getMemoryPoolNames() { return new String[0]; }
        public ObjectName getObjectName() { throw new UnsupportedOperationException(); }
    }
}
