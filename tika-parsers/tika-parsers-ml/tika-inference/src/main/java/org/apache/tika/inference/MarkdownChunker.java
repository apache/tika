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

import org.apache.tika.annotation.TikaComponent;
import org.apache.tika.config.Initializable;
import org.apache.tika.exception.TikaConfigException;
import org.apache.tika.parser.inference.TextChunker;

/**
 * Splits markdown text into chunks that respect structural boundaries.
 * <p>
 * The chunker first splits on markdown heading boundaries ({@code # ...})
 * and where a page, a slide or a sheet starts ({@code <!-- page 3 -->}),
 * and no chunk overlaps the unit before it. With {@code splitOnPages} off a
 * page does not split, so a paragraph may run on to the next page.
 * If a section exceeds the maximum chunk size, it is further split on
 * paragraph boundaries (double newlines). Inside a fenced code block a
 * {@code # } line is not a heading and a blank line is not a paragraph
 * boundary. An oversized paragraph is cut,
 * in order of preference, at the end of a table row, at the end of a
 * sentence, at a line break, at whitespace, and as a last resort between
 * two characters, so a letter keeps its accents.
 * <p>
 * Every chunk is markdown that stands on its own. A fenced code block or a
 * code span too large for one chunk is cut, each piece is closed where it
 * is cut, and the next piece opens it again. Such a chunk's text has a
 * fence or backticks that the document does not have at that place: its
 * offsets give the span of the document it was cut from. The added markup
 * counts towards the chunk's size, which it can still take a few characters
 * past the maximum.
 * <p>
 * Size is counted in words: {@code maxChunkWords}, 500 unless set.
 * {@code maxChunkChars} is then a ceiling that no chunk passes however few
 * words it holds, 12 characters a word unless set. Scripts written without
 * spaces between words (Han, kana, Thai, Lao, Khmer, Myanmar) are counted
 * by the letter, at the script's usual letters to a word, with no
 * dictionary: an estimate of the words, not a segmentation.
 * <p>
 * Size is counted in characters alone where {@code maxChunkWords} is 0, or
 * is not set while {@code maxChunkChars} or {@code overlapChars} is, as in
 * a configuration written before 4.4.0: {@code maxChunkChars}, 1500 unless
 * set, and {@code overlapChars}, 200 unless set.
 * <p>
 * Consecutive chunks overlap, to avoid losing context at boundaries. The
 * overlap is added in front of a chunk and counts towards its size: no chunk
 * is larger than the maximum. A section that fits the maximum is kept whole
 * with a shorter overlap; a longer one is cut into pieces of at most the
 * maximum less the overlap of new text.
 * <p>
 * Sentence and character boundaries come from the JVM's
 * {@link BreakIterator}, whose rules follow the Unicode version of the
 * running Java release: another Java version can cut the same oversized
 * paragraph at a slightly different place.
 */
@TikaComponent(name = "markdown-chunker", spi = false)
public class MarkdownChunker implements TextChunker, Initializable {

    private static final int DEFAULT_MAX_CHUNK_CHARS = 1500;
    private static final int DEFAULT_OVERLAP_CHARS = 200;

    // null: not set
    private Integer maxChunkWords;
    private Integer overlapWords;
    private Integer maxChunkChars;
    private Integer overlapChars;
    private boolean splitOnPages = true;

    /** The binding form: {@code {"markdown-chunker": {"maxChunkWords": .., "overlapWords": ..}}}. */
    public MarkdownChunker() {
    }

