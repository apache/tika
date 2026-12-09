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

import java.text.BreakIterator;
import java.text.StringCharacterIterator;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import org.apache.tika.annotation.TikaComponent;
import org.apache.tika.config.Initializable;
import org.apache.tika.exception.TikaConfigException;
import org.apache.tika.parser.inference.TextChunker;

/**
 * Splits markdown text into chunks that respect structural boundaries.
 * <p>
 * The chunker first splits on markdown heading boundaries ({@code # ...}).
 * If a section exceeds the maximum chunk size, it is further split on
 * paragraph boundaries (double newlines). An oversized paragraph is cut,
 * in order of preference, at the end of a table row, at the end of a
 * sentence, at a line break, at whitespace, and as a last resort between
 * two characters, so a letter keeps its accents.
 * <p>
 * Consecutive chunks can overlap by a configurable number of characters
 * to avoid losing context at boundaries. The overlap is added in front of
 * a chunk and counts towards maxChunkChars: no chunk is longer than that.
 * A section that fits maxChunkChars is kept whole with a shorter overlap;
 * a longer one is cut into pieces of at most maxChunkChars - overlapChars
 * of new text.
 * <p>
 * Sentence and character boundaries come from the JVM's
 * {@link BreakIterator}, whose rules follow the Unicode version of the
 * running Java release: another Java version can cut the same oversized
 * paragraph at a slightly different place.
 */
@TikaComponent(name = "markdown-chunker", spi = false)
public class MarkdownChunker implements TextChunker, Initializable {

    /**
     * Matches a markdown heading at the start of a line (e.g. {@code ## Foo}).
     * The pattern matches 1-6 {@code #} characters followed by a space.
     */
    private static final Pattern HEADING_PATTERN = Pattern.compile("(?m)^#{1,6} ");

    private int maxChunkChars = 1500;
    private int overlapChars = 200;

    /** The binding form: {@code {"markdown-chunker": {"maxChunkChars": .., "overlapChars": ..}}}. */
    public MarkdownChunker() {
    }

    public MarkdownChunker(int maxChunkChars, int overlapChars) {
        this.maxChunkChars = maxChunkChars;
        this.overlapChars = overlapChars;
        validate();
    }

    @Override
    public void initialize() throws TikaConfigException {
        try {
            validate();
        } catch (IllegalArgumentException e) {
            throw new TikaConfigException("markdown-chunker: " + e.getMessage(), e);
        }
    }

    private void validate() {
        if (maxChunkChars <= 0) {
            throw new IllegalArgumentException("maxChunkChars must be > 0");
        }
        if (overlapChars < 0) {
            throw new IllegalArgumentException("overlapChars must be >= 0");
        }
        if (overlapChars >= maxChunkChars) {
            throw new IllegalArgumentException(
                    "overlapChars must be < maxChunkChars");
        }
    }

    public int getMaxChunkChars() {
        return maxChunkChars;
    }

    public void setMaxChunkChars(int maxChunkChars) {
        this.maxChunkChars = maxChunkChars;
    }

    public int getOverlapChars() {
        return overlapChars;
    }

    public void setOverlapChars(int overlapChars) {
        this.overlapChars = overlapChars;
    }

    @Override
    public List<int[]> spans(String text) {
        List<int[]> spans = new ArrayList<>();
        for (Chunk chunk : chunk(text)) {
            spans.add(new int[]{chunk.getStartOffset(), chunk.getEndOffset()});
        }
        return spans;
    }

    /**
     * Chunk the given markdown text.
     *
     * @param text the full markdown content
     * @return ordered list of chunks with offsets relative to {@code text}
     */
    public List<Chunk> chunk(String text) {
        if (text == null || text.isEmpty()) {
            return List.of();
        }

        Boundaries boundaries = new Boundaries(text);

        // Split into sections at heading boundaries
        List<int[]> sections = splitAtHeadings(text);
        List<Chunk> chunks = new ArrayList<>();

        for (int[] section : sections) {
            int secStart = section[0];
            int secEnd = section[1];
            String secText = text.substring(secStart, secEnd);

            // a section that fits whole stays whole: its overlap gives way instead
            if (secText.length() <= maxChunkChars) {
                addChunk(chunks, text, secStart, secEnd);
            } else {
                // Further split on paragraph boundaries
                splitOnParagraphs(chunks, boundaries, secStart, secEnd);
            }
        }

        // Apply overlap
        if (overlapChars > 0 && chunks.size() > 1) {
            chunks = applyOverlap(boundaries, chunks);
        }

        return chunks;
    }

    /**
     * How long the next chunk's own text may be. A document's first chunk
     * gets no overlap and may fill maxChunkChars; each later one leaves
     * room for the overlap that {@link #applyOverlap} puts in front of it.
     */
    private int roomFor(List<Chunk> chunks) {
        return chunks.isEmpty() ? maxChunkChars : maxChunkChars - overlapChars;
    }

