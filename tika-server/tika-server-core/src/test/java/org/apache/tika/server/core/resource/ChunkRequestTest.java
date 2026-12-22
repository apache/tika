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

import org.apache.tika.mime.MediaType;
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
        assertRefused("maxChunkWords", "10", "overlapWords", "10");
        assertRefused("maxChunkWords", "1000", "overlapWords", "999");
        assertRefused("overlapWords", "500");
        assertRefused("overlapWords", "251");
        assertRefused("segmentSeconds", "10", "segmentOverlap", "10");
        assertRefused("segmentSeconds", "5", "segmentOverlap", "30");
        assertRefused("segmentSeconds", "301");
        assertRefused("inputs", "text,,pages");
        assertRefused("inputs", "");
        assertRefused("input", "text");
        assertRefused("keep", "yes");
        assertRefused("maxBytes", "0");

        ChunkResource.Request ok = new ChunkResource.Request(query("maxChunkWords", "200",
                "overlapWords", "100", "segmentSeconds", "10", "segmentOverlap", "9",
                "inputs", "video, TEXT,video"), CAP);
        assertEquals(List.of("video", "text"), ok.cursor.inputs);
        assertTrue(ok.keep);
    }

    @Test
    public void testDefaultWindowIsWithinTheOperatorsCap() {
        assertEquals(1024 * 1024, new ChunkResource.Request(query(), CAP).maxBytes);
        assertEquals(5000, new ChunkResource.Request(query(), 5000).maxBytes);
        assertThrows(BadRequestException.class,
                () -> new ChunkResource.Request(query("maxBytes", "5001"), 5000));
    }

    @Test
    public void testPointerIsHeldToAFirstRequestsRules() {
        ChunkResource.Request first = new ChunkResource.Request(query("maxChunkWords", "60",
                "overlapWords", "10", "dpi", "72", "imageFormat", "jpeg"), CAP);
        first.cursor.length = 1234;
        String next = first.cursor.encode();
        ChunkResource.Cursor back = new ChunkResource.Request(query("next", next), CAP).cursor;
        assertEquals(first.cursor.inputs, back.inputs);
        assertEquals(60, back.maxChunkWords);
        assertEquals(72, back.dpi);
        assertEquals("JPEG", back.imageFormat);
        assertEquals(1234, back.length);

        // a setting beside the pointer would be silently ignored: say so
        assertRefused("next", next, "maxChunkWords", "5");
        assertRefused("next", next, "inputs", "text");

        String base = "\"v\":1,\"in\":[\"text\"],\"i\":0,\"len\":10";
        String unset = ",\"w\":-1,\"o\":-1,\"s\":-1,\"so\":-1,\"dpi\":-1";
        new ChunkResource.Request(query("next", token("{" + base + unset + "}")), CAP);
        for (String forged : new String[]{
            "{" + base + ",\"w\":0,\"o\":-1,\"s\":-1,\"so\":-1,\"dpi\":-1}",
            "{" + base + ",\"w\":-1,\"o\":-1,\"s\":0,\"so\":-1,\"dpi\":-1}",
            "{" + base + ",\"w\":-1,\"o\":-1,\"s\":-1,\"so\":-1,\"dpi\":0}",
            "{" + base + ",\"w\":10,\"o\":10,\"s\":-1,\"so\":-1,\"dpi\":-1}",
            "{" + base + ",\"w\":-1,\"o\":400,\"s\":-1,\"so\":-1,\"dpi\":-1}",
            "{" + base + ",\"w\":-1,\"o\":-1,\"s\":5,\"so\":5,\"dpi\":-1}",
            "{" + base + ",\"w\":-1,\"o\":-1,\"s\":-1,\"so\":-1,\"dpi\":-2}",
            "{" + base + ",\"w\":\"60\",\"o\":-1,\"s\":-1,\"so\":-1,\"dpi\":-1}",
            "{" + base + ",\"w\":1.5,\"o\":-1,\"s\":-1,\"so\":-1,\"dpi\":-1}",
            "{" + base + "}",
            "{\"v\":1,\"in\":[\"text\"],\"i\":-1,\"len\":10" + unset + "}",
            "{\"v\":1,\"in\":[\"text\"],\"i\":0,\"len\":-1" + unset + "}",
            "{\"v\":1,\"in\":[\"text\",\"text\"],\"i\":0,\"len\":10" + unset + "}",
            "{\"v\":1,\"in\":[],\"i\":0,\"len\":10" + unset + "}",
            "{\"v\":2,\"in\":[\"text\"],\"i\":0,\"len\":10" + unset + "}",
            "not json"}) {
            assertRefused("next", token(forged));
        }
        assertRefused("next", "%%%");
    }

    /** A type rules an input out only when no parser of that type could yield it. */
    @Test
    public void testInputsAreDroppedByWhatTheTypeCannotYield() {
        assertEquals(List.of("text", "pages", "images"), pruned("application/pdf"));
        // a PDF its parser relabelled still renders pages
        assertEquals(List.of("text", "pages", "images"), pruned("application/illustrator"));
        assertEquals(List.of("text", "pages", "images"),
                pruned("application/vnd.openxmlformats-officedocument.wordprocessingml.document"));
        assertEquals(List.of("text", "images", "audio", "video"), pruned("video/mp4"));
        assertEquals(List.of("text", "images"), pruned("image/png"));
        assertEquals(List.of("text", "images"), pruned("text/plain; charset=UTF-8"));
    }

    private static List<String> pruned(String type) {
        ChunkResource.Cursor cursor = new ChunkResource.Request(query(), CAP).cursor;
        cursor.prune(MediaType.parse(type));
        return cursor.inputs;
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
