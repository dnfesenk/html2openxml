package com.denisfesenko.converter;

import com.denisfesenko.core.TagHandler;
import com.denisfesenko.core.TagHandlerFactory;
import com.denisfesenko.handler.PlainTextHandler;
import com.denisfesenko.handler.ParagraphHandler;
import com.denisfesenko.handler.BoldHandler;
import com.denisfesenko.handler.ImageHandler;
import com.denisfesenko.handler.HeadingHandler;
import com.denisfesenko.handler.BreakHandler;
import com.denisfesenko.handler.ItalicHandler;
import com.denisfesenko.handler.FontHandler;
import com.denisfesenko.handler.SpanHandler;
import com.denisfesenko.handler.UnderlineHandler;
import com.denisfesenko.handler.SubHandler;
import com.denisfesenko.handler.SupHandler;
import com.denisfesenko.handler.TableHandler;
import com.denisfesenko.util.ConverterUtils;
import com.denisfesenko.util.RunUtils;
import org.docx4j.openpackaging.exceptions.InvalidFormatException;
import org.docx4j.openpackaging.packages.WordprocessingMLPackage;
import org.docx4j.wml.P;
import org.jsoup.Jsoup;
import org.jsoup.nodes.Comment;
import org.jsoup.nodes.Document;
import org.jsoup.nodes.Element;
import org.jsoup.nodes.Node;
import org.jsoup.nodes.TextNode;
import org.jsoup.select.NodeFilter;
import org.jsoup.select.NodeTraversor;

import java.util.ArrayList;
import java.util.List;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.HashSet;
import java.util.Collections;


/**
 * A converter that converts HTML content to OpenXML format.
 *
 * @author Denis Fesenko &lt;fesenkoden@gmail.com&gt;
 */
public class HtmlToOpenXMLConverter {

    private static final Set<Class<?>> BUILT_IN_FORMATTING = Set.of(BoldHandler.class, ItalicHandler.class,
            FontHandler.class, SpanHandler.class, UnderlineHandler.class, SubHandler.class, SupHandler.class);

    private final Map<String, TagHandler> tagHandlerMap;
    private final Set<String> customTags = new HashSet<>();

    /**
     * Initializes default tag handlers with lenient validation of alignment and merge values.
     */
    public HtmlToOpenXMLConverter() {
        this(null, false);
    }

    /**
     * Constructor with custom tag handlers. Initializes the converter with the provided custom tag handlers.
     *
     * @param customTagHandlerMap a map of custom tag handlers to be added to the default tag handlers
     */
    public HtmlToOpenXMLConverter(Map<String, TagHandler> customTagHandlerMap) {
        this(customTagHandlerMap, false);
    }

    /**
     * Initializes default handlers with optional strict validation.
     *
     * @param strictValidation true to reject unknown paragraph align and cell merge values;
     *                         false to ignore these values and preserve document content
     */
    public HtmlToOpenXMLConverter(boolean strictValidation) {
        this(null, strictValidation);
    }

    /**
     * Initializes built-in handlers with optional strict validation and adds custom handlers.
     * The validation option applies to built-in paragraph and table handlers. Custom handlers
     * retain responsibility for their own validation and exceptions.
     * Image validation and resource limits are always enforced in either mode.
     *
     * @param customTagHandlerMap handlers that override or extend the defaults, or null
     * @param strictValidation whether unknown paragraph align and cell merge values cause errors
     */
    public HtmlToOpenXMLConverter(Map<String, TagHandler> customTagHandlerMap, boolean strictValidation) {
        tagHandlerMap = new TagHandlerFactory().createTagHandlerMap(strictValidation);
        if (customTagHandlerMap != null) {
            if (customTagHandlerMap.keySet().stream().anyMatch(TableHandler.INHERITED_STYLE_TAG::equalsIgnoreCase)) {
                throw new IllegalArgumentException("Tag " + TableHandler.INHERITED_STYLE_TAG + " is reserved for inherited cell styles");
            }
            // Configured built-ins already use the scoped output. Check exact classes
            // before overriding the defaults since subclasses can write directly to the package.
            customTagHandlerMap.forEach((tag, handler) -> {
                if (handler != null && tagHandlerMap.values().stream()
                        .noneMatch(builtIn -> builtIn.getClass() == handler.getClass())) {
                    customTags.add(tag);
                }
            });
            tagHandlerMap.putAll(customTagHandlerMap);
        }
    }

