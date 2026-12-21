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
package org.apache.tika.sax;

import java.io.IOException;
import java.io.OutputStream;
import java.io.OutputStreamWriter;
import java.io.StringWriter;
import java.io.UnsupportedEncodingException;
import java.io.Writer;
import java.util.ArrayDeque;
import java.util.Arrays;
import java.util.Collections;
import java.util.Deque;
import java.util.IdentityHashMap;
import java.util.Iterator;
import java.util.List;
import java.util.Locale;
import java.util.Set;

import org.commonmark.Extension;
import org.commonmark.ext.gfm.strikethrough.Strikethrough;
import org.commonmark.ext.gfm.strikethrough.StrikethroughExtension;
import org.commonmark.ext.gfm.tables.TableBlock;
import org.commonmark.ext.gfm.tables.TableBody;
import org.commonmark.ext.gfm.tables.TableCell;
import org.commonmark.ext.gfm.tables.TableHead;
import org.commonmark.ext.gfm.tables.TableRow;
import org.commonmark.ext.gfm.tables.TablesExtension;
import org.commonmark.node.BlockQuote;
import org.commonmark.node.BulletList;
import org.commonmark.node.Code;
import org.commonmark.node.Document;
import org.commonmark.node.Emphasis;
import org.commonmark.node.FencedCodeBlock;
import org.commonmark.node.HardLineBreak;
import org.commonmark.node.Heading;
import org.commonmark.node.HtmlBlock;
import org.commonmark.node.HtmlInline;
import org.commonmark.node.Image;
import org.commonmark.node.Link;
import org.commonmark.node.ListBlock;
import org.commonmark.node.ListItem;
import org.commonmark.node.Node;
import org.commonmark.node.OrderedList;
import org.commonmark.node.Paragraph;
import org.commonmark.node.StrongEmphasis;
import org.commonmark.node.Text;
import org.commonmark.node.ThematicBreak;
import org.commonmark.renderer.markdown.MarkdownRenderer;
import org.xml.sax.Attributes;
import org.xml.sax.SAXException;
import org.xml.sax.helpers.DefaultHandler;

/**
 * SAX event handler that writes content as Markdown.
 * Supports headings, paragraphs, bold, italic, strikethrough, links, images,
 * lists (ordered and unordered, including nested), tables (GFM pipe tables, or HTML
 * when a table has merged cells, a nested table, or a list, heading, blockquote or
 * code block in a cell, none of which a pipe table can express; see
 * {@link #setTableMode(TableMode)}),
 * code blocks, inline code, blockquotes, horizontal rules, and definition
 * lists. Each page, slide or sheet of the document starts with an HTML comment
 * ({@code <!-- page 3 -->}, {@code <!-- slide 2 -->}, {@code <!-- sheet 1 -->}).
 * <p>
 * The handler builds a <a href="https://github.com/commonmark/commonmark-java">
 * commonmark-java</a> document model from the SAX event stream and renders it
 * with commonmark's {@code MarkdownRenderer}. Document text is added to the
 * model as raw literals, so escaping of Markdown metacharacters — including
 * characters that would otherwise break out of a link, image, or table cell —
 * is performed in one place by the renderer rather than at each emit site.
 * <p>
 * The handler tolerates malformed input (unbalanced or misnested tags): block
 * elements are always attached at a structurally valid point so a well-formed
 * document model is rendered regardless of the event stream.
 * <p>
 * Content within &lt;script&gt; and &lt;style&gt; tags is ignored.
 *
 * @since Apache Tika 3.2
 */
public class ToMarkdownContentHandler extends DefaultHandler {

    private static final List<Extension> EXTENSIONS = Arrays.asList(
            TablesExtension.create(), StrikethroughExtension.create());

    private final Writer writer;
    private final MarkdownRenderer renderer =
            MarkdownRenderer.builder().extensions(EXTENSIONS)
                    // registered before the core fallback, which is the only other
                    // renderer claiming Text, so first-wins registration picks this one
                    .nodeRendererFactory(FastMarkdownTextRenderer.FACTORY).build();

    private final Document document = new Document();
    private final Deque<Node> stack = new ArrayDeque<>();

    // An implicit Paragraph opened to hold inline content that appeared in a
    // block container (e.g. text directly under <body>/<li>/<blockquote>).
    private Paragraph implicitParagraph;

    // Buffer for inline <code> literal (commonmark Code holds a literal, not children).
    private Code inlineCode;
    private int inlineCodeDepth;
    // open <a> elements nested in another link: they open no Link
    private int transparentLinks;
    private StringBuilder inlineCodeText;

    // Buffer for <span class="math ..."> TeX, written verbatim; depth counts nested spans.
    private StringBuilder mathText;
    private int mathSpanDepth;
    /** Open {@code <sup>}/{@code <sub>} tags written as raw inline HTML. */
    private final Deque<HtmlInline> rawInlineOpen = new ArrayDeque<>();