    /**
     * Find section boundaries by splitting at markdown headings.
     * Returns a list of [start, end) offset pairs.
     */
    private List<int[]> splitAtHeadings(String text) {
        List<int[]> sections = new ArrayList<>();
        Matcher matcher = HEADING_PATTERN.matcher(text);

        int prevStart = 0;
        while (matcher.find()) {
            int headingStart = matcher.start();
            if (headingStart > prevStart) {
                sections.add(new int[]{prevStart, headingStart});
            }
            prevStart = headingStart;
        }
        if (prevStart < text.length()) {
            sections.add(new int[]{prevStart, text.length()});
        }
        return sections;
    }

    /**
     * Split a section that is too long for one chunk on double-newline
     * paragraph boundaries, gathering as many paragraphs into each chunk as
     * fit. Falls back to hard splits if needed.
     */
    private void splitOnParagraphs(List<Chunk> chunks, Boundaries boundaries,
                                   int secStart, int secEnd) {
        String fullText = boundaries.text;
        // the paragraphs gathered for the next chunk; -1 while there are none
        int gatheredStart = -1;
        int gatheredEnd = -1;

        int paraStart = secStart;
        while (paraStart < secEnd) {
            int separator = blankLine(fullText, paraStart, secEnd);
            int paraEnd = separator < 0 ? secEnd : separator;

            // a leading or doubled blank line makes an empty paragraph: nothing to gather
            if (paraEnd > paraStart) {
                if (gatheredStart >= 0 && paraEnd - gatheredStart > roomFor(chunks)) {
                    addChunk(chunks, fullText, gatheredStart, gatheredEnd);
                    gatheredStart = -1;
                }
                if (gatheredStart < 0) {
                    gatheredStart = paraStart;
                }
                gatheredEnd = paraEnd;

                // If a single paragraph exceeds max, hard-split it
                if (gatheredEnd - gatheredStart > roomFor(chunks)) {
                    hardSplit(chunks, boundaries, gatheredStart, gatheredEnd);
                    gatheredStart = -1;
                }
            }
            paraStart = paraEnd + 2; // +2 for \n\n
        }

        if (gatheredStart >= 0) {
            addChunk(chunks, fullText, gatheredStart, gatheredEnd);
        }
    }

    /** Where the first {@code \n\n} in {@code [from, end)} starts, or -1. */
    private static int blankLine(String text, int from, int end) {
        for (int i = from; i < end - 1; i++) {
            if (text.charAt(i) == '\n' && text.charAt(i + 1) == '\n') {
                return i;
            }
        }
        return -1;
    }

    /**
     * Split text that has no paragraph break into pieces that each fit a
     * chunk, cutting each at the best place {@link #breakBefore} finds.
     */
    private void hardSplit(List<Chunk> chunks, Boundaries boundaries,
                           int start, int end) {
        String fullText = boundaries.text;
        int[] sentenceEnds = boundaries.sentenceEnds(start, end);
        int pos = start;
        while (pos < end) {
            int room = roomFor(chunks);
            int chunkEnd = end - pos <= room
                    ? end : breakBefore(boundaries, sentenceEnds, pos, pos + room);
            addChunk(chunks, fullText, pos, chunkEnd);
            pos = chunkEnd;
            // a cut after whitespace can leave more of it: none of it is the next piece's text
            while (pos < end && Character.isWhitespace(fullText.charAt(pos))) {
                pos++;
            }
        }
    }

    /**
     * The best place to cut the text in {@code (from, limit]}. A table is
     * cut after its last whole row. Anything else is cut after the last
     * sentence, else after the last line, else after the last whitespace,
     * else between two characters.
     */
    private static int breakBefore(Boundaries boundaries, int[] sentenceEnds,
                                   int from, int limit) {
        String text = boundaries.text;
        int newline = -1;
        int space = -1;
        for (int i = limit - 1; i > from; i--) {
            char c = text.charAt(i);
            if (c == '\n') {
                newline = i;
                break;
            }
            if (space < 0 && Character.isWhitespace(c)) {
                space = i;
            }
        }
        if (newline >= 0 && isTableRow(text, newline + 1, limit)) {
            return newline + 1;
        }
        int sentence = lastAtOrBefore(sentenceEnds, limit);
        if (sentence > from) {
            return sentence;
        }
        if (newline >= 0) {
            return newline + 1;
        }
        if (space >= 0) {
            return space + 1;
        }
        return boundaries.characterBreakBefore(from, limit);
    }

    /** Whether the line starting at {@code lineStart} opens, before {@code limit}, as a markdown table row. */
    private static boolean isTableRow(String text, int lineStart, int limit) {
        int i = lineStart;
        while (i < limit && (text.charAt(i) == ' ' || text.charAt(i) == '\t')) {
            i++;
        }
        return i < limit && text.charAt(i) == '|';
    }

    /** The largest of the sorted {@code values} that is {@code <= limit}, or -1. */
    private static int lastAtOrBefore(int[] values, int limit) {
        int i = Arrays.binarySearch(values, limit);
        if (i < 0) {
            i = -i - 2;
        }
        return i >= 0 ? values[i] : -1;
    }

