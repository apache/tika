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
package org.apache.tika.parser.odf;

import static org.apache.tika.sax.XHTMLContentHandler.XHTML;

import java.io.IOException;
import java.util.ArrayDeque;
import java.util.BitSet;
import java.util.Deque;
import java.util.HashMap;
import java.util.Map;
import java.util.Stack;
import javax.xml.namespace.QName;

import org.apache.commons.codec.binary.Base64;
import org.xml.sax.Attributes;
import org.xml.sax.ContentHandler;
import org.xml.sax.SAXException;
import org.xml.sax.helpers.AttributesImpl;

import org.apache.tika.exception.TikaException;
import org.apache.tika.extractor.EmbeddedDocumentExtractor;
import org.apache.tika.extractor.EmbeddedDocumentUtil;
import org.apache.tika.io.TikaInputStream;
import org.apache.tika.metadata.Metadata;
import org.apache.tika.metadata.TikaCoreProperties;
import org.apache.tika.parser.ParseContext;
import org.apache.tika.sax.ElementMappingContentHandler;
import org.apache.tika.sax.XHTMLContentHandler;
import org.apache.tika.utils.StringUtils;

/*
    Handler for the body element or odt flat files and content.xml of
    traditional compressed odt files
 */
class OpenDocumentBodyHandler extends ElementMappingContentHandler {

    public static final String TEXT_NS = "urn:oasis:names:tc:opendocument:xmlns:text:1.0";
    public static final String TABLE_NS = "urn:oasis:names:tc:opendocument:xmlns:table:1.0";
    public static final String STYLE_NS = "urn:oasis:names:tc:opendocument:xmlns:style:1.0";
    public static final String FORMATTING_OBJECTS_NS =
            "urn:oasis:names:tc:opendocument:xmlns:xsl-fo-compatible:1.0";
    public static final String OFFICE_NS = "urn:oasis:names:tc:opendocument:xmlns:office:1.0";
    public static final String SVG_NS = "urn:oasis:names:tc:opendocument:xmlns:svg-compatible:1.0";
    public static final String PRESENTATION_NS =
            "urn:oasis:names:tc:opendocument:xmlns:presentation:1.0";
    public static final String DRAW_NS = "urn:oasis:names:tc:opendocument:xmlns:drawing:1.0";
    public static final String XLINK_NS = "http://www.w3.org/1999/xlink";
    protected static final char[] TAB = new char[]{'\t'};
    private static final String BINARY_DATA = "binary-data";
    private static final Attributes EMPTY_ATTRIBUTES = new AttributesImpl();
    private static final NullListStyle NULL_LIST_STYLE = new NullListStyle();

    /**
     * Mappings between ODF tag names and XHTML tag names
     * (including attributes). All other tag names/attributes are ignored
     * and left out from event stream.
     */
    private static final HashMap<QName, TargetElement> MAPPINGS =
            new HashMap<>();
    private static final char[] SPACE = new char[]{' '};
    private static final String CLASS = "class";
    // ODF 1.2+ sheet limits
    private static final int MAX_COLUMNS = 16384;
    private static final int MAX_ROWS = 1048576;
    // with includeMissingRows: keeps a 1M-row gap below the zip-bomb guard's 1M-char threshold
    private static final int MAX_EMPTY_ROWS_WRITTEN = 100_000;
    private static final Attributes ANNOTATION_ATTRIBUTES = buildAttributes(CLASS, "annotation");
    private static final Attributes NOTE_ATTRIBUTES = buildAttributes(CLASS, "note");
    private static final Attributes NOTES_ATTRIBUTES = buildAttributes(CLASS, "notes");

