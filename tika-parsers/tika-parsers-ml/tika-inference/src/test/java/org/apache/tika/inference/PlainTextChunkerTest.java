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
import org.apache.tika.parser.inference.TextChunker;

public class PlainTextChunkerTest {

    private static PlainTextChunker chunker(int maxChunkWords, int overlapWords) throws Exception {
        PlainTextChunker chunker = new PlainTextChunker();
        chunker.setMaxChunkWords(maxChunkWords);
        chunker.setOverlapWords(overlapWords);
        chunker.initialize();
        return chunker;
    }

    private static String words(int count, String word) {
        return (word + " ").repeat(count).trim();
    }

    /** What the Markdown chunker cuts at or keeps whole is only text here. */
    @Test
    void testNothingIsReadAsMarkdown() throws Exception {
        String text = "# not a heading\nalpha\n# nor this\nbeta\n<!-- page 2 -->\ngamma";
        assertEquals(1, chunker(500, 0).pieces(text).size());
        MarkdownChunker markdown = new MarkdownChunker();
        markdown.setMaxChunkWords(500);
        markdown.setOverlapWords(0);
        assertEquals(3, markdown.pieces(text).size(), "the same text as Markdown: two headings and a page");
    }

    @Test
    void testAMarkerAloneIsAChunk() throws Exception {
        List<TextChunker.Piece> pieces = chunker(3, 0).pieces("one two three\n\n<!-- page 2 -->\n\nfour five six");
        assertEquals(List.of("one two three", "<!-- page 2 -->", "four five six"),
                pieces.stream().map(TextChunker.Piece::text).toList());
        assertFalse(new PlainTextChunker().readsUnitMarkers());
    }

    /** A blank line in what looks like a code block is a paragraph break, and no fence is added. */
    @Test
    void testChunkTextIsTheRangesText() throws Exception {
        String text = "```\n" + words(40, "code") + "\n\n" + words(40, "more") + "\n```\n\n"
                + "| a | b |\n" + ("| " + words(10, "cell") + " |\n").repeat(12) + "`span " + words(60, "x") + "`";
        List<TextChunker.Piece> pieces = chunker(50, 0).pieces(text);
        assertTrue(pieces.size() > 3, String.valueOf(pieces.size()));
        for (TextChunker.Piece piece : pieces) {
            assertEquals(text.substring(piece.start(), piece.end()), piece.text());
        }
        assertEquals("```\n" + words(40, "code"), pieces.get(0).text());
    }

    @Test
    void testSizesAndOverlap() throws Exception {
        String paragraph = words(30, "word") + ".";
        String text = (paragraph + "\n\n").repeat(40).trim();
        List<TextChunker.Piece> pieces = chunker(100, 10).pieces(text);
        assertTrue(pieces.size() >= 12, String.valueOf(pieces.size()));
        for (int i = 0; i < pieces.size(); i++) {
            assertTrue(pieces.get(i).text().split("\\s+").length <= 100, "chunk " + i);
            if (i > 0) {
                assertTrue(pieces.get(i).start() < pieces.get(i - 1).end(), "chunk " + i + " overlaps the last");
            }
        }
        // a paragraph too long for a chunk is cut after a sentence
        String sentences = ("The " + words(29, "word") + ". ").repeat(10).trim();
        List<TextChunker.Piece> cut = chunker(70, 0).pieces(sentences);
        assertTrue(cut.size() > 1);
        assertTrue(cut.get(0).text().endsWith("."), cut.get(0).text());
    }

    @Test
    void testDefaultsAndValidation() throws Exception {
        PlainTextChunker defaults = new PlainTextChunker();
        defaults.initialize();
        assertEquals(500, defaults.getMaxChunkWords());
        assertEquals(62, defaults.getOverlapWords());
        PlainTextChunker bad = new PlainTextChunker();
        bad.setMaxChunkWords(10);
        bad.setOverlapWords(10);
        TikaConfigException e = assertThrows(TikaConfigException.class, bad::initialize);
        assertTrue(e.getMessage().startsWith("plain-text-chunker"), e.getMessage());
        PlainTextChunker byChars = new PlainTextChunker();
        byChars.setMaxChunkWords(0);
        assertThrows(TikaConfigException.class, byChars::initialize);
    }
}
