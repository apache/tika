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
import java.util.EnumMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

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
 * paragraph boundaries (double newlines). An oversized paragraph is cut,
 * in order of preference, at the end of a table row, at the end of a
 * sentence, at a line break, at whitespace, and as a last resort between
 * two characters, so a letter keeps its accents.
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


    private static final String HEADING = "#{1,6} ";
    private static final String SLIDE_OR_SHEET = "<!-- (?:slide|sheet) \\d{1,9} -->[ \\t]*$";
    private static final String ANY_UNIT = UnitMarkers.UNIT + "[ \\t]*$";

    /** A chunk holds text of one slide or sheet only, and of one page unless splitOnPages is off. */
    private static final Pattern UNIT_START = Pattern.compile("(?m)^" + ANY_UNIT);
    private static final Pattern UNIT_START_NO_PAGES = Pattern.compile("(?m)^" + SLIDE_OR_SHEET);
    private static final Pattern SECTION_START =
            Pattern.compile("(?m)^(?:" + HEADING + "|" + ANY_UNIT + ")");
    private static final Pattern SECTION_START_NO_PAGES =
            Pattern.compile("(?m)^(?:" + HEADING + "|" + SLIDE_OR_SHEET + ")");

    private static final Pattern MARKERS_ONLY =
            Pattern.compile("\\s*(?:" + UnitMarkers.UNIT + "\\s*)+");

    private static final int DEFAULT_MAX_CHUNK_WORDS = 500;
    private static final int DEFAULT_MAX_CHUNK_CHARS = 1500;
    private static final int DEFAULT_OVERLAP_CHARS = 200;
    /** The character ceiling a word buys when maxChunkChars is not set. */
    private static final int CEILING_CHARS_PER_WORD = 12;
    /** The share of maxChunkWords that overlaps when overlapWords is not set: an eighth. */
    private static final int DEFAULT_OVERLAP_DIVISOR = 8;

    /**
     * Scripts written without spaces between words, and how many sixths of a
     * word one of their letters counts as: a word is about 1.5 Han letters,
     * 2 kana, 3 Thai. Set against ICU's dictionary word count on the Chinese,
     * Japanese and Thai texts of tika-langdetect-test-commons; Lao, Khmer and
     * Myanmar are taken to be like Thai.
     */
    private static final Map<Character.UnicodeScript, Integer> UNSPACED_SCRIPTS =
            new EnumMap<>(Character.UnicodeScript.class);
    private static final int WHOLE_WORD = 6;

    static {
        UNSPACED_SCRIPTS.put(Character.UnicodeScript.HAN, 4);
        UNSPACED_SCRIPTS.put(Character.UnicodeScript.HIRAGANA, 3);
        UNSPACED_SCRIPTS.put(Character.UnicodeScript.KATAKANA, 3);
        UNSPACED_SCRIPTS.put(Character.UnicodeScript.THAI, 2);
        UNSPACED_SCRIPTS.put(Character.UnicodeScript.LAO, 2);
        UNSPACED_SCRIPTS.put(Character.UnicodeScript.KHMER, 2);
        UNSPACED_SCRIPTS.put(Character.UnicodeScript.MYANMAR, 2);
    }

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
        return maxChunkChars == null && overlapChars == null ? DEFAULT_MAX_CHUNK_WORDS : 0;
    }

    public void setMaxChunkWords(int maxChunkWords) {
        this.maxChunkWords = maxChunkWords;
    }

    /** How many words of the previous chunk a chunk repeats: an eighth of maxChunkWords unless set. */
    public int getOverlapWords() {
        if (!byWords()) {
            return 0;
        }
        return overlapWords != null ? overlapWords : getMaxChunkWords() / DEFAULT_OVERLAP_DIVISOR;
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
                ? (int) Math.min(Integer.MAX_VALUE, (long) getMaxChunkWords() * CEILING_CHARS_PER_WORD)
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

        Boundaries boundaries = new Boundaries(text, byWords());

        // Split into sections at heading boundaries
        List<int[]> sections = splitAtHeadings(text);
        List<Chunk> chunks = new ArrayList<>();

        for (int[] section : sections) {
            int secStart = section[0];
            int secEnd = section[1];
            if (MARKERS_ONLY.matcher(text).region(secStart, secEnd).matches()) {
                continue;
            }

            // a section that fits whole stays whole: its overlap gives way instead
            if (fits(boundaries, secStart, secEnd, getMaxChunkChars(), getMaxChunkWords())) {
                addChunk(chunks, text, secStart, secEnd);
            } else {
                // Further split on paragraph boundaries
                splitOnParagraphs(chunks, boundaries, secStart, secEnd);
            }
        }

        // Apply overlap
        boolean overlaps = byWords() ? getOverlapWords() > 0 : charOverlap() > 0;
        if (overlaps && chunks.size() > 1) {
            chunks = applyOverlap(boundaries, chunks);
        }

        return chunks;
    }

    /**
     * How many characters the next chunk's own text may hold. Sizing by
     * characters, a document's first chunk gets no overlap and may fill
     * maxChunkChars, and each later one leaves room for the overlap that
     * {@link #applyOverlap} puts in front of it. Sizing by words,
     * maxChunkChars is a ceiling and the overlap gives way to it.
     */
    private int charRoom(List<Chunk> chunks) {
        int max = getMaxChunkChars();
        return byWords() || chunks.isEmpty() ? max : max - charOverlap();
    }

    /** How many words the next chunk's own text may hold: as {@link #charRoom}, in words. */
    private int wordRoom(List<Chunk> chunks) {
        return chunks.isEmpty() ? getMaxChunkWords() : getMaxChunkWords() - getOverlapWords();
    }

    /** Whether {@code [start, end)} is within both sizes; the words count only when sizing by them. */
    private boolean fits(Boundaries boundaries, int start, int end, int chars, int words) {
        return end - start <= chars && (!byWords() || boundaries.words(start, end) <= words);
    }

    /** Whether {@code [start, end)} can be the next chunk's own text. */
    private boolean fitsNext(Boundaries boundaries, List<Chunk> chunks, int start, int end) {
        return fits(boundaries, start, end, charRoom(chunks), wordRoom(chunks));
    }

    /**
     * Find section boundaries by splitting at markdown headings.
     * Returns a list of [start, end) offset pairs.
     */
    private List<int[]> splitAtHeadings(String text) {
        List<int[]> sections = new ArrayList<>();
        Matcher matcher = (splitOnPages ? SECTION_START : SECTION_START_NO_PAGES).matcher(text);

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
                if (gatheredStart >= 0
                        && !fitsNext(boundaries, chunks, gatheredStart, paraEnd)) {
                    addChunk(chunks, fullText, gatheredStart, gatheredEnd);
                    gatheredStart = -1;
                }
                if (gatheredStart < 0) {
                    gatheredStart = paraStart;
                }
                gatheredEnd = paraEnd;

                // If a single paragraph exceeds max, hard-split it
                if (!fitsNext(boundaries, chunks, gatheredStart, gatheredEnd)) {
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
            // the furthest this piece could reach
            int limit = (int) Math.min(end, (long) pos + charRoom(chunks));
            if (byWords()) {
                limit = Math.min(limit, boundaries.endOfWords(pos, wordRoom(chunks)));
            }
            int chunkEnd = limit >= end
                    ? end : breakBefore(boundaries, sentenceEnds, pos, limit);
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
     * extended backwards into the previous chunk's text, by overlapWords or
     * overlapChars. A first chunk that the second then covers whole is
     * dropped. The overlap opens on a word and never takes a chunk past its
     * maximum size, so it may be shorter than asked for.
     */
    private List<Chunk> applyOverlap(Boundaries boundaries, List<Chunk> original) {
        String fullText = boundaries.text;
        List<Chunk> result = new ArrayList<>(original.size());
        result.add(original.get(0));
        Matcher unitStart = (splitOnPages ? UNIT_START : UNIT_START_NO_PAGES).matcher(fullText);

        for (int i = 1; i < original.size(); i++) {
            Chunk prev = original.get(i - 1);
            Chunk cur = original.get(i);
            // no text of the unit before: the chunk is this page's, slide's or sheet's alone
            unitStart.region(prev.getEndOffset(), cur.getEndOffset());
            if (unitStart.find() && unitStart.start() <= cur.getStartOffset()) {
                result.add(cur);
                continue;
            }
            int overlapStart = byWords()
                    ? boundaries.startOfWordsBefore(prev.getEndOffset(), getOverlapWords())
                    : prev.getEndOffset() - charOverlap();
            int newStart = Math.max(overlapStart, prev.getStartOffset());
            // Whitespace trimmed between the two chunks counts too: keep to the max.
            newStart = Math.max(newStart, cur.getEndOffset() - getMaxChunkChars());
            if (byWords()) {
                newStart = Math.max(newStart,
                        boundaries.startOfWordsBefore(cur.getEndOffset(), getMaxChunkWords()));
            }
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
     * Sizing by characters, where no whitespace marks one, it moves no
     * further than it must to keep a character whole.
     */
    private static int wordStart(Boundaries boundaries, int from, int limit) {
        if (boundaries.wordStarts != null) {
            // no whole word left to repeat: the caller then repeats nothing
            return Math.min(boundaries.wordStartFrom(from), limit);
        }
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
     * One document's text with what cutting it needs: where its words
     * start, when chunks are sized in words, and the JVM's sentence and
     * character boundaries, which are looked up only when a paragraph is
     * too long for one chunk. Not shared between threads.
     */
    private static final class Boundaries {

        final String text;
        /** Where each word starts, in order; null unless chunks are sized in words. */
        final int[] wordStarts;
        private BreakIterator characters;

        Boundaries(String text, boolean countWords) {
            this.text = text;
            if (countWords) {
                wordStarts = new int[scanWords(text, null)];
                scanWords(text, wordStarts);
            } else {
                wordStarts = null;
            }
        }

        /**
         * Counts the word starts in {@code text}, writing them to
         * {@code starts} unless it is null. A word starts at a letter or
         * digit that does not follow one. A run of a script written without
         * spaces starts a word, and another each time its letters add up to
         * one. Marks (accents, vowel signs) and modifier letters (the kana
         * long-vowel mark) belong to the word they follow.
         */
        private static int scanWords(String text, int[] starts) {
            int count = 0;
            boolean inWord = false;
            // sixths of a word gathered in a run of an unspaced script
            int gathered = WHOLE_WORD;
            int i = 0;
            while (i < text.length()) {
                int cp = text.codePointAt(i);
                int type = Character.getType(cp);
                boolean follower = type == Character.NON_SPACING_MARK
                        || type == Character.COMBINING_SPACING_MARK
                        || type == Character.ENCLOSING_MARK
                        || type == Character.MODIFIER_LETTER;
                if (!follower) {
                    boolean startsWord = false;
                    Integer sixths = Character.isLetterOrDigit(cp)
                            ? UNSPACED_SCRIPTS.get(Character.UnicodeScript.of(cp)) : null;
                    if (sixths != null) {
                        if (gathered >= WHOLE_WORD) {
                            startsWord = true;
                            gathered -= WHOLE_WORD;
                        }
                        gathered += sixths;
                        inWord = false;
                    } else {
                        gathered = WHOLE_WORD;
                        if (!Character.isLetterOrDigit(cp)) {
                            inWord = false;
                        } else if (!inWord) {
                            startsWord = true;
                            inWord = true;
                        }
                    }
                    if (startsWord) {
                        if (starts != null) {
                            starts[count] = i;
                        }
                        count++;
                    }
                }
                i += Character.charCount(cp);
            }
            return count;
        }

        /** How many words start before {@code offset}. */
        private int wordsBefore(int offset) {
            int i = Arrays.binarySearch(wordStarts, offset);
            return i >= 0 ? i : -i - 1;
        }

        /** How many words start in {@code [start, end)}. */
        int words(int start, int end) {
            return wordsBefore(end) - wordsBefore(start);
        }

        /** Where the text from {@code pos} stops holding {@code count} words: the next word's start. */
        int endOfWords(int pos, int count) {
            long next = (long) wordsBefore(pos) + count;
            return next < wordStarts.length ? wordStarts[(int) next] : Integer.MAX_VALUE;
        }

        /** Where the last {@code count} words before {@code pos} start. */
        int startOfWordsBefore(int pos, int count) {
            int first = wordsBefore(pos) - count;
            return first <= 0 ? 0 : wordStarts[first];
        }

        /** The first word start at or after {@code pos}; past the text if there is none. */
        int wordStartFrom(int pos) {
            int i = wordsBefore(pos);
            return i < wordStarts.length ? wordStarts[i] : Integer.MAX_VALUE;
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
