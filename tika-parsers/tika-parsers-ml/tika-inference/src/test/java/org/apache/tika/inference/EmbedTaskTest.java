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

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import org.apache.tika.exception.TikaConfigException;
import org.apache.tika.exception.TikaException;
import org.apache.tika.exception.TikaTimeoutException;
import org.apache.tika.http.HttpStatusException;
import org.apache.tika.http.TikaTestHttpServer;
import org.apache.tika.inference.locator.PaginatedLocator;
import org.apache.tika.metadata.Metadata;
import org.apache.tika.metadata.TikaCoreProperties;
import org.apache.tika.metadata.TikaPagedText;
import org.apache.tika.metadata.writelimiter.MetadataWriteLimiter;
import org.apache.tika.mime.MediaType;
import org.apache.tika.parser.ParseContext;
import org.apache.tika.parser.inference.Engine;
import org.apache.tika.parser.inference.InferenceBinding;
import org.apache.tika.parser.inference.InferenceUnit;
import org.apache.tika.parser.inference.InputKind;

public class EmbedTaskTest {

    private static final ObjectMapper MAPPER = new ObjectMapper();
    private TikaTestHttpServer server;
    private OpenAIEmbeddingEngine engine;

    @BeforeEach
    void setUp() throws Exception {
        server = new TikaTestHttpServer();
        engine = new OpenAIEmbeddingEngine();
        engine.setBaseUrl(server.url());
        engine.setModel("clip");
        engine.setMaxBatchSize(2);
        // the queued responses are answered in request order
        engine.setMaxConcurrentRequests(1);
        engine.initialize();
    }

    @AfterEach
    void tearDown() throws Exception {
        engine.close();
        server.shutdown();
    }

    private static String response(int... dims) {
        StringBuilder sb = new StringBuilder("{\"data\":[");
        for (int i = 0; i < dims.length; i++) {
            // out of order on purpose: the task must place by index
            int index = dims.length - 1 - i;
            sb.append(i > 0 ? "," : "").append("{\"index\":").append(index)
                    .append(",\"embedding\":[").append(index).append(".0,0.5]}");
        }
        return sb.append("]}").toString();
    }

    @TempDir
    Path tmp;

    private InferenceUnit unit(Metadata parent, String name, String page) throws Exception {
        Metadata target = new Metadata();
        target.set(TikaCoreProperties.EMBEDDED_RESOURCE_TYPE, "INLINE");
        target.set(TikaCoreProperties.EMBEDDED_ID_PATH, "/" + name);
        target.set(TikaCoreProperties.RESOURCE_NAME_KEY, name + ".png");
        if (page != null) {
            target.set(TikaPagedText.PAGE_NUMBER, page);
        }
        Path file = Files.createTempFile(tmp, name, ".png");
        Files.write(file, name.getBytes(StandardCharsets.UTF_8));
        return new InferenceUnit(InputKind.IMAGES, MediaType.image("png"), target, parent, file);
    }

    private static InferenceBinding binding() {
        return InferenceBinding.builder("pics", "clip", InputKind.IMAGES).build();
    }

    @Test
    public void testBatchesByEngineSizeAndPlacesByIndex() throws Exception {
        server.enqueue(new TikaTestHttpServer.MockResponse(200, response(0, 1)));
        server.enqueue(new TikaTestHttpServer.MockResponse(200, response(0)));
        Metadata parent = new Metadata();
        List<InferenceUnit> units = List.of(unit(parent, "a", "1"), unit(parent, "b", null),
                unit(parent, "c", null));

        new EmbedTask().run(binding(), units, engine, new ParseContext());

        assertEquals(2, server.getRequestCount(), "three units, batch size two");
        JsonNode first = MAPPER.readTree(server.takeRequest().body());
        assertEquals("clip", first.get("model").asText());
        assertEquals(2, first.get("input").size());
        assertEquals("data:image/png;base64,YQ==", first.get("input").get(0).get("image").asText());

        List<Chunk> chunks = ChunkSerializer.fromJson(parent.get(TikaCoreProperties.TIKA_CHUNKS));
        assertEquals(3, chunks.size());
        assertEquals(0.0f, chunks.get(0).getVector()[0], "unit a got index 0 despite the order");
        assertEquals(1.0f, chunks.get(1).getVector()[0]);
        assertEquals(1, chunks.get(0).getLocators().getPaginated().get(0).getPage());
        assertEquals("a.png", chunks.get(0).getLocators().getEmbedded().get(0).getName());
        assertEquals("/c", chunks.get(2).getLocators().getEmbedded().get(0).getIdPath());
        for (InferenceUnit unit : units) {
            assertNull(unit.getTarget().get(TikaCoreProperties.TIKA_CHUNKS), "moved to the parent");
        }
    }