    static {
        // general mappings of text:-tags
        MAPPINGS.put(new QName(TEXT_NS, "p"), new TargetElement(XHTML, "p"));
        // text:h-tags are mapped specifically in startElement/endElement
        MAPPINGS.put(new QName(TEXT_NS, "line-break"), new TargetElement(XHTML, "br"));
        MAPPINGS.put(new QName(TEXT_NS, "list-item"), new TargetElement(XHTML, "li"));
        MAPPINGS.put(new QName(TEXT_NS, "note"), new TargetElement(XHTML, "span"));
        MAPPINGS.put(new QName(OFFICE_NS, "annotation"), new TargetElement(XHTML,
                "span"));
        MAPPINGS.put(new QName(PRESENTATION_NS, "notes"), new TargetElement(XHTML,
                "span"));
        MAPPINGS.put(new QName(DRAW_NS, "object"), new TargetElement(XHTML,
                "object"));
        MAPPINGS.put(new QName(DRAW_NS, "text-box"), new TargetElement(XHTML, "div"));
        MAPPINGS.put(new QName(SVG_NS, "title"), new TargetElement(XHTML, "span"));
        MAPPINGS.put(new QName(SVG_NS, "desc"), new TargetElement(XHTML, "span"));
        MAPPINGS.put(new QName(TEXT_NS, "span"), new TargetElement(XHTML, "span"));

        final HashMap<QName, QName> aAttsMapping = new HashMap<>();
        aAttsMapping.put(new QName(XLINK_NS, "href"), new QName("href"));
        aAttsMapping.put(new QName(XLINK_NS, "title"), new QName("title"));
        MAPPINGS.put(new QName(TEXT_NS, "a"), new TargetElement(XHTML, "a",
                aAttsMapping));
        MAPPINGS.put(new QName(DRAW_NS, "a"), new TargetElement(XHTML, "a",
                aAttsMapping));

        // create HTML tables from table:-tags
        MAPPINGS.put(new QName(TABLE_NS, "table"), new TargetElement(XHTML, "table"));
        // number-rows-repeated: see RepeatedElementHandler
        MAPPINGS.put(new QName(TABLE_NS, "table-row"), new TargetElement(XHTML, "tr"));
        // special mapping for rowspan/colspan attributes
        final HashMap<QName, QName> tableCellAttsMapping = new HashMap<>();
        tableCellAttsMapping
                .put(new QName(TABLE_NS, "number-columns-spanned"), new QName("colspan"));
        tableCellAttsMapping.put(new QName(TABLE_NS, "number-rows-spanned"), new QName("rowspan"));
        // number-columns-repeated: see RepeatedElementHandler
        MAPPINGS.put(new QName(TABLE_NS, "table-cell"),
                new TargetElement(XHTML, "td", tableCellAttsMapping));
    }

    private final ContentHandler handler;
    private final RepeatedElementHandler repeatedCells;
    private final RepeatedElementHandler repeatedRows;
    private final ParseContext parseContext;
    private final BitSet textNodeStack = new BitSet();
    //have we written the start style tags
    //yet for the current text style
    boolean hasWrittenStartStyleTags = false;
    //if we're in a binary-data tag
    boolean inBinaryData = false;
    private boolean inDrawImage = false;
    private boolean binaryDataIsBodyPicture = false;
    //per open draw:frame: true once it has a draw:object; a later draw:image is that object's rendering
    private final Deque<Boolean> frameHasObject = new ArrayDeque<>();
    private EmbeddedDocumentExtractor embeddedDocumentExtractor;
    private StringBuilder base64BinaryDataBuffer = new StringBuilder();
    private int nodeDepth = 0;
    private int completelyFiltered = 0;
    private Stack<String> headingStack = new Stack<>();
    private Map<String, TextStyle> paragraphTextStyleMap = new HashMap<>();
    private Map<String, TextStyle> textStyleMap = new HashMap<>();
    private Map<String, ListStyle> listStyleMap = new HashMap<>();
    private String currParagraphStyleName; //paragraph style name
    private TextStyle currTextStyle; //this is the text style for particular spans/paragraphs
    private String currTextStyleName;
    private Stack<ListStyle> listStyleStack = new Stack<>();
    private ListStyle listStyle;
    // True if we are currently in the named style:
    private boolean curUnderlined;
    private boolean curBold;
    private boolean curItalic;
    private int pDepth = 0;
    // Nesting depth of <a> (text:a / draw:a) elements. While > 0, style tag
    // emission is suppressed so b/i/u never close across an open <a> (which
    // would produce cross-nested XHTML like <a><b>...</a></b>). The tradeoff
    // is that bold/italic/underline runs that begin or end inside a link lose
    // their formatting in the captured XHTML.
    private int anchorDepth = 0;
    OpenDocumentBodyHandler(ContentHandler handler, ParseContext parseContext, Metadata metadata) {
        this(handler, parseContext, metadata, false);
    }

    OpenDocumentBodyHandler(ContentHandler handler, ParseContext parseContext, Metadata metadata,
                            boolean includeMissingRows) {
        this(new RepeatedElementHandler(handler, "tr", "table", MAX_ROWS,
                includeMissingRows ? MAX_EMPTY_ROWS_WRITTEN : 0, "td",
                new RepeatedElementHandler.Budget(metadata)), parseContext);
    }