    // Buffer for <pre> fenced code block literal.
    private FencedCodeBlock codeBlock;
    private StringBuilder codeBlockText;

    /** How tables are written. */
    public enum TableMode {
        /** A GFM pipe table, or an HTML table when a pipe table would lose structure. */
        AUTO,
        /**
         * Always a GFM pipe table: a merged cell is written once, and nested tables and
         * blocks in a cell are flattened into the cell.
         */
        PIPE
    }

    /** div classes that mark a page, slide or sheet of the document. */
    private static final List<String> UNITS = List.of("page", "slide", "sheet");

    private static final Set<String> CELL_BLOCKS = Set.of(
            "p", "div", "h1", "h2", "h3", "h4", "h5", "h6", "blockquote",
            "ul", "ol", "li", "pre", "hr", "dt", "dd");

    /** Blocks in a cell whose structure only an HTML table keeps. */
    private static final Set<String> CELL_HTML_BLOCKS = Set.of(
            "h1", "h2", "h3", "h4", "h5", "h6", "blockquote", "ul", "ol", "li", "pre");

    // Table state (outermost table only).
    private int tableDepth;
    private TableBlock tableBlock;
    private TableBody tableBody;
    private int rowIndex;
    private boolean inHeaderRow;
    // The outermost table as HTML, used instead of the pipe table when that would lose structure.
    private HtmlTableRecorder tableHtml;
    private boolean tableNeedsHtml;
    private TableMode tableMode = TableMode.AUTO;
    // Text after a block's or nested table's end, in the same cell, starts a new line.
    private boolean breakBeforeCellText;

    // div nesting, and the depth of the open page/slide/sheet and embedded-document divs (0: none)
    private int divDepth;
    private int unitDepth;
    private int embeddedDepth;
    private final int[] unitCounts = new int[UNITS.size()];

    // <script>/<style> content is dropped.
    private int suppressDepth;

    /**
     * Deepest open-node stack that still nests: commonmark renders recursively (a stack
     * overflow at a few thousand levels) and prefixes every line with its containers, so
     * output would grow with the square of the depth. Past it, content joins the current node.
     */
    static final int MAX_NESTING = 64;

    private static final char[] HEX = "0123456789ABCDEF".toCharArray();

    // True once endDocument has rendered the full document to the writer.
    private boolean finished;

    public ToMarkdownContentHandler(Writer writer) {
        this.writer = writer;
        this.stack.push(document);
    }

    public ToMarkdownContentHandler(OutputStream stream, String encoding)
            throws UnsupportedEncodingException {
        this(new OutputStreamWriter(stream, encoding));
    }

    public ToMarkdownContentHandler() {
        this(new StringWriter());
    }

    /** @since Apache Tika 4.4.0 */
    public void setTableMode(TableMode tableMode) {
        this.tableMode = tableMode == null ? TableMode.AUTO : tableMode;
    }

