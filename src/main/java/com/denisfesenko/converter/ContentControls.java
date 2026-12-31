package com.denisfesenko.converter;

import jakarta.xml.bind.JAXBElement;
import org.docx4j.TraversalUtil;
import org.docx4j.XmlUtils;
import org.docx4j.jaxb.McMode;
import org.docx4j.openpackaging.parts.WordprocessingML.MainDocumentPart;
import org.docx4j.w14.CTSdtCheckbox;
import org.docx4j.w15.CTSdtRepeatedSection;
import org.docx4j.wml.CTBookmark;
import org.docx4j.wml.CTDataBinding;
import org.docx4j.wml.CTEmpty;
import org.docx4j.wml.CTLock;
import org.docx4j.wml.CTMarkupRange;
import org.docx4j.wml.CTSdtComboBox;
import org.docx4j.wml.CTSdtDate;
import org.docx4j.wml.CTSdtDocPart;
import org.docx4j.wml.CTSdtDropDownList;
import org.docx4j.wml.CTSdtText;
import org.docx4j.wml.CommentRangeEnd;
import org.docx4j.wml.CommentRangeStart;
import org.docx4j.wml.P;
import org.docx4j.wml.STLock;
import org.docx4j.wml.SdtBlock;
import org.docx4j.wml.SdtElement;
import org.docx4j.wml.SdtPr;
import org.docx4j.wml.Tag;

import java.math.BigInteger;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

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
        String description = "Content control '" + tag + "'";
        checkLocks(match.getSdtPr(), description + " is locked");
        validateType(match.getSdtPr(), description);
        validateContents(match, description);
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

    private static void validateType(SdtPr properties, String description) {
        for (Object item : properties.getRPrOrAliasOrLock()) {
            Object value = XmlUtils.unwrap(item);
            if (value instanceof CTDataBinding) {
                throw new IllegalArgumentException(description + " is data-bound");
            }
            if (isOtherControlType(value)) {
                String type = item instanceof JAXBElement<?> ? ((JAXBElement<?>) item).getName().getLocalPart()
                        : value.getClass().getSimpleName();
                throw new IllegalArgumentException(description + " is not a rich text control (" + type + ")");
            }
        }
    }

    private static void checkLocks(SdtPr properties, String message) {
        if (properties == null) return;
        for (Object item : properties.getRPrOrAliasOrLock()) {
            Object value = XmlUtils.unwrap(item);
            if (!(value instanceof CTLock)) continue;
            // An omitted w:val defaults to unlocked (ISO/IEC 29500-1, 17.5.2.23).
            STLock mode = ((CTLock) value).getVal();
            if (mode != null && mode != STLock.UNLOCKED) {
                throw new IllegalArgumentException(message + " (" + mode.value() + ")");
            }
        }
    }

    // Only inspect the matched control's contents for structures replacement would damage.
    private static void validateContents(SdtBlock control, String description) {
        if (control.getSdtContent() == null) return;
        Set<BigInteger> bookmarks = new HashSet<>();
        Set<BigInteger> comments = new HashSet<>();
        new TraversalUtil(control.getSdtContent(), new TraversalUtil.CallbackImpl() {
            @Override
            public List<Object> apply(Object value) {
                if (value == null) return null;
                if (value instanceof P) {
                    var properties = ((P) value).getPPr();
                    if (properties != null && properties.getSectPr() != null) {
                        throw new IllegalArgumentException(description + " contains a section break");
                    }
                } else if (value instanceof SdtElement) {
                    checkLocks(((SdtElement) value).getSdtPr(), description + " contains a locked nested control");
                }
                // Exact bookmark classes exclude move markers, which extend them.
                if (value.getClass() == CTBookmark.class) {
                    bookmarks.add(((CTBookmark) value).getId());
                } else if (value.getClass() == CTMarkupRange.class) {
                    if (!bookmarks.remove(((CTMarkupRange) value).getId())) {
                        throw new IllegalArgumentException(description + " contains an unmatched bookmark end");
                    }
                } else if (value instanceof CommentRangeStart) {
                    comments.add(((CommentRangeStart) value).getId());
                } else if (value instanceof CommentRangeEnd && !comments.remove(((CommentRangeEnd) value).getId())) {
                    throw new IllegalArgumentException(description + " contains an unmatched comment range end");
                }
                return null;
            }
        }, McMode.ALL);
        if (!bookmarks.isEmpty()) {
            throw new IllegalArgumentException(description + " contains an unmatched bookmark start");
        }
        if (!comments.isEmpty()) {
            throw new IllegalArgumentException(description + " contains an unmatched comment range start");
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