    /** Each write re-serializes the field, so a destination is written once, not once per unit. */
    @Test
    public void testOneWritePerDestination() throws Exception {
        server.enqueue(new TikaTestHttpServer.MockResponse(200, response(0, 1)));
        server.enqueue(new TikaTestHttpServer.MockResponse(200, response(0, 1)));
        server.enqueue(new TikaTestHttpServer.MockResponse(200, response(0)));
        int[] parentWrites = new int[1];
        int[] otherWrites = new int[1];
        Metadata parent = new Metadata(countingChunkWrites(parentWrites));
        Metadata other = new Metadata(countingChunkWrites(otherWrites));
        List<InferenceUnit> units = List.of(unit(parent, "a", null), unit(other, "b", null),
                unit(parent, "c", null), unit(parent, "d", null), unit(other, "e", null));

        new EmbedTask().run(binding(), units, engine, new ParseContext());

        assertEquals(3, server.getRequestCount());
        assertEquals(1, parentWrites[0]);
        assertEquals(1, otherWrites[0]);
        List<Chunk> chunks = ChunkSerializer.fromJson(parent.get(TikaCoreProperties.TIKA_CHUNKS));
        assertEquals(3, chunks.size());
        assertEquals("/a", chunks.get(0).getLocators().getEmbedded().get(0).getIdPath());
        assertEquals("/c", chunks.get(1).getLocators().getEmbedded().get(0).getIdPath());
        assertEquals("/d", chunks.get(2).getLocators().getEmbedded().get(0).getIdPath());
        assertEquals(2, ChunkSerializer.fromJson(other.get(TikaCoreProperties.TIKA_CHUNKS)).size());
    }

    private static MetadataWriteLimiter countingChunkWrites(int[] count) {
        return new MetadataWriteLimiter() {
            @Override
            public void add(String field, String value, Map<String, String[]> data) {
                String[] values = data.get(field);
                if (values == null) {
                    set(field, value, data);
                    return;
                }
                String[] appended = Arrays.copyOf(values, values.length + 1);
                appended[values.length] = value;
                data.put(field, appended);
            }

            @Override
            public void set(String field, String value, Map<String, String[]> data) {
                if (TikaCoreProperties.TIKA_CHUNKS.getName().equals(field)) {
                    count[0]++;
                }
                data.put(field, new String[]{value});
            }
        };
    }

    @Test
    public void testNoParentKeepsTheChunk() throws Exception {
        server.enqueue(new TikaTestHttpServer.MockResponse(200, response(0)));
        InferenceUnit unit = unit(null, "solo", null);
        new EmbedTask().run(binding(), List.of(unit), engine, new ParseContext());
        assertEquals(1, ChunkSerializer.fromJson(
                unit.getTarget().get(TikaCoreProperties.TIKA_CHUNKS)).size());
    }

    /** A page unit lands on its own document with the page as its locator. */
    @Test
    public void testPageUnitsCarryThePage() throws Exception {
        server.enqueue(new TikaTestHttpServer.MockResponse(200, response(0, 1)));
        Metadata pdf = new Metadata();
        pdf.set(TikaCoreProperties.EMBEDDED_ID_PATH, "/1");
        pdf.set(TikaCoreProperties.EMBEDDED_RESOURCE_TYPE, "ATTACHMENT");
        Path p1 = Files.createTempFile(tmp, "p1", ".png");
        Path p2 = Files.createTempFile(tmp, "p2", ".png");
        Files.write(p1, "one".getBytes(StandardCharsets.UTF_8));
        Files.write(p2, "two".getBytes(StandardCharsets.UTF_8));
        InferenceBinding pages = InferenceBinding.builder("pages", "clip", InputKind.PAGES).build();
        EmbedTask task = new EmbedTask();
        task.validate(pages, engine);
        task.run(pages, List.of(
                new InferenceUnit(InputKind.PAGES, MediaType.image("png"), pdf, new Metadata(), p1, 3),
                new InferenceUnit(InputKind.PAGES, MediaType.image("png"), pdf, new Metadata(), p2, 4)),
                engine, new ParseContext());
        List<Chunk> chunks = ChunkSerializer.fromJson(pdf.get(TikaCoreProperties.TIKA_CHUNKS));
        assertEquals(2, chunks.size());
        assertEquals(3, chunks.get(0).getLocators().getPaginated().get(0).getPage());
        assertEquals(4, chunks.get(1).getLocators().getPaginated().get(0).getPage());
        assertNull(chunks.get(0).getLocators().getEmbedded(), "the pdf keeps its own pages");
    }

