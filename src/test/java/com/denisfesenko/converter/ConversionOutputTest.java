package com.denisfesenko.converter;

import com.denisfesenko.core.TagHandler;
import com.denisfesenko.handler.TableHandler;
import com.denisfesenko.util.RunUtils;
import org.docx4j.TextUtils;
import org.docx4j.XmlUtils;
import org.docx4j.dml.wordprocessingDrawing.Inline;
import org.docx4j.model.structure.PageDimensions;
import org.docx4j.openpackaging.packages.WordprocessingMLPackage;
import org.docx4j.openpackaging.parts.WordprocessingML.BinaryPartAbstractImage;
import org.docx4j.openpackaging.parts.WordprocessingML.MainDocumentPart;
import org.docx4j.openpackaging.parts.relationships.Namespaces;
import org.docx4j.wml.Br;
import org.docx4j.wml.Drawing;
import org.docx4j.wml.P;
import org.docx4j.wml.Pict;
import org.docx4j.wml.R;
import org.docx4j.wml.STBrType;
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
import java.util.AbstractList;
import java.util.Base64;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.*;

class ConversionOutputTest {
    private final HtmlToOpenXMLConverter converter = new HtmlToOpenXMLConverter();

    @Test
    void emptyAppendDoesNotRequireAPackage() {
        assertNull(converter.convert("", null));
    }

    @Test
    void fragmentsRequireBothArgumentsEvenForEmptyHtml() throws Exception {
        var target = converter.convert("original");
        var original = RunUtils.getCurrentParagraph(target);
        assertThrows(NullPointerException.class, () -> converter.convertFragment(null, target));
        assertThrows(NullPointerException.class, () -> converter.convertFragment("", null));
        var empty = converter.convertFragment("", target);
        assertTrue(empty.isEmpty());
        empty.add(RunUtils.getObjectFactory().createP());
        assertTrue(converter.convertFragment("", target).isEmpty());
        for (String whitespace : List.of(" ", "\n")) {
            var blocks = converter.convertFragment(whitespace, target);
            assertEquals(1, blocks.size());
            assertEquals(" ", TextUtils.getText(assertInstanceOf(P.class, blocks.get(0))));
        }
        assertTrue(converter.convertFragment("<!-- comment -->", target).isEmpty());
        assertEquals(List.of(original), target.getMainDocumentPart().getContent());
    }

    @Test
    void fragmentsRequireAMainDocumentPartBeforeRendering() {
        var target = new WordprocessingMLPackage();
        for (String html : List.of("", "plain text", "<ol><li>item</li></ol>")) {
            var error = assertThrows(IllegalArgumentException.class, () -> converter.convertFragment(html, target));
            assertTrue(error.getMessage().contains("main document part"));
        }
    }

    @Test
    void runUtilsAndTableHandlerUseTheSameScopedOutputAndRestoreThePreviousParagraph() throws Exception {
        var target = converter.convert("prefix");
        var original = RunUtils.getCurrentParagraph(target);
        try (var output = ConversionOutput.isolated(target)) {
            assertSame(output, target.getUserData(RunUtils.class.getName() + ".output"));
            var current = RunUtils.getCurrentParagraph(target);
            assertNotSame(original, current);
            assertSame(current, output.lastParagraph());
            var node = Jsoup.parse("<table><tr><td>cell</td></tr></table>").selectFirst("table");
            new TableHandler().addConverter(converter).handleTag(node, target);
            assertEquals("cell", TextUtils.getText(assertInstanceOf(Tbl.class, output.getContent().get(1))));
        }
        assertSame(original, RunUtils.getCurrentParagraph(target));
    }

    @Test
    void isolatedBlocksCanBeEmptyOrEndWithATable() throws Exception {
        var target = converter.convert("prefix");
        assertTrue(converter.renderBlocks("", target).isEmpty());
        var blocks = converter.renderBlocks("<table><tr><td>cell</td></tr></table>", target);
        assertEquals(1, blocks.size());
        assertInstanceOf(Tbl.class, blocks.get(0));
        assertEquals("prefix", TextUtils.getText(target.getMainDocumentPart().getJaxbElement()));
    }

