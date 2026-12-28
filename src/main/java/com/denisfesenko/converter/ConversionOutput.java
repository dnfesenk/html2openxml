package com.denisfesenko.converter;

import com.denisfesenko.util.RunUtils;
import org.docx4j.XmlUtils;
import org.docx4j.openpackaging.packages.WordprocessingMLPackage;
import org.docx4j.wml.Body;
import org.docx4j.wml.P;

import java.util.List;

/** One traversal's block destination. Parts and relationships always belong to the supplied package. */
final class ConversionOutput implements AutoCloseable {
    // RunUtils and TableHandler receive only the package through the existing handler API.
    // docx4j user data is local to that package and is never serialized.
    private static final String KEY = RunUtils.class.getName();

    final WordprocessingMLPackage wordPackage;
    private final Body detached;
    private final Object previous;

    static ConversionOutput appendTo(WordprocessingMLPackage wordPackage) {
        return new ConversionOutput(wordPackage, null);
    }

    static ConversionOutput isolated(WordprocessingMLPackage wordPackage) {
        return new ConversionOutput(wordPackage, RunUtils.getObjectFactory().createBody());
    }

    private ConversionOutput(WordprocessingMLPackage wordPackage, Body detached) {
        this.wordPackage = wordPackage;
        this.detached = detached;
        previous = wordPackage.getUserData(KEY);
        // An append (including a table cell) must suspend any enclosing isolated target.
        if (previous != detached) wordPackage.setUserData(KEY, detached);
    }

    @Override
    public void close() {
        if (previous != detached) wordPackage.setUserData(KEY, previous);
    }

    List<Object> blocks() {
        if (detached != null) return detached.getContent();
        var main = wordPackage.getMainDocumentPart();
        // An image handler can report a document error before a main part exists.
        return main == null ? List.of() : main.getContent();
    }

    P lastParagraph() {
        List<Object> blocks = blocks();
        if (blocks.isEmpty()) return null;
        Object last = blocks.get(blocks.size() - 1);
        return last instanceof P ? (P) last : null;
    }

    /** Give direct package writes and RunUtils calls the same view for the duration of a custom handler. */
    void withHandlerBody(Runnable handler) {
        if (detached == null) {
            handler.run();
            return;
        }
        var main = wordPackage.getMainDocumentPart();
        main.getContent(); // Materialize the document and body for a lazily loaded part.
        var document = main.getJaxbElement();
        Body original = document.getBody();
        // Reentrant image and table handlers need page dimensions. Do not share mutable section properties.
        if (detached.getSectPr() == null && original.getSectPr() != null) {
            detached.setSectPr(XmlUtils.deepCopy(original.getSectPr()));
        }
        document.setBody(detached);
        try {
            handler.run();
        } finally {
            document.setBody(original);
            detached.setParent(null);
            if (main.getJaxbElement() != document) main.setJaxbElement(document);
        }
    }
}