    private OpenDocumentBodyHandler(RepeatedElementHandler rows, ParseContext parseContext) {
        this(new RepeatedElementHandler(rows, "td", "tr", MAX_COLUMNS, Long.MAX_VALUE, null,
                rows.budget()), rows, parseContext);
    }

    private OpenDocumentBodyHandler(RepeatedElementHandler cells, RepeatedElementHandler rows,
                                    ParseContext parseContext) {
        super(cells, MAPPINGS);
        this.handler = cells;
        this.repeatedCells = cells;
        this.repeatedRows = rows;
        this.parseContext = parseContext;
    }

    /**
     * Writes table content still held for repeat handling. Call when the parse fails,
     * so the partly read row is not lost.
     */
    void flushBuffered(Exception cause) {
        try {
            repeatedCells.flushBuffered();
            repeatedRows.flushBuffered();
        } catch (SAXException e) {
            cause.addSuppressed(e);
        }
    }

    private static int parseRepeat(String value) {
        if (value == null) {
            return 1;
        }
        try {
            return Math.max(1, Integer.parseInt(value.trim()));
        } catch (NumberFormatException e) {
            return 1;
        }
    }

    private static Attributes buildAttributes(String key, String value) {
        AttributesImpl attrs = new AttributesImpl();
        attrs.addAttribute("", key, key, "CDATA", value);
        return attrs;
    }

    @Override
    public void characters(char[] ch, int start, int length) throws SAXException {
        if (inBinaryData) {
            base64BinaryDataBuffer.append(ch, start, length);
            return;
        }
        // only forward content of tags from text:-namespace
        if (completelyFiltered == 0 && nodeDepth > 0 && textNodeStack.get(nodeDepth - 1)) {
            if (!hasWrittenStartStyleTags) {
                updateStyleTags();
                hasWrittenStartStyleTags = true;
            }
            super.characters(ch, start, length);
        }
    }

    // helper for checking tags which need complete filtering
    // (with sub-tags)
    private boolean needsCompleteFiltering(String namespaceURI, String localName) {
        if (TEXT_NS.equals(namespaceURI)) {
            return localName.endsWith("-template") || localName.endsWith("-style");
        }
        return TABLE_NS.equals(namespaceURI) && "covered-table-cell".equals(localName);
    }
            //<p> can appear inside comments and other things that are already inside <p>
    //we need to track our pDepth and only output <p> if we're at the main level

    // map the heading level to <hX> HTML tags
    private String getXHTMLHeaderTagName(Attributes atts) {
        String depthStr = atts.getValue(TEXT_NS, "outline-level");
        if (depthStr == null) {
            return "h1";
        }

        int depth = Integer.parseInt(depthStr);
        if (depth >= 6) {
            return "h6";
        } else if (depth <= 1) {
            return "h1";
        } else {
            return "h" + depth;
        }
    }

    /**
     * Check if a node is a text node
     */
    private boolean isTextNode(String namespaceURI, String localName) {
        if (TEXT_NS.equals(namespaceURI) && !localName.equals("page-number") &&
                !localName.equals("page-count")) {
            return true;
        }
        if (SVG_NS.equals(namespaceURI)) {
            return "title".equals(localName) || "desc".equals(localName);
        }
        return false;
    }

    private void startList(String name) throws SAXException {
        ListStyle style = null;
        if (name == null || ! listStyleMap.containsKey(name)) {
            style = NULL_LIST_STYLE;
        } else {
            style = listStyleMap.get(name);
        }
        String elementName = style.getTag();
        listStyleStack.push(style);
        handler.startElement(XHTML, elementName, elementName, EMPTY_ATTRIBUTES);
    }

    private void endList() throws SAXException {
        String elementName = "ul";
        if (! listStyleStack.isEmpty()) {
            ListStyle style = listStyleStack.pop();
            elementName = style != null ? style.getTag() : "ul";
        }
        handler.endElement(XHTML, elementName, elementName);
    }

    private void startSpan(String name) throws SAXException {
        if (name == null) {
            return;
        }
        currTextStyle = textStyleMap.get(name);
        hasWrittenStartStyleTags = false;
    }

