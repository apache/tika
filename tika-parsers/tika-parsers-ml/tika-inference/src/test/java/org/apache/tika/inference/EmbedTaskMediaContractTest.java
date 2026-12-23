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
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTimeoutPreemptively;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.stream.Stream;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import org.apache.tika.exception.TikaConfigException;
import org.apache.tika.exception.TikaException;
import org.apache.tika.exception.TikaTimeoutException;
import org.apache.tika.http.TikaTestHttpServer;
import org.apache.tika.metadata.Metadata;
import org.apache.tika.metadata.TikaCoreProperties;
import org.apache.tika.mime.MediaType;
import org.apache.tika.parser.ParseContext;
import org.apache.tika.parser.inference.InferenceBinding;
import org.apache.tika.parser.inference.InferenceUnit;
import org.apache.tika.parser.inference.InputKind;
import org.apache.tika.parser.inference.MediaFormats;
import org.apache.tika.parser.inference.Modality;

/**
 * The media path's contract with a fake segmenter, so no ffmpeg: what is written, kept and
 * released on every exit of {@code EmbedTask.embedMedia}.
 */
public class EmbedTaskMediaContractTest {

    /** Probes every file as 65 s of audio and video; cuts are one-byte files. */
    static final class FakeSegmenter implements MediaSegmenter {
        final boolean available;
        final List<Path> cutDirs = new ArrayList<>();
        int cuts;
        Path failProbe;
        int timeoutOnCut = -1;
        int ioOnCut = -1;
        int engineTimeoutOnCut = -1;
        int rejectCut = -1;
        int errorOnCut = -1;
        int endsBeforeCut = Integer.MAX_VALUE;
        final Set<Integer> asked = ConcurrentHashMap.newKeySet();
        Runnable afterCut = () -> { };
        long durationMs = 65_000;
        final Set<Integer> threads = ConcurrentHashMap.newKeySet();

        FakeSegmenter(boolean available) {
            this.available = available;
        }

        @Override
        public boolean available() {
            return available;
        }

        @Override
        public Probe probe(Path media, MediaFormats formats, ParseContext context)
                throws TikaException {
            if (media.equals(failProbe)) {
                throw new TikaException("ffprobe failed: not a media file");
            }
            return new Probe(durationMs, true, true);
        }

        @Override
        public synchronized Path cut(Path media, Cell cell, Modality modality, Path dir,
                                     MediaFormats formats, int threads, ParseContext context)
                throws IOException, TikaException {
            this.threads.add(threads);
            if (!cutDirs.contains(dir)) {
                cutDirs.add(dir);
            }
            Path out = dir.resolve(cell.index() + ".bin");
            if (Files.exists(out)) {
                return out;
            }
            asked.add(cell.index());
            if (cell.index() >= endsBeforeCut) {
                throw new PastEnd("nothing at " + cell.index());
            }
            if (cell.index() == timeoutOnCut) {
                throw new Timeout("budget gone on " + cell.index());
            }
            if (cell.index() == engineTimeoutOnCut) {
                throw new TikaTimeoutException("no budget for " + cell.index(), 1000, 0);
            }
            if (cell.index() == rejectCut) {
                throw new TikaException("ffmpeg failed on segment " + cell.index());
            }
            if (cell.index() == errorOnCut) {
                throw new StackOverflowError("on " + cell.index());
            }
            if (cell.index() == ioOnCut) {
                throw new IOException("disk gone on " + cell.index());
            }
            cuts++;
            Files.write(out, new byte[]{(byte) cell.index()});
            afterCut.run();
            return out;
        }
    }

    private TikaTestHttpServer server;
    private OpenAIEmbeddingEngine engine;
    private FakeSegmenter fake;
    private MediaSegmenter real;

    @TempDir
    Path tmp;

