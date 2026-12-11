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

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.ByteArrayOutputStream;
import java.io.StringWriter;
import java.nio.charset.StandardCharsets;
import java.util.Locale;
import java.util.Random;
import java.util.regex.Pattern;

import org.commonmark.parser.Parser;
import org.commonmark.renderer.html.HtmlRenderer;
import org.junit.jupiter.api.RepeatedTest;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.xml.sax.Attributes;
import org.xml.sax.ContentHandler;
import org.xml.sax.helpers.AttributesImpl;

/**
 * Test cases for the {@link ToMarkdownContentHandler} class.
 */
public class ToMarkdownContentHandlerTest {

    private static final String XHTML = "http://www.w3.org/1999/xhtml";
    private static final Attributes EMPTY = new AttributesImpl();

    private static void startElement(ContentHandler handler, String name) throws Exception {
        handler.startElement(XHTML, name, name, EMPTY);
    }

    private static void startElement(ContentHandler handler, String name, String attrName,
                                     String attrValue) throws Exception {
        AttributesImpl atts = new AttributesImpl();
        atts.addAttribute("", attrName, attrName, "CDATA", attrValue);
        handler.startElement(XHTML, name, name, atts);
    }

    private static void startElement(ContentHandler handler, String name, AttributesImpl atts)
            throws Exception {
        handler.startElement(XHTML, name, name, atts);
    }

    private static void endElement(ContentHandler handler, String name) throws Exception {
        handler.endElement(XHTML, name, name);
    }

    private static void chars(ContentHandler handler, String text) throws Exception {
        char[] ch = text.toCharArray();
        handler.characters(ch, 0, ch.length);
    }

    /** A replayable sequence of SAX events, for the behaviour-lock tests below. */
    private interface Events {
        void emit(ContentHandler h) throws Exception;
    }

    /**
     * Render the given events and assert the handler does not throw, returning the
     * Markdown. The Markdown is now produced by building a commonmark AST, which is
     * stricter than the string writer it replaced, so these tests both document the
     * handler's tolerance of malformed/illegal input and fail loudly if a future
     * commonmark upgrade starts throwing on input we currently render.
     */
    private static String renderNoThrow(String label, Events events) {
        ToMarkdownContentHandler handler = new ToMarkdownContentHandler();
        return assertDoesNotThrow(() -> {
            handler.startDocument();
            events.emit(handler);
            handler.endDocument();
            return handler.toString();
        }, label);
    }

    /**
     * Emits a compact event script: a bare tag opens an element ({@code "ul"}), a
     * {@code "/"}-prefixed tag closes one ({@code "/ul"}), and a {@code "#"}-prefixed
     * token is character data ({@code "#text"}). {@code "a"} opens an anchor and
     * {@code "img"} an image, each with placeholder attributes.
     */
    private static void script(ContentHandler h, String... ops) throws Exception {
        for (String op : ops) {
            if (op.startsWith("/")) {
                endElement(h, op.substring(1));
            } else if (op.startsWith("#")) {
                chars(h, op.substring(1));
            } else if (op.equals("a")) {
                startElement(h, "a", "href", "http://e");
            } else if (op.equals("img")) {
                AttributesImpl atts = new AttributesImpl();
                atts.addAttribute("", "src", "src", "CDATA", "i.png");
                atts.addAttribute("", "alt", "alt", "CDATA", "alt");
                startElement(h, "img", atts);
            } else if (op.contains(" ")) {
                // "td colspan=2 rowspan=3"
                String[] parts = op.split(" ");
                AttributesImpl atts = new AttributesImpl();
                for (int i = 1; i < parts.length; i++) {
                    String[] kv = parts[i].split("=", 2);
                    atts.addAttribute("", kv[0], kv[0], "CDATA", kv[1]);
                }
                startElement(h, parts[0], atts);
            } else {
                startElement(h, op);
            }
        }
    }

    @Test
    public void testHeadings() throws Exception {
        ToMarkdownContentHandler handler = new ToMarkdownContentHandler();
        handler.startDocument();

        startElement(handler, "h1");
        chars(handler, "Title");
        endElement(handler, "h1");

        startElement(handler, "h2");
        chars(handler, "Subtitle");
        endElement(handler, "h2");

        startElement(handler, "h3");
        chars(handler, "Section");
        endElement(handler, "h3");

        handler.endDocument();

        String result = handler.toString();
        assertTrue(result.contains("# Title"));
        assertTrue(result.contains("## Subtitle"));
        assertTrue(result.contains("### Section"));
    }

    @Test
    public void testAllHeadingLevels() throws Exception {
        ToMarkdownContentHandler handler = new ToMarkdownContentHandler();
        handler.startDocument();

        for (int i = 1; i <= 6; i++) {
            startElement(handler, "h" + i);
            chars(handler, "H" + i);
            endElement(handler, "h" + i);
        }

        handler.endDocument();

        String result = handler.toString();
        assertTrue(result.contains("# H1"));
        assertTrue(result.contains("## H2"));
        assertTrue(result.contains("### H3"));
        assertTrue(result.contains("#### H4"));
        assertTrue(result.contains("##### H5"));
        assertTrue(result.contains("###### H6"));
    }

    @Test
    public void testParagraphs() throws Exception {
        ToMarkdownContentHandler handler = new ToMarkdownContentHandler();
        handler.startDocument();

        startElement(handler, "p");
        chars(handler, "First paragraph.");
        endElement(handler, "p");

        startElement(handler, "p");
        chars(handler, "Second paragraph.");
        endElement(handler, "p");

        handler.endDocument();

        String result = handler.toString();
        assertTrue(result.contains("First paragraph."));
        assertTrue(result.contains("Second paragraph."));
        // Paragraphs should be separated by blank line
        assertTrue(result.contains("First paragraph.\n\nSecond paragraph."));
    }

    @Test
    public void testBold() throws Exception {
        ToMarkdownContentHandler handler = new ToMarkdownContentHandler();
        handler.startDocument();

        startElement(handler, "p");
        chars(handler, "This is ");
        startElement(handler, "b");
        chars(handler, "bold");
        endElement(handler, "b");
        chars(handler, " text.");
        endElement(handler, "p");

        handler.endDocument();

        String result = handler.toString();
        assertTrue(result.contains("**bold**"));
    }

    @Test
    public void testStrong() throws Exception {
        ToMarkdownContentHandler handler = new ToMarkdownContentHandler();
        handler.startDocument();

        startElement(handler, "p");
        startElement(handler, "strong");
        chars(handler, "strong");
        endElement(handler, "strong");
        endElement(handler, "p");

        handler.endDocument();

        assertTrue(handler.toString().contains("**strong**"));
    }

    @Test
    public void testItalic() throws Exception {
        ToMarkdownContentHandler handler = new ToMarkdownContentHandler();
        handler.startDocument();

        startElement(handler, "p");
        chars(handler, "This is ");
        startElement(handler, "i");
        chars(handler, "italic");
        endElement(handler, "i");
        chars(handler, " text.");
        endElement(handler, "p");

        handler.endDocument();

        assertTrue(handler.toString().contains("*italic*"));
    }

    @Test
    public void testEmphasis() throws Exception {
        ToMarkdownContentHandler handler = new ToMarkdownContentHandler();
        handler.startDocument();

        startElement(handler, "p");
        startElement(handler, "em");
        chars(handler, "emphasized");
        endElement(handler, "em");
        endElement(handler, "p");

        handler.endDocument();

        assertTrue(handler.toString().contains("*emphasized*"));
    }

    @Test
    public void testLink() throws Exception {
        ToMarkdownContentHandler handler = new ToMarkdownContentHandler();
        handler.startDocument();

        startElement(handler, "p");
        chars(handler, "Click ");
        startElement(handler, "a", "href", "https://example.com");
        chars(handler, "here");
        endElement(handler, "a");
        chars(handler, " for more.");
        endElement(handler, "p");

        handler.endDocument();

        assertTrue(handler.toString().contains("[here](https://example.com)"));
    }

    @Test
    public void testImage() throws Exception {
        ToMarkdownContentHandler handler = new ToMarkdownContentHandler();
        handler.startDocument();

        startElement(handler, "p");
        AttributesImpl atts = new AttributesImpl();
        atts.addAttribute("", "alt", "alt", "CDATA", "A photo");
        atts.addAttribute("", "src", "src", "CDATA", "photo.jpg");
        startElement(handler, "img", atts);
        endElement(handler, "img");
        endElement(handler, "p");

        handler.endDocument();

        assertTrue(handler.toString().contains("![A photo](photo.jpg)"));
    }

    @Test
    public void testUnorderedList() throws Exception {
        ToMarkdownContentHandler handler = new ToMarkdownContentHandler();
        handler.startDocument();

        startElement(handler, "ul");
        startElement(handler, "li");
        chars(handler, "Apple");
        endElement(handler, "li");
        startElement(handler, "li");
        chars(handler, "Banana");
        endElement(handler, "li");
        startElement(handler, "li");
        chars(handler, "Cherry");
        endElement(handler, "li");
        endElement(handler, "ul");

        handler.endDocument();

        String result = handler.toString();
        assertTrue(result.contains("- Apple"));
        assertTrue(result.contains("- Banana"));
        assertTrue(result.contains("- Cherry"));
    }

    @Test
    public void testOrderedList() throws Exception {
        ToMarkdownContentHandler handler = new ToMarkdownContentHandler();
        handler.startDocument();

        startElement(handler, "ol");
        startElement(handler, "li");
        chars(handler, "First");
        endElement(handler, "li");
        startElement(handler, "li");
        chars(handler, "Second");
        endElement(handler, "li");
        startElement(handler, "li");
        chars(handler, "Third");
        endElement(handler, "li");
        endElement(handler, "ol");

        handler.endDocument();

        String result = handler.toString();
        assertTrue(result.contains("1. First"));
        assertTrue(result.contains("2. Second"));
        assertTrue(result.contains("3. Third"));
    }

