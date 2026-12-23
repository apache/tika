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
package org.apache.tika.inference;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;

import org.apache.tika.exception.TikaConfigException;

public class MarkdownChunkerTest {

    @Test
    void testSimpleHeadingSplit() {
        String md = "# Heading 1\n\nParagraph one.\n\n# Heading 2\n\nParagraph two.";
        MarkdownChunker chunker = new MarkdownChunker(500, 0);
        List<Chunk> chunks = chunker.chunk(md);

        assertEquals(2, chunks.size());
        assertTrue(chunks.get(0).getText().startsWith("# Heading 1"));
        assertTrue(chunks.get(1).getText().startsWith("# Heading 2"));
    }

    @Test
    void testUnitMarkersSplit() {
        MarkdownChunker chunker = new MarkdownChunker(1000, 0);
        String slides = "<!-- slide 1 -->\n\n# Title\n\none\n\n<!-- slide 2 -->\n\ntwo\n\n"
                + "<!-- sheet 1 -->\n\nthree\n";
        List<Chunk> chunks = chunker.chunk(slides);
        assertEquals(3, chunks.size(), "a slide's marker alone is no chunk");
        assertEquals("# Title\n\none", chunks.get(0).getText());
        assertEquals("<!-- slide 2 -->\n\ntwo", chunks.get(1).getText());
        assertEquals("<!-- sheet 1 -->\n\nthree", chunks.get(2).getText());

        String pages = "<!-- page 1 -->\n\na paragraph that runs\n\n<!-- page 2 -->\n\non";
        assertEquals(2, chunker.chunk(pages).size());
        chunker.setSplitOnPages(false);
        assertEquals(1, chunker.chunk(pages).size(), "a paragraph may run on to the next page");
        assertEquals(3, chunker.chunk(slides).size(), "slides and sheets still split");
    }

    @Test
    void testOverlapStaysInsideAUnit() {
        MarkdownChunker chunker = new MarkdownChunker(40, 10);
        String text = "<!-- page 1 -->\n\none two three four\n\nfive six seven eight nine\n\n"
                + "<!-- page 2 -->\n\nten eleven";
        List<Chunk> chunks = chunker.chunk(text);
        Chunk last = chunks.get(chunks.size() - 1);
        assertEquals("<!-- page 2 -->\n\nten eleven", last.getText(), "no text of page 1");
        assertTrue(chunks.get(1).getStartOffset() < text.indexOf("five"),
                "overlap inside a page: " + chunks.get(1).getText());

        chunker.setSplitOnPages(false);
        chunks = chunker.chunk(text);
        last = chunks.get(chunks.size() - 1);
        assertTrue(last.getStartOffset() < text.indexOf("<!-- page 2"), "overlap across the page");
    }

    @Test
    void testUnitMarkers() {
        String text = "intro\n\n<!-- page 1 -->\n\none\n\n<!-- page 2 -->\n\n"
                + "<!-- page 3 -->\n\nthree\n\n<!-- page 4 -->\n";
        UnitMarkers markers = new UnitMarkers(text);
        assertEquals("intro\n\none\n\nthree", markers.strip(0, text.length()));
        assertEquals(List.of(1, 3), markers.units(0, text.length()),
                "not the empty page 2, nor page 4, which has no text here");
        int three = text.indexOf("three");
        assertEquals(List.of(3), markers.units(three, three + 5), "the page a span starts in");
        assertEquals("three", markers.strip(three, three + 5));
        assertEquals(List.of(), markers.units(0, 5), "before the first marker");
        assertEquals("a <!-- page 9 --> b", new UnitMarkers("a <!-- page 9 --> b").strip(0, 19),
                "only a marker on its own line");
    }

    @Test
    void testSpansMatchChunkOffsets() throws Exception {
        MarkdownChunker chunker = new MarkdownChunker();
        chunker.setMaxChunkChars(10);
        chunker.setOverlapChars(0);
        chunker.initialize();
        String text = "one two\n\nthree four\n\nfive";
        List<Chunk> chunks = chunker.chunk(text);
        List<int[]> spans = chunker.spans(text);
        assertEquals(chunks.size(), spans.size());
        for (int i = 0; i < chunks.size(); i++) {
            assertEquals(chunks.get(i).getStartOffset(), spans.get(i)[0]);
            assertEquals(chunks.get(i).getEndOffset(), spans.get(i)[1]);
            assertEquals(chunks.get(i).getText(), text.substring(spans.get(i)[0], spans.get(i)[1]));
        }
        chunker.setOverlapChars(10);
        assertThrows(TikaConfigException.class, chunker::initialize);
    }

