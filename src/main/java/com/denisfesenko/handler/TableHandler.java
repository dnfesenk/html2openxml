package com.denisfesenko.handler;

import com.denisfesenko.converter.HtmlToOpenXMLConverter;
import com.denisfesenko.core.TagHandler;
import com.denisfesenko.internal.SectionLayout;
import com.denisfesenko.util.CellWrapper;
import com.denisfesenko.util.Constants;
import com.denisfesenko.util.ConverterUtils;
import com.denisfesenko.util.RunUtils;
import org.docx4j.XmlUtils;
import org.docx4j.jaxb.McSourceBindings;
import org.docx4j.model.table.TblFactory;
import org.docx4j.openpackaging.packages.WordprocessingMLPackage;
import org.docx4j.openpackaging.parts.relationships.Namespaces;
import org.docx4j.wml.CTBackground;
import org.docx4j.wml.ContentAccessor;
import org.docx4j.wml.P;
import org.docx4j.wml.Tbl;
import org.docx4j.wml.TblWidth;
import org.docx4j.wml.Tc;
import org.docx4j.wml.Tr;
import org.jsoup.nodes.Element;
import org.jsoup.nodes.Document;
import org.jsoup.nodes.Node;
import org.jsoup.select.Elements;

import java.math.BigInteger;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.NavigableMap;
import java.util.Objects;
import java.util.TreeMap;

import static com.denisfesenko.handler.HandlerContext.OUTPUT_KEY;

/**
 * This class handles the conversion of HTML tables to WordprocessingMLPackage format.
 */
public class TableHandler implements TagHandler {

    /**
     * Reserved implementation tag for inherited cell styles; not a custom-handler extension point.
     */
    public static final String INHERITED_STYLE_TAG = "html2openxml-inherited-style";

    private static final int MAX_TABLE_GRID_CELLS = 100_000;

    private final boolean strictValidation;
    private final ThreadLocal<TableInvocation> invocation = new ThreadLocal<>();
    private volatile HtmlToOpenXMLConverter standaloneConverter;

    private static final class TableInvocation {
        private final Node node;
        private final WordprocessingMLPackage target;
        private final HtmlToOpenXMLConverter converter;

        private TableInvocation(Node node, WordprocessingMLPackage target, HtmlToOpenXMLConverter converter) {
            this.node = node;
            this.target = target;
            this.converter = converter;
        }
    }

    /**
     * Creates a standalone handler with the historical strict validation behavior.
     */
    public TableHandler() {
        this(true);
    }

    /**
     * Creates a handler with optional strict attribute validation.
     *
     * @param strictValidation whether unknown merge values cause errors
     */
    public TableHandler(boolean strictValidation) {
        this.strictValidation = strictValidation;
    }

    /**
     * Converts a table using the current invocation's converter or the converter
     * configured for standalone calls with {@link #addConverter}.
     *
     * @param node          The input HTML node to be processed.
     * @param wordMLPackage The WordprocessingMLPackage instance where the converted content
     *                      will be added.
     */
    @Override
    public void handleTag(Node node, WordprocessingMLPackage wordMLPackage) {
        renderTable(node, wordMLPackage, invocationConverterOrStandalone(invocation.get()));
    }

    private HtmlToOpenXMLConverter invocationConverterOrStandalone(TableInvocation current) {
        return current != null && current.converter != null ? current.converter : standaloneConverter;
    }

    /**
     * Converts a table using the converter associated with this invocation.
     * The default implementation delegates to the two-argument overload so existing
     * subclasses can customize table handling through either overload.
     *
     * @param node the HTML table node
     * @param wordMLPackage the target document
     * @param converter the converter to use for table cell content
     */
    public void handleTag(Node node, WordprocessingMLPackage wordMLPackage, HtmlToOpenXMLConverter converter) {
        TableInvocation previous = invocation.get();
        // A two-argument override can delegate back to this overload for the same table.
        if (previous != null && previous.node == node && previous.target == wordMLPackage) {
            renderTable(node, wordMLPackage, converter != null ? converter : invocationConverterOrStandalone(previous));
            return;
        }
        invocation.set(new TableInvocation(node, wordMLPackage, converter));
        try {
            handleTag(node, wordMLPackage);
        } finally {
            if (previous == null) {
                invocation.remove();
            } else {
                invocation.set(previous);
            }
        }
    }

