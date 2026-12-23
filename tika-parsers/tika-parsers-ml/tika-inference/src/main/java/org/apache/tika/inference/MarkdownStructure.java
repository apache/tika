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
import java.util.Arrays;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * What Markdown adds to a document's text for {@link TextCutter}: headings
 * and Tika's page, slide and sheet markers start sections, a table is cut
 * between rows, and a fenced code block, code span or math span is
 * verbatim: a chunk cut inside one has to close it, and the next chunk has
 * to open it again.
 */
final class MarkdownStructure implements Structure {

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


    /** The longest info string that a reopened fence repeats. */
    private static final int MAX_INFO = 32;

    private final String text;
    private final boolean splitOnPages;
    private final int[] fences;
    /** Sorted pairs: where a span's opening backticks start, where its closing ones end. */
    private final int[] spans;

    MarkdownStructure(String text, boolean splitOnPages) {
        this.text = text;
        this.splitOnPages = splitOnPages;
        this.fences = fencedCode(text);
        this.spans = codeSpans(text, fences);
    }

    /** Split at headings and at page, slide and sheet markers. */
    @Override
    public List<int[]> sections() {
        List<int[]> sections = new ArrayList<>();
        Matcher matcher = (splitOnPages ? SECTION_START : SECTION_START_NO_PAGES).matcher(text);

        int prevStart = 0;
        while (matcher.find()) {
            int headingStart = matcher.start();
            if (inFence(fences, headingStart)) {
                // a "# " line of code, not a heading
                continue;
            }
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

    @Override
    public boolean inBlock(int offset) {
        return inFence(fences, offset);
    }

    /** Whether the line starting at {@code lineStart} opens, before {@code limit}, as a table row. */
    @Override
    public boolean rowAt(int lineStart, int limit) {
        int i = lineStart;
        while (i < limit && (text.charAt(i) == ' ' || text.charAt(i) == '\t')) {
            i++;
        }
        return i < limit && text.charAt(i) == '|';
    }

    /** A page, slide or sheet marker with no text. */
    @Override
    public boolean empty(int start, int end) {
        return MARKERS_ONLY.matcher(text).region(start, end).matches();
    }

    /** A chunk holds no text of the unit before its own: it does not overlap the last chunk. */
    @Override
    public boolean startsUnit(int from, int start, int end) {
        Matcher unitStart = (splitOnPages ? UNIT_START : UNIT_START_NO_PAGES).matcher(text);
        unitStart.region(from, end);
        return unitStart.find() && unitStart.start() <= start;
    }

    /**
     * The fenced code blocks of {@code text}, as sorted {@code start, end} offset pairs:
     * from the start of the opening fence line to the end of the closing one. A fence that
     * is never closed ends with the block quote or list item it is in, or with the text.
     */
    static int[] fencedCode(String text) {
        int[] pairs = new int[8];
        int n = 0;
        int openAt = -1;
        char fenceChar = 0;
        int fenceLength = 0;
        // the block quote depth and list item indent that the open fence is at
        int quotes = 0;
        int itemIndent = 0;
        int lineStart = 0;
        while (lineStart < text.length()) {
            int lineEnd = text.indexOf('\n', lineStart);
            if (lineEnd < 0) {
                lineEnd = text.length();
            }
            int i = lineStart;
            int lineQuotes = 0;
            int indent = 0;
            while (i < lineEnd && (text.charAt(i) == ' ' || text.charAt(i) == '\t'
                    || text.charAt(i) == '>')) {
                if (text.charAt(i) == '>') {
                    lineQuotes++;
                } else if (lineQuotes == 0) {
                    indent += text.charAt(i) == '\t' ? 4 : 1;
                }
                i++;
            }
            if (openAt >= 0 && (lineQuotes < quotes
                    || quotes == 0 && indent < itemIndent && i < lineEnd)) {
                // the quote or the list item ended, and the code with it
                if (n + 2 > pairs.length) {
                    pairs = Arrays.copyOf(pairs, pairs.length * 2);
                }
                pairs[n++] = openAt;
                pairs[n++] = lineStart - 1;
                openAt = -1;
            }
            int runStart = i;
            char c = i < lineEnd ? text.charAt(i) : 0;
            if (c == '`' || c == '~') {
                while (i < lineEnd && text.charAt(i) == c) {
                    i++;
                }
            }
            int run = i - runStart;
            if (openAt < 0) {
                int item = lineQuotes == 0 && indent > 0 ? listItemIndent(text, lineStart, indent) : 0;
                // four spaces in make indented code, and a backtick fence's info string
                // cannot hold a backtick
                if (run >= 3 && (lineQuotes > 0 || indent - item < 4)
                        && (c == '~' || text.indexOf('`', i) < 0
                        || text.indexOf('`', i) >= lineEnd)) {
                    openAt = lineStart;
                    fenceChar = c;
                    fenceLength = run;
                    quotes = lineQuotes;
                    itemIndent = item;
                }
            } else if (c == fenceChar && run >= fenceLength && lineQuotes == quotes
                    && (quotes > 0 || indent - itemIndent < 4)
                    && text.substring(i, lineEnd).isBlank()) {
                if (n + 2 > pairs.length) {
                    pairs = Arrays.copyOf(pairs, pairs.length * 2);
                }
                pairs[n++] = openAt;
                pairs[n++] = lineEnd;
                openAt = -1;
            }
            lineStart = lineEnd + 1;
        }
        if (openAt >= 0) {
            if (n + 2 > pairs.length) {
                pairs = Arrays.copyOf(pairs, pairs.length + 2);
            }
            pairs[n++] = openAt;
            pairs[n++] = text.length();
        }
        return Arrays.copyOf(pairs, n);
    }

    /** How far back to look for the list item that an indented line is in. */
    private static final int MAX_ITEM_LINES = 200;

    /**
     * Where the content starts in the list item that holds the line at {@code lineStart},
     * indented by {@code indent}; 0 if the line is in no list item.
     */
    private static int listItemIndent(String text, int lineStart, int indent) {
        int end = lineStart - 1;
        for (int lines = 0; end > 0 && lines < MAX_ITEM_LINES; lines++) {
            int start = text.lastIndexOf('\n', end - 1) + 1;
            int i = start;
            int lineIndent = 0;
            while (i < end && (text.charAt(i) == ' ' || text.charAt(i) == '\t')) {
                lineIndent += text.charAt(i) == '\t' ? 4 : 1;
                i++;
            }
            if (i < end && lineIndent < indent) {
                int marker = i;
                while (marker < end && marker - i < 9 && Character.isDigit(text.charAt(marker))) {
                    marker++;
                }
                boolean ordered = marker > i && marker < end
                        && (text.charAt(marker) == '.' || text.charAt(marker) == ')');
                boolean bullet = marker == i && "-*+".indexOf(text.charAt(i)) >= 0;
                if ((ordered || bullet) && marker + 1 < end && text.charAt(marker + 1) == ' ') {
                    int content = lineIndent + marker + 2 - i;
                    if (content <= indent) {
                        return content;
                    }
                } else if (lineIndent == 0) {
                    return 0;
                }
            }
            end = start - 1;
        }
        return 0;
    }

    /** Whether {@code offset} is past the opening line's start and before the closing line's end. */
    private static boolean inFence(int[] fences, int offset) {
        int i = Arrays.binarySearch(fences, offset);
        if (i >= 0) {
            // on a fence's own start (even index): the opening line is not inside it
            return false;
        }
        int insertion = -i - 1;
        return insertion % 2 == 1;
    }

    /** Which of the {@code pairs} {@code offset} is strictly inside, or -1. */
    private static int containing(int[] pairs, int offset) {
        int i = Arrays.binarySearch(pairs, offset);
        if (i >= 0) {
            return -1;
        }
        int insertion = -i - 1;
        return insertion % 2 == 1 ? insertion / 2 : -1;
    }

    private int run(int at, char c) {
        int i = at;
        while (i < text.length() && text.charAt(i) == c) {
            i++;
        }
        return i - at;
    }

    private int lineEnd(int from) {
        int i = text.indexOf('\n', from);
        return i < 0 ? text.length() : i;
    }

    /**
     * Whether a line cut at {@code at}, which is not its start, would leave a run of
     * fence characters alone on a line: code that would then read as a fence.
     */
    private boolean fenceAlone(int at) {
        if (at == 0 || text.charAt(at - 1) == '\n') {
            return false;
        }
        int end = lineEnd(at);
        int i = at;
        while (i < end && (text.charAt(i) == ' ' || text.charAt(i) == '\t')) {
            i++;
        }
        if (i >= end || text.charAt(i) != '`' && text.charAt(i) != '~') {
            return false;
        }
        int length = Math.min(run(i, text.charAt(i)), end - i);
        return length >= 3 && text.substring(i + length, end).isBlank();
    }

    /** Whether the span is TeX, written as a code span between two dollar signs. */
    private boolean math(int span) {
        int open = spans[2 * span];
        int close = spans[2 * span + 1];
        return open > 0 && text.charAt(open - 1) == '$'
                && close < text.length() && text.charAt(close) == '$';
    }

    /**
     * Where to cut instead of at {@code cut}, for a piece that starts at {@code from}:
     * before a code span that starts in the piece, and never between a span's backticks.
     */
    @Override
    public int cutAt(int from, int cut) {
        if (containing(fences, cut) >= 0 && fenceAlone(cut)) {
            int lineStart = text.lastIndexOf('\n', cut - 1) + 1;
            return lineStart > from ? lineStart : Math.min(lineEnd(cut) + 1, text.length());
        }
        int span = containing(spans, cut);
        if (span < 0) {
            return cut;
        }
        int open = spans[2 * span];
        int before = math(span) ? open - 1 : open;
        if (before > from) {
            return before;
        }
        if (text.charAt(cut - 1) != '`' || text.charAt(cut) != '`') {
            return cut;
        }
        // between backticks, the span's own or some of its code: before them all, or
        // past them if the piece would then be empty
        int runStart = cut;
        while (runStart > open && text.charAt(runStart - 1) == '`') {
            runStart--;
        }
        return runStart > from && runStart > open ? runStart : cut + run(cut, '`');
    }

    /** The last place at or before {@code cut}, after {@code from}, that code can be cut at. */
    @Override
    public int cutBack(int from, int cut) {
        int at = cut;
        while (at > from + 1 && (Character.isLowSurrogate(text.charAt(at))
                || text.charAt(at - 1) == '`' && text.charAt(at) == '`'
                || containing(fences, at) >= 0 && fenceAlone(at))) {
            at--;
        }
        return at;
    }

    /**
     * Where a chunk may start instead of at {@code start}: never between a span's
     * backticks, and never in a fenced block's opening line.
     */
    @Override
    public int startAt(int start) {
        int fence = containing(fences, start);
        if (fence >= 0) {
            int openingEnd = lineEnd(fences[2 * fence]);
            return start <= openingEnd || fenceAlone(start)
                    ? Math.min(lineEnd(start) + 1, fences[2 * fence + 1]) : start;
        }
        if (containing(spans, start) < 0) {
            return start;
        }
        // past the backticks it is between: a span's own, or some of its code
        return start + run(start, '`') * (text.charAt(start - 1) == '`' ? 1 : 0);
    }

    /**
     * The text of the chunk {@code [start, end)}: the document's, with the fence or
     * backticks that open code the chunk starts inside and close code it ends inside.
     */
    @Override
    public String wrap(int start, int end) {
        String body = text.substring(start, end);
        String prefix = "";
        String suffix = "";
        int opened = containing(fences, start);
        int cut = containing(fences, end);
        if (cut >= 0 && end <= lineEnd(fences[2 * cut])) {
            // cut in the opening line: none of the code is in this chunk
            cut = -1;
        }
        if (opened >= 0) {
            int at = fenceAt(opened);
            char c = text.charAt(at);
            int closing = closingLine(opened);
            int codeEnd = cut == opened ? end
                    : Math.min(end, closing >= 0 ? closing : fences[2 * opened + 1]);
            // in its block quote only if the chunk's first line is whole, and so quoted too
            boolean wholeLine = start == 0 || text.charAt(start - 1) == '\n';
            String quote = wholeLine
                    ? text.substring(fences[2 * opened], at).stripLeading() : "";
            // longer than any line of the code that could close it
            String fence = quote
                    + String.valueOf(c).repeat(Math.max(3, longestFence(start, codeEnd, c) + 1));
            prefix = fence + info(at + run(at, c)) + "\n";
            if (cut == opened) {
                suffix = "\n" + fence;
            }
        }
        if (cut >= 0 && cut != opened) {
            int at = fenceAt(cut);
            suffix = "\n" + text.substring(fences[2 * cut], at + run(at, text.charAt(at)));
        }
        if (opened < 0) {
            int span = containing(spans, start);
            if (span >= 0) {
                prefix = (math(span) ? "$" : "") + "`".repeat(run(spans[2 * span], '`'))
                        + (body.startsWith("`") ? " " : "");
            }
        }
        if (containing(fences, end) < 0) {
            int span = containing(spans, end);
            if (span >= 0) {
                suffix = (body.endsWith("`") ? " " : "")
                        + "`".repeat(run(spans[2 * span], '`')) + (math(span) ? "$" : "");
            }
        }
        return prefix.isEmpty() && suffix.isEmpty() ? body : prefix + body + suffix;
    }

    /**
     * Where the block's closing fence line starts, or -1 if it has none and ends with
     * its block quote, its list item or the text.
     */
    private int closingLine(int fence) {
        int end = fences[2 * fence + 1];
        int lineStart = text.lastIndexOf('\n', end - 1) + 1;
        if (lineStart <= fences[2 * fence]) {
            return -1;
        }
        int at = fenceAt(fence);
        char c = text.charAt(at);
        int i = lineStart;
        while (i < end && (text.charAt(i) == ' ' || text.charAt(i) == '\t'
                || text.charAt(i) == '>')) {
            i++;
        }
        int length = Math.min(run(i, c), end - i);
        return length >= run(at, c) && text.substring(i + length, end).isBlank()
                ? lineStart : -1;
    }

    /**
     * Whether a chunk that starts at {@code start}, inside the block, may go on past
     * the block's end: only if the fence that {@link #wrap} opens it with is closed by
     * the block's own closing line. A fence indented into a list item, or quoted from
     * the middle of a line, is not.
     */
    boolean reopensWhole(int fence, int start) {
        int closing = closingLine(fence);
        if (closing < 0) {
            return false;
        }
        if (text.substring(fences[2 * fence], fenceAt(fence)).indexOf('>') >= 0) {
            return start == 0 || text.charAt(start - 1) == '\n';
        }
        int indent = 0;
        for (int i = closing; text.charAt(i) == ' ' || text.charAt(i) == '\t'; i++) {
            indent += text.charAt(i) == '\t' ? 4 : 1;
        }
        return indent < 4;
    }

    /** Where a chunk that starts at {@code start} has to end by; {@code end} if anywhere. */
    @Override
    public int endBy(int start, int end) {
        int fence = containing(fences, start);
        return fence >= 0 && !reopensWhole(fence, start)
                ? Math.min(end, fences[2 * fence + 1]) : end;
    }

    /** Where the fence characters of a block's opening line start. */
    private int fenceAt(int fence) {
        int i = fences[2 * fence];
        while (text.charAt(i) == ' ' || text.charAt(i) == '\t' || text.charAt(i) == '>') {
            i++;
        }
        return i;
    }

    /** The opening line's info string from {@code from}, if it is a plain short word. */
    private String info(int from) {
        int end = lineEnd(from);
        int i = from;
        while (i < end && text.charAt(i) == ' ') {
            i++;
        }
        int wordStart = i;
        while (i < end && i - wordStart <= MAX_INFO && (Character.isLetterOrDigit(text.charAt(i))
                || "_+.#-".indexOf(text.charAt(i)) >= 0)) {
            i++;
        }
        boolean whole = i == end || text.charAt(i) == ' ';
        return whole && i > wordStart && i - wordStart <= MAX_INFO
                ? text.substring(wordStart, i) : "";
    }

    /** The longest run of {@code c} that is all of a line of {@code [from, to)}. */
    private int longestFence(int from, int to, char c) {
        int longest = 0;
        int lineStart = from;
        while (lineStart < to) {
            int end = Math.min(lineEnd(lineStart), to);
            int i = lineStart;
            while (i < end && (text.charAt(i) == ' ' || text.charAt(i) == '\t'
                    || text.charAt(i) == '>')) {
                i++;
            }
            int length = Math.min(run(i, c), end - i);
            if (text.substring(i + length, end).isBlank()) {
                longest = Math.max(longest, length);
            }
            lineStart = end + 1;
        }
        return longest;
    }

    /**
     * The code spans outside {@code fences}: a run of backticks, not escaped, up to the
     * next run of the same length in its paragraph.
     */
    private static int[] codeSpans(String text, int[] fences) {
        int[] pairs = new int[16];
        int n = 0;
        int fence = 0;
        int i = 0;
        while (i < text.length()) {
            if (fence < fences.length && i >= fences[fence]) {
                i = Math.max(i, fences[fence + 1]);
                fence += 2;
                continue;
            }
            char c = text.charAt(i);
            if (c == '\\') {
                i += 2;
                continue;
            }
            if (c != '`') {
                i++;
                continue;
            }
            int ticks = 1;
            while (i + ticks < text.length() && text.charAt(i + ticks) == '`') {
                ticks++;
            }
            int limit = fence < fences.length ? fences[fence] : text.length();
            int close = -1;
            int j = i + ticks;
            while (j < limit) {
                char d = text.charAt(j);
                if (d == '`') {
                    int closing = 1;
                    while (j + closing < limit && text.charAt(j + closing) == '`') {
                        closing++;
                    }
                    if (closing == ticks) {
                        close = j;
                        break;
                    }
                    j += closing;
                } else if (d == '\n' && blankLineAfter(text, j, limit)) {
                    break;
                } else {
                    j++;
                }
            }
            if (close < 0) {
                i += ticks;
                continue;
            }
            if (n + 2 > pairs.length) {
                pairs = Arrays.copyOf(pairs, pairs.length * 2);
            }
            pairs[n++] = i;
            pairs[n++] = close + ticks;
            i = close + ticks;
        }
        return Arrays.copyOf(pairs, n);
    }

    /** Whether the line after the line break at {@code at} is blank. */
    private static boolean blankLineAfter(String text, int at, int limit) {
        int i = at + 1;
        while (i < limit && (text.charAt(i) == ' ' || text.charAt(i) == '\t')) {
            i++;
        }
        return i >= limit || text.charAt(i) == '\n';
    }
}
