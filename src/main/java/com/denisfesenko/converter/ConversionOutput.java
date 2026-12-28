package com.denisfesenko.converter;

import com.denisfesenko.util.ConverterUtils;
import com.denisfesenko.util.RunUtils;
import org.docx4j.XmlUtils;
import org.docx4j.openpackaging.packages.WordprocessingMLPackage;
import org.docx4j.openpackaging.parts.relationships.Namespaces;
import org.docx4j.wml.Body;
import org.docx4j.wml.ContentAccessor;
import org.docx4j.wml.P;

import java.util.List;

/** One traversal's block destination. Parts and relationships always belong to the supplied package. */
final class ConversionOutput implements ContentAccessor, AutoCloseable {
    // Keep this key in sync with RunUtils.OUTPUT_KEY. The bridge is suspended
    // during direct package writes, so a custom handler cannot redirect subsequent output.
    private static final String KEY = RunUtils.class.getName() + ".output";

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
        if (detached != null || previous != null) wordPackage.setUserData(KEY, this);
    }

    @Override
    public void close() {
        if (detached != null || previous != null) wordPackage.setUserData(KEY, previous);
    }

    @Override
    public List<Object> getContent() {
        return detached != null ? detached.getContent() : wordPackage.getMainDocumentPart().getContent();
    }

    int blockCount() {
        // Allow the handler to report its own validation errors before requiring a main part.
        if (detached == null && wordPackage.getMainDocumentPart() == null) return 0;
        return getContent().size();
    }

    P lastParagraph() {
        int count = blockCount();
        if (count == 0) return null;
        Object last = getContent().get(count - 1);
        return last instanceof P ? (P) last : null;
    }

    /** Give direct package writes and RunUtils calls the same view, even if a handler replaces the JAXB tree. */
    void withHandlerBody(Runnable handler) {
        var main = wordPackage.getMainDocumentPart();
        if (detached == null || main == null) {
            handler.run();
            return;
        }

        main.getContent(); // Materialize the document and body for a lazily loaded part.
        // docx4j caches sections on first access. Bind the model to the original page dimensions.
        var model = wordPackage.getDocumentModel();
        var sections = model.getSections();
        var original = main.getJaxbElement();
        var section = original.getBody().getSectPr();
        detached.setSectPr(section == null ? null : XmlUtils.deepCopy(section));

        var temporary = RunUtils.getObjectFactory().createDocument();
        temporary.setBody(detached);
        wordPackage.setUserData(KEY, null);
        try {
            // Setting the root also invalidates the XPath binder for the previous document.
            main.setJaxbElement(temporary);
            handler.run();
            if (wordPackage.getMainDocumentPart() != main) {
                throw new IllegalStateException("A handler cannot replace the main document part during isolated rendering");
            }
            // XPath itself can rebuild the tree. Keep the final blocks in the stable output list.
            var content = main.getContent();
            if (content != detached.getContent()) {
                ConverterUtils.replaceListContent(detached.getContent(), content);
            }
        } finally {
            wordPackage.setUserData(KEY, this);
            main.setJaxbElement(original);
            // Returned blocks must not keep a temporary document alive through their parent chain.
            detached.setParent(null);
            detached.setSectPr(null);
            if (wordPackage.getMainDocumentPart() != main) {
                wordPackage.setPartShortcut(main, Namespaces.DOCUMENT);
            }
            // docx4j refresh() replaces the section list. Only rescan the restored document
            // if the handler rebuilt the model against the temporary body.
            if (model.getSections() != sections) model.refresh();
        }
    }
}
