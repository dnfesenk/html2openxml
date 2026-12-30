package com.denisfesenko.converter.handler;

import com.denisfesenko.converter.HtmlToOpenXMLConverter;
import com.denisfesenko.core.TagHandler;
import com.denisfesenko.handler.TableHandler;
import com.denisfesenko.util.RunUtils;
import org.docx4j.TextUtils;
import org.docx4j.XmlUtils;
import org.docx4j.openpackaging.exceptions.InvalidFormatException;
import org.docx4j.openpackaging.packages.WordprocessingMLPackage;
import org.docx4j.openpackaging.parts.WordprocessingML.MainDocumentPart;
import org.docx4j.openpackaging.parts.relationships.Namespaces;
import org.docx4j.wml.P;
import org.docx4j.wml.STBorder;
import org.docx4j.wml.Tbl;
import org.docx4j.wml.Tc;
import org.docx4j.wml.Tr;
import org.jsoup.Jsoup;
import org.jsoup.nodes.Document;
import org.jsoup.nodes.Node;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.math.BigInteger;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Consumer;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class TableHandlerTest {

    private TableHandler tableHandler;
    private WordprocessingMLPackage wordMLPackage;

    @BeforeEach
    void setUp() throws Exception {
        tableHandler = new TableHandler();
        HtmlToOpenXMLConverter converter = new HtmlToOpenXMLConverter();
        wordMLPackage = WordprocessingMLPackage.createPackage();
        tableHandler.addConverter(converter);
    }

    @Test
    void legacyOverrideRunsAndDelegatesToTheActiveConverter() throws Exception {
        AtomicInteger calls = new AtomicInteger();
        TableHandler legacy = new TableHandler() {
            @Override
            public void handleTag(Node node, WordprocessingMLPackage target) {
                calls.incrementAndGet();
                super.handleTag(node, target);
            }
        };
        HtmlToOpenXMLConverter converter = new HtmlToOpenXMLConverter(Map.of("table", legacy));
        var document = converter.convert("<table><tr><td>outer"
                + "<table><tr><td>inner</td></tr></table></td></tr></table>");
        assertEquals(2, calls.get());
        String xml = XmlUtils.marshaltoString(document.getMainDocumentPart().getJaxbElement(), true, false);
        assertTrue(xml.contains("outer"));
        assertTrue(xml.contains("inner"));

        legacy.addConverter(new HtmlToOpenXMLConverter());
        Node standalone = Jsoup.parse("<table><tr><td><table><tr><td>standalone</td></tr></table></td></tr></table>")
                .selectFirst("table");
        legacy.handleTag(standalone, wordMLPackage);
        assertEquals(3, calls.get());
        assertEquals(1, wordMLPackage.getMainDocumentPart().getContent().size());
    }

    @Test
    void legacyOverrideCanDelegateToTheThreeArgumentOverloadForNestedTables() throws Exception {
        AtomicInteger calls = new AtomicInteger();
        TableHandler legacy = new TableHandler() {
            private final HtmlToOpenXMLConverter delegate = new HtmlToOpenXMLConverter(Map.of("table", this));

            @Override
            public void handleTag(Node node, WordprocessingMLPackage target) {
                calls.incrementAndGet();
                handleTag(node, target, delegate);
            }
        };
        var converter = new HtmlToOpenXMLConverter(Map.of("table", legacy));
        var document = converter.convert("<table><tr><td>outer"
                + "<table><tr><td>inner</td></tr></table></td></tr></table>");

        assertEquals(2, calls.get());
        String xml = XmlUtils.marshaltoString(document.getMainDocumentPart().getJaxbElement(), true, false);
        assertTrue(xml.contains("outer"));
        assertTrue(xml.contains("inner"));
    }

    @Test
    void legacyOverrideDelegatingWithNullKeepsTheActiveConverter() throws Exception {
        AtomicInteger calls = new AtomicInteger();
        TableHandler legacy = new TableHandler() {
            @Override
            public void handleTag(Node node, WordprocessingMLPackage target) {
                calls.incrementAndGet();
                handleTag(node, target, null);
            }
        };
        var converter = new HtmlToOpenXMLConverter(Map.of("table", legacy));
        var document = converter.convert("<table><tr><td>outer"
                + "<table><tr><td>inner</td></tr></table></td></tr></table>");

        assertEquals(2, calls.get());
        String xml = XmlUtils.marshaltoString(document.getMainDocumentPart().getJaxbElement(), true, false);
        assertTrue(xml.contains("inner"));
    }

    @Test
    void converterOverrideCanWriteAroundCellContentAndRecoverFromFailure() {
        var main = wordMLPackage.getMainDocumentPart();
        var prefix = main.addParagraphOfText("prefix");
        var original = main.getJaxbElement();
        var calls = new ArrayList<String>();
        var failure = new IllegalArgumentException("cell failure");
        var custom = new HtmlToOpenXMLConverter() {
            @Override
            public WordprocessingMLPackage convert(String html, WordprocessingMLPackage target) {
                if (html.startsWith("<table>")) return super.convert(html, target);
                calls.add(html);
                assertSame(wordMLPackage, target);
                assertTrue(main.getContent().isEmpty());
                main.addParagraphOfText("[");
                super.convert(html, target);
                if ("fail".equals(html)) {
                    main.setJaxbElement(RunUtils.getObjectFactory().createDocument());
                    throw failure;
                }
                main.addParagraphOfText("]");
                return target;
            }
        };

        assertSame(failure, assertThrows(IllegalArgumentException.class, () ->
                custom.convert("<table><tr><td>fail</td></tr></table>", wordMLPackage)));
        assertSame(original, main.getJaxbElement());
        assertEquals(List.of(prefix), main.getContent());
        custom.convert("<table><tr><td>one</td><td>two</td></tr></table>", wordMLPackage);
        assertEquals(List.of("fail", "one", "two"), calls);
        assertSame(prefix, main.getContent().get(0));
        assertEquals("[one][two]", TextUtils.getText(main.getContent().get(1)));
    }

    private static HtmlToOpenXMLConverter subclassWithMarker(Consumer<WordprocessingMLPackage> action) {
        TagHandler marker = new TagHandler() {
            public boolean isRepeatable() { return false; }
            public void handleTag(Node node, WordprocessingMLPackage target) { action.accept(target); }
        };
        return new HtmlToOpenXMLConverter(Map.of("marker", marker)) { };
    }

    private static HtmlToOpenXMLConverter subclassWithCellOverride(Consumer<WordprocessingMLPackage> action) {
        return new HtmlToOpenXMLConverter() {
            @Override
            public WordprocessingMLPackage convert(String html, WordprocessingMLPackage target) {
                if (html.startsWith("<table>")) return super.convert(html, target);
                action.accept(target);
                return target;
            }
        };
    }

    @Test
    void subclassCellsEndInAParagraphEvenWhenEmptyOrEndingInATable() throws Exception {
        var custom = new HtmlToOpenXMLConverter() { };
        var target = custom.convert("<table><tr><td></td><td><table><tr><td>nested</td></tr></table></td></tr></table>");
        var table = (Tbl) target.getMainDocumentPart().getContent().get(0);
        var row = (Tr) table.getContent().get(0);
        var empty = ((Tc) row.getContent().get(0)).getContent();
        assertEquals(1, empty.size());
        assertTrue(assertInstanceOf(P.class, empty.get(0)).getContent().isEmpty());
        var nested = ((Tc) row.getContent().get(1)).getContent();
        assertEquals(2, nested.size());
        assertEquals("nested", TextUtils.getText(assertInstanceOf(Tbl.class, nested.get(0))));
        assertTrue(assertInstanceOf(P.class, nested.get(1)).getContent().isEmpty());
    }

    @Test
    void subclassUsesTheLiveCellContentAfterXPath() {
        var main = wordMLPackage.getMainDocumentPart();
        var prefix = main.addParagraphOfText("prefix");
        var original = main.getJaxbElement();
        var custom = subclassWithMarker(pkg ->
                assertDoesNotThrow(() -> pkg.getMainDocumentPart().getJAXBNodesViaXPath("//w:p", false)));

        custom.convert("<table><tr><td>before<marker></marker>after</td><td>next</td></tr></table>", wordMLPackage);

        assertSame(original, main.getJaxbElement());
        assertEquals(2, main.getContent().size());
        assertSame(prefix, main.getContent().get(0));
        assertEquals("beforeafternext", TextUtils.getText(main.getContent().get(1)));
    }

    @Test
    void subclassRestoresTheBodyAfterReplacementOnSuccessAndFailure() {
        var main = wordMLPackage.getMainDocumentPart();
        var prefix = main.addParagraphOfText("prefix");
        var body = main.getJaxbElement().getBody();
        var failure = new IllegalArgumentException("failed after body replacement");
        for (boolean fail : List.of(true, false)) {
            var custom = subclassWithMarker(pkg -> {
                main.getJaxbElement().setBody(RunUtils.getObjectFactory().createBody());
                main.addParagraphOfText("replacement");
                if (fail) throw failure;
            });
            String html = "<table><tr><td>discard<marker></marker>after</td></tr></table>";
            if (fail) {
                assertSame(failure, assertThrows(IllegalArgumentException.class, () -> custom.convert(html, wordMLPackage)));
                assertEquals(List.of(prefix), main.getContent());
            } else {
                custom.convert(html, wordMLPackage);
                assertEquals(2, main.getContent().size());
                assertEquals("replacementafter", TextUtils.getText(main.getContent().get(1)));
            }
            assertSame(body, main.getJaxbElement().getBody());
            assertSame(prefix, main.getContent().get(0));
        }
    }

    @Test
    void subclassRejectsMainPartReplacementAndRestoresTheShortcutEvenOnFailure() throws Exception {
        var failure = new IllegalArgumentException("failed after main part replacement");
        for (boolean fail : List.of(false, true)) {
            var replacement = new MainDocumentPart();
            Consumer<WordprocessingMLPackage> replace = pkg -> {
                pkg.setPartShortcut(replacement, Namespaces.DOCUMENT);
                if (fail) throw failure;
            };
            for (var custom : List.of(subclassWithMarker(replace), subclassWithCellOverride(replace))) {
                var target = WordprocessingMLPackage.createPackage();
                var main = target.getMainDocumentPart();
                var prefix = main.addParagraphOfText("prefix");
                var thrown = assertThrows(RuntimeException.class, () -> custom.convert(
                        "<table><tr><td>x<marker></marker>y</td></tr></table>", target));
                if (fail) {
                    assertSame(failure, thrown);
                } else {
                    assertInstanceOf(IllegalStateException.class, thrown);
                    assertTrue(thrown.getMessage().contains("Discard the package"));
                }
                assertSame(main, target.getMainDocumentPart());
                assertEquals(List.of(prefix), main.getContent());
            }
        }
    }

    @Test
    void subclassCannotReloadTheSavedBodyIntoACellByClearingTheRoot() throws Exception {
        wordMLPackage.getMainDocumentPart().addParagraphOfText("prefix");
        var saved = new ByteArrayOutputStream();
        wordMLPackage.save(saved);
        var target = WordprocessingMLPackage.load(new ByteArrayInputStream(saved.toByteArray()));
        var main = target.getMainDocumentPart();
        var original = main.getJaxbElement();
        var failure = new IllegalArgumentException("failed after clearing the root");
        for (boolean fail : List.of(false, true)) {
            Consumer<WordprocessingMLPackage> clear = pkg -> {
                main.setJaxbElement((org.docx4j.wml.Document) null);
                if (fail) throw failure;
            };
            var nested = subclassWithMarker(clear);
            var reentrant = subclassWithMarker(pkg -> nested.convert("<marker></marker>after", pkg));
            for (var custom : List.of(subclassWithCellOverride(clear), nested, reentrant)) {
                var thrown = assertThrows(RuntimeException.class, () ->
                        custom.convert("<table><tr><td><marker></marker>after</td></tr></table>", target));
                if (fail) assertSame(failure, thrown);
                else assertInstanceOf(IllegalStateException.class, thrown);
                assertSame(original, main.getJaxbElement());
                assertEquals("prefix", TextUtils.getText(original));
            }
        }
    }

    @Test
    void subclassRestoresAClearedRootWithoutReadingItDuringFailureRecovery() throws Exception {
        var main = new MainDocumentPart() {
            boolean recovering;

            @Override
            public org.docx4j.wml.Document getJaxbElement() {
                if (recovering) assertTrue(isUnmarshalled(), "Reading a cleared root can reload the saved DOCX");
                return super.getJaxbElement();
            }
        };
        var target = new WordprocessingMLPackage();
        target.addTargetPart(main);
        var original = wordMLPackage.getMainDocumentPart().getJaxbElement();
        main.setJaxbElement(original);
        var failure = new IllegalArgumentException("cell failed");
        var custom = subclassWithCellOverride(pkg -> {
            main.setJaxbElement((org.docx4j.wml.Document) null);
            main.recovering = true;
            throw failure;
        });
        assertSame(failure, assertThrows(IllegalArgumentException.class, () ->
                custom.convert("<table><tr><td>cell</td></tr></table>", target)));
        assertSame(original, main.getJaxbElement());
    }

    @Test
    void sharedHandlerKeepsTheOuterConverterDuringReentrantConversion() throws Exception {
        TableHandler shared = new TableHandler(false);
        HtmlToOpenXMLConverter inner = new HtmlToOpenXMLConverter(Map.of("table", shared));
        TagHandler mark = new TagHandler() {
            @Override
            public void handleTag(Node node, WordprocessingMLPackage target) {
                try {
                    inner.convert("<table><tr><td>inner</td></tr></table>");
                } catch (InvalidFormatException e) {
                    throw new AssertionError("Inner table conversion failed", e);
                }
                RunUtils.getCurrentRPr(target).setCaps(RunUtils.createBooleanDefaultTrue());
            }

            @Override
            public boolean isRepeatable() {
                return true;
            }
        };
        HtmlToOpenXMLConverter outer = new HtmlToOpenXMLConverter(Map.of("table", shared, "mark", mark));
        var document = outer.convert(
                "<table><tr><td><mark>one</mark></td><td><mark>two</mark></td></tr></table>");
        var table = (Tbl) document.getMainDocumentPart().getContent().get(0);
        var row = (Tr) table.getContent().get(0);
        assertEquals(2, row.getContent().size());
        String xml = XmlUtils.marshaltoString(document.getMainDocumentPart().getJaxbElement(), true, false);
        assertEquals(2, xml.split("<w:caps").length - 1);
    }

    @Test
    void testHandleTag() throws Exception {
        String html = "<html><body><table><tr><td>Cell 1</td><td>Cell 2</td></tr><tr><td>Cell 3</td><td>Cell 4</td></tr>" +
                "</table></body></html>";
        Document document = Jsoup.parse(html);
        tableHandler.handleTag(document.body().child(0), wordMLPackage);

        // Check that the table was added to the WordprocessingMLPackage
        assertEquals(1, wordMLPackage.getMainDocumentPart().getContent().size());
        assertTrue(wordMLPackage.getMainDocumentPart().getContent().get(0) instanceof org.docx4j.wml.Tbl);
    }

    @Test
    void testTableWithColspan() throws Exception {
        String html = "<html><body><table><tr><td colspan=\"2\">Cell 1</td></tr><tr><td>Cell 2</td><td>Cell 3</td></tr>" +
                "</table></body></html>";
        Document document = Jsoup.parse(html);
        tableHandler.handleTag(document.body().child(0), wordMLPackage);

        // Check that the table was added to the WordprocessingMLPackage
        Tbl table = (Tbl) wordMLPackage.getMainDocumentPart().getContent().get(0);
        Tr firstRow = (Tr) table.getContent().get(0);
        Tc firstCell = (Tc) firstRow.getContent().get(0);
        int colspan = firstCell.getTcPr().getGridSpan().getVal().intValue();
        assertEquals(2, colspan);
    }

    @Test
    void testTableWithStyle() throws Exception {
        String html = "<html><body><table><tr><td style=\"background-color: #FF0000;\">Cell 1</td></tr></table></body></html>";
        Document document = Jsoup.parse(html);
        tableHandler.handleTag(document.body().child(0), wordMLPackage);

        // Check that the table was added to the WordprocessingMLPackage
        Tbl table = (Tbl) wordMLPackage.getMainDocumentPart().getContent().get(0);
        Tr firstRow = (Tr) table.getContent().get(0);
        Tc firstCell = (Tc) firstRow.getContent().get(0);
        String fillColor = firstCell.getTcPr().getShd().getFill();
        assertEquals("FF0000", fillColor);
    }

    @Test
    void testTableWithTdWidth() throws Exception {
        String html = "<html><body><table><tr><td style=\"width: 100%;\">Cell 1</td></tr></table></body></html>";
        Document document = Jsoup.parse(html);
        tableHandler.handleTag(document.body().child(0), wordMLPackage);

        // Check that the table was added to the WordprocessingMLPackage
        Tbl table = (Tbl) wordMLPackage.getMainDocumentPart().getContent().get(0);
        Tr firstRow = (Tr) table.getContent().get(0);
        Tc firstCell = (Tc) firstRow.getContent().get(0);
        BigInteger cellWidth = firstCell.getTcPr().getTcW().getW();
        assertEquals(BigInteger.valueOf(100).multiply(BigInteger.valueOf(50L)), cellWidth);
    }

    @Test
    void testTableWithWidth() throws Exception {
        String html = "<html><body><table style=\"width: 100%;\"><tr><td>Cell 1</td></tr></table></body></html>";
        Document document = Jsoup.parse(html);
        tableHandler.handleTag(document.body().child(0), wordMLPackage);

        Tbl table = (Tbl) wordMLPackage.getMainDocumentPart().getContent().get(0);
        assertNotNull(table.getTblPr());
        assertNotNull(table.getTblPr().getTblW());
        assertEquals(BigInteger.valueOf(100).multiply(BigInteger.valueOf(50L)), table.getTblPr().getTblW().getW());
    }

    @Test
    void testHandleTagWithMerge() throws Exception {
        String html = "<html><body><table><tr><td merge=\"restart\">Cell 1</td><td>Cell 2</td></tr><tr>" +
                "<td merge=\"continue\">Cell 3</td><td>Cell 4</td></tr></table></body></html>";
        Document document = Jsoup.parse(html);
        tableHandler.handleTag(document.body().child(0), wordMLPackage);

        // Check if the table was added to the WordprocessingMLPackage
        assertEquals(1, wordMLPackage.getMainDocumentPart().getContent().size());
        Tbl tbl = (Tbl) wordMLPackage.getMainDocumentPart().getContent().get(0);

        // Check if the first cell has a restart merge
        Tr firstRow = (Tr) tbl.getContent().get(0);
        Tc firstCell = (Tc) firstRow.getContent().get(0);
        assertNotNull(firstCell.getTcPr().getVMerge());
        assertEquals("restart", firstCell.getTcPr().getVMerge().getVal());

        // Check if the second cell has a continued merge
        Tr secondRow = (Tr) tbl.getContent().get(1);
        Tc secondCell = (Tc) secondRow.getContent().get(0);
        assertNotNull(secondCell.getTcPr().getVMerge());
        assertEquals("continue", secondCell.getTcPr().getVMerge().getVal());
    }

    @Test
    void testHandleTagWithStyles() throws Exception {
        String html = "<html><body><table><tr><td style=\"background-color: #ff0000;\">Cell 1</td>" +
                "<td style=\"background-color: #00ff00;\">Cell 2</td></tr><tr><td style=\"background-color: #0000ff;\">Cell 3</td>" +
                "<td>Cell 4</td></tr></table></body></html>";
        Document document = Jsoup.parse(html);
        tableHandler.handleTag(document.body().child(0), wordMLPackage);

        // Check if the table was added to the WordprocessingMLPackage
        assertEquals(1, wordMLPackage.getMainDocumentPart().getContent().size());
        Tbl tbl = (Tbl) wordMLPackage.getMainDocumentPart().getContent().get(0);

        // Check if the first cell has the correct background color
        Tr firstRow = (Tr) tbl.getContent().get(0);
        Tc firstCell = (Tc) firstRow.getContent().get(0);
        assertNotNull(firstCell.getTcPr().getShd());
        assertEquals("ff0000", firstCell.getTcPr().getShd().getFill());

        // Check if the third cell has the correct background color
        Tr secondRow = (Tr) tbl.getContent().get(1);
        Tc thirdCell = (Tc) secondRow.getContent().get(0);
        assertNotNull(thirdCell.getTcPr().getShd());
        assertEquals("0000ff", thirdCell.getTcPr().getShd().getFill());

        // Check if the fourth cell has no background color
        Tc fourthCell = (Tc) secondRow.getContent().get(1);
        assertNull(fourthCell.getTcPr().getShd());
    }

    @Test
    void testHandleTagWithMixedStylesAndMerge() throws Exception {
        String html = "<html><body><table><tr><td style=\"background-color: #ff0000;\" merge=\"restart\">Cell 1</td>" +
                "<td style=\"background-color: #00ff00;\">Cell 2</td></tr><tr>" +
                "<td style=\"background-color: #0000ff;\" merge=\"continue\">Cell 3</td><td>Cell 4</td></tr></table></body></html>";
        Document document = Jsoup.parse(html);
        tableHandler.handleTag(document.body().child(0), wordMLPackage);

        // Check if the table was added to the WordprocessingMLPackage
        assertEquals(1, wordMLPackage.getMainDocumentPart().getContent().size());
        Tbl tbl = (Tbl) wordMLPackage.getMainDocumentPart().getContent().get(0);

        // Check if the first cell has the correct background color and merge type
        Tr firstRow = (Tr) tbl.getContent().get(0);
        Tc firstCell = (Tc) firstRow.getContent().get(0);
        assertNotNull(firstCell.getTcPr().getShd());
        assertEquals("ff0000", firstCell.getTcPr().getShd().getFill());
        assertNotNull(firstCell.getTcPr().getVMerge());
        assertEquals("restart", firstCell.getTcPr().getVMerge().getVal());

        // Check if the second cell has the correct background color
        Tc secondCell = (Tc) firstRow.getContent().get(1);
        assertNotNull(secondCell.getTcPr().getShd());
        assertEquals("00ff00", secondCell.getTcPr().getShd().getFill());

        // Check if the third cell has the correct background color and merge type
        Tr secondRow = (Tr) tbl.getContent().get(1);
        Tc thirdCell = (Tc) secondRow.getContent().get(0);
        assertNotNull(thirdCell.getTcPr().getShd());
        assertEquals("0000ff", thirdCell.getTcPr().getShd().getFill());
        assertNotNull(thirdCell.getTcPr().getVMerge());
        assertEquals("continue", thirdCell.getTcPr().getVMerge().getVal());

        // Check if the fourth cell has no background color
        Tc fourthCell = (Tc) secondRow.getContent().get(1);
        assertNull(fourthCell.getTcPr().getShd());
    }

    @Test
    void testHandleTagWithBorderlessStyle() throws Exception {
        String html = "<html><body><table style=\"border: none;\"><tr><td>Cell 1</td><td>Cell 2</td></tr><tr>" +
                "<td>Cell 3</td><td>Cell 4</td></tr></table></body></html>";
        Document document = Jsoup.parse(html);
        tableHandler.handleTag(document.body().child(0), wordMLPackage);

        // Check if the table was added to the WordprocessingMLPackage
        assertEquals(1, wordMLPackage.getMainDocumentPart().getContent().size());
        Tbl tbl = (Tbl) wordMLPackage.getMainDocumentPart().getContent().get(0);

        // Check if the table borders have been set to STBorder.NONE
        assertNotNull(tbl.getTblPr().getTblBorders());
        assertEquals(STBorder.NONE, tbl.getTblPr().getTblBorders().getBottom().getVal());
        assertEquals(STBorder.NONE, tbl.getTblPr().getTblBorders().getTop().getVal());
        assertEquals(STBorder.NONE, tbl.getTblPr().getTblBorders().getLeft().getVal());
        assertEquals(STBorder.NONE, tbl.getTblPr().getTblBorders().getRight().getVal());
    }
}
