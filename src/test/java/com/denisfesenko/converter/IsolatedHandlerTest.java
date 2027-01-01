package com.denisfesenko.converter;

import com.denisfesenko.core.TagHandler;
import com.denisfesenko.handler.ImageHandler;
import com.denisfesenko.handler.ParagraphHandler;
import com.denisfesenko.handler.PlainTextHandler;
import com.denisfesenko.handler.TableHandler;
import com.denisfesenko.util.RunUtils;
import org.docx4j.TextUtils;
import org.docx4j.XmlUtils;
import org.docx4j.dml.wordprocessingDrawing.Inline;
import org.docx4j.jaxb.McSourceBindings;
import org.docx4j.model.structure.PageDimensions;
import org.docx4j.openpackaging.packages.WordprocessingMLPackage;
import org.docx4j.openpackaging.parts.WordprocessingML.MainDocumentPart;
import org.docx4j.openpackaging.parts.relationships.Namespaces;
import org.docx4j.wml.Body;
import org.docx4j.wml.CTBackground;
import org.docx4j.wml.Drawing;
import org.docx4j.wml.JcEnumeration;
import org.docx4j.wml.P;
import org.docx4j.wml.R;
import org.docx4j.wml.STThemeColor;
import org.docx4j.wml.SectPr;
import org.docx4j.wml.Tbl;
import org.docx4j.wml.Tc;
import org.docx4j.wml.Tr;
import org.jsoup.Jsoup;
import org.jsoup.nodes.Node;
import org.junit.jupiter.api.Test;

import javax.imageio.ImageIO;
import java.awt.image.BufferedImage;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.math.BigInteger;
import java.util.Base64;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Consumer;
import java.util.zip.ZipInputStream;

import static org.junit.jupiter.api.Assertions.*;

class IsolatedHandlerTest {
    private static final String MARKER_TABLE = "<table><tr><td><marker></marker>cell</td></tr></table>";
    private final HtmlToOpenXMLConverter converter = new HtmlToOpenXMLConverter();

    private static TagHandler handler(Consumer<WordprocessingMLPackage> action) {
        return new TagHandler() {
            public boolean isRepeatable() { return false; }
            public void handleTag(Node node, WordprocessingMLPackage target) { action.accept(target); }
        };
    }

    private static HtmlToOpenXMLConverter withMarker(Consumer<WordprocessingMLPackage> action) {
        return new HtmlToOpenXMLConverter(Map.of("marker", handler(action)));
    }

    @Test
    void emptyFragmentSkipsHandlersForTheBodyCreatedByTheParser() throws Exception {
        var target = converter.convert("original");
        var custom = new HtmlToOpenXMLConverter(Map.of("body", handler(pkg ->
                pkg.getMainDocumentPart().addParagraphOfText("body"))));
        assertTrue(custom.convertFragment("", target).isEmpty());
        var comment = custom.convertFragment("<!-- comment -->", target);
        assertEquals(1, comment.size());
        assertEquals("body", TextUtils.getText(comment.get(0)));
        assertEquals("original", TextUtils.getText(target.getMainDocumentPart().getJaxbElement()));
    }

    @Test
    void fragmentOnlyCallsTheConvertOverrideForTableCells() throws Exception {
        var target = converter.convert("original");
        var custom = new HtmlToOpenXMLConverter() {
            @Override
            public WordprocessingMLPackage convert(String html, WordprocessingMLPackage pkg) {
                return super.convert(html.replace("value", "changed"), pkg);
            }
        };
        var blocks = custom.convertFragment("value<table><tr><td>value</td></tr></table>", target);
        assertEquals("value", TextUtils.getText(blocks.get(0)));
        assertEquals("changed", TextUtils.getText(blocks.get(1)));
        assertEquals("original", TextUtils.getText(target.getMainDocumentPart().getJaxbElement()));
    }

    @Test
    void fragmentListIsIndependentOfTheBodySeenByHandlers() throws Exception {
        var target = converter.convert("original");
        var temporary = new AtomicReference<List<Object>>();
        var custom = withMarker(pkg -> {
            var main = pkg.getMainDocumentPart();
            temporary.set(main.getContent());
            main.addParagraphOfText("handler");
        });
        var blocks = custom.convertFragment("start<marker></marker>", target);
        temporary.get().clear();
        assertEquals(2, blocks.size());
        assertEquals("start", TextUtils.getText(blocks.get(0)));
        assertEquals("handler", TextUtils.getText(blocks.get(1)));
        assertEquals("original", TextUtils.getText(target.getMainDocumentPart().getJaxbElement()));
    }

    @Test
    void failedFragmentLeavesTheBodyIntactAndAllowsAnotherConversion() throws Exception {
        var strict = new HtmlToOpenXMLConverter(true);
        var target = strict.convert("<p>before</p><p><i>after</i></p>");
        var main = target.getMainDocumentPart();
        var body = main.getJaxbElement().getBody();
        var xml = XmlUtils.marshaltoString(body);
        var last = RunUtils.getCurrentParagraph(target);
        String invalid = "partial<a href='https://example.org/unused'>link</a>"
                + "<table><tr><td><table><tr><td><p align='middle'>bad</p></td></tr></table></td></tr></table>";
        assertThrows(IllegalArgumentException.class, () -> strict.convertFragment(invalid, target));
        assertSame(body, main.getJaxbElement().getBody());
        assertSame(last, RunUtils.getCurrentParagraph(target));
        assertEquals(xml, XmlUtils.marshaltoString(body));
        var blocks = strict.convertFragment("recovered", target);
        assertEquals("recovered", TextUtils.getText(blocks.get(0)));
        assertEquals(xml, XmlUtils.marshaltoString(body));
        strict.convert("-continued", target);
        assertEquals("after-continued", TextUtils.getText(last));
    }

    @Test
    void failedNestedTableRestoresTheEnclosingCellAndDocument() throws Exception {
        var target = converter.convert("prefix");
        var main = target.getMainDocumentPart();
        var original = main.getJaxbElement();
        var prefix = main.getContent().get(0);
        var failure = new IllegalStateException("cell failure");
        var inner = withMarker(pkg -> {
            assertEquals("partial", TextUtils.getText(main.getJaxbElement()));
            main.setJaxbElement(RunUtils.getObjectFactory().createDocument());
            main.addParagraphOfText("discard");
            throw failure;
        });
        String nested = "<table><tr><td>partial<marker></marker></td></tr></table>";
        var outer = withMarker(pkg -> {
            assertEquals(List.of(prefix), original.getBody().getContent());
            var cell = main.getJaxbElement();
            var run = RunUtils.getCurrentRun(pkg);
            assertSame(failure, assertThrows(IllegalStateException.class, () -> inner.convert(nested, pkg)));
            assertSame(cell, main.getJaxbElement());
            assertSame(run, RunUtils.getCurrentRun(pkg));
            inner.convert("-recovered", pkg);
        });

        outer.convert("<table><tr><td>before<marker></marker>after</td><td>next</td></tr></table>", target);
        assertSame(original, main.getJaxbElement());
        assertSame(prefix, main.getContent().get(0));
        assertEquals(2, main.getContent().size());
        assertEquals("before-recoveredafternext", TextUtils.getText(main.getContent().get(1)));
    }

    @Test
    void clearedCellRootsCannotReloadSavedBlocksThroughNestedCallsOrRunUtils() throws Exception {
        var saved = new ByteArrayOutputStream();
        converter.convert("saved").save(saved);
        var target = WordprocessingMLPackage.load(new ByteArrayInputStream(saved.toByteArray()));
        var main = target.getMainDocumentPart();
        var original = main.getJaxbElement();
        var prefix = main.getContent().get(0);
        Consumer<WordprocessingMLPackage> clear = pkg ->
                pkg.getMainDocumentPart().setJaxbElement((org.docx4j.wml.Document) null);
        var nested = withMarker(clear);
        var reentrant = withMarker(pkg -> nested.convert("<marker></marker>tail", pkg));
        var read = handler(clear.andThen(pkg -> RunUtils.getCurrentParagraph(pkg)));
        var node = Jsoup.parse("<table><tr><td>in</td></tr></table>").selectFirst("table");
        var table = handler(clear.andThen(pkg -> new TableHandler().addConverter(converter).handleTag(node, pkg)));
        var bytes = new ByteArrayOutputStream();
        ImageIO.write(new BufferedImage(2, 2, BufferedImage.TYPE_INT_RGB), "png", bytes);
        var img = Jsoup.parse("<img src='data:image/png;base64,"
                + Base64.getEncoder().encodeToString(bytes.toByteArray()) + "'>").selectFirst("img");
        var image = handler(clear.andThen(pkg -> new ImageHandler().handleTag(img, pkg)));
        // A registered marker makes traversal inspect the current blocks before RunUtils reads them.
        var append = new HtmlToOpenXMLConverter(Map.of("marker", handler(pkg -> {}))) {
            @Override
            public WordprocessingMLPackage convert(String html, WordprocessingMLPackage pkg) {
                if (!html.startsWith("<table>")) clear.accept(pkg);
                return super.convert(html, pkg);
            }
        };
        for (var custom : List.of(reentrant, new HtmlToOpenXMLConverter(Map.of("marker", read)),
                new HtmlToOpenXMLConverter(Map.of("marker", read)) { }, append,
                new HtmlToOpenXMLConverter(Map.of("marker", image)),
                new HtmlToOpenXMLConverter(Map.of("marker", table)),
                new HtmlToOpenXMLConverter(Map.of("marker", table)) { })) {
            assertThrows(IllegalStateException.class, () -> custom.convert(
                    "<table><tr><td><marker></marker>after</td></tr></table>", target));
            assertSame(original, main.getJaxbElement());
            assertEquals(List.of(prefix), main.getContent());
            assertSame(prefix, RunUtils.getCurrentParagraph(target));
            assertEquals("saved", TextUtils.getText(original));
        }
    }

    @Test
    void subclassCellXPathEditsOnlyTheCellWithoutRefresh() throws Exception {
        checkSubclassCellXPath(false);
    }

    @Test
    void subclassCellXPathEditsOnlyTheCellWithRefresh() throws Exception {
        checkSubclassCellXPath(true);
    }

