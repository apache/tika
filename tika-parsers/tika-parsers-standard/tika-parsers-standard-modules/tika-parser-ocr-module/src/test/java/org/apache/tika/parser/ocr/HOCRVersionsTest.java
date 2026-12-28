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
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.InputStream;
import java.io.StringReader;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import org.apache.tika.layout.PositionedBlock;
import org.apache.tika.layout.PositionedLine;
import org.apache.tika.layout.PositionedLine.Role;
import org.apache.tika.layout.PositionedPage;
import org.apache.tika.layout.PositionedParagraph;
import org.apache.tika.layout.PositionedWord;

/**
 * hOCR as each tesseract version wrote it for the same images, with the text output of the
 * same run.
 */
public class HOCRVersionsTest {

    private static String fixture(String version, String name) throws Exception {
        String path = "/test-documents/hocr/tesseract-" + version + "/" + name;
        try (InputStream is = HOCRVersionsTest.class.getResourceAsStream(path)) {
            return new String(is.readAllBytes(), UTF_8);
        }
    }

    private static List<PositionedLine> lines(List<PositionedPage> pages) {
        List<PositionedLine> lines = new ArrayList<>();
        for (PositionedPage page : pages) {
            for (PositionedBlock block : page.blocks()) {
                for (PositionedParagraph paragraph : block.paragraphs()) {
                    lines.addAll(paragraph.lines());
                }
            }
        }
        return lines;
    }

    private static List<PositionedPage> assertSameWordsAsText(String version, String name)
            throws Exception {
        List<PositionedPage> pages = new ArrayList<>();
        String system = HOCRReader.read(new StringReader(fixture(version, name + ".hocr")),
                pages::add);
        assertEquals("tesseract " + version, system);
        List<String> words = new ArrayList<>();
        for (PositionedLine line : lines(pages)) {
            for (PositionedWord word : line.words()) {
                words.add(word.text());
                assertTrue(word.confidence() >= 0 && word.confidence() <= 1, word.toString());
                assertTrue(word.bbox().width() > 0 && word.bbox().height() > 0, word.toString());
            }
        }
        assertEquals(Arrays.asList(fixture(version, name + ".txt").trim().split("\\s+")), words);
        return pages;
    }

    @ParameterizedTest
    @ValueSource(strings = {"4.0.0", "4.1.1", "5.1.0", "5.3.0"})
    public void testImage(String version) throws Exception {
        List<PositionedPage> pages = assertSameWordsAsText(version, "testOCR");
        assertEquals(1, pages.size());
        assertEquals(136f, pages.get(0).width());
        assertEquals(66f, pages.get(0).height());
        assertEquals(2, lines(pages).size());
        assertEquals(18f, lines(pages).get(0).fontSize());
    }

    @ParameterizedTest
    @ValueSource(strings = {"4.0.0", "4.1.1", "5.1.0", "5.3.0"})
    public void testPages(String version) throws Exception {
        assertEquals(2, assertSameWordsAsText(version, "testTIFF_multipage").size());
    }

    // 4.0 ignores the option
    @ParameterizedTest
    @ValueSource(strings = {"4.0.0", "4.1.1", "5.1.0", "5.3.0"})
    public void testCharacterBoxes(String version) throws Exception {
        List<PositionedPage> pages = new ArrayList<>();
        HOCRReader.read(new StringReader(fixture(version, "testOCR_char_boxes.hocr")), pages::add);
        List<String> words = new ArrayList<>();
        lines(pages).forEach(l -> l.words().forEach(w -> words.add(w.text())));
        assertEquals(List.of("Apache", "Tika", "OCR", "Testing"), words);
    }

    // line classes other than ocr_line came with 4.1; the same page from 4.1.1, 5.1.0 and
    // 5.3.0 was checked when these were stored, and is not kept for its size
    @Test
    public void testDensePageWithoutLineClasses() throws Exception {
        List<PositionedPage> pages = assertSameWordsAsText("4.0.0", "testJournalParser_p1");
        assertTrue(lines(pages).stream().allMatch(l -> l.role() == Role.BODY));
    }
}
