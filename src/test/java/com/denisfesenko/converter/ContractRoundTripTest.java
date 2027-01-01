package com.denisfesenko.converter;

import org.docx4j.TextUtils;
import org.docx4j.XmlUtils;
import org.docx4j.jaxb.Context;
import org.docx4j.model.structure.PageSizePaper;
import org.docx4j.openpackaging.packages.WordprocessingMLPackage;
import org.docx4j.openpackaging.parts.WordprocessingML.FooterPart;
import org.docx4j.openpackaging.parts.WordprocessingML.HeaderPart;
import org.docx4j.openpackaging.parts.WordprocessingML.MainDocumentPart;
import org.docx4j.openpackaging.parts.WordprocessingML.NumberingDefinitionsPart;
import org.docx4j.openpackaging.parts.relationships.Namespaces;
import org.docx4j.wml.*;
import org.junit.jupiter.api.Test;

import java.math.BigInteger;
import java.util.Base64;
import java.util.List;

import static com.denisfesenko.converter.DocxTestSupport.*;
import static org.junit.jupiter.api.Assertions.*;

class ContractRoundTripTest {
    private static final String TERMS = "contract_terms";
    private static final String PAYMENTS = "payment_schedule";
    private static final String TERMS_HTML = """
            <h1>Conditions de service</h1>
            <p><strong>Durée</strong> de six mois.</p>
            <ol><li>Livrer le rapport mensuel.</li><li>Corriger les anomalies.</li></ol>
            <p><a href="https://example.org/annexe">Annexe technique</a></p>
            """;
    private static final String PAYMENTS_HTML = """
            <h1>Échéancier</h1>
            <p><em>Virement</em> sous trente jours.</p>
            <table><tr><th>Étape</th><th>Montant</th></tr>
            <tr><td>Commande</td><td>400 EUR</td></tr>
            <tr><td>Livraison</td><td>600 EUR</td></tr></table>
            <ul><li>Joindre la facture.</li><li>Indiquer la référence.</li></ul>
            """;
    private final HtmlToOpenXMLConverter converter = new HtmlToOpenXMLConverter();

    @Test
    void savedContractKeepsBothControlsEditableAndResolvesTheirResources() throws Exception {
        var template = contract();
        var document = roundTrip(template);
        var png = smallPng();

        converter.replaceContentControl(document, TERMS, TERMS_HTML);
        assertXmlEquals(controlAt(template, 2), controlAt(document, 2), "untouched payment schedule");
        converter.replaceContentControl(document, PAYMENTS, paymentsWithImage(png));

        var reopened = roundTrip(document);
        assertFilledContract(template, reopened, png);

        converter.replaceContentControl(reopened, PAYMENTS, "<p>Paiement à la livraison.</p>");
        assertXmlEquals(controlAt(document, 1), controlAt(reopened, 1), "unchanged terms");
        converter.replaceContentControl(reopened, TERMS, "<p>Durée de douze mois.</p>");
        var revised = roundTrip(reopened);
        assertTemplatePreserved(template, revised);
        assertEquals("Durée de douze mois.", TextUtils.getText(controlAt(revised, 1)));
        assertEquals("Paiement à la livraison.", TextUtils.getText(controlAt(revised, 2)));
    }

    @Test
    void invalidImageKeepsOriginalScheduleAndRetrySurvivesSaveWithoutPartialContent() throws Exception {
        var template = contract();
        var document = roundTrip(template);
        converter.replaceContentControl(document, TERMS, TERMS_HTML);
        var before = XmlUtils.deepCopy(document.getMainDocumentPart().getJaxbElement());

        var error = assertThrows(IllegalArgumentException.class, () -> converter.replaceContentControl(document,
                PAYMENTS, PAYMENTS_HTML + "<p>Remise provisoire.</p><img src='data:image/png;base64,!!!'>"));
        assertTrue(error.getMessage().contains("Base64"), error::getMessage);
        // The body must survive intact. Unused package resources may remain after conversion fails.
        assertXmlEquals(before, document.getMainDocumentPart().getJaxbElement(), "document after invalid image");

        var png = smallPng();
        converter.replaceContentControl(document, PAYMENTS, paymentsWithImage(png));
        assertFilledContract(template, roundTrip(document), png);
    }

    private static String paymentsWithImage(byte[] png) {
        return PAYMENTS_HTML + "<p><img alt='Visa comptable' src='data:image/png;base64,"
                + Base64.getEncoder().encodeToString(png) + "'></p>";
    }