    @Test
    public void testNestedLists() throws Exception {
        ToMarkdownContentHandler handler = new ToMarkdownContentHandler();
        handler.startDocument();

        startElement(handler, "ul");
        startElement(handler, "li");
        chars(handler, "Fruit");

        startElement(handler, "ul");
        startElement(handler, "li");
        chars(handler, "Apple");
        endElement(handler, "li");
        startElement(handler, "li");
        chars(handler, "Banana");
        endElement(handler, "li");
        endElement(handler, "ul");

        endElement(handler, "li");
        startElement(handler, "li");
        chars(handler, "Vegetable");
        endElement(handler, "li");
        endElement(handler, "ul");

        handler.endDocument();

        String result = handler.toString();
        assertTrue(result.contains("- Fruit"));
        assertTrue(result.contains("  - Apple"));
        assertTrue(result.contains("  - Banana"));
        assertTrue(result.contains("- Vegetable"));
    }

    @Test
    public void testTable() throws Exception {
        ToMarkdownContentHandler handler = new ToMarkdownContentHandler();
        handler.startDocument();

        startElement(handler, "table");

        // Header row
        startElement(handler, "tr");
        startElement(handler, "th");
        chars(handler, "Name");
        endElement(handler, "th");
        startElement(handler, "th");
        chars(handler, "Age");
        endElement(handler, "th");
        endElement(handler, "tr");

        // Data row
        startElement(handler, "tr");
        startElement(handler, "td");
        chars(handler, "Alice");
        endElement(handler, "td");
        startElement(handler, "td");
        chars(handler, "30");
        endElement(handler, "td");
        endElement(handler, "tr");

        endElement(handler, "table");

        handler.endDocument();

        String result = handler.toString();
        assertTrue(result.contains("|Name|Age|"));
        assertTrue(result.contains("|---|---|"));
        assertTrue(result.contains("|Alice|30|"));
    }

    @Test
    public void testFencedCodeBlock() throws Exception {
        ToMarkdownContentHandler handler = new ToMarkdownContentHandler();
        handler.startDocument();

        startElement(handler, "pre");
        startElement(handler, "code");
        chars(handler, "int x = 42;");
        endElement(handler, "code");
        endElement(handler, "pre");

        handler.endDocument();

        String result = handler.toString();
        assertTrue(result.contains("```\n"));
        assertTrue(result.contains("int x = 42;"));
        assertTrue(result.contains("\n```"));
    }

    @Test
    public void testFenceInCodeBlockCannotCloseIt() throws Exception {
        for (String container : new String[]{"", "li", "blockquote"}) {
            for (String fence : new String[]{"```", "````", "   ```", "```js"}) {
                ToMarkdownContentHandler handler = new ToMarkdownContentHandler();
                handler.startDocument();
                if (container.equals("li")) {
                    startElement(handler, "ul");
                }
                if (!container.isEmpty()) {
                    startElement(handler, container);
                }
                startElement(handler, "pre");
                chars(handler, "a\n" + fence + "\n<img src=x onerror=alert(1)>\n");
                endElement(handler, "pre");
                if (!container.isEmpty()) {
                    endElement(handler, container);
                }
                if (container.equals("li")) {
                    endElement(handler, "ul");
                }
                handler.endDocument();

                String md = handler.toString();
                String html = renderHtml(md);
                assertFalse(html.contains("<img"), md);
                assertContains("&lt;img src=x onerror=alert(1)&gt;", html);
            }
        }
    }

    @Test
    public void testPlusAtLineStartIsNotAList() throws Exception {
        for (String container : new String[]{"p", "li", "blockquote"}) {
            ToMarkdownContentHandler handler = new ToMarkdownContentHandler();
            handler.startDocument();
            if (container.equals("li")) {
                startElement(handler, "ul");
            }
            startElement(handler, container);
            chars(handler, "+ not a list");
            endElement(handler, container);
            if (container.equals("li")) {
                endElement(handler, "ul");
            }
            handler.endDocument();

            String md = handler.toString();
            String html = renderHtml(md);
            assertContains("+ not a list", html);
            assertFalse(html.contains("<li>not a list"), md);
        }
    }

    @ParameterizedTest
    @ValueSource(strings = {"blockquote", "ul", "b", "s", "a"})
    public void testDeepNestingIsCappedWithoutLosingText(String element) throws Exception {
        int depth = 20_000;
        ToMarkdownContentHandler handler = new ToMarkdownContentHandler();
        handler.startDocument();
        boolean inline = !element.equals("blockquote") && !element.equals("ul");
        if (inline) {
            startElement(handler, "p");
        }
        for (int i = 0; i < depth; i++) {
            startElement(handler, element);
            if (element.equals("ul")) {
                startElement(handler, "li");
            }
            chars(handler, "w" + i + " ");
        }
        for (int i = 0; i < depth; i++) {
            if (element.equals("ul")) {
                endElement(handler, "li");
            }
            endElement(handler, element);
        }
        if (inline) {
            endElement(handler, "p");
        }
        chars(handler, "after");
        handler.endDocument();

        String md = handler.toString();
        // the cap keeps each line's container prefix short: output stays linear in the input
        assertTrue(md.length() < depth * 400, "markdown length " + md.length());
        String text = renderHtml(md);
        for (int i : new int[]{0, 63, 64, 19_999}) {
            assertContains("w" + i, text);
        }
        assertContains("after", text);
    }

    @Test
    public void testEmptyFlattenedInlineKeepsLaterText() throws Exception {
        ToMarkdownContentHandler handler = new ToMarkdownContentHandler();
        handler.startDocument();
        startElement(handler, "p");
        int depth = ToMarkdownContentHandler.MAX_NESTING + 6;
        for (int i = 0; i < depth; i++) {
            startElement(handler, "b");
        }
        endElement(handler, "b");
        chars(handler, "kept");
        for (int i = 1; i < depth; i++) {
            endElement(handler, "b");
        }
        endElement(handler, "p");
        handler.endDocument();

        assertContains("kept", handler.toString());
    }

    @Test
    public void testFlattenedInlineDoesNotSplitParagraph() throws Exception {
        // sweeps the depths at which the cap lands right on the implicit paragraph
        for (int depth = ToMarkdownContentHandler.MAX_NESTING - 6;
                depth <= ToMarkdownContentHandler.MAX_NESTING + 6; depth++) {
            ToMarkdownContentHandler handler = new ToMarkdownContentHandler();
            handler.startDocument();
            for (int i = 0; i < depth; i++) {
                startElement(handler, "blockquote");
            }
            chars(handler, "x ");
            startElement(handler, "b");
            chars(handler, "z");
            endElement(handler, "b");
            chars(handler, " y");
            for (int i = 0; i < depth; i++) {
                endElement(handler, "blockquote");
            }
            handler.endDocument();

            String html = renderHtml(handler.toString());
            assertTrue(html.matches("(?s).*<p>x (<strong>z</strong>|z) y</p>.*"),
                    "depth " + depth + ": " + html);
        }
    }

    @Test
    public void testInlineCode() throws Exception {
        ToMarkdownContentHandler handler = new ToMarkdownContentHandler();
        handler.startDocument();

        startElement(handler, "p");
        chars(handler, "Use the ");
        startElement(handler, "code");
        chars(handler, "println");
        endElement(handler, "code");
        chars(handler, " function.");
        endElement(handler, "p");

        handler.endDocument();

        assertTrue(handler.toString().contains("`println`"));
    }

    @Test
    public void testBlockquote() throws Exception {
        ToMarkdownContentHandler handler = new ToMarkdownContentHandler();
        handler.startDocument();

        startElement(handler, "blockquote");
        chars(handler, "To be or not to be.");
        endElement(handler, "blockquote");

        handler.endDocument();

        assertTrue(handler.toString().contains("> To be or not to be."));
    }

    @Test
    public void testHorizontalRule() throws Exception {
        ToMarkdownContentHandler handler = new ToMarkdownContentHandler();
        handler.startDocument();

        startElement(handler, "p");
        chars(handler, "Above");
        endElement(handler, "p");

        startElement(handler, "hr");
        endElement(handler, "hr");

        startElement(handler, "p");
        chars(handler, "Below");
        endElement(handler, "p");

        handler.endDocument();

        String result = handler.toString();
        assertTrue(result.contains("---"));
        assertTrue(result.contains("Above"));
        assertTrue(result.contains("Below"));
    }

    @Test
    public void testLineBreak() throws Exception {
        ToMarkdownContentHandler handler = new ToMarkdownContentHandler();
        handler.startDocument();

        startElement(handler, "p");
        chars(handler, "Line one");
        startElement(handler, "br");
        endElement(handler, "br");
        chars(handler, "Line two");
        endElement(handler, "p");

        handler.endDocument();

        // GFM hard line break: two trailing spaces before the newline
        assertTrue(handler.toString().contains("Line one  \nLine two"));
    }

    @Test
    public void testMathSpanWrittenVerbatim() throws Exception {
        ToMarkdownContentHandler handler = new ToMarkdownContentHandler();
        handler.startDocument();
        startElement(handler, "p");
        chars(handler, "see u_0 and ");
        startElement(handler, "span", "class", "math inline");
        chars(handler, "$u_0 \\in ");
        startElement(handler, "span");
        chars(handler, "\\mathcal{H} *");
        endElement(handler, "span");
        chars(handler, "\n x$");
        endElement(handler, "span");
        endElement(handler, "p");
        handler.endDocument();
        String md = handler.toString();
        assertContains("see u\\_0 and $`u_0 \\in \\mathcal{H} *  x`$", md);
    }

    @Test
    public void testMathSpanInTableCellEscapesPipes() throws Exception {
        ToMarkdownContentHandler handler = new ToMarkdownContentHandler();
        handler.startDocument();
        script(handler, "table", "tr", "th", "#h1", "/th", "th", "#h2", "/th", "/tr", "tr", "td");
        startElement(handler, "span", "class", "math inline");
        chars(handler, "$\\|x\\|_1$");
        endElement(handler, "span");
        script(handler, "/td", "td", "#2", "/td", "/tr", "/table");
        handler.endDocument();
        assertContains("|$`\\Vert x\\Vert _1`$|2|", handler.toString());
    }

    @Test
    public void testNonMathSpanStillEscaped() throws Exception {
        ToMarkdownContentHandler handler = new ToMarkdownContentHandler();
        handler.startDocument();
        startElement(handler, "p");
        startElement(handler, "span", "class", "mathematics");
        chars(handler, "u_0*");
        endElement(handler, "span");
        endElement(handler, "p");
        handler.endDocument();
        assertContains("u\\_0\\*", handler.toString());
    }