    @Test
    void testOffsets() {
        String md = "# A\n\nText A.\n\n# B\n\nText B.";
        MarkdownChunker chunker = new MarkdownChunker(500, 0);
        List<Chunk> chunks = chunker.chunk(md);

        assertEquals(2, chunks.size());
        // Verify offsets point into the original string
        assertEquals(chunks.get(0).getText(),
                md.substring(chunks.get(0).getStartOffset(),
                        chunks.get(0).getEndOffset()));
        assertEquals(chunks.get(1).getText(),
                md.substring(chunks.get(1).getStartOffset(),
                        chunks.get(1).getEndOffset()));
    }

    @Test
    void testParagraphSplitWhenSectionTooLarge() {
        // Two paragraphs in one heading section, each ~30 chars
        String md = "# Big Section\n\n"
                + "Paragraph one is here now.\n\n"
                + "Paragraph two is here too.";

        // Max 50 chars forces a paragraph-level split
        MarkdownChunker chunker = new MarkdownChunker(50, 0);
        List<Chunk> chunks = chunker.chunk(md);

        assertTrue(chunks.size() >= 2,
                "Should split at paragraph boundary, got " + chunks.size());
    }

    @Test
    void testHardSplitOnLongParagraph() {
        String longPara = "A".repeat(200);
        MarkdownChunker chunker = new MarkdownChunker(50, 0);
        List<Chunk> chunks = chunker.chunk(longPara);

        assertTrue(chunks.size() >= 4,
                "200 chars / 50 max = at least 4 chunks");
        for (Chunk c : chunks) {
            assertTrue(c.getText().length() <= 50);
        }
    }

    @Test
    void testOverlap() {
        String md = "# A\n\nAAAAAAAAAA\n\n# B\n\nBBBBBBBBBB";
        MarkdownChunker chunker = new MarkdownChunker(500, 5);
        List<Chunk> chunks = chunker.chunk(md);

        assertEquals(2, chunks.size());
        // Second chunk should start earlier than the heading boundary
        // due to overlap pulling back into the first chunk's text
        assertTrue(chunks.get(1).getStartOffset() < md.indexOf("# B"));
    }

    @Test
    void testOffsetsAfterLeadingBlankLine() {
        // content that starts with a blank line, as PDF text often does
        String md = "\n\n" + "a".repeat(8) + "\n\n" + "b".repeat(8);
        MarkdownChunker chunker = new MarkdownChunker(10, 0);
        List<Chunk> chunks = chunker.chunk(md);

        assertEquals(2, chunks.size());
        assertEquals("a".repeat(8), chunks.get(0).getText());
        assertEquals(2, chunks.get(0).getStartOffset());
        assertEquals(10, chunks.get(0).getEndOffset());
        assertEquals("b".repeat(8), chunks.get(1).getText());
        assertEquals(12, chunks.get(1).getStartOffset());
    }

    @Test
    void testOffsetsAfterBlankLineFollowingHardSplit() {
        String md = "A".repeat(25) + "\n\n\n\n" + "bbbb";
        MarkdownChunker chunker = new MarkdownChunker(10, 0);
        List<Chunk> chunks = chunker.chunk(md);

        Chunk last = chunks.get(chunks.size() - 1);
        assertEquals("bbbb", last.getText());
        assertEquals(md.indexOf("bbbb"), last.getStartOffset());
        for (Chunk c : chunks) {
            assertEquals(c.getText(), md.substring(c.getStartOffset(), c.getEndOffset()));
        }
    }

    @Test
    void testFirstChunkShorterThanOverlapIsNotRepeated() {
        String body = "## Intro\n\n" + "word ".repeat(30).trim();
        String md = "# T\n\n" + body;
        MarkdownChunker chunker = new MarkdownChunker(500, 50);
        List<Chunk> chunks = chunker.chunk(md);

        // "# T" is shorter than the overlap, so the next chunk carries it whole
        assertEquals(1, chunks.size());
        assertEquals(md, chunks.get(0).getText());
        assertEquals(0, chunks.get(0).getStartOffset());
    }