    private void checkSubclassCellXPath(boolean refresh) throws Exception {
        for (boolean existingBinder : List.of(false, true)) {
            var target = converter.convert("prefix");
            var main = target.getMainDocumentPart();
            if (existingBinder) queryParagraphs(target);
            var original = main.getJaxbElement();
            var body = original.getBody();
            var prefix = main.getContent().get(0);
            var custom = new HtmlToOpenXMLConverter(Map.of("marker", handler(pkg -> {
                var visible = assertDoesNotThrow(() -> main.getJAXBNodesViaXPath("//w:p", refresh));
                assertEquals(1, visible.size());
                var paragraph = assertInstanceOf(P.class, visible.get(0));
                paragraph.getContent().addAll(main.createParagraphOfText("EDIT").getContent());
            }))) { };

            custom.convert("<table><tr><td>cell<marker></marker></td></tr></table>", target);

            assertSame(original, main.getJaxbElement());
            assertSame(body, original.getBody());
            assertSame(prefix, main.getContent().get(0));
            var saved = new ByteArrayOutputStream();
            target.save(saved);
            var reopened = WordprocessingMLPackage.load(new ByteArrayInputStream(saved.toByteArray()));
            var blocks = reopened.getMainDocumentPart().getContent();
            assertEquals(2, blocks.size());
            var table = assertInstanceOf(Tbl.class, XmlUtils.unwrap(blocks.get(1)));
            var row = assertInstanceOf(Tr.class, XmlUtils.unwrap(table.getContent().get(0)));
            var cell = assertInstanceOf(Tc.class, XmlUtils.unwrap(row.getContent().get(0)));
            assertAll("existingBinder=" + existingBinder,
                    () -> assertEquals("prefix", TextUtils.getText(blocks.get(0))),
                    () -> assertEquals("cellEDIT", TextUtils.getText(cell)));
            assertEquals(List.of("prefix", "cellEDIT"), visibleParagraphs(target));
        }
    }

    private static List<String> visibleParagraphs(WordprocessingMLPackage target) {
        var main = target.getMainDocumentPart();
        return assertDoesNotThrow(() -> main.getJAXBNodesViaXPath("//w:p", false))
                .stream().map(TextUtils::getText).toList();
    }

    @Test
    void subclassXPathRestoresEachEnclosingBodyAfterFailureAndRecovery() throws Exception {
        var target = converter.convert("prefix");
        var main = target.getMainDocumentPart();
        var failure = new IllegalArgumentException("cell failure");
        var inner = new HtmlToOpenXMLConverter(Map.of("marker", handler(pkg -> {
            var visible = visibleParagraphs(pkg);
            assertEquals(1, visible.size());
            if (visible.get(0).equals("fail")) throw failure;
            assertEquals(List.of("inner"), visible);
            RunUtils.getCurrentParagraph(pkg).getContent().addAll(main.createParagraphOfText("!").getContent());
        }))) { };
        String bad = "<table><tr><td>fail<marker></marker></td></tr></table>";
        String good = "<table><tr><td>inner<marker></marker></td></tr></table>";
        var outer = new HtmlToOpenXMLConverter(Map.of("nested", handler(pkg -> {
            assertEquals(List.of("outer"), visibleParagraphs(pkg));
            var cell = main.getJaxbElement();
            assertSame(failure, assertThrows(IllegalArgumentException.class, () -> inner.convert(bad, pkg)));
            assertSame(cell, main.getJaxbElement());
            assertEquals(List.of("outer"), visibleParagraphs(pkg));
            inner.convert(good, pkg);
            assertEquals(List.of("outer", "inner!"), visibleParagraphs(pkg));
        }))) { };

        queryParagraphs(target);
        var original = main.getJaxbElement();
        assertSame(failure, assertThrows(IllegalArgumentException.class, () -> inner.convert(bad, target)));
        assertSame(original, main.getJaxbElement());
        assertEquals(List.of("prefix"), visibleParagraphs(target));
        outer.convert("<table><tr><td>outer<nested></nested>after</td></tr></table>", target);
        assertEquals(List.of("prefix", "outer", "inner!", "after"), visibleParagraphs(target));
        inner.convert(good, target);
        assertEquals(List.of("prefix", "outer", "inner!", "after", "inner!"), visibleParagraphs(target));
    }

    @Test
    void subclassXPathIsIsolatedBeforeSuperAndKeepsDirectWritesAfterwards() throws Exception {
        var target = converter.convert("prefix");
        queryParagraphs(target);
        var custom = new HtmlToOpenXMLConverter() {
            @Override
            public WordprocessingMLPackage convert(String html, WordprocessingMLPackage pkg) {
                if (html.startsWith("<table>")) return super.convert(html, pkg);
                var main = pkg.getMainDocumentPart();
                main.addParagraphOfText("[");
                assertEquals(List.of("["), visibleParagraphs(pkg));
                super.convert(html, pkg);
                main.addParagraphOfText("]");
                return pkg;
            }
        };
        custom.convert("<table><tr><td>one</td><td>two</td></tr></table>", target);
        assertEquals(List.of("prefix", "[one", "]", "[two", "]"), visibleParagraphs(target));
    }

    @Test
    void subclassXPathAfterSuperSeesTheLastParagraphAfterAnEarlierQuery() {
        assertAll(
                () -> checkXPathAfterSuper(false, false),
                () -> checkXPathAfterSuper(false, true),
                () -> checkXPathAfterSuper(true, false),
                () -> checkXPathAfterSuper(true, true));
    }

    private void checkXPathAfterSuper(boolean refresh, boolean queryInHandler) throws Exception {
        for (boolean existingBinder : List.of(false, true)) {
            var target = converter.convert("prefix");
            if (existingBinder) queryParagraphs(target);
            var main = target.getMainDocumentPart();
            var marker = handler(pkg -> assertDoesNotThrow(() -> main.getJAXBNodesViaXPath("//w:p", refresh)));
            var custom = new HtmlToOpenXMLConverter(Map.of("marker", marker)) {
                @Override
                public WordprocessingMLPackage convert(String html, WordprocessingMLPackage pkg) {
                    if (html.startsWith("<table>")) return super.convert(html, pkg);
                    main.addParagraphOfText("[");
                    if (!queryInHandler) assertDoesNotThrow(() -> main.getJAXBNodesViaXPath("//w:p", refresh));
                    super.convert(html, pkg);
                    var visible = assertDoesNotThrow(() -> main.getJAXBNodesViaXPath("//w:p", refresh));
                    var last = assertInstanceOf(P.class, visible.get(visible.size() - 1));
                    last.getContent().addAll(main.createParagraphOfText("!").getContent());
                    return pkg;
                }
            };

            String first = queryInHandler ? "<p>a<marker></marker></p>" : "<p>a</p>";
            custom.convert("<table><tr><td>" + first + "<p>b</p></td></tr></table>", target);
            assertEquals(List.of("prefix", "[", "a", "b!"), visibleParagraphs(target));
        }
    }

    @Test
    void subclassHandlersQueryTheLatestParagraphInTheSameCell() {
        assertAll(() -> checkRepeatedCellQueries(false), () -> checkRepeatedCellQueries(true));
    }

    private void checkRepeatedCellQueries(boolean refresh) throws Exception {
        var target = converter.convert("prefix");
        var main = target.getMainDocumentPart();
        var custom = new HtmlToOpenXMLConverter(Map.of("marker", handler(pkg -> {
            var visible = assertDoesNotThrow(() -> main.getJAXBNodesViaXPath("//w:p", refresh));
            var last = assertInstanceOf(P.class, visible.get(visible.size() - 1));
            last.getContent().addAll(main.createParagraphOfText("!").getContent());
        }))) { };

        custom.convert("<table><tr><td><p>a</p><marker></marker><p>b</p><marker></marker></td></tr></table>", target);
        assertEquals(List.of("prefix", "a", "!", "b", "!"), visibleParagraphs(target));
    }

    @Test
    void subclassCommitsMetadataEditedAfterXPathOnSuccessfulAppend() throws Exception {
        for (boolean existingBinder : List.of(false, true)) {
            for (boolean refresh : List.of(false, true)) {
                var target = converter.convert("prefix");
                var main = target.getMainDocumentPart();
                if (existingBinder) queryParagraphs(target);
                var root = main.getJaxbElement();
                root.setBackground(RunUtils.getObjectFactory().createCTBackground());
                root.getBackground().setColor("112233");
                root.setIgnorable("abc");
                McSourceBindings.set(root, Map.of("abc", "urn:abc"));
                var custom = new HtmlToOpenXMLConverter(Map.of("marker", handler(pkg -> {
                    assertDoesNotThrow(() -> main.getJAXBNodesViaXPath("//w:p", refresh));
                    var current = main.getJaxbElement();
                    current.getBackground().setColor("445566");
                    current.setIgnorable("xyz");
                    McSourceBindings.set(current, Map.of("xyz", "urn:xyz"));
                }))) { };

                custom.convert(MARKER_TABLE, target);
                assertSame(root, main.getJaxbElement());
                assertEquals("445566", root.getBackground().getColor());
                assertSame(root, root.getBackground().getParent());
                assertEquals("xyz", root.getIgnorable());
                assertEquals(Map.of("xyz", "urn:xyz"), McSourceBindings.of(root));
                var saved = savedDocumentRoot(target);
                assertEquals("urn:xyz", saved.lookupNamespaceURI("xyz"));
                assertTrue(saved.getAttributeNS(McSourceBindings.MCE_NS, "Ignorable").contains("xyz"));
            }
        }
    }

    @Test
    void subclassMetadataRemovalsAfterXPathStayLocalToFragmentsAndFailedCells() throws Exception {
        var target = converter.convert("prefix");
        var root = target.getMainDocumentPart().getJaxbElement();
        var background = RunUtils.getObjectFactory().createCTBackground();
        background.setColor("112233");
        root.setBackground(background);
        root.setIgnorable("abc");
        McSourceBindings.set(root, Map.of("abc", "urn:abc"));
        var failure = new IllegalArgumentException("cell failure");
        var custom = new HtmlToOpenXMLConverter(Map.of("marker", handler(pkg -> {
            queryParagraphs(pkg);
            var current = pkg.getMainDocumentPart().getJaxbElement();
            current.setBackground(null);
            current.setIgnorable(null);
            McSourceBindings.set(current, null);
        }), "fail", handler(pkg -> { throw failure; }))) { };

        custom.convertFragment(MARKER_TABLE, target);
        assertSame(background, root.getBackground());
        assertEquals("abc", root.getIgnorable());
        assertEquals("urn:abc", McSourceBindings.of(root).get("abc"));

        String bad = "<table><tr><td><marker></marker><fail></fail></td></tr></table>";
        assertSame(failure, assertThrows(IllegalArgumentException.class, () -> custom.convert(bad, target)));
        assertSame(background, root.getBackground());
        assertEquals("abc", root.getIgnorable());
        assertEquals("urn:abc", McSourceBindings.of(root).get("abc"));

        custom.convert(MARKER_TABLE, target);
        assertNull(root.getBackground());
        assertNull(root.getIgnorable());
        assertNull(McSourceBindings.of(root));
    }

    @Test
    void subclassCellXPathPreservesDocumentMetadataAndSectionLayout() throws Exception {
        var target = twoSections();
        queryParagraphs(target);
        var main = target.getMainDocumentPart();
        var root = main.getJaxbElement();
        var background = RunUtils.getObjectFactory().createCTBackground();
        background.setColor("112233");
        root.setBackground(background);
        root.setIgnorable("abc");
        McSourceBindings.set(root, Map.of("abc", "urn:abc"));
        var custom = new HtmlToOpenXMLConverter(Map.of("marker", handler(pkg -> {
            assertEquals(List.of("cell"), visibleParagraphs(pkg));
            var cell = main.getJaxbElement();
            assertEquals("112233", cell.getBackground().getColor());
            assertEquals(BigInteger.valueOf(4000), cell.getBody().getSectPr().getPgSz().getW());
            pkg.getDocumentModel().refresh();
        }))) { };

        custom.convert("<table><tr><td>cell<marker></marker></td></tr></table>", target);
        assertSame(root, main.getJaxbElement());
        assertSame(background, root.getBackground());
        assertEquals("112233", background.getColor());
        assertEquals("abc", root.getIgnorable());
        assertEquals("urn:abc", savedDocumentRoot(target).lookupNamespaceURI("abc"));
        var sections = target.getDocumentModel().getSections();
        assertEquals(2, sections.size());
        assertEquals(BigInteger.valueOf(4000), sections.get(0).getSectPr().getPgSz().getW());
        assertEquals(BigInteger.valueOf(14000), sections.get(1).getSectPr().getPgSz().getW());
    }