    @Test
    void lineBreakRuleAndPageBreakStayInTheIsolatedRun() throws Exception {
        var target = converter.convert("prefix");
        var original = target.getMainDocumentPart().getJaxbElement();
        var xml = XmlUtils.marshaltoString(original);
        var blocks = converter.renderBlocks("<br><hr><pb></pb>", target);
        assertEquals(1, blocks.size());
        var run = (R) ((P) blocks.get(0)).getContent().get(0);
        assertInstanceOf(Br.class, run.getContent().get(0));
        assertInstanceOf(Pict.class, run.getContent().get(1));
        assertEquals(STBrType.PAGE, ((Br) run.getContent().get(2)).getType());
        assertEquals(xml, XmlUtils.marshaltoString(original));
    }

    @Test
    void independentBlocksShareOnlyTheDestinationResources() throws Exception {
        // Start without styles or numbering so the test also covers part creation.
        var target = new WordprocessingMLPackage();
        var main = new MainDocumentPart() {
            boolean rendering;

            @Override
            public List<Object> getContent() {
                assertFalse(rendering, "Built-in paragraph handlers must not use the main body as scratch space");
                return super.getContent();
            }
        };
        target.addTargetPart(main);
        var original = main.addParagraphOfText("original");
        var originalXml = XmlUtils.marshaltoString(original);

        main.rendering = true;
        var first = converter.convertFragment(fragment("first"), target);
        main.rendering = false;
        assertEquals(List.of(original), main.getContent());
        assertEquals(originalXml, XmlUtils.marshaltoString(original));
        var second = converter.convertFragment(fragment("second"), target);
        assertNotEquals(assertFragment(first, "first", main), assertFragment(second, "second", main));
        first.clear();
        assertEquals(3, second.size());
        assertEquals(List.of(original), main.getContent());
        assertEquals(originalXml, XmlUtils.marshaltoString(original));
        assertSame(original, RunUtils.getCurrentParagraph(target));

        assertSame(target, converter.convert("-continued<p>next</p>", target));
        assertEquals(2, main.getContent().size());
        assertEquals("original-continued", TextUtils.getText(original));
        assertEquals("next", TextUtils.getText(main.getContent().get(1)));
    }

    private static String fragment(String name) {
        return name + headingAndNumberedLink(name);
    }

    private static String headingAndNumberedLink(String name) {
        return "<h2>Heading</h2><ol><li><p><a href='https://example.org/" + name
                + "'><b>link</b> " + name + "</a></p></li></ol>";
    }

    private static BigInteger assertFragment(List<Object> blocks, String name, MainDocumentPart main) {
        assertEquals(3, blocks.size());
        assertEquals(name, TextUtils.getText(blocks.get(0)));
        var heading = assertInstanceOf(P.class, blocks.get(1));
        assertEquals("Heading", TextUtils.getText(heading));
        var styles = main.getStyleDefinitionsPart();
        var headingId = heading.getPPr().getPStyle().getVal();
        assertEquals("Heading2", headingId);
        assertEquals("paragraph", styles.getStyleById(headingId).getType());

        var item = assertInstanceOf(P.class, blocks.get(2));
        var id = item.getPPr().getNumPr().getNumId().getVal();
        var numbering = main.getNumberingDefinitionsPart().getJaxbElement();
        var instance = numbering.getNum().stream().filter(num -> id.equals(num.getNumId())).findFirst().orElseThrow();
        assertTrue(numbering.getAbstractNum().stream()
                .anyMatch(def -> instance.getAbstractNumId().getVal().equals(def.getAbstractNumId())));

        var link = assertInstanceOf(P.Hyperlink.class, XmlUtils.unwrap(item.getContent().get(0)));
        assertEquals("link " + name, TextUtils.getText(link));
        var relationship = main.getRelationshipsPart().getRelationshipByID(link.getId());
        assertEquals(Namespaces.HYPERLINK, relationship.getType());
        assertEquals("External", relationship.getTargetMode());
        assertEquals("https://example.org/" + name, relationship.getTarget());
        var properties = ((R) XmlUtils.unwrap(link.getContent().get(0))).getRPr();
        assertTrue(properties.getB().isVal());
        assertEquals("Hyperlink", properties.getRStyle().getVal());
        assertEquals("character", styles.getStyleById(properties.getRStyle().getVal()).getType());
        return id;
    }