    private void addChunk(List<Chunk> chunks, String fullText,
                          int start, int end) {
        // Trim trailing whitespace but keep the offsets honest
        String text = fullText.substring(start, end);
        String trimmed = text.stripTrailing();
        if (!trimmed.isEmpty()) {
            chunks.add(new Chunk(trimmed, start, start + trimmed.length()));
        }
    }

    /**
     * Rebuild chunks with overlap: each chunk (except the first) is
     * extended backwards by overlapChars into the previous chunk's text.
     * A first chunk that the second then covers whole is dropped. The
     * overlap opens on a word and never takes a chunk past maxChunkChars,
     * so it may be shorter than overlapChars.
     */
    private List<Chunk> applyOverlap(Boundaries boundaries, List<Chunk> original) {
        String fullText = boundaries.text;
        List<Chunk> result = new ArrayList<>(original.size());
        result.add(original.get(0));

        for (int i = 1; i < original.size(); i++) {
            Chunk prev = original.get(i - 1);
            Chunk cur = original.get(i);
            int newStart = Math.max(
                    prev.getEndOffset() - overlapChars,
                    prev.getStartOffset());
            // Whitespace trimmed between the two chunks counts too: keep to the max.
            newStart = Math.max(newStart, cur.getEndOffset() - maxChunkChars);
            // A first chunk no longer than the overlap would be repeated whole
            // by this one: drop it rather than emit the same text twice.
            if (result.get(result.size() - 1).getStartOffset() >= newStart) {
                result.remove(result.size() - 1);
            }
            if (newStart > prev.getStartOffset() && newStart < prev.getEndOffset()) {
                newStart = wordStart(boundaries, newStart, prev.getEndOffset());
            }
            if (newStart >= prev.getEndOffset()) {
                // no room for any of the previous chunk's text
                newStart = cur.getStartOffset();
            }
            String overlapped = fullText.substring(newStart, cur.getEndOffset());
            result.add(new Chunk(overlapped.stripTrailing(), newStart,
                    newStart + overlapped.stripTrailing().length()));
        }
        return result;
    }

    /**
     * Moves an overlap start forward to the next word in {@code [from, limit)}.
     * Where no whitespace marks one, it moves no further than it must to
     * keep a character whole.
     */
    private static int wordStart(Boundaries boundaries, int from, int limit) {
        String text = boundaries.text;
        int i = from;
        if (!Character.isWhitespace(text.charAt(i - 1))) {
            while (i < limit && !Character.isWhitespace(text.charAt(i))) {
                i++;
            }
        }
        while (i < limit && Character.isWhitespace(text.charAt(i))) {
            i++;
        }
        return i < limit ? i : boundaries.characterBreakFrom(from);
    }

    /**
     * One document's text and the JVM's sentence and character boundaries
     * in it, looked up only when a paragraph is too long for one chunk.
     * Not shared between threads.
     */
    private static final class Boundaries {

        final String text;
        private BreakIterator characters;

        Boundaries(String text) {
            this.text = text;
        }

        /**
         * Every sentence boundary in {@code (start, end]}, in order, found in
         * one forward pass: looking backwards from each cut is quadratic on a
         * long text with no sentence ends.
         */
        int[] sentenceEnds(int start, int end) {
            BreakIterator sentences = BreakIterator.getSentenceInstance(Locale.ROOT);
            sentences.setText(new StringCharacterIterator(text, start, end, start));
            int[] ends = new int[16];
            int count = 0;
            for (int b = sentences.next(); b != BreakIterator.DONE; b = sentences.next()) {
                if (count == ends.length) {
                    ends = Arrays.copyOf(ends, count * 2);
                }
                ends[count++] = b;
            }
            return Arrays.copyOf(ends, count);
        }

        private BreakIterator characters() {
            if (characters == null) {
                characters = BreakIterator.getCharacterInstance(Locale.ROOT);
                characters.setText(text);
            }
            return characters;
        }

        /**
         * The last place in {@code (from, limit]} that is between two
         * characters. A character too wide for that range is cut at
         * {@code limit}, though never inside a surrogate pair.
         */
        int characterBreakBefore(int from, int limit) {
            BreakIterator it = characters();
            int cut = it.isBoundary(limit) ? limit : it.preceding(limit);
            if (cut != BreakIterator.DONE && cut > from) {
                return cut;
            }
            return limit - 1 > from && Character.isHighSurrogate(text.charAt(limit - 1))
                    && Character.isLowSurrogate(text.charAt(limit)) ? limit - 1 : limit;
        }

        /** The first place at or after {@code pos} that is between two characters. */
        int characterBreakFrom(int pos) {
            BreakIterator it = characters();
            if (it.isBoundary(pos)) {
                return pos;
            }
            int next = it.following(pos);
            return next == BreakIterator.DONE ? pos : next;
        }
    }
}