    private void renderTable(Node node, WordprocessingMLPackage wordMLPackage, HtmlToOpenXMLConverter converter) {
        Element rootNode = (Element) node;
        Element docTable = rootNode.selectFirst("table");
        if (docTable != null) {
            CellWrapper[][] cellMatrix = parseTable(new Elements(docTable.select("tr").stream()
                    .filter(tr -> tr.closest("table") == docTable).collect(java.util.stream.Collectors.toList())));
            int maxCols = getMaxColumns(cellMatrix);
            if (maxCols == 0) return;
            int cellWidthTwips = HandlerContext.writableWidthTwips(wordMLPackage) / maxCols;
            Object output = wordMLPackage.getUserData(OUTPUT_KEY);
            Tbl table = createTableWithSettings(cellMatrix, maxCols, cellWidthTwips, docTable, wordMLPackage, converter);
            if ("none".equalsIgnoreCase(ConverterUtils.getStyleProperty(docTable.attr(Constants.STYLE), "border"))) {
                ConverterUtils.setBorderlessStyle(table);
            }
            ContentAccessor destination = output instanceof ContentAccessor
                    ? (ContentAccessor) output : wordMLPackage.getMainDocumentPart();
            destination.getContent().add(table);
        }
    }

    /**
     * This method returns whether the tag handler can be applied to multiple tags.
     *
     * @return false, as the TableHandler should not be applied to multiple tags.
     */
    @Override
    public boolean isRepeatable() {
        return false;
    }

    /**
     * Sets the converter used by the two-argument handleTag method.
     *
     * @param converter The HtmlToOpenXMLConverter instance.
     * @return The TableHandler instance.
     */
    public TableHandler addConverter(HtmlToOpenXMLConverter converter) {
        this.standaloneConverter = converter;
        return this;
    }

    private Tbl createTableWithSettings(CellWrapper[][] cellMatrix, int maxCols, int cellWidthTwips, Element docTable,
                                        WordprocessingMLPackage wordMLPackage, HtmlToOpenXMLConverter converter) {
        Tbl table = TblFactory.createTable(cellMatrix.length, maxCols, cellWidthTwips);
        TblWidth tableWidth = RunUtils.getObjectFactory().createTblWidth();
        tableWidth.setW(getTableWidthFromStyle(docTable.attr(Constants.STYLE)));
        tableWidth.setType("pct");
        table.getTblPr().setTblW(tableWidth);
        ConverterUtils.fillTblLook(table.getTblPr().getTblLook());
        ConverterUtils.fillTblGrid(table, cellMatrix[0]);
        int i = 0;
        for (CellWrapper[] tblRow : cellMatrix) {
            Tr row = (Tr) table.getContent().get(i);
            i++;
            int d = 0;
            for (CellWrapper tblCol : tblRow) {
                processTableCell(tblCol, row, d, wordMLPackage, converter);
                d++;
            }
        }
        return table;
    }

    private int getMaxColumns(CellWrapper[][] cellMatrix) {
        return Arrays.stream(cellMatrix)
                .mapToInt(row -> Arrays.stream(row).mapToInt(TableHandler::columnSpan).sum())
                .max().orElse(0);
    }

    private CellWrapper[][] parseTable(Elements trs) {
        CellWrapper[][] cellMatrix = new CellWrapper[trs.size()][];
        if (trs.isEmpty()) return cellMatrix;

        // TblFactory allocates a rectangular grid, including slots covered by spans.
        int columnLimit = MAX_TABLE_GRID_CELLS / trs.size();
        NavigableMap<Integer, VerticalSpan> activeSpans = new TreeMap<>();
        CellWrapper blank = new CellWrapper().setStyle("").setMerge("");
        int groupEnd = 0;
        for (int i = 0; i < trs.size(); i++) {
            Element tr = trs.get(i);
            if (i == groupEnd) {
                do {
                    groupEnd++;
                } while (groupEnd < trs.size() && trs.get(groupEnd).parent() == tr.parent());
            }
            int rowIndex = i;
            activeSpans.values().removeIf(span -> span.endRow <= rowIndex);
            List<CellWrapper> row = new ArrayList<>();
            int column = 0;
            for (Element td : tr.select("> td, > th")) {
                BigInteger colspan = parseColspan(td.attr("colspan"));
                int width = colspan == null ? 1 : colspan.intValueExact();
                Map.Entry<Integer, VerticalSpan> next = activeSpans.ceilingEntry(column);
                // Keep a cell contiguous even if its colspan would overlap a vertical span.
                while (next != null && next.getKey() < column + width) {
                    column = appendContinuation(row, column, next, blank);
                    next = activeSpans.ceilingEntry(column);
                }
                if (column + width > columnLimit) {
                    throw new IllegalArgumentException("Table exceeds the limit of " + MAX_TABLE_GRID_CELLS + " grid cells");
                }

                CellWrapper cell = new CellWrapper().setContent(cellContentWithInheritedStyles(td))
                        .setStyle(td.attr(Constants.STYLE)).setMerge(td.attr("merge")).setColspan(colspan);
                String merge = cell.getMerge();
                if (!merge.isBlank() && !"restart".equals(merge) && !"continue".equals(merge)) {
                    if (strictValidation) {
                        throw new IllegalArgumentException("Merge value must be restart or continue");
                    }
                    cell.setMerge("");
                }
                int rowspan = parseSpan(td.attr("rowspan"), 65_534);
                int remainingRows = groupEnd - i;
                int height = rowspan == 0 ? remainingRows : Math.min(rowspan, remainingRows);
                if (height > 1) {
                    cell.setMerge("restart");
                    CellWrapper continuation = new CellWrapper().setStyle(cell.getStyle())
                            .setMerge("continue").setColspan(colspan);
                    activeSpans.put(column, new VerticalSpan(i + height, continuation));
                }
                row.add(cell);
                column += width;
            }
            for (Map.Entry<Integer, VerticalSpan> next : activeSpans.tailMap(column).entrySet()) {
                column = appendContinuation(row, column, next, blank);
            }
            cellMatrix[i] = row.toArray(new CellWrapper[0]);
        }
        return cellMatrix;
    }

