import org.docx4j.jaxb.Context;
import org.docx4j.model.structure.PageSizePaper;
import org.docx4j.openpackaging.packages.WordprocessingMLPackage;
import org.docx4j.openpackaging.parts.WordprocessingML.FooterPart;
import org.docx4j.openpackaging.parts.WordprocessingML.HeaderPart;
import org.docx4j.openpackaging.parts.WordprocessingML.MainDocumentPart;
import org.docx4j.wml.*;

import java.math.BigInteger;
import java.nio.file.Path;

/** Build the blank agreement once. Skip this step when using a template made in Word. */
public class CreateTemplate {
    private static final String NAVY = "17354D";
    private static final String TEAL = "116B65";
    private static final String SLATE = "455D70";

    public static void main(String[] args) throws Exception {
        if (args.length != 1) throw new IllegalArgumentException("Usage: CreateTemplate <directory>");
        var document = WordprocessingMLPackage.createPackage(PageSizePaper.A4, false);
        var main = document.getMainDocumentPart();
        var section = main.getJaxbElement().getBody().getSectPr();
        section.getPgMar().setLeft(BigInteger.valueOf(1260));
        section.getPgMar().setRight(BigInteger.valueOf(1260));
        addLetterhead(main, section);

        customizeStyles(main);

        var body = main.getContent();
        body.add(paragraph("Lighting survey agreement", font(NAVY, 24, true), 0, 8));
        main.addParagraphOfText("Effective 3 March 2026, Linden Retail Ltd (Linden) engages Northbank Studio Ltd "
                + "(Northbank) to prepare a lighting retrofit plan for its two stores.");
        body.add(control(101, "contract_terms", "Service terms", "[Insert service terms]"));
        body.add(control(102, "payment_schedule", "Fees and dates", "[Insert payment schedule]"));

        main.addStyledParagraphOfText("Heading1", "Signatures");
        var parties = columns("Northbank Studio Ltd", "Linden Retail Ltd", font(NAVY, 11, true), 0);
        var lines = columns("____________________________", "____________________________", font(SLATE, 11, false), 18);
        parties.getPPr().setKeepNext(new BooleanDefaultTrue());
        lines.getPPr().setKeepNext(new BooleanDefaultTrue());
        body.add(parties);
        body.add(lines);
        body.add(columns("Director   /   Date", "Operations manager   /   Date", font(SLATE, 9, false), 0));

        document.save(Path.of(args[0], "template.docx").toFile());
    }

    private static void customizeStyles(MainDocumentPart main) {
        var styles = main.getStyleDefinitionsPart();
        // Leave Normal's spacing unset so TableGrid can control the spacing in cells.
        var defaults = styles.getJaxbElement().getDocDefaults().getPPrDefault().getPPr().getSpacing();
        defaults.setBefore(BigInteger.valueOf(80));
        defaults.setAfter(BigInteger.valueOf(120));

        var normal = styles.getStyleById("Normal");
        normal.setRPr(font(NAVY, 11, false));
        normal.getRPr().setRFonts(new RFonts());
        normal.getRPr().getRFonts().setAscii("Arial");
        normal.getRPr().getRFonts().setHAnsi("Arial");

        var heading = styles.getStyleById("Heading1");
        heading.setRPr(font(TEAL, 14, true));
        heading.getPPr().setSpacing(spacing(14, 5).getSpacing());

        var grid = styles.getStyleById("TableGrid");
        var lines = new TblBorders();
        lines.setTop(rule(TEAL, 6));
        lines.setInsideH(rule("C7D8D9", 4));
        lines.setBottom(rule(TEAL, 6));
        grid.getTblPr().setTblBorders(lines);
        grid.setPPr(spacing(4, 4));
    }

    private static SdtBlock control(int id, String tag, String title, String prompt) {
        var factory = Context.getWmlObjectFactory();
        var properties = new SdtPr();
        var alias = new SdtPr.Alias();
        alias.setVal(title);
        properties.getRPrOrAliasOrLock().add(factory.createSdtPrAlias(alias));
        properties.setId(new Id());
        properties.getId().setVal(BigInteger.valueOf(id));
        properties.setTag(new Tag());
        properties.getTag().setVal(tag);
        properties.getRPrOrAliasOrLock().add(factory.createSdtPrRichText(new SdtPr.RichText()));

        var block = new SdtBlock();
        block.setSdtPr(properties);
        block.setSdtContent(new SdtContentBlock());
        block.getSdtContent().getContent().add(paragraph(prompt, font(SLATE, 11, false), 16, 16));
        return block;
    }

    private static void addLetterhead(MainDocumentPart main, SectPr section) throws Exception {
        var header = new HeaderPart();
        header.setJaxbElement(new Hdr());
        var brand = paragraph("NORTHBANK   /   STUDIO", font(TEAL, 12, true), 0, 6);
        var rule = rule(TEAL, 10);
        rule.setSpace(BigInteger.valueOf(5));
        brand.getPPr().setPBdr(new PPrBase.PBdr());
        brand.getPPr().getPBdr().setBottom(rule);
        header.getJaxbElement().getContent().add(brand);
        var headerRef = new HeaderReference();
        headerRef.setType(HdrFtrRef.DEFAULT);
        headerRef.setId(main.addTargetPart(header).getId());
        section.getEGHdrFtrReferences().add(headerRef);

        var footer = new FooterPart();
        footer.setJaxbElement(new Ftr());
        footer.getJaxbElement().getContent().add(columns(
                "NS–026   /   Linden Retail Ltd", "CONFIDENTIAL", font(SLATE, 9, true), 0));
        var footerRef = new FooterReference();
        footerRef.setType(HdrFtrRef.DEFAULT);
        footerRef.setId(main.addTargetPart(footer).getId());
        section.getEGHdrFtrReferences().add(footerRef);
    }

    private static CTBorder rule(String color, int width) {
        var border = new CTBorder();
        border.setVal(STBorder.SINGLE);
        border.setColor(color);
        border.setSz(BigInteger.valueOf(width));
        return border;
    }

    private static RPr font(String color, int points, boolean bold) {
        var font = new RPr();
        font.setColor(new Color());
        font.getColor().setVal(color);
        font.setSz(new HpsMeasure());
        font.getSz().setVal(BigInteger.valueOf(2L * points));
        if (bold) font.setB(new BooleanDefaultTrue());
        return font;
    }

    private static PPr spacing(int before, int after) {
        var properties = new PPr();
        properties.setSpacing(new PPrBase.Spacing());
        properties.getSpacing().setBefore(BigInteger.valueOf(20L * before));
        properties.getSpacing().setAfter(BigInteger.valueOf(20L * after));
        return properties;
    }

    private static P paragraph(String text, RPr font, int before, int after) {
        var paragraph = new P();
        paragraph.setPPr(spacing(before, after));
        var run = new R();
        run.setRPr(font);
        var label = new Text();
        label.setValue(text);
        run.getContent().add(label);
        paragraph.getContent().add(run);
        return paragraph;
    }

    private static P columns(String left, String right, RPr font, int before) {
        var paragraph = paragraph(left, font, before, 2);
        var stop = new CTTabStop();
        stop.setVal(STTabJc.LEFT);
        stop.setPos(BigInteger.valueOf(4950));
        paragraph.getPPr().setTabs(new Tabs());
        paragraph.getPPr().getTabs().getTab().add(stop);
        var run = (R) paragraph.getContent().get(0);
        run.getContent().add(new R.Tab());
        var label = new Text();
        label.setValue(right);
        run.getContent().add(label);
        return paragraph;
    }
}
