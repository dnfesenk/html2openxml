package com.denisfesenko.handler;

import com.denisfesenko.util.RunUtils;
import org.docx4j.model.structure.PageDimensions;
import org.docx4j.openpackaging.packages.WordprocessingMLPackage;
import org.docx4j.openpackaging.parts.WordprocessingML.MainDocumentPart;

/** Access to the current conversion destination and its page layout. */
final class HandlerContext {
    // See RunUtils.OUTPUT_KEY and ConversionOutput.
    static final String OUTPUT_KEY = RunUtils.class.getName() + ".output";

    private HandlerContext() { }

    static int writableWidthTwips(WordprocessingMLPackage target) {
        var main = target.getMainDocumentPart();
        // A direct handler call can bypass the converter's check for a cleared root.
        // Do not let getContent() reload the saved document into a callback.
        Object output = target.getUserData(OUTPUT_KEY);
        if (output instanceof MainDocumentPart && !((MainDocumentPart) output).isUnmarshalled()) {
            throw new IllegalStateException("A handler cleared the document root");
        }
        // docx4j needs a document and body before it can build the section model.
        if (main != null && (!main.isUnmarshalled() || main.getJaxbElement().getBody() == null)) {
            main.getContent();
        }
        var sections = target.getDocumentModel().getSections();
        var dimensions = sections.isEmpty() ? new PageDimensions() : sections.get(0).getPageDimensions();
        return dimensions.getWritableWidthTwips();
    }
}