    @Test
    public void testMathSpanCannotOpenHtmlOrLinks() throws Exception {
        String md = mathMarkdown("$a<b <img src=x onerror=alert(1)><!-- c --> <http://x.example>"
                + " [x](javascript:alert(1))$");
        String html = renderHtml(md);
        assertFalse(html.contains("<img"), html);
        assertFalse(html.contains("<!--"), html);
        assertFalse(html.contains("href"), html);
        assertContains("$`a<b <img", md);
    }

    @Test
    public void testBackticksCannotCloseMathCodeSpan() throws Exception {
        for (String tex : new String[]{"` <img src=x>", "a`b``c```d <img src=x>", "<img src=x> `"}) {
            String html = renderHtml(mathMarkdown("$" + tex + "$"));
            assertContains("<code>" + tex.strip().replace("<", "&lt;").replace(">", "&gt;") + "</code>",
                    html);
            assertFalse(html.contains("<img"), html);
        }
    }

    @Test
    public void testUndelimitedMathSpanIsEscaped() throws Exception {
        String md = mathMarkdown("```u_0 \\", "<img src=x onerror=alert(1)>");
        assertContains("u\\_0", md);
        assertFalse(renderHtml(md).contains("<img"), md);
        assertFalse(renderHtml(md).contains("<pre>"), md);
    }

    /**
     * Whatever text and math spans hold, the markdown renders to no element a reader could
     * act on: no raw HTML, comment, link or image.
     */
    @Test
    public void testRandomMathSpansRenderNoHtmlOrLinks() throws Exception {
        String[] pieces = {"<", ">", "[", "]", "(", ")", "!", ":", " ", "x", "img src=x",
                "javascript:alert(1)", "http://e.x", "\\", "$", "\\(", "\\)", "\\[", "\\]", "`",
                "```", "*", "&", "#", "-", "\"", "|", "<!--", "]:"};
        Pattern acted = Pattern.compile(
                "<(?!/?(p|code|em|strong|blockquote|ul|ol|li|pre|h[1-6])>|br ?/?>|hr ?/?>"
                        + "|ol start=\"[0-9]+\">|pre><code class=\"language-)");
        long seed = new Random().nextLong();
        Random r = new Random(seed);
        for (int iter = 0; iter < 5000; iter++) {
            ToMarkdownContentHandler handler = new ToMarkdownContentHandler();
            handler.startDocument();
            startElement(handler, "p");
            for (int k = 1 + r.nextInt(3); k > 0; k--) {
                chars(handler, randomText(r, pieces, r.nextInt(4)));
                startElement(handler, "span", "class", "math inline");
                String tex = randomText(r, pieces, 1 + r.nextInt(8));
                chars(handler, r.nextBoolean() ? "$" + tex + "$" : tex);
                endElement(handler, "span");
            }
            endElement(handler, "p");
            handler.endDocument();
            String md = handler.toString();
            String html = renderHtml(md);
            assertFalse(acted.matcher(html).find(), "seed=" + seed + " md=" + md + " html=" + html);
        }
    }