    /** Text units are chunked, batched across documents, and land on their own document. */
    @Test
    public void testTextChunksBatchAcrossDocuments() throws Exception {
        engine.setMaxBatchSize(3);
        server.enqueue(new TikaTestHttpServer.MockResponse(200, response(0, 1, 2)));
        server.enqueue(new TikaTestHttpServer.MockResponse(200, response(0)));
        Metadata parent = new Metadata();
        Metadata attachment = new Metadata();
        attachment.set(TikaCoreProperties.EMBEDDED_RESOURCE_TYPE, "ATTACHMENT");
        attachment.set(TikaCoreProperties.EMBEDDED_ID_PATH, "/1");
        InferenceBinding text = InferenceBinding.builder("text-vectors", "clip", InputKind.TEXT)
                .chunker(new MarkdownChunker(10, 0)).build();
        EmbedTask task = new EmbedTask();
        task.validate(text, engine);
        // "one two" and "three" from the parent, "four five" and "six" from the attachment
        task.run(text, List.of(
                new InferenceUnit(MediaType.TEXT_PLAIN, parent, null, "one two\n\nthree"),
                new InferenceUnit(MediaType.TEXT_PLAIN, attachment, parent, "four five\n\nsix")),
                engine, new ParseContext());

        assertEquals(2, server.getRequestCount(), "four chunks in batches of three");
        JsonNode first = MAPPER.readTree(server.takeRequest().body()).get("input");
        assertEquals(List.of("one two", "three", "four five"),
                List.of(first.get(0).asText(), first.get(1).asText(), first.get(2).asText()),
                "a request holds the parent's last chunk and the attachment's first");
        List<Chunk> parentChunks = ChunkSerializer.fromJson(
                parent.get(TikaCoreProperties.TIKA_CHUNKS));
        List<Chunk> attachmentChunks = ChunkSerializer.fromJson(
                attachment.get(TikaCoreProperties.TIKA_CHUNKS));
        assertEquals(2, parentChunks.size());
        assertEquals(2, attachmentChunks.size(), "an attachment keeps its own text vectors");
        assertEquals("three", parentChunks.get(1).getText());
        assertEquals(9, parentChunks.get(1).getLocators().getText().get(0).getStartOffset());
        assertEquals("text-vectors", parentChunks.get(0).getProducer());
        assertEquals(2.0f, attachmentChunks.get(0).getVector()[0], "placed by index");
        assertEquals(0.0f, attachmentChunks.get(1).getVector()[0], "second request, index 0");
    }

    /** A text chunk names the pages its text is on, and the engine does not see the markers. */
    @Test
    public void testTextChunksCarryTheirPages() throws Exception {
        engine.setMaxBatchSize(3);
        server.enqueue(new TikaTestHttpServer.MockResponse(200, response(0, 1, 2)));
        server.enqueue(new TikaTestHttpServer.MockResponse(200, response(0)));
        String content = "<!-- page 1 -->\n\none\n\n<!-- page 2 -->\n\ntwo\n\n"
                + "<!-- page 3 -->\n\nthree";
        EmbedTask task = new EmbedTask();

        // a chunk ends where a page does: a chunk a page
        Metadata doc = new Metadata();
        InferenceBinding text = InferenceBinding.builder("text-vectors", "clip", InputKind.TEXT)
                .chunker(new MarkdownChunker(1000, 0)).build();
        task.validate(text, engine);
        task.run(text, List.of(new InferenceUnit(MediaType.TEXT_PLAIN, doc, null, content)),
                engine, new ParseContext());
        JsonNode input = MAPPER.readTree(server.takeRequest().body()).get("input");
        assertEquals(List.of("one", "two", "three"),
                List.of(input.get(0).asText(), input.get(1).asText(), input.get(2).asText()),
                "the engine does not see the markers");
        List<Chunk> chunks = ChunkSerializer.fromJson(doc.get(TikaCoreProperties.TIKA_CHUNKS));
        assertEquals(3, chunks.size());
        for (int i = 0; i < 3; i++) {
            assertEquals(1, chunks.get(i).getLocators().getPaginated().size());
            assertEquals(i + 1, chunks.get(i).getLocators().getPaginated().get(0).getPage());
        }
        assertEquals("two", chunks.get(1).getText());
        assertEquals("<!-- page 2 -->\n\ntwo", content.substring(
                chunks.get(1).getStartOffset(), chunks.get(1).getEndOffset()),
                "offsets are into the stored content");

        // splitOnPages off: one chunk, which names every page it has text of
        doc = new Metadata();
        MarkdownChunker acrossPages = new MarkdownChunker(1000, 0);
        acrossPages.setSplitOnPages(false);
        text = InferenceBinding.builder("text-vectors", "clip", InputKind.TEXT)
                .chunker(acrossPages).build();
        task.run(text, List.of(new InferenceUnit(MediaType.TEXT_PLAIN, doc, null, content)),
                engine, new ParseContext());
        chunks = ChunkSerializer.fromJson(doc.get(TikaCoreProperties.TIKA_CHUNKS));
        assertEquals(1, chunks.size());
        assertEquals("one\n\ntwo\n\nthree", chunks.get(0).getText());
        List<Integer> pages = new ArrayList<>();
        for (PaginatedLocator page : chunks.get(0).getLocators().getPaginated()) {
            pages.add(page.getPage());
        }
        assertEquals(List.of(1, 2, 3), pages);
    }