    @Test
    void subclassReadOnlyXPathKeepsLaterBackgroundEditsAcrossSaveAndReopen() throws Exception {
        var target = converter.convert("prefix");
        var background = RunUtils.getObjectFactory().createCTBackground();
        background.setColor("112233");
        target.getMainDocumentPart().getJaxbElement().setBackground(background);
        var custom = new HtmlToOpenXMLConverter(Map.of("marker", handler(IsolatedHandlerTest::queryParagraphs))) { };

        custom.convert(MARKER_TABLE, target);
        background.setColor("AABBCC");
        var saved = new ByteArrayOutputStream();
        target.save(saved);
        var reopened = WordprocessingMLPackage.load(new ByteArrayInputStream(saved.toByteArray()));
        assertEquals("AABBCC", reopened.getMainDocumentPart().getJaxbElement().getBackground().getColor());
    }

    @Test
    void subclassXPathDistinguishesRebuiltPicturesFromPictureEdits() throws Exception {
        var target = converter.convert("prefix");
        var root = target.getMainDocumentPart().getJaxbElement();
        var background = RunUtils.getObjectFactory().createCTBackground();
        var vml = new org.docx4j.vml.ObjectFactory();
        var picture = vml.createBackground(vml.createCTBackground());
        picture.getValue().setFillcolor("#112233");
        background.getAnyAndAny().add(picture);
        root.setBackground(background);

        new HtmlToOpenXMLConverter(Map.of("marker", handler(IsolatedHandlerTest::queryParagraphs))) { }
                .convert(MARKER_TABLE, target);
        assertSame(background, root.getBackground());

        var edit = new HtmlToOpenXMLConverter(Map.of("marker", handler(pkg -> {
            queryParagraphs(pkg);
            var current = pkg.getMainDocumentPart().getJaxbElement().getBackground();
            var element = XmlUtils.unwrap(current.getAnyAndAny().get(0));
            ((org.docx4j.vml.CTBackground) element).setFillcolor("#445566");
        }))) { };
        edit.convert(MARKER_TABLE, target);
        var updated = XmlUtils.unwrap(root.getBackground().getAnyAndAny().get(0));
        assertEquals("#445566", ((org.docx4j.vml.CTBackground) updated).getFillcolor());
    }

    @Test
    void plainBuiltInCellsPreserveExistingXPathReferences() throws Exception {
        var target = converter.convert("prefix");
        var main = target.getMainDocumentPart();
        var before = main.getJAXBNodesViaXPath("//w:p", false).get(0);
        converter.convert("<table><tr><td>cell</td></tr></table>", target);
        queryParagraphs(target);
        assertSame(before, main.getContent().get(0));
    }

    @Test
    void plainSubclassCellsResetXPathEvenWhenTheyDoNotQuery() throws Exception {
        var target = converter.convert("prefix");
        var main = target.getMainDocumentPart();
        var before = main.getJAXBNodesViaXPath("//w:p", false).get(0);
        new HtmlToOpenXMLConverter() { }.convert("<table><tr><td>cell</td></tr></table>", target);
        assertSame(before, main.getContent().get(0));
        assertEquals(List.of("prefix", "cell"), visibleParagraphs(target));
        assertNotSame(before, main.getContent().get(0));
    }

    @Test
    void configuredBuiltInHandlersPreserveExistingXPathReferencesInCells() throws Exception {
        var target = converter.convert("prefix");
        var main = target.getMainDocumentPart();
        var before = main.getJAXBNodesViaXPath("//w:p", false).get(0);
        var configured = new HtmlToOpenXMLConverter(Map.of("img", new ImageHandler(1024, 2048),
                "p", new ParagraphHandler(false), "table", new TableHandler(false)));
        configured.convert("<table><tr><td><p><img alt='fallback'></p>"
                + "<table><tr><td>nested</td></tr></table></td></tr></table>", target);
        queryParagraphs(target);
        assertSame(before, main.getContent().get(0));
        assertEquals("fallbacknested", TextUtils.getText(main.getContent().get(1)));
    }

    @Test
    void nullRegistrationDisablesTheDefaultHandler() throws Exception {
        var custom = new HtmlToOpenXMLConverter(Collections.singletonMap("hr", null));
        var main = custom.convert("a<hr>b").getMainDocumentPart();
        assertEquals("ab", TextUtils.getText(main.getJaxbElement()));
        assertTrue(main.getJAXBNodesViaXPath("//w:pict", false).isEmpty());
    }

    @Test
    void cellHandlersOnlyRefreshSectionsWhenTheModelWasRebuilt() throws Exception {
        var handlers = Map.of("marker", handler(pkg -> {}));
        for (var custom : List.of(new HtmlToOpenXMLConverter(handlers), new HtmlToOpenXMLConverter(handlers) { })) {
            var target = twoSections();
            var sections = target.getDocumentModel().getSections();
            custom.convert("<table><tr><td>a<marker></marker></td><td>b</td></tr></table>", target);
            assertSame(sections, target.getDocumentModel().getSections());
        }
    }

    @Test
    void builtInCellCallbackResetsXPathEvenWhenItDoesNotQuery() throws Exception {
        var target = converter.convert("prefix");
        var main = target.getMainDocumentPart();
        var before = main.getJAXBNodesViaXPath("//w:p", false).get(0);
        withMarker(pkg -> {}).convert(MARKER_TABLE, target);
        assertSame(before, main.getContent().get(0));
        var live = main.getJAXBNodesViaXPath("//w:p", false);
        assertEquals(2, live.size());
        assertNotSame(before, live.get(0));
        assertSame(live.get(0), main.getContent().get(0));
        assertEquals("cell", TextUtils.getText(live.get(1)));
    }

    @Test
    void cachedContentListsRemainBoundToTheirOwnBodies() throws Exception {
        var target = converter.convert("prefix");
        var before = target.getMainDocumentPart().getContent();
        var inside = new AtomicReference<List<Object>>();
        var extra = RunUtils.getObjectFactory().createP();
        var custom = withMarker(pkg -> {
            inside.set(pkg.getMainDocumentPart().getContent());
            before.add(extra);
        });
        custom.convert("<table><tr><td>cell<marker></marker></td></tr></table>", target);
        inside.get().clear();
        assertEquals(3, before.size());
        assertSame(extra, before.get(1));
        assertEquals("cell", TextUtils.getText(assertInstanceOf(Tbl.class, before.get(2))));
    }

    @Test
    void ignoredImageRemovesOnlyTheSpeculativeFragmentParagraph() throws Exception {
        var target = converter.convert("<p>one</p><p>two</p><p></p>");
        var original = List.copyOf(target.getMainDocumentPart().getContent());
        var blocks = converter.renderBlocks("<p>a</p><img src='unsupported'>", target);
        assertEquals(1, blocks.size());
        assertEquals("a", TextUtils.getText(blocks.get(0)));
        assertEquals(original, target.getMainDocumentPart().getContent());
    }

    @Test
    void directWritesFromImageTableAndTextOverridesStayInOrder() throws Exception {
        var target = converter.convert("prefix");
        var custom = new HtmlToOpenXMLConverter(Map.of(
                "img", new ImageHandler() {
                    @Override public void handleTag(Node node, WordprocessingMLPackage pkg) {
                        pkg.getMainDocumentPart().addParagraphOfText("image");
                    }
                },
                "table", new TableHandler() {
                    @Override public void handleTag(Node node, WordprocessingMLPackage pkg) {
                        pkg.getMainDocumentPart().addParagraphOfText("table");
                    }
                },
                "#text", new PlainTextHandler() {
                    @Override public void handleTag(Node node, WordprocessingMLPackage pkg) {
                        pkg.getMainDocumentPart().addParagraphOfText("text");
                    }
                }));
        var blocks = custom.renderBlocks("<img><table></table>value", target);
        assertEquals(3, blocks.size());
        assertEquals("image", TextUtils.getText(blocks.get(0)));
        assertEquals("table", TextUtils.getText(blocks.get(1)));
        assertEquals("text", TextUtils.getText(blocks.get(2)));
        assertEquals("prefix", TextUtils.getText(target.getMainDocumentPart().getJaxbElement()));
    }

    private static void width(SectPr section, long twips) {
        section.getPgMar().setLeft(BigInteger.ZERO);
        section.getPgMar().setRight(BigInteger.ZERO);
        section.getPgSz().setW(BigInteger.valueOf(twips));
    }

    private WordprocessingMLPackage twoSections() throws Exception {
        var target = converter.convert("prefix");
        var last = target.getMainDocumentPart().getJaxbElement().getBody().getSectPr();
        var first = XmlUtils.deepCopy(last);
        width(first, 4000);
        width(last, 14000);
        var properties = RunUtils.getObjectFactory().createPPr();
        properties.setSectPr(first);
        RunUtils.getCurrentParagraph(target).setPPr(properties);
        return target;
    }

    private static long imageWidth(Object block) {
        var run = (R) ((P) block).getContent().get(0);
        var drawing = (Drawing) run.getContent().get(0);
        return ((Inline) drawing.getAnchorOrInline().get(0)).getExtent().getCx();
    }

    private static void addSectionBreak(WordprocessingMLPackage target) {
        var main = target.getMainDocumentPart();
        var section = XmlUtils.deepCopy(main.getJaxbElement().getBody().getSectPr());
        width(section, 3000);
        var properties = RunUtils.getObjectFactory().createPPr();
        properties.setSectPr(section);
        main.addParagraphOfText("break").setPPr(properties);
    }