    private static int appendContinuation(List<CellWrapper> row, int column,
                                          Map.Entry<Integer, VerticalSpan> span, CellWrapper blank) {
        while (column < span.getKey()) {
            row.add(blank);
            column++;
        }
        CellWrapper continuation = span.getValue().continuation;
        row.add(continuation);
        return column + columnSpan(continuation);
    }

    private static int columnSpan(CellWrapper cell) {
        return cell.getColspan() == null ? 1 : cell.getColspan().intValueExact();
    }

    private static final class VerticalSpan {
        private final int endRow;
        private final CellWrapper continuation;

        private VerticalSpan(int endRow, CellWrapper continuation) {
            this.endRow = endRow;
            this.continuation = continuation;
        }
    }

    private static String cellContentWithInheritedStyles(Element cell) {
        List<String> inheritedStyles = new ArrayList<>();
        // Cells are converted as separate fragments. Keep inherited text declarations in
        // transparent wrappers without re-running outer table or custom tag handlers.
        for (Node source = cell; source != null; source = source.parentNode()) {
            StringBuilder style = new StringBuilder();
            for (String property : List.of("color", "font-size", "font-weight", "font-style")) {
                String value = ConverterUtils.getStyleProperty(source.attr("style"), property);
                if (value != null) style.append(property).append(':').append(value).append(';');
            }
            if (source instanceof Element && (((Element) source).isBlock() || INHERITED_STYLE_TAG.equals(source.nodeName()))) {
                String alignment = ConverterUtils.getStyleProperty(source.attr("style"), "text-align");
                if (alignment != null) style.append("text-align:").append(alignment).append(';');
            }
            if (style.length() > 0) {
                inheritedStyles.add(style.toString());
            }
        }
        if (inheritedStyles.isEmpty()) return cell.html();
        Document fragment = Document.createShell("");
        fragment.outputSettings().prettyPrint(false);
        Element content = fragment.body().appendElement(INHERITED_STYLE_TAG).html(cell.html());
        for (String style : inheritedStyles) {
            Element wrapper = fragment.body().appendElement(INHERITED_STYLE_TAG).attr("style", style);
            wrapper.appendChild(content);
            content = wrapper;
        }
        return content.outerHtml();
    }

    private static BigInteger parseColspan(String value) {
        int span = parseSpan(value, 1000);
        return span > 1 ? BigInteger.valueOf(span) : null;
    }

    private static int parseSpan(String value, int limit) {
        int index = 0;
        while (index < value.length() && " \t\n\f\r".indexOf(value.charAt(index)) >= 0) {
            index++;
        }
        boolean negative = index < value.length() && value.charAt(index) == '-';
        if (negative || (index < value.length() && value.charAt(index) == '+')) {
            index++;
        }
        int start = index;
        int span = 0;
        for (; index < value.length(); index++) {
            char digit = value.charAt(index);
            if (digit < '0' || digit > '9') break;
            span = Math.min(limit, span * 10 + digit - '0');
        }
        return index == start || (negative && span != 0) ? 1 : span;
    }

