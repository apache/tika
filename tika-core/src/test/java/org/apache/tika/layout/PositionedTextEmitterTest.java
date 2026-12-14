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
package org.apache.tika.layout;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayList;
import java.util.List;

import org.junit.jupiter.api.Test;
import org.xml.sax.helpers.AttributesImpl;

import org.apache.tika.layout.PositionedLine.Role;
import org.apache.tika.metadata.Metadata;
import org.apache.tika.parser.ParseContext;
import org.apache.tika.sax.BodyContentHandler;
import org.apache.tika.sax.ToTextContentHandler;
import org.apache.tika.sax.ToXMLContentHandler;
import org.apache.tika.sax.XHTMLContentHandler;

public class PositionedTextEmitterTest {

    private static PositionedLine line(Role role, float confidence, String... words) {
        List<PositionedWord> list = new ArrayList<>();
        float x = 0;
        for (String word : words) {
            list.add(new PositionedWord(word, new BoundingBox(x, 0, x + 10, 12.5f), confidence,
                    Float.NaN));
            x += 12;
        }
        return new PositionedLine(list, new BoundingBox(0, 0, x, 12.5f), role, 11);
    }

    private static PositionedPage page(PositionedLine... lines) {
        PositionedParagraph paragraph =
                new PositionedParagraph(List.of(lines), new BoundingBox(0, 0, 50, 40), "eng", true);
        return new PositionedPage(List.of(new PositionedBlock(List.of(paragraph), null)), 100, 200);
    }

    private static String xml(boolean markPages, String separator, boolean detail,
                              PositionedPage... pages) throws Exception {
        ToXMLContentHandler handler = new ToXMLContentHandler();
        handler.startDocument();
        // the namespace is declared on a wrapper, and stays in scope
        handler.startPrefixMapping("", XHTMLContentHandler.XHTML);
        handler.startElement(XHTMLContentHandler.XHTML, "body", "body", new AttributesImpl());
        PositionedTextEmitter emitter =
                new PositionedTextEmitter(handler, markPages, separator, detail);
        for (PositionedPage page : pages) {
            emitter.page(page);
        }
        handler.endElement(XHTMLContentHandler.XHTML, "body", "body");
        handler.endDocument();
        return handler.toString();
    }

    // tesseract's own text output has a blank line between paragraphs
    @Test
    public void testPlainTextKeepsBlocksApart() throws Exception {
        BodyContentHandler text = new BodyContentHandler();
        XHTMLContentHandler xhtml = new XHTMLContentHandler(text, new Metadata(), new ParseContext());
        xhtml.startDocument();
        PositionedTextEmitter emitter = new PositionedTextEmitter(xhtml, false, "", false);
        emitter.page(page(line(Role.HEADING, 1, "A", "title"),
                line(Role.BODY, 1, "one", "two"), line(Role.BODY, 1, "three"),
                line(Role.CAPTION, 1, "Fig", "1")));
        emitter.page(page(line(Role.BODY, 1, "four")));
        xhtml.endDocument();
        assertEquals("A title\n\none two\nthree\n\nFig 1\nfour", text.toString().trim());
    }

    @Test
    public void testRunsOfOneRoleAreOneElement() throws Exception {
        String xml = xml(false, null, false, page(
                line(Role.HEADING, 1, "A", "title"), line(Role.HEADING, 1, "continued"),
                line(Role.BODY, 1, "one", "two"), line(Role.BODY, 1, "three"),
                line(Role.CAPTION, 1, "Fig", "1"), line(Role.PULLOUT, 1, "aside"),
                line(Role.BODY, 1, "four")));
        assertTrue(xml.contains("<h1>A title\ncontinued</h1>\n<p>one two\nthree</p>\n" +
                "<p class=\"caption\">Fig 1</p>\n<p class=\"pullout\">aside</p>\n<p>four</p>"), xml);
        assertTrue(!xml.contains("title=") && !xml.contains("span"), xml);
    }

    @Test
    public void testWordDetail() throws Exception {
        String xml = xml(false, null, true, page(line(Role.HEADING, 0.914f, "A", "b")));
        assertTrue(xml.contains("<div class=\"ocr_page\" title=\"bbox 0 0 100 200\">" +
                "<div class=\"ocr_carea\">" +
                "<p class=\"ocr_par\" title=\"bbox 0 0 50 40\" lang=\"eng\" dir=\"rtl\">" +
                "<span class=\"ocr_header\" title=\"bbox 0 0 24 12.50; x_size 11\">" +
                "<span class=\"ocrx_word\" title=\"bbox 0 0 10 12.50; x_wconf 91\">A</span> " +
                "<span class=\"ocrx_word\" title=\"bbox 12 0 22 12.50; x_wconf 91\">b</span>" +
                "</span></p></div></div>"), xml);
    }

    @Test
    public void testWordsWithoutBoxOrConfidence() throws Exception {
        PositionedLine line = new PositionedLine(
                List.of(new PositionedWord("bare", null, Float.NaN, Float.NaN)), null, Role.BODY,
                Float.NaN);
        PositionedPage page = new PositionedPage(List.of(new PositionedBlock(
                List.of(new PositionedParagraph(List.of(line), null, null, false)), null)),
                Float.NaN, Float.NaN);
        assertTrue(xml(false, null, true, page).contains("<div class=\"ocr_page\">" +
                "<div class=\"ocr_carea\"><p class=\"ocr_par\"><span class=\"ocr_line\">" +
                "<span class=\"ocrx_word\">bare</span></span></p></div></div>"));
    }

    @Test
    public void testPages() throws Exception {
        PositionedPage one = page(line(Role.BODY, 1, "one"));
        PositionedPage empty = new PositionedPage(List.of(), 1, 1);
        PositionedPage two = page(line(Role.BODY, 1, "two"));
        String xml = xml(true, null, false, one, empty, two);
        assertTrue(xml.contains("<div class=\"page\"><p>one</p></div>" +
                "<div class=\"page\" /><div class=\"page\"><p>two</p></div>"), xml);

        xml = xml(false, "BREAK", false, one, two);
        assertTrue(xml.contains("<p>one</p>BREAK<p>two</p>"), xml);
    }

    @Test
    public void testTextIsTheSameWithOrWithoutDetail() throws Exception {
        PositionedPage page = page(line(Role.BODY, 1, "one", "two"), line(Role.BODY, 1, "three"));
        for (boolean detail : new boolean[]{false, true}) {
            ToTextContentHandler handler = new ToTextContentHandler();
            new PositionedTextEmitter(handler, false, null, detail).page(page);
            assertEquals("one two\nthree", handler.toString());
        }
    }
}