    @Override
    public void startElement(String uri, String localName, String qName, Attributes atts)
            throws SAXException {
        String name = localName(localName, qName);

        // head: the title is metadata, and no caller should have to strip it
        if (name.equals("script") || name.equals("style") || name.equals("head")) {
            suppressDepth++;
            return;
        }
        if (suppressDepth > 0) {
            return;
        }
        recordTableStart(name, atts);
        if (isCellBlock(name)) {
            separateInCell(true);
            return;
        }

        switch (name) {
            // --- block-level ---
            case "h1":
            case "h2":
            case "h3":
            case "h4":
            case "h5":
            case "h6":
                Heading heading = new Heading();
                heading.setLevel(name.charAt(1) - '0');
                openBlock(heading);
                break;
            case "p":
                openBlock(new Paragraph());
                break;
            case "blockquote":
                popToBlockHost();
                if (!flattenAtCap()) {
                    openBlock(new BlockQuote());
                }
                break;
            case "ul":
                popToBlockHost();
                if (!flattenAtCap()) {
                    openBlock(newBulletList());
                }
                break;
            case "ol":
                popToBlockHost();
                if (flattenAtCap()) {
                    break;
                }
                OrderedList ol = new OrderedList();
                ol.setMarkerStartNumber(1);
                ol.setMarkerDelimiter(".");
                ol.setTight(true);
                openBlock(ol);
                break;
            case "li":
                openListItem();
                break;
            case "pre":
                popToBlockHost();
                codeBlock = new FencedCodeBlock();
                // no fence length: commonmark makes the fence longer than any backtick run inside
                codeBlock.setFenceCharacter("`");
                codeBlock.setLiteral("");
                stack.peek().appendChild(codeBlock);
                codeBlockText = new StringBuilder();
                break;
            case "hr":
                ThematicBreak hr = new ThematicBreak();
                hr.setLiteral("---");
                addBlockLeaf(hr);
                break;
            case "div":
                // Block boundary: close any open paragraph so adjacent divs separate.
                popToBlockHost();
                startDiv(atts.getValue("class"));
                break;
            case "table":
                startTable();
                break;
            case "tr":
                separateNested(true);
                startRow();
                break;
            case "th":
                separateNested(false);
                startCell(true);
                break;
            case "td":
                separateNested(false);
                startCell(false);
                break;
            case "dt":
                Paragraph term = new Paragraph();
                openBlock(term);
                StrongEmphasis bold = new StrongEmphasis();
                term.appendChild(bold);
                stack.push(bold);
                break;
            case "dd":
                Paragraph def = new Paragraph();
                openBlock(def);
                def.appendChild(new Text(": "));
                break;

            // --- inline-level ---
            case "b":
            case "strong":
                openInline(new StrongEmphasis());
                break;
            case "i":
            case "em":
                openInline(new Emphasis());
                break;
            case "s":
            case "strike":
            case "del":
                openInline(new Strikethrough("~~"));
                break;
            case "a":
                String href = value(atts, "href");
                if (inLink()) {
                    // CommonMark links cannot nest
                    transparentLinks++;
                    break;
                }
                transparentLinks = 0;
                openInline(new Link(encodeDestination(href), null));
                break;
            case "code":
                if (inlineCode != null) {
                    inlineCodeDepth++;
                } else if (codeBlockText == null) {
                    ensureInlineContainer();
                    inlineCodeDepth = 1;
                    inlineCode = new Code("");
                    stack.peek().appendChild(inlineCode);
                    inlineCodeText = new StringBuilder();
                }
                break;
            case "br":
                if (inlineCodeText != null) {
                    inlineCodeText.append(' ');
                    break;
                }
                ensureInlineContainer();
                stack.peek().appendChild(lineMustNotBreak() ? newBrInline() : new HardLineBreak());
                break;
            case "span":
                if (mathText != null) {
                    mathSpanDepth++;
                } else if (codeBlockText == null && inlineCodeText == null
                        && isMathClass(atts.getValue("class"))) {
                    mathText = new StringBuilder();
                    mathSpanDepth = 1;
                }
                break;
            case "sup":
            case "sub":
                if (codeBlockText == null && inlineCodeText == null && mathText == null) {
                    ensureInlineContainer();
                    HtmlInline open = rawInline("<" + name + ">");
                    stack.peek().appendChild(open);
                    rawInlineOpen.push(open);
                }
                break;
            case "img":
                ensureInlineContainer();
                String src = value(atts, "src");
                Image img = new Image(encodeDestination(src), null);
                String alt = atts.getValue("alt");
                if (alt != null && !alt.isEmpty()) {
                    img.appendChild(new Text(collapseLineBreaks(alt)));
                }
                stack.peek().appendChild(img);
                break;

            default:
                // html, head, body, title, meta, div, span, dl, thead, tbody...
                // structurally transparent; their inline children flow to the
                // nearest real container.
                break;
        }
    }

    @Override
    public void endElement(String uri, String localName, String qName) throws SAXException {
        String name = localName(localName, qName);

        if (name.equals("script") || name.equals("style") || name.equals("head")) {
            suppressDepth = Math.max(0, suppressDepth - 1);
            return;
        }
        if (suppressDepth > 0) {
            return;
        }
        if (tableHtml != null) {
            tableHtml.end(name);
        }
        if (isCellBlock(name)) {
            breakBeforeCellText = true;
            return;
        }

        switch (name) {
            case "h1":
            case "h2":
            case "h3":
            case "h4":
            case "h5":
            case "h6":
            case "p":
            case "blockquote":
            case "ul":
            case "ol":
            case "li":
                closeImplicitParagraph();
                pop();
                break;
            case "b":
            case "strong":
                closeInline(StrongEmphasis.class);
                break;
            case "i":
            case "em":
                closeInline(Emphasis.class);
                break;
            case "s":
            case "strike":
            case "del":
                closeInline(Strikethrough.class);
                break;
            case "a":
                if (transparentLinks > 0) {
                    transparentLinks--;
                } else {
                    closeInline(Link.class);
                }
                break;
            case "dt":
                pop(); // StrongEmphasis
                pop(); // Paragraph
                break;
            case "dd":
                pop();
                break;
            case "pre":
                if (codeBlock != null) {
                    codeBlock.setLiteral(withTrailingNewline(
                            normalizeLineEndings(codeBlockText.toString())));
                    codeBlock = null;
                    codeBlockText = null;
                }
                break;
            case "code":
                if (inlineCode != null && --inlineCodeDepth == 0) {
                    closeInlineCode();
                }
                break;
            case "div":
                closeImplicitParagraph();
                endDiv();
                break;
            case "span":
                if (mathText != null && --mathSpanDepth == 0) {
                    appendMath(mathText.toString());
                    mathText = null;
                }
                break;
            case "sup":
            case "sub":
                if (codeBlockText == null && inlineCodeText == null && mathText == null) {
                    closeRawInline(name);
                }
                break;
            case "table":
                breakBeforeCellText = tableDepth > 1;
                endTable();
                break;
            case "tr":
                if (tableDepth == 1) {
                    pop();
                    rowIndex++;
                }
                break;
            case "th":
            case "td":
                if (tableDepth == 1) {
                    pop();
                    breakBeforeCellText = false;
                }
                break;
            default:
                break;
        }
    }