    /** A code block cut across chunks on a page: fenced, the page named, no marker sent. */
    @Test
    public void testCutCodeBlockOnAPage() throws Exception {
        String md = "<!-- page 4 -->\n\n```\n" + "line of code <b>\n".repeat(6) + "```";
        MarkdownChunker chunker = new MarkdownChunker(60, 0);
        int count = chunker.chunk(md).size();
        assertTrue(count > 1, "chunks: " + count);
        engine.setMaxBatchSize(count);
        int[] indexes = new int[count];
        Arrays.setAll(indexes, i -> i);
        server.enqueue(new TikaTestHttpServer.MockResponse(200, response(indexes)));
        Metadata metadata = new Metadata();
        InferenceBinding text = InferenceBinding.builder("text-vectors", "clip", InputKind.TEXT)
                .chunker(chunker).build();
        EmbedTask task = new EmbedTask();
        task.validate(text, engine);
        task.run(text, List.of(new InferenceUnit(MediaType.TEXT_PLAIN, metadata, null, md)),
                engine, new ParseContext());

        JsonNode sent = MAPPER.readTree(server.takeRequest().body()).get("input");
        List<Chunk> stored = ChunkSerializer.fromJson(metadata.get(TikaCoreProperties.TIKA_CHUNKS));
        assertEquals(count, sent.size());
        assertEquals(count, stored.size());
        for (int i = 0; i < count; i++) {
            String chunkText = stored.get(i).getText();
            assertEquals(sent.get(i).asText(), chunkText);
            assertTrue(chunkText.startsWith("```\n") && chunkText.endsWith("\n```"), chunkText);
            assertEquals(1, stored.get(i).getLocators().getPaginated().size(), chunkText);
            assertEquals(4, stored.get(i).getLocators().getPaginated().get(0).getPage());
        }
    }

    /** A code block cut across chunks is sent, and stored, closed and opened again. */
    @Test
    public void testCutCodeBlockIsSentAndStoredAsCode() throws Exception {
        String md = "```\n" + "line of code <b>\n".repeat(6) + "```";
        MarkdownChunker chunker = new MarkdownChunker(60, 0);
        int count = chunker.chunk(md).size();
        assertTrue(count > 1, "chunks: " + count);
        engine.setMaxBatchSize(count);
        int[] indexes = new int[count];
        Arrays.setAll(indexes, i -> i);
        server.enqueue(new TikaTestHttpServer.MockResponse(200, response(indexes)));
        Metadata metadata = new Metadata();
        InferenceBinding text = InferenceBinding.builder("text-vectors", "clip", InputKind.TEXT)
                .chunker(chunker).build();
        EmbedTask task = new EmbedTask();
        task.validate(text, engine);
        task.run(text, List.of(new InferenceUnit(MediaType.TEXT_PLAIN, metadata, null, md)),
                engine, new ParseContext());

        JsonNode sent = MAPPER.readTree(server.takeRequest().body()).get("input");
        List<Chunk> stored = ChunkSerializer.fromJson(metadata.get(TikaCoreProperties.TIKA_CHUNKS));
        assertEquals(count, sent.size());
        assertEquals(count, stored.size());
        for (int i = 0; i < count; i++) {
            Chunk chunk = stored.get(i);
            assertEquals(sent.get(i).asText(), chunk.getText());
            assertTrue(chunk.getText().startsWith("```\n") && chunk.getText().endsWith("\n```"),
                    chunk.getText());
            // the offsets are the document's: the chunk's text has a fence more than they do
            String source = md.substring(chunk.getStartOffset(), chunk.getEndOffset());
            assertTrue(chunk.getText().contains(source), chunk.getText());
            assertTrue(chunk.getText().length() > source.length(), chunk.getText());
        }
    }

    /** Without a chunker the whole text is one chunk; maxChunks caps the list. */
    @Test
    public void testTextWithoutChunkerAndBudget() throws Exception {
        server.enqueue(new TikaTestHttpServer.MockResponse(200, response(0)));
        Metadata a = new Metadata();
        Metadata b = new Metadata();
        InferenceBinding text = InferenceBinding.builder("t", "clip", InputKind.TEXT)
                .maxChunks(1).build();
        new EmbedTask().run(text, List.of(
                new InferenceUnit(MediaType.TEXT_PLAIN, a, null, "whole document"),
                new InferenceUnit(MediaType.TEXT_PLAIN, b, null, "dropped")),
                engine, new ParseContext());
        assertEquals(1, server.getRequestCount());
        assertEquals("whole document", ChunkSerializer.fromJson(
                a.get(TikaCoreProperties.TIKA_CHUNKS)).get(0).getText());
        assertNull(b.get(TikaCoreProperties.TIKA_CHUNKS), "over maxChunks");
        assertEquals("inference binding t over maxChunks: skipped 1 chunks",
                b.get(TikaCoreProperties.TIKA_META_EXCEPTION_WARNING));
        assertNull(a.get(TikaCoreProperties.TIKA_META_EXCEPTION_WARNING));
    }

