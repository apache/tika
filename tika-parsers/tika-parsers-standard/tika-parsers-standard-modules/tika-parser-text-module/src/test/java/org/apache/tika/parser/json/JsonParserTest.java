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
package org.apache.tika.parser.json;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.nio.charset.Charset;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;

import org.apache.tika.TikaTest;
import org.apache.tika.config.ExceptionReporting;
import org.apache.tika.config.loader.TikaLoader;
import org.apache.tika.detect.json.JsonSniffer;
import org.apache.tika.io.TikaInputStream;
import org.apache.tika.metadata.HttpHeaders;
import org.apache.tika.metadata.Metadata;
import org.apache.tika.metadata.TikaCoreProperties;
import org.apache.tika.mime.MediaType;
import org.apache.tika.parser.ParseContext;
import org.apache.tika.parser.Parser;
import org.apache.tika.sax.ToTextContentHandler;

public class JsonParserTest extends TikaTest {

    private static final Pattern PARAGRAPH = Pattern.compile("<p>(.*?)</p>", Pattern.DOTALL);

    private static final String DOC = "{\n  \"export_id\": \"a1b2c3\",\n  \"findings\": [\n    {\n"
            + "      \"asset\": {\"fqdn\": \"host1.example.com\"},\n"
            + "      \"plugin\": {\"id\": 10107, \"name\": \"caf\\u00e9 日本 \\\"quoted\\\"\"},\n"
            + "      \"tags\": [\"web\", \"\", 3, true, null],\n"
            + "      \"note\": \"\",\n"
            + "      \"score\": 4.250,\n"
            + "      \"proof\": \"200 OK\\r\\n<html lang=\\\"en\\\">It works</html>\"\n"
            + "    }\n  ]\n}\n";

    private static final List<String> DOC_PARAGRAPHS = List.of(
            "export_id: a1b2c3", "findings", "asset", "fqdn: host1.example.com", "plugin",
            "id: 10107", "name: café 日本 \"quoted\"", "tags", "web", "3", "true",
            "null", "note", "score: 4.250",
            "proof: 200 OK\r\n&lt;html lang=\"en\"&gt;It works&lt;/html&gt;");

    private XMLResult parse(byte[] bytes, String name) throws Exception {
        Metadata metadata = new Metadata();
        if (name != null) {
            metadata.set(TikaCoreProperties.RESOURCE_NAME_KEY, name);
        }
        return getXML(TikaInputStream.get(bytes), AUTO_DETECT_PARSER, metadata);
    }

    private XMLResult parse(String content, String name) throws Exception {
        return parse(content.getBytes(StandardCharsets.UTF_8), name);
    }

    private static String baseType(XMLResult r) {
        return MediaType.parse(r.metadata.get(HttpHeaders.CONTENT_TYPE)).getBaseType().toString();
    }

    private static List<String> paragraphs(XMLResult r) {
        List<String> paragraphs = new ArrayList<>();
        Matcher m = PARAGRAPH.matcher(r.xml);
        while (m.find()) {
            paragraphs.add(m.group(1).replace("&quot;", "\""));
        }
        return paragraphs;
    }

    @Test
    public void testContent() throws Exception {
        for (String name : new String[]{null, "x.json"}) {
            XMLResult r = parse(DOC, name);
            assertEquals(DOC_PARAGRAPHS, paragraphs(r));
            assertEquals("application/json; charset=UTF-8",
                    r.metadata.get(HttpHeaders.CONTENT_TYPE));
            assertEquals("UTF-8", r.metadata.get(HttpHeaders.CONTENT_ENCODING));
        }
    }

    @ParameterizedTest
    @ValueSource(strings = {"UTF-8", "UTF-16LE", "UTF-16BE", "UTF-32LE", "UTF-32BE"})
    public void testEncodings(String name) throws Exception {
        Charset charset = Charset.forName(name);
        for (String doc : new String[]{DOC, "\ufeff" + DOC}) {
            XMLResult r = parse(doc.getBytes(charset), null);
            assertEquals(DOC_PARAGRAPHS, paragraphs(r), name);
            assertEquals("application/json; charset=" + name,
                    r.metadata.get(HttpHeaders.CONTENT_TYPE));
            assertEquals(name, r.metadata.get(HttpHeaders.CONTENT_ENCODING));
        }
    }

    @Test
    public void testLenient() throws Exception {
        String doc = "// config\n{\n  /* block */ unquoted: 'single',\n"
                + "  \"n\": [007, .5, NaN,],\n}\n";
        // Jackson drops the leading zeros
        assertEquals(List.of("unquoted: single", "n", "7", ".5", "NaN"),
                paragraphs(parse(doc, null)));
    }

