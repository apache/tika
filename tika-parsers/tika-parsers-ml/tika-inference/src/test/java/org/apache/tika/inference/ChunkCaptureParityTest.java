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

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Random;
import java.util.Set;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import org.apache.tika.metadata.Metadata;
import org.apache.tika.metadata.TikaCoreProperties;
import org.apache.tika.mime.MediaType;
import org.apache.tika.parser.ParseContext;
import org.apache.tika.parser.inference.ChunkCapture;
import org.apache.tika.parser.inference.ChunkWindow;
import org.apache.tika.parser.inference.InferenceBinding;
import org.apache.tika.parser.inference.InferenceDispatcher;
import org.apache.tika.parser.inference.InputKind;
import org.apache.tika.parser.inference.MediaFormats;
import org.apache.tika.parser.inference.Modality;

/**
 * A {@link ChunkWindow} hands back what the engine is sent: for each input kind, the windows
 * of a document at several sizes, end to end, are the chunks and payloads of the embed run.
 */
public class ChunkCaptureParityTest {

    private static final ObjectMapper MAPPER = new ObjectMapper();

    /** Records every payload it is asked to embed, in order. */
    private static final class Recorder implements EmbeddingEngine {
        final List<byte[]> payloads = new ArrayList<>();

        private List<float[]> vectors(int n) {
            List<float[]> vectors = new ArrayList<>();
            for (int i = 0; i < n; i++) {
                vectors.add(new float[]{1f});
            }
            return vectors;
        }

        @Override
        public List<float[]> embedImages(List<byte[]> images, List<String> mimeTypes,
                                         ParseContext context) {
            payloads.addAll(images);
            return vectors(images.size());
        }

        @Override
        public List<float[]> embedTexts(List<String> texts, ParseContext context) {
            texts.forEach(t -> payloads.add(t.getBytes(StandardCharsets.UTF_8)));
            return vectors(texts.size());
        }

        @Override
        public List<float[]> embedMedia(List<MediaInput> inputs, ParseContext context) {
            inputs.forEach(i -> payloads.add(i.bytes()));
            return vectors(inputs.size());
        }

        @Override
        public boolean supportsMedia() {
            return true;
        }

        @Override
        public int getMaxBatchSize() {
            return 3;
        }
    }

    /** A document offered to a dispatcher; run once per embed run and once per window. */
    private interface Document {
        Metadata offer(InferenceDispatcher dispatcher, ParseContext context) throws Exception;
    }

    private EmbedTaskMediaContractTest.FakeSegmenter fake;
    private MediaSegmenter real;
    private long seed;
    private Random random;

    @TempDir
    Path tmp;

    @BeforeEach
    void setUp() {
        fake = new EmbedTaskMediaContractTest.FakeSegmenter(true);
        fake.durationMs = 205_000;
        real = EmbedTask.segmenter;
        EmbedTask.segmenter = fake;
        seed = System.nanoTime();
        random = new Random(seed);
    }

    @AfterEach
    void tearDown() {
        EmbedTask.segmenter = real;
    }

    private static ParseContext context() {
        MediaFormats formats = new MediaFormats();
        formats.setSegmentThreads(2);
        ParseContext context = new ParseContext();
        context.set(MediaFormats.class, formats);
        return context;
    }

    private static InferenceDispatcher dispatcher(InferenceBinding binding, EmbeddingEngine engine) {
        return new InferenceDispatcher(List.of(
                new InferenceDispatcher.Bound(binding, engine, List.of(new EmbedTask()))));
    }

    /** The embed run: the chunks written on the document, vectors dropped, and what the engine got. */
    private List<JsonNode> embedded(InferenceBinding binding, Document document, Recorder recorder)
            throws Exception {
        ParseContext context = context();
        Metadata root = document.offer(dispatcher(binding, recorder), context);
        List<JsonNode> chunks = new ArrayList<>();
        String json = root.get(TikaCoreProperties.TIKA_CHUNKS);
        if (json != null) {
            for (JsonNode chunk : MAPPER.readTree(json)) {
                ((ObjectNode) chunk).remove("vector");
                chunks.add(chunk);
            }
        }
        return chunks;
    }

