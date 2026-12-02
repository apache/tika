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

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;

import java.nio.charset.Charset;
import java.nio.charset.StandardCharsets;

import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import org.apache.tika.config.loader.TikaLoader;
import org.apache.tika.detect.Detector;
import org.apache.tika.io.TikaInputStream;
import org.apache.tika.metadata.Metadata;
import org.apache.tika.metadata.TikaCoreProperties;
import org.apache.tika.mime.MediaType;
import org.apache.tika.parser.ParseContext;

/** Detection through the default detector, as a caller meets it. */
public class JsonDetectorTest {

    private static final String JSON = "application/json";
    private static final String JSON_LINES = "application/x-ndjson";

    // TIKA-5067: the tag sits past offset 128, where the unanchored <html magic applies
    static final String SCAN_EXPORT = "{\n  \"export_id\": \"a1b2c3\",\n  \"findings\": [\n    {\n"
            + "      \"asset\": {\"fqdn\": \"host1.example.com\"},\n"
            + "      \"plugin\": {\"id\": 10107, \"name\": \"HTTP Server Type and Version\"},\n"
            + "      \"severity\": \"info\",\n"
            + "      \"proof\": \"HTTP/1.1 200 OK\\r\\nContent-Type: text/html\\r\\n\\r\\n"
            + "<html lang=\\\"en\\\"><head><title>Welcome</title></head>"
            + "<body>It works</body></html>\",\n"
            + "      \"state\": \"OPEN\"\n    }\n  ]\n}\n";

    private static Detector detector;

    @BeforeAll
    public static void setUp() throws Exception {
        detector = TikaLoader.loadDefault().loadDetectors();
    }

    private static String detect(byte[] bytes, String name) throws Exception {
        Metadata metadata = new Metadata();
        if (name != null) {
            metadata.set(TikaCoreProperties.RESOURCE_NAME_KEY, name);
        }
        try (TikaInputStream tis = TikaInputStream.get(bytes)) {
            MediaType type = detector.detect(tis, metadata, new ParseContext());
            assertEquals(0, tis.getPosition(), "detector must leave the stream at its start");
            return type.toString();
        }
    }

    private static String detect(String content, String name) throws Exception {
        return detect(content.getBytes(StandardCharsets.UTF_8), name);
    }

    @Test
    public void testHtmlQuotedInAString() throws Exception {
        assertEquals(JSON, detect(SCAN_EXPORT, null));
        assertEquals(JSON, detect(SCAN_EXPORT, "findings.json"));
        assertEquals(JSON, detect(SCAN_EXPORT, "findings.txt"));
    }

    // text that has magic of its own, quoted in a JSON string near the start and past offset 128
    @ParameterizedTest
    @ValueSource(strings = {
            "<html><head><title>t</title></head><body>b</body></html>",
            "<!DOCTYPE html><html lang=\\\"en\\\">",
            "<?xml version=\\\"1.0\\\"?><root/>",
            "<svg xmlns=\\\"http://www.w3.org/2000/svg\\\"></svg>",
            "%PDF-1.7\\n%\\u00e2\\u00e3\\u00cf\\u00d3\\n1 0 obj",
            "%!PS-Adobe-3.0",
            "{\\\\rtf1\\\\ansi\\\\deff0}",
            "From: a@example.com\\r\\nTo: b@example.com\\r\\nSubject: hi\\r\\nMIME-Version: 1.0\\r\\n",
            "#!/bin/sh\\necho hi",
            "BEGIN:VCARD\\nVERSION:3.0",
            "<?php echo 1; ?>",
    })
    public void testForeignMagicQuotedInAString(String quoted) throws Exception {
        String early = "{\"p\": \"" + quoted + "\", \"n\": 1}";
        assertEquals(JSON, detect(early, null), early);
        String late = "{\"padding\": \"" + "x".repeat(200) + "\",\n \"p\": \"" + quoted + "\"}";
        assertEquals(JSON, detect(late, null), late);
        String inArray = "[\"" + quoted + "\"]";
        assertEquals(JSON, detect(inArray, null), inArray);
        String lines = early + "\n" + late.replace("\n", "") + "\n" + early + "\n";
        assertEquals(JSON_LINES, detect(lines, null), lines);
    }

