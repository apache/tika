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

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;

import java.io.ByteArrayOutputStream;
import java.nio.charset.Charset;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import org.apache.tika.detect.json.JsonSniffer.Verdict;

public class JsonSnifferTest {

    // every leniency the factory turns on, plus multi-byte and astral characters and escapes
    static final String LENIENT = "// leading comment\n{\n  /* block \u00e9 */\n"
            + "  \"s\": \"h\u00e9llo \\u00e9 \\\"q\\\" \\n \u65e5\u672c\u8a9e \ud83d\ude00 \\q end\",\n"
            + "  'single': 'x\u00e9',\n  unq: 1,\n  \"k\u00e9y\": 2,\n"
            + "  \"n\": [0, -1.5e+10, 007, +3, .5, 5., NaN, -Infinity, true, false, null,],\n"
            + "  \"o\": {\"a\": {\"b\": []}},\n}\n";

    private static Verdict sniff(String s) {
        byte[] b = s.getBytes(StandardCharsets.UTF_8);
        return JsonSniffer.sniff(b, b.length);
    }

    // a few words the charset can encode
    static String legacyText(Charset charset) {
        for (String text : new String[]{
                "\u8868\u793a\u80fd\u529b\u30bd\u30d5\u30c8 \u4e2d\u6587",
                "\u8a31\u529f\u84cb \u4e2d\u6587",
                "\ud55c\uad6d\uc5b4 \ubb38\uc11c",
                "\u043f\u0440\u0438\u0432\u0435\u0442 \u043c\u0438\u0440"}) {
            if (charset.newEncoder().canEncode(text)) {
                return text;
            }
        }
        return "caf\u00e9 au lait";
    }

    private static byte[] concat(byte[] a, byte[] b) {
        ByteArrayOutputStream bos = new ByteArrayOutputStream();
        bos.write(a, 0, a.length);
        bos.write(b, 0, b.length);
        return bos.toByteArray();
    }

    @Test
    public void testNoCutIsASyntaxError() {
        byte[] b = LENIENT.getBytes(StandardCharsets.UTF_8);
        assertEquals(Verdict.JSON, JsonSniffer.sniff(b, b.length));
        int brace = LENIENT.substring(0, LENIENT.indexOf('{')).getBytes(StandardCharsets.UTF_8).length;
        // a key counts once its closing quote is in
        int firstKey = LENIENT.substring(0, LENIENT.indexOf("\"s\"") + 3)
                .getBytes(StandardCharsets.UTF_8).length;
        for (int cut = 1; cut <= b.length; cut++) {
            Verdict v = JsonSniffer.sniff(b, cut);
            if (cut <= brace) {
                assertEquals(Verdict.NOT_JSON, v, "nothing but a comment at cut " + cut);
            } else if (cut < firstKey) {
                assertEquals(Verdict.WELL_FORMED, v, "no key yet at cut " + cut);
            } else {
                assertEquals(Verdict.JSON, v, "cut " + cut);
            }
        }
    }

    @ParameterizedTest
    @ValueSource(strings = {"UTF-16LE", "UTF-16BE", "UTF-32LE", "UTF-32BE"})
    public void testNoCutIsASyntaxErrorInUtf16And32(String name) {
        Charset charset = Charset.forName(name);
        byte[] bom = "\ufeff".getBytes(charset);
        byte[] body = LENIENT.getBytes(charset);
        for (byte[] b : new byte[][]{body, concat(bom, body)}) {
            int bomLength = b.length - body.length;
            assertEquals(charset, JsonSniffer.charset(b, b.length));
            assertEquals(bomLength, JsonSniffer.bomLength(b, b.length));
            assertEquals(Verdict.JSON, JsonSniffer.sniff(b, b.length));
            int afterBrace = bomLength
                    + LENIENT.substring(0, LENIENT.indexOf('{') + 1).getBytes(charset).length;
            for (int cut = afterBrace; cut <= b.length; cut++) {
                assertNotEquals(Verdict.NOT_JSON, JsonSniffer.sniff(b, cut),
                        name + " bom=" + bomLength + " cut " + cut);
            }
        }
    }

    @ParameterizedTest
    @ValueSource(strings = {
            "{\"a\": 1}",
            "[\"a\"]",
            "\n\t  {\"a\": {\"b\": null}}",
            "\ufeff{\"a\": 1}",
            "{'a': 1}",
            "{a: 1}",
            "/* header */ {\"a\": 1}",
            "[{\"a\": 1}, {\"a\": 2}]",
            "{\"a\": \"<html><body>x</body></html>\"}",
            "{\"data\": \"aGVsbG8gd29ybGQgaGVsbG8gd29ybGQ",
            "{\"a\": tru",
            "{\"a\": \"\\u00",
    })
    public void testJson(String s) {
        assertEquals(Verdict.JSON, sniff(s), s);
    }

    @ParameterizedTest
    @ValueSource(strings = {
            "[1, 2, 3]",
            "[[1, 2], [3, 4]]",
            "{}",
            "[]",
            "[{}]",
            "{\"a",
            "{\"a\": 1} \"x\"",
            "{\"a\": 1}\n5\n{\"b\": 2}\n",
            "[1] \"R output\"",
            "[1]\n[2]\n",
    })
    public void testWellFormedButNotEnough(String s) {
        assertEquals(Verdict.WELL_FORMED, sniff(s), s);
    }

