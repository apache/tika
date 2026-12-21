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
package org.apache.tika.detect;

import java.nio.charset.Charset;
import java.nio.charset.UnsupportedCharsetException;
import java.util.Collection;
import java.util.Collections;
import java.util.HashMap;
import java.util.Map;

/**
 * Maps detected charsets to safer superset charsets for decoding.
 *
 * <p>When Tika detects a charset that is a strict subset of a broader encoding,
 * it is safer to decode with the superset — the superset handles all byte
 * sequences the subset can produce, plus the extension characters the subset
 * cannot represent. Decoding with only the subset risks mojibake on any
 * extension characters present in the document.</p>
 *
 * <p>Policy: Content-Type and detected-encoding metadata report the <em>detected</em>
 * charset. Actual stream decoding uses the superset. The superset used is recorded
 * in {@link org.apache.tika.metadata.TikaCoreProperties#DECODED_CHARSET}.</p>
 *
 * <h3>Superset map</h3>
 * <ul>
 *   <li>EUC-KR → x-windows-949 (MS949 is a strict superset: all EUC-KR byte sequences
 *       decode identically, extension chars in x-windows-949 would mojibake under EUC-KR)</li>
 *   <li>Big5 → Big5-HKSCS (HKSCS adds Hong Kong Supplementary Characters), with the pairs
 *       where the WHATWG big5 decoder differs patched to the WHATWG value (see below)</li>
 *   <li>GB2312 → GB18030 (GB18030 is a strict superset of both GB2312 and GBK)</li>
 *   <li>GBK → GB18030 (GB18030 is a strict superset; enables 4-byte extension sequences)</li>
 *   <li>Shift_JIS → windows-31j (MS932 is a strict superset with NEC/IBM extensions)</li>
 *   <li>EUC-JP → x-eucJP-Open (EUC packing of the NEC/IBM vendor extensions)</li>
 *   <li>ISO-2022-JP → x-windows-50221 (CP50221 adds the NEC/IBM extensions)</li>
 *   <li>ISO-8859-1 → windows-1252, ISO-8859-9 → windows-1254, TIS-620 and ISO-8859-11 →
 *       windows-874 (what browsers do: 0x80-0x9F are punctuation, not C1 controls; the few
 *       bytes the windows code page leaves undefined decode as U+FFFD)</li>
 * </ul>
 *
 * <h3>Browser patches</h3>
 * <p>Big5-HKSCS and x-eucJP-Open (detected, or reached as a superset) decode as
 * {@code x-Big5-HKSCS-WHATWG} and {@code x-eucJP-Open-WHATWG}: the JDK charset with the byte
 * pairs where the WHATWG Encoding Standard differs decoded as browsers do (Big5: A3E1 euro
 * sign, CP950 punctuation forms; EUC-JP: the Microsoft forms of nine punctuation and symbol
 * pairs, e.g. A1C1 U+FF5E, as windows-31j gives for Shift_JIS). These charsets are not
 * resolvable by {@link Charset#forName}; APIs that take a charset name use
 * {@link #jdkDecodeAs(Charset)}.</p>
 */
public final class CharsetSupersets {

    /**
     * Maps detected charset canonical names (case-sensitive, as returned by
     * {@link Charset#name()}) to their JDK superset charset canonical name, before the
     * browser patch.
     */
    public static final Map<String, String> SUPERSET_MAP;

    static {
        Map<String, String> m = new HashMap<>();
        m.put("EUC-KR",    "x-windows-949");
        m.put("Big5",      "Big5-HKSCS");
        m.put("GB2312",    "GB18030");
        m.put("GBK",       "GB18030");
        m.put("Shift_JIS", "windows-31j");
        m.put("EUC-JP",    "x-eucJP-Open");
        m.put("ISO-2022-JP", "x-windows-50221");
        m.put("ISO-8859-1", "windows-1252");
        m.put("ISO-8859-9", "windows-1254");
        m.put("TIS-620",    "x-windows-874");
        m.put("x-iso-8859-11", "x-windows-874");
        SUPERSET_MAP = Collections.unmodifiableMap(m);
    }

    /** Browser patches, by the JDK charset they patch. */
    private static final Map<String, Charset> PATCHED;

    static {
        Map<String, Charset> m = new HashMap<>();
        for (String table : new String[]{"x-Big5-HKSCS-WHATWG.tsv",
                "x-eucJP-Open-WHATWG.tsv"}) {
            try {
                PatchedCharset cs = PatchedCharset.load(table);
                m.put(cs.base().name(), cs);
            } catch (UnsupportedCharsetException e) {
                // runtime without jdk.charsets: no patch, as jdkSupersetOf has no superset
            }
        }
        PATCHED = Collections.unmodifiableMap(m);
    }

    private CharsetSupersets() {
    }

    /**
     * Returns the superset charset to use for decoding, or {@code null} if
     * {@code detected} has no superset override.
     *
     * @param detected the charset returned by the encoding detector
     * @return superset charset, or {@code null} if none is defined
     */
    public static Charset supersetOf(Charset detected) {
        if (detected == null) {
            return null;
        }
        Charset jdk = jdkSupersetOf(detected);
        Charset patched = PATCHED.get(jdk != null ? jdk.name() : detected.name());
        return patched != null ? patched : jdk;
    }

    /**
     * As {@link #decodeAs(Charset)}, but always a JDK charset that {@link Charset#forName}
     * resolves (the browser patch left off): for APIs that take a charset name.
     */
    public static Charset jdkDecodeAs(Charset detected) {
        Charset jdk = jdkSupersetOf(detected);
        return jdk != null ? jdk : detected;
    }

    /** The browser-patched charsets. */
    static Collection<Charset> patched() {
        return PATCHED.values();
    }

    /** {@code decodeAs} itself, or the JDK base of a browser-patched charset. */
    static Charset jdkCharset(Charset decodeAs) {
        return decodeAs instanceof PatchedCharset ? ((PatchedCharset) decodeAs).base() : decodeAs;
    }

    private static Charset jdkSupersetOf(Charset detected) {
        if (detected == null) {
            return null;
        }
        String supersetName = SUPERSET_MAP.get(detected.name());
        if (supersetName == null) {
            return null;
        }
        try {
            return Charset.forName(supersetName);
        } catch (IllegalArgumentException e) {
            return null;
        }
    }

    /**
     * The charset to decode with: {@link #supersetOf(Charset) superset} of
     * {@code detected} if one exists, else {@code detected} (null only if
     * {@code detected} is null). For bare-{@link Charset} callers; detection
     * results can use {@link EncodingResult#getDecodeAs()}.
     */
    public static Charset decodeAs(Charset detected) {
        Charset superset = supersetOf(detected);
        return superset != null ? superset : detected;
    }
}