    @BeforeEach
    void setUp() throws Exception {
        server = new TikaTestHttpServer();
        engine = new OpenAIEmbeddingEngine();
        engine.setBaseUrl(server.url());
        engine.setModel("m");
        engine.setMediaInput(OpenAIEmbeddingEngine.MEDIA_INPUT_OBJECT);
        engine.setMaxBatchSize(2);
        // the queued responses are answered in request order
        engine.setMaxConcurrentRequests(1);
        engine.initialize();
        fake = new FakeSegmenter(true);
        real = EmbedTask.segmenter;
        EmbedTask.segmenter = fake;
    }

    @AfterEach
    void tearDown() throws Exception {
        EmbedTask.segmenter = real;
        engine.close();
        server.shutdown();
    }

    private static String response(int n) {
        StringBuilder sb = new StringBuilder("{\"data\":[");
        for (int i = 0; i < n; i++) {
            sb.append(i > 0 ? "," : "").append("{\"index\":").append(i)
                    .append(",\"embedding\":[").append(i).append(".0]}");
        }
        return sb.append("]}").toString();
    }

    private static InferenceBinding binding() {
        return InferenceBinding.builder("v", "jina", InputKind.MEDIA).modality(Modality.VISUAL).build();
    }

    private InferenceUnit unit(String name) throws Exception {
        Path file = Files.write(tmp.resolve(name), new byte[]{1});
        return new InferenceUnit(InputKind.MEDIA, MediaType.video("mp4"), new Metadata(), null, file);
    }

    private static List<Chunk> chunks(InferenceUnit unit) throws Exception {
        String json = unit.getTarget().get(TikaCoreProperties.TIKA_CHUNKS);
        return json == null ? List.of() : ChunkSerializer.fromJson(json);
    }

    private void assertReleased() {
        assertFalse(fake.cutDirs.isEmpty());
        for (Path dir : fake.cutDirs) {
            assertFalse(Files.exists(dir), "temp dir released: " + dir);
        }
    }

    private static ParseContext cuts(int segmentThreads) {
        MediaFormats formats = new MediaFormats();
        formats.setSegmentThreads(segmentThreads);
        ParseContext context = new ParseContext();
        context.set(MediaFormats.class, formats);
        return context;
    }

    /** 65 s at 25/5 is three cells: [0,25] [20,45] [40,65]; batch 2 means requests of 2 and 1. */
    @Test
    public void testHappyPathReleasesTheDir() throws Exception {
        server.enqueue(new TikaTestHttpServer.MockResponse(200, response(2)));
        server.enqueue(new TikaTestHttpServer.MockResponse(200, response(1)));
        InferenceUnit unit = unit("a.mp4");
        new EmbedTask().run(binding(), List.of(unit), engine, cuts(1));
        assertEquals(3, chunks(unit).size());
        assertEquals(3, fake.cuts);
        assertEquals(Set.of(1), fake.threads);
        assertReleased();
    }

    /** Three cells on eight cores: three ffmpeg at once, two threads each. */
    @Test
    public void testFewCellsShareTheCores() throws Exception {
        // one window of three
        engine.setMaxBatchSize(4);
        server.enqueue(new TikaTestHttpServer.MockResponse(200, response(3)));
        InferenceUnit unit = unit("a.mp4");
        new EmbedTask().run(binding(), List.of(unit), engine, cuts(8));
        assertEquals(3, chunks(unit).size());
        assertEquals(Set.of(2), fake.threads);
        assertReleased();
    }