    @Test
    void editsToTheSectionCopyDoNotChangeTablesInTheSameCallback() throws Exception {
        String table = "<table><tr><td>cell</td></tr></table>";
        var marker = handler(pkg -> {
            width(pkg.getMainDocumentPart().getJaxbElement().getBody().getSectPr(), 3000);
            converter.convert(table, pkg);
        });
        var handlers = Map.of("marker", marker);
        for (boolean subclass : List.of(false, true)) {
            var custom = subclass ? new HtmlToOpenXMLConverter(handlers) { } : new HtmlToOpenXMLConverter(handlers);
            var single = converter.convert("original");
            width(single.getMainDocumentPart().getJaxbElement().getBody().getSectPr(), 4000);
            for (var target : List.of(single, twoSections())) {
                var body = target.getMainDocumentPart().getJaxbElement().getBody();
                var xml = XmlUtils.marshaltoString(body);
                var blocks = custom.convertFragment("<marker></marker>", target);
                var fragment = assertInstanceOf(Tbl.class, blocks.get(0));
                assertEquals(BigInteger.valueOf(4000), fragment.getTblGrid().getGridCol().get(0).getW());
                assertEquals(xml, XmlUtils.marshaltoString(body));

                custom.convert("<table><tr><td><marker></marker></td></tr></table>", target);
                var outer = assertInstanceOf(Tbl.class, body.getContent().get(1));
                var cell = (Tc) ((Tr) outer.getContent().get(0)).getContent().get(0);
                var inner = assertInstanceOf(Tbl.class, cell.getContent().get(0));
                // Only an ordinary subclass append to a single section exposes the live settings.
                int expected = subclass && target == single ? 3000 : 4000;
                assertEquals(BigInteger.valueOf(expected), inner.getTblGrid().getGridCol().get(0).getW());
            }
        }
    }

    @Test
    void clearingTheCopiedPageWidthDoesNotResizeAnImageInTheSameCallback() throws Exception {
        var target = twoSections();
        var image = oversizedImage();
        var custom = withMarker(pkg -> {
            pkg.getMainDocumentPart().getJaxbElement().getBody().getSectPr().getPgSz().setW(null);
            converter.convert(image, pkg);
        });
        var blocks = custom.convertFragment("<marker></marker>", target);
        assertEquals(4000 * 635L, imageWidth(blocks.get(0)));
    }

    @Test
    void sectionBreakInsideAFragmentDoesNotChangeLaterTables() throws Exception {
        var marker = handler(IsolatedHandlerTest::addSectionBreak);
        var subclass = new HtmlToOpenXMLConverter(Map.of("marker", marker)) { };
        var custom = new HtmlToOpenXMLConverter(Map.of("marker", marker, "table", new TableHandler() { }));
        String table = "<table><tr><td>cell</td></tr></table>";
        for (var renderer : List.of(subclass, custom)) {
            var target = converter.convert("original");
            var body = target.getMainDocumentPart().getJaxbElement().getBody();
            width(body.getSectPr(), 9000);
            var xml = XmlUtils.marshaltoString(body);
            var blocks = renderer.convertFragment(table + "<marker></marker>" + table, target);
            assertEquals(3, blocks.size());
            var section = assertInstanceOf(P.class, blocks.get(1)).getPPr().getSectPr();
            assertEquals(BigInteger.valueOf(3000), section.getPgSz().getW());
            for (var block : List.of(blocks.get(0), blocks.get(2))) {
                var grid = assertInstanceOf(Tbl.class, block).getTblGrid();
                assertEquals(BigInteger.valueOf(9000), grid.getGridCol().get(0).getW());
            }
            assertEquals(xml, XmlUtils.marshaltoString(body));
        }
    }

    @Test
    void fragmentImageIgnoresSectionBreaksAfterXPathAndModelRefresh() throws Exception {
        var target = converter.convert("original");
        var section = target.getMainDocumentPart().getJaxbElement().getBody().getSectPr();
        width(section, 9000);
        var image = Jsoup.parse(oversizedImage()).selectFirst("img");
        var failure = new IllegalStateException("nested handler failed");
        var nested = withMarker(pkg -> { throw failure; });
        var custom = withMarker(pkg -> {
            addSectionBreak(pkg);
            queryParagraphs(pkg);
            pkg.getDocumentModel().refresh();
            assertSame(failure, assertThrows(IllegalStateException.class,
                    () -> nested.convertFragment("<marker></marker>", pkg)));
            pkg.getMainDocumentPart().getContent().add(RunUtils.getObjectFactory().createP());
            new ImageHandler().handleTag(image, pkg);
        });
        var blocks = custom.convertFragment("<marker></marker>", target);
        assertEquals(9000 * 635L, imageWidth(blocks.get(1)));
        assertSame(section, target.getDocumentModel().getSections().get(0).getSectPr());
    }

    @Test
    void subclassCellIgnoresItsOwnSectionBreakAfterFailedCallerRefresh() throws Exception {
        var target = twoSections();
        var model = target.getDocumentModel();
        var body = target.getMainDocumentPart().getJaxbElement().getBody();
        body.getSectPr().getPgSz().setW(null);
        assertThrows(NullPointerException.class, model::refresh);
        var custom = new HtmlToOpenXMLConverter(Map.of("marker", handler(IsolatedHandlerTest::addSectionBreak))) { };
        String nested = "<table><tr><td>inner</td></tr></table>";
        custom.convert("<table><tr><td><marker></marker>" + nested + "</td></tr></table>", target);
        var outer = (Tbl) body.getContent().get(1);
        var cell = (Tc) ((Tr) outer.getContent().get(0)).getContent().get(0);
        var inner = assertInstanceOf(Tbl.class, cell.getContent().get(1));
        assertEquals(BigInteger.valueOf(4000), inner.getTblGrid().getGridCol().get(0).getW());
    }

    @Test
    void appendUsesNewlySuppliedFirstSectionWidthWithoutRefreshingTheModel() throws Exception {
        var target = twoSections();
        var first = RunUtils.getCurrentParagraph(target).getPPr().getSectPr();
        first.getPgSz().setW(null);
        var image = oversizedImage();
        converter.convertFragment(image, target);
        assertNull(first.getPgSz().getW());

        first.getPgSz().setW(BigInteger.valueOf(6000));
        converter.convert("<p>" + image + "</p>", target);
        assertEquals(6000 * 635L, imageWidth(RunUtils.getCurrentParagraph(target)));
    }

    @Test
    void missingLastWidthKeepsTheFirstSectionAcrossSubclassCellsAndAppends() throws Exception {
        var target = twoSections();
        var main = target.getMainDocumentPart();
        var body = main.getJaxbElement().getBody();
        var first = RunUtils.getCurrentParagraph(target).getPPr().getSectPr();
        var last = body.getSectPr();
        last.getPgSz().setW(null);
        var xml = XmlUtils.marshaltoString(body);
        var custom = new HtmlToOpenXMLConverter() { };
        String table = "<table><tr><td>cell</td></tr></table>";

        var blocks = custom.convertFragment(table + table, target);
        assertEquals(2, blocks.size());
        assertSame(body, main.getJaxbElement().getBody());
        assertEquals(xml, XmlUtils.marshaltoString(body));
        converter.convert(table, target);
        for (var block : List.of(blocks.get(0), blocks.get(1), main.getContent().get(1))) {
            var grid = assertInstanceOf(Tbl.class, block).getTblGrid();
            assertEquals(BigInteger.valueOf(4000), grid.getGridCol().get(0).getW());
        }
        var sections = target.getDocumentModel().getSections();
        assertEquals(2, sections.size());
        assertSame(first, sections.get(0).getSectPr());
        assertSame(last, sections.get(1).getSectPr());
        assertNull(last.getPgSz().getW());
    }

    @Test
    void failedCallerRefreshKeepsTheFirstSectionForLaterTables() throws Exception {
        String table = "<table><tr><td>cell</td></tr></table>";
        for (var renderer : List.of(converter, new HtmlToOpenXMLConverter() { })) {
            var target = twoSections();
            var body = target.getMainDocumentPart().getJaxbElement().getBody();
            renderer.convertFragment(table, target);
            var last = body.getSectPr();
            last.getPgSz().setW(null);
            assertThrows(NullPointerException.class, target.getDocumentModel()::refresh);

            var xml = XmlUtils.marshaltoString(body);
            var block = assertInstanceOf(Tbl.class, renderer.convertFragment(table, target).get(0));
            assertEquals(BigInteger.valueOf(4000), block.getTblGrid().getGridCol().get(0).getW());
            assertEquals(xml, XmlUtils.marshaltoString(body));

            width(last, 8000);
            renderer.convert(table, target);
            var appended = assertInstanceOf(Tbl.class, body.getContent().get(1));
            assertEquals(BigInteger.valueOf(4000), appended.getTblGrid().getGridCol().get(0).getW());
        }
    }

    @Test
    void failedCallerRefreshUsesDefaultPaperForAnIncompleteFirstSection() throws Exception {
        var image = oversizedImage();
        for (var renderer : List.of(converter, new HtmlToOpenXMLConverter() { })) {
            var target = twoSections();
            var model = target.getDocumentModel();
            var first = RunUtils.getCurrentParagraph(target).getPPr().getSectPr();
            first.getPgSz().setW(null);
            assertThrows(NullPointerException.class, model::refresh);

            int expected = new PageDimensions(null, first.getPgMar()).getWritableWidthTwips();
            var blocks = renderer.convertFragment(image, target);
            assertEquals(expected * 635L, imageWidth(blocks.get(0)));
            assertNull(first.getPgSz().getW());

            width(first, 6000);
            renderer.convert("<p>" + image + "</p>", target);
            assertEquals(6000 * 635L, imageWidth(RunUtils.getCurrentParagraph(target)));
        }
    }

    @Test
    void failedHandlerRefreshRestoresBothSectionsWhenTheLastWidthIsMissing() throws Exception {
        var target = twoSections();
        var body = target.getMainDocumentPart().getJaxbElement().getBody();
        var last = body.getSectPr();
        last.getPgSz().setW(null);
        var failure = new IllegalStateException("handler failed");
        var custom = withMarker(pkg -> {
            pkg.getDocumentModel().refresh();
            assertEquals(1, pkg.getDocumentModel().getSections().size());
            throw failure;
        });

        assertSame(failure, assertThrows(IllegalStateException.class,
                () -> custom.convertFragment("<marker></marker>", target)));
        var sections = target.getDocumentModel().getSections();
        assertEquals(2, sections.size());
        assertSame(last, sections.get(1).getSectPr());
        assertNull(last.getPgSz().getW());
        var first = RunUtils.getCurrentParagraph(target).getPPr().getSectPr();
        assertSame(first, sections.get(0).getSectPr());
        width(first, 6000);
        var blocks = converter.convertFragment(oversizedImage(), target);
        assertEquals(6000 * 635L, imageWidth(blocks.get(0)));
    }

    private static String oversizedImage() throws Exception {
        var bytes = new ByteArrayOutputStream();
        ImageIO.write(new BufferedImage(2, 2, BufferedImage.TYPE_INT_RGB), "png", bytes);
        return "<img width='5000' src='data:image/png;base64,"
                + Base64.getEncoder().encodeToString(bytes.toByteArray()) + "'>";
    }

    @Test
    void configuredImageUsesFirstSectionAndLeavesLiveDimensionsForLaterAppends() throws Exception {
        var target = twoSections();
        var first = RunUtils.getCurrentParagraph(target).getPPr().getSectPr();
        var image = oversizedImage();
        var custom = new HtmlToOpenXMLConverter(Map.of("img", new ImageHandler()));
        var blocks = custom.renderBlocks(image, target);
        assertEquals(4000 * 635L, imageWidth(blocks.get(0)));
        assertEquals(2, target.getDocumentModel().getSections().size());
        width(first, 6000);
        converter.convert("<p>" + image + "</p>", target);
        assertEquals(6000 * 635L, imageWidth(RunUtils.getCurrentParagraph(target)));
    }