    private void startParagraph(String styleName) throws SAXException {
        if (pDepth == 0) {
            handler.startElement(XHTML, "p", "p", EMPTY_ATTRIBUTES);
            if (styleName != null) {
                currTextStyle = paragraphTextStyleMap.get(styleName);
            }
            hasWrittenStartStyleTags = false;
        } else {
            handler.characters(SPACE, 0, SPACE.length);
        }
        pDepth++;
    }

    private void endParagraph() throws SAXException {
        closeStyleTags();
        if (pDepth == 1) {
            handler.endElement(XHTML, "p", "p");
        } else {
            handler.characters(SPACE, 0, SPACE.length);
        }
        pDepth--;

    }

    private void updateStyleTags() throws SAXException {

        // Suppress style-tag flips while inside a <a> -- emitting </b>/</i>/</u>
        // here would cross-nest with the open anchor and produce malformed XHTML.
        if (anchorDepth > 0) {
            return;
        }
        if (currTextStyle == null) {
            closeStyleTags();
            return;
        }
        if (currTextStyle.bold != curBold) {
            // Enforce nesting -- must close s and i tags
            if (curUnderlined) {
                handler.endElement(XHTML, "u", "u");
                curUnderlined = false;
            }
            if (curItalic) {
                handler.endElement(XHTML, "i", "i");
                curItalic = false;
            }
            if (currTextStyle.bold) {
                handler.startElement(XHTML, "b", "b", EMPTY_ATTRIBUTES);
            } else {
                handler.endElement(XHTML, "b", "b");
            }
            curBold = currTextStyle.bold;
        }

        if (currTextStyle.italic != curItalic) {
            // Enforce nesting -- must close s tag
            if (curUnderlined) {
                handler.endElement(XHTML, "u", "u");
                curUnderlined = false;
            }
            if (currTextStyle.italic) {
                handler.startElement(XHTML, "i", "i", EMPTY_ATTRIBUTES);
            } else {
                handler.endElement(XHTML, "i", "i");
            }
            curItalic = currTextStyle.italic;
        }

        if (currTextStyle.underlined != curUnderlined) {
            if (currTextStyle.underlined) {
                handler.startElement(XHTML, "u", "u", EMPTY_ATTRIBUTES);
            } else {
                handler.endElement(XHTML, "u", "u");
            }
            curUnderlined = currTextStyle.underlined;
        }
    }

    private void endSpan() throws SAXException {
        updateStyleTags();
    }

    /**
     * Returns true for ODF elements that shouldn't sit inside open inline-style
     * tags. When such an element opens while {@code <b>/<i>/<u>} are on the SAX
     * stack, the inline tags would trap the new element underneath them;
     * subsequent style flips inside would emit close events that don't match
     * the topmost open element. The startElement handler closes pending style
     * tags before opening any of these.
     * <p>
     * Two cases qualify:
     * <ul>
     *   <li>Block-level XHTML targets (draw:text-box, table/row/cell, list-item)
     *       — opening a block under inline styles produces malformed XHTML even
     *       if the SAX stream happened to balance.</li>
     *   <li>svg:title / svg:desc — empty or near-empty inline elements that map
     *       to {@code <span>} via MAPPINGS. When their parent {@code <text:span>}
     *       had a bold/italic/underline style, the outer {@code <b>/<i>/<u>}
     *       is still on top of the SAX stack when the svg's {@code <span>}
     *       opens; the existing endElement closeStyleTags then tries to close
     *       {@code </b>} while the svg span is topmost, which the strict
     *       validator (correctly) rejects.</li>
     * </ul>
     * text:p / text:h / text:list / annotation / note / notes / a are handled
     * by their own branches in startElement and never reach the default
     * branch where this check is used.
     */
    private static boolean closeStylesBeforeOpen(String uri, String localName) {
        if (DRAW_NS.equals(uri) && ("text-box".equals(localName) || "object".equals(localName))) {
            return true;
        }
        if (TABLE_NS.equals(uri) &&
                ("table".equals(localName) || "table-row".equals(localName)
                        || "table-cell".equals(localName))) {
            return true;
        }
        if (SVG_NS.equals(uri) && ("title".equals(localName) || "desc".equals(localName))) {
            return true;
        }
        return TEXT_NS.equals(uri) && "list-item".equals(localName);
    }