    /**
     * Converts the provided HTML content to OpenXML format and returns a WordprocessingMLPackage.
     *
     * @param html the HTML content to be converted
     * @return a WordprocessingMLPackage containing the converted content
     * @throws InvalidFormatException if there is an issue during the conversion process
     */
    public WordprocessingMLPackage convert(String html) throws InvalidFormatException {
        WordprocessingMLPackage wordMLPackage = WordprocessingMLPackage.createPackage();
        return convert(html, wordMLPackage);
    }

    /**
     * Converts the given HTML content into a WordprocessingMLPackage.
     * Tables and embedded images use docx4j's default page dimensions when there
     * are no sections, or the default paper width if the page size omits it.
     *
     * <p>Custom handlers inside table cells can reset the docx4j XPath binder.
     * Converter subclasses reset it on entry to and exit from each cell, even
     * when they inherit this method unchanged. The next XPath query can rebuild
     * the JAXB tree even with {@code refreshXmlFirst=false}.
     * Retrieve the current objects again after querying. If conversion fails,
     * earlier content, package resources and changes to the background or
     * {@code mc:Ignorable} from successful handlers can remain.
     * Refresh the document model after changing sections or rebuilding the
     * document tree with XPath before the next conversion.
     *
     * @param html           The input HTML content as a string.
     * @param wordMLPackage  The WordprocessingMLPackage instance to populate with the converted content.
     * @return The modified WordprocessingMLPackage containing the converted content from the input HTML.
     * @throws IllegalStateException if a cell callback replaces the main part or leaves its root cleared
     */
    public WordprocessingMLPackage convert(String html, WordprocessingMLPackage wordMLPackage) {
        // TableHandler temporarily puts a Tc under the RunUtils output key only
        // for the built-in converter. renderBlocks replaces it before traversal,
        // so reentrant convert calls from handlers still append to the visible body.
        var cell = ConversionOutput.pendingCell(wordMLPackage);
        if (cell != null) {
            ConverterUtils.replaceListContent(cell.getContent(), renderBlocks(html, wordMLPackage));
            return wordMLPackage;
        }
        Document document = Jsoup.parseBodyFragment(html);
        try (var output = ConversionOutput.appendTo(wordMLPackage)) {
            traverseDocument(document, output);
        }
        return wordMLPackage;
    }

    /**
     * Converts HTML to blocks for insertion into the target's main document part.
     * The existing body and its last paragraph remain unchanged until the caller inserts
     * the blocks, for example with {@code target.getMainDocumentPart().getContent().addAll(index, blocks)}.
     * Each call returns a separate list. Only the empty string skips parsing and handlers.
     * Whitespace can produce a paragraph. Comments alone produce no blocks by default,
     * but handlers for parser-created elements such as {@code body} still run.
     * The blocks are mutable JAXB objects, so convert again for each insertion. After
     * XPath queries, tables can be wrapped in a {@code JAXBElement}. Use
     * {@code XmlUtils.unwrap(block)} before checking the type.
     *
     * <p>Conversion can add styles, numbering, images and hyperlink relationships to the
     * target. Use the blocks only in that same main part. Even on failure,
     * added parts and relationships can remain and images count toward the document limit.
     * Discard the package if rollback is required.
     * Tables and embedded images use docx4j's default page dimensions when there
     * are no sections, or the default paper width if the page size omits it.
     * Layout can initialize a new main part's document and body.
     *
     * <p>Custom handlers must fetch the current body on each call. It contains only
     * the fragment or current cell. Changes to the temporary document background,
     * {@code mc:Ignorable} and its namespace bindings are discarded, including in cells.
     * Set any required prefixes and bindings on the target document outside the handler.
     * Never write through cached references, edit live sections in the shared document
     * model, clear the root or replace the main part. Discard the
     * package after main part replacement. Allocate IDs such as bookmarks across the whole
     * document. Callbacks can reset the XPath binder, so retrieve current objects after
     * querying. Refresh the document model after section changes or an XPath rebuild.
     * Do not use the package concurrently or keep a body iterator across conversion.
     *
     * <p>Transform HTML once before calling the converter. Top-level fragment rendering
     * bypasses {@link #convert(String, WordprocessingMLPackage)}, but each table cell
     * calls it. Transformations in that override can run repeatedly on nested cells.
     *
     * @param html HTML to convert, possibly empty
     * @param target destination package with a main document part
     * @return a new mutable list of blocks in document order, empty for empty HTML
     * @throws NullPointerException if either argument is null
     * @throws IllegalArgumentException if the target lacks a main document part, strict
     *         validation fails, image data is invalid or an image or table limit is exceeded
     * @throws IllegalStateException if a handler replaces the main part or leaves its root cleared,
     *         an existing image cannot be read for the size check, or embedding an image fails
     */
    public List<Object> convertFragment(String html, WordprocessingMLPackage target) {
        Objects.requireNonNull(html, "html");
        Objects.requireNonNull(target, "target");
        if (target.getMainDocumentPart() == null) {
            throw new IllegalArgumentException("The target package must have a main document part");
        }
        // Even empty input would trigger handlers for jsoup's synthetic html and body.
        if (html.isEmpty()) return new ArrayList<>();
        // A custom handler can retain the temporary body's live content list.
        return new ArrayList<>(renderBlocks(html, target));
    }

