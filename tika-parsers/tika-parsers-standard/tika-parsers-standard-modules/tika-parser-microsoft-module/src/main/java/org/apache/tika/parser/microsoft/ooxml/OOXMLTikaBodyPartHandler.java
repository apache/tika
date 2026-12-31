/*
 * Licensed to the Apache Software Foundation (ASF) under one or more
 * contributor license agreements.  See the NOTICE file distributed with
 * this work for additional information regarding copyright ownership.
 * The ASF licenses this file to You under the Apache License, Version 2.0
 * (the "License"); you may not use this file except in compliance with
 * the License.  You may obtain a copy of the License at
 *
 *     http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */
package org.apache.tika.parser.microsoft.ooxml;


import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.math.BigInteger;
import java.util.ArrayDeque;
import java.util.Date;
import java.util.Deque;
import java.util.HashMap;
import java.util.Map;

import org.xml.sax.SAXException;
import org.xml.sax.helpers.AttributesImpl;

import org.apache.tika.exception.TikaException;
import org.apache.tika.exception.XMLParserLimitException;
import org.apache.tika.metadata.Metadata;
import org.apache.tika.metadata.Office;
import org.apache.tika.parser.ParseContext;
import org.apache.tika.parser.microsoft.OfficeParserConfig;
import org.apache.tika.parser.microsoft.WordExtractor;
import org.apache.tika.parser.microsoft.ooxml.xwpf.XWPFStylesShim;
import org.apache.tika.sax.EmbeddedContentHandler;
import org.apache.tika.sax.XHTMLContentHandler;