    @Override
    public void characters(char[] ch, int start, int length) throws SAXException {
        if (suppressDepth > 0) {
            return;
        }
        if (tableHtml != null) {
            tableHtml.characters(ch, start, length);
        }
        if (codeBlockText != null) {
            codeBlockText.append(ch, start, length);
            return;
        }
        if (inlineCodeText != null) {
            inlineCodeText.append(ch, start, length);
            return;
        }
        if (mathText != null) {
            mathText.append(ch, start, length);
            return;
        }

        if (length == 0) {
            return;
        }
        String text = new String(ch, start, length);
        if (text.trim().isEmpty()) {
            // Inter-element whitespace: drop between blocks, collapse within inline runs.
            if (!isBlockContainer(stack.peek()) && !atLineStart()) {
                stack.peek().appendChild(new Text(" "));
            }
            return;
        }

        // stray text in a list or table wrapper is placed by MarkdownTreeNormalizer
        breakPendingInCell();
        ensureInlineContainer();
        if (atLineStart()) {
            // insignificant in Markdown, and the renderer would escape it as &#32;
            text = stripLeadingWhitespace(text);
        }
        // Newlines inside prose would otherwise survive as literal line breaks.
        stack.peek().appendChild(new Text(collapseLineBreaks(text)));
    }

    @Override
    public void ignorableWhitespace(char[] ch, int start, int length) throws SAXException {
        characters(ch, start, length);
    }

    @Override
    public void endDocument() throws SAXException {
        try {
            renderToWriter();
        } catch (IOException e) {
            throw new SAXException("Error writing markdown", e);
        }
    }

    /**
     * Renders the document model accumulated so far to the underlying writer and
     * flushes it, if it has not already been written.
     * <p>
     * This handler buffers the whole document and only writes it to the writer in
     * {@link #endDocument()}, which a parser does not call when it aborts
     * mid-document (a parse exception, or a write-limit abort with
     * {@code throwOnWriteLimitReached=true}). Unlike the streaming text/HTML/XML
     * handlers, that would leave an {@code OutputStream}/{@code Writer} consumer
     * with an empty result. A parse driver that owns the writer can call this in a
     * {@code finally} so partial Markdown is still emitted on failure. Idempotent:
     * a no-op once the content has been written (including after a successful
     * {@code endDocument()}).
     *
     * @throws IOException if writing to or flushing the underlying writer fails
     */
    public void writePartialContentIfUnfinished() throws IOException {
        renderToWriter();
    }

    private void renderToWriter() throws IOException {
        if (finished) {
            return;
        }
        closeInlineCode();
        if (codeBlock != null) {
            // unclosed pre: keep what arrived
            codeBlock.setLiteral(withTrailingNewline(
                    normalizeLineEndings(codeBlockText.toString())));
            codeBlock = null;
            codeBlockText = null;
        }
        if (mathText != null) {
            appendMath(mathText.toString());
            mathText = null;
        }
        MarkdownTreeNormalizer.normalize(document, Set.of());
        // The renderer writes mostly one char at a time; stock Writers take a
        // synchronized, allocating write(int) for each. The buffer makes those array stores.
        RenderBuffer buffered = new RenderBuffer(writer);
        renderer.render(document, buffered);
        buffered.flush();
        finished = true;
    }

    /** Unsynchronized bulk buffer between the renderer and the target writer. */
    private static final class RenderBuffer extends Writer {
        private final Writer out;
        private final char[] buf = new char[8192];
        private int n;

        RenderBuffer(Writer out) {
            this.out = out;
        }

        @Override
        public void write(int c) throws IOException {
            if (n == buf.length) {
                drain();
            }
            buf[n++] = (char) c;
        }

        @Override
        public void write(char[] c, int off, int len) throws IOException {
            if (len >= buf.length) {
                drain();
                out.write(c, off, len);
                return;
            }
            if (n + len > buf.length) {
                drain();
            }
            System.arraycopy(c, off, buf, n, len);
            n += len;
        }

        @Override
        public void write(String s, int off, int len) throws IOException {
            if (len >= buf.length) {
                drain();
                out.write(s, off, len);
                return;
            }
            if (n + len > buf.length) {
                drain();
            }
            s.getChars(off, off + len, buf, n);
            n += len;
        }

        private void drain() throws IOException {
            if (n > 0) {
                out.write(buf, 0, n);
                n = 0;
            }
        }

        /** Flushes through to the target; the target's lifecycle stays the caller's. */
        @Override
        public void flush() throws IOException {
            drain();
            out.flush();
        }