    private static WordprocessingMLPackage contract() throws Exception {
        var document = WordprocessingMLPackage.createPackage(PageSizePaper.A4, false);
        var main = document.getMainDocumentPart();
        var styles = main.getStyleDefinitionsPart().getJaxbElement().getStyle();
        styles.add(paragraphStyle("Preambule", "Préambule du contrat", "193659"));
        styles.add(paragraphStyle("Signataires", "Signatures des parties", "305D4F"));
        // Keep the built-in name "heading 1" so the converter must resolve the localized ID by name.
        main.getStyleDefinitionsPart().getStyleById("Heading1").setStyleId("Titre1");
        main.getStyleDefinitionsPart().getStyleById("Heading1Char").getLink().setVal("Titre1");

        main.addStyledParagraphOfText("Preambule", "Contrat C-042 entre le Client et le Prestataire.");
        main.getContent().add(newControl(101, TERMS, "Conditions", main.createParagraphOfText("Prestations à préciser.")));
        main.getContent().add(newControl(202, PAYMENTS, "Règlement", main.createParagraphOfText("Acompte à convenir.")));
        addNumberedClause(main);
        main.addStyledParagraphOfText("Signataires", "Signé par le Client __________ et le Prestataire __________");

        var section = main.getJaxbElement().getBody().getSectPr();
        section.getPgMar().setLeft(BigInteger.valueOf(1800));
        section.getPgMar().setRight(BigInteger.valueOf(1080));
        var header = new HeaderPart();
        header.setJaxbElement(new Hdr());
        header.getJaxbElement().getContent().add(main.createParagraphOfText("Contrat de maintenance • C-042"));
        var headerRef = new HeaderReference();
        headerRef.setType(HdrFtrRef.DEFAULT);
        headerRef.setId(main.addTargetPart(header).getId());
        section.getEGHdrFtrReferences().add(headerRef);

        var footer = new FooterPart();
        footer.setJaxbElement(new Ftr());
        footer.getJaxbElement().getContent().add(main.createParagraphOfText("Confidentiel • Exemplaire du client"));
        var footerRef = new FooterReference();
        footerRef.setType(HdrFtrRef.DEFAULT);
        footerRef.setId(main.addTargetPart(footer).getId());
        section.getEGHdrFtrReferences().add(footerRef);
        return document;
    }

    private static void addNumberedClause(MainDocumentPart main) throws Exception {
        var part = new NumberingDefinitionsPart();
        part.setJaxbElement(new Numbering());
        main.addTargetPart(part);
        var level = new Lvl();
        level.setIlvl(BigInteger.ZERO);
        level.setStart(new Lvl.Start());
        level.getStart().setVal(BigInteger.ONE);
        level.setNumFmt(new NumFmt());
        level.getNumFmt().setVal(NumberFormat.UPPER_ROMAN);
        level.setLvlText(new Lvl.LvlText());
        level.getLvlText().setVal("Article %1.");
        var definition = new Numbering.AbstractNum();
        definition.getLvl().add(level);
        var instance = part.addAbstractListNumberingDefinition(definition);

        var clause = main.addParagraphOfText("Toute modification requiert un avenant signé.");
        var numbering = new PPrBase.NumPr();
        numbering.setNumId(new PPrBase.NumPr.NumId());
        numbering.getNumId().setVal(instance.getNumId());
        numbering.setIlvl(new PPrBase.NumPr.Ilvl());
        numbering.getIlvl().setVal(BigInteger.ZERO);
        clause.setPPr(new PPr());
        clause.getPPr().setNumPr(numbering);
    }

    private static Style paragraphStyle(String id, String name, String color) {
        var style = new Style();
        style.setType("paragraph");
        style.setCustomStyle(true);
        style.setStyleId(id);
        style.setName(new Style.Name());
        style.getName().setVal(name);
        style.setRPr(new RPr());
        style.getRPr().setColor(new Color());
        style.getRPr().getColor().setVal(color);
        return style;
    }

    private static SdtBlock newControl(int id, String tag, String alias, P original) {
        var factory = Context.getWmlObjectFactory();
        var properties = new SdtPr();
        var name = new SdtPr.Alias();
        name.setVal(alias);
        properties.getRPrOrAliasOrLock().add(factory.createSdtPrAlias(name));
        properties.setId(new Id());
        properties.getId().setVal(BigInteger.valueOf(id));
        properties.setTag(new Tag());
        properties.getTag().setVal(tag);
        properties.getRPrOrAliasOrLock().add(factory.createSdtPrRichText(new SdtPr.RichText()));
        var control = new SdtBlock();
        control.setSdtPr(properties);
        control.setSdtContent(new SdtContentBlock());
        control.getSdtContent().getContent().add(original);
        return control;
    }