    /** Every window of the document at this size; fills {@code payloads} with the files' bytes. */
    private List<JsonNode> windows(InferenceBinding binding, Document document, long maxBytes,
                                   List<byte[]> payloads) throws Exception {
        List<JsonNode> chunks = new ArrayList<>();
        int index = 0;
        for (int guard = 0; index >= 0; guard++) {
            assertTrue(guard < 10_000, "no end to the windows");
            ChunkWindow window = new ChunkWindow();
            window.setInput(binding.getInput());
            window.setIndex(index);
            window.setMaxBytes(maxBytes);
            InferenceDispatcher dispatcher = dispatcher(binding, null);
            ParseContext context = context();
            try (ChunkCapture capture = new ChunkCapture(window, dispatcher)) {
                context.set(ChunkCapture.class, capture);
                Metadata root = document.offer(dispatcher, context);
                assertNull(root.get(TikaCoreProperties.TIKA_CHUNKS), "a window writes no chunks");
                assertNull(root.get(TikaCoreProperties.TIKA_META_EXCEPTION_WARNING));
                long used = 0;
                for (ChunkCapture.Entry entry : capture.entries()) {
                    JsonNode chunk = MAPPER.readTree(entry.json());
                    byte[] payload = entry.file() == null
                            ? chunk.get("text").asText().getBytes(StandardCharsets.UTF_8)
                            : Files.readAllBytes(entry.file());
                    used += entry.file() == null ? payload.length
                            : ChunkCapture.encodedLength(payload.length);
                    payloads.add(payload);
                    chunks.add(chunk);
                }
                assertTrue(capture.entries().size() == 1 || used <= maxBytes,
                        "window of " + used + " bytes over " + maxBytes);
                assertFalse(capture.entries().isEmpty() && capture.next() >= 0,
                        "an empty window that is not the last");
                index = capture.next();
            }
        }
        return chunks;
    }

    private void assertParity(InferenceBinding binding, Document document) throws Exception {
        Recorder recorder = new Recorder();
        List<JsonNode> embedded = embedded(binding, document, recorder);
        assertFalse(embedded.isEmpty(), "the embed run made no chunks");
        assertEquals(embedded.size(), recorder.payloads.size());
        for (long maxBytes : new long[]{1, 1 + random.nextInt(400), 1 + random.nextInt(4000), 1L << 40}) {
            List<byte[]> payloads = new ArrayList<>();
            List<JsonNode> windows = windows(binding, document, maxBytes, payloads);
            String at = "seed " + seed + ", maxBytes " + maxBytes;
            assertEquals(embedded, windows, at);
            for (int i = 0; i < payloads.size(); i++) {
                assertArrayEquals(recorder.payloads.get(i), payloads.get(i), at + ", chunk " + i);
            }
        }
    }

    @Test
    public void testText() throws Exception {
        StringBuilder sb = new StringBuilder("# Title\n\n");
        for (int p = 1; p <= 4; p++) {
            sb.append("<!-- page ").append(p).append(" -->\n\n");
            for (int s = 0; s < 40; s++) {
                for (int w = 0, n = 3 + random.nextInt(15); w < n; w++) {
                    sb.append(random.nextBoolean() ? "naïve" : "word").append(random.nextInt(100)).append(' ');
                }
                sb.append(s % 9 == 8 ? ".\n\n```\ncode " + s + "\nmore code\n```\n\n" : ". ");
            }
        }
        String text = sb.toString();
        MarkdownChunker chunker = new MarkdownChunker();
        chunker.setMaxChunkWords(40);
        chunker.setOverlapWords(5);
        chunker.initialize();
        InferenceBinding binding = InferenceBinding.builder("text", "none", InputKind.TEXT)
                .chunker(chunker).build();
        assertParity(binding, (dispatcher, context) -> {
            Metadata root = new Metadata();
            root.set(TikaCoreProperties.TIKA_CONTENT, text);
            root.set("Content-Type", "text/plain");
            dispatcher.text(List.of(root), context);
            return root;
        });
    }

