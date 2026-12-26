import com.denisfesenko.converter.HtmlToOpenXMLConverter;
import org.docx4j.openpackaging.exceptions.InvalidFormatException;
import org.docx4j.openpackaging.packages.WordprocessingMLPackage;

import javax.management.ObjectName;
import java.lang.management.GarbageCollectorMXBean;
import java.util.List;

/** Checks benchmark bookkeeping and validation without relying on JVM timing. */
public class TableConversionBenchmarkTest {
    public static void main(String[] args) throws InvalidFormatException {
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
        pauses.count = -1;
        stats.start();
        check(!stats.finishWithoutGc(true), "unknown count");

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
        var extra = converter.convert(table);
        extra.getMainDocumentPart().addParagraphOfText("extra");
        extra.getMainDocumentPart().addParagraphOfText("extra");
        reject(benchmark, extra, "expected at most one empty paragraph");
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
