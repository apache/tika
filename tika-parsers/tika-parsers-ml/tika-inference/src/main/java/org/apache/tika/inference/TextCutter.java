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

/**
 * Cuts one document's text into chunks of a size, and overlaps them: what
 * {@link MarkdownChunker} and {@link PlainTextChunker} share. It knows
 * sections, paragraphs, sentences, lines and words; what the text's format
 * adds to that (headings, code that has to stay whole or be closed where
 * it is cut, table rows, page markers) is the {@link Structure} it is
 * given. One per document; not shared between threads.
 */
final class TextCutter {

    static final int DEFAULT_MAX_CHUNK_WORDS = 500;
    /** The character ceiling a word buys when maxChunkChars is not set. */
    static final int CEILING_CHARS_PER_WORD = 12;
    /** The share of maxChunkWords that overlaps when overlapWords is not set: an eighth. */
    static final int DEFAULT_OVERLAP_DIVISOR = 8;
    /** The words that what a structure adds to a piece it cuts can come to (a fence to open code, one to close it). */
    private static final int ADDED_WORDS = 2;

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

    /**
     * The sizes of a chunk. Sized in words, {@code maxChars} is a ceiling;
     * {@code maxWords} 0 sizes in characters alone, with {@code overlapChars}.
     */
    record Sizes(int maxWords, int overlapWords, int maxChars, int overlapChars) {
    }

    private final Sizes sizes;
    private final Structure structure;

    TextCutter(Sizes sizes, Structure structure) {
        this.sizes = sizes;
        this.structure = structure;
    }

    private int getMaxChunkWords() {
        return sizes.maxWords();
    }

    private int getOverlapWords() {
        return sizes.overlapWords();
    }

    private int getMaxChunkChars() {
        return sizes.maxChars();
    }

    private int charOverlap() {
        return byWords() ? 0 : sizes.overlapChars();
    }

    private boolean byWords() {
        return sizes.maxWords() > 0;
    }