    @Test
    void configuredTableUsesOriginalFirstSection() throws Exception {
        var target = twoSections();
        var custom = new HtmlToOpenXMLConverter(Map.of("table", new TableHandler()));
        var iterator = target.getMainDocumentPart().getContent().iterator();
        var blocks = custom.renderBlocks("<table><tr><td>cell</td></tr></table>", target);
        assertEquals("prefix", TextUtils.getText(iterator.next()));
        var table = assertInstanceOf(Tbl.class, blocks.get(0));
        assertEquals(BigInteger.valueOf(4000), table.getTblGrid().getGridCol().get(0).getW());
    }

    @Test
    void refreshingLayoutDuringAHandlerDoesNotChangeSubsequentConversions() throws Exception {
        for (boolean fail : List.of(false, true)) {
            var target = twoSections();
            var failure = new IllegalArgumentException("handler failed");
            var custom = withMarker(pkg -> {
                pkg.getDocumentModel().refresh();
                assertEquals(4000, pkg.getDocumentModel().getSections().get(0).getPageDimensions().getWritableWidthTwips());
                if (fail) throw failure;
            });
            if (fail) {
                assertSame(failure, assertThrows(IllegalArgumentException.class,
                        () -> custom.renderBlocks("<marker></marker>", target)));
            } else {
                custom.renderBlocks("<marker></marker>", target);
            }
            width(RunUtils.getCurrentParagraph(target).getPPr().getSectPr(), 6000);
            converter.convert("<table><tr><td>cell</td></tr></table>", target);
            var table = (Tbl) target.getMainDocumentPart().getContent().get(1);
            assertEquals(BigInteger.valueOf(6000), table.getTblGrid().getGridCol().get(0).getW());
        }
    }

    @Test
    void aLoneParagraphSectionIsVisibleToTheCellHandler() throws Exception {
        var target = twoSections();
        var body = target.getMainDocumentPart().getJaxbElement().getBody();
        body.setSectPr(null);
        withMarker(pkg -> assertEquals(BigInteger.valueOf(4000),
                pkg.getMainDocumentPart().getJaxbElement().getBody().getSectPr().getPgSz().getW()))
                .convert(MARKER_TABLE, target);
        assertNull(body.getSectPr());
    }

    @Test
    void refreshingAfterXPathMakesFirstSectionEditsVisibleToCellHandlers() throws Exception {
        for (boolean subclass : List.of(false, true)) {
            var target = twoSections();
            var model = target.getDocumentModel();
            queryParagraphs(target);
            var live = RunUtils.getCurrentParagraph(target).getPPr().getSectPr();
            width(live, 10000);
            assertNotSame(live, model.getSections().get(0).getSectPr());
            model.refresh();
            var handlers = Map.of("marker", handler(pkg -> assertEquals(BigInteger.valueOf(10000),
                    pkg.getMainDocumentPart().getJaxbElement().getBody().getSectPr().getPgSz().getW())));
            var custom = subclass ? new HtmlToOpenXMLConverter(handlers) { } : new HtmlToOpenXMLConverter(handlers);
            custom.convert(MARKER_TABLE, target);
        }
    }

    @Test
    void cellHandlersUseTheLiveSingleSectionAfterTheModelWasCached() throws Exception {
        var handlers = Map.of("marker", handler(pkg -> {
            var body = pkg.getMainDocumentPart().getJaxbElement().getBody();
            assertEquals(BigInteger.valueOf(18000), body.getSectPr().getPgSz().getW());
            var replacement = XmlUtils.deepCopy(body.getSectPr());
            width(replacement, 7777);
            body.setSectPr(replacement);
        }));
        for (boolean subclass : List.of(false, true)) {
            var target = converter.convert("prefix");
            var body = target.getMainDocumentPart().getJaxbElement().getBody();
            width(body.getSectPr(), 6000);
            converter.convert("<table><tr><td>first</td></tr></table>", target);
            var live = XmlUtils.deepCopy(body.getSectPr());
            width(live, 18000);
            body.setSectPr(live);
            var custom = subclass ? new HtmlToOpenXMLConverter(handlers) { } : new HtmlToOpenXMLConverter(handlers);
            custom.convert(MARKER_TABLE, target);
            assertEquals(BigInteger.valueOf(subclass ? 7777 : 18000), body.getSectPr().getPgSz().getW());
            if (!subclass) assertSame(live, body.getSectPr());
        }
    }

    @Test
    void subclassCellEditsDoNotChangeTheFirstParagraphSection() throws Exception {
        var target = twoSections();
        var first = RunUtils.getCurrentParagraph(target).getPPr().getSectPr();
        var handlers = Map.of("marker", handler(pkg ->
                width(pkg.getMainDocumentPart().getJaxbElement().getBody().getSectPr(), 7777)));
        new HtmlToOpenXMLConverter(handlers) { }.convert(MARKER_TABLE, target);
        assertEquals(BigInteger.valueOf(4000), first.getPgSz().getW());
    }

    @Test
    void nestedTablesAfterARefreshUseTheFirstSectionEvenWithoutABodySection() throws Exception {
        var handlers = Map.of("marker", handler(pkg -> pkg.getDocumentModel().refresh()));
        for (var custom : List.of(new HtmlToOpenXMLConverter(handlers), new HtmlToOpenXMLConverter(handlers) { })) {
            for (boolean hasLastSection : List.of(true, false)) {
                var target = twoSections();
                var main = target.getMainDocumentPart();
                var body = main.getJaxbElement().getBody();
                if (!hasLastSection) body.setSectPr(null);
                var last = body.getSectPr();
                custom.convert("<table><tr><td><marker></marker><table><tr><td>inner</td></tr></table>"
                        + "</td></tr></table>", target);
                var outer = (Tbl) main.getContent().get(1);
                var cell = (Tc) ((Tr) outer.getContent().get(0)).getContent().get(0);
                var nested = cell.getContent().stream().filter(Tbl.class::isInstance)
                        .map(Tbl.class::cast).findFirst().orElseThrow();
                assertEquals(BigInteger.valueOf(4000), nested.getTblGrid().getGridCol().get(0).getW());
                assertSame(last, body.getSectPr());
            }
        }
    }

    @Test
    void refreshingLayoutInASubclassCellKeepsTheOriginalSectionsForLaterTables() throws Exception {
        for (boolean fail : List.of(false, true)) {
            var target = twoSections();
            var failure = new IllegalArgumentException("cell failed");
            var custom = new HtmlToOpenXMLConverter(Map.of("marker", handler(pkg -> {
                pkg.getDocumentModel().refresh();
                if (fail) throw failure;
            }))) { };
            String html = "<table><tr><td><marker></marker></td></tr></table>";
            if (fail) {
                assertSame(failure, assertThrows(IllegalArgumentException.class, () -> custom.convert(html, target)));
            } else {
                custom.convert(html, target);
            }
            converter.convert("<table><tr><td>next</td></tr></table>", target);
            var blocks = target.getMainDocumentPart().getContent();
            var table = assertInstanceOf(Tbl.class, blocks.get(blocks.size() - 1));
            assertEquals(BigInteger.valueOf(4000), table.getTblGrid().getGridCol().get(0).getW());
            assertEquals(2, target.getDocumentModel().getSections().size());
        }
    }

    @Test
    void subclassRunUtilsWritesStayInTheCellInsideIsolatedOutput() throws Exception {
        var target = converter.convert("prefix");
        var original = target.getMainDocumentPart().getContent();
        var prefix = original.get(0);
        var custom = new HtmlToOpenXMLConverter() {
            @Override
            public WordprocessingMLPackage convert(String html, WordprocessingMLPackage pkg) {
                assertEquals(List.of(prefix), original);
                var cell = RunUtils.getCurrentParagraph(pkg);
                assertSame(cell, pkg.getMainDocumentPart().getContent().get(0));
                super.convert(html, pkg);
                assertSame(cell, RunUtils.getCurrentParagraph(pkg));
                return pkg;
            }
        };
        var blocks = custom.convertFragment("<p>before</p><table><tr><td>cell</td></tr></table>after", target);
        assertEquals(3, blocks.size());
        assertEquals("before", TextUtils.getText(blocks.get(0)));
        assertEquals("cell", TextUtils.getText(assertInstanceOf(Tbl.class, blocks.get(1))));
        assertEquals("after", TextUtils.getText(blocks.get(2)));
        assertEquals("prefix", TextUtils.getText(target.getMainDocumentPart().getJaxbElement()));
    }

    @Test
    void replacingTheMainPartIsRejectedAndRestoresTheOriginalShortcut() throws Exception {
        var target = converter.convert("prefix");
        var original = target.getMainDocumentPart();
        var replacement = new MainDocumentPart();
        var custom = withMarker(pkg -> pkg.setPartShortcut(replacement, Namespaces.DOCUMENT));
        assertThrows(IllegalStateException.class, () -> custom.renderBlocks("<marker></marker>", target));
        assertSame(original, target.getMainDocumentPart());
        assertEquals("prefix", TextUtils.getText(original.getJaxbElement()));
    }

    private List<Object> render(HtmlToOpenXMLConverter custom, String html, boolean isolated) throws Exception {
        if (!isolated) return custom.convert(html).getMainDocumentPart().getContent();
        var target = converter.convert("prefix");
        var original = target.getMainDocumentPart().getJaxbElement();
        var xml = XmlUtils.marshaltoString(original);
        var blocks = custom.renderBlocks(html, target);
        assertSame(original, target.getMainDocumentPart().getJaxbElement());
        assertEquals(xml, XmlUtils.marshaltoString(original));
        return blocks;
    }

    private static void queryParagraphs(WordprocessingMLPackage pkg) {
        assertDoesNotThrow(() -> pkg.getMainDocumentPart().getJAXBNodesViaXPath("//w:p", false));
    }

    @Test
    void replacingTheLastParagraphLinksEveryNewRun() throws Exception {
        var custom = new HtmlToOpenXMLConverter(Map.of("img", new ImageHandler() {
            @Override public void handleTag(Node node, WordprocessingMLPackage pkg) {
                var blocks = pkg.getMainDocumentPart().getContent();
                blocks.remove(blocks.size() - 1);
                super.handleTag(node, pkg);
                if (node.hasAttr("twice")) super.handleTag(node, pkg);
            }
        }));
        for (boolean isolated : List.of(false, true)) {
            for (boolean twice : List.of(false, true)) {
                String html = "<p>&nbsp;<a href='https://example.org'><img alt='image'"
                        + (twice ? " twice" : "") + "></a></p>";
                var paragraph = (P) render(custom, html, isolated).get(0);
                assertEquals(1, paragraph.getContent().size());
                var link = assertInstanceOf(P.Hyperlink.class, XmlUtils.unwrap(paragraph.getContent().get(0)));
                assertEquals(twice ? "imageimage" : "image", TextUtils.getText(link));
            }
        }
    }

