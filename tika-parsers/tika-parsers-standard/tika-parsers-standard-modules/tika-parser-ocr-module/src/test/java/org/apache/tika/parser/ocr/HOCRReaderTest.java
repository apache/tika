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
package org.apache.tika.parser.ocr;

import static java.nio.charset.StandardCharsets.UTF_8;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.InputStream;
import java.io.StringReader;
import java.util.ArrayList;
import java.util.List;
import java.util.stream.Collectors;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.xml.sax.SAXException;

import org.apache.tika.layout.BoundingBox;
import org.apache.tika.layout.PositionedBlock;
import org.apache.tika.layout.PositionedLine;
import org.apache.tika.layout.PositionedLine.Role;
import org.apache.tika.layout.PositionedPage;
import org.apache.tika.layout.PositionedParagraph;
import org.apache.tika.layout.PositionedWord;

public class HOCRReaderTest {

    static final String DIR = "/test-documents/hocr/tesseract-5.4.1/";

    static String fixture(String name) throws Exception {
        try (InputStream is = HOCRReaderTest.class.getResourceAsStream(DIR + name)) {
            return new String(is.readAllBytes(), UTF_8);
        }
    }

    private static List<PositionedPage> read(String hocr) throws Exception {
        List<PositionedPage> pages = new ArrayList<>();
        HOCRReader.read(new StringReader(hocr), pages::add);
        return pages;
    }

    private static List<PositionedLine> lines(PositionedPage page) {
        List<PositionedLine> lines = new ArrayList<>();
        for (PositionedBlock block : page.blocks()) {
            for (PositionedParagraph paragraph : block.paragraphs()) {
                lines.addAll(paragraph.lines());
            }
        }
        return lines;
    }

    private static String text(PositionedLine line) {
        return line.words().stream().map(PositionedWord::text).collect(Collectors.joining(" "));
    }

    private static String text(PositionedPage page) {
        return lines(page).stream().map(HOCRReaderTest::text).collect(Collectors.joining("\n"));
    }

    @Test
    public void testLevelsAndProperties() throws Exception {
        List<PositionedPage> pages = new ArrayList<>();
        String system = HOCRReader.read(new StringReader(fixture("testOCR.hocr")), pages::add);
        assertTrue(system.startsWith("tesseract 5.4.1"), system);
        assertEquals(1, pages.size());
        PositionedPage page = pages.get(0);
        assertEquals(136f, page.width());
        assertEquals(66f, page.height());
        assertEquals(1, page.blocks().size());
        PositionedParagraph paragraph = page.blocks().get(0).paragraphs().get(0);
        assertEquals("eng", paragraph.lang());
        assertFalse(paragraph.rightToLeft());
        assertEquals(new BoundingBox(10, 6, 117, 57), paragraph.bbox());
        assertEquals("Apache Tika\nOCR Testing", text(page));
        PositionedLine line = paragraph.lines().get(0);
        assertEquals(Role.BODY, line.role());
        assertEquals(18f, line.fontSize());
        PositionedWord word = line.words().get(0);
        assertEquals(new BoundingBox(10, 6, 76, 24), word.bbox());
        assertEquals(0.96f, word.confidence(), 0.001f);
        assertTrue(Float.isNaN(word.fontSize()));
    }

    // character boxes and candidate characters sit inside the word
    @ParameterizedTest
    @ValueSource(strings = {"testOCR_char_boxes.hocr", "testOCR_choices.hocr",
            "testOCR_font_info.hocr"})
    public void testOptionalDetailLeavesTheWords(String name) throws Exception {
        List<PositionedPage> pages = read(fixture(name));
        assertEquals(1, pages.size());
        assertEquals("Apache Tika\nOCR Testing", text(pages.get(0)));
        assertEquals(0.96f, lines(pages.get(0)).get(0).words().get(0).confidence(), 0.001f);
    }

    @Test
    public void testFontInfo() throws Exception {
        PositionedWord word =
                lines(read(fixture("testOCR_font_info.hocr")).get(0)).get(0).words().get(0);
        assertEquals(18f, word.fontSize());
    }

    @Test
    public void testPages() throws Exception {
        List<PositionedPage> pages = read(fixture("testTIFF_multipage.hocr"));
        assertEquals(2, pages.size());
        assertTrue(text(pages.get(0)).contains("Page 1"), text(pages.get(0)));
        assertTrue(text(pages.get(1)).contains("Page 2"), text(pages.get(1)));
    }

    @Test
    public void testLineRoles() throws Exception {
        List<PositionedLine> lines = lines(read(fixture("testJournalParser_p1.hocr")).get(0));
        List<PositionedLine> headings =
                lines.stream().filter(l -> l.role() == Role.HEADING).collect(Collectors.toList());
        assertEquals(6, headings.size());
        assertTrue(text(headings.get(0)).startsWith("Scalability of Controlling"),
                text(headings.get(0)));
        assertTrue(lines.size() > 80, "lines: " + lines.size());
    }

    @Test
    public void testQuoteStyleAndExtraClassTokens() throws Exception {
        String hocr = fixture("testOCR.hocr").replaceAll("class='([^']*)'", "class=\"$1\"")
                .replace("class=\"ocrx_word\"", "class=\"x ocrx_word y\"")
                .replace("class=\"ocr_page\"", "class=\"ocr_page first\"");
        assertEquals("Apache Tika\nOCR Testing", text(read(hocr).get(0)));
    }

    @Test
    public void testNoNamespace() throws Exception {
        String hocr = fixture("testOCR.hocr").replace(" xmlns=\"http://www.w3.org/1999/xhtml\"", "");
        assertEquals("Apache Tika\nOCR Testing", text(read(hocr).get(0)));
    }

    @Test
    public void testMissingLevelsAndUnknownProperties() throws Exception {
        String hocr = "<html><body>" +
                "<span class='ocrx_word' title='x_new 1 2; x_wconf 87.5; bbox 1 2 3 4'>hi</span>\n" +
                "<span class='ocrx_word' title='bbox 1 2'><strong>there</strong></span>" +
                "<span class='ocr_line'><span class='ocrx_word'> </span></span>" +
                "</body></html>";
        List<PositionedPage> pages = read(hocr);
        assertEquals(1, pages.size());
        assertTrue(Float.isNaN(pages.get(0).width()));
        List<PositionedLine> lines = lines(pages.get(0));
        assertEquals(1, lines.size());
        assertEquals("hi there", text(lines.get(0)));
        assertEquals(0.875f, lines.get(0).words().get(0).confidence(), 0.0001f);
        PositionedWord there = lines.get(0).words().get(1);
        assertNull(there.bbox());
        assertTrue(Float.isNaN(there.confidence()));
    }

    @Test
    public void testPageWithNoText() throws Exception {
        String hocr = "<html><body><div class='ocr_page' title='bbox 0 0 10 10'></div>" +
                "<div class='ocr_page'><div class='ocr_photo'></div></div></body></html>";
        List<PositionedPage> pages = read(hocr);
        assertEquals(2, pages.size());
        assertTrue(pages.get(0).blocks().isEmpty());
    }

    @Test
    public void testControlCharacterIsReplaced() throws Exception {
        String hocr = fixture("testOCR.hocr").replace("Apache", "Apa\u0001che");
        assertEquals("Apa�che Tika\nOCR Testing", text(read(hocr).get(0)));
    }

    @Test
    public void testTruncated() throws Exception {
        String hocr = fixture("testOCR.hocr");
        String cut = hocr.substring(0, hocr.indexOf("Tika"));
        assertThrows(SAXException.class, () -> read(cut));
        assertThrows(SAXException.class, () -> read(""));
    }
}
