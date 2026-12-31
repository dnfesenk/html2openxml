package com.denisfesenko.internal;

import com.denisfesenko.util.RunUtils;
import org.docx4j.TraversalUtil;
import org.docx4j.XmlUtils;
import org.docx4j.finders.SectPrFinder;
import org.docx4j.model.structure.DocumentModel;
import org.docx4j.model.structure.PageDimensions;
import org.docx4j.model.structure.SectionWrapper;
import org.docx4j.openpackaging.packages.WordprocessingMLPackage;
import org.docx4j.wml.Body;
import org.docx4j.wml.SectPr;

import java.util.List;
import java.util.function.Supplier;

/**
 * First-section settings shared by layout and temporary handler bodies.
 * @hidden
 */
public final class SectionLayout {
    // The output destination can change during a nested conversion while the
    // main part still holds the enclosing callback's temporary body.
    private static final String CALLBACK_KEY = SectionLayout.class.getName() + ".callback";

    private final WordprocessingMLPackage target;
    private final Object enclosingCallback;
    private final DocumentModel model;
    private final List<SectionWrapper> sections;
    private final SectPr first;

    public SectionLayout(WordprocessingMLPackage target) {
        this.target = target;
        enclosingCallback = target.getUserData(CALLBACK_KEY);
        model = withDefaultWidths(target::getDocumentModel);
        sections = model.getSections();
        var last = target.getMainDocumentPart().getJaxbElement().getBody().getSectPr();
        if (enclosingCallback instanceof SectionLayout) {
            // The temporary body carries the first section. Its paragraphs and
            // even a model refreshed here can contain fragment section breaks.
            first = last != null ? last : ((SectionLayout) enclosingCallback).first;
            return;
        }
        // A failed refresh can leave just the first paragraph section or no
        // sections at all. A body section may also have been added since then.
        var cached = sections.isEmpty() ? null : sections.get(0).getSectPr();
        first = sections.size() < 2 && last != null && last != cached
                ? orderedSections().get(0) : cached;
    }

    // docx4j computes all writable widths when building the model. If any are
    // missing, retry with just the ordered sections, before a callback can
    // cause docx4j to cache a model of its temporary body instead.
    private DocumentModel withDefaultWidths(Supplier<DocumentModel> build) {
        try {
            return build.get();
        } catch (NullPointerException failure) {
            var main = target.getMainDocumentPart();
            if (main == null) throw failure;
            var root = main.getJaxbElement();
            var settings = orderedSections();
            if (settings.stream().noneMatch(SectionLayout::missingWidth)) throw failure;

            var original = root.getBody();
            try {
                root.setBody(layoutBody(settings));
                var result = build.get();
                // Keep the computed page dimensions but expose the live settings.
                for (int i = 0; i < settings.size(); i++) {
                    result.getSections().get(i).setSectPr(settings.get(i));
                }
                return result;
            } finally {
                root.setBody(original);
            }
        }
    }

    private List<SectPr> orderedSections() {
        var main = target.getMainDocumentPart();
        var finder = new SectPrFinder(main);
        new TraversalUtil(main.getJaxbElement(), finder);
        return finder.getOrderedSectPrList();
    }

    // One paragraph per section preserves docx4j's traversal order without
    // copying document content or writing defaults into the original settings.
    private static Body layoutBody(List<SectPr> settings) {
        var factory = RunUtils.getObjectFactory();
        var body = factory.createBody();
        var defaultWidth = new PageDimensions().getPgSz().getW();
        for (var section : settings) {
            if (missingWidth(section)) {
                section = XmlUtils.deepCopy(section);
                section.getPgSz().setW(defaultWidth);
            }
            var paragraph = factory.createP();
            paragraph.setPPr(factory.createPPr());
            paragraph.getPPr().setSectPr(section);
            body.getContent().add(paragraph);
        }
        return body;
    }

    private static boolean missingWidth(SectPr section) {
        return section.getPgSz() != null && section.getPgSz().getW() == null;
    }

    public SectPr firstSection() {
        return first;
    }

    public int writableWidthTwips() {
        if (first == null) return new PageDimensions().getWritableWidthTwips();
        if (missingWidth(first)) {
            // Default just the paper size, retaining the section's margins and gutter.
            return new PageDimensions(null, first.getPgMar()).getWritableWidthTwips();
        }
        // Cached dimensions can still refer to the fallback copy after the caller supplies a width.
        return new PageDimensions(first).getWritableWidthTwips();
    }

    public void beforeCallback() {
        target.setUserData(CALLBACK_KEY, this);
    }

    public void restoreAfterCallback() {
        target.setUserData(CALLBACK_KEY, enclosingCallback);
        // refresh() replaces the section list. Rescan only if the callback
        // rebuilt the model against the temporary document.
        if (model.getSections() != sections) {
            withDefaultWidths(() -> {
                model.refresh();
                return model;
            });
        }
    }
}