    @Test
    void replacementImageParagraphGetsAlignmentAndListIndent() throws Exception {
        var custom = new HtmlToOpenXMLConverter(Map.of("img", new ImageHandler() {
            @Override public void handleTag(Node node, WordprocessingMLPackage pkg) {
                var main = pkg.getMainDocumentPart();
                main.getContent().remove(main.getContent().size() - 1);
                main.addParagraphOfText("image");
            }
        }));
        for (boolean isolated : List.of(false, true)) {
            var blocks = render(custom, "<div style='text-align:center'>old<img></div>"
                    + "<ul><li>x<p>&nbsp;<img></p></li></ul>", isolated);
            assertEquals(3, blocks.size());
            assertEquals(JcEnumeration.CENTER, ((P) blocks.get(0)).getPPr().getJc().getVal());
            assertEquals(BigInteger.valueOf(720), ((P) blocks.get(2)).getPPr().getInd().getLeft());
        }
    }

    @Test
    void ignoredImageAfterXPathDoesNotAlignAnExistingRule() throws Exception {
        var custom = new HtmlToOpenXMLConverter(Map.of("img", new ImageHandler() {
            @Override public void handleTag(Node node, WordprocessingMLPackage pkg) {
                queryParagraphs(pkg);
                super.handleTag(node, pkg);
            }
        }));
        for (boolean isolated : List.of(false, true)) {
            var blocks = render(custom, "<hr><div style='text-align:center'><img src='unsupported'></div>", isolated);
            assertEquals(1, blocks.size());
            assertNull(((P) blocks.get(0)).getPPr());

            var afterParagraph = render(custom, "<p>a</p><img src='unsupported'>", isolated);
            assertEquals(1, afterParagraph.size());
            assertEquals("a", TextUtils.getText(afterParagraph.get(0)));
        }
    }

    @Test
    void customBlockAfterXPathInAListItemKeepsContinuationIndentation() throws Exception {
        var custom = withMarker(pkg -> {
            queryParagraphs(pkg);
            pkg.getMainDocumentPart().addParagraphOfText("continuation");
        });
        for (boolean isolated : List.of(false, true)) {
            var blocks = render(custom, "<ol><li>item<marker></marker></li></ol>", isolated);
            assertEquals(2, blocks.size());
            assertNotNull(((P) blocks.get(0)).getPPr().getNumPr());
            var continuation = (P) blocks.get(1);
            assertEquals("continuation", TextUtils.getText(continuation));
            assertNull(continuation.getPPr().getNumPr());
            assertEquals(BigInteger.valueOf(720), continuation.getPPr().getInd().getLeft());
        }
    }

    @Test
    void xpathBeforeListParagraphsAndHeadingsKeepsMarkersWithTheirText() throws Exception {
        var custom = withMarker(IsolatedHandlerTest::queryParagraphs);
        for (boolean isolated : List.of(false, true)) {
            for (String tag : List.of("p", "h2")) {
                var item = "<li><marker></marker><" + tag + ">item</" + tag + "></li>";
                var blocks = render(custom, "<ol>" + item.repeat(2) + "</ol>", isolated);
                assertEquals(2, blocks.size());
                for (Object block : blocks) {
                    var paragraph = (P) block;
                    assertEquals("item", TextUtils.getText(paragraph));
                    assertNotNull(paragraph.getPPr().getNumPr());
                    if ("h2".equals(tag)) assertEquals("Heading2", paragraph.getPPr().getPStyle().getVal());
                }
            }
        }
    }

    @Test
    void headingAfterATableAndXPathDoesNotTakeTheListMarker() throws Exception {
        var custom = withMarker(IsolatedHandlerTest::queryParagraphs);
        String html = "<ol><li><table><tr><td>cell</td></tr></table>"
                + "<marker></marker>\n  <h2>Heading</h2></li></ol>";
        for (boolean isolated : List.of(false, true)) {
            var blocks = render(custom, html, isolated);
            assertEquals(3, blocks.size());
            assertNotNull(((P) blocks.get(0)).getPPr().getNumPr());
            assertInstanceOf(Tbl.class, XmlUtils.unwrap(blocks.get(1)));
            assertEquals("Heading", TextUtils.getText(blocks.get(2)));
            assertNull(((P) blocks.get(2)).getPPr().getNumPr());
        }
    }

    @Test
    void insertingAnEarlierBlockKeepsTheNumberOnTheItemText() throws Exception {
        var custom = withMarker(pkg -> {
            var main = pkg.getMainDocumentPart();
            var top = main.addParagraphOfText("TOP");
            main.getContent().remove(top);
            main.getContent().add(0, top);
        });
        for (boolean isolated : List.of(false, true)) {
            var blocks = render(custom, "<ol><li><marker></marker><p>text</p></li></ol>", isolated);
            assertEquals(2, blocks.size());
            assertEquals("TOP", TextUtils.getText(blocks.get(0)));
            assertEquals("text", TextUtils.getText(blocks.get(1)));
            assertNotNull(((P) blocks.get(1)).getPPr().getNumPr());
        }
    }

    @Test
    void removingAnEarlierBlockKeepsTheNumberWithOrWithoutASeparateXPathQuery() throws Exception {
        var custom = new HtmlToOpenXMLConverter(Map.of(
                "remove", handler(pkg -> pkg.getMainDocumentPart().getContent().remove(0)),
                "query", handler(IsolatedHandlerTest::queryParagraphs)));
        String query = "<query></query>";
        String remove = "<remove></remove>";
        for (boolean isolated : List.of(false, true)) {
            for (String tags : List.of(remove, query + remove, remove + query)) {
                var blocks = render(custom, "<p>before</p><ol><li>" + tags + "\n<p>text</p></li></ol>", isolated);
                assertEquals(1, blocks.size(), tags);
                assertEquals("text", TextUtils.getText(blocks.get(0)));
                assertNotNull(((P) blocks.get(0)).getPPr().getNumPr());
            }
        }
    }

    @Test
    void removingNumberingDoesNotLeaveAnEmptyParagraph() throws Exception {
        for (boolean clearProperties : List.of(false, true)) {
            var custom = withMarker(pkg -> {
                var paragraph = RunUtils.getCurrentParagraph(pkg);
                if (clearProperties) paragraph.setPPr(null);
                else paragraph.getPPr().setNumPr(null);
            });
            for (boolean isolated : List.of(false, true)) {
                var blocks = render(custom, "<ul><li><marker></marker>\n<p>text</p></li></ul>", isolated);
                assertEquals(1, blocks.size());
                var paragraph = (P) blocks.get(0);
                assertEquals("text", TextUtils.getText(paragraph));
                if (paragraph.getPPr() != null) assertNull(paragraph.getPPr().getNumPr());
            }
        }
    }

    @Test
    void removingTheItemParagraphDoesNotTurnWhitespaceIntoABlock() throws Exception {
        var custom = new HtmlToOpenXMLConverter(Map.of(
                "marker", handler(pkg -> pkg.getMainDocumentPart().getContent().clear()),
                "query", handler(IsolatedHandlerTest::queryParagraphs)));
        for (boolean isolated : List.of(false, true)) {
            for (String next : List.of(" ", "<query></query>")) {
                var blocks = render(custom, "<ul><li><marker></marker>" + next + "<p>two</p></li></ul>", isolated);
                assertEquals(1, blocks.size());
                assertEquals("two", TextUtils.getText(blocks.get(0)));
            }
        }
    }

    @Test
    void replacementListParagraphGetsContinuationIndentation() throws Exception {
        var custom = withMarker(pkg -> {
            var main = pkg.getMainDocumentPart();
            main.getContent().clear();
            main.addParagraphOfText("replacement");
        });
        for (boolean isolated : List.of(false, true)) {
            var blocks = render(custom, "<ul><li>item<marker></marker></li></ul>", isolated);
            assertEquals(1, blocks.size());
            var paragraph = (P) blocks.get(0);
            assertEquals("replacement", TextUtils.getText(paragraph));
            assertNull(paragraph.getPPr().getNumPr());
            assertEquals(BigInteger.valueOf(720), paragraph.getPPr().getInd().getLeft());
        }
    }

    @Test
    void whitespaceAfterATableIsIgnoredEvenAfterACustomParagraph() throws Exception {
        var custom = withMarker(pkg -> pkg.getMainDocumentPart().addParagraphOfText("one"));
        String html = "<ul><li><marker></marker><table><tr><td>cell</td></tr></table>\n</li></ul>";
        for (boolean isolated : List.of(false, true)) {
            var blocks = render(custom, html, isolated);
            assertEquals(3, blocks.size());
            assertNotNull(((P) blocks.get(0)).getPPr().getNumPr());
            assertEquals("one", TextUtils.getText(blocks.get(1)));
            assertInstanceOf(Tbl.class, blocks.get(2));
        }
    }

    @Test
    void emptyCustomParagraphDoesNotAcquireALeadingSpace() throws Exception {
        var custom = withMarker(pkg -> RunUtils.createParagraph(pkg, null));
        for (boolean isolated : List.of(false, true)) {
            var blocks = render(custom, "<ul><li><marker></marker> <b>two</b></li></ul>", isolated);
            assertEquals(2, blocks.size());
            assertEquals("two", TextUtils.getText(blocks.get(1)));
        }
    }

    @Test
    void whitespaceDoesNotAlignACustomParagraphUntilInlineContentArrives() throws Exception {
        var custom = withMarker(pkg -> pkg.getMainDocumentPart().addParagraphOfText("one"));
        String start = "<div style='text-align:center'><ul><li><marker></marker>";
        String end = "</li></ul></div>";
        for (boolean isolated : List.of(false, true)) {
            for (String suffix : List.of("", "\n", "\n<!-- end -->", "\n<p>next</p>")) {
                var blocks = render(custom, start + suffix + end, isolated);
                var first = (P) blocks.get(1);
                assertNull(first.getPPr().getJc());
                assertEquals("one", TextUtils.getText(first));
            }
            var blocks = render(custom, start + " <b>two</b>" + end, isolated);
            var paragraph = (P) blocks.get(1);
            assertEquals("one two", TextUtils.getText(paragraph));
            assertEquals(JcEnumeration.CENTER, paragraph.getPPr().getJc().getVal());
        }
    }

    @Test
    void separatorDoesNotRestorePropertiesRemovedByAHandler() throws Exception {
        var custom = new HtmlToOpenXMLConverter(Map.of(
                "marker", handler(pkg -> pkg.getMainDocumentPart().addParagraphOfText("one")),
                "reset", handler(pkg -> RunUtils.getCurrentParagraph(pkg).setPPr(null)),
                "check", handler(pkg -> assertNull(RunUtils.getCurrentParagraph(pkg).getPPr()))));
        String start = "<ul style='text-align:center'><li><marker></marker><reset></reset> ";
        for (boolean isolated : List.of(false, true)) {
            var blocks = render(custom, start + "</li></ul>", isolated);
            assertEquals(2, blocks.size());
            assertNull(((P) blocks.get(1)).getPPr());

            var continued = render(custom, start + "<span><check></check>two</span></li></ul>", isolated);
            assertEquals("one two", TextUtils.getText(continued.get(1)));
        }
    }

