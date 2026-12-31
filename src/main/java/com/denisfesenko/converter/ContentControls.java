package com.denisfesenko.converter;

import org.docx4j.XmlUtils;
import org.docx4j.openpackaging.parts.WordprocessingML.MainDocumentPart;
import org.docx4j.w14.CTSdtCheckbox;
import org.docx4j.w15.CTSdtRepeatedSection;
import org.docx4j.wml.CTDataBinding;
import org.docx4j.wml.CTEmpty;
import org.docx4j.wml.CTLock;
import org.docx4j.wml.CTSdtComboBox;
import org.docx4j.wml.CTSdtDate;
import org.docx4j.wml.CTSdtDocPart;
import org.docx4j.wml.CTSdtDropDownList;
import org.docx4j.wml.CTSdtText;
import org.docx4j.wml.STLock;
import org.docx4j.wml.SdtBlock;
import org.docx4j.wml.SdtPr;
import org.docx4j.wml.Tag;

final class ContentControls {
    private ContentControls() {}

    static SdtBlock requireRichText(MainDocumentPart main, String tag) {
        if (tag.isBlank()) throw new IllegalArgumentException("The content control tag must not be blank");
        if (main == null) throw new IllegalArgumentException("The document must have a main document part");

        SdtBlock match = null;
        for (Object item : main.getContent()) {
            Object block = XmlUtils.unwrap(item);
            if (!(block instanceof SdtBlock)) continue;
            SdtBlock control = (SdtBlock) block;
            if (!hasTag(control.getSdtPr(), tag)) continue;
            if (match != null) {
                throw new IllegalArgumentException("Duplicate top-level content controls with tag '" + tag + "'");
            }
            match = control;
        }
        if (match == null) {
            throw new IllegalArgumentException("No top-level block content control with tag '" + tag + "'");
        }
        validate(match.getSdtPr(), tag);
        return match;
    }

    private static boolean hasTag(SdtPr properties, String tag) {
        if (properties == null) return false;
        // SdtPr.getTag() skips JAXB-wrapped tags.
        for (Object item : properties.getRPrOrAliasOrLock()) {
            Object value = XmlUtils.unwrap(item);
            if (value instanceof Tag && tag.equals(((Tag) value).getVal())) return true;
        }
        return false;
    }

    private static void validate(SdtPr properties, String tag) {
        for (Object item : properties.getRPrOrAliasOrLock()) {
            Object value = XmlUtils.unwrap(item);
            if (value instanceof CTLock && ((CTLock) value).getVal() != STLock.UNLOCKED) {
                throw new IllegalArgumentException("Content control '" + tag + "' is locked");
            }
            if (value instanceof CTDataBinding) {
                throw new IllegalArgumentException("Content control '" + tag + "' is data-bound");
            }
            if (isOtherControlType(value)) {
                throw new IllegalArgumentException("Content control '" + tag + "' is not a rich text control");
            }
        }
    }

    // Rich text is the default when Word omits the type. CTEmpty represents
    // w14:entityPicker and w15:repeatingSectionItem within an SDT's properties.
    private static boolean isOtherControlType(Object value) {
        return value instanceof CTSdtText || value instanceof SdtPr.Picture
                || value instanceof CTSdtComboBox || value instanceof CTSdtDropDownList
                || value instanceof CTSdtDate || value instanceof CTSdtDocPart
                || value instanceof SdtPr.Equation || value instanceof SdtPr.Citation
                || value instanceof SdtPr.Group || value instanceof SdtPr.Bibliography
                || value instanceof CTSdtCheckbox || value instanceof CTSdtRepeatedSection
                || value instanceof CTEmpty;
    }
}