    /**
     * Replaces the contents of one rich text content control directly in the main document body.
     * Matches the Word Tag ({@code w:tag}) exactly, including case and whitespace. The alias,
     * inline controls, nested controls, table cells, headers and footers are excluded from lookup.
     * The target and its descendants must be unlocked. Even a deletion-only lock
     * ({@code sdtLocked}) prevents replacement. A lock with no value defaults to unlocked.
     * Keep section breaks outside the target. Keep the markers of each complex field,
     * bookmark, comment range, permission range, tracked move range or custom XML
     * revision range together, either inside or outside the target. Keep both
     * halves of a tracked move on the same side. The converter validates the
     * source and destination ranges independently.
     * Replacement removes bookmarks inside the target and can break references
     * to them elsewhere in the document.
     *
     * <p>Each call replaces the entire content container and clears the placeholder display
     * flag. Fetch the current content again after replacement. The control retains its
     * other properties, including formatting, which the converter does not copy to the new
     * runs. An empty fragment leaves one empty paragraph.
     *
     * <p>The target is validated before {@link #convertFragment(String, WordprocessingMLPackage)}
     * runs and checked again before replacement in case XPath rebuilt the document tree.
     * The same handler restrictions apply. Handler exceptions propagate unchanged.
     * Tables and images use the first section's width even in later sections.
     * If conversion fails, the original content and placeholder state remain intact.
     * Styles, numbering, images and relationships can remain after success or failure.
     * Images from previous replacements still count toward the document limit.
     * Discard the package if those changes must also be rolled back.
     *
     * @param document destination package with a main document part
     * @param tag nonblank Word tag of the control
     * @param html replacement HTML, possibly empty
     * @throws NullPointerException if any argument, the fragment list or a fragment block is null
     * @throws IllegalArgumentException if the tag is blank, the main part is missing, the tag
     *         matches zero or multiple top-level block controls, the control is locked,
     *         data-bound or not rich text, it contains a locked control, section break or
     *         unmatched field or range marker, or fragment validation fails
     * @throws IllegalStateException if a handler replaces the main part or leaves its root cleared,
     *         an existing image cannot be read for the size check, or embedding an image fails
     */
    public void replaceContentControl(WordprocessingMLPackage document, String tag, String html) {
        Objects.requireNonNull(document, "document");
        Objects.requireNonNull(tag, "tag");
        Objects.requireNonNull(html, "html");
        ContentControls.requireRichText(document.getMainDocumentPart(), tag);
        var blocks = Objects.requireNonNull(convertFragment(html, document), "fragment list");
        // docx4j checks the blocks when they are added. Keep the old content until that succeeds.
        var replacement = RunUtils.getObjectFactory().createSdtContentBlock();
        if (blocks.isEmpty()) {
            replacement.getContent().add(RunUtils.getObjectFactory().createP());
        } else {
            for (Object block : blocks) {
                replacement.getContent().add(Objects.requireNonNull(block, "fragment block"));
            }
        }
        // An override can rebuild the main document's JAXB tree with XPath.
        var control = ContentControls.requireRichText(document.getMainDocumentPart(), tag);
        control.setSdtContent(replacement);
        control.getSdtPr().setShowingPlcHdr(false);
    }