    @Test
    void builtInTablesOnlyAppendTheFinishedTableToTheBody() throws Exception {
        var target = new WordprocessingMLPackage();
        var main = new MainDocumentPart() {
            boolean rendering;

            @Override
            public List<Object> getContent() {
                var body = super.getContent();
                if (!rendering) return body;
                // Allow appending, but fail on copying, clearing or converting cells in the body.
                return new AbstractList<>() {
                    public int size() { return body.size(); }
                    public Object get(int index) { return fail("Read the document prefix"); }
                    public boolean add(Object block) { return body.add(assertInstanceOf(Tbl.class, block)); }
                };
            }
        };
        target.addTargetPart(main);
        var prefix = main.addParagraphOfText("original");
        main.getJaxbElement().getBody().setSectPr(RunUtils.getObjectFactory().createSectPr());
        target.getDocumentModel(); // docx4j can scan the body once to determine page dimensions.
        String html = "<table><tr><td></td><td><p>before</p><table><tr><td>nested</td></tr></table></td></tr></table>";
        main.rendering = true;
        converter.convert(html, target);
        var separate = converter.renderBlocks(html, target);
        main.rendering = false;

        assertEquals(2, main.getContent().size());
        assertSame(prefix, main.getContent().get(0));
        assertEquals(1, separate.size());
        for (var block : List.of(main.getContent().get(1), separate.get(0))) {
            var row = (Tr) ((Tbl) block).getContent().get(0);
            var empty = (Tc) row.getContent().get(0);
            assertEquals(1, empty.getContent().size());
            assertTrue(assertInstanceOf(P.class, empty.getContent().get(0)).getContent().isEmpty());
            var cell = (Tc) row.getContent().get(1);
            assertEquals(3, cell.getContent().size());
            assertEquals("before", TextUtils.getText(cell.getContent().get(0)));
            assertEquals("nested", TextUtils.getText(assertInstanceOf(Tbl.class, cell.getContent().get(1))));
            assertTrue(assertInstanceOf(P.class, cell.getContent().get(2)).getContent().isEmpty());
        }
    }

    private static byte[] smallPng() throws Exception {
        var bytes = new ByteArrayOutputStream();
        ImageIO.write(new BufferedImage(2, 2, BufferedImage.TYPE_INT_RGB), "png", bytes);
        return bytes.toByteArray();
    }

    @Test
    void tablesAndImagesUseDefaultDimensionsWithoutAddingSections() throws Exception {
        for (var renderer : List.of(converter, new HtmlToOpenXMLConverter() { })) {
            var document = converter.convert("<p>original</p>");
            document.getMainDocumentPart().getJaxbElement().getBody().setSectPr(null);
            for (var target : List.of(document, roundTrip(document))) {
                var png = smallPng();
                var blocks = checkLayout(renderer, target, png, new PageDimensions().getWritableWidthTwips());
                target.getMainDocumentPart().getContent().addAll(blocks);
                var reopened = roundTrip(target);
                var root = reopened.getMainDocumentPart().getJaxbElement();
                assertNull(root.getBody().getSectPr());
                assertEquals("originalcell", TextUtils.getText(root));
                assertImage(reopened, root.getBody().getContent().get(2), png);
            }
        }
    }

    @Test
    void missingPageWidthUsesDefaultPaperWithTheOriginalMargins() throws Exception {
        for (var renderer : List.of(converter, new HtmlToOpenXMLConverter() { })) {
            var target = converter.convert("original");
            var section = target.getMainDocumentPart().getJaxbElement().getBody().getSectPr();
            section.getPgSz().setW(null);
            section.getPgMar().setLeft(BigInteger.valueOf(321));
            int width = new PageDimensions(null, section.getPgMar()).getWritableWidthTwips();
            var png = smallPng();
            checkLayout(renderer, target, png, width);
            assertNull(section.getPgSz().getW());

            section.getPgSz().setW(BigInteger.valueOf(6000));
            checkLayout(renderer, target, png, new PageDimensions(section).getWritableWidthTwips());
        }
    }