    /** Chunks of ten characters, so "one two\n\nthree\n\nfour five" is three. */
    private static InferenceBinding textBinding() {
        return InferenceBinding.builder("text-vectors", "clip", InputKind.TEXT)
                .chunker(new MarkdownChunker(10, 0)).build();
    }

    @Test
    public void testTextRejectedBatchOfOneDocumentIsNotResent() throws Exception {
        server.enqueue(new TikaTestHttpServer.MockResponse(400, "{\"error\":\"too long\"}"));
        Metadata parent = new Metadata();
        assertThrows(TikaException.class, () -> new EmbedTask().run(textBinding(),
                List.of(new InferenceUnit(MediaType.TEXT_PLAIN, parent, null, "one two\n\nthree")),
                engine, new ParseContext()));
        assertEquals(1, server.getRequestCount(), "the same request is not sent twice");
    }

    @Test
    public void testTextDroppedConnectionKeepsWhatWasEmbedded() throws Exception {
        engine.setMaxRetries(0);
        engine.initialize();
        server.enqueue(new TikaTestHttpServer.MockResponse(200, response(0, 1)));
        server.enqueue(TikaTestHttpServer.MockResponse.dropConnection());
        Metadata parent = new Metadata();
        assertThrows(IOException.class, () -> new EmbedTask().run(textBinding(),
                List.of(new InferenceUnit(MediaType.TEXT_PLAIN, parent, null,
                        "one two\n\nthree\n\nfour five")),
                engine, new ParseContext()));
        assertEquals(2, ChunkSerializer.fromJson(parent.get(TikaCoreProperties.TIKA_CHUNKS)).size(),
                "the first batch is written before the failure propagates");
    }

    @Test
    public void testTextTimeoutStopsTheTask() throws Exception {
        engine.setTimeoutMillis(200);
        server.enqueue(new TikaTestHttpServer.MockResponse(200, response(0, 1)));
        server.enqueue(new TikaTestHttpServer.MockResponse(200, response(0, 1), 1500));
        server.enqueue(new TikaTestHttpServer.MockResponse(200, response(0, 1)));
        Metadata parent = new Metadata();
        Metadata attachment = new Metadata();
        // the second request spans both documents, so a rejection would be retried per document
        assertThrows(TikaTimeoutException.class, () -> new EmbedTask().run(textBinding(), List.of(
                new InferenceUnit(MediaType.TEXT_PLAIN, parent, null,
                        "one two\n\nthree\n\nfour five"),
                new InferenceUnit(MediaType.TEXT_PLAIN, attachment, parent,
                        "six\n\nseven\n\neight")),
                engine, new ParseContext()));
        assertEquals(2, server.getRequestCount(), "nothing is sent after the timeout");
        assertEquals(2, ChunkSerializer.fromJson(parent.get(TikaCoreProperties.TIKA_CHUNKS)).size(),
                "the first batch is written before the failure propagates");
    }

    @Test
    public void testImageTimeoutStopsTheTask() throws Exception {
        engine.setTimeoutMillis(200);
        server.enqueue(new TikaTestHttpServer.MockResponse(200, response(0, 1), 1500));
        Metadata parent = new Metadata();
        assertThrows(TikaTimeoutException.class, () -> new EmbedTask().run(binding(),
                List.of(unit(parent, "a", null), unit(parent, "b", null)), engine,
                new ParseContext()));
        assertEquals(1, server.getRequestCount(), "a timed-out batch is not retried singly");
    }

    @Test
    public void testValidateRejectsANonEmbeddingEngine() {
        assertThrows(TikaConfigException.class,
                () -> new EmbedTask().validate(binding(), new Engine() { }));
        InferenceBinding media = InferenceBinding.builder("clips", "clip", InputKind.MEDIA).build();
        TikaConfigException e = assertThrows(TikaConfigException.class,
                () -> new EmbedTask().validate(media, engine));
        assertTrue(e.getMessage().contains("does not embed audio or video"), e.getMessage());
    }

    @Test
    public void testDuplicateIndexIsRejected() throws Exception {
        server.enqueue(new TikaTestHttpServer.MockResponse(200,
                "{\"data\":[{\"index\":0,\"embedding\":[1.0]},{\"index\":0,\"embedding\":[2.0]}]}"));
        Metadata parent = new Metadata();
        assertThrows(org.apache.tika.exception.TikaException.class, () -> new EmbedTask().run(
                binding(), List.of(unit(parent, "a", null), unit(parent, "b", null)), engine,
                new ParseContext()));
    }

    @Test
    public void testFailedBatchRetriesUnitsSingly() throws Exception {
        server.enqueue(new TikaTestHttpServer.MockResponse(400, "{\"error\":\"bad image\"}"));
        server.enqueue(new TikaTestHttpServer.MockResponse(200, response(0)));
        server.enqueue(new TikaTestHttpServer.MockResponse(400, "{\"error\":\"bad image\"}"));
        Metadata parent = new Metadata();
        List<InferenceUnit> units = List.of(unit(parent, "good", null), unit(parent, "bad", null));
        assertThrows(org.apache.tika.exception.TikaException.class,
                () -> new EmbedTask().run(binding(), units, engine, new ParseContext()),
                "the failure is still reported");
        assertEquals(3, server.getRequestCount(), "one batch, then one request per unit");
        assertEquals(1, ChunkSerializer.fromJson(parent.get(TikaCoreProperties.TIKA_CHUNKS)).size(),
                "the good unit keeps its vector");
    }

