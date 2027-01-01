package com.denisfesenko.converter;

import jakarta.xml.bind.JAXBElement;
import org.docx4j.TraversalUtil;
import org.docx4j.XmlUtils;
import org.docx4j.jaxb.McMode;
import org.docx4j.math.CTAcc;
import org.docx4j.math.CTBar;
import org.docx4j.math.CTBorderBox;
import org.docx4j.math.CTBox;
import org.docx4j.math.CTF;
import org.docx4j.math.CTFunc;
import org.docx4j.math.CTGroupChr;
import org.docx4j.math.CTLimLow;
import org.docx4j.math.CTLimUpp;
import org.docx4j.math.CTNary;
import org.docx4j.math.CTPhant;
import org.docx4j.math.CTRad;
import org.docx4j.math.CTSPre;
import org.docx4j.math.CTSSub;
import org.docx4j.math.CTSSubSup;
import org.docx4j.math.CTSSup;
import org.docx4j.openpackaging.parts.WordprocessingML.MainDocumentPart;
import org.docx4j.openpackaging.parts.relationships.Namespaces;
import org.docx4j.w14.CTSdtCheckbox;
import org.docx4j.w15.CTSdtRepeatedSection;
import org.docx4j.wml.CTBookmark;
import org.docx4j.wml.CTDataBinding;
import org.docx4j.wml.CTEmpty;
import org.docx4j.wml.CTLock;
import org.docx4j.wml.CTMarkup;
import org.docx4j.wml.CTMarkupRange;
import org.docx4j.wml.CTMoveBookmark;
import org.docx4j.wml.CTMoveFromRangeEnd;
import org.docx4j.wml.CTMoveToRangeEnd;
import org.docx4j.wml.CTPerm;
import org.docx4j.wml.CTRuby;
import org.docx4j.wml.CTSdtComboBox;
import org.docx4j.wml.CTSdtDate;
import org.docx4j.wml.CTSdtDocPart;
import org.docx4j.wml.CTSdtDropDownList;
import org.docx4j.wml.CTSdtText;
import org.docx4j.wml.CTTrackChange;
import org.docx4j.wml.CommentRangeEnd;
import org.docx4j.wml.CommentRangeStart;
import org.docx4j.wml.FldChar;
import org.docx4j.wml.P;
import org.docx4j.wml.RangePermissionStart;
import org.docx4j.wml.STFldCharType;
import org.docx4j.wml.STLock;
import org.docx4j.wml.SdtBlock;
import org.docx4j.wml.SdtElement;
import org.docx4j.wml.SdtPr;
import org.docx4j.wml.Tag;