    @Test
    void newlyAddedBodySectionTakesPrecedenceOverCachedEmptySections() throws Exception {
        var target = converter.convert("original");
        var body = target.getMainDocumentPart().getJaxbElement().getBody();
        var section = body.getSectPr();
        body.setSectPr(null);
        var png = smallPng();
        checkLayout(converter, target, png, new PageDimensions().getWritableWidthTwips());
        assertTrue(target.getDocumentModel().getSections().isEmpty());
        section.getPgSz().setW(BigInteger.valueOf(6000));
        section.getPgMar().setLeft(BigInteger.ZERO);
        section.getPgMar().setRight(BigInteger.ZERO);
        body.setSectPr(section);
        checkLayout(converter, target, png, 6000);
    }

    @Test
    void refreshPicksUpAParagraphSectionAfterCachingAnEmptySectionList() throws Exception {
        var target = converter.convert("original");
        var body = target.getMainDocumentPart().getJaxbElement().getBody();
        var section = body.getSectPr();
        body.setSectPr(null);
        var model = target.getDocumentModel();
        assertTrue(model.getSections().isEmpty());

        section.getPgSz().setW(BigInteger.valueOf(6000));
        section.getPgMar().setLeft(BigInteger.ZERO);
        section.getPgMar().setRight(BigInteger.ZERO);
        var properties = RunUtils.getObjectFactory().createPPr();
        properties.setSectPr(section);
        RunUtils.getCurrentParagraph(target).setPPr(properties);
        model.refresh();
        checkLayout(converter, target, smallPng(), 6000);
    }

    private static String tableAndImage(byte[] png) {
        return "<table><tr><td>cell</td></tr></table><img width='5000' src='data:image/png;base64,"
                + Base64.getEncoder().encodeToString(png) + "'>";
    }

    private static List<Object> checkLayout(HtmlToOpenXMLConverter renderer, WordprocessingMLPackage target,
                                            byte[] png, int width) {
        var main = target.getMainDocumentPart();
        var original = main.getContent().get(0);
        var xml = XmlUtils.marshaltoString(main.getJaxbElement());
        var blocks = renderer.convertFragment(tableAndImage(png), target);
        assertEquals(List.of(original), main.getContent());
        assertEquals(xml, XmlUtils.marshaltoString(main.getJaxbElement()));
        assertEquals(2, blocks.size());
        var table = assertInstanceOf(Tbl.class, blocks.get(0));
        assertEquals(BigInteger.valueOf(width), table.getTblGrid().getGridCol().get(0).getW());
        var run = (R) ((P) blocks.get(1)).getContent().get(0);
        var drawing = (Drawing) run.getContent().get(0);
        assertEquals(width * 635L, ((Inline) drawing.getAnchorOrInline().get(0)).getExtent().getCx());
        return blocks;
    }

    @Test
    void layoutWorksWithAnUninitializedMainPart() throws Exception {
        for (boolean hasRoot : List.of(true, false)) {
            checkUninitializedMainPart(hasRoot);
        }
    }

    private void checkUninitializedMainPart(boolean hasRoot) throws Exception {
        String image = "<img src='data:image/png;base64," + Base64.getEncoder().encodeToString(smallPng()) + "'>";
        for (String html : List.of("<table><tr><td>cell</td></tr></table>", image)) {
            for (boolean fragment : List.of(true, false)) {
                var target = new WordprocessingMLPackage();
                var main = new MainDocumentPart();
                target.addTargetPart(main);
                if (hasRoot) main.setJaxbElement(RunUtils.getObjectFactory().createDocument());
                if (fragment) {
                    assertEquals(1, converter.convertFragment(html, target).size());
                    assertTrue(main.getContent().isEmpty());
                } else {
                    converter.convert(html, target);
                    assertEquals(1, main.getContent().size());
                }
                assertNull(main.getJaxbElement().getBody().getSectPr());
            }
        }
    }