    /** A rejected request is retried one cell at a time from the same cut files. */
    @Test
    public void testRejectedBatchRetriesSinglyWithoutRecutting() throws Exception {
        server.enqueue(new TikaTestHttpServer.MockResponse(400, "{\"error\":\"too big\"}"));
        server.enqueue(new TikaTestHttpServer.MockResponse(200, response(1)));
        server.enqueue(new TikaTestHttpServer.MockResponse(400, "{\"error\":\"bad cell\"}"));
        server.enqueue(new TikaTestHttpServer.MockResponse(200, response(1)));
        InferenceUnit unit = unit("a.mp4");
        TikaException e = assertThrows(TikaException.class,
                () -> new EmbedTask().run(binding(), List.of(unit), engine, cuts(1)));
        assertTrue(e.getMessage().contains("bad cell"), e.getMessage());
        List<Chunk> chunks = chunks(unit);
        assertEquals(2, chunks.size(), "the good cells keep their vectors");
        assertEquals(0, chunks.get(0).getLocators().getTemporal().get(0).getStartMs());
        assertEquals(40_000, chunks.get(1).getLocators().getTemporal().get(0).getStartMs());
        assertEquals(3, fake.cuts, "no cell is cut twice");
        assertEquals(4, server.getRequestCount());
        assertReleased();
    }

    /** The budget runs out under the tool on cell 2: the window before it is written, nothing more is tried. */
    @Test
    public void testTimeoutWhileCuttingKeepsEarlierWindows() throws Exception {
        server.enqueue(new TikaTestHttpServer.MockResponse(200, response(2)));
        fake.timeoutOnCut = 2;
        InferenceUnit first = unit("a.mp4");
        InferenceUnit second = unit("b.mp4");
        MediaSegmenter.Timeout t = assertThrows(MediaSegmenter.Timeout.class,
                () -> new EmbedTask().run(binding(), List.of(first, second), engine, cuts(1)));
        assertTrue(t.getMessage().contains("budget"), t.getMessage());
        assertEquals(2, chunks(first).size(), "paid for, so written");
        assertNull(second.getTarget().get(TikaCoreProperties.TIKA_CHUNKS), "no later unit runs");
        assertEquals(2, fake.cuts, "no cell is cut after the timeout");
        assertEquals(1, server.getRequestCount());
        assertReleased();
    }

    /** The engine stops answering on the second request: the first batch is written, then it propagates. */
    @Test
    public void testTimeoutWhileSendingKeepsWhatWasEmbedded() throws Exception {
        engine.setTimeoutMillis(200);
        server.enqueue(new TikaTestHttpServer.MockResponse(200, response(2)));
        server.enqueue(new TikaTestHttpServer.MockResponse(200, response(1), 1500));
        InferenceUnit first = unit("a.mp4");
        InferenceUnit second = unit("b.mp4");
        assertThrows(TikaTimeoutException.class,
                () -> new EmbedTask().run(binding(), List.of(first, second), engine, cuts(1)));
        assertEquals(2, chunks(first).size(), "paid for, so written");
        assertNull(second.getTarget().get(TikaCoreProperties.TIKA_CHUNKS), "no later unit runs");
        assertReleased();
    }

    /** An unreadable file costs only itself; the units after it still run. */
    @Test
    public void testProbeFailureSkipsOnlyThatUnit() throws Exception {
        for (int i = 0; i < 2; i++) {
            server.enqueue(new TikaTestHttpServer.MockResponse(200, response(2)));
            server.enqueue(new TikaTestHttpServer.MockResponse(200, response(1)));
        }
        InferenceUnit good = unit("a.mp4");
        InferenceUnit bad = unit("b.mp4");
        InferenceUnit alsoGood = unit("c.mp4");
        fake.failProbe = bad.getPath();
        TikaException e = assertThrows(TikaException.class, () -> new EmbedTask().run(binding(),
                List.of(good, bad, alsoGood), engine, cuts(1)));
        assertTrue(e.getMessage().contains("ffprobe failed"), e.getMessage());
        assertEquals(3, chunks(good).size());
        assertEquals(3, chunks(alsoGood).size());
        assertNull(bad.getTarget().get(TikaCoreProperties.TIKA_CHUNKS));
        assertReleased();
    }