        @Override
        public void close() throws IOException {
            flush();
        }
    }

    @Override
    public String toString() {
        if (finished) {
            return writer.toString();
        }
        // Parsing did not complete (e.g. the parser threw mid-document). Render the
        // content accumulated so far so partial content is not lost on failure — the
        // streaming writer this replaced exposed partial content the same way.
        // The parse may yet continue, so open nodes keep their place; an open code span
        // ends here, or it could not be merged with one beside it.
        closeInlineCode();
        Set<Node> open = Collections.newSetFromMap(new IdentityHashMap<>());
        open.addAll(stack);
        open.addAll(rawInlineOpen);
        if (tableBlock != null) {
            open.add(tableBlock);
        }
        if (codeBlock != null) {
            codeBlock.setLiteral(withTrailingNewline(
                    normalizeLineEndings(codeBlockText.toString())));
        }
        MarkdownTreeNormalizer.normalize(document, open);
        return renderer.render(document);
    }

    // --- tree construction helpers ---

    /**
     * Append a block-level node at a structurally valid point and descend into
     * it. commonmark requires a block's parent to be a block, so any inline (or
     * other non-hosting) nodes left open are closed first.
     */
    private void openBlock(Node block) {
        popToBlockHost();
        stack.peek().appendChild(block);
        stack.push(block);
    }

    /** Append a block-level leaf (hr, code block, table) without descending. */
    private void addBlockLeaf(Node block) {
        popToBlockHost();
        stack.peek().appendChild(block);
    }

    /**
     * A list item is only valid inside a list. If the current point isn't a
     * list (a stray {@code <li>} or misnested markup), recover by opening an
     * implicit bullet list so the model stays renderable.
     */
    private void openListItem() {
        // an item of an open list always opens, or its text would be dropped
        if (!(stack.peek() instanceof ListBlock) && flattenAtCap()) {
            return;
        }
        if (!(stack.peek() instanceof ListBlock)) {
            popToBlockHost();
            BulletList implicit = newBulletList();
            stack.peek().appendChild(implicit);
            stack.push(implicit);
        }
        ListItem li = new ListItem();
        stack.peek().appendChild(li);
        stack.push(li);
    }

    private void openInline(Node node) {
        breakPendingInCell();
        ensureInlineContainer();
        if (flattenAtCap()) {
            return;
        }
        stack.peek().appendChild(node);
        stack.push(node);
    }

    /**
     * At {@link #MAX_NESTING}, pushes the current node again so the element's content joins
     * it and the element's end pops the duplicate.
     */
    private boolean flattenAtCap() {
        if (stack.size() < MAX_NESTING) {
            return false;
        }
        stack.push(stack.peek());
        return true;
    }

    private boolean inLink() {
        for (Node n = stack.peek(); n != null; n = n.getParent()) {
            if (n instanceof Link) {
                return true;
            }
        }
        return false;
    }

    private boolean topIsDuplicate() {
        Iterator<Node> it = stack.iterator();
        Node top = it.next();
        return it.hasNext() && it.next() == top;
    }

    /**
     * Markdown delimiters cannot sit next to whitespace inside them ({@code ** x**} is
     * literal), so moves edge whitespace outside and drops the node if nothing is left.
     */
    private static void trimDelimited(Node node) {
        while (node.getFirstChild() instanceof Text) {
            Text t = (Text) node.getFirstChild();
            String lit = t.getLiteral();
            String rest = lit.substring(edgeWhitespace(lit, true));
            if (rest.length() < lit.length()) {
                node.insertBefore(new Text(lit.substring(0, lit.length() - rest.length())));
            }
            if (!rest.isEmpty()) {
                t.setLiteral(rest);
                break;
            }
            t.unlink();
        }
        while (node.getLastChild() instanceof Text) {
            Text t = (Text) node.getLastChild();
            String lit = t.getLiteral();
            String rest = lit.substring(0, lit.length() - edgeWhitespace(lit, false));
            if (rest.length() < lit.length()) {
                node.insertAfter(new Text(lit.substring(rest.length())));
            }
            if (!rest.isEmpty()) {
                t.setLiteral(rest);
                break;
            }
            t.unlink();
        }
        if (node.getFirstChild() == null) {
            node.unlink();
        }
    }

    /** CommonMark counts Unicode Zs (e.g. NBSP) as whitespace for delimiter flanking. */
    private static int edgeWhitespace(String s, boolean leading) {
        int n = 0;
        while (n < s.length()) {
            char c = s.charAt(leading ? n : s.length() - 1 - n);
            if (!Character.isWhitespace(c) && !Character.isSpaceChar(c)) {
                break;
            }
            n++;
        }
        return n;
    }

    private void pop() {
        if (stack.size() > 1) {
            Node popped = stack.pop();
            if (popped == implicitParagraph && stack.peek() != popped) {
                implicitParagraph = null;
            }
        }
    }