    @Test
    void trailingWhitespaceDoesNotInvokeRepeatableHandlersOrCreateALink() throws Exception {
        var custom = new HtmlToOpenXMLConverter(Map.of(
                "marker", handler(pkg -> pkg.getMainDocumentPart().addParagraphOfText("one")),
                "watch", new TagHandler() {
                    public boolean isRepeatable() { return true; }
                    public void handleTag(Node node, WordprocessingMLPackage pkg) {
                        fail("Unexpected handler call for list indentation");
                    }
                }));
        String html = "<watch><a href='https://example.org'><ul><li><marker></marker>\n</li></ul></a></watch>";
        for (boolean isolated : List.of(false, true)) {
            var blocks = render(custom, html, isolated);
            var paragraph = (P) blocks.get(1);
            assertEquals("one", TextUtils.getText(paragraph));
            assertEquals(1, paragraph.getContent().size());
            assertInstanceOf(R.class, paragraph.getContent().get(0));
        }
    }

    @Test
    void removingTheMarkerSurvivesXPathInTheSameOrAnotherHandler() throws Exception {
        Consumer<WordprocessingMLPackage> remove = pkg -> RunUtils.getCurrentParagraph(pkg).getPPr().setNumPr(null);
        var custom = new HtmlToOpenXMLConverter(Map.of(
                "query", handler(IsolatedHandlerTest::queryParagraphs),
                "remove", handler(remove),
                "both", handler(pkg -> {
                    queryParagraphs(pkg);
                    remove.accept(pkg);
                })));
        for (boolean isolated : List.of(false, true)) {
            for (String tags : List.of("<both></both>", "<remove></remove><query></query>",
                    "<query></query><remove></remove>")) {
                var blocks = render(custom, "<ul><li>" + tags + "\n<p>text</p></li></ul>", isolated);
                assertEquals(1, blocks.size(), tags);
                var paragraph = (P) blocks.get(0);
                assertEquals("text", TextUtils.getText(paragraph));
                if (paragraph.getPPr() != null) assertNull(paragraph.getPPr().getNumPr());
            }
        }
    }

    @Test
    void separatorFollowsTheLastOfTwoCustomParagraphs() throws Exception {
        var custom = withMarker(pkg -> pkg.getMainDocumentPart().addParagraphOfText("one"));
        String html = "<ul><li><marker></marker><marker></marker> <b>two</b></li></ul>";
        for (boolean isolated : List.of(false, true)) {
            var blocks = render(custom, html, isolated);
            assertEquals(3, blocks.size());
            assertNotNull(((P) blocks.get(0)).getPPr().getNumPr());
            assertEquals("", TextUtils.getText(blocks.get(0)));
            assertEquals("one", TextUtils.getText(blocks.get(1)));
            assertEquals("one two", TextUtils.getText(blocks.get(2)));
        }
    }

    @Test
    void whitespaceAfterACustomListParagraphSeparatesInlineText() throws Exception {
        var custom = new HtmlToOpenXMLConverter(Map.of(
                "query", handler(IsolatedHandlerTest::queryParagraphs),
                "marker", handler(pkg -> pkg.getMainDocumentPart().addParagraphOfText("one")),
                "img", new ImageHandler() {
                    @Override public void handleTag(Node node, WordprocessingMLPackage pkg) {
                        pkg.getMainDocumentPart().addParagraphOfText("one");
                    }
                },
                "table", new TableHandler() {
                    @Override public void handleTag(Node node, WordprocessingMLPackage pkg) {
                        pkg.getMainDocumentPart().addParagraphOfText("one");
                    }
                }));
        for (boolean isolated : List.of(false, true)) {
            for (var tag : List.of("<marker></marker>", "<marker></marker><query></query>",
                    "<marker></marker> <!-- separator -->", "<span><marker></marker></span>",
                    "<a href='https://example.org'><marker></marker></a>", "<img>", "<table></table>")) {
                var blocks = render(custom, "<ul><li>" + tag + " <b>two</b></li></ul>", isolated);
                assertEquals(2, blocks.size(), tag);
                assertEquals("one two", TextUtils.getText(blocks.get(1)), tag);
            }
        }
    }

    @Test
    void whitespaceAfterAnXPathHandlerUsesTheLiveListParagraph() throws Exception {
        var custom = withMarker(pkg -> {
            queryParagraphs(pkg);
            var text = RunUtils.getObjectFactory().createText();
            text.setValue("M");
            RunUtils.getCurrentRun(pkg).getContent().add(text);
        });
        for (boolean isolated : List.of(false, true)) {
            var blocks = render(custom, "<ul><li><marker></marker> <b>two</b></li></ul>", isolated);
            assertEquals(1, blocks.size());
            assertEquals("M two", TextUtils.getText(blocks.get(0)));
        }
    }

    @Test
    void savedDocumentsDeclareIgnorablePrefixesInsideAndAfterCellHandlers() throws Exception {
        var target = converter.convert("prefix");
        var root = target.getMainDocumentPart().getJaxbElement();
        root.setIgnorable("w14 abc");
        McSourceBindings.set(root, Map.of("abc", "urn:abc"));
        withMarker(pkg -> {
            var saved = assertDoesNotThrow(() -> savedDocumentRoot(pkg));
            assertEquals("urn:abc", saved.lookupNamespaceURI("abc"));
            var cell = pkg.getMainDocumentPart().getJaxbElement();
            cell.setIgnorable("w14 abc xyz");
            McSourceBindings.set(cell, Map.of("abc", "urn:abc", "xyz", "urn:xyz"));
        }).convert(MARKER_TABLE, target);
        withMarker(IsolatedHandlerTest::queryParagraphs).convert(MARKER_TABLE, target);
        var saved = savedDocumentRoot(target);
        assertTrue(saved.getAttributeNS(McSourceBindings.MCE_NS, "Ignorable").contains("xyz"));
        assertEquals("urn:abc", saved.lookupNamespaceURI("abc"));
        assertEquals("urn:xyz", saved.lookupNamespaceURI("xyz"));
        withMarker(pkg -> McSourceBindings.set(pkg.getMainDocumentPart().getJaxbElement(),
                Map.of("abc", "urn:abc", "xyz", "urn:updated"))).convert(MARKER_TABLE, target);
        assertEquals("urn:updated", savedDocumentRoot(target).lookupNamespaceURI("xyz"));
    }

    private static org.w3c.dom.Element savedDocumentRoot(WordprocessingMLPackage target) throws Exception {
        var saved = new ByteArrayOutputStream();
        target.save(saved);
        try (var zip = new ZipInputStream(new ByteArrayInputStream(saved.toByteArray()))) {
            for (var entry = zip.getNextEntry(); entry != null; entry = zip.getNextEntry()) {
                if ("word/document.xml".equals(entry.getName())) {
                    return XmlUtils.getNewDocumentBuilder().parse(zip).getDocumentElement();
                }
            }
        }
        throw new AssertionError("Missing word/document.xml");
    }

    @Test
    void pictureBackgroundPreservesDirectEditsAndCommitsCellChanges() throws Exception {
        var target = converter.convert("prefix");
        var root = target.getMainDocumentPart().getJaxbElement();
        var background = RunUtils.getObjectFactory().createCTBackground();
        root.setBackground(background);
        var vml = new org.docx4j.vml.ObjectFactory();
        var picture = vml.createBackground(vml.createCTBackground());
        picture.getValue().setFillcolor("#112233");
        withMarker(pkg -> background.getAnyAndAny().add(picture)).convert(MARKER_TABLE, target);
        assertSame(background, root.getBackground());
        withMarker(pkg -> background.setColor("445566")).convert(MARKER_TABLE, target);
        assertSame(background, root.getBackground());
        assertEquals("445566", root.getBackground().getColor());
        withMarker(pkg -> {
            var element = pkg.getMainDocumentPart().getJaxbElement().getBackground().getAnyAndAny().get(0);
            ((org.docx4j.vml.CTBackground) XmlUtils.unwrap(element)).setFillcolor("#778899");
        }).convert(MARKER_TABLE, target);
        var updated = XmlUtils.unwrap(root.getBackground().getAnyAndAny().get(0));
        assertEquals("#778899", ((org.docx4j.vml.CTBackground) updated).getFillcolor());
        withMarker(pkg -> pkg.getMainDocumentPart().getJaxbElement().getBackground().getAnyAndAny().clear())
                .convert(MARKER_TABLE, target);
        assertTrue(root.getBackground().getAnyAndAny().isEmpty());
    }

    @Test
    void cellHandlerCanChangeEachBackgroundThemeAttributeIndependently() throws Exception {
        for (boolean subclass : List.of(false, true)) {
            var target = converter.convert("prefix");
            var root = target.getMainDocumentPart().getJaxbElement();
            root.setBackground(RunUtils.getObjectFactory().createCTBackground());
            editBackground(target, subclass, bg -> bg.setThemeColor(STThemeColor.ACCENT_1));
            assertEquals(STThemeColor.ACCENT_1, root.getBackground().getThemeColor());
            editBackground(target, subclass, bg -> bg.setThemeTint("80"));
            assertEquals("80", root.getBackground().getThemeTint());
            editBackground(target, subclass, bg -> bg.setThemeShade("20"));
            assertEquals("20", root.getBackground().getThemeShade());
        }
    }

    private static void editBackground(WordprocessingMLPackage target, boolean subclass, Consumer<CTBackground> edit) {
        var handlers = Map.of("marker", handler(pkg -> {
            if (subclass) queryParagraphs(pkg);
            edit.accept(pkg.getMainDocumentPart().getJaxbElement().getBackground());
        }));
        var custom = subclass ? new HtmlToOpenXMLConverter(handlers) { } : new HtmlToOpenXMLConverter(handlers);
        custom.convert(MARKER_TABLE, target);
    }

    @Test
    void fragmentHandlersCannotCommitRootMetadataEvenInNestedCells() throws Exception {
        var target = converter.convert("prefix");
        var root = target.getMainDocumentPart().getJaxbElement();
        var background = RunUtils.getObjectFactory().createCTBackground();
        background.setColor("112233");
        root.setBackground(background);
        root.setIgnorable("abc");
        McSourceBindings.set(root, Map.of("abc", "urn:original"));
        var handlers = Map.of("marker", handler(pkg -> {
            var temporary = pkg.getMainDocumentPart().getJaxbElement();
            assertNotSame(root, temporary);
            assertEquals("abc", temporary.getIgnorable());
            assertEquals(Map.of("abc", "urn:original"), McSourceBindings.of(temporary));
            temporary.getBackground().setColor("445566");
            temporary.setIgnorable("xyz");
            McSourceBindings.set(temporary, Map.of("xyz", "urn:temporary"));
            pkg.getMainDocumentPart().addParagraphOfText("marker");
        }));
        String nested = "<table><tr><td>" + MARKER_TABLE + "</td></tr></table>";
        for (var custom : List.of(new HtmlToOpenXMLConverter(handlers), new HtmlToOpenXMLConverter(handlers) { })) {
            for (String html : List.of(MARKER_TABLE, "<marker></marker>", nested)) {
                var blocks = custom.convertFragment(html, target);
                assertTrue(TextUtils.getText(blocks.get(0)).contains("marker"));
                assertSame(root, target.getMainDocumentPart().getJaxbElement());
                assertSame(background, root.getBackground());
                assertEquals("112233", background.getColor());
                assertEquals("abc", root.getIgnorable());
                assertEquals("urn:original", McSourceBindings.of(root).get("abc"));
            }
        }
        var custom = new HtmlToOpenXMLConverter(handlers, true);
        assertThrows(IllegalArgumentException.class, () ->
                custom.convertFragment(MARKER_TABLE + "<p align='bad'>error</p>", target));
        assertSame(background, root.getBackground());
        assertEquals("abc", root.getIgnorable());
        custom.convert(MARKER_TABLE, target);
        assertEquals("445566", root.getBackground().getColor());
        assertEquals("xyz", root.getIgnorable());
    }