    private void closeStyleTags() throws SAXException {
        // Same reasoning as in updateStyleTags: never emit style-tag closes
        // while a <a> is on the stack -- the </b>/</i>/</u> would land in the
        // wrong place and the strict validator (or any SAX parser) would reject
        // the resulting XHTML.
        if (anchorDepth > 0) {
            return;
        }
        // Close any still open style tags
        if (curUnderlined) {
            handler.endElement(XHTML, "u", "u");
            curUnderlined = false;
        }
        if (curItalic) {
            handler.endElement(XHTML, "i", "i");
            curItalic = false;
        }
        if (curBold) {
            handler.endElement(XHTML, "b", "b");
            curBold = false;
        }
        currTextStyle = null;
        hasWrittenStartStyleTags = false;
    }

    @Override
    public void startElement(String namespaceURI, String localName, String qName, Attributes attrs)
            throws SAXException {

        if (DRAW_NS.equals(namespaceURI) && "image".equals(localName)) {
            // Close any pending inline styles (e.g., a <b> opened lazily by a
            // prior <text:span>) before emitting the <img> -- without this
            // the <img> lands inside <b>, the styles are never flushed, and
            // <b> reaches endDocument unbalanced.
            closeStyleTags();
            String link = attrs.getValue(XLINK_NS, "href");
            AttributesImpl attr = new AttributesImpl();
            if (!StringUtils.isEmpty(link)) {
                attr.addAttribute("", "src", "src", "CDATA", "embedded:" + link);
            }
            handler.startElement(XHTMLContentHandler.XHTML, "img", "img", attr);
            handler.endElement(XHTMLContentHandler.XHTML, "img", "img");
        }

        if (DRAW_NS.equals(namespaceURI)) {
            if ("frame".equals(localName)) {
                frameHasObject.push(false);
            } else if (("object".equals(localName) || "object-ole".equals(localName))
                    && !frameHasObject.isEmpty()) {
                frameHasObject.pop();
                frameHasObject.push(true);
            } else if ("image".equals(localName)) {
                inDrawImage = true;
            }
        }

        if (BINARY_DATA.equals(localName)) {
            inBinaryData = true;
            binaryDataIsBodyPicture = inDrawImage && !Boolean.TRUE.equals(frameHasObject.peek());
            return;
        }
        // keep track of current node type. If it is a text node,
        // a bit at the current depth its set in textNodeStack.
        // characters() checks the top bit to determine, if the
        // actual node is a text node to print out nodeDepth contains
        // the depth of the current node and also marks top of stack.
        assert nodeDepth >= 0;

        // Set styles
        if (STYLE_NS.equals(namespaceURI) && "style".equals(localName)) {
            String family = attrs.getValue(STYLE_NS, "family");
            if ("text".equals(family)) {
                currTextStyle = new TextStyle();
                currTextStyleName = attrs.getValue(STYLE_NS, "name");
            } else if ("paragraph".equals(family)) {
                currTextStyle = new TextStyle();
                currParagraphStyleName = attrs.getValue(STYLE_NS, "name");
            }
        } else if (TEXT_NS.equals(namespaceURI) && "list-style".equals(localName)) {
            listStyle = new ListStyle();
            String name = attrs.getValue(STYLE_NS, "name");
            listStyleMap.put(name, listStyle);
        } else if (currTextStyle != null && STYLE_NS.equals(namespaceURI) &&
                "text-properties".equals(localName)) {
            String fontStyle = attrs.getValue(FORMATTING_OBJECTS_NS, "font-style");
            if ("italic".equals(fontStyle) || "oblique".equals(fontStyle)) {
                currTextStyle.italic = true;
            }
            String fontWeight = attrs.getValue(FORMATTING_OBJECTS_NS, "font-weight");
            if ("bold".equals(fontWeight) || "bolder".equals(fontWeight) ||
                    (fontWeight != null && Character.isDigit(fontWeight.charAt(0)) &&
                     Integer.parseInt(fontWeight) > 500)) {
                currTextStyle.bold = true;
            }
            String underlineStyle = attrs.getValue(STYLE_NS, "text-underline-style");
            if (underlineStyle != null && !underlineStyle.equals("none")) {
                currTextStyle.underlined = true;
            }
        } else if (listStyle != null && TEXT_NS.equals(namespaceURI)) {
            if ("list-level-style-bullet".equals(localName)) {
                listStyle.ordered = false;
            } else if ("list-level-style-number".equals(localName)) {
                listStyle.ordered = true;
            }
        }

        textNodeStack.set(nodeDepth++, isTextNode(namespaceURI, localName));
        // filter *all* content of some tags
        assert completelyFiltered >= 0;

        if (needsCompleteFiltering(namespaceURI, localName)) {
            completelyFiltered++;
        }
        // call next handler if no filtering
        if (completelyFiltered == 0) {
            if (TABLE_NS.equals(namespaceURI) && "table-cell".equals(localName)) {
                repeatedCells.repeatNext(
                        parseRepeat(attrs.getValue(TABLE_NS, "number-columns-repeated")));
            } else if (TABLE_NS.equals(namespaceURI) && "table-row".equals(localName)) {
                repeatedRows.repeatNext(
                        parseRepeat(attrs.getValue(TABLE_NS, "number-rows-repeated")));
            }
            // special handling of text:h, that are directly passed
            // to incoming handler
            if (TEXT_NS.equals(namespaceURI) && "h".equals(localName)) {
                final String el = headingStack.push(getXHTMLHeaderTagName(attrs));
                handler.startElement(XHTMLContentHandler.XHTML, el, el, EMPTY_ATTRIBUTES);
            } else if (TEXT_NS.equals(namespaceURI) && "list".equals(localName)) {
                startList(attrs.getValue(TEXT_NS, "style-name"));
            } else if (TEXT_NS.equals(namespaceURI) && "span".equals(localName)) {
                startSpan(attrs.getValue(TEXT_NS, "style-name"));
            } else if (TEXT_NS.equals(namespaceURI) && "p".equals(localName)) {
                startParagraph(attrs.getValue(TEXT_NS, "style-name"));
            } else if (TEXT_NS.equals(namespaceURI) && "s".equals(localName)) {
                handler.characters(SPACE, 0, 1);
            } else if ("annotation".equals(localName)) {
                closeStyleTags();
                handler.startElement(XHTML, "p", "p", ANNOTATION_ATTRIBUTES);
            } else if ("note".equals(localName)) {
                closeStyleTags();
                handler.startElement(XHTML, "p", "p", NOTE_ATTRIBUTES);
            } else if ("notes".equals(localName)) {
                closeStyleTags();
                handler.startElement(XHTML, "p", "p", NOTES_ATTRIBUTES);
            } else if ("a".equals(localName)) {
                // Suppress any pending style flip before opening the anchor,
                // and bump the depth so style emission stays quiet while we're
                // inside it. See updateStyleTags / closeStyleTags.
                anchorDepth++;
                super.startElement(namespaceURI, localName, qName, attrs);
            } else if (closeStylesBeforeOpen(namespaceURI, localName)) {
                // Elements that mustn't open under <b>/<i>/<u>: block-level
                // structural elements (draw:text-box -> <div>, table:table ->
                // <table>, etc.) and svg:title / svg:desc inline shells that
                // map to <span>. Closing pending style tags first ensures the
                // new element opens at body/paragraph/span level, not nested
                // under stale inline styling. If there's still text to emit at
                // the same style after the element closes, updateStyleTags()
                // will reopen them.
                closeStyleTags();
                super.startElement(namespaceURI, localName, qName, attrs);
            } else {
                super.startElement(namespaceURI, localName, qName, attrs);
            }
        }
    }