    @Test
    public void testImages() throws Exception {
        List<Path> images = new ArrayList<>();
        for (int i = 0; i < 9; i++) {
            byte[] bytes = new byte[1 + random.nextInt(600)];
            random.nextBytes(bytes);
            images.add(Files.write(tmp.resolve("image" + i), bytes));
        }
        InferenceBinding binding = InferenceBinding.builder("images", "none", InputKind.IMAGES)
                .minSize(0, 0).build();
        assertParity(binding, (dispatcher, context) -> {
            Metadata root = new Metadata();
            dispatcher.start(root, context);
            for (int i = 0; i < images.size(); i++) {
                Metadata image = new Metadata();
                image.set(TikaCoreProperties.RESOURCE_NAME_KEY, "image" + i + ".png");
                image.set(TikaCoreProperties.EMBEDDED_RESOURCE_TYPE,
                        TikaCoreProperties.EmbeddedResourceType.INLINE.name());
                image.set(TikaCoreProperties.EMBEDDED_ID_PATH, "/" + (i + 1));
                dispatcher.offer(InputKind.IMAGES, MediaType.image("png"), image, root,
                        images.get(i), context);
            }
            dispatcher.flush(root, context);
            return root;
        });
    }

    @Test
    public void testPagesOutsideTheWindowAreNotAskedFor() throws Exception {
        List<Path> renders = new ArrayList<>();
        for (int i = 0; i < 7; i++) {
            byte[] bytes = new byte[1 + random.nextInt(600)];
            random.nextBytes(bytes);
            renders.add(Files.write(tmp.resolve("page" + i), bytes));
        }
        InferenceBinding binding = InferenceBinding.builder("pages", "none", InputKind.PAGES).build();
        int[] rendered = new int[1];
        Document pdf = (dispatcher, context) -> {
            Metadata root = new Metadata();
            dispatcher.start(root, context);
            for (int i = 0; i < renders.size(); i++) {
                if (dispatcher.wantsPage(MediaType.image("png"), root, i + 1, context)) {
                    rendered[0]++;
                    dispatcher.offerPage(MediaType.image("png"), root, null, i + 1, renders.get(i),
                            context);
                }
            }
            dispatcher.flush(root, context);
            return root;
        };
        assertParity(binding, pdf);

        // one page per window: each parse renders that page and the one that does not fit
        rendered[0] = 0;
        windows(binding, pdf, 1, new ArrayList<>());
        assertEquals(2 * renders.size() - 1, rendered[0], "seed " + seed);
    }

    @Test
    public void testMedia() throws Exception {
        Path file = Files.write(tmp.resolve("a.mp4"), new byte[]{1});
        InferenceBinding binding = InferenceBinding.builder("video", "none", InputKind.MEDIA)
                .modality(Modality.VISUAL).build();
        Document mp4 = (dispatcher, context) -> {
            Metadata root = new Metadata();
            dispatcher.start(root, context);
            dispatcher.offer(InputKind.MEDIA, MediaType.video("mp4"), root, null, file, context);
            dispatcher.flush(root, context);
            return root;
        };
        assertParity(binding, mp4);

        // 205 s at 25/5 is ten cells; a window one cell fills cuts that cell and no other
        fake.cuts = 0;
        ChunkWindow window = new ChunkWindow();
        window.setInput(InputKind.MEDIA);
        window.setIndex(6);
        window.setMaxBytes(1);
        InferenceDispatcher dispatcher = dispatcher(binding, null);
        ParseContext context = context();
        try (ChunkCapture capture = new ChunkCapture(window, dispatcher)) {
            context.set(ChunkCapture.class, capture);
            mp4.offer(dispatcher, context);
            assertEquals(1, capture.entries().size());
            assertEquals(6, capture.entries().get(0).index());
            assertEquals(7, capture.next());
            assertEquals(1, fake.cuts, "cells cut for a window of one");
        }
        for (Path dir : fake.cutDirs) {
            assertFalse(Files.exists(dir), "temp dir released: " + dir);
        }
    }

