package com.denisfesenko.internal;

import org.docx4j.TraversalUtil;
import org.docx4j.finders.SectPrFinder;
import org.docx4j.model.structure.DocumentModel;
import org.docx4j.model.structure.PageDimensions;
import org.docx4j.model.structure.SectionWrapper;
import org.docx4j.openpackaging.packages.WordprocessingMLPackage;
import org.docx4j.wml.SectPr;

import java.util.List;

/**
 * First-section settings shared by layout and temporary handler bodies.
 * @hidden
 */
public final class SectionLayout {
    private final DocumentModel model;
    private final List<SectionWrapper> sections;
    private final SectPr first;

    public SectionLayout(WordprocessingMLPackage target) {
        var main = target.getMainDocumentPart();
        DocumentModel cached;
        try {
            cached = target.getDocumentModel();
        } catch (NullPointerException failure) {
            // docx4j computes writable widths while building the model, even for
            // sections with an optional w:pgSz/@w:w omitted. Only recover that case.
            if (main == null) throw failure;
            var finder = new SectPrFinder(main);
            new TraversalUtil(main.getJaxbElement(), finder);
            var settings = finder.getOrderedSectPrList();
            if (settings.stream().noneMatch(SectionLayout::missingWidth)) throw failure;
            model = null;
            sections = List.of();
            first = settings.get(0);
            return;
        }
        model = cached;
        sections = model.getSections();
        // The cache may predate a newly added body section. A lone paragraph
        // section is authoritative only when there is no body section.
        var last = main.getJaxbElement().getBody().getSectPr();
        first = sections.isEmpty() || (sections.size() == 1 && last != null)
                ? last : sections.get(0).getSectPr();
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
        if (model != null && model.getSections() != sections) model.refresh();
    }
}