    private void processTableCell(CellWrapper tblCol, Tr row, int cellIndex,
                                  WordprocessingMLPackage wordMLPackage, HtmlToOpenXMLConverter converter) {
        Tc column = (Tc) row.getContent().get(cellIndex);
        BigInteger colspan = tblCol.getColspan();
        if (!tblCol.getStyle().isBlank() || !tblCol.getMerge().isBlank() || colspan != null) {
            tblCol.setCellParams(column);
            if (colspan != null) {
                int elementsToRemove = colspan.intValue() - 1;
                int startIndex = row.getContent().size() - elementsToRemove;
                row.getContent().subList(startIndex, row.getContent().size()).clear();
            }
        }
        if (tblCol.getContent() == null) return;
        Objects.requireNonNull(converter, "Call addConverter or pass a converter to handleTag");
        if (converter.getClass() == HtmlToOpenXMLConverter.class) {
            // Hand the cell to convert through the existing output scope. The converter
            // installs its own isolated output before invoking any nested handlers.
            Object previous = wordMLPackage.getUserData(OUTPUT_KEY);
            wordMLPackage.setUserData(OUTPUT_KEY, column);
            try {
                converter.convert(tblCol.getContent(), wordMLPackage);
            } finally {
                wordMLPackage.setUserData(OUTPUT_KEY, previous);
            }
        } else {
            renderWithCustomConverter(tblCol.getContent(), wordMLPackage, converter, column);
        }
        List<Object> blocks = column.getContent();
        if (blocks.isEmpty() || !(blocks.get(blocks.size() - 1) instanceof P)) {
            blocks.add(RunUtils.getObjectFactory().createP());
        }
    }

    // An overridden convert method can write directly to the main part before or after super.convert.
    private static void renderWithCustomConverter(String html, WordprocessingMLPackage target,
                                                  HtmlToOpenXMLConverter converter, Tc column) {
        var main = target.getMainDocumentPart();
        var content = main.getContent();
        var original = main.getJaxbElement();
        var body = original.getBody();
        var layout = new SectionLayout(target);
        var last = body.getSectPr();
        var first = layout.firstSection();
        var saved = new ArrayList<>(content);
        var previous = target.getUserData(OUTPUT_KEY);
        // Route RunUtils writes from the override to the cleared main part, even
        // when the enclosing table belongs to an isolated output.
        target.setUserData(OUTPUT_KEY, main);
        layout.beforeCallback();
        try {
            // Clearing the prefix hides paragraph sections from a model refresh.
            // Keep the original first page dimensions available to nested tables and images.
            if (first != last) body.setSectPr(first == null ? null : XmlUtils.deepCopy(first));
            content.clear();
            // Clearing the JAXB list leaves docx4j's XPath binder pointing at the enclosing
            // document. Setting even the same root invalidates it before any override runs.
            main.setJaxbElement(original);
            converter.convert(html, target);
            if (target.getMainDocumentPart() != main) {
                throw new IllegalStateException("A handler added or replaced the main document part. Discard the package.");
            }
            // getContent() can reload the saved document if the override cleared the root.
            if (!main.isUnmarshalled()) {
                throw new IllegalStateException("A handler cleared the document root");
            }
            ConverterUtils.replaceListContent(column.getContent(), main.getContent());
            var current = main.getJaxbElement();
            if (current != original) {
                // XPath can rebuild the root. Carry successful metadata edits back without
                // replacing the enclosing body or its section settings.
                if (!sameBackground(original.getBackground(), current.getBackground())) {
                    original.setBackground(current.getBackground());
                    if (original.getBackground() != null) original.getBackground().setParent(original);
                }
                original.setIgnorable(current.getIgnorable());
                McSourceBindings.set(original, McSourceBindings.of(current));
            }
        } finally {
            target.setUserData(OUTPUT_KEY, previous);
            if (target.getMainDocumentPart() != main) target.setPartShortcut(main, Namespaces.DOCUMENT);
            if (first != last) body.setSectPr(last);
            if (original.getBody() != body) original.setBody(body);
            ConverterUtils.replaceListContent(content, saved);
            // Drop any cell binder and restore the root even if XPath rebuilt it or conversion failed.
            main.setJaxbElement(original);
            // A refresh while the prefix was absent omitted any sections defined in it.
            layout.restoreAfterCallback();
        }
    }

    // As in ConversionOutput, compare colors directly. Picture elements use
    // identity equality, so compare their XML without serializing the body.
    private static boolean sameBackground(CTBackground left, CTBackground right) {
        if (left == right) return true;
        if (left == null || right == null) return false;
        if (!left.getAnyAndAny().isEmpty() || !right.getAnyAndAny().isEmpty()) {
            return backgroundXml(left).equals(backgroundXml(right));
        }
        return Objects.equals(left.getColor(), right.getColor())
                && left.getThemeColor() == right.getThemeColor()
                && Objects.equals(left.getThemeTint(), right.getThemeTint())
                && Objects.equals(left.getThemeShade(), right.getThemeShade());
    }

    private static String backgroundXml(CTBackground background) {
        var document = RunUtils.getObjectFactory().createDocument();
        document.setBackground(background);
        return XmlUtils.marshaltoString(document);
    }

    private BigInteger getTableWidthFromStyle(String style) {
        BigInteger width = ConverterUtils.scaleDecimal(ConverterUtils.getPercentWidthFromStyle(style), "50");
        return width != null && width.signum() >= 0 ? width : BigInteger.valueOf(5000);
    }
}