    /** A cut that kills the window leaves the cells it did not reach for the next one. */
    @Test
    public void testWindowThatDiesMidwayDoesNotReportTheEnd() throws Exception {
        Path file = Files.write(tmp.resolve("a.mp4"), new byte[]{1});
        InferenceBinding binding = InferenceBinding.builder("video", "none", InputKind.MEDIA)
                .modality(Modality.VISUAL).build();
        for (int from : new int[]{0, 3}) {
            fake.ioOnCut = 3;
            ChunkWindow window = new ChunkWindow();
            window.setInput(InputKind.MEDIA);
            window.setIndex(from);
            window.setMaxBytes(1L << 40);
            InferenceDispatcher dispatcher = dispatcher(binding, null);
            ParseContext context = context();
            try (ChunkCapture capture = new ChunkCapture(window, dispatcher)) {
                context.set(ChunkCapture.class, capture);
                Metadata root = new Metadata();
                dispatcher.start(root, context);
                dispatcher.offer(InputKind.MEDIA, MediaType.video("mp4"), root, null, file, context);
                dispatcher.flush(root, context);
                assertEquals("disk gone on 3", capture.failure());
                // cells 0..2 when it started at 0, nothing when it started on the bad one
                assertEquals(from == 0 ? 3 : 0, capture.entries().size());
                assertEquals(3, capture.next(), "the bad cell is where the next window starts");
            }
        }
    }

    /** A file shorter than its declared duration: cutting stops at its end, on any window. */
    @Test
    public void testFileShorterThanItsDurationStopsAtItsEnd() throws Exception {
        Path file = Files.write(tmp.resolve("a.mp4"), new byte[]{1});
        InferenceBinding binding = InferenceBinding.builder("video", "none", InputKind.MEDIA)
                .modality(Modality.VISUAL).build();
        fake.endsBeforeCut = 3;
        for (int from : new int[]{0, 5}) {
            fake.asked.clear();
            ChunkWindow window = new ChunkWindow();
            window.setInput(InputKind.MEDIA);
            window.setIndex(from);
            window.setMaxBytes(1L << 40);
            InferenceDispatcher dispatcher = dispatcher(binding, null);
            ParseContext context = context();
            try (ChunkCapture capture = new ChunkCapture(window, dispatcher)) {
                context.set(ChunkCapture.class, capture);
                Metadata root = new Metadata();
                dispatcher.start(root, context);
                dispatcher.offer(InputKind.MEDIA, MediaType.video("mp4"), root, null, file, context);
                dispatcher.flush(root, context);
                assertNull(capture.failure());
                assertEquals(from == 0 ? 3 : 0, capture.entries().size());
                assertEquals(-1, capture.next(), "nothing is left for a later window");
                // one cut, then waves of two: no cell past the wave that met the end
                assertTrue((from == 0 ? Set.of(0, 1, 2, 3, 4) : Set.of(5)).containsAll(fake.asked),
                        "asked " + fake.asked);
                String warning = root.get(TikaCoreProperties.TIKA_META_EXCEPTION_WARNING);
                assertTrue(warning.contains("of the 205000 ms the file declares"), warning);
            }
        }
    }

    /** The segment cap is said on the first window, with where the file was left. */
    @Test
    public void testSegmentCapIsWarnedOf() throws Exception {
        Path file = Files.write(tmp.resolve("a.mp4"), new byte[]{1});
        InferenceBinding binding = InferenceBinding.builder("video", "none", InputKind.MEDIA)
                .modality(Modality.VISUAL).maxChunks(4).build();
        for (int from : new int[]{0, 2}) {
            ChunkWindow window = new ChunkWindow();
            window.setInput(InputKind.MEDIA);
            window.setIndex(from);
            window.setMaxBytes(1);
            InferenceDispatcher dispatcher = dispatcher(binding, null);
            ParseContext context = context();
            try (ChunkCapture capture = new ChunkCapture(window, dispatcher)) {
                context.set(ChunkCapture.class, capture);
                Metadata root = new Metadata();
                dispatcher.start(root, context);
                dispatcher.offer(InputKind.MEDIA, MediaType.video("mp4"), root, null, file, context);
                dispatcher.flush(root, context);
                String warning = root.get(TikaCoreProperties.TIKA_META_EXCEPTION_WARNING);
                if (from == 0) {
                    // 205 s at 25/5: the fourth cell ends at 85 s
                    assertEquals("video: 4 segments is the limit; nothing after 85 s of 205 s is cut",
                            warning);
                } else {
                    assertNull(warning, "said once");
                }
            }
        }
    }