    @Override
    public void endElement(String namespaceURI, String localName, String qName)
            throws SAXException {
        if (DRAW_NS.equals(namespaceURI)) {
            if ("frame".equals(localName)) {
                frameHasObject.poll();
            } else if ("image".equals(localName)) {
                inDrawImage = false;
            }
        }
        if (BINARY_DATA.equals(localName)) {
            inBinaryData = false;
            try {
                processBinaryData();
            } catch (IOException | TikaException e) {
                throw new SAXException(e);
            }
            return;
        }
        if (STYLE_NS.equals(namespaceURI) && "style".equals(localName)) {
            if (currTextStyle != null && currTextStyleName != null) {
                textStyleMap.put(currTextStyleName, currTextStyle);
                currTextStyleName = null;
                currTextStyle = null;
            } else if (currTextStyle != null && currParagraphStyleName != null) {
                paragraphTextStyleMap.put(currParagraphStyleName, currTextStyle);
                currParagraphStyleName = null;
                currTextStyle = null;
            }
        } else if (TEXT_NS.equals(namespaceURI) && "list-style".equals(localName)) {
            listStyle = null;
        }

        // call next handler if no filtering
        if (completelyFiltered == 0) {
            // special handling of text:h, that are directly passed
            // to incoming handler
            if (TEXT_NS.equals(namespaceURI) && "h".equals(localName)) {
                final String el = headingStack.pop();
                closeStyleTags();
                handler.endElement(namespaceURI, el, el);
            } else if (TEXT_NS.equals(namespaceURI) && "list".equals(localName)) {
                endList();
            } else if (TEXT_NS.equals(namespaceURI) && "span".equals(localName)) {
                currTextStyle = null;
                hasWrittenStartStyleTags = false;
            } else if (TEXT_NS.equals(namespaceURI) && "p".equals(localName)) {
                endParagraph();
            } else if ("annotation".equals(localName) || "note".equals(localName) ||
                    "notes".equals(localName)) {
                closeStyleTags();
                handler.endElement(namespaceURI, "p", "p");
            } else if ("a".equals(localName)) {
                // closeStyleTags is a no-op while anchorDepth > 0, but we keep
                // the call so any future change to its semantics still runs
                // here. Decrement only after </a> has been emitted so the
                // suppression covers the close itself.
                closeStyleTags();
                super.endElement(namespaceURI, localName, qName);
                if (anchorDepth > 0) {
                    anchorDepth--;
                }
            } else if (SVG_NS.equals(namespaceURI)
                    && ("title".equals(localName) || "desc".equals(localName))) {
                // svg:title / svg:desc map through MAPPINGS to <span>. If a
                // <b>/<i>/<u> opened inside (via text:span style) is still
                // on top when </span> fires, we'd cross-nest. Close pending
                // style tags before the parent close. Other text:span lazy-
                // close paths (via characters() -> updateStyleTags) are
                // unaffected because this branch only triggers on these
                // specific elements.
                closeStyleTags();
                super.endElement(namespaceURI, localName, qName);
            } else {
                super.endElement(namespaceURI, localName, qName);
            }

            // special handling of tabulators
            if (TEXT_NS.equals(namespaceURI) &&
                    ("tab-stop".equals(localName) || "tab".equals(localName))) {
                this.characters(TAB, 0, TAB.length);
            }
        }

        // revert filter for *all* content of some tags
        if (needsCompleteFiltering(namespaceURI, localName)) {
            completelyFiltered--;
        }
        assert completelyFiltered >= 0;

        // reduce current node depth
        nodeDepth--;
        assert nodeDepth >= 0;
    }