    @ParameterizedTest
    @ValueSource(strings = {
            "{\"a\": 1}\n{\"b\": 2}\n",
            "{\"a\": 1}\r\n{\"b\": 2}",
            "{\"a\": 1}{\"b\": 2}",
            "[\"a\", 1]\n[\"b\", 2]\n",
            "{\"a\": \"<html><body>x</body></html>\"}\n{\"a\": \"<html>y</html>\"}\n",
            "{\"a\": 1}\n{\"b",
            "// records\n{a: 1,}\n{a: 2,}\n",
            "{}\n{\"a\": 1}\n",
    })
    public void testJsonLines(String s) {
        assertEquals(Verdict.JSON_LINES, sniff(s), s);
    }

    @ParameterizedTest
    @ValueSource(strings = {
            "",
            "   \n\t ",
            "\"a string\"",
            "42",
            "true",
            "<!DOCTYPE html><html><body>{\"a\": 1}</body></html>",
            "{\"a\": 1} and then some prose",
            "{\"a\": 1.2.3}",
            "{\"a\": trux}",
            "{\"a\": \"x\" \"b\": 2}",
            "{\"a\": \"\\u00zz\"}",
            "[section]\nkey=value\n",
            "[InternetShortcut]\nURL=http://example.com/\n",
            "[2026-11-17 10:00:00] INFO started\n",
            "[link text](http://example.com)",
            "[1,2].map(x => x)",
            "[,,]",
            "{ foo bar }",
            "{a: 1, b: two}",
            "{{template}}",
            "{% block content %}",
            "{\\rtf1\\ansi\\deff0 {\\fonttbl}}",
            "# a comment\n{\"a\": 1}",
            "/* only a comment",
            "// only a comment\n",
            "/* license */\npackage org.example;\n",
            "/* reset */ body { margin: 0 }",
            "/usr/bin/env",
            "/ {\"a\": 1}",
    })
    public void testNotJson(String s) {
        assertEquals(Verdict.NOT_JSON, sniff(s), s);
    }

    // structure is judged, not the encoding; \u8868 and \u30bd end in 0x5C in Shift_JIS
    @ParameterizedTest
    @ValueSource(strings = {"ISO-8859-1", "windows-1252", "windows-1251", "GBK", "Shift_JIS",
            "Big5", "EUC-KR", "EUC-JP"})
    public void testLegacyEncodings(String name) {
        Charset charset = Charset.forName(name);
        String text = legacyText(charset);
        String record = "{\"title\": \"" + text + " <html>x</html>\", /* " + text + " */ \"n\": 1}";
        byte[] b = record.getBytes(charset);
        assertEquals(Verdict.JSON, JsonSniffer.sniff(b, b.length));
        for (int cut = 10; cut <= b.length; cut++) {
            assertEquals(Verdict.JSON, JsonSniffer.sniff(b, cut), name + " cut " + cut);
        }
        byte[] lines = (record + "\n" + record + "\n").getBytes(charset);
        assertEquals(Verdict.JSON_LINES, JsonSniffer.sniff(lines, lines.length));
        // the caller's buffer is not written to
        assertArrayEquals(record.getBytes(charset), b);
    }

    @Test
    public void testNotJsonBytes() {
        byte[] binary = new byte[512];
        binary[0] = '{';
        assertEquals(Verdict.NOT_JSON, JsonSniffer.sniff(binary, binary.length));

        // deeper than the parser allows
        byte[] deep = new byte[4096];
        Arrays.fill(deep, (byte) '[');
        assertEquals(Verdict.NOT_JSON, JsonSniffer.sniff(deep, deep.length));

        assertEquals(Verdict.NOT_JSON, JsonSniffer.sniff(new byte[0], 0));
    }

    @Test
    public void testOnlyLenBytesAreRead() {
        byte[] b = "{\"a\": 1} trailing prose".getBytes(StandardCharsets.UTF_8);
        assertEquals(Verdict.JSON, JsonSniffer.sniff(b, 8));
        assertEquals(Verdict.NOT_JSON, JsonSniffer.sniff(b, b.length));
    }

    @Test
    public void testPlausibleStart() {
        for (String yes : new String[]{"{", "[", "/", " \r\n\t{", "\ufeff[", "   ", ""}) {
            byte[] b = yes.getBytes(StandardCharsets.UTF_8);
            assertEquals(true, JsonSniffer.plausibleStart(b, b.length), yes);
        }
        for (String no : new String[]{"<html>", "%PDF-1.7", "a", "\"a\"", "1", "PK\u0003\u0004",
                "\ufeff<html>"}) {
            byte[] b = no.getBytes(StandardCharsets.UTF_8);
            assertEquals(false, JsonSniffer.plausibleStart(b, b.length), no);
        }
        for (String charset : new String[]{"UTF-16LE", "UTF-16BE", "UTF-32LE", "UTF-32BE"}) {
            byte[] b = "\ufeff{\"a\"".getBytes(Charset.forName(charset));
            assertEquals(true, JsonSniffer.plausibleStart(b, b.length), charset);
            assertEquals(true, JsonSniffer.plausibleStart(b, 4), charset);
        }
    }
}