    /** Sizes chunks in characters alone. */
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
        if (maxChunkWords != null && maxChunkWords < 0) {
            throw new IllegalArgumentException("maxChunkWords must be >= 0");
        }
        if (maxChunkChars != null && maxChunkChars <= 0) {
            throw new IllegalArgumentException("maxChunkChars must be > 0");
        }
        if (overlapWords != null && overlapWords < 0) {
            throw new IllegalArgumentException("overlapWords must be >= 0");
        }
        if (overlapChars != null && overlapChars < 0) {
            throw new IllegalArgumentException("overlapChars must be >= 0");
        }
        if (byWords()) {
            if (overlapChars != null && overlapChars > 0) {
                throw new IllegalArgumentException(
                        "overlapChars does not apply to chunks sized by maxChunkWords: "
                                + "set overlapWords");
            }
            if (getOverlapWords() >= getMaxChunkWords()) {
                throw new IllegalArgumentException(
                        "overlapWords must be < maxChunkWords");
            }
        } else {
            if (overlapWords != null && overlapWords > 0) {
                throw new IllegalArgumentException(
                        "overlapWords applies only with maxChunkWords");
            }
            if (charOverlap() >= getMaxChunkChars()) {
                throw new IllegalArgumentException(
                        "overlapChars must be < maxChunkChars");
            }
        }
    }

    /**
     * The most words a chunk holds, 500 unless set; 0 sizes chunks in
     * characters alone. A configuration that sets maxChunkChars or
     * overlapChars and not this is sized in characters, as before 4.4.0.
     */
    public int getMaxChunkWords() {
        if (maxChunkWords != null) {
            return maxChunkWords;
        }
        return maxChunkChars == null && overlapChars == null ? TextCutter.DEFAULT_MAX_CHUNK_WORDS : 0;
    }

    public void setMaxChunkWords(int maxChunkWords) {
        this.maxChunkWords = maxChunkWords;
    }

    /** How many words of the previous chunk a chunk repeats: an eighth of maxChunkWords unless set. */
    public int getOverlapWords() {
        if (!byWords()) {
            return 0;
        }
        return overlapWords != null ? overlapWords : getMaxChunkWords() / TextCutter.DEFAULT_OVERLAP_DIVISOR;
    }

    public void setOverlapWords(int overlapWords) {
        this.overlapWords = overlapWords;
    }

    /**
     * The most characters a chunk holds. Sizing by words this is a ceiling,
     * 12 characters a word unless set; sizing by characters it is the chunk
     * size, 1500 unless set.
     */
    public int getMaxChunkChars() {
        if (maxChunkChars != null) {
            return maxChunkChars;
        }
        return byWords()
                ? (int) Math.min(Integer.MAX_VALUE, (long) getMaxChunkWords() * TextCutter.CEILING_CHARS_PER_WORD)
                : DEFAULT_MAX_CHUNK_CHARS;
    }

    public void setMaxChunkChars(int maxChunkChars) {
        this.maxChunkChars = maxChunkChars;
    }

    /**
     * @deprecated since 4.4.0: set maxChunkWords and overlapWords. The
     * overlap in characters applies only to chunks sized in characters.
     */
    @Deprecated
    public int getOverlapChars() {
        return charOverlap();
    }

    /**
     * @deprecated since 4.4.0: set maxChunkWords and overlapWords. The
     * overlap in characters applies only to chunks sized in characters.
     */
    @Deprecated
    public void setOverlapChars(int overlapChars) {
        this.overlapChars = overlapChars;
    }

    private int charOverlap() {
        if (byWords()) {
            return 0;
        }
        return overlapChars != null ? overlapChars : DEFAULT_OVERLAP_CHARS;
    }

    private boolean byWords() {
        return getMaxChunkWords() > 0;
    }

    /**
     * Whether a chunk ends where a page does ({@code <!-- page 3 -->}), as it
     * always does where a slide or a sheet ends. True unless set. Off, a chunk
     * may hold text of several pages, and names each of them.
     */
    public boolean isSplitOnPages() {
        return splitOnPages;
    }

    public void setSplitOnPages(boolean splitOnPages) {
        this.splitOnPages = splitOnPages;
    }

    @Override
    public List<Piece> pieces(String text) {
        List<Piece> pieces = new ArrayList<>();
        for (Chunk chunk : chunk(text)) {
            pieces.add(new Piece(chunk.getStartOffset(), chunk.getEndOffset(), chunk.getText()));
        }
        return pieces;
    }

    /**
     * The chunks' ranges alone. The text of a range is not always the chunk's text: see
     * {@link #pieces}.
     */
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
        TextCutter.Sizes sizes = new TextCutter.Sizes(getMaxChunkWords(),
                byWords() ? getOverlapWords() : 0, getMaxChunkChars(), charOverlap());
        return new TextCutter(sizes, new MarkdownStructure(text, splitOnPages)).chunk(text);
    }
}