import javax.xml.datatype.XMLGregorianCalendar;
import java.math.BigInteger;
import java.util.ArrayDeque;
import java.util.Deque;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.StringJoiner;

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
        if (match.getSdtContent() != null) {
            new ContentCheck(description).validate(match.getSdtContent());
        }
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
    private static final class ContentCheck {
        private final String description;
        private final Ranges<BigInteger> bookmarks = new Ranges<>("bookmark");
        private final Ranges<BigInteger> comments = new Ranges<>("comment range");
        private final Ranges<String> permissions = new Ranges<>("permission range");
        private final Ranges<BigInteger> movesFrom = new Ranges<>("moveFromRange");
        private final Ranges<BigInteger> movesTo = new Ranges<>("moveToRange");
        private final Map<String, Ranges<BigInteger>> customXmlRanges = new LinkedHashMap<>();
        private int fieldDepth;

        ContentCheck(String description) {
            this.description = description;
            for (String kind : List.of("customXmlInsRange", "customXmlDelRange",
                    "customXmlMoveFromRange", "customXmlMoveToRange")) {
                customXmlRanges.put(kind, new Ranges<>(kind));
            }
        }

        void validate(Object content) {
            visit(content);
            if (fieldDepth != 0) throw unmatched("field begin");
            for (var ranges : List.of(bookmarks, comments, permissions, movesFrom, movesTo)) {
                ranges.checkClosed();
            }
            for (var ranges : customXmlRanges.values()) ranges.checkClosed();
        }

        private void visit(Object item) {
            Object value = XmlUtils.unwrap(item);
            if (value == null) return;
            if (value instanceof P) {
                var properties = ((P) value).getPPr();
                if (properties != null && properties.getSectPr() != null) {
                    throw new IllegalArgumentException(description + " contains a section break");
                }
            } else if (value instanceof SdtElement) {
                checkLocks(((SdtElement) value).getSdtPr(), description + " contains a locked nested control");
            } else if (value instanceof FldChar) {
                checkField(((FldChar) value).getFldCharType());
            } else if (value instanceof CTMoveBookmark) {
                // CTMoveBookmark extends CTBookmark, so handle it before ordinary bookmarks.
                startMove(item, (CTMoveBookmark) value);
            } else if (value instanceof CTMoveFromRangeEnd) {
                movesFrom.end(((CTMoveFromRangeEnd) value).getId());
            } else if (value instanceof CTMoveToRangeEnd) {
                movesTo.end(((CTMoveToRangeEnd) value).getId());
            } else if (value instanceof CTBookmark) {
                var bookmark = (CTBookmark) value;
                bookmarks.start(bookmark.getId(), bookmark.getName());
            } else if (value.getClass() == CTMarkupRange.class) {
                bookmarks.end(((CTMarkupRange) value).getId());
            } else if (value instanceof CommentRangeStart) {
                comments.start(((CommentRangeStart) value).getId(), null);
            } else if (value instanceof CommentRangeEnd) {
                comments.end(((CommentRangeEnd) value).getId());
            } else if (value instanceof RangePermissionStart) {
                permissions.start(((RangePermissionStart) value).getId(), null);
            } else if (value instanceof CTPerm) {
                permissions.end(((CTPerm) value).getId());
            } else if (item instanceof JAXBElement<?> && value instanceof CTMarkup) {
                checkCustomXmlRange((JAXBElement<?>) item, (CTMarkup) value);
            }

            // CallbackImpl unwraps children, losing move directions and custom XML revision kinds.
            var children = TraversalUtil.getChildrenImpl(value, McMode.ALL);
            if (children != null) {
                for (Object child : children) visit(child);
            } else {
                visitRubyAndMathArguments(value);
            }
        }

        private void visitAll(Object... items) {
            for (Object item : items) visit(item);
        }

        // TraversalUtil finds lists, but these containers store their children in individual
        // properties. Follow the XML order so ranges can span arguments and paragraphs.
        private void visitRubyAndMathArguments(Object value) {
            if (value instanceof CTRuby) {
                var node = (CTRuby) value;
                visitAll(node.getRt(), node.getRubyBase());
            } else if (value instanceof CTF) {
                var node = (CTF) value;
                visitAll(node.getNum(), node.getDen());
            } else if (value instanceof CTFunc) {
                var node = (CTFunc) value;
                visitAll(node.getFName(), node.getE());
            } else if (value instanceof CTRad) {
                var node = (CTRad) value;
                visitAll(node.getDeg(), node.getE());
            } else if (value instanceof CTNary) {
                var node = (CTNary) value;
                visitAll(node.getSub(), node.getSup(), node.getE());
            } else if (value instanceof CTSPre) {
                var node = (CTSPre) value;
                visitAll(node.getSub(), node.getSup(), node.getE());
            } else if (value instanceof CTSSub) {
                var node = (CTSSub) value;
                visitAll(node.getE(), node.getSub());
            } else if (value instanceof CTSSup) {
                var node = (CTSSup) value;
                visitAll(node.getE(), node.getSup());
            } else if (value instanceof CTSSubSup) {
                var node = (CTSSubSup) value;
                visitAll(node.getE(), node.getSub(), node.getSup());
            } else if (value instanceof CTLimLow) {
                var node = (CTLimLow) value;
                visitAll(node.getE(), node.getLim());
            } else if (value instanceof CTLimUpp) {
                var node = (CTLimUpp) value;
                visitAll(node.getE(), node.getLim());
            } else if (value instanceof CTAcc) {
                visit(((CTAcc) value).getE());
            } else if (value instanceof CTBar) {
                visit(((CTBar) value).getE());
            } else if (value instanceof CTBorderBox) {
                visit(((CTBorderBox) value).getE());
            } else if (value instanceof CTBox) {
                visit(((CTBox) value).getE());
            } else if (value instanceof CTGroupChr) {
                visit(((CTGroupChr) value).getE());
            } else if (value instanceof CTPhant) {
                visit(((CTPhant) value).getE());
            }
        }

        private void checkCustomXmlRange(JAXBElement<?> marker, CTMarkup value) {
            // All four starts share CTTrackChange (a CTMarkup subclass), and all ends share CTMarkup.
            var name = marker.getName();
            if (!Namespaces.NS_WORD12.equals(name.getNamespaceURI())) return;
            String local = name.getLocalPart();
            if (local.endsWith("Start")) {
                var ranges = customXmlRanges.get(local.substring(0, local.length() - "Start".length()));
                if (ranges != null) ranges.start(value.getId(), revisionDetails(value));
            } else if (local.endsWith("End")) {
                var ranges = customXmlRanges.get(local.substring(0, local.length() - "End".length()));
                if (ranges != null) ranges.end(value.getId());
            }
        }

        private String revisionDetails(CTMarkup value) {
            if (!(value instanceof CTTrackChange)) return null;
            var change = (CTTrackChange) value;
            var date = change.getDate() != null ? change.getDate() : change.getDateUtc();
            return revisionDetails(null, change.getAuthor(), date);
        }

        private String revisionDetails(String name, String author, XMLGregorianCalendar date) {
            var details = new StringJoiner(", ");
            if (name != null && !name.isBlank()) details.add(name);
            if (author != null && !author.isBlank()) details.add(author);
            if (date != null) details.add(date.toString());
            return details.toString();
        }

        private void startMove(Object item, CTMoveBookmark move) {
            String name = item instanceof JAXBElement<?> ? ((JAXBElement<?>) item).getName().getLocalPart() : "";
            var details = revisionDetails(move.getName(), move.getAuthor(), move.getDate());
            if ("moveFromRangeStart".equals(name)) {
                movesFrom.start(move.getId(), details);
            } else if ("moveToRangeStart".equals(name)) {
                movesTo.start(move.getId(), details);
            } else {
                throw new IllegalArgumentException(description + " contains a move start without a direction (ID "
                        + move.getId() + ")");
            }
        }

        private void checkField(STFldCharType type) {
            if (type == STFldCharType.BEGIN) {
                fieldDepth++;
            } else if (type == STFldCharType.END) {
                if (fieldDepth == 0) throw unmatched("field end");
                fieldDepth--;
            } else if (type == STFldCharType.SEPARATE && fieldDepth == 0) {
                throw unmatched("field separator");
            }
        }

        private IllegalArgumentException unmatched(String marker) {
            return new IllegalArgumentException(description + " contains an unmatched " + marker);
        }

        private final class Ranges<K> {
            private final String kind;
            // More than one start can be open for the same ID. Retain names for diagnostics.
            private final Map<K, Deque<String>> starts = new LinkedHashMap<>();

            Ranges(String kind) {
                this.kind = kind;
            }

            void start(K id, String name) {
                starts.computeIfAbsent(id, key -> new ArrayDeque<>()).push(name == null ? "" : name);
            }

            void end(K id) {
                var names = starts.get(id);
                if (names == null) throw unmatched(kind + " end (ID " + id + ")");
                names.pop();
                if (names.isEmpty()) starts.remove(id);
            }

            void checkClosed() {
                if (starts.isEmpty()) return;
                var first = starts.entrySet().iterator().next();
                String name = first.getValue().peek();
                throw unmatched(kind + " start (ID " + first.getKey() + (name.isEmpty() ? "" : ", " + name) + ")");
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
