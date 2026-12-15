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
package org.apache.tika.config.loader;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.ByteArrayInputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Map;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import org.apache.tika.exception.TikaConfigException;

public class EnvInterpolatorTest {

    private static final ObjectMapper MAPPER = new ObjectMapper();

    private static JsonNode resolve(String json, Map<String, String> env) throws Exception {
        JsonNode root = MAPPER.readTree(json);
        EnvInterpolator.resolve(root, env::get);
        return root;
    }

    @Test
    public void testWholeValueAndEmbedded() throws Exception {
        JsonNode root = resolve("""
                { "engines": { "jina": { "openai-embedding-engine": {
                    "apiKey": "${env:JINA_API_KEY}",
                    "baseUrl": "https://${env:JINA_HOST}/v1",
                    "requestParameters": { "task": "retrieval.passage" } } } },
                  "parsers": [ "html-parser", { "pdf-parser": { "ocr": { "language": "${env:LANG_A}+${env:LANG_B}" } } } ] }
                """, Map.of("JINA_API_KEY", "s3cret", "JINA_HOST", "api.jina.ai",
                "LANG_A", "eng", "LANG_B", "deu"));
        JsonNode engine = root.at("/engines/jina/openai-embedding-engine");
        assertEquals("s3cret", engine.get("apiKey").asText());
        assertEquals("https://api.jina.ai/v1", engine.get("baseUrl").asText());
        assertEquals("retrieval.passage", engine.at("/requestParameters/task").asText(),
                "untouched strings stay");
        assertEquals("eng+deu", root.at("/parsers/1/pdf-parser/ocr/language").asText(),
                "resolved inside arrays too");
        assertEquals("html-parser", root.at("/parsers/0").asText());
    }

    @Test
    public void testOnlyTheEnvFormIsTouched() throws Exception {
        JsonNode root = resolve("""
                { "engines": { "vlm": { "openai-vlm-parser": {
                    "prompt": "Return ${fields} as $JSON and ${env:} and ${sys:HOME} and $${env:X}" } } } }
                """, Map.of("X", "no", "fields", "no", "HOME", "no"));
        assertEquals("Return ${fields} as $JSON and ${env:} and ${sys:HOME} and $no",
                root.at("/engines/vlm/openai-vlm-parser/prompt").asText());
    }

    @Test
    public void testUnsetFailsNamingTheVariableAndPathNotAValue() throws Exception {
        TikaConfigException e = assertThrows(TikaConfigException.class, () -> resolve("""
                { "emitters": { "es": { "es-emitter": { "apiKey": "${env:ES_KEY}",
                    "esUrl": "http://x" } } } }
                """, Map.of("OTHER", "value")));
        assertTrue(e.getMessage().contains("ES_KEY"), e.getMessage());
        assertTrue(e.getMessage().contains("/emitters/es/es-emitter/apiKey"), e.getMessage());
        assertFalse(e.getMessage().contains("value"), e.getMessage());
    }

    @Test
    public void testNonStringsUntouched() throws Exception {
        JsonNode root = resolve("""
                { "pipes": { "numClients": 4, "forkedJvmArgs": ["-Xmx${env:HEAP}"], "on": true, "n": null } }
                """, Map.of("HEAP", "2g"));
        assertEquals(4, root.at("/pipes/numClients").asInt());
        assertEquals("-Xmx2g", root.at("/pipes/forkedJvmArgs/0").asText());
        assertTrue(root.at("/pipes/on").asBoolean());
        assertTrue(root.at("/pipes/n").isNull());
    }