    /** Pop open nodes until the top can host block children (Document/blockquote/list item). */
    private void popToBlockHost() {
        while (stack.size() > 1 && !canHostBlocks(stack.peek())) {
            Node popped = stack.pop();
            if (popped == implicitParagraph && stack.peek() != popped) {
                implicitParagraph = null;
            }
        }
    }

    /**
     * If the current insertion point is a block container that cannot hold
     * inline content directly, open an implicit {@link Paragraph} to hold it.
     */
    private void ensureInlineContainer() {
        breakPendingInCell();
        Node top = stack.peek();
        if (canHostBlocks(top)) {
            Paragraph p = new Paragraph();
            top.appendChild(p);
            stack.push(p);
            implicitParagraph = p;
        }
    }

    private void closeImplicitParagraph() {
        if (implicitParagraph != null && stack.peek() == implicitParagraph && !topIsDuplicate()) {
            stack.pop();
            implicitParagraph = null;
        }
    }

    /**
     * Writes {@code <!-- page 3 -->} (or slide, sheet) before each unit of the document.
     * An embedded document's units are not numbered, nor is a unit inside another: what
     * follows a marker is on that page of the container.
     */
    private void startDiv(String cls) {
        divDepth++;
        if (unitDepth > 0 || embeddedDepth > 0 || cls == null) {
            return;
        }
        for (String token : cls.trim().split("\\s+")) {
            if (token.equals("package-entry")) {
                embeddedDepth = divDepth;
                return;
            }
            int unit = UNITS.indexOf(token);
            if (unit >= 0) {
                unitDepth = divDepth;
                HtmlBlock marker = new HtmlBlock();
                marker.setLiteral("<!-- " + token + " " + (++unitCounts[unit]) + " -->");
                stack.peek().appendChild(marker);
                return;
            }
        }
    }

    private void endDiv() {
        if (divDepth == unitDepth) {
            unitDepth = 0;
        } else if (divDepth == embeddedDepth) {
            embeddedDepth = 0;
        }
        divDepth = Math.max(0, divDepth - 1);
    }

    private void startTable() {
        tableDepth++;
        if (tableDepth == 1) {
            popToBlockHost();
            tableBlock = new TableBlock();
            tableBody = null;
            rowIndex = 0;
            stack.peek().appendChild(tableBlock);
        }
    }

    private void recordTableStart(String name, Attributes atts) {
        if (tableMode == TableMode.PIPE) {
            return;
        }
        if (name.equals("table")) {
            if (tableDepth == 0) {
                tableHtml = new HtmlTableRecorder();
                tableNeedsHtml = false;
            } else {
                tableNeedsHtml = true;
            }
        } else if (tableHtml != null && (name.equals("td") || name.equals("th"))) {
            tableNeedsHtml |= HtmlTableRecorder.isSpanned(atts);
        } else if (tableHtml != null && CELL_HTML_BLOCKS.contains(name) && inTableCell()) {
            tableNeedsHtml = true;
        }
        if (tableHtml != null) {
            tableHtml.start(name, atts);
        }
    }

    /**
     * A pipe-table cell holds inline content only: a block in it joins the cell on its
     * own line rather than closing the table.
     */
    private boolean isCellBlock(String name) {
        return tableDepth > 0 && CELL_BLOCKS.contains(name) && inTableCell();
    }

    private void endTable() {
        if (tableDepth == 1) {
            if (tableNeedsHtml && tableHtml != null && tableBlock != null) {
                replaceWithHtml(tableBlock, tableHtml.html());
            }
            tableHtml = null;
            tableBlock = null;
            tableBody = null;
        }
        tableDepth = Math.max(0, tableDepth - 1);
    }

    /**
     * A nested table is flattened into its outer cell; keep its rows and cells apart
     * there ({@code <br>} between rows, a space between cells).
     */
    private void separateNested(boolean lineBreak) {
        if (tableDepth >= 2) {
            separateInCell(lineBreak);
        }
    }

    private void breakPendingInCell() {
        if (breakBeforeCellText) {
            breakBeforeCellText = false;
            separateInCell(true);
        }
    }

    private void separateInCell(boolean lineBreak) {
        if (!inTableCell()) {
            return;
        }
        Node top = stack.peek();
        if (top.getLastChild() == null || atLineStart()) {
            return;
        }
        top.appendChild(lineBreak ? newBrInline() : new Text(" "));
    }

    /** Swaps the pipe table for an HTML block, closing anything still open inside it. */
    private void replaceWithHtml(TableBlock table, String html) {
        while (stack.size() > 1 && isWithin(stack.peek(), table)) {
            pop();
        }
        HtmlBlock block = new HtmlBlock();
        block.setLiteral(html);
        table.insertBefore(block);
        table.unlink();
    }

    private static boolean isWithin(Node n, Node ancestor) {
        for (Node p = n; p != null; p = p.getParent()) {
            if (p == ancestor) {
                return true;
            }
        }
        return false;
    }