    @Test
    void insertedFragmentKeepsOrderAndResourcesAfterReopening() throws Exception {
        var target = converter.convert("<ol><li>before</li></ol><p><b>after</b></p>");
        var main = target.getMainDocumentPart();
        var body = main.getJaxbElement().getBody();
        var before = main.getContent().get(0);
        var after = RunUtils.getCurrentParagraph(target);
        var originalXml = XmlUtils.marshaltoString(body);
        var png = new ByteArrayOutputStream();
        ImageIO.write(new BufferedImage(2, 2, BufferedImage.TYPE_INT_RGB), "png", png);
        String image = "<img src='data:image/png;base64," + Base64.getEncoder().encodeToString(png.toByteArray()) + "'>";
        var blocks = converter.convertFragment(fragment("middle")
                + "<table><tr><td><p>outer</p><table><tr><td>" + image + "</td></tr></table></td></tr></table>", target);

        assertSame(body, main.getJaxbElement().getBody());
        assertEquals(List.of(before, after), main.getContent());
        assertSame(after, RunUtils.getCurrentParagraph(target));
        assertEquals(originalXml, XmlUtils.marshaltoString(body));
        main.getContent().addAll(1, blocks);
        blocks.clear();

        var reopened = roundTrip(target);
        var part = reopened.getMainDocumentPart();
        var content = part.getContent();
        assertEquals(6, content.size());
        assertEquals("beforemiddleHeadinglink middleouterafter", TextUtils.getText(part.getJaxbElement()));
        var prefix = assertInstanceOf(P.class, content.get(0));
        assertEquals("before", TextUtils.getText(prefix));
        assertNotEquals(prefix.getPPr().getNumPr().getNumId().getVal(),
                assertFragment(content.subList(1, 4), "middle", part));
        var outer = onlyCell(content.get(4));
        assertEquals(3, outer.size());
        assertEquals("outer", TextUtils.getText(outer.get(0)));
        var inner = onlyCell(outer.get(1));
        assertEquals(1, inner.size());
        assertImage(reopened, inner.get(0), png.toByteArray());
        assertTrue(assertInstanceOf(P.class, outer.get(2)).getContent().isEmpty());
        assertEquals("after", TextUtils.getText(assertInstanceOf(P.class, content.get(5))));
    }

    private static List<Object> onlyCell(Object block) {
        var table = assertInstanceOf(Tbl.class, XmlUtils.unwrap(block));
        assertEquals(1, table.getContent().size());
        var row = assertInstanceOf(Tr.class, XmlUtils.unwrap(table.getContent().get(0)));
        assertEquals(1, row.getContent().size());
        return assertInstanceOf(Tc.class, XmlUtils.unwrap(row.getContent().get(0))).getContent();
    }

    @Test
    void cellResourcesResolveInTheSavedDocument() throws Exception {
        var target = converter.convert("<ol><li>prefix</li></ol>");
        var png = new ByteArrayOutputStream();
        ImageIO.write(new BufferedImage(2, 2, BufferedImage.TYPE_INT_RGB), "png", png);
        String image = "<img src='data:image/png;base64," + Base64.getEncoder().encodeToString(png.toByteArray()) + "'>";
        converter.convert("<table><tr><td><p>cell</p>" + headingAndNumberedLink("cell")
                + "</td><td>" + image + "</td></tr></table>", target);

        var reopened = roundTrip(target);
        var main = reopened.getMainDocumentPart();
        assertEquals(2, main.getContent().size());
        var prefix = (P) main.getContent().get(0);
        var table = (Tbl) XmlUtils.unwrap(main.getContent().get(1));
        var row = (Tr) XmlUtils.unwrap(table.getContent().get(0));
        var first = (Tc) XmlUtils.unwrap(row.getContent().get(0));
        assertNotEquals(prefix.getPPr().getNumPr().getNumId().getVal(), assertFragment(first.getContent(), "cell", main));
        var second = (Tc) XmlUtils.unwrap(row.getContent().get(1));
        assertImage(reopened, second.getContent().get(0), png.toByteArray());
    }