    @Test
    public void testFailureKeepsWhatWasEmbedded() throws Exception {
        server.enqueue(new TikaTestHttpServer.MockResponse(200, response(0, 1)));
        server.enqueue(new TikaTestHttpServer.MockResponse(200, response(0)));
        Metadata parent = new Metadata();
        List<InferenceUnit> units = List.of(unit(parent, "a", null), unit(parent, "b", null),
                unit(parent, "c", "not-a-page"));
        assertThrows(NumberFormatException.class,
                () -> new EmbedTask().run(binding(), units, engine, new ParseContext()));
        assertEquals(2, ChunkSerializer.fromJson(parent.get(TikaCoreProperties.TIKA_CHUNKS)).size(),
                "the first batch is written before the failure propagates");
    }

    @Test
    public void testResponseCountMustMatch() throws Exception {
        server.enqueue(new TikaTestHttpServer.MockResponse(200, response(0)));
        Metadata parent = new Metadata();
        assertThrows(org.apache.tika.exception.TikaException.class, () -> new EmbedTask().run(
                binding(), List.of(unit(parent, "a", null), unit(parent, "b", null)), engine,
                new ParseContext()));
    }

    /** One image per request; the vector is the first byte of the image. */
    private abstract static class OneByOneEngine implements EmbeddingEngine {
        private final int concurrent;
        final AtomicInteger calls = new AtomicInteger();

        OneByOneEngine(int concurrent) {
            this.concurrent = concurrent;
        }

        abstract void before(char image) throws IOException, TikaException;

        @Override
        public List<float[]> embedImages(List<byte[]> images, List<String> mimeTypes,
                                         ParseContext context) throws IOException, TikaException {
            calls.incrementAndGet();
            before((char) images.get(0)[0]);
            return List.of(new float[]{images.get(0)[0]});
        }

        @Override
        public List<float[]> embedTexts(List<String> texts, ParseContext context) {
            throw new UnsupportedOperationException();
        }

        @Override
        public int getMaxBatchSize() {
            return 1;
        }

        @Override
        public int getMaxConcurrentRequests() {
            return concurrent;
        }
    }

    private List<InferenceUnit> units(Metadata parent, String names) throws Exception {
        List<InferenceUnit> units = new ArrayList<>();
        for (char c : names.toCharArray()) {
            units.add(unit(parent, String.valueOf(c), null));
        }
        return units;
    }

    @Test
    public void testConcurrentRequestsKeepBatchOrder() throws Exception {
        CountDownLatch four = new CountDownLatch(4);
        AtomicInteger inFlight = new AtomicInteger();
        AtomicInteger most = new AtomicInteger();
        OneByOneEngine fake = new OneByOneEngine(4) {
            @Override
            void before(char image) throws IOException {
                most.accumulateAndGet(inFlight.incrementAndGet(), Math::max);
                try {
                    four.countDown();
                    // passes only with four requests in flight at once
                    if (!four.await(10, TimeUnit.SECONDS)) {
                        throw new IOException("never four in flight");
                    }
                    // earlier batches answer later
                    Thread.sleep(('h' - image) * 10L);
                } catch (InterruptedException e) {
                    throw new IOException(e);
                } finally {
                    inFlight.decrementAndGet();
                }
            }
        };
        Metadata parent = new Metadata();
        new EmbedTask().run(binding(), units(parent, "abcdefgh"), fake, new ParseContext());
        assertEquals(4, most.get(), "never more than maxConcurrentRequests in flight");
        List<Chunk> chunks = ChunkSerializer.fromJson(parent.get(TikaCoreProperties.TIKA_CHUNKS));
        StringBuilder order = new StringBuilder();
        for (Chunk chunk : chunks) {
            order.append((char) chunk.getVector()[0]);
        }
        assertEquals("abcdefgh", order.toString(), "chunks are written in unit order");
    }

    @Test
    public void testConcurrentFailureStopsTheTaskAndKeepsWhatWasInFlight() throws Exception {
        CountDownLatch bothIn = new CountDownLatch(2);
        OneByOneEngine fake = new OneByOneEngine(2) {
            @Override
            void before(char image) throws IOException {
                try {
                    bothIn.countDown();
                    bothIn.await(10, TimeUnit.SECONDS);
                    if (image == 'a') {
                        throw new IOException("connection dropped");
                    }
                    Thread.sleep(500);
                } catch (InterruptedException e) {
                    throw new IOException(e);
                }
            }
        };
        Metadata parent = new Metadata();
        List<InferenceUnit> units = units(parent, "abcdefgh");
        assertThrows(IOException.class,
                () -> new EmbedTask().run(binding(), units, fake, new ParseContext()));
        assertEquals(2, fake.calls.get(), "no batch starts after the failure");
        List<Chunk> chunks = ChunkSerializer.fromJson(parent.get(TikaCoreProperties.TIKA_CHUNKS));
        assertEquals(1, chunks.size(), "the request in flight keeps its vector");
        assertEquals('b', (char) chunks.get(0).getVector()[0]);
    }

