package com.denisfesenko.converter;

import com.denisfesenko.core.TagHandler;
import com.denisfesenko.handler.ImageHandler;
import com.denisfesenko.handler.PlainTextHandler;
import com.denisfesenko.handler.TableHandler;
import com.denisfesenko.util.RunUtils;
import org.docx4j.TextUtils;
import org.docx4j.XmlUtils;
import org.docx4j.dml.wordprocessingDrawing.Inline;
import org.docx4j.openpackaging.packages.WordprocessingMLPackage;
import org.docx4j.openpackaging.parts.WordprocessingML.MainDocumentPart;
import org.docx4j.openpackaging.parts.relationships.Namespaces;
import org.docx4j.wml.Body;
import org.docx4j.wml.Drawing;
import org.docx4j.wml.P;
import org.docx4j.wml.R;
import org.docx4j.wml.SectPr;
import org.docx4j.wml.Tbl;
import org.jsoup.nodes.Node;
import org.junit.jupiter.api.Test;

import javax.imageio.ImageIO;
import java.awt.image.BufferedImage;
import java.io.ByteArrayOutputStream;
import java.math.BigInteger;
import java.util.Base64;
import java.util.List;
import java.util.Map;
import java.util.function.Consumer;

import static org.junit.jupiter.api.Assertions.*;

class IsolatedHandlerTest {
    private final HtmlToOpenXMLConverter converter = new HtmlToOpenXMLConverter();

    private static HtmlToOpenXMLConverter withMarker(Consumer<WordprocessingMLPackage> action) {
        return new HtmlToOpenXMLConverter(Map.of("marker", new TagHandler() {
            public boolean isRepeatable() { return false; }
            public void handleTag(Node node, WordprocessingMLPackage target) { action.accept(target); }
        }));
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

    @Test
    void configuredImageUsesFirstSectionAndLeavesLiveDimensionsForLaterAppends() throws Exception {
        var target = twoSections();
        var first = RunUtils.getCurrentParagraph(target).getPPr().getSectPr();
        var bytes = new ByteArrayOutputStream();
        ImageIO.write(new BufferedImage(2, 2, BufferedImage.TYPE_INT_RGB), "png", bytes);
        var image = "<img width='5000' src='data:image/png;base64,"
                + Base64.getEncoder().encodeToString(bytes.toByteArray()) + "'>";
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
                if (fail) throw failure;
            });
            if (fail) {
                assertSame(failure, assertThrows(IllegalArgumentException.class,
                        () -> custom.renderBlocks("<marker></marker>", target)));
            } else {
                custom.renderBlocks("<marker></marker>", target);
            }
            converter.convert("<table><tr><td>cell</td></tr></table>", target);
            var table = (Tbl) target.getMainDocumentPart().getContent().get(1);
            assertEquals(BigInteger.valueOf(4000), table.getTblGrid().getGridCol().get(0).getW());
        }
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

    @Test
    void customBlockAfterXPathInAListItemKeepsContinuationIndentation() throws Exception {
        var target = converter.convert("prefix");
        var custom = withMarker(pkg -> {
            var main = pkg.getMainDocumentPart();
            assertDoesNotThrow(() -> main.getJAXBNodesViaXPath("//w:p", false));
            main.addParagraphOfText("continuation");
        });
        var blocks = custom.renderBlocks("<ol><li>item<marker></marker></li></ol>", target);
        assertEquals(2, blocks.size());
        assertNotNull(((P) blocks.get(0)).getPPr().getNumPr());
        var continuation = (P) blocks.get(1);
        assertEquals("continuation", TextUtils.getText(continuation));
        assertNull(continuation.getPPr().getNumPr());
        assertEquals(BigInteger.valueOf(720), continuation.getPPr().getInd().getLeft());
        assertEquals("prefix", TextUtils.getText(RunUtils.getCurrentParagraph(target)));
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
