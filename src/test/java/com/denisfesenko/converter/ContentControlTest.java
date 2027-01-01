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
import org.docx4j.wml.CTMarkup;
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
import org.junit.jupiter.api.DynamicTest;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestFactory;

import javax.xml.namespace.QName;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Map;

import static com.denisfesenko.converter.DocxTestSupport.roundTrip;
import static org.junit.jupiter.api.Assertions.*;
import static org.junit.jupiter.api.DynamicTest.dynamicTest;

class ContentControlTest {
    private static final List<String> CUSTOM_XML_RANGES = List.of("customXmlInsRange", "customXmlDelRange",
            "customXmlMoveFromRange", "customXmlMoveToRange");
    private final HtmlToOpenXMLConverter converter = new HtmlToOpenXMLConverter();
    private final HtmlToOpenXMLConverter noRendering = new HtmlToOpenXMLConverter() {
        @Override
        public List<Object> convertFragment(String html, WordprocessingMLPackage target) {
            return fail("Invalid target reached fragment conversion");
        }
    };

    private static SdtBlock control(String tag, String properties) throws Exception {
        return control(tag, properties, "");
    }

    private static SdtBlock control(String tag, String properties, String extraContent) throws Exception {
        return (SdtBlock) XmlUtils.unwrap(XmlUtils.unmarshalString("""
                <w:sdt xmlns:w="http://schemas.openxmlformats.org/wordprocessingml/2006/main"
                       xmlns:m="http://schemas.openxmlformats.org/officeDocument/2006/math"
                       xmlns:w14="http://schemas.microsoft.com/office/word/2010/wordml"
                       xmlns:w15="http://schemas.microsoft.com/office/word/2012/wordml">
                  <w:sdtPr><w:tag w:val="%s"/>%s</w:sdtPr>
                  <w:sdtEndPr><w:rPr><w:i/></w:rPr></w:sdtEndPr>
                  <w:sdtContent><w:p><w:r><w:t>original</w:t></w:r></w:p>%s</w:sdtContent>
                </w:sdt>
                """.formatted(tag, properties, extraContent), Context.jc, SdtBlock.class));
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
    void usesTheLiveControlAfterAnOverrideRebuildsTheDocumentWithXPath() throws Exception {
        for (boolean refresh : List.of(false, true)) {
            var document = WordprocessingMLPackage.createPackage();
            var main = document.getMainDocumentPart();
            var original = control("target", "<w:showingPlcHdr/>");
            main.getContent().add(original);
            var custom = new HtmlToOpenXMLConverter() {
                @Override
                public List<Object> convertFragment(String html, WordprocessingMLPackage target) {
                    var blocks = super.convertFragment(html, target);
                    assertDoesNotThrow(() -> target.getMainDocumentPart().getJAXBNodesViaXPath("//w:p", refresh));
                    return blocks;
                }
            };
            custom.replaceContentControl(document, "target", "replacement");
            var live = assertInstanceOf(SdtBlock.class, XmlUtils.unwrap(main.getContent().get(0)));
            assertNotSame(original, live);
            assertEquals("replacement", TextUtils.getText(main.getJaxbElement()));
            assertFalse(XmlUtils.marshaltoString(live).contains("showingPlcHdr"));
        }
    }

    @Test
    void ignoresControlsWithoutPropertiesAndDefaultsAnOmittedLockValueToUnlocked() throws Exception {
        var document = WordprocessingMLPackage.createPackage();
        var target = control("target", "<w:lock/>");
        document.getMainDocumentPart().getContent().addAll(List.of(new SdtBlock(), target));
        converter.replaceContentControl(document, "target", "filled");
        assertEquals("filled", TextUtils.getText(target));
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

    private void assertRejected(WordprocessingMLPackage document, String tag, String... reasons) {
        var root = document.getMainDocumentPart().getJaxbElement();
        var before = XmlUtils.marshaltoString(root);
        var error = assertThrows(IllegalArgumentException.class,
                () -> noRendering.replaceContentControl(document, tag, "<h2>new</h2>"));
        for (String reason : reasons) assertTrue(error.getMessage().contains(reason), error::getMessage);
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
        body.set(1, new JAXBElement<>(new QName(Namespaces.NS_WORD12, "sdt"), SdtBlock.class, control("Terms", "")));
        assertRejected(document, "Terms", "Duplicate");
    }

    @Test
    void rejectsLocksBindingsAndOtherControlTypesBeforeRendering() throws Exception {
        var document = WordprocessingMLPackage.createPackage();
        var body = document.getMainDocumentPart().getContent();
        for (String lock : List.of("contentLocked", "sdtLocked", "sdtContentLocked")) {
            body.clear();
            body.add(control("target", "<w:lock w:val='" + lock + "'/>"));
            assertRejected(document, "target", "locked", lock);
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
            assertRejected(document, "target", "rich text", type.substring(type.indexOf(':') + 1));
        }
    }

    private static P paragraph(String xml) throws Exception {
        return (P) XmlUtils.unmarshalString("<w:p xmlns:w='" + Namespaces.NS_WORD12 + "'>" + xml + "</w:p>");
    }

    @Test
    void rejectsSectionBreaksAndLockedDescendantsOnlyInsideTheTarget() throws Exception {
        var document = WordprocessingMLPackage.createPackage();
        var outer = control("outer", "");
        var target = control("target", "");
        document.getMainDocumentPart().getContent().addAll(List.of(outer, target));
        var blocks = outer.getSdtContent().getContent();
        blocks.add(paragraph("<w:pPr><w:sectPr/></w:pPr>"));
        assertRejected(document, "outer", "section break");
        blocks.set(1, control("target", "<w:lock w:val='sdtContentLocked'/>"));
        assertRejected(document, "outer", "nested", "sdtContentLocked");
        blocks.set(1, paragraph("""
                <w:sdt><w:sdtPr><w:lock w:val="contentLocked"/></w:sdtPr><w:sdtContent/></w:sdt>
                """));
        assertRejected(document, "outer", "nested", "contentLocked");
        converter.replaceContentControl(document, "target", "filled");
        assertEquals("filled", TextUtils.getText(target));
    }

    @Test
    void rejectsLockedRowAndCellControlsInsideTheTarget() throws Exception {
        var document = WordprocessingMLPackage.createPackage();
        var target = control("target", "");
        document.getMainDocumentPart().getContent().add(target);
        var blocks = target.getSdtContent().getContent();
        String cell = "<w:tc><w:p/></w:tc>";
        String locked = """
                <w:sdt><w:sdtPr><w:lock w:val="sdtLocked"/></w:sdtPr>
                  <w:sdtContent>%s</w:sdtContent>
                </w:sdt>
                """;
        for (String table : List.of(locked.formatted("<w:tr>" + cell + "</w:tr>"),
                "<w:tr>" + locked.formatted(cell) + "</w:tr>")) {
            blocks.add(XmlUtils.unmarshalString("<w:tbl xmlns:w='" + Namespaces.NS_WORD12 + "'>" + table + "</w:tbl>"));
            assertRejected(document, "target", "nested", "sdtLocked");
            blocks.remove(1);
        }
    }

    @Test
    void replacesUnlockedNestedControlsAndCompleteMoveRanges() throws Exception {
        var document = WordprocessingMLPackage.createPackage();
        var target = control("target", "");
        document.getMainDocumentPart().getContent().add(target);
        var blocks = target.getSdtContent().getContent();
        blocks.add(control("target", "<w:lock w:val='unlocked'/>"));
        blocks.add(new SdtBlock());
        blocks.add(paragraph("""
                <w:moveFromRangeStart w:id="7" w:name="m" w:author="A" w:date="2026-01-01T00:00:00Z"/>
                <w:moveFromRangeEnd w:id="7"/>
                <w:moveToRangeStart w:id="8" w:name="m" w:author="A" w:date="2026-01-01T00:00:00Z"/>
                <w:moveToRangeEnd w:id="8"/>
                """));
        converter.replaceContentControl(document, "target", "filled");
        assertEquals("filled", TextUtils.getText(target));
        assertEquals(1, target.getSdtContent().getContent().size());
    }

    @Test
    void complexFieldsMustBalanceInDocumentOrder() throws Exception {
        var document = WordprocessingMLPackage.createPackage();
        var target = control("target", "<w:showingPlcHdr/>");
        var body = document.getMainDocumentPart().getContent();
        var blocks = target.getSdtContent().getContent();
        String begin = "<w:r><w:fldChar w:fldCharType='begin'/></w:r>";
        String separate = "<w:r><w:fldChar w:fldCharType='separate'/></w:r>";
        String end = "<w:r><w:fldChar w:fldCharType='end'/></w:r>";
        body.addAll(List.of(target, paragraph(end)));
        blocks.add(paragraph(begin + begin + end));
        assertRejected(document, "target", "field", "begin");
        body.add(0, paragraph(begin));
        blocks.set(1, paragraph(end + begin));
        assertRejected(document, "target", "field", "end");
        blocks.set(1, paragraph(separate));
        assertRejected(document, "target", "field separator");
        blocks.set(1, paragraph(begin + begin + separate + end));
        blocks.add(paragraph(separate + end));
        converter.replaceContentControl(document, "target", "filled");
        assertEquals("filled", TextUtils.getText(target));
    }

    @Test
    void permissionAndMoveRangesMustMatchByKindAndId() throws Exception {
        var document = WordprocessingMLPackage.createPackage();
        var target = control("target", "");
        document.getMainDocumentPart().getContent().add(target);
        var blocks = target.getSdtContent().getContent();
        blocks.add(paragraph("<w:moveFromRangeStart w:id='7'/><w:moveToRangeEnd w:id='7'/>"));
        assertRejected(document, "target", "moveToRange", "end", "7");
        blocks.set(1, paragraph("<w:permStart w:id='abc'/><w:permEnd w:id='def'/>"));
        assertRejected(document, "target", "perm", "end", "def");
        blocks.set(1, paragraph("<w:permStart w:id='abc'/><w:permEnd w:id='abc'/>"));
        converter.replaceContentControl(document, "target", "filled");
        assertEquals("filled", TextUtils.getText(target));
    }

    private static final String RUBY_TEXT = "<w:p><w:r><w:ruby><w:rt>%s</w:rt><w:rubyBase/></w:ruby></w:r></w:p>";
    private static final String RUBY_BASE = "<w:p><w:r><w:ruby><w:rt/><w:rubyBase>%s</w:rubyBase></w:ruby></w:r></w:p>";
    private static final String EQUATION = "<w:p><m:oMath>%s</m:oMath></w:p>";

    @TestFactory
    List<DynamicTest> rejectsCrossingCustomXmlRangesBeforeRendering() {
        var tests = new ArrayList<DynamicTest>();
        for (String range : CUSTOM_XML_RANGES) {
            for (String placement : List.of("<w:p>%s</w:p>", "%s", RUBY_TEXT, RUBY_BASE,
                    EQUATION.formatted("<m:f><m:num>%s</m:num><m:den/></m:f>"))) {
                tests.add(crossingRange(range, true, placement));
                tests.add(crossingRange(range, false, placement));
            }
        }
        return tests;
    }

    private DynamicTest crossingRange(String range, boolean startInside, String placement) {
        String marker = range + (startInside ? " start" : " end");
        String scenario = marker + " inside " + placement;
        return dynamicTest(scenario, () -> {
            var template = WordprocessingMLPackage.createPackage();
            String start = "<w:" + range + "Start w:id='7' w:author='A'/>";
            String end = "<w:" + range + "End w:id='7'/>";
            var target = control("target", "<w:id w:val='17'/><w:showingPlcHdr/>",
                    placement.formatted(startInside ? start : end));
            var body = template.getMainDocumentPart().getContent();
            if (!startInside) body.add(paragraph(start));
            body.add(target);
            if (startInside) body.add(paragraph(end));

            var document = roundTrip(template);
            var before = XmlUtils.marshaltoString(document.getMainDocumentPart().getJaxbElement());
            assertAll(scenario,
                    () -> assertTrue(before.contains(range + "Start") && before.contains(range + "End")),
                    () -> assertRejected(document, "target", marker, "ID 7"),
                    () -> assertEquals(before, XmlUtils.marshaltoString(
                            roundTrip(document).getMainDocumentPart().getJaxbElement())));
        });
    }

    @TestFactory
    List<DynamicTest> rejectsCrossingRangesInOtherEquationArguments() {
        var tests = new ArrayList<DynamicTest>();
        for (String expression : List.of(
                "<m:f><m:num/><m:den>%s</m:den></m:f>",
                "<m:sSup><m:e>%s</m:e><m:sup/></m:sSup>",
                "<m:sSup><m:e/><m:sup>%s</m:sup></m:sSup>",
                "<m:sSub><m:e>%s</m:e><m:sub/></m:sSub>",
                "<m:sSub><m:e/><m:sub>%s</m:sub></m:sSub>",
                "<m:sSubSup><m:e>%s</m:e><m:sub/><m:sup/></m:sSubSup>",
                "<m:sSubSup><m:e/><m:sub>%s</m:sub><m:sup/></m:sSubSup>",
                "<m:sSubSup><m:e/><m:sub/><m:sup>%s</m:sup></m:sSubSup>",
                "<m:sPre><m:sub>%s</m:sub><m:sup/><m:e/></m:sPre>",
                "<m:sPre><m:sub/><m:sup>%s</m:sup><m:e/></m:sPre>",
                "<m:sPre><m:sub/><m:sup/><m:e>%s</m:e></m:sPre>",
                "<m:rad><m:deg>%s</m:deg><m:e/></m:rad>",
                "<m:rad><m:deg/><m:e>%s</m:e></m:rad>",
                "<m:nary><m:sub>%s</m:sub><m:sup/><m:e/></m:nary>",
                "<m:nary><m:sub/><m:sup>%s</m:sup><m:e/></m:nary>",
                "<m:nary><m:sub/><m:sup/><m:e>%s</m:e></m:nary>",
                "<m:func><m:fName>%s</m:fName><m:e/></m:func>",
                "<m:func><m:fName/><m:e>%s</m:e></m:func>",
                "<m:limLow><m:e>%s</m:e><m:lim/></m:limLow>",
                "<m:limLow><m:e/><m:lim>%s</m:lim></m:limLow>",
                "<m:limUpp><m:e>%s</m:e><m:lim/></m:limUpp>",
                "<m:limUpp><m:e/><m:lim>%s</m:lim></m:limUpp>",
                "<m:acc><m:e>%s</m:e></m:acc>", "<m:bar><m:e>%s</m:e></m:bar>",
                "<m:box><m:e>%s</m:e></m:box>", "<m:borderBox><m:e>%s</m:e></m:borderBox>",
                "<m:groupChr><m:e>%s</m:e></m:groupChr>", "<m:phant><m:e>%s</m:e></m:phant>")) {
            tests.add(crossingRange("customXmlInsRange", true, EQUATION.formatted(expression)));
        }
        return tests;
    }

    @Test
    void acceptsRangeStartingInRubyTextAndEndingInItsBase() throws Exception {
        var template = WordprocessingMLPackage.createPackage();
        template.getMainDocumentPart().getContent().add(control("target", "", """
                <w:p><w:r><w:ruby>
                  <w:rt><w:customXmlInsRangeStart w:id="7" w:author="A"/></w:rt>
                  <w:rubyBase><w:customXmlInsRangeEnd w:id="7"/></w:rubyBase>
                </w:ruby></w:r></w:p>
                """));
        var document = roundTrip(template);
        converter.replaceContentControl(document, "target", "filled");
        assertEquals("filled", TextUtils.getText(roundTrip(document).getMainDocumentPart().getJaxbElement()));
    }

    @Test
    void matchesRangesAcrossRubyEquationsAndParagraphsInDocumentOrder() throws Exception {
        var template = WordprocessingMLPackage.createPackage();
        var target = control("target", "", RUBY_TEXT.formatted("<w:customXmlInsRangeStart w:id='7' w:author='A'/>")
                + EQUATION.formatted("""
                    <m:f><m:num><w:bookmarkStart w:id="8" w:name="fraction"/></m:num>
                         <m:den><w:bookmarkEnd w:id="8"/></m:den></m:f>
                    """) + "<w:p><w:customXmlInsRangeEnd w:id='7'/></w:p>");
        template.getMainDocumentPart().getContent().add(target);
        var document = roundTrip(template);
        converter.replaceContentControl(document, "target", "filled");
        assertEquals("filled", TextUtils.getText(roundTrip(document).getMainDocumentPart().getJaxbElement()));
    }

    @Test
    void rejectsBookmarkCrossingFromRuby() throws Exception {
        var document = WordprocessingMLPackage.createPackage();
        var body = document.getMainDocumentPart().getContent();
        body.add(control("target", "", RUBY_BASE.formatted("<w:bookmarkStart w:id='7' w:name='ruby'/>")));
        body.add(paragraph("<w:bookmarkEnd w:id='7'/>"));
        assertRejected(document, "target", "bookmark start", "ID 7", "ruby");
    }

    @Test
    void reportsRevisionDetailsWhenAvailable() throws Exception {
        var document = WordprocessingMLPackage.createPackage();
        document.getMainDocumentPart().getContent().add(control("target", "", """
                <w:customXmlDelRangeStart w:id="8" w:author="Alice" w:date="2026-01-02T03:04:05Z"/>
                """));
        assertRejected(document, "target", "customXmlDelRange start", "ID 8", "Alice", "2026-01-02T03:04:05Z");
    }

    @Test
    void reportsUtcRevisionDateWithoutAnEmptyAuthorField() throws Exception {
        var document = WordprocessingMLPackage.createPackage();
        document.getMainDocumentPart().getContent().add(control("target", "", """
                <w:customXmlInsRangeStart xmlns:w16du="http://schemas.microsoft.com/office/word/2023/wordml/word16du"
                    w:id="7" w:author="" w16du:dateUtc="2026-01-02T05:04:05Z"/>
                """));
        assertRejected(document, "target", "customXmlInsRange start (ID 7, 2026-01-02T05:04:05Z)");
    }

    @Test
    void reportsMoveNameAuthorAndDateForUnmatchedMoveStarts() throws Exception {
        for (String range : List.of("moveFromRange", "moveToRange")) {
            var document = WordprocessingMLPackage.createPackage();
            document.getMainDocumentPart().getContent().add(control("target", "", """
                    <w:%sStart w:id="9" w:name="move1" w:author="Alice" w:date="2026-01-02T03:04:05Z"/>
                    """.formatted(range)));
            assertRejected(document, "target", range + " start (ID 9, move1, Alice, 2026-01-02T03:04:05Z)");
        }
    }

    @Test
    void ignoresForeignElementsNamedLikeRevisionMarkers() throws Exception {
        var document = WordprocessingMLPackage.createPackage();
        var target = control("target", "");
        document.getMainDocumentPart().getContent().add(target);
        var foreign = new JAXBElement<>(new QName("urn:example", "customXmlInsRangeEnd"), CTMarkup.class, new CTMarkup());
        target.getSdtContent().getContent().add(foreign);
        converter.replaceContentControl(document, "target", "filled");
        assertEquals("filled", TextUtils.getText(target));
    }

    @Test
    void customXmlRangesRequireOneMatchingEndPerStartInDocumentOrder() throws Exception {
        var document = WordprocessingMLPackage.createPackage();
        var target = control("target", "<w:showingPlcHdr/>");
        document.getMainDocumentPart().getContent().add(target);
        var blocks = target.getSdtContent().getContent();
        String start = "<w:customXmlInsRangeStart w:id='7' w:author='A'/>";
        String end = "<w:customXmlInsRangeEnd w:id='7'/>";
        blocks.add(paragraph(start + start + end));
        assertRejected(document, "target", "customXmlInsRange start", "ID 7");
        blocks.set(1, paragraph(end + start));
        assertRejected(document, "target", "customXmlInsRange end", "ID 7");
        blocks.set(1, paragraph(start + "<w:customXmlInsRangeEnd w:id='8'/>"));
        assertRejected(document, "target", "customXmlInsRange end", "ID 8");
        blocks.set(1, paragraph(start + "<w:customXmlDelRangeEnd w:id='7'/>"));
        assertRejected(document, "target", "customXmlDelRange end", "ID 7");
        blocks.set(1, paragraph("""
                <w:customXmlMoveFromRangeStart w:id="7" w:author="A"/><w:customXmlMoveToRangeEnd w:id="7"/>
                """));
        assertRejected(document, "target", "customXmlMoveToRange end", "ID 7");
        blocks.set(1, paragraph("<w:moveFromRangeStart w:id='7'/><w:customXmlMoveFromRangeEnd w:id='7'/>"));
        assertRejected(document, "target", "customXmlMoveFromRange end", "ID 7");
    }

    @Test
    void replacesOverlappingCustomXmlRangesAndPreservesOutsideMarkers() throws Exception {
        var template = WordprocessingMLPackage.createPackage();
        var target = control("target", "");
        var starts = new StringBuilder();
        var ends = new StringBuilder();
        for (String range : CUSTOM_XML_RANGES) {
            starts.append("<w:").append(range).append("Start w:id='7' w:author='A'/>");
            ends.append("<w:").append(range).append("End w:id='7'/>");
        }
        var before = paragraph(starts.toString());
        var after = paragraph(ends.toString());
        template.getMainDocumentPart().getContent().addAll(List.of(before, target, after));
        var blocks = target.getSdtContent().getContent();
        blocks.add(paragraph(starts.toString()));
        blocks.add(paragraph(starts + "<w:customXmlInsRangeStart w:id='8' w:author='A'/>"));
        blocks.add(paragraph(ends.toString()));
        blocks.add(paragraph(ends + "<w:customXmlInsRangeEnd w:id='8'/>"));

        var document = roundTrip(template);
        converter.replaceContentControl(document, "target", "filled");
        var body = roundTrip(document).getMainDocumentPart().getContent();
        assertEquals(3, body.size());
        assertEquals(XmlUtils.marshaltoString(before), XmlUtils.marshaltoString(body.get(0)));
        assertEquals("filled", TextUtils.getText(body.get(1)));
        assertFalse(XmlUtils.marshaltoString(body.get(1)).contains("customXml"));
        assertEquals(XmlUtils.marshaltoString(after), XmlUtils.marshaltoString(body.get(2)));
    }

    @Test
    void eachRepeatedIdRequiresItsOwnMatchingEnd() throws Exception {
        var document = WordprocessingMLPackage.createPackage();
        var target = control("target", "");
        var body = document.getMainDocumentPart().getContent();
        body.add(target);
        var blocks = target.getSdtContent().getContent();
        blocks.add(paragraph("""
                <w:bookmarkStart w:id="0" w:name="_Toc123"/>
                <w:bookmarkStart w:id="0" w:name="inner"/>
                <w:bookmarkEnd w:id="0"/>
                """));
        body.add(paragraph("<w:bookmarkEnd w:id='0'/>"));
        assertRejected(document, "target", "bookmark start", "_Toc123", "0");
        blocks.add(body.remove(1));
        blocks.add(paragraph("""
                <w:commentRangeStart w:id="4"/><w:commentRangeStart w:id="4"/><w:commentRangeEnd w:id="4"/>
                """));
        body.add(paragraph("<w:commentRangeEnd w:id='4'/>"));
        assertRejected(document, "target", "comment range start", "4");
        blocks.add(body.remove(1));
        converter.replaceContentControl(document, "target", "filled");
        assertEquals("filled", TextUtils.getText(target));
    }

    @Test
    void rangesMustHaveBothEndsInsideOrBothOutsideTheControl() throws Exception {
        var document = WordprocessingMLPackage.createPackage();
        var body = document.getMainDocumentPart().getContent();
        var target = control("target", "");
        var blocks = target.getSdtContent().getContent();
        for (String range : List.of("bookmark", "commentRange", "perm", "moveFromRange", "moveToRange")) {
            String expected = switch (range) {
                case "commentRange" -> "comment range";
                case "perm" -> "permission range";
                default -> range;
            };
            var start = paragraph("<w:" + range + "Start w:id='7'/>");
            var end = paragraph("<w:" + range + "End w:id='7'/>");
            body.clear();
            body.addAll(List.of(target, end));
            blocks.add(start);
            assertRejected(document, "target", expected + " start", "7");
            blocks.remove(start);
            body.clear();
            body.addAll(List.of(start, target));
            blocks.add(end);
            assertRejected(document, "target", expected + " end", "7");
            blocks.remove(end);
        }
        body.clear();
        body.addAll(List.of(paragraph("<w:bookmarkStart w:id='9' w:name='outer'/>"), target,
                paragraph("<w:bookmarkEnd w:id='9'/>")));
        blocks.add(paragraph("<w:bookmarkStart w:id='7' w:name='inner'/><w:commentRangeStart w:id='7'/>"));
        blocks.add(paragraph("<w:bookmarkEnd w:id='7'/><w:commentRangeEnd w:id='7'/>"));
        converter.replaceContentControl(document, "target", "filled");
        assertEquals("filled", TextUtils.getText(target));
        assertEquals(3, body.size());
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
    void nullFragmentBlockDoesNotDiscardOriginalContent() throws Exception {
        var document = WordprocessingMLPackage.createPackage();
        var control = control("target", "<w:showingPlcHdr/>");
        document.getMainDocumentPart().getContent().add(control);
        var before = XmlUtils.marshaltoString(control);
        var custom = new HtmlToOpenXMLConverter() {
            @Override
            public List<Object> convertFragment(String html, WordprocessingMLPackage target) {
                return Arrays.asList(new P(), null);
            }
        };
        var error = assertThrows(NullPointerException.class,
                () -> custom.replaceContentControl(document, "target", "input"));
        assertEquals("fragment block", error.getMessage());
        assertEquals(before, XmlUtils.marshaltoString(control));
    }

    @Test
    void strictAndHandlerFailuresKeepTheOriginalContentAndAllowRetry() throws Exception {
        var document = converter.convert("prefix");
        var control = control("target", "<w:showingPlcHdr/>");
        document.getMainDocumentPart().getContent().add(control);
        var original = control.getSdtContent().getContent().get(0);
        var before = XmlUtils.marshaltoString(document.getMainDocumentPart().getJaxbElement());
        var failure = new UnsupportedOperationException("handler failed");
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
        assertSame(failure, assertThrows(UnsupportedOperationException.class, () -> strict.replaceContentControl(
                document, "target", "<p>partial</p><broken></broken>")));
        assertEquals(before, XmlUtils.marshaltoString(document.getMainDocumentPart().getJaxbElement()));
        assertSame(original, control.getSdtContent().getContent().get(0));

        strict.replaceContentControl(document, "target", "retry");
        assertEquals("prefixretry", TextUtils.getText(document.getMainDocumentPart().getJaxbElement()));
        assertFalse(XmlUtils.marshaltoString(control).contains("showingPlcHdr"));
    }
}