    @Test
    void returningFromANestedFragmentPreservesTheOuterMetadataPolicy() throws Exception {
        var target = converter.convert("prefix");
        var root = target.getMainDocumentPart().getJaxbElement();
        root.setIgnorable("w14");
        var custom = new HtmlToOpenXMLConverter(Map.of(
                "nested", handler(pkg -> converter.convertFragment("inner", pkg)),
                "marker", handler(pkg -> pkg.getMainDocumentPart().getJaxbElement().setIgnorable("w15"))));
        custom.convertFragment("<nested></nested>" + MARKER_TABLE, target);
        assertEquals("w14", root.getIgnorable());
        custom.convert(MARKER_TABLE, target);
        assertEquals("w15", root.getIgnorable());
    }

    @Test
    void builtInCellHandlersKeepRootMetadataAndIsolateFirstSectionEdits() throws Exception {
        var target = twoSections();
        var root = target.getMainDocumentPart().getJaxbElement();
        var first = RunUtils.getCurrentParagraph(target).getPPr().getSectPr();
        root.setIgnorable("w14");
        root.setBackground(RunUtils.getObjectFactory().createCTBackground());
        root.getBackground().setColor("112233");
        var custom = withMarker(pkg -> {
            queryParagraphs(pkg);
            var cell = pkg.getMainDocumentPart().getJaxbElement();
            assertEquals("w14", cell.getIgnorable());
            assertEquals("112233", cell.getBackground().getColor());
            assertEquals(BigInteger.valueOf(4000), cell.getBody().getSectPr().getPgSz().getW());
            width(cell.getBody().getSectPr(), 7777);
            cell.setIgnorable("w14 w15");
            cell.getBackground().setColor("445566");
        });
        custom.convert(MARKER_TABLE, target);
        assertEquals("w14 w15", root.getIgnorable());
        assertEquals("445566", root.getBackground().getColor());
        assertSame(root, root.getBackground().getParent());
        assertEquals(BigInteger.valueOf(4000), first.getPgSz().getW());
        assertEquals(BigInteger.valueOf(14000), root.getBody().getSectPr().getPgSz().getW());
    }

    @Test
    void builtInCellHandlerCanRemoveBackgroundAndIgnorable() throws Exception {
        var target = converter.convert("prefix");
        var root = target.getMainDocumentPart().getJaxbElement();
        root.setIgnorable("w14");
        root.setBackground(RunUtils.getObjectFactory().createCTBackground());
        withMarker(pkg -> {
            var cell = pkg.getMainDocumentPart().getJaxbElement();
            cell.setIgnorable(null);
            cell.setBackground(null);
        }).convert(MARKER_TABLE, target);
        assertNull(root.getIgnorable());
        assertNull(root.getBackground());
    }

    @Test
    void unchangedCellMetadataKeepsTheOriginalBackgroundAndDirectRootEdits() throws Exception {
        var target = converter.convert("prefix");
        var root = target.getMainDocumentPart().getJaxbElement();
        var background = RunUtils.getObjectFactory().createCTBackground();
        background.setColor("112233");
        withMarker(pkg -> {
            root.setIgnorable("w14");
            root.setBackground(background);
        }).convert(MARKER_TABLE, target);
        assertEquals("w14", root.getIgnorable());
        assertSame(background, root.getBackground());
        withMarker(pkg -> background.setColor("445566")).convert(MARKER_TABLE, target);
        assertSame(background, root.getBackground());
        assertEquals("445566", root.getBackground().getColor());
    }

    @Test
    void failedCellHandlerDoesNotCommitBackgroundOrIgnorableChanges() throws Exception {
        var target = converter.convert("prefix");
        var root = target.getMainDocumentPart().getJaxbElement();
        root.setBackground(RunUtils.getObjectFactory().createCTBackground());
        root.getBackground().setColor("112233");
        var failure = new IllegalArgumentException("failed");
        var custom = withMarker(pkg -> {
            var cell = pkg.getMainDocumentPart().getJaxbElement();
            cell.getBackground().setColor("445566");
            cell.setIgnorable("w14");
            throw failure;
        });
        assertSame(failure, assertThrows(IllegalArgumentException.class, () ->
                custom.convert("<table><tr><td><marker></marker></td></tr></table>", target)));
        assertNull(root.getIgnorable());
        assertEquals("112233", root.getBackground().getColor());
    }

    @Test
    void sectionChangesAndOutputParentDoNotEscapeTheHandler() throws Exception {
        var target = converter.convert("original");
        var original = target.getMainDocumentPart().getJaxbElement().getBody();
        var width = original.getSectPr().getPgSz().getW();
        var custom = withMarker(pkg -> {
            var body = pkg.getMainDocumentPart().getJaxbElement().getBody();
            assertEquals(width, body.getSectPr().getPgSz().getW());
            body.getSectPr().getPgSz().setW(BigInteger.ONE);
            pkg.getMainDocumentPart().addParagraphOfText("marker");
        });
        var blocks = custom.renderBlocks("<marker></marker><marker></marker>", target);
        assertEquals(2, blocks.size());
        assertEquals(width, original.getSectPr().getPgSz().getW());
        var detached = assertInstanceOf(Body.class, ((P) blocks.get(0)).getParent());
        assertNull(detached.getParent());
        assertSame(original, target.getMainDocumentPart().getJaxbElement().getBody());
    }

    @Test
    void handlerCanReplaceTheBodyOrDocumentAndContinueWriting() throws Exception {
        for (boolean replaceRoot : List.of(false, true)) {
            var target = converter.convert("original");
            var original = target.getMainDocumentPart().getJaxbElement();
            var custom = withMarker(pkg -> {
                var main = pkg.getMainDocumentPart();
                if (replaceRoot) main.setJaxbElement(RunUtils.getObjectFactory().createDocument());
                main.getJaxbElement().setBody(RunUtils.getObjectFactory().createBody());
                var replacement = main.addParagraphOfText("replacement");
                assertSame(replacement, RunUtils.getCurrentParagraph(pkg));
            });
            var blocks = custom.renderBlocks("before<marker></marker>after", target);
            assertEquals(1, blocks.size());
            assertEquals("replacementafter", TextUtils.getText(blocks.get(0)));
            assertSame(original, target.getMainDocumentPart().getJaxbElement());
            assertEquals("original", TextUtils.getText(original));
        }
    }

    @Test
    void xpathSeesOnlyIsolatedBlocksAndKeepsSubsequentWritesWithOrWithoutAnExistingBinder() throws Exception {
        for (boolean existingBinder : List.of(false, true)) {
            var target = converter.convert("original");
            var main = target.getMainDocumentPart();
            if (existingBinder) main.getJAXBNodesViaXPath("//w:p", false);
            var original = main.getJaxbElement();
            var custom = withMarker(pkg -> {
                var paragraphs = assertDoesNotThrow(() -> main.getJAXBNodesViaXPath("//w:p", false));
                assertEquals(1, paragraphs.size());
                assertEquals("before", TextUtils.getText(paragraphs.get(0)));
                main.addParagraphOfText("marker");
            });
            var blocks = custom.renderBlocks("before<marker></marker>after", target);
            assertEquals(2, blocks.size());
            assertEquals("markerafter", TextUtils.getText(blocks.get(1)));
            assertSame(original, main.getJaxbElement());
            assertEquals("original", TextUtils.getText(main.getJAXBNodesViaXPath("//w:p", false).get(0)));
        }
    }

    @Test
    void customHandlerCanWriteToAnUninitializedMainPart() throws Exception {
        var target = new WordprocessingMLPackage();
        target.addTargetPart(new MainDocumentPart());
        var custom = withMarker(pkg -> pkg.getMainDocumentPart().addParagraphOfText("marker"));
        var blocks = custom.renderBlocks("<marker></marker>", target);
        assertEquals(1, blocks.size());
        assertEquals("marker", TextUtils.getText(blocks.get(0)));
        assertTrue(target.getMainDocumentPart().getContent().isEmpty());
    }

    @Test
    void missingMainPartDoesNotMaskHandlerValidation() {
        var failure = new IllegalArgumentException("invalid marker");
        var custom = withMarker(pkg -> { throw failure; });
        assertSame(failure, assertThrows(IllegalArgumentException.class,
                () -> custom.renderBlocks("<marker></marker>", new WordprocessingMLPackage())));
    }

    @Test
    void appendingWithANoOpHandlerStillRequiresAMainPart() {
        var custom = withMarker(pkg -> {});
        assertThrows(NullPointerException.class,
                () -> custom.convert("<marker></marker>", new WordprocessingMLPackage()));
    }

    @Test
    void addingAMissingMainPartDuringIsolatedRenderingIsRejected() throws Exception {
        var target = new WordprocessingMLPackage();
        var replacement = new MainDocumentPart();
        var custom = withMarker(pkg -> assertDoesNotThrow(() -> pkg.addTargetPart(replacement)));
        var error = assertThrows(IllegalStateException.class,
                () -> custom.renderBlocks("<marker></marker>", target));
        assertTrue(error.getMessage().contains("Discard the package"));
    }

    @Test
    void clearingTheRootCannotReloadStoredContentIntoTheFragment() throws Exception {
        var saved = new ByteArrayOutputStream();
        converter.convert("original").save(saved);
        var target = WordprocessingMLPackage.load(new ByteArrayInputStream(saved.toByteArray()));
        var main = target.getMainDocumentPart();
        var original = main.getJaxbElement();
        var custom = withMarker(pkg -> main.setJaxbElement((org.docx4j.wml.Document) null));
        assertThrows(IllegalStateException.class, () -> custom.renderBlocks("<marker></marker>", target));
        assertSame(original, main.getJaxbElement());
        assertEquals("original", TextUtils.getText(original));
    }

    @Test
    void changingPackageUserDataCannotRedirectLaterText() throws Exception {
        var target = converter.convert("prefix");
        var custom = withMarker(pkg -> {
            pkg.setUserData(RunUtils.class.getName(), null);
            pkg.setUserData(RunUtils.class.getName() + ".output", null);
        });
        var blocks = custom.renderBlocks("before<marker></marker>after", target);
        assertEquals("beforeafter", TextUtils.getText(blocks.get(0)));
        assertEquals("prefix", TextUtils.getText(RunUtils.getCurrentParagraph(target)));
    }
}