public class OOXMLTikaBodyPartHandler
        implements XWPFBodyContentsHandler {

    private static final String P = "p";

    private static final char[] NEWLINE = new char[]{'\n'};

    private static final int MAX_BASED_ON_DEPTH = 32;

    private final XHTMLContentHandler xhtml;
    private final XWPFListManager listManager;
    private final boolean includeDeletedText;
    private final boolean includeMoveFromText;
    private final boolean includeCharacterStyleClasses;
    private final RunProperties effectiveRunProperties = new RunProperties();
    // ArrayDeque takes no nulls
    private static final String NO_STYLE = "";

    private final XWPFStylesShim styles;
    // per open paragraph: the paragraph style its runs take bold and italics from
    private final Deque<String> paragraphFontStyles = new ArrayDeque<>();
    private final Deque<TableState> tables = new ArrayDeque<>();
    // a paragraph that ends a section, whose number waits until it turns out not to be empty
    private ParagraphProperties unnumberedSectionEnd = null;
    private final Metadata metadata;

    private int pDepth = 0; //paragraph depth
    private int tableDepth = 0;//table depth
    private int sdtDepth = 0;//
    private FormattingTagManager formattingTags;

    //TODO: fix this
    //pWithinCell should be an array/stack of given cell depths
    //so that when you get to the end of an embedded table, e.g.,
    //you know what your paragraph count was in the parent cell.
    //<tc><p/><p/><table><tr><tc></p></p></tc></tr></table>...
    private int tableCellDepth = 0;
    private int pWithinCell = 0;
    // Stack of structural elements (paragraphs, tables, rows, cells) this
    // handler has emitted to the xhtml stream and not yet closed. Used by
    // closeAnyPending() to drain the stack in reverse order so the captured
    // XHTML stays balanced when a caller's parseSAX call throws part-way.
    // Tags emitted by FormattingTagManager (<b>/<i>/<u>/<s>/<a>) are not
    // tracked here -- closeAnyPending closes them via formattingTags.closeAll()
    // before draining this stack.
    private final java.util.Deque<String> openStructuralTags = new java.util.ArrayDeque<>();

    //will need to replace this with a stack
    //if we're marking more that the first level <p/> element
    private String paragraphTag = null;

    private OOXMLInlineBodyPartMap inlinePartMap = OOXMLInlineBodyPartMap.EMPTY;
    private ParseContext parseContext = null;
    private final java.util.List<String> pendingCommentIds = new java.util.ArrayList<>();
    private final java.util.Set<String> emittedCommentIds = new java.util.HashSet<>();
    private final Map<String, EmbeddedPartMetadata> embeddedPartMetadataMap = new HashMap<>();

    public OOXMLTikaBodyPartHandler(XHTMLContentHandler xhtml) {
        this(xhtml, null);
    }

    public OOXMLTikaBodyPartHandler(XHTMLContentHandler xhtml, Metadata metadata) {
        this.xhtml = xhtml;
        this.metadata = metadata;
        this.formattingTags = new FormattingTagManager(xhtml);
        this.styles = XWPFStylesShim.EMPTY_STYLES;
        this.listManager = XWPFListManager.EMPTY_LIST;
        this.includeDeletedText = false;
        this.includeMoveFromText = false;
        this.includeCharacterStyleClasses = false;
    }

    public OOXMLTikaBodyPartHandler(XHTMLContentHandler xhtml, XWPFStylesShim styles,
                                    XWPFListManager listManager,
                                    OfficeParserConfig parserConfig) {
        this(xhtml, styles, listManager, parserConfig, null);
    }

    public OOXMLTikaBodyPartHandler(XHTMLContentHandler xhtml, XWPFStylesShim styles,
                                    XWPFListManager listManager,
                                    OfficeParserConfig parserConfig, Metadata metadata) {
        this.xhtml = xhtml;
        this.metadata = metadata;
        this.formattingTags = new FormattingTagManager(xhtml);
        this.styles = styles;
        this.listManager = listManager;
        this.includeDeletedText = parserConfig.isIncludeDeletedContent();
        this.includeMoveFromText = parserConfig.isIncludeMoveFromContent();
        this.includeCharacterStyleClasses = parserConfig.isIncludeCharacterStyleClasses();
    }

    /**
     * Sets pre-parsed inline body part content (footnotes, endnotes, comments)
     * so that references encountered during main document parsing can be
     * resolved inline.
     */
    public void setInlineBodyPartMap(OOXMLInlineBodyPartMap inlinePartMap,
            ParseContext parseContext) {
        this.inlinePartMap = inlinePartMap != null ? inlinePartMap : OOXMLInlineBodyPartMap.EMPTY;
        this.parseContext = parseContext;
    }

    @Override
    public void run(RunProperties runProperties, String contents) throws SAXException {
        if (contents.isEmpty()) {
            return;
        }
        String styleId = runProperties.getStyleID();
        String paragraphStyleId = paragraphFontStyles.peek();
        if (NO_STYLE.equals(paragraphStyleId)) {
            paragraphStyleId = null;
        }
        // a nested table takes nothing from the cell that holds it
        TableState table = tableCellDepth > 0 ? tables.peek() : null;
        if (table != null && table.column == 0) {
            table = null;
        }
        if (styles == null || (styleId == null && paragraphStyleId == null && table == null)) {
            formattingTags.applyFormatting(runProperties);
        } else {
            boolean firstRow = table != null && table.firstRow && table.row == 1;
            boolean firstColumn = table != null && table.firstColumn && table.column == 1;
            effectiveRunProperties.copyFrom(runProperties);
            if (!runProperties.isBoldSet()) {
                effectiveRunProperties.bold = fromStyles(styles.getBold(styleId),
                        styles.getBold(paragraphStyleId), table == null ? null :
                                styles.getTableBold(table.styleId, firstRow, firstColumn));
            }
            if (!runProperties.isItalicsSet()) {
                effectiveRunProperties.italics = fromStyles(styles.getItalics(styleId),
                        styles.getItalics(paragraphStyleId), table == null ? null :
                                styles.getTableItalics(table.styleId, firstRow, firstColumn));
            }
            if (styleId != null && !runProperties.isVerticalAlignSet()) {
                String styleVertAlign = styles.getVerticalAlign(styleId);
                if (styleVertAlign != null) {
                    effectiveRunProperties.setVerticalAlign(styleVertAlign);
                }
            }
            formattingTags.applyFormatting(effectiveRunProperties,
                    styleId == null ? null : getSpanClass(styleId));
        }
        xhtml.characters(contents);
    }

    // Word toggles between the style types: two that are on cancel, and one that says
    // off leaves the others' value alone
    private static boolean fromStyles(Boolean characterStyle, Boolean paragraphStyle,
                                      Boolean tableStyle) {
        return Boolean.TRUE.equals(characterStyle) ^ Boolean.TRUE.equals(paragraphStyle)
                ^ Boolean.TRUE.equals(tableStyle);
    }

    // an open table: its style and look, and the row and cell the parse is in
    private static class TableState {
        String styleId;
        boolean firstRow = true;
        boolean firstColumn = true;
        int row;
        int column;
    }

    private String getSpanClass(String styleId) {
        if (!includeCharacterStyleClasses) {
            return null;
        }
        return WordExtractor.toStyleClass(styles.getStyleName(styleId));
    }

    @Override
    public void hyperlinkStart(String link) throws SAXException {
        numberSectionEnd();
        formattingTags.openHyperlink(link);
    }

    @Override
    public void hyperlinkEnd() throws SAXException {
        formattingTags.closeHyperlink();
    }

    @Override
    public void startMath() throws SAXException {
        numberSectionEnd();
        formattingTags.openMath();
    }

    @Override
    public void endMath() throws SAXException {
        formattingTags.closeMath();
    }

    @Override
    public void startParagraph(ParagraphProperties paragraphProperties) throws SAXException {

        //if you're in a table cell and your after the first paragraph
        //make sure to prepend a \n
        if (tableCellDepth > 0 && pWithinCell > 0) {
            xhtml.characters(NEWLINE, 0, 1);
        }

        boolean heading = false;
        if (pDepth == 0 && tableDepth == 0 && sdtDepth == 0) {
            paragraphTag = P;
            String styleClass = null;
            //TIKA-2144 check that styles is not null
            if (paragraphProperties.getStyleID() != null && styles != null) {
                String styleName = styles.getStyleName(paragraphProperties.getStyleID());
                if (styleName != null) {
                    WordExtractor.TagAndStyle tas =
                            WordExtractor.buildParagraphTagAndStyle(styleName, false);
                    paragraphTag = tas.getTag();
                    styleClass = tas.getStyleClass();
                    heading = tas.isHeading();
                }
            }


            if (styleClass == null) {
                xhtml.startElement(paragraphTag);
            } else {
                xhtml.startElement(paragraphTag, "class", styleClass);
            }
            openStructuralTags.push(paragraphTag);
        }

        if (paragraphProperties.isSectionEnd()) {
            // Word neither numbers nor counts an empty paragraph that only ends a section
            unnumberedSectionEnd = new ParagraphProperties(paragraphProperties);
        } else {
            writeParagraphNumber(paragraphProperties);
        }
        // a heading's tag carries its emphasis, as in .doc
        String fontStyleId = null;
        if (!heading && styles != null) {
            fontStyleId = paragraphProperties.getStyleID() != null
                    ? paragraphProperties.getStyleID() : styles.getDefaultParagraphStyleId();
        }
        paragraphFontStyles.push(fontStyleId == null ? NO_STYLE : fontStyleId);
        pDepth++;
    }


    @Override
    public void runContent() throws SAXException {
        numberSectionEnd();
    }

    private void numberSectionEnd() throws SAXException {
        if (unnumberedSectionEnd != null) {
            writeParagraphNumber(unnumberedSectionEnd);
            unnumberedSectionEnd = null;
        }
    }

    @Override
    public void endParagraph() throws SAXException {
        unnumberedSectionEnd = null;
        formattingTags.closeAll();
        if (pDepth == 1 && tableDepth == 0) {
            xhtml.endElement(paragraphTag);
            popExpected(paragraphTag);
        } else if (tableCellDepth > 0 && pWithinCell > 0) {
            xhtml.characters(NEWLINE, 0, 1);
        } else if (tableCellDepth == 0) {
            xhtml.characters(NEWLINE, 0, 1);
        }

        // Emit any pending comment content after the paragraph closes
        // (matching the DOM parser's behavior of appending comments after paragraphs)
        emitPendingComments();

        if (tableCellDepth > 0) {
            pWithinCell++;
        }
        paragraphFontStyles.poll();
        pDepth--;
    }

    private void emitPendingComments() throws SAXException {
        if (pendingCommentIds.isEmpty()) {
            return;
        }
        for (String id : pendingCommentIds) {
            byte[] xml = inlinePartMap.getComment(id);
            if (xml != null) {
                inlineNoteContent(xml, inlinePartMap.getCommentClass(id));
                emittedCommentIds.add(id);
            }
        }
        pendingCommentIds.clear();
    }

    /**
     * Returns the set of comment IDs that were inlined during parsing.
     * Used by the decorator to skip these when dumping remaining comments.
     */
    public java.util.Set<String> getEmittedCommentIds() {
        return emittedCommentIds;
    }

    /**
     * Closes any XHTML elements this handler opened but didn't get a chance to
     * close, in the proper nesting order. Intended ONLY for the catch arm of a
     * caller that swallowed a {@link SAXException} from the inner SAX parser;
     * the normal happy-path flow keeps the trackers in sync via endParagraph
     * / endTableCell / endTableRow / endTable / FormattingTagManager.closeAll.
     * Without this, swallowed exceptions leave dangling {@code <p>}, {@code <td>},
     * {@code <tr>}, {@code <table>}, or formatting tags on the wire that
     * collide with the outer {@code </body></html>}.
     */
    public void closeAnyPending() throws SAXException {
        formattingTags.closeAll();
        // Drain the structural-element stack in reverse open order. This
        // handles nested tables correctly (multiple cells/rows/tables
        // interleaved), unlike per-element counters which lose nesting info.
        while (!openStructuralTags.isEmpty()) {
            String tag = openStructuralTags.pop();
            xhtml.endElement(tag);
        }
        // Reset internal depth/state so subsequent emits start clean.
        tableDepth = 0;
        tableCellDepth = 0;
        pDepth = 0;
        pWithinCell = 0;
    }

    /**
     * Pops {@code openStructuralTags} expecting the given tag on top.
     * If the stack is empty or the top differs, this is a no-op rather than a
     * throw -- the stack is best-effort tracking for closeAnyPending(), and
     * the existing happy-path tests (which don't trigger closeAnyPending) must
     * not be perturbed by stack tracking bugs.
     */
    private void popExpected(String tag) {
        if (!openStructuralTags.isEmpty() && tag.equals(openStructuralTags.peek())) {
            openStructuralTags.pop();
        }
    }

    @Override
    public void startTable() throws SAXException {
        // A <w:tbl> can appear nested inside an outer <w:p> -- corrupt-ish but
        // present in the corpus (e.g., <w:p><w:r>...<wps:txbx><w:txbxContent>
        // <w:tbl>...). At that point a run-level <b>/<i>/<u>/<s>/<a> may be on
        // the SAX stack just above where the <table> is about to land. When a
        // later paragraph inside a cell ends, formattingTags.closeAll() tries
        // to emit </b> for the outer-paragraph state, but <td> is topmost --
        // strict validator rejects the mismatch. Close pending formatting now
        // so the table opens at a clean layer and the outer style is forgotten.
        // Mirrors startSDT()'s same-shape guard.
        formattingTags.closeAll();
        xhtml.startElement("table");
        openStructuralTags.push("table");
        tables.push(new TableState());
        tableDepth++;

    }

    @Override
    public void endTable() throws SAXException {

        xhtml.endElement("table");
        popExpected("table");
        tables.poll();
        tableDepth--;

    }

    @Override
    public void tableProperties(String styleId, boolean firstRow, boolean firstColumn) {
        TableState table = tables.peek();
        if (table != null) {
            table.styleId = styleId;
            table.firstRow = firstRow;
            table.firstColumn = firstColumn;
        }
    }

    @Override
    public void startTableRow() throws SAXException {
        TableState table = tables.peek();
        if (table != null) {
            table.row++;
            table.column = 0;
        }
        xhtml.startElement("tr");
        openStructuralTags.push("tr");
    }

    @Override
    public void endTableRow() throws SAXException {
        xhtml.endElement("tr");
        popExpected("tr");
    }

    @Override
    public void startTableCell() throws SAXException {
        TableState table = tables.peek();
        if (table != null) {
            table.column++;
        }
        xhtml.startElement("td");
        openStructuralTags.push("td");
        tableCellDepth++;
    }

    @Override
    public void endTableCell() throws SAXException {
        xhtml.endElement("td");
        popExpected("td");
        pWithinCell = 0;
        tableCellDepth--;
    }

    @Override
    public void startSDT() throws SAXException {
        formattingTags.closeAll();
        sdtDepth++;
    }

    @Override
    public void endSDT() {
        sdtDepth--;
    }

    @Override
    public void startEditedSection(String editor, Date date,
                                   EditType editType) {
        //no-op
    }

    @Override
    public void endEditedSection() {
        //no-op
    }

    @Override
    public boolean isIncludeDeletedText() {
        return includeDeletedText;
    }

    @Override
    public void footnoteReference(String id) throws SAXException {
        if (id == null) {
            return;
        }
        byte[] xml = inlinePartMap.getFootnote(id);
        if (xml != null) {
            inlineNoteContent(xml, "footnote");
        } else {
            xhtml.characters("[");
            xhtml.characters(id);
            xhtml.characters("]");
        }
    }

    @Override
    public void endnoteReference(String id) throws SAXException {
        if (id == null) {
            return;
        }
        byte[] xml = inlinePartMap.getEndnote(id);
        if (xml != null) {
            inlineNoteContent(xml, "endnote");
        } else {
            xhtml.characters("[");
            xhtml.characters(id);
            xhtml.characters("]");
        }
    }

    @Override
    public void commentReference(String id) throws SAXException {
        if (id != null) {
            pendingCommentIds.add(id);
        }
    }

    private void inlineNoteContent(byte[] xml, String cssClass) throws SAXException {
        // Use the inline part map's relationship map which includes relationships
        // from the footnote/endnote parts (needed for picture resolution)
        Map<String, String> noteRelationships = inlinePartMap.getLinkedRelationships();
        xhtml.startElement("div", "class", cssClass);
        // Track the inner handler so we can call its closeAnyPending() if
        // the inline-note parseSAX aborts mid-element. Without the drain
        // the surrounding </div> mismatches whatever the inner handler
        // left on the SAX stack (<p>/<td>/etc.) and StrictXHTMLValidator
        // propagates a misleading error.
        OOXMLTikaBodyPartHandler innerHandler = new OOXMLTikaBodyPartHandler(xhtml);
        try {
            StrictOOXML.parseSAX(new ByteArrayInputStream(xml),
                    new EmbeddedContentHandler(
                            new OOXMLWordAndPowerPointTextHandler(
                                    innerHandler,
                                    noteRelationships)),
                    parseContext);
        } catch (TikaException | IOException | SAXException e) {
            innerHandler.closeAnyPending();
            XMLParserLimitException.throwIfLimitReached(e);
            xhtml.characters("[" + cssClass + " parse error]");
        }
        xhtml.endElement("div");
    }

    @Override
    public boolean isIncludeMoveFromText() {
        return includeMoveFromText;
    }

    @Override
    public void embeddedOLERef(String relId, String progId, String emfImageRId)
            throws SAXException {
        if (relId == null) {
            return;
        }
        if ((progId != null && !progId.isEmpty()) ||
                (emfImageRId != null && !emfImageRId.isEmpty())) {
            EmbeddedPartMetadata epm = new EmbeddedPartMetadata(emfImageRId);
            if (progId != null && !progId.isEmpty()) {
                epm.setProgId(progId);
            }
            embeddedPartMetadataMap.put(relId, epm);
        }
        AttributesImpl attributes = new AttributesImpl();
        attributes.addAttribute("", "class", "class", "CDATA", "embedded");
        attributes.addAttribute("", "id", "id", "CDATA", relId);
        xhtml.startElement("div", attributes);
        xhtml.endElement("div");
    }

    public Map<String, EmbeddedPartMetadata> getEmbeddedPartMetadataMap() {
        return embeddedPartMetadataMap;
    }

    @Override
    public void linkedOLERef(String relId) throws SAXException {
        if (relId == null) {
            return;
        }
        if (metadata != null) {
            metadata.set(Office.HAS_LINKED_OLE_OBJECTS, true);
        }
        // Emit as an external reference anchor - linked OLE objects reference external files
        AttributesImpl attributes = new AttributesImpl();
        attributes.addAttribute("", "class", "class", "CDATA", "external-ref-linkedOle");
        attributes.addAttribute("", "id", "id", "CDATA", relId);
        xhtml.startElement("a", attributes);
        xhtml.endElement("a");
    }

    @Override
    public void embeddedPicRef(String picFileName, String picDescription) throws SAXException {

        AttributesImpl attr = new AttributesImpl();
        if (picFileName != null) {
            attr.addAttribute("", "src", "src", "CDATA", "embedded:" + picFileName);
        }
        if (picDescription != null) {
            attr.addAttribute("", "alt", "alt", "CDATA", picDescription);
        }

        xhtml.startElement("img", attr);
        xhtml.endElement("img");


    }

    @Override
    public void fieldCodeHyperlinkStart(String link) throws SAXException {
        if (metadata != null) {
            metadata.set(Office.HAS_FIELD_HYPERLINKS, true);
        }
        hyperlinkStart(link);
    }

    @Override
    public void externalRef(String fieldType, String url) throws SAXException {
        if (url == null || url.isEmpty()) {
            return;
        }
        if (metadata != null) {
            if ("hlinkHover".equals(fieldType)) {
                metadata.set(Office.HAS_HOVER_HYPERLINKS, true);
            } else if ("vml-shape-href".equals(fieldType)) {
                metadata.set(Office.HAS_VML_HYPERLINKS, true);
            } else {
                metadata.set(Office.HAS_FIELD_HYPERLINKS, true);
            }
        }
        AttributesImpl attr = new AttributesImpl();
        attr.addAttribute("", "class", "class", "CDATA", "external-ref-" + fieldType);
        attr.addAttribute("", "href", "href", "CDATA", url);
        xhtml.startElement("a", attr);
        xhtml.endElement("a");
    }

    @Override
    public void startBookmark(String id, String name) throws SAXException {
        //skip bookmarks within hyperlinks
        if (name != null && !formattingTags.isHyperlinkActive()) {
            xhtml.startElement("a", "name", name);
            xhtml.endElement("a");
        }
    }

    @Override
    public void endBookmark(String id) {
        //no-op
    }

    private void writeParagraphNumber(ParagraphProperties paragraphProperties)
            throws SAXException {
        if (listManager == null) {
            return;
        }
        int numId = paragraphProperties.getNumId();
        int ilvl = paragraphProperties.getIlvl();
        if (numId < 0 && styles != null) {
            // no numbering of its own: the paragraph style may carry it
            String styleId = paragraphProperties.getStyleID() != null
                    ? paragraphProperties.getStyleID() : styles.getDefaultParagraphStyleId();
            numId = styles.getNumId(styleId);
            if (numId > 0 && ilvl < 0) {
                ilvl = styleLevel(numId, styleId);
            }
        }
        if (numId < 0) {
            return;
        }
        if (ilvl < 0) {
            ilvl = 0;
        }
        String number = listManager.getFormattedNumber(BigInteger.valueOf(numId), ilvl);
        if (number != null) {
            xhtml.characters(number);
        }

    }

    // the level whose w:pStyle names the style wins over the style's own w:ilvl
    private int styleLevel(int numId, String styleId) {
        String id = styleId;
        for (int i = 0; id != null && i < MAX_BASED_ON_DEPTH; i++) {
            int ilvl = listManager.getStyleLevel(numId, id);
            if (ilvl >= 0) {
                return ilvl;
            }
            id = styles.getBasedOn(id);
        }
        return styles.getIlvl(styleId);
    }
}