    /** No ffmpeg: the input has nothing and says why, on a window and on a probe; it is not a failure. */
    @Test
    public void testMissingFfmpegIsSaidNotThrown() throws Exception {
        EmbedTask.segmenter = new EmbedTaskMediaContractTest.FakeSegmenter(false);
        Path file = Files.write(tmp.resolve("a.mp4"), new byte[]{1});
        InferenceBinding binding = InferenceBinding.builder("video", "none", InputKind.MEDIA)
                .modality(Modality.VISUAL).build();
        for (boolean probe : new boolean[]{false, true}) {
            ChunkWindow window = new ChunkWindow();
            window.setInput(InputKind.MEDIA);
            window.setProbe(probe);
            InferenceDispatcher dispatcher = dispatcher(binding, null);
            ParseContext context = context();
            try (ChunkCapture capture = new ChunkCapture(window, dispatcher)) {
                context.set(ChunkCapture.class, capture);
                Metadata root = new Metadata();
                dispatcher.start(root, context);
                dispatcher.offer(InputKind.MEDIA, MediaType.video("mp4"), root, null, file, context);
                dispatcher.flush(root, context);
                assertNull(capture.failure());
                assertTrue(capture.entries().isEmpty());
                assertEquals(-1, capture.next());
                assertEquals("video: ffmpeg/ffprobe not on the PATH",
                        root.get(TikaCoreProperties.TIKA_META_EXCEPTION_WARNING));
            }
        }
    }

    /** A probe counts every candidate and produces none. */
    @Test
    public void testProbeCutsNothing() throws Exception {
        Path file = Files.write(tmp.resolve("a.mp4"), new byte[]{1});
        InferenceBinding binding = InferenceBinding.builder("video", "none", InputKind.MEDIA)
                .modality(Modality.VISUAL).build();
        ChunkWindow window = new ChunkWindow();
        window.setInput(InputKind.MEDIA);
        window.setProbe(true);
        InferenceDispatcher dispatcher = dispatcher(binding, null);
        ParseContext context = context();
        try (ChunkCapture capture = new ChunkCapture(window, dispatcher)) {
            context.set(ChunkCapture.class, capture);
            Metadata root = new Metadata();
            dispatcher.start(root, context);
            dispatcher.offer(InputKind.MEDIA, MediaType.video("mp4"), root, null, file, context);
            dispatcher.flush(root, context);
            assertEquals(10, capture.claimed());
            assertTrue(capture.entries().isEmpty());
            assertEquals(-1, capture.next());
            assertEquals(0, fake.cuts);
        }
    }

    @Test
    public void testFailedCutKeepsItsNumber() throws Exception {
        Path file = Files.write(tmp.resolve("a.mp4"), new byte[]{1});
        InferenceBinding binding = InferenceBinding.builder("video", "none", InputKind.MEDIA)
                .modality(Modality.VISUAL).maxBytes(0).build();
        // every cut is over maxBytes: the window is empty, and it is the last
        ChunkWindow window = new ChunkWindow();
        window.setInput(InputKind.MEDIA);
        InferenceDispatcher dispatcher = dispatcher(binding, null);
        ParseContext context = context();
        try (ChunkCapture capture = new ChunkCapture(window, dispatcher)) {
            context.set(ChunkCapture.class, capture);
            Metadata root = new Metadata();
            dispatcher.start(root, context);
            dispatcher.offer(InputKind.MEDIA, MediaType.video("mp4"), root, null, file, context);
            dispatcher.flush(root, context);
            assertTrue(capture.entries().isEmpty());
            assertEquals(-1, capture.next());
            assertEquals(10, capture.claimed());
            assertTrue(root.get(TikaCoreProperties.TIKA_META_EXCEPTION_WARNING).contains("maxBytes"));
        }
    }
}
