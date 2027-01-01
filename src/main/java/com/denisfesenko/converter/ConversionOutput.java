package com.denisfesenko.converter;

import com.denisfesenko.internal.SectionLayout;
import com.denisfesenko.util.ConverterUtils;
import com.denisfesenko.util.RunUtils;
import org.docx4j.XmlUtils;
import org.docx4j.jaxb.McSourceBindings;
import org.docx4j.openpackaging.packages.WordprocessingMLPackage;
import org.docx4j.openpackaging.parts.WordprocessingML.MainDocumentPart;
import org.docx4j.openpackaging.parts.relationships.Namespaces;
import org.docx4j.wml.Body;
import org.docx4j.wml.CTBackground;
import org.docx4j.wml.ContentAccessor;
import org.docx4j.wml.P;
import org.docx4j.wml.Tc;

import java.util.Arrays;
import java.util.List;
import java.util.Objects;

/** One traversal's block destination. Parts and relationships always belong to the supplied package. */
final class ConversionOutput implements ContentAccessor, AutoCloseable {
    // See RunUtils.OUTPUT_KEY and HandlerContext. A Tc requests cell rendering,
    // a ConversionOutput scopes traversal, and a MainDocumentPart scopes direct writes.
    private static final String KEY = RunUtils.class.getName() + ".output";
    // KEY changes for each cell and callback. Keep the enclosing fragment visible across both.
    private static final String FRAGMENT_KEY = ConversionOutput.class.getName() + ".fragment";

    final WordprocessingMLPackage wordPackage;
    private final Body detached;
    private final Object previous;
    private final Object previousFragment;
    private Object detachedTree;

    static Tc pendingCell(WordprocessingMLPackage wordPackage) {
        Object output = wordPackage == null ? null : wordPackage.getUserData(KEY);
        return output instanceof Tc ? (Tc) output : null;
    }

    static ConversionOutput appendTo(WordprocessingMLPackage wordPackage) {
        return new ConversionOutput(wordPackage, null);
    }

    static ConversionOutput isolated(WordprocessingMLPackage wordPackage) {
        return new ConversionOutput(wordPackage, RunUtils.getObjectFactory().createBody());
    }

    private ConversionOutput(WordprocessingMLPackage wordPackage, Body detached) {
        this.wordPackage = wordPackage;
        this.detached = detached;
        previous = wordPackage == null ? null : wordPackage.getUserData(KEY);
        // A cell handler or converter override can reenter after clearing the
        // root. Check before traversal can trigger a reload from the saved DOCX.
        if (previous instanceof MainDocumentPart) checkHandlerDocument((MainDocumentPart) previous);
        if (isFragment()) {
            previousFragment = wordPackage.getUserData(FRAGMENT_KEY);
            wordPackage.setUserData(FRAGMENT_KEY, this);
        } else {
            previousFragment = null;
        }
        if (detached != null || (previous != null && !(previous instanceof MainDocumentPart))) {
            wordPackage.setUserData(KEY, this);
        }
    }

    @Override
    public void close() {
        if (isFragment()) wordPackage.setUserData(FRAGMENT_KEY, previousFragment);
        if (detached != null || previous != null) wordPackage.setUserData(KEY, previous);
        if (detached == null && previous instanceof MainDocumentPart) {
            // An override resuming after super.convert() must see paragraphs added
            // since its own XPath query or the last handler's. Never reload a cleared root.
            var main = (MainDocumentPart) previous;
            if (main.isUnmarshalled()) main.setJaxbElement(main.getJaxbElement());
        }
    }

    @Override
    public List<Object> getContent() {
        return detached != null ? detached.getContent() : wordPackage.getMainDocumentPart().getContent();
    }

    private boolean isFragment() {
        return detached != null && !(previous instanceof Tc);
    }

    private int blockCount() {
        // Allow the handler to report its own validation errors before requiring a main part.
        if (detached == null && wordPackage.getMainDocumentPart() == null) return 0;
        return getContent().size();
    }

    P lastParagraph() {
        var content = getContent();
        return paragraphAt(content, content.size() - 1);
    }

    private static P paragraphAt(List<Object> content, int index) {
        if (index < 0 || index >= content.size()) return null;
        Object block = content.get(index);
        return block instanceof P ? (P) block : null;
    }

    private Object tree() {
        if (detached != null) return detachedTree;
        var main = wordPackage.getMainDocumentPart();
        return main == null ? null : main.getContent();
    }

    /** A handler can replace a paragraph in place, or XPath can rebuild the entire JAXB tree. */
    final class ParagraphPosition {
        final int blocks = blockCount();
        private final P paragraph = blocks == 0 ? null : lastParagraph();
        private final Object originalTree = tree();
        final int inlines = paragraph == null ? 0 : paragraph.getContent().size();

        boolean rebuilt() {
            return originalTree != tree();
        }

