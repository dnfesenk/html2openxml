package com.denisfesenko.converter;

import com.denisfesenko.core.TagHandler;
import com.denisfesenko.handler.ParagraphHandler;
import com.denisfesenko.util.RunUtils;
import org.docx4j.TextUtils;
import org.docx4j.XmlUtils;
import org.docx4j.openpackaging.packages.WordprocessingMLPackage;
import org.docx4j.openpackaging.parts.WordprocessingML.MainDocumentPart;
import org.docx4j.wml.Br;
import org.docx4j.wml.P;
import org.docx4j.wml.Tbl;
import org.docx4j.wml.Tc;
import org.docx4j.wml.Tr;
import org.docx4j.wml.R;
import org.docx4j.wml.Text;
import org.jsoup.nodes.Node;
import org.junit.jupiter.api.Test;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.assertSame;

class HyperlinkConversionTest {
    private static HtmlToOpenXMLConverter withXPathHandler() {
        return new HtmlToOpenXMLConverter(Map.of("x", new TagHandler() {
            public boolean isRepeatable() { return true; }

            public void handleTag(Node node, WordprocessingMLPackage target) {
                assertDoesNotThrow(() -> target.getMainDocumentPart().getJAXBNodesViaXPath("//w:p", false));
            }
        }));
    }

    @Test
    void firstXPathQueryInsideALinkKeepsExistingTextOutsideOnAppend() throws Exception {
        var converter = withXPathHandler();
        var target = converter.convert("before ");
        converter.convert("<a href='https://example.org'><x>link</x></a> tail", target);

        var bytes = new ByteArrayOutputStream();
        target.save(bytes);
        var main = WordprocessingMLPackage.load(new ByteArrayInputStream(bytes.toByteArray())).getMainDocumentPart();
        var paragraph = (P) main.getContent().get(0);
        assertEquals("before link tail", TextUtils.getText(paragraph));
        var links = linksIn(paragraph);
        assertEquals(1, links.size());
        assertEquals("link", TextUtils.getText(links.get(0)));
    }

    @Test
    void xpathRebuildsKeepSeparateAnchorsAndGroupRunsOfOneLink() throws Exception {
        var converter = withXPathHandler();
        String html = "<ol><li><a href='https://example.org/one'>one</a> mid "
                + "<a href='https://example.org/two'><x>two<b> bold</b></x></a> tail</li></ol>";
        for (boolean isolated : List.of(false, true)) {
            var target = WordprocessingMLPackage.createPackage();
            var main = target.getMainDocumentPart();
            var blocks = isolated ? converter.renderBlocks(html, target)
                    : converter.convert(html, target).getMainDocumentPart().getContent();
            var paragraph = (P) blocks.get(0);
            assertNotNull(paragraph.getPPr().getNumPr());
            assertEquals("one mid two bold tail", TextUtils.getText(paragraph));
            var links = linksIn(paragraph);
            assertEquals(2, links.size());
            assertEquals("one", TextUtils.getText(links.get(0)));
            assertEquals("two bold", TextUtils.getText(links.get(1)));
            assertEquals(2, links.get(1).getContent().size());
            assertEquals("https://example.org/two", main.getRelationshipsPart()
                    .getRelationshipByID(links.get(1).getId()).getTarget());
            if (isolated) assertTrue(main.getContent().isEmpty());
        }
    }

    @Test
    void serializesExternalLinksAndPreservesInlineFormatting() throws Exception {
        var doc = new HtmlToOpenXMLConverter().convert("<p>Before <a href='https://example.org/a?x=1&amp;y=2'>"
                + "<b style='color:#ff0000'>Bold</b> plain</a> <a href='http://example.org'>HTTP</a> "
                + "<a href='mailto:test@example.org'>Mail</a> <a href='JaVaScRiPt&#58;alert(1)'>Blocked</a>"
                + " <a href='//example.org'>Relative</a></p>");
        var output = new ByteArrayOutputStream();
        doc.save(output);
        var main = WordprocessingMLPackage.load(new ByteArrayInputStream(output.toByteArray())).getMainDocumentPart();
        var paragraph = (P) main.getContent().get(0);
        var links = linksIn(paragraph);
        var relationships = links.stream().map(link -> main.getRelationshipsPart().getRelationshipByID(link.getId()))
                .collect(Collectors.toList());
        assertEquals(List.of("https://example.org/a?x=1&y=2", "http://example.org", "mailto:test@example.org"),
                relationships.stream().map(rel -> rel.getTarget()).collect(Collectors.toList()));
        relationships.forEach(rel -> assertEquals("External", rel.getTargetMode()));
        assertEquals(2, links.get(0).getContent().size());
        var styledRun = (R) XmlUtils.unwrap(links.get(0).getContent().get(0));
        assertNotNull(styledRun.getRPr().getB());
        assertEquals("FF0000", styledRun.getRPr().getColor().getVal());
        assertEquals("Hyperlink", styledRun.getRPr().getRStyle().getVal());
        String unlinkedText = paragraph.getContent().stream().map(XmlUtils::unwrap)
                .filter(R.class::isInstance).map(R.class::cast)
                .flatMap(run -> run.getContent().stream()).map(XmlUtils::unwrap)
                .filter(Text.class::isInstance).map(Text.class::cast).map(Text::getValue)
                .collect(Collectors.joining());
        assertTrue(unlinkedText.contains("Blocked Relative"));
    }