    @Test
    public void testJsonLines() throws Exception {
        String record = SCAN_EXPORT.replace("\n", "") + "\n";
        String lines = record.repeat(5);
        for (String name : new String[]{null, "scan.jsonl", "scan.ndjson", "scan.json",
                "scan.txt"}) {
            assertEquals(JSON_LINES, detect(lines, name), String.valueOf(name));
        }
        // one value in view: the name decides
        assertEquals(JSON_LINES, detect("{\"a\": 1}\n", "one.jsonl"));
        assertEquals(JSON, detect("{\"a\": 1}\n", "one.json"));
        assertEquals(JSON, detect("{\"a\": 1}\n", null));
        // not text of some other kind that happens to start with two bracketed lines
        assertNotEquals(JSON_LINES, detect("[section]\na=1\n[other]\nb=2\n", null));
        assertNotEquals(JSON_LINES, detect("[1, 2]\n[3, 4]\n", null));
    }

    @Test
    public void testLongerThanThePrefix() throws Exception {
        StringBuilder sb = new StringBuilder("[");
        while (sb.length() < 3 * JsonSniffer.PREFIX_LENGTH) {
            sb.append("{\"id\": ").append(sb.length()).append(", \"body\": \"<html>x</html>\"},\n");
        }
        sb.setLength(sb.length() - 2);
        sb.append("]");
        assertEquals(JSON, detect(sb.toString(), null));
        // cut off mid-document
        assertEquals(JSON, detect(sb.substring(0, 2 * JsonSniffer.PREFIX_LENGTH + 13), null));
    }

    @Test
    public void testLenientAndUnicode() throws Exception {
        assertEquals(JSON, detect(JsonSnifferTest.LENIENT, null));
        assertEquals(JSON, detect("\ufeff" + SCAN_EXPORT, null));
        for (String charset : new String[]{"UTF-16LE", "UTF-16BE", "UTF-32LE", "UTF-32BE"}) {
            assertEquals(JSON, detect(SCAN_EXPORT.getBytes(Charset.forName(charset)), null),
                    charset);
            assertEquals(JSON,
                    detect(("\ufeff" + SCAN_EXPORT).getBytes(Charset.forName(charset)), null),
                    charset + " with BOM");
        }
    }

    // a legacy encoding does not bring the quoted HTML back
    @ParameterizedTest
    @ValueSource(strings = {"windows-1252", "windows-1251", "GBK", "Shift_JIS", "Big5", "EUC-KR"})
    public void testLegacyEncodings(String name) throws Exception {
        Charset charset = Charset.forName(name);
        String title = JsonSnifferTest.legacyText(charset);
        String doc = SCAN_EXPORT.replace("HTTP Server Type and Version", title);
        assertEquals(JSON, detect(doc.getBytes(charset), null));
        assertEquals(JSON, detect(doc.getBytes(charset), "findings.json"));
        String lines = (doc.replace("\n", "") + "\n").repeat(3);
        assertEquals(JSON_LINES, detect(lines.getBytes(charset), null));
    }

    @Test
    public void testNameStillRefines() throws Exception {
        assertEquals("application/x-ipynb+json",
                detect("{\"cells\": [], \"metadata\": {}, \"nbformat\": 4}", "notebook.ipynb"));
        assertEquals("application/manifest+json",
                detect("{\"name\": \"app\", \"icons\": []}", "site.webmanifest"));
    }

    @ParameterizedTest
    @ValueSource(strings = {
            "<!DOCTYPE html><html><body><script>var x = {\"a\": 1};</script></body></html>",
            "[1,2,3].forEach(function (x) { console.log(\"<html>\" + x); });",
            "{\"a\": 1} and then prose, with <html> for good measure",
            "[section]\nkey=\"value\"\n",
            "{\\rtf1\\ansi\\deff0 {\\fonttbl {\\f0 Times New Roman;}} \\f0 hello}",
            // too thin: left as it was
            "[1, 2, 3]",
            "",
    })
    public void testNotJson(String content) throws Exception {
        assertNotEquals(JSON, detect(content, null), content);
        assertNotEquals(JSON_LINES, detect(content, null), content);
    }

    @Test
    public void testDirect() throws Exception {
        JsonDetector json = new JsonDetector();
        assertEquals(MediaType.OCTET_STREAM, json.detect(null, new Metadata(), new ParseContext()));
        try (TikaInputStream tis =
                     TikaInputStream.get("<html>".getBytes(StandardCharsets.UTF_8))) {
            assertEquals(MediaType.OCTET_STREAM,
                    json.detect(tis, new Metadata(), new ParseContext()));
        }
        // undecided head: the first 16 bytes are whitespace
        try (TikaInputStream tis = TikaInputStream.get((" ".repeat(40) + "{\"a\": 1}")
                .getBytes(StandardCharsets.UTF_8))) {
            assertEquals(JsonDetector.JSON, json.detect(tis, new Metadata(), new ParseContext()));
        }
    }
}