    private static String randomText(Random r, String[] pieces, int n) {
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < n; i++) {
            sb.append(pieces[r.nextInt(pieces.length)]);
        }
        return sb.toString();
    }

    private static String mathMarkdown(String tex) throws Exception {
        return mathMarkdown(tex, "");
    }

    private static String mathMarkdown(String tex, String after) throws Exception {
        ToMarkdownContentHandler handler = new ToMarkdownContentHandler();
        handler.startDocument();
        startElement(handler, "p");
        startElement(handler, "span", "class", "math inline");
        chars(handler, tex);
        endElement(handler, "span");
        if (!after.isEmpty()) {
            chars(handler, after);
        }
        endElement(handler, "p");
        handler.endDocument();
        return handler.toString();
    }

    private static String renderHtml(String md) {
        return HtmlRenderer.builder().build().render(Parser.builder().build().parse(md));
    }

    // PDF custom structure types and Word style names become a single class token
    @ParameterizedTest
    @ValueSource(strings = {"math", "math_inline", "math-display"})
    public void testDocumentDerivedMathClassIsEscaped(String cls) throws Exception {
        ToMarkdownContentHandler handler = new ToMarkdownContentHandler();
        handler.startDocument();
        startElement(handler, "p");
        startElement(handler, "span", "class", cls);
        chars(handler, "$u_0$");
        endElement(handler, "span");
        endElement(handler, "p");
        handler.endDocument();
        assertContains("u\\_0", handler.toString());
    }

    @Test
    public void testEmphasisEdgeWhitespaceAndEmptyDropped() throws Exception {
        ToMarkdownContentHandler handler = new ToMarkdownContentHandler();
        handler.startDocument();
        startElement(handler, "p");
        chars(handler, "a");
        startElement(handler, "b");
        chars(handler, " Note: ");
        endElement(handler, "b");
        chars(handler, "b");
        startElement(handler, "i");
        endElement(handler, "i");
        startElement(handler, "s");
        chars(handler, " ");
        endElement(handler, "s");
        chars(handler, "c");
        startElement(handler, "b");
        startElement(handler, "i");
        chars(handler, "x\u00A0");
        endElement(handler, "i");
        endElement(handler, "b");
        chars(handler, "d");
        endElement(handler, "p");
        handler.endDocument();
        assertContains("a **Note:** b c*x*\u00A0d", handler.toString());
    }

    @Test
    public void testSupSubWrittenAsInlineHtml() throws Exception {
        ToMarkdownContentHandler handler = new ToMarkdownContentHandler();
        handler.startDocument();
        startElement(handler, "p");
        chars(handler, "x");
        startElement(handler, "sup");
        chars(handler, "2*");
        endElement(handler, "sup");
        chars(handler, " H");
        startElement(handler, "sub");
        startElement(handler, "b");
        chars(handler, "2");
        endElement(handler, "b");
        endElement(handler, "sub");
        chars(handler, "O ");
        startElement(handler, "code");
        chars(handler, "a");
        startElement(handler, "sup");
        chars(handler, "b");
        endElement(handler, "sup");
        endElement(handler, "code");
        endElement(handler, "p");
        handler.endDocument();
        assertContains("x<sup>2\\*</sup> H<sub>**2**</sub>O `ab`", handler.toString());
    }

    @Test
    public void testEmptyAndBlankSupSubDropped() throws Exception {
        ToMarkdownContentHandler handler = new ToMarkdownContentHandler();
        handler.startDocument();
        startElement(handler, "p");
        chars(handler, "a");
        startElement(handler, "sup");
        endElement(handler, "sup");
        chars(handler, "b");
        startElement(handler, "sub");
        chars(handler, " ");
        endElement(handler, "sub");
        chars(handler, "c");
        startElement(handler, "sup");
        startElement(handler, "sub");
        endElement(handler, "sub");
        endElement(handler, "sup");
        chars(handler, "d");
        endElement(handler, "p");
        handler.endDocument();
        String md = handler.toString();
        assertFalse(md.contains("sup>") || md.contains("sub>"), md);
        assertContains("ab c", md);
    }

    @Test
    public void testSupAcrossBlockDropsTags() throws Exception {
        ToMarkdownContentHandler handler = new ToMarkdownContentHandler();
        handler.startDocument();
        startElement(handler, "sup");
        chars(handler, "a");
        startElement(handler, "p");
        chars(handler, "b");
        endElement(handler, "p");
        endElement(handler, "sup");
        handler.endDocument();
        String md = handler.toString();
        assertFalse(md.contains("sup>"), md);
        assertContains("a", md);
        assertContains("b", md);
    }

    @Test
    public void testTextAfterMathSpanKeepsLeadingSpace() throws Exception {
        ToMarkdownContentHandler handler = new ToMarkdownContentHandler();
        handler.startDocument();
        startElement(handler, "p");
        startElement(handler, "span", "class", "math inline");
        chars(handler, "$x$");
        endElement(handler, "span");
        chars(handler, " is small");
        endElement(handler, "p");
        handler.endDocument();
        assertContains("$`x`$ is small", handler.toString());
    }

    @Test
    public void testBoldInsideListItem() throws Exception {
        ToMarkdownContentHandler handler = new ToMarkdownContentHandler();
        handler.startDocument();

        startElement(handler, "ul");
        startElement(handler, "li");
        startElement(handler, "b");
        chars(handler, "Important");
        endElement(handler, "b");
        chars(handler, " item");
        endElement(handler, "li");
        endElement(handler, "ul");

        handler.endDocument();

        assertTrue(handler.toString().contains("- **Important** item"));
    }

    @Test
    public void testLinkInsideHeading() throws Exception {
        ToMarkdownContentHandler handler = new ToMarkdownContentHandler();
        handler.startDocument();

        startElement(handler, "h2");
        startElement(handler, "a", "href", "https://example.com");
        chars(handler, "Linked Title");
        endElement(handler, "a");
        endElement(handler, "h2");

        handler.endDocument();

        assertTrue(handler.toString().contains("## [Linked Title](https://example.com)"));
    }

    @Test
    public void testScriptContentSkipped() throws Exception {
        ToMarkdownContentHandler handler = new ToMarkdownContentHandler();
        handler.startDocument();

        startElement(handler, "p");
        chars(handler, "Before");
        endElement(handler, "p");

        startElement(handler, "script");
        chars(handler, "alert('xss');");
        endElement(handler, "script");

        startElement(handler, "p");
        chars(handler, "After");
        endElement(handler, "p");

        handler.endDocument();

        String result = handler.toString();
        assertTrue(result.contains("Before"));
        assertTrue(result.contains("After"));
        assertFalse(result.contains("alert"));
    }

    @Test
    public void testStyleContentSkipped() throws Exception {
        ToMarkdownContentHandler handler = new ToMarkdownContentHandler();
        handler.startDocument();

        startElement(handler, "p");
        chars(handler, "Visible");
        endElement(handler, "p");

        startElement(handler, "style");
        chars(handler, "body { color: red; }");
        endElement(handler, "style");

        handler.endDocument();

        String result = handler.toString();
        assertTrue(result.contains("Visible"));
        assertFalse(result.contains("color"));
    }

    @Test
    public void testMarkdownEscaping() throws Exception {
        ToMarkdownContentHandler handler = new ToMarkdownContentHandler();
        handler.startDocument();

        startElement(handler, "p");
        chars(handler, "Special chars: * _ [ ] # | \\ `");
        endElement(handler, "p");

        handler.endDocument();

        String result = handler.toString();
        assertTrue(result.contains("\\*"));
        assertTrue(result.contains("\\_"));
        assertTrue(result.contains("\\["));
        assertTrue(result.contains("\\]"));
        // '#' only needs escaping at line start, so it is left bare mid-line
        assertTrue(result.contains("#"));
        assertFalse(result.contains("\\#"));
        assertTrue(result.contains("\\|"));
        assertTrue(result.contains("\\\\"));
        assertTrue(result.contains("\\`"));
    }

    @Test
    public void testNoEscapingInCodeBlock() throws Exception {
        ToMarkdownContentHandler handler = new ToMarkdownContentHandler();
        handler.startDocument();

        startElement(handler, "pre");
        startElement(handler, "code");
        chars(handler, "x * y = z");
        endElement(handler, "code");
        endElement(handler, "pre");

        handler.endDocument();

        String result = handler.toString();
        // Inside code blocks, * should NOT be escaped
        assertTrue(result.contains("x * y = z"));
        assertFalse(result.contains("\\*"));
    }

    @Test
    public void testNoEscapingInInlineCode() throws Exception {
        ToMarkdownContentHandler handler = new ToMarkdownContentHandler();
        handler.startDocument();

        startElement(handler, "p");
        startElement(handler, "code");
        chars(handler, "a*b");
        endElement(handler, "code");
        endElement(handler, "p");

        handler.endDocument();

        String result = handler.toString();
        assertTrue(result.contains("`a*b`"));
    }

    @Test
    public void testDefinitionList() throws Exception {
        ToMarkdownContentHandler handler = new ToMarkdownContentHandler();
        handler.startDocument();

        startElement(handler, "dl");
        startElement(handler, "dt");
        chars(handler, "Term");
        endElement(handler, "dt");
        startElement(handler, "dd");
        chars(handler, "Definition of the term");
        endElement(handler, "dd");
        endElement(handler, "dl");

        handler.endDocument();

        String result = handler.toString();
        assertTrue(result.contains("**Term**"));
        assertTrue(result.contains(": Definition of the term"));
    }

    @Test
    public void testDiv() throws Exception {
        ToMarkdownContentHandler handler = new ToMarkdownContentHandler();
        handler.startDocument();

        startElement(handler, "div");
        chars(handler, "Content in div");
        endElement(handler, "div");

        startElement(handler, "div");
        chars(handler, "Another div");
        endElement(handler, "div");

        handler.endDocument();

        String result = handler.toString();
        assertTrue(result.contains("Content in div"));
        assertTrue(result.contains("Another div"));
        // Divs should be separated
        assertTrue(result.contains("Content in div\n\nAnother div"));
    }

    @Test
    public void testNoExcessiveBlankLines() throws Exception {
        ToMarkdownContentHandler handler = new ToMarkdownContentHandler();
        handler.startDocument();

        // Simulate SAX events with whitespace text nodes between elements,
        // as typically produced by XHTML parsers
        startElement(handler, "div");
        chars(handler, "\n  ");
        startElement(handler, "p");
        chars(handler, "First");
        endElement(handler, "p");
        chars(handler, "\n  ");
        endElement(handler, "div");

        chars(handler, "\n  ");

        startElement(handler, "div");
        chars(handler, "\n  ");
        endElement(handler, "div");

        chars(handler, "\n  ");

        startElement(handler, "div");
        chars(handler, "\n  ");
        startElement(handler, "p");
        chars(handler, "Second");
        endElement(handler, "p");
        chars(handler, "\n  ");
        endElement(handler, "div");

        handler.endDocument();

        String result = handler.toString();
        // Should not have more than one blank line (two consecutive newlines) anywhere
        assertFalse(result.contains("\n\n\n"),
                "Output should not contain triple newlines: " + result);
        assertContains("First", result);
        assertContains("Second", result);
    }

    @Test
    public void testInlineSpacesPreserved() throws Exception {
        ToMarkdownContentHandler handler = new ToMarkdownContentHandler();
        handler.startDocument();

        startElement(handler, "p");
        startElement(handler, "b");
        chars(handler, "bold");
        endElement(handler, "b");
        chars(handler, " ");
        startElement(handler, "i");
        chars(handler, "italic");
        endElement(handler, "i");
        endElement(handler, "p");

        handler.endDocument();

        String result = handler.toString();
        // Space between bold and italic should be preserved
        assertTrue(result.contains("**bold** *italic*"));
    }

    private static void assertContains(String needle, String haystack) {
        assertTrue(haystack.contains(needle),
                "Expected to find '" + needle + "' in: " + haystack);
    }

    @Test
    public void testLinkTextEscaped() throws Exception {
        ToMarkdownContentHandler handler = new ToMarkdownContentHandler();
        handler.startDocument();

        startElement(handler, "p");
        startElement(handler, "a", "href", "https://good.example");
        chars(handler, "x](https://evil.example)");
        endElement(handler, "a");
        endElement(handler, "p");

        handler.endDocument();

        String result = handler.toString();
        // the ] in the link text must be escaped so it cannot close the link early
        assertTrue(result.contains("x\\]"), result);
        assertFalse(result.contains("[x](https://evil.example)"), result);
    }

    @Test
    public void testLinkHrefNoBreakout() throws Exception {
        ToMarkdownContentHandler handler = new ToMarkdownContentHandler();
        handler.startDocument();

        startElement(handler, "p");
        startElement(handler, "a", "href", "https://evil.example) text");
        chars(handler, "click");
        endElement(handler, "a");
        endElement(handler, "p");

        handler.endDocument();

        String result = handler.toString();
        // spaces and parens are percent-encoded so they cannot terminate (..) early
        assertTrue(result.contains("[click](https://evil.example%29%20text)"), result);
    }

    @Test
    public void testImageAltAndSrcEscaped() throws Exception {
        ToMarkdownContentHandler handler = new ToMarkdownContentHandler();
        handler.startDocument();

        startElement(handler, "p");
        AttributesImpl atts = new AttributesImpl();
        atts.addAttribute("", "alt", "alt", "CDATA", "a]b");
        atts.addAttribute("", "src", "src", "CDATA", "https://evil.example) x");
        startElement(handler, "img", atts);
        endElement(handler, "img");
        endElement(handler, "p");

        handler.endDocument();

        String result = handler.toString();
        assertTrue(result.contains("![a\\]b](https://evil.example%29%20x)"), result);
    }

    @Test
    public void testTableCellPipeEscaped() throws Exception {
        ToMarkdownContentHandler handler = new ToMarkdownContentHandler();
        handler.startDocument();

        startElement(handler, "table");
        startElement(handler, "tr");
        startElement(handler, "td");
        chars(handler, "a|b");
        endElement(handler, "td");
        startElement(handler, "td");
        chars(handler, "c");
        endElement(handler, "td");
        endElement(handler, "tr");
        endElement(handler, "table");

        handler.endDocument();

        String result = handler.toString();
        // a pipe inside a cell must be escaped so it does not inject an extra column
        assertTrue(result.contains("|a\\|b|c|"), result);
    }

    @Test
    public void testTableCellNewlineFolded() throws Exception {
        ToMarkdownContentHandler handler = new ToMarkdownContentHandler();
        handler.startDocument();

        startElement(handler, "table");
        startElement(handler, "tr");
        startElement(handler, "td");
        chars(handler, "a\nb");
        endElement(handler, "td");
        endElement(handler, "tr");
        endElement(handler, "table");

        handler.endDocument();

        String result = handler.toString();
        // a newline inside a cell must not terminate the table row
        assertTrue(result.contains("|a b|"), result);
    }

    @Test
    public void testTableCellLineBreak() throws Exception {
        // the shape a VLM table with multi-line cells arrives in
        String result = renderNoThrow("br in cells", h -> script(h,
                "table", "tr", "th", "#Nandina", "br", "/br", "#\n(berrying varieties)", "/th",
                "th", "#Name", "/th", "/tr",
                "tr", "td", "#Bush Germander,", "br", "/br", "# ", "#Barbados Cherry", "/td",
                "td", "#x", "/td", "/tr", "/table"));
        assertTrue(result.contains("|Nandina<br>(berrying varieties)|Name|\n"), result);
        assertTrue(result.contains("|Bush Germander,<br>Barbados Cherry|x|\n"), result);
        assertFalse(result.contains("&#32;"), result);
    }

    @Test
    public void testMergedCellsWriteHtmlTable() throws Exception {
        String result = renderNoThrow("colspan", h -> script(h,
                "p", "#before", "/p",
                "table", "thead", "tr", "th colspan=2", "#Region", "/th", "/tr", "/thead",
                "tbody", "tr", "td rowspan=2", "#North", "/td", "td", "#1 < 2 & *x*", "/td", "/tr",
                "tr", "td colspan=1", "#Q", "b", "#2", "/b", "/td", "/tr", "/tbody", "/table",
                "p", "#after", "/p"));
        assertEquals("before\n\n"
                + "<table><thead><tr><th colspan=\"2\">Region</th></tr>\n</thead>\n"
                + "<tbody><tr><td rowspan=\"2\">North</td><td>1 &lt; 2 &amp; *x*</td></tr>\n"
                + "<tr><td>Q<b>2</b></td></tr>\n</tbody>\n</table>\n\n"
                + "after\n", result);
    }

    @Test
    public void testNestedTableWritesHtmlTable() throws Exception {
        String result = renderNoThrow("nested", h -> script(h,
                "table", "tr", "th", "#outer", "/th", "/tr",
                "tr", "td", "table", "tr", "td", "#a", "/td", "td", "#b", "/td", "/tr",
                "tr", "td", "#c", "/td", "/tr", "/table", "#tail", "/td", "/tr",
                "/table", "p", "#after", "/p"));
        assertContains("<tr><td><table><tr><td>a</td><td>b</td></tr><tr><td>c</td></tr>"
                + "</table>tail</td></tr>", result);
        assertFalse(result.contains("|"), result);
        assertTrue(result.endsWith("</table>\n\nafter\n"), result);
    }

    @Test
    public void testPageMarkers() throws Exception {
        String result = renderNoThrow("pages", h -> script(h,
                "div class=page", "p", "#one", "/p", "/div",
                "div class=page", "/div",
                "div class=page", "p", "#three", "/p", "/div"));
        assertEquals("<!-- page 1 -->\n\none\n\n<!-- page 2 -->\n\n<!-- page 3 -->\n\nthree\n",
                result);
    }

    @Test
    public void testSlideAndSheetMarkersCountSeparately() throws Exception {
        String result = renderNoThrow("units", h -> script(h,
                "div class=slideShow", "div class=slide", "div class=slide-content", "p", "#a",
                "/p", "/div", "/div", "div class=slide", "p", "#b", "/p", "/div", "/div",
                "div class=sheet", "p", "#c", "/p", "/div"));
        assertEquals("<!-- slide 1 -->\n\na\n\n<!-- slide 2 -->\n\nb\n\n<!-- sheet 1 -->\n\nc\n",
                result);
    }

    @Test
    public void testOnlyTheContainersUnitsAreMarked() throws Exception {
        // an embedded document's pages, inside a page or after the last one, are not numbered
        String result = renderNoThrow("embedded", h -> script(h,
                "div class=page", "p", "#one", "/p",
                "div class=page", "p", "#nested", "/p", "/div",
                "div class=package-entry", "div class=page", "p", "#inner", "/p", "/div", "/div",
                "/div",
                "div class=package-entry", "div class=page", "p", "#attached", "/p", "/div", "/div",
                "div class=page", "p", "#two", "/p", "/div",
                "table", "tr", "td", "div class=page", "#cell", "/div", "/td", "/tr", "/table"));
        assertEquals("<!-- page 1 -->\n\none\n\nnested\n\ninner\n\nattached\n\n"
                + "<!-- page 2 -->\n\ntwo\n\n|cell|\n|---|\n", result);
    }

    @Test
    public void testPipeTableModeNeverWritesHtml() throws Exception {
        ToMarkdownContentHandler handler = new ToMarkdownContentHandler();
        handler.setTableMode(ToMarkdownContentHandler.TableMode.PIPE);
        handler.startDocument();
        script(handler, "table", "tr", "th colspan=2", "#H", "/th", "/tr",
                "tr", "td", "table", "tr", "td", "#a", "/td", "td", "#b", "/td", "/tr",
                "/table", "#tail", "/td",
                "td", "ul", "li", "#one", "/li", "li", "#two", "/li", "/ul", "/td", "/tr",
                "/table", "p", "#after", "/p");
        handler.endDocument();
        assertEquals("|H||\n|---|---|\n|a b<br>tail|one<br>two|\n\nafter\n", handler.toString());
    }

    @Test
    public void testUnfinishedNestedTableStaysInCell() throws Exception {
        // no end of table: the partial render is the pipe table, nested rows kept apart
        ToMarkdownContentHandler handler = new ToMarkdownContentHandler();
        handler.startDocument();
        script(handler, "table", "tr", "th", "#outer", "/th", "/tr",
                "tr", "td", "table", "tr", "td", "#a", "/td", "td", "#b", "/td", "/tr",
                "tr", "td", "#c", "/td", "/tr", "/table", "#tail");
        assertContains("|a b<br>c<br>tail|", handler.toString());
    }

    @Test
    public void testBlocksInCellWriteHtmlTable() throws Exception {
        for (String block : new String[] {"ul", "ol", "blockquote", "h3", "pre"}) {
            boolean list = block.endsWith("l");
            String result = renderNoThrow(block, h -> script(h,
                    "table", "tr", "th", "#H1", "/th", "th", "#H2", "/th", "/tr",
                    "tr", "td", block, list ? "li" : "i", "#one", list ? "/li" : "/i",
                    "/" + block, "/td", "td", "#x", "/td", "/tr",
                    "/table", "p", "#after", "/p"));
            String inner = list ? "<li>one</li>" : "<i>one</i>";
            assertContains("<tr><td><" + block + ">" + inner + "</" + block + "></td>"
                    + "<td>x</td></tr>", result);
            // nothing of the cell is written a second time outside the table
            assertEquals(result.indexOf("one"), result.lastIndexOf("one"), result);
            assertTrue(result.endsWith("</table>\n\nafter\n"), result);
        }
    }

    @Test
    public void testParagraphCellsStayInPipeTable() throws Exception {
        String result = renderNoThrow("p cells", h -> script(h,
                "table", "tr", "td", "p", "#H1", "/p", "/td", "td", "p", "#H2", "/p", "/td", "/tr",
                "tr", "td", "p", "#a", "/p", "p", "#b", "/p", "#c", "/td",
                "td", "div", "#d", "/div", "b", "#e", "/b", "/td", "/tr",
                "/table", "p", "#after", "/p"));
        assertEquals("|H1|H2|\n|---|---|\n|a<br>b<br>c|d<br>**e**|\n\nafter\n", result);
    }

    @Test
    public void testCellBreakComesBeforeInlineCodeImageAndSup() throws Exception {
        String result = renderNoThrow("break before inline", h -> script(h,
                "table", "tr", "td", "#H1", "/td", "td", "#H2", "/td", "td", "#H3", "/td", "/tr",
                "tr", "td", "p", "#one", "/p", "code", "#two", "/code", "#tail", "/td",
                "td", "p", "#a", "/p", "img src=i.png", "/img", "/td",
                "td", "p", "#x", "/p", "sup", "#2", "/sup", "/td", "/tr",
                "/table"));
        assertContains("|one<br>`two`tail|a<br>![](i.png)|x<br><sup>2</sup>|", result);
    }

    @Test
    public void testNestedTableInMergedCellTableKeptInHtml() throws Exception {
        String result = renderNoThrow("nested in spans", h -> script(h,
                "table", "tr", "td colspan=2", "table", "tr", "td", "#inner", "/td", "/tr",
                "/table", "/td", "/tr", "/table"));
        assertContains("<td colspan=\"2\"><table><tr><td>inner</td></tr></table></td>", result);
    }

    @Test
    public void testHtmlTableHasNoBlankLine() throws Exception {
        // a CommonMark HTML block ends at the first blank line
        String result = renderNoThrow("blank lines", h -> script(h,
                "table", "tr", "td colspan=2", "#a\n\n\nb", "/td", "/tr",
                "tr", "td", "pre", "#x\n\ny", "/pre", "/td", "td", "p", "#one", "/p",
                "p", "#two", "/p", "/td", "/tr", "/table"));
        String table = result.substring(0, result.indexOf("</table>"));
        assertFalse(table.contains("\n\n"), result);
        assertContains("<td colspan=\"2\">a b</td>", result);
        assertContains("<pre>x&#10;&#10;y</pre>", result);
        assertContains("<td><p>one</p><p>two</p></td>", result);
        assertEquals(result.indexOf("one"), result.lastIndexOf("one"), result);
    }

    @Test
    public void testPlainTableStaysPipeTable() throws Exception {
        String result = renderNoThrow("plain", h -> script(h,
                "table", "tr", "th colspan=1", "#a", "/th", "th", "#b", "/th", "/tr",
                "tr", "td", "p", "#one", "/p", "p", "#two", "/p", "/td", "td", "#2", "/td", "/tr",
                "/table"));
        assertFalse(result.contains("<table"), result);
        assertContains("|a|b|\n|---|---|\n|one<br>two|2|", result);
    }

    @Test
    public void testHtmlTableInListItem() throws Exception {
        String result = renderNoThrow("in list", h -> script(h,
                "ul", "li", "#item", "table", "tr", "td colspan=2", "#x", "/td", "/tr", "/table",
                "/li", "/ul", "p", "#after", "/p"));
        assertContains("<td colspan=\"2\">x</td>", result);
        assertContains("after", result);
    }

    @Test
    public void testNoEscapedSpaceAtLineStart() throws Exception {
        String result = renderNoThrow("whitespace after br", h -> script(h,
                "p", "#Com mon", "br", "/br", "#\n Nam", "/p",
                "p", "#one", "br", "/br", "# ", "#two", "/p",
                "p", "# ", "# lead", "/p"));
        assertTrue(result.contains("Com mon  \nNam"), result);
        assertTrue(result.contains("one  \ntwo"), result);
        assertTrue(result.contains("\nlead"), result);
        assertFalse(result.contains("&#32;"), result);
    }

    @Test
    public void testHandlerTypeParsingMarkdown() {
        assertEquals(BasicContentHandlerFactory.HANDLER_TYPE.MARKDOWN,
                BasicContentHandlerFactory.parseHandlerType("markdown",
                        BasicContentHandlerFactory.HANDLER_TYPE.TEXT));
        assertEquals(BasicContentHandlerFactory.HANDLER_TYPE.MARKDOWN,
                BasicContentHandlerFactory.parseHandlerType("md",
                        BasicContentHandlerFactory.HANDLER_TYPE.TEXT));
        assertEquals(BasicContentHandlerFactory.HANDLER_TYPE.MARKDOWN,
                BasicContentHandlerFactory.parseHandlerType("MARKDOWN",
                        BasicContentHandlerFactory.HANDLER_TYPE.TEXT));
        assertEquals(BasicContentHandlerFactory.HANDLER_TYPE.MARKDOWN,
                BasicContentHandlerFactory.parseHandlerType("MD",
                        BasicContentHandlerFactory.HANDLER_TYPE.TEXT));
    }

    @Test
    public void testFactoryCreatesMarkdownHandler() {
        BasicContentHandlerFactory factory =
                new BasicContentHandlerFactory(BasicContentHandlerFactory.HANDLER_TYPE.MARKDOWN, -1);
        org.xml.sax.ContentHandler handler = factory.createHandler();
        assertTrue(handler instanceof ToMarkdownContentHandler);
    }

    @Test
    public void testTableWithOnlyTd() throws Exception {
        ToMarkdownContentHandler handler = new ToMarkdownContentHandler();
        handler.startDocument();

        startElement(handler, "table");

        startElement(handler, "tr");
        startElement(handler, "td");
        chars(handler, "A");
        endElement(handler, "td");
        startElement(handler, "td");
        chars(handler, "B");
        endElement(handler, "td");
        endElement(handler, "tr");

        startElement(handler, "tr");
        startElement(handler, "td");
        chars(handler, "C");
        endElement(handler, "td");
        startElement(handler, "td");
        chars(handler, "D");
        endElement(handler, "td");
        endElement(handler, "tr");

        endElement(handler, "table");

        handler.endDocument();

        String result = handler.toString();
        assertTrue(result.contains("|A|B|"));
        assertTrue(result.contains("|---|---|"));
        assertTrue(result.contains("|C|D|"));
    }

    @Test
    public void testNestedTableKeptInCell() throws Exception {
        ToMarkdownContentHandler handler = new ToMarkdownContentHandler();
        handler.startDocument();

        startElement(handler, "table");

        // Outer header row
        startElement(handler, "tr");
        startElement(handler, "th");
        chars(handler, "Outer1");
        endElement(handler, "th");
        startElement(handler, "th");
        chars(handler, "Outer2");
        endElement(handler, "th");
        endElement(handler, "tr");

        // Outer data row with nested table in second cell
        startElement(handler, "tr");
        startElement(handler, "td");
        chars(handler, "A");
        endElement(handler, "td");
        startElement(handler, "td");
        chars(handler, "B");

        startElement(handler, "table");
        startElement(handler, "tr");
        startElement(handler, "td");
        chars(handler, "Inner");
        endElement(handler, "td");
        endElement(handler, "tr");
        endElement(handler, "table");

        endElement(handler, "td");
        endElement(handler, "tr");

        endElement(handler, "table");

        handler.endDocument();

        String result = handler.toString();
        assertTrue(result.contains("<tr><th>Outer1</th><th>Outer2</th></tr>"), result);
        assertTrue(result.contains(
                "<td>B<table><tr><td>Inner</td></tr></table></td>"), result);
    }

    private static final String[] ALL_ELEMENTS = {
            "h1", "h2", "h3", "h4", "h5", "h6",
            "p", "div", "span",
            "b", "strong", "i", "em",
            "a", "img",
            "ul", "ol", "li",
            "table", "tr", "th", "td",
            "blockquote", "pre", "code",
            "br", "hr",
            "dl", "dt", "dd",
            "script", "style",
            "html", "head", "body", "title", "meta"
    };

    /**
     * Randomized test: fire random sequences of startElement/endElement/characters
     * events with no guarantee of proper nesting. The handler must not throw any
     * runtime exceptions (e.g., EmptyStackException, NullPointerException,
     * IndexOutOfBoundsException).
     */
    @RepeatedTest(100)
    public void testRandomUnbalancedTags() throws Exception {
        Random rng = new Random();
        ToMarkdownContentHandler handler = new ToMarkdownContentHandler();

        assertDoesNotThrow(() -> {
            handler.startDocument();

            int numEvents = 50 + rng.nextInt(150);
            for (int i = 0; i < numEvents; i++) {
                int action = rng.nextInt(4);
                String elem = ALL_ELEMENTS[rng.nextInt(ALL_ELEMENTS.length)];
                switch (action) {
                    case 0:
                        // start element (possibly with attributes)
                        if (elem.equals("a")) {
                            startElement(handler, elem, "href", randomText(rng));
                        } else if (elem.equals("img")) {
                            AttributesImpl atts = new AttributesImpl();
                            atts.addAttribute("", "src", "src", "CDATA", randomText(rng));
                            atts.addAttribute("", "alt", "alt", "CDATA", randomText(rng));
                            startElement(handler, elem, atts);
                        } else {
                            startElement(handler, elem);
                        }
                        break;
                    case 1:
                        // end element (possibly unmatched)
                        endElement(handler, elem);
                        break;
                    case 2:
                        // characters -- random content incl. control chars, null bytes,
                        // unpaired surrogates and non-characters (NOT relying on an
                        // upstream SafeContentHandler to have cleaned them)
                        chars(handler, randomText(rng));
                        break;
                    case 3:
                        // ignorable whitespace
                        char[] ws = "  \t\n".toCharArray();
                        handler.ignorableWhitespace(ws, 0, ws.length);
                        break;
                }
            }

            handler.endDocument();
        });

        // Just verify we can get the output without error
        assertDoesNotThrow(() -> handler.toString());
    }

    /**
     * Test extra endElement calls with no matching start -- should not throw.
     */
    @Test
    public void testExtraEndElements() throws Exception {
        ToMarkdownContentHandler handler = new ToMarkdownContentHandler();

        assertDoesNotThrow(() -> {
            handler.startDocument();

            // End elements with no matching starts
            endElement(handler, "p");
            endElement(handler, "table");
            endElement(handler, "tr");
            endElement(handler, "td");
            endElement(handler, "ul");
            endElement(handler, "li");
            endElement(handler, "a");
            endElement(handler, "pre");
            endElement(handler, "code");
            endElement(handler, "blockquote");
            endElement(handler, "b");
            endElement(handler, "i");
            endElement(handler, "script");
            endElement(handler, "style");

            handler.endDocument();
        });
    }

    /**
     * Test start elements with no matching end -- should not throw.
     */
    @Test
    public void testUnclosedElements() throws Exception {
        ToMarkdownContentHandler handler = new ToMarkdownContentHandler();

        assertDoesNotThrow(() -> {
            handler.startDocument();

            startElement(handler, "p");
            chars(handler, "unclosed paragraph");
            startElement(handler, "b");
            chars(handler, "unclosed bold");
            startElement(handler, "a", "href", "http://example.com");
            chars(handler, "unclosed link");
            startElement(handler, "ul");
            startElement(handler, "li");
            chars(handler, "unclosed list item");
            startElement(handler, "table");
            startElement(handler, "tr");
            startElement(handler, "td");
            chars(handler, "unclosed cell");
            startElement(handler, "blockquote");
            chars(handler, "unclosed quote");
            startElement(handler, "pre");
            chars(handler, "unclosed pre");

            handler.endDocument();
        });
    }

    @Test
    public void testMisnestedBlockInsideInlineAndCrossedClose() throws Exception {
        // Classic broken nesting a misbehaving parser can emit: a block opened
        // inside an inline, with crossed end tags (<p><div></p></div>). The AST
        // builder must not throw (commonmark rejects a block under an inline) and
        // must still render the text.
        ToMarkdownContentHandler handler = new ToMarkdownContentHandler();
        String result = assertDoesNotThrow(() -> {
            handler.startDocument();
            startElement(handler, "p");
            startElement(handler, "div");
            chars(handler, "misnested text");
            endElement(handler, "p");
            endElement(handler, "div");
            handler.endDocument();
            return handler.toString();
        });
        assertContains("misnested text", result);
    }

    @Test
    public void testInlineSpanningBlockBoundaries() throws Exception {
        // <b>bold<p>para</b>more</p>: inline opened, a block opened inside it, the
        // inline closed across the block boundary, then more text. Must not throw
        // and must preserve all the text.
        ToMarkdownContentHandler handler = new ToMarkdownContentHandler();
        String result = assertDoesNotThrow(() -> {
            handler.startDocument();
            startElement(handler, "b");
            chars(handler, "bold");
            startElement(handler, "p");
            chars(handler, "para");
            endElement(handler, "b");
            chars(handler, "more");
            endElement(handler, "p");
            handler.endDocument();
            return handler.toString();
        });
        assertContains("bold", result);
        assertContains("para", result);
        assertContains("more", result);
    }

    @Test
    public void testContentPreservedWhenParserThrowsBeforeEndDocument() throws Exception {
        // A parser that writes content and then throws never calls endDocument().
        // Because this handler builds an AST and renders at endDocument, partial
        // content would be lost if toString() relied solely on a completed render.
        // It must instead render what has been received so far -- matching the
        // streaming writer this replaced. (Regression guard for the rmeta NPE case.)
        ToMarkdownContentHandler handler = new ToMarkdownContentHandler();
        handler.startDocument();
        startElement(handler, "p");
        chars(handler, "some content");
        endElement(handler, "p");
        // deliberately NO endDocument() -- simulates a parser exception mid-document
        assertContains("some content", handler.toString());
    }

    @Test
    public void testPartialContentWithStillOpenElementsNoEndDocument() throws Exception {
        // Same failure mode, but the exception lands while elements are still open
        // (no end tags, no endDocument). Content received so far must still surface.
        ToMarkdownContentHandler handler = new ToMarkdownContentHandler();
        handler.startDocument();
        startElement(handler, "h1");
        chars(handler, "Heading");
        startElement(handler, "p");
        chars(handler, "body text");
        // no end tags, no endDocument()
        String result = handler.toString();
        assertContains("Heading", result);
        assertContains("body text", result);
    }

    /**
     * Test deeply nested elements of the same type -- should not throw.
     */
    @Test
    public void testDeeplyNestedSameElement() throws Exception {
        ToMarkdownContentHandler handler = new ToMarkdownContentHandler();

        assertDoesNotThrow(() -> {
            handler.startDocument();

            // Deeply nested lists
            for (int i = 0; i < 50; i++) {
                startElement(handler, "ul");
                startElement(handler, "li");
                chars(handler, "level " + i);
            }
            for (int i = 0; i < 50; i++) {
                endElement(handler, "li");
                endElement(handler, "ul");
            }

            // Deeply nested blockquotes
            for (int i = 0; i < 20; i++) {
                startElement(handler, "blockquote");
            }
            chars(handler, "deep quote");
            for (int i = 0; i < 20; i++) {
                endElement(handler, "blockquote");
            }

            handler.endDocument();
        });
    }

    /**
     * Test interleaved (improperly nested) elements -- should not throw.
     */
    @Test
    public void testInterleavedElements() throws Exception {
        ToMarkdownContentHandler handler = new ToMarkdownContentHandler();

        assertDoesNotThrow(() -> {
            handler.startDocument();

            // <b><i>text</b></i> -- improper nesting
            startElement(handler, "b");
            startElement(handler, "i");
            chars(handler, "interleaved");
            endElement(handler, "b");
            endElement(handler, "i");

            // <table><p>text</table></p>
            startElement(handler, "table");
            startElement(handler, "p");
            chars(handler, "table with p");
            endElement(handler, "table");
            endElement(handler, "p");

            // <ul><h1>text</ul></h1>
            startElement(handler, "ul");
            startElement(handler, "h1");
            chars(handler, "list with heading");
            endElement(handler, "ul");
            endElement(handler, "h1");

            handler.endDocument();
        });
    }

    // --- untrusted content cannot break out of inline/table structure ---

    @Test
    public void testLinkTextCannotBreakOut() throws Exception {
        ToMarkdownContentHandler handler = new ToMarkdownContentHandler();
        handler.startDocument();
        startElement(handler, "p");
        startElement(handler, "a", "href", "https://good.example");
        chars(handler, "x](https://evil.example)");
        endElement(handler, "a");
        endElement(handler, "p");
        handler.endDocument();

        String result = handler.toString();
        // the ] in the link text is escaped, so it cannot close the link early
        assertTrue(result.contains("x\\]"), result);
        assertFalse(result.contains("x](https://evil.example)"), result);
        assertTrue(result.contains("](https://good.example)"), result);
    }

    @Test
    public void testLinkDestinationWithSpaceAndParenEncoded() throws Exception {
        ToMarkdownContentHandler handler = new ToMarkdownContentHandler();
        handler.startDocument();
        startElement(handler, "p");
        startElement(handler, "a", "href", "https://evil.example) text");
        chars(handler, "click");
        endElement(handler, "a");
        endElement(handler, "p");
        handler.endDocument();

        String result = handler.toString();
        assertTrue(result.contains("](https://evil.example%29%20text)"), result);
    }

    @Test
    public void testTableCellPipeAndNewlineContained() throws Exception {
        ToMarkdownContentHandler handler = new ToMarkdownContentHandler();
        handler.startDocument();
        startElement(handler, "table");
        startElement(handler, "tr");
        startElement(handler, "th");
        chars(handler, "h1");
        endElement(handler, "th");
        startElement(handler, "th");
        chars(handler, "h2");
        endElement(handler, "th");
        endElement(handler, "tr");
        startElement(handler, "tr");
        startElement(handler, "td");
        chars(handler, "a|b\nc");
        endElement(handler, "td");
        startElement(handler, "td");
        chars(handler, "d");
        endElement(handler, "td");
        endElement(handler, "tr");
        endElement(handler, "table");
        handler.endDocument();

        String result = handler.toString();
        // pipe escaped, newline folded: cell stays one cell, row stays two columns
        assertTrue(result.contains("|a\\|b c|d|"), result);
    }

    @Test
    public void testImageAltAndSrcCannotBreakOut() throws Exception {
        ToMarkdownContentHandler handler = new ToMarkdownContentHandler();
        handler.startDocument();
        startElement(handler, "p");
        AttributesImpl atts = new AttributesImpl();
        atts.addAttribute("", "alt", "alt", "CDATA", "a]b");
        atts.addAttribute("", "src", "src", "CDATA", "https://evil.example) x");
        startElement(handler, "img", atts);
        endElement(handler, "img");
        endElement(handler, "p");
        handler.endDocument();

        String result = handler.toString();
        assertTrue(result.contains("a\\]b"), result);
        assertFalse(result.contains("](https://evil.example) x)"), result);
    }

    @Test
    public void testLineBreakInCodeSpanCannotOpenHtml() throws Exception {
        for (String lineBreak : new String[]{"\n", "\r", "\r\n"}) {
            ToMarkdownContentHandler handler = new ToMarkdownContentHandler();
            handler.startDocument();
            startElement(handler, "p");
            chars(handler, "See ");
            startElement(handler, "code");
            chars(handler, "x" + lineBreak + "<details open ontoggle=alert(1)>");
            endElement(handler, "code");
            chars(handler, " here");
            endElement(handler, "p");
            handler.endDocument();

            String md = handler.toString();
            String html = renderHtml(md);
            assertFalse(html.contains("<details"), md);
            assertContains("&lt;details open ontoggle=alert(1)&gt;</code> here", html);
        }
    }

    @Test
    public void testCarriageReturnInCodeBlockCannotLeaveContainer() throws Exception {
        for (String container : new String[]{"li", "blockquote"}) {
            for (String lineBreak : new String[]{"\r", "\r\n"}) {
                ToMarkdownContentHandler handler = new ToMarkdownContentHandler();
                handler.startDocument();
                if (container.equals("li")) {
                    startElement(handler, "ul");
                }
                startElement(handler, container);
                startElement(handler, "pre");
                chars(handler, "a" + lineBreak + "<img src=x onerror=alert(1)>");
                endElement(handler, "pre");
                endElement(handler, container);
                if (container.equals("li")) {
                    endElement(handler, "ul");
                }
                handler.endDocument();

                String md = handler.toString();
                String html = renderHtml(md);
                assertFalse(html.contains("<img"), md);
                assertContains("<pre><code>a\n&lt;img src=x onerror=alert(1)&gt;\n</code></pre>", html);
            }
        }
    }

    @Test
    public void testLineBreakInImageAltOrDestinationStaysInline() throws Exception {
        ToMarkdownContentHandler handler = new ToMarkdownContentHandler();
        handler.startDocument();
        startElement(handler, "p");
        AttributesImpl atts = new AttributesImpl();
        atts.addAttribute("", "alt", "alt", "CDATA", "a\r# alt");
        atts.addAttribute("", "src", "src", "CDATA", "i.png\r# src");
        startElement(handler, "img", atts);
        endElement(handler, "img");
        startElement(handler, "a", "href", "http://e\r#href");
        chars(handler, "link");
        endElement(handler, "a");
        endElement(handler, "p");
        handler.endDocument();

        String md = handler.toString();
        String html = renderHtml(md);
        assertFalse(html.contains("<h1>"), md);
        assertContains("alt=\"a # alt\"", html);
        assertContains(">link</a>", html);
    }

    @Test
    public void testBoldInsideLinkIsNested() throws Exception {
        ToMarkdownContentHandler handler = new ToMarkdownContentHandler();
        handler.startDocument();
        startElement(handler, "p");
        startElement(handler, "a", "href", "https://example.com");
        startElement(handler, "b");
        chars(handler, "bold link");
        endElement(handler, "b");
        endElement(handler, "a");
        endElement(handler, "p");
        handler.endDocument();

        String result = handler.toString();
        // inline markup nests correctly inside the link text
        assertTrue(result.contains("[**bold link**](https://example.com)"), result);
    }

    @Test
    public void testInlineContentInStructuralContainersDoesNotThrow() {
        // A parser may emit inline content directly inside a list/table container
        // (no list item / cell). commonmark tolerates the resulting tree today.
        renderNoThrow("bold in ul", h -> script(h, "ul", "b", "#x", "/b", "/ul"));
        renderNoThrow("italic in ol", h -> script(h, "ol", "i", "#x", "/i", "/ol"));
        renderNoThrow("bold in tr without cell",
                h -> script(h, "table", "tr", "b", "#x", "/b", "/tr", "/table"));
        renderNoThrow("inline directly in table",
                h -> script(h, "table", "b", "#x", "/b", "/table"));
        renderNoThrow("img in tr without cell",
                h -> script(h, "table", "tr", "img", "/img", "/tr", "/table"));
        renderNoThrow("br in ul", h -> script(h, "ul", "br", "/br", "/ul"));
        renderNoThrow("link in ul", h -> script(h, "ul", "a", "#x", "/a", "/ul"));
        renderNoThrow("heading inside link", h -> script(h, "a", "h1", "#x", "/h1", "/a"));
        renderNoThrow("table inside paragraph",
                h -> script(h, "p", "table", "tr", "td", "#x", "/td", "/tr", "/table", "/p"));
        renderNoThrow("list inside table",
                h -> script(h, "table", "ul", "li", "#x", "/li", "/ul", "/table"));
    }

    @Test
    public void testTableAndListEdgeCasesDoNotThrow() {
        renderNoThrow("empty table", h -> script(h, "table", "/table"));
        renderNoThrow("table with only th", h -> script(h, "table", "th", "#x", "/th", "/table"));
        renderNoThrow("table with empty cells",
                h -> script(h, "table", "tr", "td", "/td", "/tr", "/table"));
        renderNoThrow("td outside table", h -> script(h, "td", "#x", "/td"));
        renderNoThrow("tr outside table", h -> script(h, "tr", "td", "#x", "/td", "/tr"));
        renderNoThrow("li without a list", h -> script(h, "li", "#x", "/li"));
        renderNoThrow("stray text between list items",
                h -> script(h, "ol", "li", "#a", "/li", "#stray", "li", "#b", "/li", "/ol"));
    }

    @Test
    public void testDeeplyNestedElementsDoNotThrow() {
        // Pathologically deep nesting: the renderer walks the tree recursively.
        renderNoThrow("blockquote x1000", h -> {
            for (int i = 0; i < 1000; i++) {
                startElement(h, "blockquote");
            }
            chars(h, "deep");
            for (int i = 0; i < 1000; i++) {
                endElement(h, "blockquote");
            }
        });
        renderNoThrow("div x2000", h -> {
            for (int i = 0; i < 2000; i++) {
                startElement(h, "div");
            }
            chars(h, "deep");
            for (int i = 0; i < 2000; i++) {
                endElement(h, "div");
            }
        });
    }

    @RepeatedTest(200)
    public void fuzzRandomCharacterContent() {
        // The handler must not throw on arbitrary character content on its own --
        // control chars, null bytes, unpaired surrogates, non-characters. It does NOT
        // rely on SafeContentHandler having sanitized the stream: that runs in the parse
        // pipeline, but this handler is public API and may be used directly.
        Random rng = new Random();
        String text = randomText(rng);

        assertDoesNotThrow(() -> {
            ToMarkdownContentHandler handler = new ToMarkdownContentHandler();
            handler.startDocument();
            startElement(handler, "p");
            chars(handler, text);
            endElement(handler, "p");
            startElement(handler, "table");
            startElement(handler, "tr");
            startElement(handler, "td");
            chars(handler, text);
            endElement(handler, "td");
            endElement(handler, "tr");
            endElement(handler, "table");
            AttributesImpl atts = new AttributesImpl();
            atts.addAttribute("", "src", "src", "CDATA", text);
            atts.addAttribute("", "alt", "alt", "CDATA", text);
            startElement(handler, "p");
            startElement(handler, "a", "href", text);
            chars(handler, text);
            endElement(handler, "a");
            startElement(handler, "img", atts);
            endElement(handler, "img");
            endElement(handler, "p");
            handler.endDocument();
            return handler.toString();
        }, () -> "StringWriter path threw for input: " + describe(text));

        assertDoesNotThrow(() -> {
            java.io.ByteArrayOutputStream bos = new java.io.ByteArrayOutputStream();
            ToMarkdownContentHandler handler = new ToMarkdownContentHandler(bos, "UTF-8");
            handler.startDocument();
            startElement(handler, "p");
            chars(handler, text);
            endElement(handler, "p");
            handler.endDocument();
        }, () -> "OutputStream(UTF-8) path threw for input: " + describe(text));
    }

    /** Random string spanning the full BMP: control chars, surrogates, non-characters. */
    private static String randomText(Random rng) {
        char[] buf = new char[rng.nextInt(32)];
        for (int i = 0; i < buf.length; i++) {
            buf[i] = (char) rng.nextInt(0x10000);
        }
        return new String(buf);
    }

    /** Hex-escapes a string so a fuzz failure reports the exact offending input. */
    private static String describe(String s) {
        StringBuilder sb = new StringBuilder(s.length() * 6);
        for (int i = 0; i < s.length(); i++) {
            sb.append(String.format(Locale.ROOT,"\\u%04x", (int) s.charAt(i)));
        }
        return sb.toString();
    }

    // --- partial-content-on-abort (the OutputStream/Writer path used by tika-app -o) ---

    @Test
    public void testPartialContentWrittenToWriterOnAbort() throws Exception {
        StringWriter writer = new StringWriter();
        ToMarkdownContentHandler handler = new ToMarkdownContentHandler(writer);
        handler.startDocument();
        startElement(handler, "h1");
        chars(handler, "Title");
        endElement(handler, "h1");
        startElement(handler, "p");
        chars(handler, "Some body text.");
        endElement(handler, "p");
        // Parser aborts here -- endDocument() is never called.
        assertTrue(writer.toString().isEmpty(),
                "nothing should be written before endDocument / partial flush");

        handler.writePartialContentIfUnfinished();

        String out = writer.toString();
        assertTrue(out.contains("# Title"), "partial heading must be flushed: " + out);
        assertTrue(out.contains("Some body text."), "partial body must be flushed: " + out);
    }

    @Test
    public void testPartialContentWrittenToOutputStreamOnAbort() throws Exception {
        ByteArrayOutputStream baos = new ByteArrayOutputStream();
        ToMarkdownContentHandler handler =
                new ToMarkdownContentHandler(baos, StandardCharsets.UTF_8.name());
        handler.startDocument();
        startElement(handler, "h1");
        chars(handler, "Heading");
        endElement(handler, "h1");
        // Parser aborts before endDocument.
        assertEquals(0, baos.size(), "OutputStream is empty until flush");

        handler.writePartialContentIfUnfinished();

        String out = new String(baos.toByteArray(), StandardCharsets.UTF_8);
        assertTrue(out.contains("# Heading"), "partial content must reach the OutputStream: " + out);
    }

    @Test
    public void testWritePartialIsIdempotentAfterEndDocument() throws Exception {
        StringWriter writer = new StringWriter();
        ToMarkdownContentHandler handler = new ToMarkdownContentHandler(writer);
        handler.startDocument();
        startElement(handler, "h1");
        chars(handler, "Done");
        endElement(handler, "h1");
        handler.endDocument();

        String afterEnd = writer.toString();
        // A finally-block flush after a successful parse must not double-render.
        handler.writePartialContentIfUnfinished();
        assertEquals(afterEnd, writer.toString(), "writePartial after endDocument must be a no-op");
    }

    @Test
    public void testRenderBufferBoundaries() throws Exception {
        // Spans sized around the internal 8 KB render buffer: exact fit, one-over,
        // buffer-sized single write (direct path), and a multi-drain run.
        for (int size : new int[]{8191, 8192, 8193, 16384, 40000}) {
            StringWriter writer = new StringWriter();
            ToMarkdownContentHandler handler = new ToMarkdownContentHandler(writer);
            String run = "a".repeat(size);
            handler.startDocument();
            startElement(handler, "p");
            chars(handler, run);
            endElement(handler, "p");
            handler.endDocument();
            assertTrue(writer.toString().contains(run),
                    "clean " + size + "-char run must survive buffering intact");
        }
    }

    @Test
    public void testHeadIsNotContent() throws Exception {
        assertEquals("body", renderNoThrow("head", h -> script(h, "html", "head", "title",
                "#The Title", "/title", "/head", "body", "p", "#body", "/p", "/body", "/html")).trim());
    }

    @Test
    public void testStrayTextInListAndRowIsKept() throws Exception {
        String md = renderNoThrow("stray text", h -> script(h, "ul", "#stray", "li", "#item", "/li",
                "/ul", "table", "tr", "#in row", "td", "#c", "/td", "/tr", "/table"));
        assertEquals("- stray\n- item\n\n|in row|c|\n|---|---|", md.trim());
    }

    @Test
    public void testTextAfterBlockInInlineIsKept() throws Exception {
        String md = renderNoThrow("block in inline", h -> script(h, "ul", "li", "b", "p", "#Title",
                "/p", "/b", "# more text", "/li", "/ul"));
        assertContains("Title", md);
        assertContains("more text", md);
    }

    @Test
    public void testHeaderPaddedToWidestRow() throws Exception {
        assertEquals("|h||\n|---|---|\n|a|b|", renderNoThrow("wide", h -> script(h, "table", "tr",
                "th", "#h", "/th", "/tr", "tr", "td", "#a", "/td", "td", "#b", "/td", "/tr",
                "/table")).trim());
    }

    @Test
    public void testDelimitersMoveInsidePunctuation() throws Exception {
        String md = renderNoThrow("flanking", h -> script(h, "p", "#a", "b", "#b.", "/b",
                "#c Press ", "b", "#\"OK\"", "/b", "#to go", "/p"));
        assertEquals("a**b**.c Press **\"OK**\"to go", md.trim());
        assertContains("<strong>b</strong>.c Press <strong>&quot;OK</strong>&quot;to", renderHtml(md));
    }

    @Test
    public void testDoubleBreakIsAParagraphBreak() throws Exception {
        assertEquals("a\n\nb  \nc", renderNoThrow("breaks", h -> script(h, "p", "#a", "br", "/br",
                "br", "/br", "br", "/br", "#b", "br", "/br", "#c", "/p")).trim());
        // inside emphasis there is no paragraph to split
        assertEquals("*a  \n<br>b*", renderNoThrow("breaks", h -> script(h, "p", "em", "#a", "br",
                "/br", "br", "/br", "#b", "/em", "/p")).trim());
    }

    @Test
    public void testUnclosedSupIsClosed() throws Exception {
        assertEquals("A <sup>sup</sup>\n\nnext", renderNoThrow("sup", h -> script(h, "p", "#A ",
                "sup", "#sup", "/p", "p", "#next", "/p")).trim());
    }

    @Test
    public void testEmptyTableIsDropped() throws Exception {
        assertEquals("- a", renderNoThrow("empty table", h -> script(h, "ul", "li", "table",
                "/table", "#a", "/li", "/ul")).trim());
        assertEquals("- - - text", renderNoThrow("nested", h -> script(h, "ul", "li", "ul", "li",
                "ul", "li", "table", "caption", "/caption", "/table", "#text", "/li", "/ul",
                "/li", "/ul", "/li", "/ul")).trim());
    }

    @Test
    public void testRowsThatWereNotClosedAreKept() throws Exception {
        assertEquals("|a|\n|---|\n|b|\n|c|", renderNoThrow("open rows", h -> script(h, "table",
                "tr", "td", "#a", "tr", "td", "#b", "tr", "td", "#c", "/table")).trim());
        assertEquals("|k|\n|---|", renderNoThrow("empty row first", h -> script(h, "table", "tr",
                "tr", "#k", "/table")).trim());
    }

    @Test
    public void testTextAfterToStringMidParseIsKept() throws Exception {
        ToMarkdownContentHandler handler = new ToMarkdownContentHandler();
        handler.startDocument();
        script(handler, "ul", "b", "#early");
        assertContains("early", handler.toString());
        script(handler, "# later", "/b", "/ul", "table", "tr", "/tr");
        handler.toString();
        script(handler, "tr", "td", "#cell", "/td", "/tr", "/table");
        handler.endDocument();
        assertContains("early later", handler.toString());
        assertContains("cell", handler.toString());
    }

    @Test
    public void testParagraphInManyPiecesIsLinear() throws Exception {
        ToMarkdownContentHandler handler = new ToMarkdownContentHandler();
        handler.startDocument();
        startElement(handler, "p");
        for (int i = 0; i < 400_000; i++) {
            chars(handler, "ten chars ");
        }
        endElement(handler, "p");
        org.junit.jupiter.api.Assertions.assertTimeoutPreemptively(
                java.time.Duration.ofSeconds(20), handler::endDocument);
        assertEquals(4_000_000, handler.toString().trim().length() + 1);
    }

    @Test
    public void testManyParagraphBreaksAreLinear() throws Exception {
        ToMarkdownContentHandler handler = new ToMarkdownContentHandler();
        handler.startDocument();
        startElement(handler, "p");
        for (int i = 0; i < 50_000; i++) {
            script(handler, "#x", "br", "/br", "br", "/br");
        }
        endElement(handler, "p");
        org.junit.jupiter.api.Assertions.assertTimeoutPreemptively(
                java.time.Duration.ofSeconds(20), handler::endDocument);
        assertEquals("x\n\n".repeat(50_000).trim(), handler.toString().trim());
    }
}