    /** The real entry point resolves against the process environment. */
    @Test
    public void testLoadResolvesFromTheProcessEnvironment() throws Exception {
        // spelled as the OS spells it: Windows has Path
        String var = System.getenv().keySet().stream()
                .filter(k -> k.equalsIgnoreCase("PATH")).findFirst().orElseThrow();
        String json = "{ \"pipes\": { \"tempDirectory\": \"${env:" + var + "}\" } }";
        TikaJsonConfig config = TikaJsonConfig.load(
                new ByteArrayInputStream(json.getBytes(StandardCharsets.UTF_8)));
        assertEquals(System.getenv(var), config.getRootNode().at("/pipes/tempDirectory").asText());
        assertThrows(TikaConfigException.class, () -> TikaJsonConfig.load(new ByteArrayInputStream(
                "{ \"pipes\": { \"tempDirectory\": \"${env:TIKA_SURELY_UNSET_VARIABLE_4909}\" } }"
                        .getBytes(StandardCharsets.UTF_8))));
    }

    @TempDir
    Path tmp;

    /** A JSON string for the path: Windows separators need escaping. */
    private static String ref(Path file) {
        return "${file:" + file.toString().replace("\\", "\\\\") + "}";
    }

    @Test
    public void testFileWholeValueAndEmbedded() throws Exception {
        Path key = Files.writeString(tmp.resolve("key"), "s3cret\n");
        Path host = Files.writeString(tmp.resolve("host"), "es.internal\r\n");
        JsonNode root = resolve("{ \"emitters\": { \"es\": { \"es-emitter\": { \"apiKey\": \""
                + ref(key) + "\", \"esUrl\": \"http://" + ref(host) + ":${env:PORT}/tika\" } } } }",
                Map.of("PORT", "9200"));
        JsonNode emitter = root.at("/emitters/es/es-emitter");
        assertEquals("s3cret", emitter.get("apiKey").asText(), "the trailing line break is dropped");
        assertEquals("http://es.internal:9200/tika", emitter.get("esUrl").asText());
    }

    @Test
    public void testFileContentIsNotResolvedAgain() throws Exception {
        Path key = Files.writeString(tmp.resolve("key"), "${env:X} and inner\nline");
        JsonNode root = resolve("{ \"a\": \"" + ref(key) + "\" }", Map.of("X", "no"));
        assertEquals("${env:X} and inner\nline", root.get("a").asText());
    }

    @Test
    public void testMissingFileFailsNamingTheFileAndPath() throws Exception {
        Path missing = tmp.resolve("missing");
        TikaConfigException e = assertThrows(TikaConfigException.class,
                () -> resolve("{ \"a\": { \"apiKey\": \"" + ref(missing) + "\" } }", Map.of()));
        assertTrue(e.getMessage().contains(missing.toString()), e.getMessage());
        assertTrue(e.getMessage().contains("/a/apiKey"), e.getMessage());
    }

    @Test
    public void testFileMustBeAbsoluteSmallAndUtf8() throws Exception {
        TikaConfigException relative = assertThrows(TikaConfigException.class,
                () -> resolve("{ \"a\": \"${file:secrets/key}\" }", Map.of()));
        assertTrue(relative.getMessage().contains("absolute"), relative.getMessage());

        Path big = Files.write(tmp.resolve("big"), new byte[EnvInterpolator.MAX_FILE_BYTES + 1]);
        TikaConfigException tooBig = assertThrows(TikaConfigException.class,
                () -> resolve("{ \"a\": \"" + ref(big) + "\" }", Map.of()));
        assertTrue(tooBig.getMessage().contains("is over"), tooBig.getMessage());

        Path binary = Files.write(tmp.resolve("binary"), new byte[]{'k', (byte) 0xff, 'y'});
        TikaConfigException notUtf8 = assertThrows(TikaConfigException.class,
                () -> resolve("{ \"a\": \"" + ref(binary) + "\" }", Map.of()));
        assertTrue(notUtf8.getMessage().contains("not UTF-8"), notUtf8.getMessage());
    }

    @Test
    public void testEmptyFileFormStaysLiteral() throws Exception {
        JsonNode root = resolve("{ \"a\": \"${file:} and ${file}\" }", Map.of());
        assertEquals("${file:} and ${file}", root.get("a").asText());
    }
}