    @Test
    public void testSubtypeKeepsItsType() throws Exception {
        XMLResult r = parse("{\"name\": \"app\", \"icons\": []}", "site.webmanifest");
        assertEquals("application/manifest+json", baseType(r));
        assertEquals(List.of("name: app", "icons"), paragraphs(r));
    }

    @Test
    public void testEveryRootValueOfJsonLines() throws Exception {
        for (String name : new String[]{null, "log.jsonl", "log.json"}) {
            XMLResult r = parse("{\"a\": 1}\n{\"b\": \"two\"}\n[\"three\"]\n", name);
            assertEquals(List.of("a: 1", "b: two", "three"), paragraphs(r));
            assertEquals("application/x-ndjson", baseType(r), String.valueOf(name));
        }
    }

    @Test
    public void testNotJsonGoesToTheTextParser() throws Exception {
        XMLResult r = parse("Dear all,\n\nthis is not JSON at all, whatever the name says.\n",
                "letter.json");
        // the text parser's shape: the whole document in one paragraph
        assertEquals(List.of("Dear all,\n\nthis is not JSON at all, whatever the name says.\n"),
                paragraphs(r));
    }

    // the encoding detector picks the charset, wherever the first legacy character is
    @ParameterizedTest
    @CsvSource(delimiter = '|', value = {
            "windows-1252|Le caf\u00e9 fran\u00e7ais est tr\u00e8s appr\u00e9ci\u00e9 \u00e0 Gen\u00e8ve, m\u00eame en \u00e9t\u00e9",
            // \u8868, \u80fd and \u30bd end in 0x5C in Shift_JIS
            "Shift_JIS|\u65e5\u672c\u8a9e\u306e\u30c6\u30b9\u30c8\u3001\u8868\u793a\u80fd\u529b\u30bd\u30d5\u30c8\u30a6\u30a7\u30a2\u4e88\u5b9a",
            "GBK|\u4e2d\u6587\u6d4b\u8bd5\uff0c\u8fd9\u662f\u4e00\u4e2a\u7f16\u7801\u68c0\u6d4b\u7684\u4f8b\u5b50",
    })
    public void testLegacyEncodings(String name, String text) throws Exception {
        for (int ascii : new int[]{0, 2 * JsonSniffer.PREFIX_LENGTH}) {
            StringBuilder sb = new StringBuilder("[\n");
            List<String> expected = new ArrayList<>();
            for (int i = 0; sb.length() < ascii; i++) {
                sb.append("{\"id\": \"r").append(i).append("\"},\n");
                expected.add("id: r" + i);
            }
            for (int i = 0; i < 20; i++) {
                sb.append("{\"title\": \"").append(text).append("\"}").append(i < 19 ? ",\n" : "]");
                expected.add("title: " + text);
            }
            XMLResult r = parse(sb.toString().getBytes(Charset.forName(name)), "legacy.json");
            assertEquals(expected, paragraphs(r), name + " after " + ascii + " ASCII bytes");
            assertEquals("application/json", baseType(r));
        }
    }

    @Test
    public void testStrayByteIsNotFatal() throws Exception {
        StringBuilder sb = new StringBuilder("{\"first\": \"caf\u00e9 \u65e5\u672c\u8a9e\",\n");
        for (int i = 0; sb.length() < 2 * JsonSniffer.PREFIX_LENGTH; i++) {
            sb.append("\"k").append(i).append("\": \"caf\u00e9 ").append(i).append("\",\n");
        }
        sb.append("\"stray\": \"a#b\", \"last\": \"kept\"}");
        byte[] bytes = sb.toString().getBytes(StandardCharsets.UTF_8);
        bytes[bytes.length - 20] = (byte) 0xE9;
        List<String> paragraphs = paragraphs(parse(bytes, null));
        assertEquals("stray: a\ufffdb", paragraphs.get(paragraphs.size() - 2));
        assertEquals("last: kept", paragraphs.get(paragraphs.size() - 1));
    }

    private static String padding(String prefix) {
        StringBuilder sb = new StringBuilder(prefix);
        for (int i = 0; sb.length() < 2 * JsonSniffer.PREFIX_LENGTH; i++) {
            sb.append("\"k").append(i).append("\": \"v").append(i).append("\",\n");
        }
        return sb.toString();
    }