    @Test
    void testFirstChunkLongerThanOverlapIsKept() {
        String md = "# " + "T".repeat(60) + "\n\n## Intro\n\n" + "word ".repeat(30).trim();
        MarkdownChunker chunker = new MarkdownChunker(500, 50);
        List<Chunk> chunks = chunker.chunk(md);

        assertEquals(2, chunks.size());
        assertEquals(0, chunks.get(0).getStartOffset());
        assertTrue(chunks.get(1).getStartOffset() > 0);
    }

    @Test
    void testOversizedParagraphSplitsOnLineBreaks() {
        // a table: one paragraph of twelve 31-char rows
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < 12; i++) {
            sb.append("| row ").append(i < 10 ? "0" : "").append(i).append(" | ")
                    .append("x".repeat(18)).append(" |\n");
        }
        String md = sb.toString();
        MarkdownChunker chunker = new MarkdownChunker(100, 0);
        List<Chunk> chunks = chunker.chunk(md);

        assertEquals(4, chunks.size());
        StringBuilder joined = new StringBuilder();
        for (Chunk c : chunks) {
            assertTrue(c.getText().length() <= 100);
            assertTrue(c.getText().startsWith("| row "), c.getText());
            assertTrue(c.getText().endsWith(" |"), c.getText());
            assertEquals(c.getText(), md.substring(c.getStartOffset(), c.getEndOffset()));
            joined.append(c.getText()).append('\n');
        }
        assertEquals(md, joined.toString());
    }

    @Test
    void testOversizedLineSplitsOnWhitespace() {
        String md = "alpha ".repeat(40).trim();
        MarkdownChunker chunker = new MarkdownChunker(50, 0);
        List<Chunk> chunks = chunker.chunk(md);

        assertTrue(chunks.size() >= 5);
        for (Chunk c : chunks) {
            assertTrue(c.getText().length() <= 50);
            for (String word : c.getText().split(" ")) {
                assertEquals("alpha", word);
            }
            assertEquals(c.getText(), md.substring(c.getStartOffset(), c.getEndOffset()));
        }
    }

    @Test
    void testCharacterSplitKeepsSurrogatePairsWhole() {
        String emoji = "😀";
        String md = "ab" + emoji.repeat(6);
        MarkdownChunker chunker = new MarkdownChunker(5, 0);
        List<Chunk> chunks = chunker.chunk(md);

        StringBuilder joined = new StringBuilder();
        for (Chunk c : chunks) {
            String text = c.getText();
            assertTrue(text.length() <= 5);
            assertFalse(Character.isLowSurrogate(text.charAt(0)), "opens on half a pair");
            assertFalse(Character.isHighSurrogate(text.charAt(text.length() - 1)),
                    "ends on half a pair");
            joined.append(text);
        }
        assertEquals(md, joined.toString());
    }

    @Test
    void testOverlapStartsOnAWord() {
        String md = "one two three four five\n\nsix seven eight nine ten";
        // 7 chars back from the end of "five" lands inside "four"
        MarkdownChunker chunker = new MarkdownChunker(32, 7);
        List<Chunk> chunks = chunker.chunk(md);

        assertEquals(2, chunks.size());
        assertEquals(md.indexOf("five"), chunks.get(1).getStartOffset());
        assertEquals("five\n\nsix seven eight nine ten", chunks.get(1).getText());
    }

    @Test
    void testOverlapKeepsSurrogatePairsWhole() {
        String md = "😀".repeat(4) + "\n\n" + "b".repeat(8);
        // 3 chars back from the end of the emoji lands on a low surrogate
        MarkdownChunker chunker = new MarkdownChunker(13, 3);
        List<Chunk> chunks = chunker.chunk(md);

        assertEquals(2, chunks.size());
        assertEquals(6, chunks.get(1).getStartOffset());
        assertFalse(Character.isLowSurrogate(chunks.get(1).getText().charAt(0)));
    }

    @Test
    void testOverlapCountsTowardsMax() {
        // 149-char paragraphs: with the overlap in front, one would be 191 chars
        String para = "word ".repeat(30).trim();
        String md = (para + "\n\n").repeat(8).trim();
        MarkdownChunker chunker = new MarkdownChunker(160, 40);
        List<Chunk> chunks = chunker.chunk(md);

        assertTrue(chunks.size() > 1);
        for (int i = 0; i < chunks.size(); i++) {
            Chunk c = chunks.get(i);
            assertTrue(c.getText().length() <= 160, "chunk " + i + " is " + c.getText().length());
            assertEquals(c.getText(), md.substring(c.getStartOffset(), c.getEndOffset()));
            if (i > 0) {
                assertTrue(c.getStartOffset() < chunks.get(i - 1).getEndOffset(),
                        "chunk " + i + " overlaps the one before");
            }
        }
    }

    @Test
    void testSectionThatFitsMaxIsKeptWholeWithShorterOverlap() {
        String first = "# One\n\n" + "word ".repeat(30).trim();
        String second = "# Two\n\n" + "word ".repeat(36).trim();
        String md = first + "\n\n" + second;
        // the second section is 186 chars: over 200 - 40, within 200
        MarkdownChunker chunker = new MarkdownChunker(200, 40);
        List<Chunk> chunks = chunker.chunk(md);

        assertEquals(2, chunks.size());
        assertEquals(first, chunks.get(0).getText());
        assertTrue(chunks.get(1).getText().endsWith(second));
        assertTrue(chunks.get(1).getText().length() <= 200);
        assertTrue(chunks.get(1).getStartOffset() < chunks.get(0).getEndOffset());
    }

    @Test
    void testTextThatFitsMaxIsOneChunkWhateverTheOverlap() {
        String md = "word ".repeat(38).trim();
        MarkdownChunker chunker = new MarkdownChunker(200, 40);
        List<Chunk> chunks = chunker.chunk(md);

        assertEquals(1, chunks.size());
        assertEquals(md, chunks.get(0).getText());
    }

    @Test
    void testTrimmedWhitespaceDoesNotTakeAChunkPastMax() {
        // the padding after the a's is trimmed from the first chunk; an overlap
        // measured back from there would make the second chunk 21 chars
        String md = "a".repeat(8) + " ".repeat(6) + "\n" + "b".repeat(10);
        MarkdownChunker chunker = new MarkdownChunker(14, 4);
        List<Chunk> chunks = chunker.chunk(md);

        assertEquals(2, chunks.size());
        assertEquals("a".repeat(8), chunks.get(0).getText());
        assertEquals("b".repeat(10), chunks.get(1).getText());
        assertEquals(15, chunks.get(1).getStartOffset());
    }

    @Test
    void testSentenceEndIsPreferredToLineBreak() {
        // hard-wrapped prose: the line break falls mid-sentence
        String md = "Alpha beta gamma. Delta epsilon\nzeta eta theta iota kappa.";
        MarkdownChunker chunker = new MarkdownChunker(40, 0);
        List<Chunk> chunks = chunker.chunk(md);

        assertEquals(2, chunks.size());
        assertEquals("Alpha beta gamma.", chunks.get(0).getText());
        assertEquals("Delta epsilon\nzeta eta theta iota kappa.", chunks.get(1).getText());
    }

    @Test
    void testTableRowsStayWholeDespiteSentenceEnds() {
        String md = ("| Acme Inc. Ltd | " + "x".repeat(10) + " |\n").repeat(8);
        MarkdownChunker chunker = new MarkdownChunker(100, 0);
        List<Chunk> chunks = chunker.chunk(md);

        assertEquals(3, chunks.size());
        for (Chunk c : chunks) {
            assertTrue(c.getText().startsWith("| Acme Inc. Ltd | "), c.getText());
            assertTrue(c.getText().endsWith(" |"), c.getText());
        }
    }

    @Test
    void testCutKeepsALetterWithItsAccent() {
        // e + combining acute, ten times, with nowhere better to cut
        String md = "e\u0301".repeat(10);
        MarkdownChunker chunker = new MarkdownChunker(5, 0);
        List<Chunk> chunks = chunker.chunk(md);

        StringBuilder joined = new StringBuilder();
        for (Chunk c : chunks) {
            assertEquals(4, c.getText().length());
            assertEquals('e', c.getText().charAt(0));
            joined.append(c.getText());
        }
        assertEquals(md, joined.toString());
    }

    @Test
    void testCharacterWiderThanAChunkIsStillCut() {
        // one letter under twenty accents: keeping it whole would pass the max
        String md = "e" + "\u0301".repeat(20);
        MarkdownChunker chunker = new MarkdownChunker(5, 0);
        List<Chunk> chunks = chunker.chunk(md);

        StringBuilder joined = new StringBuilder();
        for (Chunk c : chunks) {
            assertTrue(c.getText().length() <= 5);
            joined.append(c.getText());
        }
        assertEquals(md, joined.toString());
    }

    @Test
    void testSizeInWords() throws Exception {
        String md = "word ".repeat(100).trim();
        MarkdownChunker chunker = byWords(20, 5);
        List<Chunk> chunks = chunker.chunk(md);

        assertEquals(7, chunks.size());
        for (int i = 0; i < chunks.size(); i++) {
            Chunk c = chunks.get(i);
            String[] words = c.getText().split(" ");
            assertTrue(words.length <= 20, "chunk " + i + " has " + words.length + " words");
            for (String word : words) {
                assertEquals("word", word);
            }
            assertEquals(c.getText(), md.substring(c.getStartOffset(), c.getEndOffset()));
            if (i > 0) {
                // five words of "word " are 25 chars
                assertEquals(chunks.get(i - 1).getEndOffset() + 1 - 25, c.getStartOffset());
            }
        }
    }

    @Test
    void testTextThatFitsMaxWordsIsOneChunk() throws Exception {
        String md = "word ".repeat(20).trim();
        assertEquals(1, byWords(20, 5).chunk(md).size());
    }

    @Test
    void testSectionThatFitsMaxWordsIsKeptWholeWithShorterOverlap() throws Exception {
        String first = "# One\n\n" + "word ".repeat(10).trim();
        String second = "# Two\n\n" + "word ".repeat(18).trim();
        // the second section is 19 words: over 20 - 5, within 20
        List<Chunk> chunks = byWords(20, 5).chunk(first + "\n\n" + second);

        assertEquals(2, chunks.size());
        assertEquals("word\n\n" + second, chunks.get(1).getText());
    }

    @Test
    void testMaxChunkCharsIsACeilingOnWordSizedChunks() throws Exception {
        // thirty 50-char words: twenty of them would be 1019 chars
        String longWord = "x".repeat(50);
        String md = (longWord + " ").repeat(30).trim();
        MarkdownChunker chunker = new MarkdownChunker();
        chunker.setMaxChunkWords(20);
        chunker.setOverlapWords(2);
        chunker.setMaxChunkChars(300);
        chunker.initialize();
        List<Chunk> chunks = chunker.chunk(md);

        assertTrue(chunks.size() > 1);
        for (Chunk c : chunks) {
            assertTrue(c.getText().length() <= 300, "chunk is " + c.getText().length());
            for (String word : c.getText().split(" ")) {
                assertEquals(longWord, word);
            }
        }
    }

    @Test
    void testUnspacedScriptsAreCountedByTheLetter() throws Exception {
        // Chinese: two of every three letters start a word, so 20 letters are 13 words and 16 are 11
        String first = "我".repeat(20) + "。";
        String second = "们".repeat(16) + "。";
        MarkdownChunker chunker = byWords(20, 0);
        List<Chunk> chunks = chunker.chunk(first + second);

        // 24 words do not fit 20; the cut goes to the end of the first sentence
        assertEquals(2, chunks.size());
        assertEquals(first, chunks.get(0).getText());
        assertEquals(second, chunks.get(1).getText());

        // Thai: three letters to a word; a vowel sign above its consonant is not a letter
        String thaiSyllable = "กิ";
        assertEquals(1, chunker.chunk(thaiSyllable.repeat(60)).size(), "20 words");
        List<Chunk> thai = chunker.chunk(thaiSyllable.repeat(63));
        assertEquals(2, thai.size(), "21 words");
        assertEquals(thaiSyllable.repeat(60), thai.get(0).getText());
        assertEquals(thaiSyllable.repeat(3), thai.get(1).getText());

        // Japanese: two kana to a word; the long-vowel mark is not a letter
        String kana = "コー";
        assertEquals(1, chunker.chunk(kana.repeat(40)).size(), "20 words");
        assertEquals(2, chunker.chunk(kana.repeat(42)).size(), "21 words");
    }

    @Test
    void testWordSettingsAndTheirDefaults() throws Exception {
        MarkdownChunker chunker = new MarkdownChunker();
        chunker.initialize();
        assertEquals(500, chunker.getMaxChunkWords());
        assertEquals(62, chunker.getOverlapWords(), "an eighth of maxChunkWords");
        assertEquals(6000, chunker.getMaxChunkChars(), "12 characters a word");
        assertEquals(1, chunker.chunk("word ".repeat(500).trim()).size());
        assertEquals(2, chunker.chunk("word ".repeat(501).trim()).size());

        new ObjectMapper().readerForUpdating(chunker).readValue("{\"maxChunkWords\": 120}");
        chunker.initialize();
        assertEquals(120, chunker.getMaxChunkWords());
        assertEquals(15, chunker.getOverlapWords(), "an eighth of maxChunkWords");
        assertEquals(1440, chunker.getMaxChunkChars(), "12 characters a word");

        chunker.setMaxChunkChars(4000);
        chunker.setOverlapWords(40);
        chunker.initialize();
        assertEquals(4000, chunker.getMaxChunkChars());
        assertEquals(40, chunker.getOverlapWords());

        chunker.setOverlapWords(120);
        assertThrows(TikaConfigException.class, chunker::initialize);
    }

    @Test
    void testCharSettingsAloneSizeByCharacters() throws Exception {
        // a configuration written before maxChunkWords existed
        MarkdownChunker chunker = configured("{\"maxChunkChars\": 100, \"overlapChars\": 0}");
        assertEquals(0, chunker.getMaxChunkWords());
        assertEquals(0, chunker.getOverlapWords());
        assertEquals(100, chunker.getMaxChunkChars());

        List<Chunk> chunks = chunker.chunk("word ".repeat(100).trim());
        assertEquals(5, chunks.size());
        for (Chunk c : chunks) {
            assertTrue(c.getText().length() <= 100);
        }

        MarkdownChunker onlyMax = configured("{\"maxChunkChars\": 2000}");
        assertEquals(0, onlyMax.getMaxChunkWords());
        assertEquals(200, onlyMax.getOverlapChars());

        MarkdownChunker both = configured("{\"maxChunkWords\": 100, \"maxChunkChars\": 2000}");
        assertEquals(100, both.getMaxChunkWords(), "maxChunkChars is then a ceiling");
    }

    @Test
    void testSettingsOfTheOtherSizingAreRejected() {
        assertThrows(TikaConfigException.class,
                () -> configured("{\"maxChunkWords\": 300, \"overlapChars\": 100}"));
        assertThrows(TikaConfigException.class,
                () -> configured("{\"maxChunkChars\": 2000, \"overlapWords\": 50}"));
        assertThrows(TikaConfigException.class,
                () -> configured("{\"maxChunkWords\": 0, \"overlapWords\": 50}"));
        for (String setting : new String[]{"maxChunkWords", "overlapWords", "maxChunkChars",
                "overlapChars"}) {
            assertThrows(TikaConfigException.class,
                    () -> configured("{\"" + setting + "\": -1}"), setting);
        }
    }

    private static MarkdownChunker byWords(int maxChunkWords, int overlapWords) throws Exception {
        MarkdownChunker chunker = new MarkdownChunker();
        chunker.setMaxChunkWords(maxChunkWords);
        chunker.setOverlapWords(overlapWords);
        chunker.initialize();
        return chunker;
    }

    private static MarkdownChunker configured(String json) throws Exception {
        MarkdownChunker chunker = new MarkdownChunker();
        new ObjectMapper().readerForUpdating(chunker).readValue(json);
        chunker.initialize();
        return chunker;
    }

    @Test
    void testEmptyInput() {
        MarkdownChunker chunker = new MarkdownChunker(500, 0);
        assertEquals(0, chunker.chunk("").size());
        assertEquals(0, chunker.chunk(null).size());
    }

    @Test
    void testNoHeadings() {
        String md = "Just a plain paragraph with no headings at all.";
        MarkdownChunker chunker = new MarkdownChunker(500, 0);
        List<Chunk> chunks = chunker.chunk(md);
        assertEquals(1, chunks.size());
        assertEquals(md, chunks.get(0).getText());
    }

    @Test
    void testMultipleLevelHeadings() {
        String md = "# H1\n\nText.\n\n## H2\n\nMore text.\n\n### H3\n\nDeep text.";
        MarkdownChunker chunker = new MarkdownChunker(500, 0);
        List<Chunk> chunks = chunker.chunk(md);
        assertEquals(3, chunks.size());
    }

    @Test
    void testInvalidConfig() {
        assertThrows(IllegalArgumentException.class,
                () -> new MarkdownChunker(0, 0));
        assertThrows(IllegalArgumentException.class,
                () -> new MarkdownChunker(100, -1));
        assertThrows(IllegalArgumentException.class,
                () -> new MarkdownChunker(100, 100));
    }

    @Test
    void testSingleSmallChunk() {
        String md = "# Title\n\nShort.";
        MarkdownChunker chunker = new MarkdownChunker(500, 0);
        List<Chunk> chunks = chunker.chunk(md);
        assertEquals(1, chunks.size());
        assertEquals(0, chunks.get(0).getStartOffset());
    }

    @Test
    public void testFencedCodeIsNotSplitAtItsHeadingsOrBlankLines() {
        String code = "```\ncode line one\n\n# not a heading\n\nmore code\n```";
        String listCode = "- item\n\n  ~~~~\n  # also code\n\n  x\n  ~~~~";
        String text = "intro para\n\n" + code + "\n\nafter para\n\n" + listCode
                + "\n\n# Real\n\nbody";
        List<Chunk> chunks = new MarkdownChunker(60, 0).chunk(text);
        long wholeFences = chunks.stream().filter(c -> c.getText().equals(code)
                || c.getText().endsWith("~~~~") && c.getText().contains("# also code")).count();
        assertEquals(2, wholeFences, chunks.toString());
        for (Chunk c : chunks) {
            assertFalse(c.getText().startsWith("# not a heading"), c.getText());
            assertFalse(c.getText().stripLeading().startsWith("# also code"), c.getText());
            assertEquals(c.getText(), text.substring(c.getStartOffset(), c.getEndOffset()));
        }
        assertEquals(1, chunks.stream().filter(c -> c.getText().startsWith("# Real")).count());
    }

    @Test
    public void testUnclosedFenceRunsToTheEnd() {
        assertEquals(List.of(5, 25), java.util.Arrays.stream(
                MarkdownStructure.fencedCode("text\n```java\n# x\n\n# y\nend")).boxed().toList());
        // a backtick in the info string: not a fence
        assertEquals(0, MarkdownStructure.fencedCode("```a`b\n# x").length);
    }

    @Test
    public void testOversizedFencedCodeIsClosedAndReopened() {
        StringBuilder code = new StringBuilder("```java\n");
        for (int i = 0; i < 20; i++) {
            code.append("line ").append(i).append(" <b>\n");
        }
        code.append("```");
        String text = "intro\n\n" + code + "\n\nafter";
        int codeChunks = 0;
        for (Chunk c : new MarkdownChunker(80, 0).chunk(text)) {
            String source = text.substring(c.getStartOffset(), c.getEndOffset());
            if (!c.getText().contains("<b>")) {
                assertEquals(source, c.getText());
                continue;
            }
            codeChunks++;
            assertTrue(c.getText().startsWith("```java\n"), c.getText());
            assertTrue(c.getText().endsWith("\n```"), c.getText());
            assertTrue(c.getText().contains(source), c.getText());
            assertTrue(c.getText().length() <= 80, c.getText());
        }
        assertTrue(codeChunks > 2, "chunks of code: " + codeChunks);
    }

    @Test
    public void testFenceInBlockQuoteIsReopenedInIt() {
        StringBuilder code = new StringBuilder("> ~~~\n");
        for (int i = 0; i < 12; i++) {
            code.append("> line ").append(i).append(" <b>\n");
        }
        code.append("> ~~~");
        for (Chunk c : new MarkdownChunker(60, 0).chunk(code.toString())) {
            assertTrue(c.getText().startsWith("> ~~~\n"), c.getText());
            assertTrue(c.getText().endsWith("\n> ~~~"), c.getText());
        }
    }

    @Test
    public void testReopenedFenceIsLongerThanTheCodeItHolds() {
        String text = "````\n" + "aaa bbb ccc\n".repeat(4) + "```\n" + "ddd eee fff\n".repeat(4)
                + "````";
        List<Chunk> chunks = new MarkdownChunker(60, 0).chunk(text);
        assertTrue(chunks.size() > 1, chunks.toString());
        for (Chunk c : chunks) {
            String[] lines = c.getText().split("\n");
            String open = lines[0];
            String close = lines[lines.length - 1];
            assertTrue(open.matches("`{3,}"), c.getText());
            assertTrue(close.matches("`{3,}") && close.length() >= open.length(), c.getText());
            for (int i = 1; i < lines.length - 1; i++) {
                assertFalse(lines[i].matches("`+") && lines[i].length() >= open.length(),
                        c.getText());
            }
        }
    }

    @Test
    public void testOversizedCodeSpanIsClosedAndReopened() {
        String text = "before ``" + "word <b> ".repeat(30).strip() + "`` after";
        List<Chunk> chunks = new MarkdownChunker(60, 0).chunk(text);
        assertTrue(chunks.size() > 3, chunks.toString());
        for (Chunk c : chunks) {
            assertEquals(1, c.getText().split("``", -1).length % 2, c.getText());
            if (c.getText().contains("<b>")) {
                assertTrue(c.getText().startsWith("``") && c.getText().endsWith("``"),
                        c.getText());
            }
        }
    }

    @Test
    public void testOversizedMathSpanKeepsItsDollarSigns() {
        String text = "before $`" + "x + y ".repeat(30).strip() + "`$ after";
        List<Chunk> chunks = new MarkdownChunker(60, 0).chunk(text);
        assertTrue(chunks.size() > 3, chunks.toString());
        for (Chunk c : chunks) {
            if (c.getText().contains("x + y")) {
                assertTrue(c.getText().startsWith("$`"), c.getText());
                assertEquals(2, c.getText().split("`\\$", -1).length, c.getText());
            }
        }
    }

    @Test
    public void testOverlapThatStartsInCodeReopensIt() {
        StringBuilder code = new StringBuilder("```\n");
        for (int i = 0; i < 12; i++) {
            code.append("line ").append(i).append(" <b>\n");
        }
        code.append("```");
        String text = code + "\n\n" + "plain words here. ".repeat(6).strip();
        for (Chunk c : new MarkdownChunker(100, 30).chunk(text)) {
            if (c.getText().contains("<b>")) {
                assertTrue(c.getText().startsWith("```\n"), c.getText());
                assertEquals(3, c.getText().split("(?m)^```", -1).length, c.getText());
            }
        }
    }

    @Test
    public void testNoChunkIsAMarkerAlone() {
        // the marker cannot share a chunk with what follows it
        String code = "<!-- page 4 -->\n\n```\n" + "line of code <b>\n".repeat(6) + "```";
        String prose = "<!-- page 4 -->\n\n" + "plain words here. ".repeat(12).strip();
        for (String text : List.of(code, prose)) {
            for (int overlap : new int[]{0, 20}) {
                List<Chunk> chunks = new MarkdownChunker(60, overlap).chunk(text);
                assertTrue(chunks.size() > 1, "chunks: " + chunks.size());
                for (Chunk c : chunks) {
                    assertFalse(c.getText().strip().equals("<!-- page 4 -->"), c.getText());
                }
            }
        }
    }

    @Test
    public void testPiecesCarryTheChunkText() {
        String text = "```\n" + "line of code <b>\n".repeat(10) + "```";
        MarkdownChunker chunker = new MarkdownChunker(60, 0);
        List<Chunk> chunks = chunker.chunk(text);
        List<org.apache.tika.parser.inference.TextChunker.Piece> pieces = chunker.pieces(text);
        assertEquals(chunks.size(), pieces.size());
        for (int i = 0; i < chunks.size(); i++) {
            assertEquals(chunks.get(i).getText(), pieces.get(i).text());
            assertEquals(chunks.get(i).getStartOffset(), pieces.get(i).start());
            assertEquals(chunks.get(i).getEndOffset(), pieces.get(i).end());
            assertTrue(pieces.get(i).text().startsWith("```\n"), pieces.get(i).text());
        }
    }
}
