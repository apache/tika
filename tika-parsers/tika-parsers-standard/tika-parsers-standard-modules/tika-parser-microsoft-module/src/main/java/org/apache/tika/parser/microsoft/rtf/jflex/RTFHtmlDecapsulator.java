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
package org.apache.tika.parser.microsoft.rtf.jflex;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStreamReader;
import java.io.Reader;
import java.nio.charset.Charset;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;

import org.xml.sax.ContentHandler;
import org.xml.sax.SAXException;

import org.apache.tika.exception.TikaException;
import org.apache.tika.parser.ParseContext;

/**
 * Extracts the original HTML from an RTF document that contains encapsulated HTML
 * (as indicated by the {@code \fromhtml1} control word), using a JFlex-based tokenizer
 * and shared {@link RTFState} for font/codepage tracking.
 *
 * <p>Embedded objects and pictures are extracted in a second pass via
 * {@link RTFEmbeddedHandler}, and only when HTML was found.</p>
 */
public class RTFHtmlDecapsulator {

    private static final int DEFAULT_MAX_BYTES_KB = 2 * 1024 * 1024; // 2 GB

    private final RTFEmbeddedHandler embHandler;

    private final List<Exception> warnings = new ArrayList<>();

    // [start, end) byte ranges of the groups that hold a \\pict or \\object
    private long[] embeddedRanges = new long[8];
    private int embeddedRangeCount;

    public RTFHtmlDecapsulator(ContentHandler handler, ParseContext context,
                               int maxBytesInKb) {
        this.embHandler = new RTFEmbeddedHandler(handler, context, maxBytesInKb);
    }

    public RTFHtmlDecapsulator(ContentHandler handler, ParseContext context) {
        this(handler, context, DEFAULT_MAX_BYTES_KB);
    }

    /**
     * Returns the encapsulated HTML, or null if this is not an encapsulated-HTML body.
     * Embedded objects are extracted only when HTML is returned: on null the caller
     * hands the whole body, objects included, to the RTF parser.
     */
    public String extract(byte[] rtfBytes) throws IOException, SAXException {
        if (rtfBytes == null || rtfBytes.length == 0) {
            return null;
        }
        String html = extractHtml(rtfBytes);
        if (html != null) {
            extractEmbedded(rtfBytes);
        }
        return html;
    }

    /** First pass: emits nothing; notes where the embedded objects are. */
    String extractHtml(byte[] rtfBytes) throws IOException {
        embeddedRangeCount = 0;
        // start offset of the open group at each depth
        long[] groupStarts = new long[32];
        int rangeDepth = -1;
        long rangeStart = 0;
        // ISO-8859-1 maps bytes to chars 1:1, which \bin payloads need
        Reader reader = new InputStreamReader(
                new ByteArrayInputStream(rtfBytes), StandardCharsets.ISO_8859_1);
        RTFTokenizer tokenizer = new RTFTokenizer(reader);
        RTFState state = new RTFState();
        StringBuilder html = new StringBuilder(rtfBytes.length / 2);
        ByteArrayOutputStream pendingBytes = new ByteArrayOutputStream();

        boolean foundFromHtml = false;
        boolean foundHtmlTag = false;
        boolean inHtmlRtfSkip = false;
        boolean sawIgnorable = false;
        int htmlTagDepth = -1;
        boolean inHtmlTag = false;

        RTFToken tok;
        while ((tok = tokenizer.yylex()) != null) {
            RTFTokenType type = tok.getType();
            if (type == RTFTokenType.EOF) {
                break;
            }

            // Flush pending bytes before charset-changing events
            if (type == RTFTokenType.GROUP_CLOSE
                    || (type == RTFTokenType.CONTROL_WORD && "f".equals(tok.getName())
                        && tok.hasParameter())) {
                flushPendingBytes(pendingBytes, html, state);
            }

            boolean consumed = state.processToken(tok);

            int depth = state.getDepth();
            if (type == RTFTokenType.GROUP_OPEN) {
                if (depth >= groupStarts.length) {
                    groupStarts = Arrays.copyOf(groupStarts, depth * 2);
                }
                groupStarts[depth] = tokenizer.getOffset();
            } else if (type == RTFTokenType.GROUP_CLOSE) {
                if (rangeDepth > depth) {
                    addEmbeddedRange(rangeStart, tokenizer.getOffset() + 1);
                    rangeDepth = -1;
                }
            } else if (rangeDepth == -1 && startsEmbedded(tok)) {
                rangeDepth = depth;
                // outside any group there is no group to re-read, only what follows
                rangeStart = depth == 0 ? tokenizer.getOffset() : groupStarts[depth];
            }

            RTFGroupState group = state.getCurrentGroup();

            // Skip tokens that are part of objdata/pict hex streams
            if (!consumed && (group.objdata || group.pictDepth > 0)) {
                continue;
            }

            switch (type) {
                case GROUP_OPEN:
                    sawIgnorable = false;
                    break;

                case GROUP_CLOSE:
                    if (inHtmlTag && state.getDepth() < htmlTagDepth) {
                        flushPendingBytes(pendingBytes, html, state);
                        inHtmlTag = false;
                        htmlTagDepth = -1;
                    }
                    break;

                case CONTROL_SYMBOL:
                    if (tok.getChar() == '*') {
                        sawIgnorable = true;
                    }
                    if (!foundHtmlTag || inHtmlRtfSkip) {
                        break;
                    }
                    if (inHtmlTag || htmlTagDepth == -1) {
                        char sym = tok.getChar();
                        if (sym == '{' || sym == '}' || sym == '\\') {
                            flushPendingBytes(pendingBytes, html, state);
                            html.append(sym);
                        }
                    }
                    break;

                case CONTROL_WORD:
                    if (consumed) {
                        break;
                    }
                    String name = tok.getName();

                    if ("fromhtml".equals(name)) {
                        foundFromHtml = true;
                        break;
                    }
                    if ("htmltag".equals(name) && sawIgnorable) {
                        if (!foundFromHtml) {
                            break;
                        }
                        foundHtmlTag = true;
                        flushPendingBytes(pendingBytes, html, state);
                        inHtmlTag = true;
                        htmlTagDepth = state.getDepth();
                        break;
                    }
                    if ("htmlrtf".equals(name)) {
                        flushPendingBytes(pendingBytes, html, state);
                        inHtmlRtfSkip = !(tok.hasParameter() && tok.getParameter() == 0);
                        break;
                    }
                    if (!foundHtmlTag || inHtmlRtfSkip) {
                        break;
                    }
                    if (inHtmlTag || htmlTagDepth == -1) {
                        flushPendingBytes(pendingBytes, html, state);
                        switch (name) {
                            case "par":
                            case "pard":
                                html.append('\n');
                                break;
                            case "tab":
                                html.append('\t');
                                break;
                            case "line":
                                html.append("<br>");
                                break;
                            default:
                                break;
                        }
                    }
                    break;

                case HEX_ESCAPE:
                    if (consumed || !foundHtmlTag || inHtmlRtfSkip) {
                        break;
                    }
                    if (inHtmlTag || htmlTagDepth == -1) {
                        pendingBytes.write(tok.getHexValue());
                    }
                    break;

                case UNICODE_ESCAPE:
                    if (!foundHtmlTag || inHtmlRtfSkip) {
                        break;
                    }
                    if (inHtmlTag || htmlTagDepth == -1) {
                        flushPendingBytes(pendingBytes, html, state);
                        int cp = tok.getParameter();
                        if (Character.isValidCodePoint(cp)) {
                            html.appendCodePoint(cp);
                        }
                    }
                    break;

                case TEXT:
                    if (consumed || !foundHtmlTag || inHtmlRtfSkip) {
                        break;
                    }
                    if (inHtmlTag || htmlTagDepth == -1) {
                        char c = tok.getChar();
                        if (c > 0x7f) {
                            // raw high byte: decode in the current charset
                            pendingBytes.write(c);
                        } else {
                            flushPendingBytes(pendingBytes, html, state);
                            html.append(c);
                        }
                    }
                    break;

                default:
                    break;
            }
        }
        if (rangeDepth != -1) {
            // the group never closed
            addEmbeddedRange(rangeStart, rtfBytes.length);
        }
        if (tokenizer.isBinTruncated()) {
            warnings.add(new TikaException(
                    "RTF ended inside a \\bin payload; content after it is lost"));
        }

        flushPendingBytes(pendingBytes, html, state);
        if (!foundFromHtml) {
            return null;
        }
        String ret = html.toString();
        // \fromhtml alone proves nothing: no HTML came out, so treat the body as RTF
        return ret.isBlank() ? null : ret;
    }

