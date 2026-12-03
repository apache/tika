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
package org.apache.tika.detect.json;

import java.io.IOException;
import java.nio.charset.Charset;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;

import com.fasterxml.jackson.core.JsonFactory;
import com.fasterxml.jackson.core.JsonParser;
import com.fasterxml.jackson.core.JsonToken;
import com.fasterxml.jackson.core.async.ByteArrayFeeder;
import com.fasterxml.jackson.core.json.JsonReadFeature;
import org.apache.commons.io.IOUtils;

import org.apache.tika.io.TikaInputStream;

/**
 * Decides whether the start of a document is JSON. Lenient to roughly the JSON5 level
 * (comments, trailing commas, single quotes, unquoted keys, NaN/Infinity, sloppy numbers and
 * escapes), and a document cut off anywhere still counts: only a syntax error says "not JSON".
 * Structure is all that is judged: JSON in a legacy encoding (windows-1252, GBK) passes, and
 * the parser works out the encoding.
 */
public final class JsonSniffer {

    /** Bytes of a document the sniffer looks at. */
    public static final int PREFIX_LENGTH = 8192;

    public enum Verdict {
        /** Does not parse as JSON, or is empty, or its root is not an object or array. */
        NOT_JSON,
        /**
         * Parses so far, but content alone is too thin to call it JSON: no key and no string,
         * or a scalar after the first root value.
         */
        WELL_FORMED,
        /** A single object or array with at least one key or string. */
        JSON,
        /**
         * Two or more objects or arrays one after another, with at least one key or string:
         * JSON Lines, or concatenated JSON. A file whose first value fills the prefix reads as
         * {@link #JSON}.
         */
        JSON_LINES
    }

    /** Shared by detector and parser, so that what is detected as JSON also parses. */
    public static final JsonFactory FACTORY = JsonFactory.builder()
            .enable(JsonReadFeature.ALLOW_JAVA_COMMENTS)
            .enable(JsonReadFeature.ALLOW_SINGLE_QUOTES)
            .enable(JsonReadFeature.ALLOW_UNQUOTED_FIELD_NAMES)
            .enable(JsonReadFeature.ALLOW_TRAILING_COMMA)
            .enable(JsonReadFeature.ALLOW_NON_NUMERIC_NUMBERS)
            .enable(JsonReadFeature.ALLOW_LEADING_ZEROS_FOR_NUMBERS)
            .enable(JsonReadFeature.ALLOW_LEADING_PLUS_SIGN_FOR_NUMBERS)
            .enable(JsonReadFeature.ALLOW_LEADING_DECIMAL_POINT_FOR_NUMBERS)
            .enable(JsonReadFeature.ALLOW_TRAILING_DECIMAL_POINT_FOR_NUMBERS)
            .enable(JsonReadFeature.ALLOW_UNESCAPED_CONTROL_CHARS)
            .enable(JsonReadFeature.ALLOW_BACKSLASH_ESCAPING_ANY_CHARACTER)
            // keys come from untrusted documents
            .disable(JsonFactory.Feature.INTERN_FIELD_NAMES)
            .build();

    private static final Charset UTF_32BE = Charset.forName("UTF-32BE");
    private static final Charset UTF_32LE = Charset.forName("UTF-32LE");

    private JsonSniffer() {
    }

    /**
     * Reads up to {@code buffer.length} bytes and resets the stream.
     *
     * @return the number of bytes read
     */
    public static int readPrefix(TikaInputStream tis, byte[] buffer) throws IOException {
        tis.mark(buffer.length);
        try {
            return IOUtils.read(tis, buffer);
        } finally {
            tis.reset();
        }
    }

    /**
     * Cheap pre-filter: false when the first significant byte cannot open a JSON document.
     * True is not a verdict; a buffer that is all whitespace is undecided and returns true.
     */
    public static boolean plausibleStart(byte[] b, int len) {
        int i = 0;
        while (i < len && isSkippable(b[i] & 0xff)) {
            i++;
        }
        return i >= len || b[i] == '{' || b[i] == '[' || b[i] == '/';
    }

    // whitespace, the bytes of any Unicode BOM, and the NULs that pad ASCII in UTF-16/32
    private static boolean isSkippable(int c) {
        return c == ' ' || c == '\t' || c == '\r' || c == '\n' || c == 0 || c == 0xEF
                || c == 0xBB || c == 0xBF || c == 0xFE || c == 0xFF;
    }

    /**
     * UTF-8, UTF-16 or UTF-32: by BOM, else by the NULs around the first character, which in
     * JSON is always ASCII (RFC 4627 section 3). UTF-8 also stands for any other
     * ASCII-compatible encoding: this does not tell them apart.
     */
    public static Charset charset(byte[] b, int len) {
        int b0 = len > 0 ? b[0] & 0xff : -1;
        int b1 = len > 1 ? b[1] & 0xff : -1;
        int b2 = len > 2 ? b[2] & 0xff : -1;
        int b3 = len > 3 ? b[3] & 0xff : -1;
        if (b0 == 0xFF && b1 == 0xFE) {
            return b2 == 0 && b3 == 0 ? UTF_32LE : StandardCharsets.UTF_16LE;
        }
        if (b0 == 0xFE && b1 == 0xFF) {
            return StandardCharsets.UTF_16BE;
        }
        if (b0 == 0 && b1 == 0 && b2 == 0xFE && b3 == 0xFF) {
            return UTF_32BE;
        }
        if (b0 == 0 && b1 == 0 && b2 == 0 && b3 > 0) {
            return UTF_32BE;
        }
        if (b0 > 0 && b1 == 0 && b2 == 0 && b3 == 0) {
            return UTF_32LE;
        }
        if (b0 == 0 && b1 > 0) {
            return StandardCharsets.UTF_16BE;
        }
        if (b0 > 0 && b1 == 0) {
            return StandardCharsets.UTF_16LE;
        }
        return StandardCharsets.UTF_8;
    }