    private void processBinaryData() throws IOException, SAXException, TikaException {

        byte[] bytes = Base64.decodeBase64(base64BinaryDataBuffer.toString());
        //clear state before parsing
        base64BinaryDataBuffer.setLength(0);
        inBinaryData = false;

        if (embeddedDocumentExtractor == null) {
            embeddedDocumentExtractor =
                    EmbeddedDocumentUtil.getEmbeddedDocumentExtractor(parseContext);
        }
        Metadata embeddedMetadata = Metadata.newInstance(parseContext);
        if (binaryDataIsBodyPicture) {
            embeddedMetadata.set(TikaCoreProperties.EMBEDDED_RESOURCE_TYPE,
                    TikaCoreProperties.EmbeddedResourceType.INLINE.toString());
        }
        if (embeddedDocumentExtractor.shouldParseEmbedded(embeddedMetadata, parseContext)) {
            try (TikaInputStream tis = TikaInputStream.get(bytes)) {
                embeddedDocumentExtractor.parseEmbedded(tis, handler, embeddedMetadata, parseContext, true);
            }
        }
    }

    @Override
    public void startPrefixMapping(String prefix, String uri) {
        // remove prefix mappings as they should not occur in XHTML
    }

    @Override
    public void endPrefixMapping(String prefix) {
        // remove prefix mappings as they should not occur in XHTML
    }

    private interface Style {
    }

    private static class TextStyle implements Style {
        public boolean italic;
        public boolean bold;
        public boolean underlined;

        @Override
        public String toString() {
            return "TextStyle{" + "italic=" + italic + ", bold=" + bold + ", underlined=" +
                    underlined + '}';
        }
    }

    private static class ListStyle implements Style {
        public boolean ordered;
        public String getTag() {
            return ordered ? "ol" : "ul";
        }
    }

    private static class NullListStyle extends ListStyle {
        NullListStyle() {
            ordered = false;
        }

        @Override
        public String getTag() {
            return "ul";
        }
    }


}