    /**
     * Renders a fragment or cell. A replacement body supplies the new blocks on success.
     * A cell renderer must supply a trailing paragraph when needed.
     */
    List<Object> renderBlocks(String html, WordprocessingMLPackage wordMLPackage) {
        Document document = Jsoup.parseBodyFragment(html);
        try (var output = ConversionOutput.isolated(wordMLPackage)) {
            traverseDocument(document, output);
            return output.getContent();
        }
    }

    private void traverseDocument(Document document, ConversionOutput output) {
        WordprocessingMLPackage wordMLPackage = output.wordPackage;
        // TableHandler clears the visible body for subclass cell overrides.
        // withHandlerBody supplies a temporary body in fragments and runs directly during appends.
        boolean subclass = getClass() != HtmlToOpenXMLConverter.class;
        List<Node> activeTags = new ArrayList<>();
        ListNumbering listNumbering = new ListNumbering();
        NodeTraversor.filter(new NodeFilter() {
            private boolean paragraphEnded;
            private Node lastInlineBlock;
            private ConversionOutput.ParagraphPosition pendingListParagraph;
            private ConversionOutput.ParagraphPosition handlerParagraph;
            private Node pendingListItem;

            private boolean isBuiltInListItem(Node node) {
                return "li".equals(node.nodeName()) && ListNumbering.isList(node.parentNode())
                        && !tagHandlerMap.containsKey("li") && !tagHandlerMap.containsKey(node.parentNode().nodeName());
            }

            private boolean isEmptyHeading(Element heading) {
                boolean hasText = heading.wholeText().codePoints()
                        .anyMatch(character -> Character.getType(character) != Character.FORMAT
                                && !Character.isWhitespace(character) && !Character.isSpaceChar(character));
                if (hasText) return false;
                // Images and other content handlers can emit visible content without text.
                return heading.getAllElements().stream()
                        .filter(element -> element != heading)
                        .map(element -> tagHandlerMap.get(element.nodeName()))
                        .noneMatch(handler -> handler != null && handler.getClass() != BreakHandler.class
                                && !handler.isRepeatable());
            }

            private void indentListContinuation(Node node, P paragraph) {
                for (Node ancestor = node.parentNode(); ancestor != null; ancestor = ancestor.parentNode()) {
                    if ("li".equals(ancestor.nodeName())) {
                        if (isBuiltInListItem(ancestor)) {
                            ListNumbering.indentContinuation(ancestor, paragraph);
                        }
                        return;
                    }
                }
            }

            private void invoke(Node node, TagHandler handler) {
                if (!customTags.contains(node.nodeName()) && !(subclass && handler instanceof TableHandler)) {
                    handleTag(node, handler);
                    return;
                }
                var before = pendingListItem != null ? output.position() : null;
                output.withHandlerBody(() -> handleTag(node, handler));
                if (before == null) return;
                P current = output.lastParagraph();
                if (current == null) return;
                int blocks = output.getContent().size();
                // A handler may remove the marker without moving the paragraph during an XPath rebuild.
                if (current == pendingListParagraph.live() && (hasNumbering(current) || blocks == before.blocks)) {
                    pendingListParagraph = output.position();
                } else if (blocks >= before.blocks
                        && current.getContent().size() > before.startOfNewContent(current)) {
                    handlerParagraph = output.position();
                }
            }

            private void handleTag(Node node, TagHandler handler) {
                if (handler instanceof TableHandler) {
                    ((TableHandler) handler).handleTag(node, wordMLPackage, HtmlToOpenXMLConverter.this);
                } else {
                    handler.handleTag(node, wordMLPackage);
                }
            }

            private void handleImage(Node node, TagHandler handler) {
                var before = output.position();
                Node block = InlineCss.closestBlock(node);
                boolean newBlock = lastInlineBlock != null && block != lastInlineBlock
                        && (block == null || !block.nodeName().equals("p"));
                if (paragraphEnded || (newBlock && before.inlines > 0)) {
                    RunUtils.createParagraph(wordMLPackage, null);
                }
                // Keep validation/embedding exceptions unchanged. Only commit paragraph
                // state and alignment if the handler actually produced image or alt content.
                invoke(node, handler);
                List<Object> content = output.getContent();
                P paragraph = output.lastParagraph();
                if (paragraph != null && paragraph.getContent().size() > before.startOfNewContent(paragraph)) {
                    indentListContinuation(node, paragraph);
                    InlineCss.alignImplicitParagraph(node, paragraph);
                    lastInlineBlock = block;
                    paragraphEnded = false;
                } else if (content.size() > before.blocks && paragraph != null && paragraph.getContent().isEmpty()) {
                    // Discard the speculative block boundary for a source without an alt fallback.
                    content.remove(content.size() - 1);
                }
            }

            private void clearPendingListItem() {
                pendingListItem = null;
                pendingListParagraph = null;
                handlerParagraph = null;
            }

            private boolean hasNumbering(P paragraph) {
                return paragraph.getPPr() != null && paragraph.getPPr().getNumPr() != null;
            }

            private P emptyListParagraph(Node node) {
                if (pendingListItem == null || node.parentNode() != pendingListItem) return null;
                P current = pendingListParagraph.live();
                if (current == null || !current.getContent().isEmpty()) return null;
                // Only a positional lookup needs the marker to confirm this is still the list item.
                if (pendingListParagraph.rebuilt() && !hasNumbering(current)) return null;
                return current;
            }

            private boolean separatesHandlerText(Node node) {
                if (handlerParagraph == null || !handlerParagraph.matches(output.lastParagraph())) return false;
                Node next = node.nextSibling();
                while (next instanceof Comment) next = next.nextSibling();
                if (next instanceof TextNode) return !((TextNode) next).isBlank();
                return next instanceof Element && !((Element) next).isBlock();
            }

            private FilterResult handleNode(Node node, boolean linkedBreak) {
                TagHandler tagHandler = tagHandlerMap.get(node.nodeName());
                if (isBuiltInListItem(node)) {
                    var properties = RunUtils.getObjectFactory().createPPr();
                    listNumbering.numberItem(node, properties, wordMLPackage);
                    RunUtils.createParagraph(wordMLPackage, properties);
                    pendingListParagraph = output.position();
                    handlerParagraph = null;
                    pendingListItem = node;
                    paragraphEnded = false;
                    lastInlineBlock = node;
                }
                if (tagHandler != null) {
                    P emptyItem = emptyListParagraph(node);
                    boolean blank = node instanceof TextNode && ((TextNode) node).isBlank();
                    if (blank && (ListNumbering.isList(node.parentNode())
                            || (emptyItem != null && !separatesHandlerText(node)))) {
                        return FilterResult.CONTINUE;
                    }
                    boolean heading = tagHandler instanceof HeadingHandler;
                    if (heading && isEmptyHeading((Element) node)) {
                        return FilterResult.SKIP_ENTIRELY;
                    }
                    if (emptyItem != null && emptyItem == output.lastParagraph() && (heading
                            || ("p".equals(node.nodeName()) && tagHandler.getClass() == ParagraphHandler.class))) {
                        invoke(node, tagHandler);
                        var paragraph = output.lastParagraph();
                        if (hasNumbering(emptyItem)) {
                            if (paragraph.getPPr() == null) paragraph.setPPr(RunUtils.getObjectFactory().createPPr());
                            paragraph.getPPr().setNumPr(emptyItem.getPPr().getNumPr());
                        }
                        output.getContent().remove(emptyItem);
                        clearPendingListItem();
                        paragraphEnded = false;
                        lastInlineBlock = node;
                        return FilterResult.CONTINUE;
                    }
                    if (paragraphEnded && blank) {
                        return FilterResult.CONTINUE;
                    }
                    if (tagHandler instanceof ImageHandler && !tagHandler.isRepeatable()) {
                        handleImage(node, tagHandler);
                        return FilterResult.CONTINUE;
                    }
                    if (heading) {
                        invoke(node, tagHandler);
                        paragraphEnded = false;
                        lastInlineBlock = node;
                        return FilterResult.CONTINUE;
                    }
                    if (paragraphEnded && !(tagHandler instanceof TableHandler) && !node.nodeName().equals("p")
                            && !tagHandler.isRepeatable()) {
                        RunUtils.createParagraph(wordMLPackage, null);
                        paragraphEnded = false;
                    }
                    if (node.nodeName().equals("p")) paragraphEnded = false;
                    if (tagHandler instanceof PlainTextHandler || tagHandler instanceof BreakHandler) {
                        Node block = InlineCss.closestBlock(node);
                        var paragraph = RunUtils.getCurrentParagraph(wordMLPackage);
                        if (block != lastInlineBlock && lastInlineBlock != null && !paragraph.getContent().isEmpty()
                                && (block == null || !block.nodeName().equals("p"))) {
                            if (blank) return FilterResult.CONTINUE;
                            RunUtils.createParagraph(wordMLPackage, null);
                            paragraph = RunUtils.getCurrentParagraph(wordMLPackage);
                        }
                        if (linkedBreak) {
                            paragraph.getContent().add(RunUtils.getObjectFactory().createR());
                        }
                        // A separator between words must preserve the handler's paragraph formatting.
                        if (!blank || emptyItem == null) {
                            indentListContinuation(node, paragraph);
                            InlineCss.alignImplicitParagraph(node, paragraph);
                        }
                        lastInlineBlock = block;
                    }
                    if (tagHandler instanceof PlainTextHandler) {
                        RunUtils.getCurrentParagraph(wordMLPackage).getContent().add(RunUtils.getObjectFactory().createR());
                        Map<TagHandler, List<Node>> contexts = new LinkedHashMap<>();
                        activeTags.forEach(source -> contexts.computeIfAbsent(tagHandlerMap.get(source.nodeName()),
                                handler -> new ArrayList<>()).add(source));
                        // Apply semantic tags and CSS in DOM order so inner elements can override
                        // inherited formatting. Legacy custom handlers still run once per text node.
                        List<Node> ancestors = new ArrayList<>();
                        for (Node source = node.parentNode(); source != null; source = source.parentNode()) {
                            ancestors.add(source);
                        }
                        Collections.reverse(ancestors);
                        Set<TagHandler> invokedCustomHandlers = new HashSet<>();
                        for (Node source : ancestors) {
                            TagHandler handler = tagHandlerMap.get(source.nodeName());
                            if (handler != null && contexts.containsKey(handler)) {
                                if (BUILT_IN_FORMATTING.contains(handler.getClass())) {
                                    handler.handleTag(node, List.of(source), wordMLPackage);
                                } else if (invokedCustomHandlers.add(handler)) {
                                    output.withHandlerBody(() ->
                                            handler.handleTag(node, contexts.get(handler), wordMLPackage));
                                }
                            }
                            InlineCss.apply(source, wordMLPackage);
                        }
                        invoke(node, tagHandler);
                    } else if (tagHandler instanceof TableHandler) {
                        invoke(node, tagHandler);
                        return FilterResult.SKIP_CHILDREN;
                    } else if (tagHandler.isRepeatable()) {
                        activeTags.add(node);
                    } else {
                        var before = output.position();
                        invoke(node, tagHandler);
                        P paragraph = output.lastParagraph();
                        if (paragraph != null && !before.matches(paragraph)) {
                            indentListContinuation(node, paragraph);
                        }
                    }
                }
                return FilterResult.CONTINUE;
            }

            private final Hyperlinks hyperlinks = new Hyperlinks();

            @Override
            public FilterResult head(Node node, int depth) {
                TagHandler handler = tagHandlerMap.get(node.nodeName());
                Node anchor = !tagHandlerMap.containsKey("a") && (handler instanceof PlainTextHandler
                        || handler instanceof BreakHandler || handler instanceof ImageHandler)
                        ? Hyperlinks.enclosingAnchor(node) : null;
                if (anchor == null || !hyperlinks.hasTarget(anchor)) return handleNode(node, false);

                var before = output.position();
                FilterResult result = handleNode(node, handler.getClass() == BreakHandler.class);
                P paragraph = output.lastParagraph();
                if (paragraph != null) {
                    hyperlinks.wrapContent(anchor, paragraph, before.startOfNewContent(paragraph), wordMLPackage);
                }
                return result;
            }

            @Override
            public FilterResult tail(Node node, int depth) {
                if (tagHandlerMap.get(node.nodeName()) instanceof HeadingHandler) paragraphEnded = true;
                activeTags.remove(node);
                if (isBuiltInListItem(node)) {
                    paragraphEnded = true;
                    if (node == pendingListItem) clearPendingListItem();
                }
                if (node.nodeName().equals("p") || node == lastInlineBlock) paragraphEnded = true;
                return FilterResult.CONTINUE;
            }
        }, document);
    }
}
