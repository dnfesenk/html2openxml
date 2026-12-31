package com.denisfesenko.converter;

import com.denisfesenko.core.TagHandler;
import jakarta.xml.bind.JAXBElement;
import org.docx4j.TextUtils;
import org.docx4j.XmlUtils;
import org.docx4j.jaxb.Context;
import org.docx4j.openpackaging.packages.WordprocessingMLPackage;
import org.docx4j.openpackaging.parts.WordprocessingML.FooterPart;
import org.docx4j.openpackaging.parts.WordprocessingML.HeaderPart;
import org.docx4j.openpackaging.parts.relationships.Namespaces;
import org.docx4j.wml.Ftr;
import org.docx4j.wml.Hdr;
import org.docx4j.wml.P;
import org.docx4j.wml.SdtBlock;
import org.docx4j.wml.SdtContentBlock;
import org.docx4j.wml.Tag;
import org.docx4j.wml.Tbl;
import org.docx4j.wml.Tc;
import org.docx4j.wml.Tr;
import org.jsoup.nodes.Node;
import org.junit.jupiter.api.Test;

import javax.xml.namespace.QName;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

class ContentControlTest {
    private final HtmlToOpenXMLConverter converter = new HtmlToOpenXMLConverter();
    private final HtmlToOpenXMLConverter noRendering = new HtmlToOpenXMLConverter() {
        @Override
        public List<Object> convertFragment(String html, WordprocessingMLPackage target) {
            return fail("Invalid target reached fragment conversion");
        }
    };

    private static SdtBlock control(String tag, String properties) throws Exception {
        return (SdtBlock) XmlUtils.unwrap(XmlUtils.unmarshalString("""
                <w:sdt xmlns:w="http://schemas.openxmlformats.org/wordprocessingml/2006/main"
                       xmlns:w14="http://schemas.microsoft.com/office/word/2010/wordml"
                       xmlns:w15="http://schemas.microsoft.com/office/word/2012/wordml">
                  <w:sdtPr><w:tag w:val="%s"/>%s</w:sdtPr>
                  <w:sdtEndPr><w:rPr><w:i/></w:rPr></w:sdtEndPr>
                  <w:sdtContent><w:p><w:r><w:t>original</w:t></w:r></w:p></w:sdtContent>
                </w:sdt>
                """.formatted(tag, properties), Context.jc, SdtBlock.class));
    }

    @Test
    void replacesOnlyTheTaggedBlocksAndPreservesControlProperties() throws Exception {
        var document = converter.convert("<p>before</p><p>after</p>");
        var body = document.getMainDocumentPart().getContent();
        var first = control("Terms", """
                <w:alias w:val="terms"/><w:id w:val="17"/><w:richText/>
                <w:placeholder><w:docPart w:val="Prompt"/></w:placeholder>
                <w:rPr><w:b/></w:rPr><w:temporary w:val="false"/><w:lock w:val="unlocked"/>
                """);
        var second = control("terms", "<w:alias w:val='Terms'/>");
        body.addAll(1, List.of(first, second));
        var originals = List.copyOf(body);
        var properties = first.getSdtPr();
        var expected = XmlUtils.marshaltoString(properties);
        var end = first.getSdtEndPr();
        properties.setShowingPlcHdr(true);

        converter.replaceContentControl(document, "Terms", "<h2>title</h2><table><tr><td>value</td></tr></table>");
        assertEquals(originals, body);
        assertSame(properties, first.getSdtPr());
        assertEquals(expected, XmlUtils.marshaltoString(properties));
        assertSame(end, first.getSdtEndPr());
        var blocks = first.getSdtContent().getContent();
        assertEquals(2, blocks.size());
        var heading = assertInstanceOf(P.class, blocks.get(0));
        assertEquals("Heading2", heading.getPPr().getPStyle().getVal());
        assertEquals("title", TextUtils.getText(heading));
        assertEquals("value", TextUtils.getText(assertInstanceOf(Tbl.class, XmlUtils.unwrap(blocks.get(1)))));
        assertEquals("original", TextUtils.getText(second));

        converter.replaceContentControl(document, "terms", "other");
        assertEquals("titlevalue", TextUtils.getText(first));
        converter.replaceContentControl(document, "Terms", "revised");
        assertEquals("revised", TextUtils.getText(first));
        assertEquals(1, first.getSdtContent().getContent().size());
        assertEquals("other", TextUtils.getText(second));
        assertEquals("beforerevisedotherafter", TextUtils.getText(document.getMainDocumentPart().getJaxbElement()));
    }

