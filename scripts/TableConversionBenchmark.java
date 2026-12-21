import com.denisfesenko.converter.HtmlToOpenXMLConverter;
import org.docx4j.model.text.TextBlock;
import org.docx4j.model.text.Texts;
import org.docx4j.openpackaging.exceptions.InvalidFormatException;
import org.docx4j.openpackaging.packages.WordprocessingMLPackage;

import java.lang.management.ManagementFactory;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;

/** Local benchmark for appending a table to an existing document. See scripts/README.md. */
public class TableConversionBenchmark {
    private static final int COLUMNS = 10;
    private static final int WARMUPS = 30;
    private static final int MEASUREMENTS = 21;

    private final int rows;
    private final int prefixSize;
    private final String html;
    private final long[] samples = new long[MEASUREMENTS];

    private TableConversionBenchmark(int rows, int prefixSize) {
        this.rows = rows;
        this.prefixSize = prefixSize;
        String row = "<tr>" + "<td>cell</td>".repeat(COLUMNS) + "</tr>";
        html = "<table>" + row.repeat(rows) + "</table>";
    }

    public static void main(String[] args) throws InvalidFormatException {
        if (args.length != 1 || args[0].isBlank()) {
            throw new IllegalArgumentException("Pass the Git commit being benchmarked");
        }
        System.out.println("Commit: " + args[0]);
        System.out.println("JDK: " + System.getProperty("java.vendor") + " " + Runtime.version());
        System.out.println("JVM options: " + ManagementFactory.getRuntimeMXBean().getInputArguments());
        System.out.printf("Per case: %d warmups, %d measurements%n", WARMUPS, MEASUREMENTS);

        var cases = List.of(new TableConversionBenchmark(10, 0), new TableConversionBenchmark(10, 1000),
                new TableConversionBenchmark(100, 0), new TableConversionBenchmark(100, 1000));
        // Interleave cases so every workload warms up before any samples are recorded.
        for (int i = 0; i < WARMUPS; i++) {
            for (var benchmark : cases) {
                benchmark.convertOnce();
            }
        }
        for (int i = 0; i < MEASUREMENTS; i++) {
            for (var benchmark : cases) {
                benchmark.samples[i] = benchmark.convertOnce();
            }
        }
        for (var benchmark : cases) {
            Arrays.sort(benchmark.samples);
            double medianMs = benchmark.samples[MEASUREMENTS / 2] / 1_000_000.0;
            System.out.printf(Locale.ROOT, "%dx%d, %d prefix paragraphs: median %.3f ms%n",
                    benchmark.rows, COLUMNS, benchmark.prefixSize, medianMs);
        }
    }

    private long convertOnce() throws InvalidFormatException {
        var converter = new HtmlToOpenXMLConverter();
        var document = WordprocessingMLPackage.createPackage();
        var main = document.getMainDocumentPart();
        for (int i = 0; i < prefixSize; i++) {
            main.addParagraphOfText("prefix " + i);
        }

        long start = System.nanoTime();
        converter.convert(html, document);
        long elapsed = System.nanoTime() - start;

        validate(Texts.of(document).blocks());
        return elapsed;
    }

    private void validate(List<TextBlock> blocks) {
        if (blocks.size() != prefixSize + 1 || blocks.get(prefixSize).getKind() != TextBlock.Kind.TABLE) {
            throw new IllegalStateException("Expected " + prefixSize + " paragraphs followed by one table");
        }
        for (int i = 0; i < prefixSize; i++) {
            TextBlock block = blocks.get(i);
            if (block.getKind() != TextBlock.Kind.PARAGRAPH || !("prefix " + i).equals(block.getText())) {
                throw new IllegalStateException("Unexpected prefix paragraph at index " + i);
            }
        }
        var tableRows = blocks.get(prefixSize).getRows();
        if (tableRows.size() != rows) {
            throw new IllegalStateException("Expected " + rows + " rows");
        }
        for (var row : tableRows) {
            if (row.getCells().size() != COLUMNS) {
                throw new IllegalStateException("Expected " + COLUMNS + " cells per row");
            }
            for (var cell : row.getCells()) {
                if (cell.getBlocks().size() != 1 || !"cell".equals(cell.getBlocks().get(0).getText())) {
                    throw new IllegalStateException("Unexpected table cell");
                }
            }
        }
    }
}