    @Test
    void normalizesBrowserAddressesAndPreservesExistingEscapes() throws Exception {
        var main = new HtmlToOpenXMLConverter().convert("<p>"
                + "<a href='https://a.example/a b?q=1|2'>One</a>"
                + "<a href='https://a.example/?q={x}%20'>Two</a>"
                + "<a href='https://пример.рф:8443/Москва#часть'>Three</a>"
                + "<a href='mailto:a@b.c?subject=Hello World'>Four</a>"
                + "<a href='https://example.org/?d=100%#a#b'>Percent and fragment</a>"
                + "<a href='https://my_host.example/a&#9;b&#10;c&#13;d'>Underscore and whitespace</a>"
                + "<a href='https://bad host.example/'>Invalid host</a></p>").getMainDocumentPart();

        var links = linksIn((P) main.getContent().get(0));
        assertEquals(List.of("https://a.example/a%20b?q=1%7C2", "https://a.example/?q=%7Bx%7D%20",
                "https://xn--e1afmkfd.xn--p1ai:8443/%D0%9C%D0%BE%D1%81%D0%BA%D0%B2%D0%B0"
                        + "#%D1%87%D0%B0%D1%81%D1%82%D1%8C",
                "mailto:a@b.c?subject=Hello%20World",
                "https://example.org/?d=100%25#a%23b", "https://my_host.example/abcd"),
                links.stream().map(link -> main.getRelationshipsPart().getRelationshipByID(link.getId()).getTarget())
                        .collect(Collectors.toList()));
    }

    @Test
    void putsLeadingBreakAndImageFallbackInsideTheirLink() throws Exception {
        var paragraph = (P) new HtmlToOpenXMLConverter().convert(
                "x<a href='https://example.org'><br>y<img alt='Caption'></a>").getMainDocumentPart().getContent().get(0);
        var outside = (R) paragraph.getContent().get(0);
        assertEquals(1, outside.getContent().size());
        var link = linksIn(paragraph).get(0);
        var firstLinkedRun = (R) XmlUtils.unwrap(link.getContent().get(0));
        assertTrue(XmlUtils.unwrap(firstLinkedRun.getContent().get(0)) instanceof Br);
        assertEquals("yCaption", TextUtils.getText(link));
    }

    @Test
    void keepsRelationshipsAcrossParagraphsAndAppendedConversions() throws Exception {
        var converter = new HtmlToOpenXMLConverter();
        var doc = converter.convert("<a href='https://example.org'><p>First</p><p>Second</p></a>");
        var content = doc.getMainDocumentPart().getContent();
        var first = linksIn((P) content.get(0)).get(0);
        var second = linksIn((P) content.get(1)).get(0);
        assertEquals(first.getId(), second.getId());

        converter.convert("<p><a href='https://example.net'>Appended</a></p>", doc);
        var appended = linksIn((P) content.get(2)).get(0);
        assertNotEquals(first.getId(), appended.getId());
    }

    @Test
    void linksInListItemsHeadingsAndTableCellsUseTheDocumentRelationships() throws Exception {
        var main = new HtmlToOpenXMLConverter().convert(
                "<ul><li><h2><a href='https://example.org'>Heading</a></h2>"
                + "<a href='https://example.net'>List text</a></li></ul>"
                + "<table><tr><td><a href='https://example.com'>Cell</a></td></tr></table>").getMainDocumentPart();
        var heading = (P) main.getContent().get(0);
        assertNotNull(heading.getPPr().getNumPr());
        assertEquals("Heading2", heading.getPPr().getPStyle().getVal());
        assertEquals(1, linksIn(heading).size());
        assertEquals(1, linksIn((P) main.getContent().get(1)).size());
        var table = (Tbl) main.getContent().get(2);
        var row = (Tr) table.getContent().get(0);
        var cell = (Tc) XmlUtils.unwrap(row.getContent().get(0));
        var link = linksIn((P) cell.getContent().get(0)).get(0);
        assertEquals("https://example.com", main.getRelationshipsPart().getRelationshipByID(link.getId()).getTarget());
    }

    @Test
    void letsACustomAnchorHandlerOverrideBuiltInHyperlinks() throws Exception {
        var doc = new HtmlToOpenXMLConverter(Map.of("a", new ParagraphHandler())).convert(
                "<a href='https://example.org'>Custom</a>");
        var paragraph = (P) doc.getMainDocumentPart().getContent().get(0);
        assertEquals("Custom", TextUtils.getText(paragraph));
        assertTrue(linksIn(paragraph).isEmpty());
    }