    private static WordprocessingMLPackage roundTrip(WordprocessingMLPackage target) throws Exception {
        var saved = new ByteArrayOutputStream();
        target.save(saved);
        return WordprocessingMLPackage.load(new ByteArrayInputStream(saved.toByteArray()));
    }

    private static void assertImage(WordprocessingMLPackage reopened, Object block, byte[] expected) {
        var run = (R) ((P) block).getContent().get(0);
        var drawing = (Drawing) XmlUtils.unwrap(run.getContent().get(0));
        var inline = (Inline) drawing.getAnchorOrInline().get(0);
        var id = inline.getGraphic().getGraphicData().getPic().getBlipFill().getBlip().getEmbed();
        var relationship = reopened.getMainDocumentPart().getRelationshipsPart().getRelationshipByID(id);
        assertEquals(Namespaces.IMAGE, relationship.getType());
        assertArrayEquals(expected, BinaryPartAbstractImage.getImage(reopened, inline.getGraphic()));
    }

    @Test
    void imageAndFinishedTableUseTheEnclosingOutputAcrossCellConversion() throws Exception {
        var target = converter.convert("prefix");
        var bytes = new ByteArrayOutputStream();
        ImageIO.write(new BufferedImage(2, 2, BufferedImage.TYPE_INT_RGB), "png", bytes);
        String image = "<img src='data:image/png;base64," + Base64.getEncoder().encodeToString(bytes.toByteArray()) + "'>";
        var blocks = converter.renderBlocks(image + "<table><tr><td>cell</td></tr></table>after", target);

        assertEquals(3, blocks.size());
        var run = (R) ((P) blocks.get(0)).getContent().get(0);
        var drawing = (Drawing) run.getContent().get(0);
        var inline = (Inline) drawing.getAnchorOrInline().get(0);
        assertArrayEquals(bytes.toByteArray(), BinaryPartAbstractImage.getImage(target, inline.getGraphic()));
        assertEquals("cell", TextUtils.getText(assertInstanceOf(Tbl.class, blocks.get(1))));
        assertEquals("after", TextUtils.getText(blocks.get(2)));
        assertEquals(1, target.getMainDocumentPart().getContent().size());
        assertEquals("prefix", TextUtils.getText(RunUtils.getCurrentParagraph(target)));
    }

    @Test
    void legacyWritesAndNestedCallsReturnToTheOuterParagraphAndRun() throws Exception {
        var target = converter.convert("prefix");
        var main = target.getMainDocumentPart();
        var body = main.getJaxbElement().getBody();
        var originalRun = RunUtils.getCurrentRun(target);
        class Marker implements TagHandler {
            final HtmlToOpenXMLConverter active = new HtmlToOpenXMLConverter(Map.of("marker", this));

            public boolean isRepeatable() { return false; }

            public void handleTag(Node node, WordprocessingMLPackage document) {
                assertSame(target, document);
                assertEquals("before", TextUtils.getText(main.getContent().get(0)));
                var direct = main.addParagraphOfText("direct");
                assertSame(direct, RunUtils.getCurrentParagraph(document));
                active.convert("-nested", document);
                var outerRun = RunUtils.getCurrentRun(document);
                var nested = active.convertFragment("<i>separate</i>", document);
                assertEquals("separate", TextUtils.getText(nested.get(0)));
                assertSame(outerRun, RunUtils.getCurrentRun(document));
                assertSame(direct, main.getContent().get(1));
            }
        }
        var blocks = new Marker().active.convertFragment("before<marker></marker>after", target);

        assertEquals(2, blocks.size());
        assertEquals("before", TextUtils.getText(blocks.get(0)));
        assertEquals("direct-nestedafter", TextUtils.getText(blocks.get(1)));
        assertSame(body, main.getJaxbElement().getBody());
        assertSame(originalRun, RunUtils.getCurrentRun(target));
        assertEquals("prefix", TextUtils.getText(body));
    }

