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
}