    /** The chunks of {@code text}, in order, with offsets into it. */
    List<Chunk> chunk(String text) {
        Boundaries boundaries = new Boundaries(text, byWords());

        List<int[]> sections = structure.sections();
        List<Chunk> chunks = new ArrayList<>();

        for (int[] section : sections) {
            int secStart = section[0];
            int secEnd = section[1];
            // a section that fits whole stays whole: its overlap gives way instead
            if (fits(boundaries, secStart, secEnd, getMaxChunkChars(), getMaxChunkWords())) {
                addChunk(chunks, boundaries, secStart, secEnd);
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
                    addChunk(chunks, boundaries, gatheredStart, gatheredEnd);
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
            addChunk(chunks, boundaries, gatheredStart, gatheredEnd);
        }
    }

    /**
     * Where the first {@code \n\n} in {@code [from, end)} starts, or -1. A blank line inside
     * a block of the structure (fenced code) does not count: the block stays in one piece
     * while it fits.
     */
    private int blankLine(String text, int from, int end) {
        for (int i = from; i < end - 1; i++) {
            if (text.charAt(i) == '\n' && text.charAt(i + 1) == '\n' && !structure.inBlock(i)) {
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
            int charRoom = charRoom(chunks);
            int wordRoom = wordRoom(chunks);
            int chunkEnd = pieceEnd(boundaries, sentenceEnds, pos, end, charRoom, wordRoom);
            // what closes and reopens cut code counts towards the size
            for (int tries = 0; tries < 3; tries++) {
                int added = structure.wrap(pos, chunkEnd).length() - (chunkEnd - pos);
                if (added <= 0 || chunkEnd - pos + added <= charRoom && (!byWords()
                        || boundaries.words(pos, chunkEnd) + ADDED_WORDS <= wordRoom)) {
                    break;
                }
                int tighter = pieceEnd(boundaries, sentenceEnds, pos, end,
                        charRoom - added, wordRoom - ADDED_WORDS);
                if (tighter >= chunkEnd) {
                    break;
                }
                chunkEnd = tighter;
            }
            // still too long with what the cut adds: any place that keeps the code whole
            for (int tries = 0; tries < 8; tries++) {
                int excess = structure.wrap(pos, chunkEnd).length() - charRoom;
                if (excess <= 0 || chunkEnd - pos <= 1) {
                    break;
                }
                chunkEnd = structure.cutBack(pos, Math.max(pos + 1, chunkEnd - excess));
            }
            addChunk(chunks, boundaries, pos, chunkEnd);
            pos = chunkEnd;
            // a cut after whitespace can leave more of it: none of it is the next piece's
            // text, but for the indent of a line of code
            while (pos < end && Character.isWhitespace(fullText.charAt(pos))
                    && (fullText.charAt(pos) == '\n' || !structure.inBlock(pos))) {
                pos++;
            }
        }
    }

    /** Where the piece that starts at {@code pos} ends, given the room it has. */
    private int pieceEnd(Boundaries boundaries, int[] sentenceEnds, int pos, int paragraphEnd,
                         int charRoom, int wordRoom) {
        int end = structure.endBy(pos, paragraphEnd);
        // the furthest this piece could reach
        int limit = (int) Math.min(end, (long) pos + Math.max(1, charRoom));
        if (byWords()) {
            limit = Math.min(limit, boundaries.endOfWords(pos, Math.max(1, wordRoom)));
        }
        if (limit >= end) {
            return end;
        }
        return structure.cutAt(pos, breakBefore(boundaries, sentenceEnds, pos, limit));
    }

    /**
     * The best place to cut the text in {@code (from, limit]}. A table is
     * cut after its last whole row. Anything else is cut after the last
     * sentence, else after the last line, else after the last whitespace,
     * else between two characters.
     */
    private int breakBefore(Boundaries boundaries, int[] sentenceEnds,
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
        if (newline >= 0 && structure.rowAt(newline + 1, limit)) {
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

    /** The largest of the sorted {@code values} that is {@code <= limit}, or -1. */
    private static int lastAtOrBefore(int[] values, int limit) {
        int i = Arrays.binarySearch(values, limit);
        if (i < 0) {
            i = -i - 2;
        }
        return i >= 0 ? values[i] : -1;
    }

    private void addChunk(List<Chunk> chunks, Boundaries boundaries,
                          int start, int end) {
        // Trim trailing whitespace but keep the offsets honest
        int trimmedEnd = start + boundaries.text.substring(start, end).stripTrailing().length();
        // what the structure counts as no text (a page marker alone) is not a chunk
        if (trimmedEnd > start
                && !structure.empty(start, trimmedEnd)) {
            chunks.add(new Chunk(structure.wrap(start, trimmedEnd), start, trimmedEnd));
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
        List<Chunk> result = new ArrayList<>(original.size());
        result.add(original.get(0));

        for (int i = 1; i < original.size(); i++) {
            Chunk prev = original.get(i - 1);
            Chunk cur = original.get(i);
            // no text of the unit before: the chunk is this page's, slide's or sheet's alone
            if (structure.startsUnit(prev.getEndOffset(), cur.getStartOffset(), cur.getEndOffset())) {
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
            Chunk dropped = null;
            if (result.get(result.size() - 1).getStartOffset() >= newStart) {
                dropped = result.remove(result.size() - 1);
            }
            if (newStart > prev.getStartOffset() && newStart < prev.getEndOffset()) {
                newStart = wordStart(boundaries, newStart, prev.getEndOffset());
                newStart = structure.startAt(newStart);
            }
            if (newStart >= prev.getEndOffset()) {
                // no room for any of the previous chunk's text
                newStart = cur.getStartOffset();
            }
            // no overlap that starts in code this chunk cannot close, or whose fence or
            // backticks take the chunk past its size
            if (newStart < cur.getStartOffset()
                    && (structure.endBy(newStart, cur.getEndOffset()) < cur.getEndOffset()
                    || structure.wrap(newStart, cur.getEndOffset()).length() > getMaxChunkChars())) {
                newStart = cur.getStartOffset();
            }
            if (newStart == cur.getStartOffset()) {
                if (dropped != null) {
                    result.add(dropped);
                }
                result.add(cur);
            } else {
                result.add(new Chunk(structure.wrap(newStart, cur.getEndOffset()), newStart,
                        cur.getEndOffset()));
            }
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