    // the text before the damage is parsed, the rest is kept as text, and a warning is recorded
    @ParameterizedTest
    @CsvSource(delimiter = '|', value = {
            "\"last\": tru|\"last\": tru",
            "\"last\": 1} trailing prose|trailing prose",
            "\"last\" 1}|\"last\" 1}",
            "\"src\": [\"function truncated() { return|\"function truncated() { return",
    })
    public void testDamagePastThePrefix(String damage, String tail) throws Exception {
        XMLResult r = parse(padding("{\"first\": \"kept\",\n") + damage, null);
        List<String> paragraphs = paragraphs(r);
        assertEquals("first: kept", paragraphs.get(0));
        assertContains("k100: v100", paragraphs);
        String last = paragraphs.get(paragraphs.size() - 1);
        assertContains(tail, last);
        assertNotContained("v100", last);
        assertContainsCount(tail, String.join("\n", paragraphs), 1);
        assertContains("Malformed JSON at character",
                r.metadata.get(TikaCoreProperties.TIKA_META_EXCEPTION_WARNING));
    }

    @Test
    public void testBadLineInJsonLinesKeepsLaterLines() throws Exception {
        StringBuilder sb = new StringBuilder();
        for (int i = 0; sb.length() < 2 * JsonSniffer.PREFIX_LENGTH; i++) {
            sb.append("{\"line\": ").append(i).append("}\n");
        }
        sb.append("2026-12-04 not json at all\n{\"after\": \"kept\"}\n{\"also\": 2}\n");
        XMLResult r = parse(sb.toString(), "app.jsonl");
        assertEquals("application/x-ndjson", baseType(r));
        List<String> paragraphs = paragraphs(r);
        assertEquals("line: 0", paragraphs.get(0));
        String rest = paragraphs.get(paragraphs.size() - 1);
        assertContains("not json at all", rest);
        assertContains("{\"after\": \"kept\"}\n{\"also\": 2}", rest);
        assertEquals(1, r.metadata.getValues(TikaCoreProperties.TIKA_META_EXCEPTION_WARNING).length);
    }

    @Test
    public void testWarningRedactsDocumentContent() throws Exception {
        String doc = padding("{") + "\"secret\": undefinedtoken}";
        for (ExceptionReporting.Level level : ExceptionReporting.Level.values()) {
            ParseContext context = new ParseContext();
            context.set(ExceptionReporting.class, new ExceptionReporting(level, 1000));
            Metadata metadata = new Metadata();
            ToTextContentHandler text = new ToTextContentHandler();
            try (TikaInputStream tis =
                         TikaInputStream.get(doc.getBytes(StandardCharsets.UTF_8))) {
                new JsonParser().parse(tis, text, metadata, context);
            }
            String warning = metadata.get(TikaCoreProperties.TIKA_META_EXCEPTION_WARNING);
            assertEquals(level == ExceptionReporting.Level.FULL,
                    warning.contains("undefinedtoken"), level + ": " + warning);
            assertContains("\"secret\": undefinedtoken}", text.toString());
        }
    }

    @Test
    public void testExcludedParserLeavesPlainText() throws Exception {
        Parser parser = TikaLoader.load(
                        getConfigPath(JsonParserTest.class, "tika-config-no-json-parser.json"))
                .loadAutoDetectParser();
        String lines = "{\"a\": 1}\n{\"b\": \"<html>two</html>\"}\n";
        String[][] cases = {
                {DOC, null, "application/json"}, {DOC, "x.json", "application/json"},
                {lines, null, "application/x-ndjson"}};
        for (String[] c : cases) {
            Metadata metadata = new Metadata();
            if (c[1] != null) {
                metadata.set(TikaCoreProperties.RESOURCE_NAME_KEY, c[1]);
            }
            XMLResult r = getXML(TikaInputStream.get(c[0].getBytes(StandardCharsets.UTF_8)),
                    parser, metadata);
            assertEquals(c[2], baseType(r), String.valueOf(c[1]));
            assertEquals(1, paragraphs(r).size());
            assertContains(c[0].substring(0, 12), paragraphs(r).get(0));
            assertNotContained(JsonParser.class.getName(),
                    String.join(" ", r.metadata.getValues(TikaCoreProperties.TIKA_PARSED_BY)));
        }
    }

    @Test
    public void testStreamIsLeftOpen() throws Exception {
        try (TikaInputStream tis = TikaInputStream.get(DOC.getBytes(StandardCharsets.UTF_8))) {
            new JsonParser().parse(tis, new ToTextContentHandler(), new Metadata(),
                    new ParseContext());
            assertEquals(-1, tis.read());
        }
    }
}