    @Test
    void throwingRepeatableHandlerRestoresBothNestedAndTopLevelOutputs() throws Exception {
        var target = converter.convert("prefix");
        var main = target.getMainDocumentPart();
        var original = main.getJaxbElement().getBody();
        var metadata = new Object();
        target.setUserData(RunUtils.class.getName() + ".output", metadata);
        var failure = new IllegalStateException("handler failure");
        TagHandler failing = new TagHandler() {
            public boolean isRepeatable() { return true; }

            public void handleTag(Node node, WordprocessingMLPackage document) {
                var blocks = document.getMainDocumentPart().getContent();
                assertSame(RunUtils.getCurrentParagraph(document), blocks.get(0));
                blocks.clear();
                document.getMainDocumentPart().addParagraphOfText("discard");
                document.getMainDocumentPart().setJaxbElement(RunUtils.getObjectFactory().createDocument());
                throw failure;
            }
        };
        var custom = new HtmlToOpenXMLConverter(Map.of("fail", failing));
        String html = "<b>partial<fail>bad</fail></b>";
        TagHandler reentrant = new TagHandler() {
            public boolean isRepeatable() { return true; }

            public void handleTag(Node node, WordprocessingMLPackage document) {
                var body = main.getJaxbElement().getBody();
                var run = RunUtils.getCurrentRun(document);
                assertSame(failure, assertThrows(IllegalStateException.class, () -> custom.convertFragment(html, document)));
                assertSame(body, main.getJaxbElement().getBody());
                assertSame(run, RunUtils.getCurrentRun(document));
                RunUtils.getCurrentRPr(document).setCaps(RunUtils.createBooleanDefaultTrue());
            }
        };

        assertSame(failure, assertThrows(IllegalStateException.class, () -> custom.convertFragment(html, target)));
        assertSame(original, main.getJaxbElement().getBody());
        assertSame(metadata, target.getUserData(RunUtils.class.getName() + ".output"));
        assertSame(original.getContent().get(0), RunUtils.getCurrentParagraph(target));
        var outer = new HtmlToOpenXMLConverter(Map.of("outer", reentrant));
        var blocks = outer.renderBlocks("<outer>before</outer>after", target);
        var paragraph = (P) blocks.get(0);
        assertEquals("beforeafter", TextUtils.getText(paragraph));
        assertTrue(((R) paragraph.getContent().get(0)).getRPr().getCaps().isVal());
        assertNull(((R) paragraph.getContent().get(1)).getRPr());
        assertSame(original, main.getJaxbElement().getBody());
        custom.convert("-again", target);
        assertEquals("prefix-again", TextUtils.getText(original));
        assertSame(metadata, target.getUserData(RunUtils.class.getName() + ".output"));
    }

    @Test
    void sharedConverterKeepsOverlappingConversionsOnSeparatePackagesIndependent() throws Exception {
        var barrier = new CyclicBarrier(2);
        TagHandler synchronize = new TagHandler() {
            public boolean isRepeatable() { return true; }

            public void handleTag(Node node, WordprocessingMLPackage document) {
                var run = RunUtils.getCurrentRun(document);
                try {
                    barrier.await(10, TimeUnit.SECONDS);
                } catch (Exception e) {
                    throw new AssertionError(e);
                }
                assertSame(run, RunUtils.getCurrentRun(document));
            }
        };
        var shared = new HtmlToOpenXMLConverter(Map.of("sync", synchronize));
        var one = converter.convert("one");
        var two = converter.convert("two");
        var pool = Executors.newFixedThreadPool(2);
        try {
            var first = pool.submit(() -> shared.renderBlocks("<sync>" + fragment("first") + "</sync>", one));
            var second = pool.submit(() -> shared.renderBlocks("<sync>" + fragment("second") + "</sync>", two));
            assertFragment(first.get(20, TimeUnit.SECONDS), "first", one.getMainDocumentPart());
            assertFragment(second.get(20, TimeUnit.SECONDS), "second", two.getMainDocumentPart());
            assertEquals("one", TextUtils.getText(RunUtils.getCurrentParagraph(one)));
            assertEquals("two", TextUtils.getText(RunUtils.getCurrentParagraph(two)));
        } finally {
            pool.shutdownNow();
        }
    }
}