    private void startRow() {
        if (tableDepth != 1) {
            return;
        }
        TableRow row = new TableRow();
        if (rowIndex == 0) {
            TableHead head = new TableHead();
            tableBlock.appendChild(head);
            head.appendChild(row);
            inHeaderRow = true;
        } else {
            if (tableBody == null) {
                tableBody = new TableBody();
                tableBlock.appendChild(tableBody);
            }
            tableBody.appendChild(row);
            inHeaderRow = false;
        }
        stack.push(row);
    }

    private void startCell(boolean header) {
        if (tableDepth != 1 || !(stack.peek() instanceof TableRow)) {
            return;
        }
        TableCell cell = new TableCell();
        cell.setHeader(header || inHeaderRow);
        stack.peek().appendChild(cell);
        stack.push(cell);
    }

    /**
     * Closes the nearest open inline node of this type, with any inline nodes opened inside
     * it. An end tag with no open node of its type closes nothing.
     */
    private void closeInline(Class<? extends Node> type) {
        if (topIsDuplicate()) {
            // flattened at the nesting cap
            pop();
            return;
        }
        int depth = 0;
        for (Node n : stack) {
            depth++;
            if (type.isInstance(n)) {
                for (; depth > 0; depth--) {
                    Node popped = stack.peek();
                    pop();
                    if (popped != stack.peek() && !(popped instanceof Link)) {
                        trimDelimited(popped);
                    }
                }
                return;
            }
            if (!(n instanceof Emphasis || n instanceof StrongEmphasis
                    || n instanceof Strikethrough || n instanceof Link)) {
                return;
            }
        }
    }

    private void closeInlineCode() {
        if (inlineCode == null) {
            return;
        }
        // a code span is written on one line
        String literal = collapseLineBreaks(inlineCodeText.toString());
        if (literal.isEmpty()) {
            inlineCode.unlink();
        } else {
            inlineCode.setLiteral(literal);
        }
        inlineCode = null;
        inlineCodeText = null;
    }

    /** A hard break would end a GFM table row or an ATX heading. */
    private boolean lineMustNotBreak() {
        for (Node n = stack.peek(); n != null; n = n.getParent()) {
            if (n instanceof TableCell || n instanceof Heading) {
                return true;
            }
        }
        return false;
    }

    // walks the tree, whose depth MAX_NESTING bounds; the stack is not bounded
    private boolean inTableCell() {
        for (Node n = stack.peek(); n != null; n = n.getParent()) {
            if (n instanceof TableCell) {
                return true;
            }
        }
        return false;
    }

    /**
     * TeX goes out as {@code $`...`$}, which GitHub and GitLab render as math: a code span keeps
     * it verbatim ({@code \\mathcal}, {@code u_0}) yet cannot become HTML, a link or syntax of
     * any other markdown dialect, whatever the document put in it. Text without TeX delimiters
     * is escaped like any other text.
     */
    private void appendMath(String tex) {
        String math = collapseLineBreaks(tex).strip();
        if (math.isEmpty()) {
            return;
        }
        ensureInlineContainer();
        String inner = stripTexDelimiters(math);
        if (inner == null || inner.isBlank()) {
            stack.peek().appendChild(new Text(math));
            return;
        }
        Code code = new Code();
        code.setLiteral(inner.strip());
        stack.peek().appendChild(new Text("$"));
        stack.peek().appendChild(code);
        stack.peek().appendChild(new Text("$"));
    }

    /** The TeX inside {@code $$...$$}, {@code $...$}, {@code \\(...\\)} or {@code \\[...\\]}, else null. */
    private static String stripTexDelimiters(String s) {
        if (s.length() >= 4 && s.startsWith("$$") && s.endsWith("$$")) {
            return s.substring(2, s.length() - 2);
        }
        if (s.length() >= 2 && s.startsWith("$") && s.endsWith("$")) {
            return s.substring(1, s.length() - 1);
        }
        if (s.length() >= 4 && (s.startsWith("\\(") && s.endsWith("\\)")
                || s.startsWith("\\[") && s.endsWith("\\]"))) {
            return s.substring(2, s.length() - 2);
        }
        return null;
    }

    /**
     * Writes the close tag next to its open one; drops the open if a block intervened or
     * the pair would hold only whitespace.
     */
    private void closeRawInline(String name) {
        HtmlInline open = rawInlineOpen.peek();
        if (open == null || !open.getLiteral().equals("<" + name + ">")) {
            return;
        }
        rawInlineOpen.pop();
        if (open.getParent() == stack.peek() && !onlyWhitespaceAfter(open)) {
            stack.peek().appendChild(rawInline("</" + name + ">"));
        } else {
            open.unlink();
        }
    }

    private static boolean onlyWhitespaceAfter(Node node) {
        for (Node n = node.getNext(); n != null; n = n.getNext()) {
            if (!(n instanceof Text) || !((Text) n).getLiteral().isBlank()) {
                return false;
            }
        }
        return true;
    }