    private static SdtBlock controlAt(WordprocessingMLPackage document, int index) {
        return assertInstanceOf(SdtBlock.class, XmlUtils.unwrap(document.getMainDocumentPart().getContent().get(index)));
    }

    private static void assertTemplatePreserved(WordprocessingMLPackage template, WordprocessingMLPackage document)
            throws Exception {
        var original = template.getMainDocumentPart();
        var main = document.getMainDocumentPart();
        assertEquals(5, main.getContent().size());
        assertXmlEquals(original.getContent().get(0), main.getContent().get(0), "introduction");
        assertXmlEquals(original.getContent().get(4), main.getContent().get(4), "signature");
        assertClausePreserved(original, main);
        for (int index : List.of(1, 2)) {
            var expected = controlAt(template, index).getSdtPr();
            assertXmlEquals(expected, controlAt(document, index).getSdtPr(), expected.getTag().getVal());
        }
        for (var style : original.getStyleDefinitionsPart().getJaxbElement().getStyle()) {
            var actual = main.getStyleDefinitionsPart().getStyleById(style.getStyleId());
            assertXmlEquals(style, actual, style.getStyleId());
        }

        var section = main.getJaxbElement().getBody().getSectPr();
        assertXmlEquals(original.getJaxbElement().getBody().getSectPr(), section, "section properties");
        var refs = section.getEGHdrFtrReferences();
        var relationships = main.getRelationshipsPart();
        var headerId = refs.get(0).getId();
        var footerId = refs.get(1).getId();
        assertEquals(Namespaces.HEADER, relationships.getRelationshipByID(headerId).getType());
        assertEquals(Namespaces.FOOTER, relationships.getRelationshipByID(footerId).getType());
        var header = assertInstanceOf(HeaderPart.class, relationships.getPart(headerId));
        var footer = assertInstanceOf(FooterPart.class, relationships.getPart(footerId));
        var originalHeader = (HeaderPart) original.getRelationshipsPart().getPart(headerId);
        var originalFooter = (FooterPart) original.getRelationshipsPart().getPart(footerId);
        assertXmlEquals(originalHeader.getJaxbElement(), header.getJaxbElement(), "header");
        assertXmlEquals(originalFooter.getJaxbElement(), footer.getJaxbElement(), "footer");
    }

    private static void assertClausePreserved(MainDocumentPart original, MainDocumentPart main) throws Exception {
        var clause = assertInstanceOf(P.class, main.getContent().get(3));
        assertXmlEquals(original.getContent().get(3), clause, "numbered clause");
        var id = clause.getPPr().getNumPr().getNumId().getVal();
        var before = original.getNumberingDefinitionsPart().getJaxbElement();
        var after = main.getNumberingDefinitionsPart().getJaxbElement();
        var instance = numberingInstance(after, id);
        assertXmlEquals(numberingInstance(before, id), instance, "clause numbering instance");
        var abstractId = instance.getAbstractNumId().getVal();
        assertXmlEquals(abstractDefinition(before, abstractId), abstractDefinition(after, abstractId),
                "clause numbering definition");
    }

    private static void assertXmlEquals(Object expected, Object actual, String description) {
        assertNotNull(actual, description);
        var original = XmlUtils.marshaltoW3CDomDocument(expected).getDocumentElement();
        var current = XmlUtils.marshaltoW3CDomDocument(actual).getDocumentElement();
        if (!original.isEqualNode(current)) {
            assertEquals(XmlUtils.marshaltoString(expected), XmlUtils.marshaltoString(actual), description);
        }
    }

    private static void assertFilledContract(WordprocessingMLPackage template, WordprocessingMLPackage reopened,
                                             byte[] png) throws Exception {
        assertTemplatePreserved(template, reopened);
        assertTerms(reopened.getMainDocumentPart(), controlAt(reopened, 1).getSdtContent().getContent());
        assertPayments(reopened, controlAt(reopened, 2).getSdtContent().getContent(), png);
    }

    private static void assertTerms(MainDocumentPart main, List<Object> terms) throws Exception {
        assertEquals(List.of("Conditions de service", "Durée de six mois.", "Livrer le rapport mensuel.",
                "Corriger les anomalies.", "Annexe technique"), blockTexts(terms));
        assertEquals("Titre1", ((P) terms.get(0)).getPPr().getPStyle().getVal());
        var duration = (R) ((P) terms.get(1)).getContent().get(0);
        assertEquals("Durée", TextUtils.getText(duration));
        assertTrue(duration.getRPr().getB().isVal());
        assertPlainRemainder((P) terms.get(1));
        assertList(main, terms.subList(2, 4), NumberFormat.DECIMAL);

        var linkParagraph = (P) terms.get(4);
        assertEquals(1, linkParagraph.getContent().size());
        var link = assertInstanceOf(P.Hyperlink.class, XmlUtils.unwrap(linkParagraph.getContent().get(0)));
        assertEquals("Annexe technique", TextUtils.getText(link));
        var relationship = main.getRelationshipsPart().getRelationshipByID(link.getId());
        assertNotNull(relationship, link.getId());
        assertEquals(Namespaces.HYPERLINK, relationship.getType());
        assertEquals("External", relationship.getTargetMode());
        assertEquals("https://example.org/annexe", relationship.getTarget());
    }