    /** Infrastructure failure while cutting: the window before it is written, then it propagates. */
    @Test
    public void testIOExceptionWhileCuttingKeepsEarlierWindows() throws Exception {
        server.enqueue(new TikaTestHttpServer.MockResponse(200, response(2)));
        fake.ioOnCut = 2;
        InferenceUnit unit = unit("a.mp4");
        IOException e = assertThrows(IOException.class,
                () -> new EmbedTask().run(binding(), List.of(unit), engine, cuts(1)));
        assertTrue(e.getMessage().contains("disk gone"));
        assertEquals(2, chunks(unit).size());
        assertEquals(1, server.getRequestCount());
        assertReleased();
    }

    /** A cut over maxBytes is deleted at once and fails only its own cell. */
    @Test
    public void testOverMaxBytesCellIsDroppedAndDeleted() throws Exception {
        server.enqueue(new TikaTestHttpServer.MockResponse(200, response(1)));
        InferenceBinding tiny = InferenceBinding.builder("v", "jina", InputKind.MEDIA)
                .modality(Modality.VISUAL).maxBytes(0).maxChunks(1).build();
        InferenceUnit unit = unit("a.mp4");
        TikaException e = assertThrows(TikaException.class,
                () -> new EmbedTask().run(tiny, List.of(unit), engine, cuts(1)));
        assertTrue(e.getMessage().contains("over maxBytes"), e.getMessage());
        assertEquals(0, server.getRequestCount());
        assertNull(unit.getTarget().get(TikaCoreProperties.TIKA_CHUNKS));
        assertReleased();
    }

    /** maxChunks on the binding and maxSegments in the block both cap cells; the smaller wins. */
    @Test
    public void testCapsBoundACLaimedDuration() throws Exception {
        server.enqueue(new TikaTestHttpServer.MockResponse(200, response(2)));
        fake.durationMs = Long.MAX_VALUE / 4;
        InferenceBinding two = InferenceBinding.builder("v", "jina", InputKind.MEDIA)
                .modality(Modality.VISUAL).maxChunks(2).build();
        InferenceUnit unit = unit("a.mp4");
        new EmbedTask().run(two, List.of(unit), engine, cuts(1));
        assertEquals(2, chunks(unit).size());
        assertEquals(2, fake.cuts);
        assertSame(fake, EmbedTask.segmenter);
    }

