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
    private final WordprocessingMLPackage target;
    private final DocumentModel model;
    private final List<SectionWrapper> sections;
    private final SectPr first;

    public SectionLayout(WordprocessingMLPackage target) {
        this.target = target;
        model = withDefaultWidths(target::getDocumentModel);
        sections = model.getSections();
        // The cache may predate a newly added body section. A lone paragraph
        // section is authoritative only when there is no body section.
        var last = target.getMainDocumentPart().getJaxbElement().getBody().getSectPr();
        first = sections.isEmpty() || (sections.size() == 1 && last != null)
                ? last : sections.get(0).getSectPr();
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
            var finder = new SectPrFinder(main);
            new TraversalUtil(root, finder);
            var settings = finder.getOrderedSectPrList();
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
        var dimensions = !sections.isEmpty() && sections.get(0).getSectPr() == first
                ? sections.get(0).getPageDimensions() : new PageDimensions(first);
        return dimensions.getWritableWidthTwips();
    }

    public void restoreAfterCallback() {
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