    @Test
    void reusesTheHyperlinkCharacterStyleFromALocalizedTemplate() throws Exception {
        var doc = WordprocessingMLPackage.createPackage();
        var main = doc.getMainDocumentPart();
        var styles = main.getStyleDefinitionsPart();
        var localizedStyle = styles.getStyleById("Hyperlink");
        localizedStyle.setStyleId("a3");
        localizedStyle.getName().setVal("hYpErLiNk");
        localizedStyle.getRPr().getColor().setVal("123456");
        int styleCount = styles.getJaxbElement().getStyle().size();

        new HtmlToOpenXMLConverter().convert("<a href='https://example.org'>Link</a>", doc);

        var link = linksIn((P) main.getContent().get(0)).get(0);
        var run = (R) XmlUtils.unwrap(link.getContent().get(0));
        assertEquals("a3", run.getRPr().getRStyle().getVal());
        assertEquals(styleCount, styles.getJaxbElement().getStyle().size());
        assertSame(localizedStyle, styles.getStyleById("a3"));
        assertEquals("123456", localizedStyle.getRPr().getColor().getVal());
    }

    @Test
    void preservesTemplateStylesWithConflictingHeadingAndHyperlinkIds() throws Exception {
        var doc = WordprocessingMLPackage.createPackage();
        var main = doc.getMainDocumentPart();
        var styles = main.getStyleDefinitionsPart();
        var definitions = styles.getJaxbElement().getStyle();
        definitions.remove(styles.getStyleById("Heading1"));
        definitions.remove(styles.getStyleById("Hyperlink"));
        var factory = RunUtils.getObjectFactory();
        var occupiedHeading = factory.createStyle();
        occupiedHeading.setStyleId("Heading1");
        occupiedHeading.setType("character");
        var occupiedLink = factory.createStyle();
        occupiedLink.setStyleId("Hyperlink");
        occupiedLink.setType("paragraph");
        var occupiedSuffix = factory.createStyle();
        occupiedSuffix.setStyleId("Hyperlink_1");
        occupiedSuffix.setType("paragraph");
        definitions.addAll(List.of(occupiedHeading, occupiedLink, occupiedSuffix));
        int originalCount = definitions.size();

        var converter = new HtmlToOpenXMLConverter();
        String html = "<h1><a href='https://example.org'>Linked heading</a></h1>";
        converter.convert(html, doc);
        converter.convert(html, doc);

        assertSame(occupiedHeading, styles.getStyleById("Heading1"));
        assertSame(occupiedLink, styles.getStyleById("Hyperlink"));
        assertSame(occupiedSuffix, styles.getStyleById("Hyperlink_1"));
        assertEquals(originalCount + 2, definitions.size());
        for (var element : main.getContent()) {
            var heading = (P) element;
            String headingId = heading.getPPr().getPStyle().getVal();
            assertEquals("Heading1_1", headingId);
            var headingStyle = styles.getStyleById(headingId);
            assertEquals("paragraph", headingStyle.getType());
            assertEquals(0, headingStyle.getPPr().getOutlineLvl().getVal().intValueExact());
            var run = (R) XmlUtils.unwrap(linksIn(heading).get(0).getContent().get(0));
            String linkId = run.getRPr().getRStyle().getVal();
            assertEquals("Hyperlink_2", linkId);
            var linkStyle = styles.getStyleById(linkId);
            assertEquals("character", linkStyle.getType());
            assertNotNull(linkStyle.getRPr().getU());
        }
    }

    @Test
    void addsTheHyperlinkStyleToADocumentWithoutStyles() throws Exception {
        var doc = new WordprocessingMLPackage();
        var main = new MainDocumentPart();
        var factory = RunUtils.getObjectFactory();
        var document = factory.createDocument();
        document.setBody(factory.createBody());
        main.setJaxbElement(document);
        doc.addTargetPart(main);

        new HtmlToOpenXMLConverter().convert("<a href='https://example.org'>Link</a>", doc);

        var styles = main.getStyleDefinitionsPart();
        var style = styles.getStyleById("Hyperlink");
        assertNotNull(styles.getStyleById("Normal"));
        assertNotNull(style.getRPr().getColor());
        assertNotNull(style.getRPr().getU());
        var link = linksIn((P) main.getContent().get(0)).get(0);
        var run = (R) XmlUtils.unwrap(link.getContent().get(0));
        assertEquals("Hyperlink", run.getRPr().getRStyle().getVal());
    }

    private static List<P.Hyperlink> linksIn(P paragraph) {
        return paragraph.getContent().stream().map(XmlUtils::unwrap)
                .filter(P.Hyperlink.class::isInstance).map(P.Hyperlink.class::cast).collect(Collectors.toList());
    }
}