    @Test
    public void testConcurrentRejectionsAreRetriedAndReported() throws Exception {
        OneByOneEngine fake = new OneByOneEngine(3) {
            @Override
            void before(char image) throws TikaException {
                if (image == 'c') {
                    throw new TikaException("bad image");
                }
            }
        };
        Metadata parent = new Metadata();
        List<InferenceUnit> units = units(parent, "abcdef");
        assertThrows(TikaException.class,
                () -> new EmbedTask().run(binding(), units, fake, new ParseContext()));
        assertEquals(6, fake.calls.get(), "a batch of one is not resent, and the rest still run");
        assertEquals(5, ChunkSerializer.fromJson(parent.get(TikaCoreProperties.TIKA_CHUNKS)).size());
    }

    @Test
    public void testInterruptJoinsTheWorkersAndKeepsWhatWasEmbedded() throws Exception {
        Thread caller = Thread.currentThread();
        AtomicBoolean workerDone = new AtomicBoolean();
        CountDownLatch aRead = new CountDownLatch(1);
        OneByOneEngine fake = new OneByOneEngine(2) {
            @Override
            void before(char image) throws IOException {
                if (image == 'a') {
                    aRead.countDown();
                }
                if (image != 'b') {
                    return;
                }
                try {
                    // a's bytes are read: the interrupt cannot fail it
                    aRead.await();
                    caller.interrupt();
                    new CountDownLatch(1).await();
                } catch (InterruptedException e) {
                    try {
                        // still unwinding when an unjoined caller would have returned
                        Thread.sleep(300);
                    } catch (InterruptedException ignored) {
                        // done either way
                    }
                    workerDone.set(true);
                    throw new IOException("interrupted", e);
                }
            }
        };
        Metadata parent = new Metadata();
        List<InferenceUnit> units = units(parent, "abcd");
        try {
            assertThrows(IOException.class,
                    () -> new EmbedTask().run(binding(), units, fake, new ParseContext()));
            assertTrue(workerDone.get(), "no worker outlives the task");
            assertTrue(Thread.currentThread().isInterrupted(), "the interrupt is the caller's to see");
        } finally {
            Thread.interrupted();
        }
        StringBuilder written = new StringBuilder();
        for (Chunk chunk : ChunkSerializer.fromJson(parent.get(TikaCoreProperties.TIKA_CHUNKS))) {
            written.append((char) chunk.getVector()[0]);
        }
        assertTrue(written.indexOf("a") == 0 && written.indexOf("b") < 0, written.toString());
    }

    /** Answers each request with the next status; 200 gives one vector per image. */
    private static final class StatusEngine implements EmbeddingEngine {
        private final int[] statuses;
        final List<Integer> sizes = new ArrayList<>();

        StatusEngine(int... statuses) {
            this.statuses = statuses;
        }

        @Override
        public List<float[]> embedImages(List<byte[]> images, List<String> mimeTypes,
                                         ParseContext context) throws TikaException {
            int status = statuses[sizes.size()];
            sizes.add(images.size());
            if (status != 200) {
                throw new HttpStatusException(status, "HTTP " + status);
            }
            List<float[]> vectors = new ArrayList<>();
            for (byte[] image : images) {
                vectors.add(new float[]{image[0]});
            }
            return vectors;
        }

        @Override
        public List<float[]> embedTexts(List<String> texts, ParseContext context) {
            throw new UnsupportedOperationException();
        }

        @Override
        public int getMaxBatchSize() {
            return 3;
        }
    }

    /** The busy rule is the task's: an engine only has to let the client's exception through. */
    @Test
    public void testAnyEngineAnsweringBusyStopsTheTask() throws Exception {
        for (int busy : new int[]{429, 503}) {
            StatusEngine fake = new StatusEngine(busy);
            Metadata parent = new Metadata();
            List<InferenceUnit> units = units(parent, "abc");
            IOException e = assertThrows(IOException.class,
                    () -> new EmbedTask().run(binding(), units, fake, new ParseContext()));
            assertEquals("the engine is busy: HTTP " + busy, e.getMessage());
            assertEquals(List.of(3), fake.sizes, "nothing is resent");
            assertNull(parent.get(TikaCoreProperties.TIKA_CHUNKS));
        }
    }