    private static HtmlInline rawInline(String literal) {
        HtmlInline raw = new HtmlInline();
        raw.setLiteral(literal);
        return raw;
    }

    /**
     * Tika writes {@code math inline} or {@code math display}. Parsers that turn a document's
     * style or structure names into a class (PDF custom types, Word styles) yield one token,
     * so they cannot produce both.
     */
    private static boolean isMathClass(String cls) {
        if (cls == null) {
            return false;
        }
        boolean math = false;
        boolean mode = false;
        for (String token : cls.trim().split("\\s+")) {
            if (token.equals("math")) {
                math = true;
            } else if (token.equals("inline") || token.equals("display")) {
                mode = true;
            }
        }
        return math && mode;
    }

    private static HtmlInline newBrInline() {
        HtmlInline br = new HtmlInline();
        br.setLiteral("<br>");
        return br;
    }

    /** True when the next inline text starts a rendered line (or a cell). */
    private boolean atLineStart() {
        Node top = stack.peek();
        Node last = top.getLastChild();
        if (last == null) {
            return top instanceof Paragraph || top instanceof Heading
                    || top instanceof TableCell;
        }
        return last instanceof HardLineBreak
                || (last instanceof HtmlInline && "<br>".equals(((HtmlInline) last).getLiteral()));
    }

    private static String stripLeadingWhitespace(String s) {
        int i = 0;
        while (i < s.length() && (s.charAt(i) == ' ' || s.charAt(i) == '\t'
                || s.charAt(i) == '\n' || s.charAt(i) == '\r' || s.charAt(i) == '\f')) {
            i++;
        }
        return s.substring(i);
    }

    private static BulletList newBulletList() {
        BulletList list = new BulletList();
        list.setMarker("-");
        list.setTight(true);
        return list;
    }

    private static boolean canHostBlocks(Node n) {
        return n instanceof Document || n instanceof BlockQuote || n instanceof ListItem;
    }

    private static boolean isBlockContainer(Node n) {
        return n instanceof Document || n instanceof BlockQuote || n instanceof ListItem
                || n instanceof ListBlock || n instanceof TableBlock || n instanceof TableHead
                || n instanceof TableBody || n instanceof TableRow;
    }

    private static String collapseLineBreaks(String s) {
        // single pass, and no copy at all for the common clean run
        char[] chars = null;
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            if (c == '\r' || c == '\n') {
                if (chars == null) {
                    chars = s.toCharArray();
                }
                chars[i] = ' ';
            }
        }
        return chars == null ? s : new String(chars);
    }

    /**
     * commonmark prefixes code block lines and encodes destination line breaks on LF only;
     * a lone CR still ends a line for every CommonMark parser.
     */
    private static String normalizeLineEndings(String s) {
        if (s.indexOf('\r') < 0) {
            return s;
        }
        return s.replace("\r\n", "\n").replace('\r', '\n');
    }

    /**
     * Percent-encodes whitespace, controls, angle brackets, parentheses, backslashes and
     * backticks in a link or image destination, so that it is written bare and not as
     * {@code <...>}.
     */
    private static String encodeDestination(String s) {
        int start = 0;
        int end = s.length();
        while (start < end && s.charAt(start) <= ' ') {
            start++;
        }
        while (end > start && s.charAt(end - 1) <= ' ') {
            end--;
        }
        StringBuilder sb = null;
        for (int i = start; i < end; i++) {
            char c = s.charAt(i);
            boolean encode = c <= ' ' || c == 0x7f || c == '<' || c == '>' || c == '('
                    || c == ')' || c == '\\' || c == '`';
            if (encode && sb == null) {
                sb = new StringBuilder(end - start + 16).append(s, start, i);
            }
            if (encode) {
                sb.append('%').append(HEX[c >> 4]).append(HEX[c & 0xf]);
            } else if (c >= 0x80 && c <= 0x9f) {
                // C1 controls, as UTF-8
                if (sb == null) {
                    sb = new StringBuilder(end - start + 16).append(s, start, i);
                }
                sb.append("%C2%").append(HEX[c >> 4]).append(HEX[c & 0xf]);
            } else if (sb != null) {
                sb.append(c);
            }
        }
        return sb != null ? sb.toString() : s.substring(start, end);
    }

    private static String withTrailingNewline(String s) {
        if (s.isEmpty() || s.charAt(s.length() - 1) == '\n') {
            return s;
        }
        return s + "\n";
    }

    private static String value(Attributes atts, String name) {
        String v = atts.getValue(name);
        return v != null ? v : "";
    }

    private static String localName(String localName, String qName) {
        if (localName != null && !localName.isEmpty()) {
            return localName.toLowerCase(Locale.ROOT);
        }
        if (qName != null) {
            int colon = qName.indexOf(':');
            String name = colon >= 0 ? qName.substring(colon + 1) : qName;
            return name.toLowerCase(Locale.ROOT);
        }
        return "";
    }
}