    @Test
    void unwrapsBothControlAndTagAndUsesPublicFragmentResult() throws Exception {
        var document = WordprocessingMLPackage.createPackage();
        var control = control(" padded ", "");
        var properties = control.getSdtPr();
        Tag tag = properties.getTag();
        properties.setTag(null);
        properties.getRPrOrAliasOrLock().add(new JAXBElement<>(new QName(Namespaces.NS_WORD12, "tag"), Tag.class, tag));
        var wrapper = new JAXBElement<>(new QName(Namespaces.NS_WORD12, "sdt"), SdtBlock.class, control);
        document.getMainDocumentPart().getContent().add(wrapper);
        assertRejected(document, "padded", "No top-level");
        var custom = new HtmlToOpenXMLConverter() {
            @Override
            public List<Object> convertFragment(String html, WordprocessingMLPackage target) {
                assertSame(document, target);
                assertEquals("original", TextUtils.getText(control));
                return super.convertFragment("custom " + html, target);
            }
        };
        custom.replaceContentControl(document, " padded ", "input");
        assertSame(wrapper, document.getMainDocumentPart().getContent().get(0));
        assertEquals("custom input", TextUtils.getText(control));
    }

    @Test
    void emptyFragmentsLeaveOneEmptyParagraphEvenWhenContentWasAbsent() throws Exception {
        var document = WordprocessingMLPackage.createPackage();
        var empty = new SdtBlock();
        empty.setSdtPr(control("empty", "<w:showingPlcHdr/>").getSdtPr());
        document.getMainDocumentPart().getContent().add(empty);
        for (String html : List.of("", "<!-- comment -->")) {
            converter.replaceContentControl(document, "empty", html);
            var blocks = empty.getSdtContent().getContent();
            assertEquals(1, blocks.size());
            assertTrue(assertInstanceOf(P.class, blocks.get(0)).getContent().isEmpty());
            assertFalse(XmlUtils.marshaltoString(empty).contains("showingPlcHdr"));
            converter.replaceContentControl(document, "empty", "filled");
        }
    }

    private void assertRejected(WordprocessingMLPackage document, String tag, String reason) {
        var root = document.getMainDocumentPart().getJaxbElement();
        var before = XmlUtils.marshaltoString(root);
        var error = assertThrows(IllegalArgumentException.class,
                () -> noRendering.replaceContentControl(document, tag, "<h2>new</h2>"));
        assertTrue(error.getMessage().contains(reason), error::getMessage);
        assertEquals(before, XmlUtils.marshaltoString(document.getMainDocumentPart().getJaxbElement()));
    }

    @Test
    void rejectsInvalidArgumentsMissingTagsAndDuplicatesBeforeRendering() throws Exception {
        var document = WordprocessingMLPackage.createPackage();
        var body = document.getMainDocumentPart().getContent();
        body.add(control("Terms", "<w:alias w:val='Alias'/><w:showingPlcHdr/>"));
        var before = XmlUtils.marshaltoString(document.getMainDocumentPart().getJaxbElement());
        assertThrows(NullPointerException.class, () -> noRendering.replaceContentControl(null, "Terms", ""));
        assertThrows(NullPointerException.class, () -> noRendering.replaceContentControl(document, null, ""));
        assertThrows(NullPointerException.class, () -> noRendering.replaceContentControl(document, "Terms", null));
        assertThrows(IllegalArgumentException.class,
                () -> noRendering.replaceContentControl(new WordprocessingMLPackage(), "Terms", ""));
        assertEquals(before, XmlUtils.marshaltoString(document.getMainDocumentPart().getJaxbElement()));
        for (String blank : List.of("", " \t\n", "\u2003")) assertRejected(document, blank, "blank");
        for (String missing : List.of("Alias", "terms", "Terms ", "missing")) {
            assertRejected(document, missing, "No top-level");
        }
        body.add(control("Terms", ""));
        assertRejected(document, "Terms", "Duplicate");
    }

    @Test
    void rejectsLocksBindingsAndOtherControlTypesBeforeRendering() throws Exception {
        var document = WordprocessingMLPackage.createPackage();
        var body = document.getMainDocumentPart().getContent();
        for (String lock : List.of("contentLocked", "sdtLocked", "sdtContentLocked")) {
            body.clear();
            body.add(control("target", "<w:lock w:val='" + lock + "'/>"));
            assertRejected(document, "target", "locked");
        }
        for (String binding : List.of("w:dataBinding", "w15:dataBinding")) {
            body.clear();
            body.add(control("target", "<" + binding + " w:xpath='/doc/name'/>"));
            assertRejected(document, "target", "data-bound");
        }
        for (String type : List.of("w:text", "w:picture", "w:date", "w:comboBox", "w:dropDownList",
                "w:docPartObj", "w:docPartList", "w:equation", "w:citation", "w:group", "w:bibliography",
                "w14:checkbox", "w14:entityPicker", "w15:repeatingSection", "w15:repeatingSectionItem")) {
            body.clear();
            body.add(control("target", "<" + type + "/>"));
            assertRejected(document, "target", "rich text");
        }
    }

