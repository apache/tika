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

import java.util.ArrayList;
import java.util.List;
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
 * paragraph boundaries (double newlines). An oversized paragraph is split
 * at line breaks, then at whitespace, and only as a last resort at the
 * character limit.
 * <p>
 * Consecutive chunks can overlap by a configurable number of characters
 * to avoid losing context at boundaries. The overlap is added in front of
 * a chunk and counts towards maxChunkChars: no chunk is longer than that.
 * A section that fits maxChunkChars is kept whole with a shorter overlap;
 * a longer one is cut into pieces of at most maxChunkChars - overlapChars
 * of new text.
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
                splitOnParagraphs(chunks, text, secStart, secEnd);
            }
        }

        // Apply overlap
        if (overlapChars > 0 && chunks.size() > 1) {
            chunks = applyOverlap(text, chunks);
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
     * paragraph boundaries. Falls back to hard splits if needed.
     */
    private void splitOnParagraphs(List<Chunk> chunks, String fullText,
                                   int secStart, int secEnd) {
        String secText = fullText.substring(secStart, secEnd);
        String[] paragraphs = secText.split("\n\n");

        StringBuilder buffer = new StringBuilder();
        int bufferStart = secStart;
        int offset = secStart;

        for (String para : paragraphs) {
            // Account for the \n\n separator
            int paraLen = para.length();

            if (buffer.length() > 0
                    && buffer.length() + 2 + paraLen > roomFor(chunks)) {
                // Flush the buffer as a chunk
                addChunk(chunks, fullText, bufferStart,
                        bufferStart + buffer.length());
                buffer.setLength(0);
            }

            if (buffer.length() > 0) {
                buffer.append("\n\n");
            } else {
                // An empty paragraph (a leading or doubled blank line) leaves the
                // buffer empty, so the buffer starts wherever the next one does.
                bufferStart = offset;
            }
            buffer.append(para);

            // If a single paragraph exceeds max, hard-split it
            if (buffer.length() > roomFor(chunks)) {
                hardSplit(chunks, fullText, bufferStart,
                        bufferStart + buffer.length());
                buffer.setLength(0);
            }

            offset += paraLen + 2; // +2 for \n\n
        }

        if (buffer.length() > 0) {
            addChunk(chunks, fullText, bufferStart,
                    bufferStart + buffer.length());
        }
    }

    /**
     * Split text that has no paragraph break into pieces that each fit a
     * chunk. Each piece ends at the last line break that fits, so
     * table rows and list items stay whole; failing that at the last
     * whitespace, so words do; and only then at the character limit.
     */
    private void hardSplit(List<Chunk> chunks, String fullText,
                           int start, int end) {
        int pos = start;
        while (pos < end) {
            int room = roomFor(chunks);
            int chunkEnd = end - pos <= room
                    ? end : breakBefore(fullText, pos, pos + room);
            addChunk(chunks, fullText, pos, chunkEnd);
            pos = chunkEnd;
            // a cut after whitespace can leave more of it: none of it is the next piece's text
            while (pos < end && Character.isWhitespace(fullText.charAt(pos))) {
                pos++;
            }
        }
    }

    /**
     * The best place to cut {@code text} in {@code (from, limit]}: after the
     * last newline, else after the last whitespace, else at {@code limit},
     * stepping back one char rather than cut a surrogate pair in two.
     */
    private static int breakBefore(String text, int from, int limit) {
        int space = -1;
        for (int i = limit - 1; i > from; i--) {
            char c = text.charAt(i);
            if (c == '\n') {
                return i + 1;
            }
            if (space < 0 && Character.isWhitespace(c)) {
                space = i;
            }
        }
        if (space >= 0) {
            return space + 1;
        }
        if (limit - 1 > from && Character.isHighSurrogate(text.charAt(limit - 1))
                && Character.isLowSurrogate(text.charAt(limit))) {
            return limit - 1;
        }
        return limit;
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
    private List<Chunk> applyOverlap(String fullText, List<Chunk> original) {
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
                newStart = wordStart(fullText, newStart, prev.getEndOffset());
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
     * Where there is no whitespace to find one by, the start stays put, moving
     * one char on rather than open on the second half of a surrogate pair.
     */
    private static int wordStart(String text, int from, int limit) {
        int i = from;
        if (!Character.isWhitespace(text.charAt(i - 1))) {
            while (i < limit && !Character.isWhitespace(text.charAt(i))) {
                i++;
            }
        }
        while (i < limit && Character.isWhitespace(text.charAt(i))) {
            i++;
        }
        if (i < limit) {
            return i;
        }
        return Character.isLowSurrogate(text.charAt(from))
                && Character.isHighSurrogate(text.charAt(from - 1)) ? from + 1 : from;
    }
}
