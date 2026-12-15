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

    private static String xml(boolean markPages, String separator, PositionedPage... pages) throws Exception {
        ToXMLContentHandler handler = new ToXMLContentHandler();
        handler.startDocument();
        // the namespace is declared on a wrapper, and stays in scope
        handler.startPrefixMapping("", XHTMLContentHandler.XHTML);
        handler.startElement(XHTMLContentHandler.XHTML, "body", "body", new AttributesImpl());
        PositionedTextEmitter emitter =
                new PositionedTextEmitter(handler, markPages, separator);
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
        PositionedTextEmitter emitter = new PositionedTextEmitter(xhtml, false, "");
        emitter.page(page(line(Role.HEADING, 1, "A", "title"),
                line(Role.BODY, 1, "one", "two"), line(Role.BODY, 1, "three"),
                line(Role.CAPTION, 1, "Fig", "1")));
        emitter.page(page(line(Role.BODY, 1, "four")));
        xhtml.endDocument();
        assertEquals("A title\n\none two\nthree\n\nFig 1\nfour", text.toString().trim());
    }

    @Test
    public void testRunsOfOneRoleAreOneElement() throws Exception {
        String xml = xml(false, null, page(
                line(Role.HEADING, 1, "A", "title"), line(Role.HEADING, 1, "continued"),
                line(Role.BODY, 1, "one", "two"), line(Role.BODY, 1, "three"),
                line(Role.CAPTION, 1, "Fig", "1"), line(Role.PULLOUT, 1, "aside"),
                line(Role.BODY, 1, "four")));
        assertTrue(xml.contains("<p class=\"heading\">A title\ncontinued</p>\n<p>one two\nthree</p>\n" +
                "<p class=\"caption\">Fig 1</p>\n<p class=\"pullout\">aside</p>\n<p>four</p>"), xml);
        assertTrue(!xml.contains("title=") && !xml.contains("span"), xml);
    }

    @Test
    public void testPages() throws Exception {
        PositionedPage one = page(line(Role.BODY, 1, "one"));
        PositionedPage empty = new PositionedPage(List.of(), 1, 1);
        PositionedPage two = page(line(Role.BODY, 1, "two"));
        String xml = xml(true, null, one, empty, two);
        assertTrue(xml.contains("<div class=\"page\"><p>one</p></div>" +
                "<div class=\"page\" /><div class=\"page\"><p>two</p></div>"), xml);

        xml = xml(false, "BREAK", one, two);
        assertTrue(xml.contains("<p>one</p>BREAK<p>two</p>"), xml);
    }
}