    /**
     * 185 s is nine cells; requests of one, three at once, so windows of three: cut side by
     * side, sent side by side, and gone from disk before the next window is cut.
     */
    @Test
    public void testCutsAndSendsRunInWindows() throws Exception {
        AtomicInteger mostOnDisk = new AtomicInteger();
        CountDownLatch three = new CountDownLatch(3);
        AtomicInteger cutting = new AtomicInteger();
        AtomicInteger most = new AtomicInteger();
        Map<Integer, Thread> cutBy = new ConcurrentHashMap<>();
        AtomicInteger fewestCutAtASend = new AtomicInteger(Integer.MAX_VALUE);
        List<Path> dirs = new ArrayList<>();
        Set<Integer> held = ConcurrentHashMap.newKeySet();
        EmbedTask.segmenter = new MediaSegmenter() {
            @Override
            public boolean available() {
                return true;
            }

            @Override
            public Probe probe(Path media, MediaFormats formats, ParseContext context) {
                return new Probe(185_000, true, true);
            }

            @Override
            public Path cut(Path media, Cell cell, Modality modality, Path dir,
                            MediaFormats formats, int threads, ParseContext context)
                    throws IOException {
                held.add(threads);
                most.accumulateAndGet(cutting.incrementAndGet(), Math::max);
                try {
                    synchronized (dirs) {
                        dirs.add(dir);
                    }
                    three.countDown();
                    // passes only with three cuts running at once
                    if (!three.await(10, TimeUnit.SECONDS)) {
                        throw new IOException("never three cuts at once");
                    }
                    cutBy.put(cell.index(), Thread.currentThread());
                    return Files.write(dir.resolve(cell.index() + ".bin"),
                            new byte[]{(byte) cell.index()});
                } catch (InterruptedException e) {
                    throw new IOException(e);
                } finally {
                    cutting.decrementAndGet();
                }
            }
        };
        EmbeddingEngine threeAtOnce = new EmbeddingEngine() {
            @Override
            public List<float[]> embedImages(List<byte[]> images, List<String> mimeTypes,
                                             ParseContext context) {
                throw new UnsupportedOperationException();
            }

            @Override
            public List<float[]> embedTexts(List<String> texts, ParseContext context) {
                throw new UnsupportedOperationException();
            }

            @Override
            public boolean supportsMedia() {
                return true;
            }

            @Override
            public List<float[]> embedMedia(List<MediaInput> inputs, ParseContext context)
                    throws IOException {
                fewestCutAtASend.accumulateAndGet(cutBy.size(), Math::min);
                Path dir;
                synchronized (dirs) {
                    dir = dirs.get(0);
                }
                try (Stream<Path> onDisk = Files.list(dir)) {
                    mostOnDisk.accumulateAndGet((int) onDisk.count(), Math::max);
                }
                return List.of(new float[]{inputs.get(0).bytes()[0]});
            }

            @Override
            public int getMaxBatchSize() {
                return 1;
            }

            @Override
            public int getMaxConcurrentRequests() {
                return 3;
            }

        };
        InferenceUnit unit = unit("a.mp4");
        new EmbedTask().run(binding(), List.of(unit), threeAtOnce, cuts(3));
        assertEquals(3, most.get(), "never more cuts at once than segmentThreads");
        assertEquals(Set.of(1), held, "more cells than cores: one thread each");
        assertEquals(3, fewestCutAtASend.get(), "a window is cut before its first request");
        assertEquals(3, mostOnDisk.get(), "a window's cuts are deleted before the next is cut");
        List<Chunk> chunks = chunks(unit);
        assertEquals(9, chunks.size());
        for (int i = 0; i < chunks.size(); i++) {
            assertEquals(i * 20_000L, chunks.get(i).getLocators().getTemporal().get(0).getStartMs(),
                    "chunks are written in segment order");
        }
        assertFalse(Files.exists(dirs.get(0)), "temp dir released");
    }

    /** Any timeout under the tool stops the task; it is not one cell's failure. */
    @Test
    public void testTikaTimeoutWhileCuttingStopsTheTask() throws Exception {
        fake.engineTimeoutOnCut = 1;
        InferenceUnit unit = unit("a.mp4");
        assertThrows(TikaTimeoutException.class,
                () -> new EmbedTask().run(binding(), List.of(unit), engine, cuts(1)));
        assertEquals(1, fake.cuts, "no cell is cut after the timeout");
        assertEquals(0, server.getRequestCount());
        assertReleased();
    }

    /** The caller is interrupted as the window's last cut lands: nothing is sent. */
    @Test
    public void testInterruptWhileCuttingReleasesTheDir() throws Exception {
        Thread caller = Thread.currentThread();
        // once both files are written: an interrupted worker's write would fail instead
        fake.afterCut = () -> {
            if (fake.cuts == 2) {
                caller.interrupt();
            }
        };
        InferenceUnit unit = unit("a.mp4");
        try {
            IOException e = assertThrows(IOException.class,
                    () -> new EmbedTask().run(binding(), List.of(unit), engine, cuts(3)));
            assertTrue(e.getMessage().contains("cutting"), e.getMessage());
        } finally {
            Thread.interrupted();
        }
        assertEquals(0, server.getRequestCount());
        assertReleased();
    }