    /** Length of the byte order mark that {@link #charset} keyed on, or 0. */
    public static int bomLength(byte[] b, int len) {
        int b0 = len > 0 ? b[0] & 0xff : -1;
        int b1 = len > 1 ? b[1] & 0xff : -1;
        int b2 = len > 2 ? b[2] & 0xff : -1;
        int b3 = len > 3 ? b[3] & 0xff : -1;
        if (b0 == 0xEF && b1 == 0xBB && b2 == 0xBF) {
            return 3;
        }
        if (b0 == 0xFF && b1 == 0xFE) {
            return b2 == 0 && b3 == 0 ? 4 : 2;
        }
        if (b0 == 0xFE && b1 == 0xFF) {
            return 2;
        }
        if (b0 == 0 && b1 == 0 && b2 == 0xFE && b3 == 0xFF) {
            return 4;
        }
        return 0;
    }

    /**
     * @param b   the start of a document
     * @param len number of valid bytes in {@code b}; the document may continue past them
     */
    public static Verdict sniff(byte[] b, int len) {
        if (len <= 0 || !plausibleStart(b, len)) {
            return Verdict.NOT_JSON;
        }
        Charset charset = charset(b, len);
        int start = bomLength(b, len);
        int end = len;
        byte[] utf8 = b;
        if (!StandardCharsets.UTF_8.equals(charset)) {
            utf8 = toUtf8(b, start, len, charset);
            start = 0;
            end = utf8.length;
        } else {
            utf8 = maskHighBytes(b, start, len);
        }
        int tokens = 0;
        int depth = 0;
        boolean rootClosed = false;
        boolean secondRoot = false;
        boolean scalarRoot = false;
        boolean keyOrString = false;
        // non-blocking and never told the input has ended: a cut-off document then reads as
        // "needs more input" at every offset, where the blocking parser reports many cuts as
        // ordinary syntax errors
        try (JsonParser parser = FACTORY.createNonBlockingByteArrayParser()) {
            ((ByteArrayFeeder) parser.getNonBlockingInputFeeder()).feedInput(utf8, start, end);
            JsonToken token;
            while ((token = parser.nextToken()) != null && token != JsonToken.NOT_AVAILABLE) {
                if (depth == 0) {
                    boolean container = token == JsonToken.START_OBJECT
                            || token == JsonToken.START_ARRAY;
                    if (rootClosed) {
                        secondRoot = true;
                        scalarRoot |= !container;
                    } else if (!container) {
                        return Verdict.NOT_JSON;
                    }
                }
                switch (token) {
                    case START_OBJECT:
                    case START_ARRAY:
                        depth++;
                        break;
                    case END_OBJECT:
                    case END_ARRAY:
                        if (--depth == 0) {
                            rootClosed = true;
                        }
                        break;
                    case FIELD_NAME:
                    case VALUE_STRING:
                        keyOrString = true;
                        break;
                    default:
                        break;
                }
                tokens++;
            }
        } catch (IOException | RuntimeException e) {
            // syntax error, or a parser limit (nesting, number length)
            return Verdict.NOT_JSON;
        }
        if (tokens == 0) {
            return Verdict.NOT_JSON;
        }
        if (!keyOrString || scalarRoot) {
            return Verdict.WELL_FORMED;
        }
        return secondRoot ? Verdict.JSON_LINES : Verdict.JSON;
    }

    // In every ASCII-compatible encoding a byte of 0x80 and up is string, key or comment
    // content, never structure, so the prefix need not be valid UTF-8.
    private static byte[] maskHighBytes(byte[] b, int start, int len) {
        int i = start;
        while (i < len && b[i] >= 0) {
            i++;
        }
        if (i == len) {
            return b;
        }
        byte[] masked = Arrays.copyOf(b, len);
        for (; i < len; i++) {
            if (masked[i] < 0) {
                masked[i] = 'x';
            }
        }
        return masked;
    }

    private static byte[] toUtf8(byte[] b, int start, int len, Charset charset) {
        int unit = charset == UTF_32BE || charset == UTF_32LE ? 4 : 2;
        int n = (len - start) / unit * unit;
        String s = new String(b, start, n, charset);
        // the cut may have split a surrogate pair
        if (!s.isEmpty() && Character.isHighSurrogate(s.charAt(s.length() - 1))) {
            s = s.substring(0, s.length() - 1);
        }
        return s.getBytes(StandardCharsets.UTF_8);
    }
}