        /** Earlier blocks can move or disappear. Only a rebuilt tree invalidates the original reference. */
        P live() {
            return paragraph != null && rebuilt() ? paragraphAt(getContent(), blocks - 1) : paragraph;
        }

        boolean matches(P current) {
            if (current == paragraph) return true;
            // After a rebuild, assume the handler preserved existing blocks at their positions.
            return paragraph != null && current != null && rebuilt() && blocks == blockCount();
        }

        int startOfNewContent(P current) {
            return matches(current) ? inlines : 0;
        }
    }

    ParagraphPosition position() {
        return new ParagraphPosition();
    }

    /** Give direct package writes and RunUtils calls the same view, even if a handler replaces the JAXB tree. */
    void withHandlerBody(Runnable handler) {
        if (detached == null) {
            var main = previous instanceof MainDocumentPart ? (MainDocumentPart) previous : null;
            if (main != null) {
                // A previous callback may have bound the cell before later paragraphs were added.
                checkHandlerDocument(main);
                main.setJaxbElement(main.getJaxbElement());
            }
            handler.run();
            if (main != null) checkHandlerDocument(main);
            return;
        }
        var main = wordPackage.getMainDocumentPart();
        if (main == null) {
            handler.run();
            checkHandlerDocument(main);
            return;
        }

        main.getContent(); // Materialize the document and body for a lazily loaded part.
        // docx4j caches sections on first access. Bind the model to the original page dimensions.
        var layout = new SectionLayout(wordPackage);
        var original = main.getJaxbElement();
        var section = layout.firstSection();
        detached.setSectPr(section == null ? null : XmlUtils.deepCopy(section));

        var temporary = RunUtils.getObjectFactory().createDocument();
        temporary.setBody(detached);
        // Only cells appended by convert may propagate edits to document metadata.
        boolean commitMetadata = previous instanceof Tc
                && !(wordPackage.getUserData(FRAGMENT_KEY) instanceof ConversionOutput);
        var ignorable = original.getIgnorable();
        var bindings = McSourceBindings.of(original);
        var background = commitMetadata ? backgroundValues(original.getBackground()) : null;
        temporary.setIgnorable(ignorable);
        if (bindings != null) McSourceBindings.set(temporary, bindings);
        if (original.getBackground() != null) temporary.setBackground(XmlUtils.deepCopy(original.getBackground()));
        wordPackage.setUserData(KEY, main);
        layout.beforeCallback();
        try {
            // Setting the root also invalidates the XPath binder for the previous document.
            main.setJaxbElement(temporary);
            handler.run();
            checkHandlerDocument(main);
            // XPath itself can rebuild the tree. Keep the final blocks in the stable output list.
            var content = main.getContent();
            if (content != detached.getContent()) {
                ConverterUtils.replaceListContent(detached.getContent(), content);
                detachedTree = new Object();
            }
            if (commitMetadata) {
                var current = main.getJaxbElement();
                // docx4j stores namespace declarations separately from the prefix list.
                var currentBindings = McSourceBindings.of(current);
                if (!Objects.equals(ignorable, current.getIgnorable()) || !Objects.equals(bindings, currentBindings)) {
                    original.setIgnorable(current.getIgnorable());
                    McSourceBindings.set(original, currentBindings);
                }
                if (!Objects.equals(background, backgroundValues(current.getBackground()))) {
                    original.setBackground(current.getBackground());
                    if (original.getBackground() != null) original.getBackground().setParent(original);
                }
            }
        } finally {
            wordPackage.setUserData(KEY, this);
            if (wordPackage.getMainDocumentPart() != main) wordPackage.setPartShortcut(main, Namespaces.DOCUMENT);
            main.setJaxbElement(original);
            // Returned blocks must not keep a temporary document alive through their parent chain.
            detached.setParent(null);
            detached.setSectPr(null);
            layout.restoreAfterCallback();
        }
    }

    // Picture elements have identity equality and can be edited in place. Snapshot their
    // XML without serializing the body or paying that cost for plain color backgrounds.
    private static List<?> backgroundValues(CTBackground background) {
        if (background == null) return null;
        if (!background.getAnyAndAny().isEmpty()) {
            var document = RunUtils.getObjectFactory().createDocument();
            document.setBackground(background);
            return List.of(XmlUtils.marshaltoString(document));
        }
        return Arrays.asList(background.getColor(), background.getThemeColor(), background.getThemeTint(),
                background.getThemeShade());
    }

    private void checkHandlerDocument(MainDocumentPart main) {
        if (wordPackage.getMainDocumentPart() != main) {
            throw new IllegalStateException("A handler added or replaced the main document part. Discard the package.");
        }
        // The traversal can read the current paragraph as soon as the handler
        // returns. getContent() would silently reload the stored document.
        if (main != null && !main.isUnmarshalled()) {
            throw new IllegalStateException("A handler cleared the document root");
        }
    }
}