    /**
     * The file claims 185 s (nine cells) and ends inside the second: one segment is sent, and
     * nothing past the window the end was found in is cut.
     */
    @Test
    public void testFileShorterThanItsDurationStopsAtItsEnd() throws Exception {
        fake.durationMs = 185_000;
        fake.endsBeforeCut = 1;
        server.enqueue(new TikaTestHttpServer.MockResponse(200, response(1)));
        InferenceUnit first = unit("a.mp4");
        new EmbedTask().run(binding(), List.of(first), engine, cuts(1));
        assertEquals(1, chunks(first).size());
        assertEquals(1, server.getRequestCount(), "an empty segment is never sent");
        assertEquals(Set.of(0, 1), fake.asked, "no window after the end is cut");
        String warning = first.getDestination().get(TikaCoreProperties.TIKA_META_EXCEPTION_WARNING);
        assertTrue(warning.contains("from 20000 ms on, of the 185000 ms"), warning);
        assertReleased();
    }

    /** One cell ffmpeg cannot cut costs that cell: its siblings are sent, then it is reported. */
    @Test
    public void testRejectedCutKeepsItsSiblings() throws Exception {
        for (int segmentThreads : new int[]{1, 3}) {
            fake.rejectCut = 1;
            // windows of two: cell 0 goes alone, then cell 2
            server.enqueue(new TikaTestHttpServer.MockResponse(200, response(1)));
            server.enqueue(new TikaTestHttpServer.MockResponse(200, response(1)));
            InferenceUnit unit = unit("a" + segmentThreads + ".mp4");
            int before = server.getRequestCount();
            TikaException e = assertThrows(TikaException.class,
                    () -> new EmbedTask().run(binding(), List.of(unit), engine, cuts(segmentThreads)));
            assertEquals("ffmpeg failed on segment 1", e.getMessage());
            List<Chunk> chunks = chunks(unit);
            assertEquals(2, chunks.size(), "cells 0 and 2");
            assertEquals(0L, chunks.get(0).getLocators().getTemporal().get(0).getStartMs());
            assertEquals(40_000L, chunks.get(1).getLocators().getTemporal().get(0).getStartMs());
            assertEquals(2, server.getRequestCount() - before);
            assertReleased();
        }
    }

    /** An Error in a cutting worker is the caller's Error, with the workers done and the dir gone. */
    @Test
    public void testErrorInAWorkerPropagates() throws Exception {
        fake.errorOnCut = 1;
        InferenceUnit unit = unit("a.mp4");
        StackOverflowError e = assertThrows(StackOverflowError.class,
                () -> new EmbedTask().run(binding(), List.of(unit), engine, cuts(3)));
        assertEquals("on 1", e.getMessage());
        assertEquals(0, server.getRequestCount());
        assertReleased();
    }

    /** A batch size and a concurrency whose product is past an int still cut and send. */
    @Test
    public void testWindowDoesNotOverflow() throws Exception {
        EmbeddingEngine huge = new EmbeddingEngine() {
            @Override
            public List<float[]> embedImages(List<byte[]> images, List<String> mimeTypes,
                                             ParseContext context) {
                throw new UnsupportedOperationException();
            }

            @Override
            public List<float[]> embedTexts(List<String> texts, ParseContext context) {
                throw new UnsupportedOperationException();
            }

            @Override
            public List<float[]> embedMedia(List<MediaInput> media, ParseContext context) {
                List<float[]> vectors = new ArrayList<>();
                for (MediaInput input : media) {
                    vectors.add(new float[]{input.bytes()[0]});
                }
                return vectors;
            }

            @Override
            public int getMaxBatchSize() {
                return Integer.MAX_VALUE;
            }

            @Override
            public int getMaxConcurrentRequests() {
                return 2;
            }
        };
        InferenceUnit unit = unit("a.mp4");
        assertTimeoutPreemptively(Duration.ofSeconds(30),
                () -> new EmbedTask().run(binding(), List.of(unit), huge, cuts(1)));
        assertEquals(3, chunks(unit).size());
        assertReleased();
    }

    @Test
    public void testSegmentThreadsDefaultAndFloor() {
        assertTrue(new MediaFormats().getSegmentThreads() <= 4, "a server runs one per worker");
        MediaFormats none = new MediaFormats();
        none.setSegmentThreads(0);
        assertThrows(TikaConfigException.class, none::initialize);
    }
}