    @Test
    void ignoresNestedCellInlineHeaderFooterAndTextPlaceholders() throws Exception {
        var document = converter.convert("<p>{{target}}</p>");
        var main = document.getMainDocumentPart();
        var outer = control("outer", "");
        outer.getSdtContent().getContent().add(control("target", ""));
        main.getContent().add(outer);
        var table = new Tbl();
        var row = new Tr();
        var cell = new Tc();
        cell.getContent().add(control("target", ""));
        row.getContent().add(cell);
        table.getContent().add(row);
        main.getContent().add(table);
        main.getContent().add(XmlUtils.unmarshalString("""
                <w:p xmlns:w="http://schemas.openxmlformats.org/wordprocessingml/2006/main">
                  <w:sdt><w:sdtPr><w:tag w:val="target"/></w:sdtPr>
                    <w:sdtContent><w:r><w:t>inline</w:t></w:r></w:sdtContent>
                  </w:sdt>
                </w:p>
                """));
        var header = new HeaderPart();
        header.setJaxbElement(new Hdr());
        header.getJaxbElement().getContent().add(control("target", ""));
        main.addTargetPart(header);
        var footer = new FooterPart();
        footer.setJaxbElement(new Ftr());
        footer.getJaxbElement().getContent().add(control("target", ""));
        main.addTargetPart(footer);
        assertRejected(document, "target", "No top-level");
        var target = control("target", "");
        main.getContent().add(target);
        converter.replaceContentControl(document, "target", "filled");
        assertEquals("filled", TextUtils.getText(target));
        assertEquals("original", TextUtils.getText(header.getJaxbElement()));
        assertEquals("original", TextUtils.getText(footer.getJaxbElement()));
        assertEquals("{{target}}originaloriginaloriginalinlinefilled", TextUtils.getText(main.getJaxbElement()));
    }

    @Test
    void rejectedFragmentBlocksLeaveOriginalContentAndPlaceholderIntact() throws Exception {
        var document = WordprocessingMLPackage.createPackage();
        var control = control("target", "<w:showingPlcHdr/>");
        document.getMainDocumentPart().getContent().add(control);
        var before = XmlUtils.marshaltoString(control);
        var custom = new HtmlToOpenXMLConverter() {
            @Override
            public List<Object> convertFragment(String html, WordprocessingMLPackage target) {
                // docx4j rejects a bare content container inside another content container.
                return List.of(new P(), new SdtContentBlock());
            }
        };
        assertThrows(IllegalArgumentException.class, () -> custom.replaceContentControl(document, "target", "input"));
        assertEquals(before, XmlUtils.marshaltoString(control));
    }

    @Test
    void strictAndHandlerFailuresKeepTheOriginalContentAndAllowRetry() throws Exception {
        var document = converter.convert("prefix");
        var control = control("target", "<w:showingPlcHdr/>");
        document.getMainDocumentPart().getContent().add(control);
        var original = control.getSdtContent().getContent().get(0);
        var before = XmlUtils.marshaltoString(document.getMainDocumentPart().getJaxbElement());
        var failure = new IllegalStateException("handler failed");
        TagHandler handler = new TagHandler() {
            @Override
            public void handleTag(Node node, WordprocessingMLPackage target) {
                target.getMainDocumentPart().addParagraphOfText("partial");
                throw failure;
            }

            @Override
            public boolean isRepeatable() {
                return false;
            }
        };
        var strict = new HtmlToOpenXMLConverter(Map.of("broken", handler), true);
        assertThrows(IllegalArgumentException.class, () -> strict.replaceContentControl(document, "target",
                "<p>partial</p><p align='bad'>error</p>"));
        assertEquals(before, XmlUtils.marshaltoString(document.getMainDocumentPart().getJaxbElement()));
        assertSame(failure, assertThrows(IllegalStateException.class, () -> strict.replaceContentControl(
                document, "target", "<p>partial</p><broken></broken>")));
        assertEquals(before, XmlUtils.marshaltoString(document.getMainDocumentPart().getJaxbElement()));
        assertSame(original, control.getSdtContent().getContent().get(0));

        strict.replaceContentControl(document, "target", "retry");
        assertEquals("prefixretry", TextUtils.getText(document.getMainDocumentPart().getJaxbElement()));
        assertFalse(XmlUtils.marshaltoString(control).contains("showingPlcHdr"));
    }
}
