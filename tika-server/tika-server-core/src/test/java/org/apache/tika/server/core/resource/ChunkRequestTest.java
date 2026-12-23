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
package org.apache.tika.server.core.resource;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.charset.StandardCharsets;
import java.util.Base64;
import java.util.List;

import jakarta.ws.rs.BadRequestException;
import jakarta.ws.rs.core.MultivaluedMap;
import org.apache.cxf.jaxrs.impl.MetadataMap;
import org.junit.jupiter.api.Test;

import org.apache.tika.parser.ParseContext;
import org.apache.tika.parser.inference.ChunkWindow;
import org.apache.tika.pipes.api.FetchEmitTuple;
import org.apache.tika.pipes.api.emitter.EmitKey;
import org.apache.tika.pipes.api.fetcher.FetchKey;

/** What /chunk accepts in a query and in the pointer it is handed back. */
public class ChunkRequestTest {

    private static final long CAP = 100L * 1024 * 1024;

    private static MultivaluedMap<String, String> query(String... pairs) {
        MultivaluedMap<String, String> params = new MetadataMap<>();
        for (int i = 0; i < pairs.length; i += 2) {
            params.add(pairs[i], pairs[i + 1]);
        }
        return params;
    }

    private static String token(String json) {
        return Base64.getUrlEncoder().withoutPadding().encodeToString(json.getBytes(StandardCharsets.UTF_8));
    }

    private static void assertRefused(String... pairs) {
        assertThrows(BadRequestException.class, () -> new ChunkResource.Request(query(pairs), CAP),
                String.join(" ", pairs));
    }

    @Test
    public void testSettingsAreCheckedAsASet() {
        // each of these passes its own range and is wrong with its partner or the default
        assertRefused("inputs", "text", "maxChunkWords", "10", "overlapWords", "10");
        assertRefused("inputs", "text", "maxChunkWords", "1000", "overlapWords", "999");
        assertRefused("inputs", "text", "overlapWords", "500");
        assertRefused("inputs", "text", "overlapWords", "251");
        assertRefused("inputs", "audio", "segmentSeconds", "10", "segmentOverlap", "10");
        assertRefused("inputs", "audio", "segmentSeconds", "5", "segmentOverlap", "30");
        assertRefused("inputs", "audio", "segmentSeconds", "301");
        assertRefused("inputs", "audio,,video");
        assertRefused("inputs", "");
        assertRefused("inputs", "images");
        assertRefused("input", "text");
        assertRefused("inputs", "text", "keep", "yes");
        assertRefused("inputs", "text", "maxBytes", "0");

        ChunkResource.Request ok = new ChunkResource.Request(query("segmentSeconds", "10",
                "segmentOverlap", "9", "inputs", "video, AUDIO,video"), CAP);
        assertEquals(List.of("video", "audio"), ok.cursor.inputs);
        assertTrue(ok.keep);
    }

    /** The request says what the upload is, and a setting goes only with the input it shapes. */
    @Test
    public void testNothingAboutTheUploadIsGuessed() {
        assertRefused();
        assertRefused("maxBytes", "1000");
        // each is another kind of upload
        assertRefused("inputs", "text,pages");
        assertRefused("inputs", "pages,audio");
        assertRefused("inputs", "text,video");
        // a setting that would be ignored
        assertRefused("inputs", "pages", "maxChunkWords", "100");
        assertRefused("inputs", "text", "dpi", "72");
        assertRefused("inputs", "audio", "imageType", "rgb");
        assertRefused("inputs", "text", "segmentSeconds", "10");
        assertRefused("inputs", "pages", "segmentOverlap", "2");
        assertRefused("inputs", "video", "overlapWords", "2");
        assertRefused("inputs", "pages", "format", "text");
        assertRefused("inputs", "audio", "format", "markdown");
        assertRefused("inputs", "text", "format", "html");
        assertRefused("inputs", "text", "format", "");
        for (String[] ok : new String[][]{{"inputs", "text", "maxChunkWords", "100"},
            {"inputs", "pages", "dpi", "72", "imageFormat", "jpeg", "imageType", "rgb"},
            {"inputs", "audio", "segmentSeconds", "10"}, {"inputs", "audio,video"},
            {"inputs", "text", "format", "text"}, {"inputs", "text", "format", " Markdown"}}) {
            new ChunkResource.Request(query(ok), CAP);
        }
    }

    @Test
    public void testDefaultWindowIsWithinTheOperatorsCap() {
        assertEquals(1024 * 1024, new ChunkResource.Request(query("inputs", "text"), CAP).maxBytes);
        assertEquals(5000, new ChunkResource.Request(query("inputs", "text"), 5000).maxBytes);
        assertThrows(BadRequestException.class,
                () -> new ChunkResource.Request(query("inputs", "text", "maxBytes", "5001"), 5000));
    }

