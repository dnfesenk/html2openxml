package com.denisfesenko.converter;

import org.docx4j.XmlUtils;
import org.docx4j.dml.wordprocessingDrawing.Inline;
import org.docx4j.openpackaging.packages.WordprocessingMLPackage;
import org.docx4j.openpackaging.parts.WordprocessingML.BinaryPartAbstractImage;
import org.docx4j.openpackaging.parts.relationships.Namespaces;
import org.docx4j.wml.Drawing;
import org.docx4j.wml.P;
import org.docx4j.wml.R;

import javax.imageio.ImageIO;
import java.awt.image.BufferedImage;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;

import static org.junit.jupiter.api.Assertions.*;

final class DocxTestSupport {
    private DocxTestSupport() {}

    static byte[] smallPng() throws Exception {
        var bytes = new ByteArrayOutputStream();
        assertTrue(ImageIO.write(new BufferedImage(2, 2, BufferedImage.TYPE_INT_RGB), "png", bytes));
        return bytes.toByteArray();
    }

    static WordprocessingMLPackage roundTrip(WordprocessingMLPackage target) throws Exception {
        var saved = new ByteArrayOutputStream();
        target.save(saved);
        return WordprocessingMLPackage.load(new ByteArrayInputStream(saved.toByteArray()));
    }

    static void assertImage(WordprocessingMLPackage reopened, Object block, byte[] expected) {
        var paragraph = assertInstanceOf(P.class, XmlUtils.unwrap(block));
        assertEquals(1, paragraph.getContent().size());
        var run = assertInstanceOf(R.class, XmlUtils.unwrap(paragraph.getContent().get(0)));
        assertEquals(1, run.getContent().size());
        var drawing = assertInstanceOf(Drawing.class, XmlUtils.unwrap(run.getContent().get(0)));
        assertEquals(1, drawing.getAnchorOrInline().size());
        var inline = assertInstanceOf(Inline.class, drawing.getAnchorOrInline().get(0));
        var id = inline.getGraphic().getGraphicData().getPic().getBlipFill().getBlip().getEmbed();
        var relationships = reopened.getMainDocumentPart().getRelationshipsPart();
        var relationship = relationships.getRelationshipByID(id);
        assertNotNull(relationship, id);
        assertEquals(Namespaces.IMAGE, relationship.getType());
        assertNotEquals("External", relationship.getTargetMode());
        var image = assertInstanceOf(BinaryPartAbstractImage.class, relationships.getPart(relationship));
        assertEquals("image/png", image.getContentType());
        assertArrayEquals(expected, BinaryPartAbstractImage.getImage(reopened, inline.getGraphic()));
    }
}
