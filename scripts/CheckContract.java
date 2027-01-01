import org.docx4j.XmlUtils;
import org.docx4j.openpackaging.packages.WordprocessingMLPackage;
import org.docx4j.openpackaging.parts.WordprocessingML.FooterPart;
import org.docx4j.openpackaging.parts.WordprocessingML.HeaderPart;
import org.docx4j.openpackaging.parts.WordprocessingML.MainDocumentPart;
import org.docx4j.openpackaging.parts.relationships.Namespaces;
import org.docx4j.wml.P;
import org.jsoup.Jsoup;
import org.w3c.dom.Element;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;

import static org.docx4j.openpackaging.parts.relationships.Namespaces.NS_WORD12;
import static org.docx4j.openpackaging.parts.relationships.Namespaces.RELATIONSHIPS_OFFICEDOC;

/** Reopen both files with the same runtime dependencies as the example. */
public class CheckContract {
    public static void main(String[] args) throws Exception {
        var original = WordprocessingMLPackage.load(Path.of(args[0], "template.docx").toFile()).getMainDocumentPart();
        var filled = WordprocessingMLPackage.load(Path.of(args[0], "contract.docx").toFile()).getMainDocumentPart();
        var after = xml(filled.getJaxbElement());
        var body = one(after, "body");
        require(body.getChildNodes().getLength() == 9, "Expected title, introduction, two controls, signatures and layout");
        require(body.getChildNodes().item(1).getTextContent().startsWith("Effective 3 March"), "Missing introduction");
        var signatures = (Element) body.getChildNodes().item(4);
        require(signatures.getTextContent().equals("Signatures")
                && "Heading1".equals(one(signatures, "pStyle").getAttributeNS(NS_WORD12, "val")),
                "Expected a Signatures heading");
        for (int index : new int[]{5, 6}) {
            var row = (P) XmlUtils.unwrap(filled.getContent().get(index));
            var keepNext = row.getPPr().getKeepNext();
            require(keepNext != null && keepNext.isVal(), "Signature row must stay with the next paragraph");
        }

        var terms = checkControl(body, 2, "contract_terms", "terms.html");
        var payments = checkControl(body, 3, "payment_schedule", "payments.html");
        require(terms.getElementsByTagNameNS(NS_WORD12, "numPr").getLength() == 4, "Expected four numbered clauses");
        require(one(payments, "tbl").getElementsByTagNameNS(NS_WORD12, "tr").getLength() == 5,
                "Expected a header, three milestones and a total");
        var link = one(terms, "hyperlink");
        var rel = filled.getRelationshipsPart().getRelationshipByID(link.getAttributeNS(RELATIONSHIPS_OFFICEDOC, "id"));
        require(rel != null && Namespaces.HYPERLINK.equals(rel.getType()) && "External".equals(rel.getTargetMode())
                && "https://example.org/survey".equals(rel.getTarget()), "Invalid site checklist hyperlink");

        compareTemplate(original, filled, after);
    }

    private static void compareTemplate(MainDocumentPart original, MainDocumentPart filled, Element after)
            throws Exception {
        var before = xml(original.getJaxbElement());
        // Ignore only the two replaced contents. Compare control properties and all surrounding XML.
        for (var document : new Element[]{before, after}) {
            var contents = document.getElementsByTagNameNS(NS_WORD12, "sdtContent");
            require(contents.getLength() == 2, "Expected exactly two controls");
            contents.item(0).setTextContent("");
            contents.item(1).setTextContent("");
        }
        require(before.isEqualNode(after), "Template changed outside the replacements");
        for (String id : new String[]{"Normal", "Heading1", "TableGrid"}) {
            var style = original.getStyleDefinitionsPart().getStyleById(id);
            var saved = filled.getStyleDefinitionsPart().getStyleById(id);
            require(saved != null && xml(style).isEqualNode(xml(saved)), "Template style changed: " + id);
        }

        var section = one(after, "sectPr");
        String header = one(section, "headerReference").getAttributeNS(RELATIONSHIPS_OFFICEDOC, "id");
        String footer = one(section, "footerReference").getAttributeNS(RELATIONSHIPS_OFFICEDOC, "id");
        var oldParts = original.getRelationshipsPart();
        var parts = filled.getRelationshipsPart();
        var brand = xml(((HeaderPart) parts.getPart(header)).getJaxbElement());
        var reference = xml(((FooterPart) parts.getPart(footer)).getJaxbElement());
        require(brand.getTextContent().contains("NORTHBANK")
                && brand.isEqualNode(xml(((HeaderPart) oldParts.getPart(header)).getJaxbElement())), "Header changed");
        require(reference.getTextContent().contains("CONFIDENTIAL")
                && reference.isEqualNode(xml(((FooterPart) oldParts.getPart(footer)).getJaxbElement())), "Footer changed");
    }

    private static Element checkControl(Element body, int index, String tag, String filename) throws Exception {
        var control = (Element) body.getChildNodes().item(index);
        require("sdt".equals(control.getLocalName()) && tag.equals(one(control, "tag").getAttributeNS(NS_WORD12, "val")),
                "Expected block control " + tag + " at body index " + index);
        one(control, "richText");
        var content = one(control, "sdtContent");
        var html = Jsoup.parse(Files.readString(Path.of("examples/contract", filename)));
        // Each heading, paragraph, list item and table cell in these inputs produces one Word paragraph.
        var expected = html.select("h1, p, li, th, td").eachText();
        var styles = content.getElementsByTagNameNS(NS_WORD12, "pStyle");
        require(styles.getLength() == html.select("h1").size(), "Unexpected heading count in " + tag);
        for (int i = 0; i < styles.getLength(); i++) {
            require("Heading1".equals(((Element) styles.item(i)).getAttributeNS(NS_WORD12, "val")),
                    "Expected the template heading style in " + tag);
        }
        var actual = new ArrayList<String>();
        var paragraphs = content.getElementsByTagNameNS(NS_WORD12, "p");
        for (int i = 0; i < paragraphs.getLength(); i++) {
            actual.add(paragraphs.item(i).getTextContent());
        }
        require(expected.equals(actual), "Expected " + filename + " exactly once in " + tag + ", got " + actual);
        return content;
    }

    private static Element one(Element parent, String name) {
        var nodes = parent.getElementsByTagNameNS(NS_WORD12, name);
        require(nodes.getLength() == 1, "Expected one w:" + name + " in " + parent.getNodeName());
        return (Element) nodes.item(0);
    }

    private static Element xml(Object value) {
        return XmlUtils.marshaltoW3CDomDocument(value).getDocumentElement();
    }

    private static void require(boolean condition, String message) {
        if (!condition) throw new AssertionError(message);
    }
}