    /** Second pass: re-reads only the groups noted by {@link #extractHtml(byte[])}. */
    void extractEmbedded(byte[] rtfBytes) throws IOException, SAXException {
        RTFTokenizer tokenizer = null;
        for (int i = 0; i < embeddedRangeCount; i++) {
            int start = (int) embeddedRanges[2 * i];
            int len = (int) embeddedRanges[2 * i + 1] - start;
            Reader reader = new InputStreamReader(
                    new ByteArrayInputStream(rtfBytes, start, len), StandardCharsets.ISO_8859_1);
            if (tokenizer == null) {
                tokenizer = new RTFTokenizer(reader);
            } else {
                tokenizer.yyreset(reader);
            }
            // group-relative state is all the embedded handler reads
            RTFState state = new RTFState();
            RTFToken tok;
            try {
                while ((tok = tokenizer.yylex()) != null
                        && tok.getType() != RTFTokenType.EOF) {
                    if (state.processToken(tok)) {
                        continue;
                    }
                    RTFGroupState closingGroup = (tok.getType() == RTFTokenType.GROUP_CLOSE)
                            ? state.getLastClosedGroup() : null;
                    try {
                        embHandler.processToken(tok, state, closingGroup);
                    } catch (TikaException | IOException e) {
                        // don't let a bad embedded object kill the rest
                        warnings.add(e);
                    }
                }
            } finally {
                // EOF inside {\object or {\pict leaves a stream parser open
                try {
                    embHandler.close();
                } catch (IOException e) {
                    warnings.add(e);
                }
            }
        }
    }

    private void addEmbeddedRange(long start, long end) {
        if (2 * embeddedRangeCount == embeddedRanges.length) {
            embeddedRanges = Arrays.copyOf(embeddedRanges, embeddedRanges.length * 2);
        }
        embeddedRanges[2 * embeddedRangeCount] = start;
        embeddedRanges[2 * embeddedRangeCount + 1] = end;
        embeddedRangeCount++;
    }

    /**
     * Problems that did not stop {@link #extract(byte[])}, e.g. an embedded object
     * that was dropped or a truncated {@code \bin} payload. Callers should record them.
     */
    public List<Exception> getWarnings() {
        return Collections.unmodifiableList(warnings);
    }

    private static boolean startsEmbedded(RTFToken tok) {
        if (tok.getType() != RTFTokenType.CONTROL_WORD) {
            return false;
        }
        String name = tok.getName();
        return "pict".equals(name) || "object".equals(name) || "objdata".equals(name);
    }

    private static void flushPendingBytes(ByteArrayOutputStream pending, StringBuilder out,
                                          RTFState state) {
        if (pending.size() > 0) {
            Charset cs = state.getCurrentCharset();
            out.append(new String(pending.toByteArray(), cs));
            pending.reset();
        }
    }
}