    /** Busy on a single resend stops the rest of them; what came back before it is kept. */
    @Test
    public void testBusyOnASingleResendStopsTheRest() throws Exception {
        StatusEngine fake = new StatusEngine(400, 200, 503);
        Metadata parent = new Metadata();
        List<InferenceUnit> units = units(parent, "abc");
        assertThrows(IOException.class,
                () -> new EmbedTask().run(binding(), units, fake, new ParseContext()));
        assertEquals(List.of(3, 1, 1), fake.sizes, "c is not sent");
        List<Chunk> chunks = ChunkSerializer.fromJson(parent.get(TikaCoreProperties.TIKA_CHUNKS));
        assertEquals(1, chunks.size());
        assertEquals('a', (char) chunks.get(0).getVector()[0]);
    }

    /** Any other status is the request's fault: each item gets its own try. */
    @Test
    public void testAnyEngineOtherStatusIsResentSingly() throws Exception {
        for (int status : new int[]{400, 500, 502, 504}) {
            StatusEngine fake = new StatusEngine(status, 200, status, 200);
            Metadata parent = new Metadata();
            List<InferenceUnit> units = units(parent, "abc");
            HttpStatusException e = assertThrows(HttpStatusException.class,
                    () -> new EmbedTask().run(binding(), units, fake, new ParseContext()));
            assertEquals(status, e.getStatus());
            assertEquals(List.of(3, 1, 1, 1), fake.sizes);
            assertEquals(2, ChunkSerializer.fromJson(parent.get(TikaCoreProperties.TIKA_CHUNKS)).size());
        }
    }

    @Test
    public void testBusyEngineStopsTheTaskWithoutSingleRetries() throws Exception {
        engine.setMaxRetries(0);
        engine.initialize();
        server.enqueue(new TikaTestHttpServer.MockResponse(429, "{}"));
        Metadata parent = new Metadata();
        List<InferenceUnit> units = units(parent, "ab");
        assertThrows(IOException.class,
                () -> new EmbedTask().run(binding(), units, engine, new ParseContext()));
        assertEquals(1, server.getRequestCount(), "a busy engine is not asked again one image at a time");
    }

    /** A 502 behind a proxy can be one bad item, so it is isolated like any rejected request. */
    @Test
    public void testBadGatewayIsRetriedSingly() throws Exception {
        engine.setMaxRetries(0);
        engine.initialize();
        server.enqueue(new TikaTestHttpServer.MockResponse(502, "{}"));
        server.enqueue(new TikaTestHttpServer.MockResponse(200, response(0)));
        server.enqueue(new TikaTestHttpServer.MockResponse(502, "{}"));
        Metadata parent = new Metadata();
        List<InferenceUnit> units = units(parent, "ab");
        assertThrows(org.apache.tika.exception.TikaException.class,
                () -> new EmbedTask().run(binding(), units, engine, new ParseContext()));
        assertEquals(3, server.getRequestCount(), "one batch, then one request per unit");
        assertEquals(1, ChunkSerializer.fromJson(parent.get(TikaCoreProperties.TIKA_CHUNKS)).size());
    }

    /** The real engine with two requests in flight: every unit gets a vector, each from its own request. */
    @Test
    public void testRealEngineAtConcurrencyTwo() throws Exception {
        engine.setMaxBatchSize(1);
        engine.setMaxConcurrentRequests(2);
        engine.initialize();
        for (int i = 0; i < 6; i++) {
            // any answer fits any request: one vector, index 0
            server.enqueue(new TikaTestHttpServer.MockResponse(200, response(0)));
        }
        Metadata parent = new Metadata();
        new EmbedTask().run(binding(), units(parent, "abcdef"), engine, new ParseContext());
        assertEquals(6, server.getRequestCount());
        assertEquals(6, ChunkSerializer.fromJson(parent.get(TikaCoreProperties.TIKA_CHUNKS)).size());
    }

    /** A context is single-threaded: each concurrent request gets a copy, none the caller's. */
    @Test
    public void testEachConcurrentRequestHasItsOwnContext() throws Exception {
        ParseContext callers = new ParseContext();
        callers.set(String.class, "carried");
        Map<ParseContext, Boolean> seen = new java.util.IdentityHashMap<>();
        List<String> carried = new ArrayList<>();
        OneByOneEngine fake = new OneByOneEngine(2) {
            @Override
            void before(char image) {
            }

            @Override
            public List<float[]> embedImages(List<byte[]> images, List<String> mimeTypes,
                                             ParseContext context) throws IOException, TikaException {
                synchronized (seen) {
                    seen.put(context, true);
                    carried.add(context.get(String.class));
                }
                return super.embedImages(images, mimeTypes, context);
            }
        };
        new EmbedTask().run(binding(), units(new Metadata(), "abcd"), fake, callers);
        assertEquals(4, seen.size(), "one context per request");
        assertTrue(!seen.containsKey(callers), "not the caller's");
        assertEquals(List.of("carried", "carried", "carried", "carried"), carried);
    }

    @Test
    public void testRequestsGoInTurnUnlessConfigured() {
        assertEquals(1, new OpenAIEmbeddingEngine().getMaxConcurrentRequests());
    }
}