    @Test
    public void testPointerIsHeldToAFirstRequestsRules() {
        ChunkResource.Request first = new ChunkResource.Request(query("inputs", "text",
                "maxChunkWords", "60", "overlapWords", "10"), CAP);
        first.cursor.length = 1234;
        String next = first.cursor.encode();
        ChunkResource.Cursor back = new ChunkResource.Request(query("next", next), CAP).cursor;
        assertEquals(first.cursor.inputs, back.inputs);
        assertEquals(60, back.maxChunkWords);
        assertEquals(10, back.overlapWords);
        assertEquals(1234, back.length);

        ChunkResource.Request pages = new ChunkResource.Request(query("inputs", "pages",
                "dpi", "72", "imageFormat", "jpeg"), CAP);
        pages.cursor.length = 5;
        back = new ChunkResource.Request(query("next", pages.cursor.encode()), CAP).cursor;
        assertEquals(72, back.dpi);
        assertEquals("JPEG", back.imageFormat);

        // markdown unless said: a pointer from before format existed still reads
        assertFalse(back.plainText);
        assertFalse(new ChunkResource.Request(query("inputs", "text", "format", "markdown"), CAP).cursor.plainText);
        ChunkResource.Request plain = new ChunkResource.Request(query("inputs", "text",
                "format", "text"), CAP);
        plain.cursor.length = 7;
        assertTrue(new ChunkResource.Request(query("next", plain.cursor.encode()), CAP).cursor.plainText);
        assertRefused("next", next, "format", "text");

        // a setting beside the pointer would be silently ignored: say so
        assertRefused("next", next, "maxChunkWords", "5");
        assertRefused("next", next, "inputs", "text");

        String base = "\"v\":1,\"in\":[\"text\"],\"i\":0,\"len\":10";
        String unset = ",\"w\":-1,\"o\":-1,\"s\":-1,\"so\":-1,\"dpi\":-1";
        new ChunkResource.Request(query("next", token("{" + base + unset + "}")), CAP);
        for (String forged : new String[]{
            "{" + base + ",\"w\":0,\"o\":-1,\"s\":-1,\"so\":-1,\"dpi\":-1}",
            "{" + base + ",\"w\":10,\"o\":10,\"s\":-1,\"so\":-1,\"dpi\":-1}",
            "{" + base + ",\"w\":-1,\"o\":400,\"s\":-1,\"so\":-1,\"dpi\":-1}",
            "{" + base + ",\"w\":\"60\",\"o\":-1,\"s\":-1,\"so\":-1,\"dpi\":-1}",
            "{" + base + ",\"w\":1.5,\"o\":-1,\"s\":-1,\"so\":-1,\"dpi\":-1}",
            // a setting of another input, as a first request would be refused for
            "{" + base + ",\"w\":-1,\"o\":-1,\"s\":10,\"so\":-1,\"dpi\":-1}",
            "{" + base + ",\"w\":-1,\"o\":-1,\"s\":-1,\"so\":-1,\"dpi\":72}",
            "{" + base + "}",
            "{" + base + unset + ",\"f\":\"html\"}",
            "{" + base + unset + ",\"f\":true}",
            "{\"v\":1,\"in\":[\"pages\"],\"i\":0,\"len\":10" + unset + ",\"f\":\"text\"}",
            "{\"v\":1,\"in\":[\"text\"],\"i\":-1,\"len\":10" + unset + "}",
            "{\"v\":1,\"in\":[\"text\"],\"i\":0,\"len\":-1" + unset + "}",
            "{\"v\":1,\"in\":[\"text\",\"text\"],\"i\":0,\"len\":10" + unset + "}",
            "{\"v\":1,\"in\":[\"text\",\"pages\"],\"i\":0,\"len\":10" + unset + "}",
            "{\"v\":1,\"in\":[\"images\"],\"i\":0,\"len\":10" + unset + "}",
            "{\"v\":1,\"in\":[],\"i\":0,\"len\":10" + unset + "}",
            "{\"v\":2,\"in\":[\"text\"],\"i\":0,\"len\":10" + unset + "}",
            "{\"v\":1,\"in\":[\"audio\"],\"i\":0,\"len\":10,\"w\":-1,\"o\":-1,\"s\":0,\"so\":-1,\"dpi\":-1}",
            "{\"v\":1,\"in\":[\"audio\"],\"i\":0,\"len\":10,\"w\":-1,\"o\":-1,\"s\":5,\"so\":5,\"dpi\":-1}",
            "{\"v\":1,\"in\":[\"pages\"],\"i\":0,\"len\":10,\"w\":-1,\"o\":-1,\"s\":-1,\"so\":-1,\"dpi\":0}",
            "{\"v\":1,\"in\":[\"pages\"],\"i\":0,\"len\":10,\"w\":-1,\"o\":-1,\"s\":-1,\"so\":-1,\"dpi\":-2}",
            "not json"}) {
            assertRefused("next", token(forged));
        }
        assertRefused("next", "%%%");
    }

    /** Windows waiting to be read are counted; one alone always passes, however large. */
    @Test
    public void testWindowsWaitingToBeReadAreBudgeted() {
        ChunkResource.Budget budget = new ChunkResource.Budget(100);
        assertTrue(budget.charge(500), "nothing else waits");
        assertFalse(budget.charge(1), "over, with one waiting");
        budget.release(500);
        assertTrue(budget.charge(60));
        assertTrue(budget.charge(40));
        assertFalse(budget.charge(1));
        budget.release(40);
        assertTrue(budget.charge(40));
        assertEquals(100, budget.pending());
    }

    /** /pipes and /async take a caller's tuple; neither may carry the window. */
    @Test
    public void testACallersTupleMayNotCarryTheWindow() {
        ParseContext typed = new ParseContext();
        typed.set(ChunkWindow.class, new ChunkWindow());
        ParseContext json = new ParseContext();
        json.setJsonConfig(ChunkWindow.KEY, "{\"input\":\"TEXT\"}");
        for (ParseContext context : new ParseContext[]{typed, json}) {
            FetchEmitTuple tuple = new FetchEmitTuple("id", new FetchKey("f", "k"),
                    new EmitKey("e", "k"), new org.apache.tika.metadata.Metadata(), context);
            assertThrows(BadRequestException.class,
                    () -> PipesParsingHelper.rejectReservedComponentIds(tuple));
        }
        PipesParsingHelper.rejectReservedComponentIds(new FetchEmitTuple("id", new FetchKey("f", "k"),
                new EmitKey("e", "k"), new org.apache.tika.metadata.Metadata(), new ParseContext()));
    }
}