    private static void assertPayments(WordprocessingMLPackage reopened, List<Object> payments, byte[] png)
            throws Exception {
        assertEquals(6, payments.size());
        assertEquals("Échéancier", TextUtils.getText(payments.get(0)));
        assertEquals("Titre1", ((P) payments.get(0)).getPPr().getPStyle().getVal());
        assertEquals("Virement sous trente jours.", TextUtils.getText(payments.get(1)));
        var transfer = (R) ((P) payments.get(1)).getContent().get(0);
        assertEquals("Virement", TextUtils.getText(transfer));
        assertTrue(transfer.getRPr().getI().isVal());
        assertPlainRemainder((P) payments.get(1));
        var table = assertInstanceOf(Tbl.class, XmlUtils.unwrap(payments.get(2)));
        assertEquals(3, table.getContent().size());
        assertEquals(List.of("Étape", "Montant"), rowTexts(table, 0));
        assertEquals(List.of("Commande", "400 EUR"), rowTexts(table, 1));
        assertEquals(List.of("Livraison", "600 EUR"), rowTexts(table, 2));
        var bullets = payments.subList(3, 5);
        assertEquals(List.of("Joindre la facture.", "Indiquer la référence."), blockTexts(bullets));
        assertList(reopened.getMainDocumentPart(), bullets, NumberFormat.BULLET);
        assertImage(reopened, payments.get(5), png);
    }

    private static void assertPlainRemainder(P paragraph) {
        var runs = paragraph.getContent();
        assertTrue(runs.size() > 1);
        for (Object item : runs.subList(1, runs.size())) {
            var run = assertInstanceOf(R.class, XmlUtils.unwrap(item));
            var properties = run.getRPr();
            if (properties == null) continue;
            assertFalse(properties.getB() != null && properties.getB().isVal(), () -> TextUtils.getText(run));
            assertFalse(properties.getI() != null && properties.getI().isVal(), () -> TextUtils.getText(run));
        }
    }

    private static List<String> blockTexts(List<Object> blocks) {
        return blocks.stream().map(XmlUtils::unwrap).map(TextUtils::getText).toList();
    }

    private static List<String> rowTexts(Tbl table, int index) {
        var row = assertInstanceOf(Tr.class, XmlUtils.unwrap(table.getContent().get(index)));
        return blockTexts(row.getContent());
    }

    private static void assertList(MainDocumentPart main, List<Object> items, NumberFormat format) throws Exception {
        var numbering = main.getNumberingDefinitionsPart().getJaxbElement();
        var id = ((P) items.get(0)).getPPr().getNumPr().getNumId().getVal();
        for (Object item : items) {
            var properties = assertInstanceOf(P.class, item).getPPr().getNumPr();
            assertEquals(id, properties.getNumId().getVal());
            assertEquals(BigInteger.ZERO, properties.getIlvl().getVal());
        }
        assertTrue(id.signum() > 0, "numId 0 suppresses numbering");
        var abstractId = numberingInstance(numbering, id).getAbstractNumId().getVal();
        var definition = abstractDefinition(numbering, abstractId);
        var levels = definition.getLvl().stream().filter(l -> BigInteger.ZERO.equals(l.getIlvl())).toList();
        assertEquals(1, levels.size(), "level 0 for abstractNumId " + abstractId);
        assertEquals(format, levels.get(0).getNumFmt().getVal());
    }

    private static Numbering.Num numberingInstance(Numbering numbering, BigInteger id) {
        var instances = numbering.getNum().stream().filter(n -> id.equals(n.getNumId())).toList();
        assertEquals(1, instances.size(), "numId " + id);
        return instances.get(0);
    }

    private static Numbering.AbstractNum abstractDefinition(Numbering numbering, BigInteger id) {
        var definitions = numbering.getAbstractNum().stream().filter(n -> id.equals(n.getAbstractNumId())).toList();
        assertEquals(1, definitions.size(), "abstractNumId " + id);
        return definitions.get(0);
    }
}
