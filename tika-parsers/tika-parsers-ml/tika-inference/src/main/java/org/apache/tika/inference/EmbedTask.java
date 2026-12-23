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

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Function;
import java.util.function.Predicate;
import java.util.function.Supplier;
import java.util.stream.Stream;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import org.apache.tika.annotation.TikaComponent;
import org.apache.tika.config.ParseContextConfig;
import org.apache.tika.config.ParseTimeout;
import org.apache.tika.exception.TikaConfigException;
import org.apache.tika.exception.TikaException;
import org.apache.tika.exception.TikaTimeoutException;
import org.apache.tika.http.HttpStatusException;
import org.apache.tika.inference.locator.Locators;
import org.apache.tika.inference.locator.PaginatedLocator;
import org.apache.tika.inference.locator.TemporalLocator;
import org.apache.tika.metadata.Metadata;
import org.apache.tika.metadata.TikaCoreProperties;
import org.apache.tika.metadata.TikaPagedText;
import org.apache.tika.parser.ParseContext;
import org.apache.tika.parser.inference.ChunkCapture;
import org.apache.tika.parser.inference.Engine;
import org.apache.tika.parser.inference.InferenceBinding;
import org.apache.tika.parser.inference.InferenceTask;
import org.apache.tika.parser.inference.InferenceUnit;
import org.apache.tika.parser.inference.InputKind;
import org.apache.tika.parser.inference.MediaConfig;
import org.apache.tika.parser.inference.MediaFormats;
import org.apache.tika.parser.inference.Modality;
import org.apache.tika.parser.inference.TextChunker;

/**
 * The {@code embed} task. Media: see {@link #embedMedia}. Images and pages: one vector chunk
 * per unit, written on the unit's destination with the page locator when the unit is a page or has one. Text: the
 * unit's text is chunked and every chunk gets a vector, on the unit's own document.
 * Requests are filled to the engine's batch size and up to its {@code maxConcurrentRequests}
 * are in flight at once; every chunk names the binding as its
 * producer.
 */
@TikaComponent(name = "embed", spi = false)
public class EmbedTask implements InferenceTask {

    private static final Logger LOG = LoggerFactory.getLogger(EmbedTask.class);
    private static final AtomicInteger THREAD_ID = new AtomicInteger();

    /** The one segmenter; tests swap in a fake. */
    static MediaSegmenter segmenter = new FfmpegSegmenter();

    @Override
    public void validate(InferenceBinding binding, Engine engine) throws TikaConfigException {
        if (!(engine instanceof EmbeddingEngine)) {
            throw new TikaConfigException("task \"embed\" needs an embedding engine; \""
                    + binding.getEngine() + "\" is not one");
        }
        if (binding.getInput() == InputKind.MEDIA) {
            if (!((EmbeddingEngine) engine).supportsMedia()) {
                throw new TikaConfigException("binding \"" + binding.getId() + "\" is on MEDIA "
                        + "but engine \"" + binding.getEngine() + "\" does not embed audio or video");
            }
            if (binding.getModality() != Modality.AUDIO && binding.getModality() != Modality.VISUAL) {
                throw new TikaConfigException("binding \"" + binding.getId() + "\" is on MEDIA "
                        + "and needs \"modality\": \"audio\" or \"visual\"");
            }
            if (!segmenter.available()) {
                // an external tool, so stand by like OCR without tesseract: warn once, skip at run
                LOG.warn("binding \"{}\" is on MEDIA but ffmpeg/ffprobe are not on the PATH; "
                        + "audio and video will be skipped until they are", binding.getId());
            }
        }
    }

    @Override
    public boolean captures() {
        return true;
    }

    @Override
    public void run(InferenceBinding binding, List<InferenceUnit> units, Engine engine,
                    ParseContext context) throws IOException, TikaException {
        ChunkCapture capture = ChunkCapture.get(context);
        if (capture != null) {
            TikaException rejected;
            try {
                rejected = capture(binding, units, capture, context);
            } catch (IOException | TikaException | RuntimeException e) {
                // what the window did not reach is still to come, not absent
                capture.fail(e.getMessage() == null ? e.getClass().getSimpleName() : e.getMessage());
                throw e;
            }
            if (rejected != null) {
                throw rejected;
            }
            return;
        }
        EmbeddingEngine embedder = (EmbeddingEngine) engine;
        if (binding.getInput() == InputKind.TEXT) {
            embedText(binding, units, embedder, context);
            return;
        }
        if (binding.getInput() == InputKind.MEDIA) {
            embedMedia(binding, units, embedder, context);
            return;
        }
        int batchSize = Math.max(1, embedder.getMaxBatchSize());
        List<Batch> batches = new ArrayList<>();
        for (int start = 0; start < units.size(); start += batchSize) {
            List<InferenceUnit> batch = units.subList(start, Math.min(start + batchSize, units.size()));
            batches.add(new Batch((embedded, ctx) -> embed(binding, batch, embedder, ctx, embedded), () -> {
                List<Request> singly = new ArrayList<>();
                // one bad image fails a whole batch; retry singly so the rest keep their vectors
                for (InferenceUnit unit : batch.size() == 1 ? List.<InferenceUnit>of() : batch) {
                    singly.add((embedded, ctx) -> embed(binding, List.of(unit), embedder, ctx, embedded));
                }
                return singly;
            }));
        }
        send(batches, embedder, context);
    }

    /** One engine call; adds what it embedded. */
    private interface Request {
        void send(List<Owned> embedded, ParseContext context) throws IOException, TikaException;
    }

    /** A request, and what goes in its place when the engine rejects it: nothing when that is the same request. */
    private record Batch(Request whole, Supplier<List<Request>> retries) {
    }

    /** What a batch embedded, its first rejection, and the failure that stops the task. */
    private record Outcome(List<Owned> embedded, TikaException rejected, Exception fatal) {
    }

    /**
     * Sends the batches, up to the engine's {@code maxConcurrentRequests} at once, and writes
     * what was embedded once per destination, in batch order: each write re-serializes the
     * whole field. A timeout, an {@link IOException} or a runtime failure stops the task: no
     * further batch starts, and the ones in flight finish and keep their vectors.
     */
    private static void send(List<Batch> batches, EmbeddingEngine embedder, ParseContext context)
            throws IOException, TikaException {
        List<Function<ParseContext, Outcome>> jobs = new ArrayList<>();
        for (Batch batch : batches) {
            jobs.add(ctx -> attempt(batch, ctx));
        }
        List<Owned> embedded = new ArrayList<>();
        TikaException rejected = null;
        Exception fatal = null;
        for (Outcome outcome : each(jobs, embedder.getMaxConcurrentRequests(),
                o -> o.fatal() != null, context)) {
            embedded.addAll(outcome.embedded());
            rejected = rejected == null ? outcome.rejected() : rejected;
            fatal = fatal == null ? outcome.fatal() : fatal;
        }
        if (fatal == null && Thread.currentThread().isInterrupted()) {
            fatal = new IOException("interrupted while sending");
        }
        write(embedded, fatal);
        if (fatal != null) {
            rethrow(fatal);
        }
        if (rejected != null) {
            throw rejected;
        }
    }

    private static void rethrow(Exception fatal) throws IOException, TikaException {
        if (fatal instanceof IOException e) {
            throw e;
        }
        if (fatal instanceof TikaException e) {
            throw e;
        }
        throw (RuntimeException) fatal;
    }

    /**
     * Runs the jobs, up to {@code threads} at once, and returns their results in job order.
     * Once a result {@code stops}, no further job starts; the ones running finish. No worker
     * outlives the call. An interrupted caller gets what finished and keeps its interrupt
     * flag: the jobs not run are missing from the results.
     */
    private static <T> List<T> each(List<Function<ParseContext, T>> jobs, int threads,
                                    Predicate<T> stops, ParseContext context) throws IOException {
        List<T> results = new ArrayList<>();
        if (threads <= 1 || jobs.size() <= 1) {
            for (Function<ParseContext, T> job : jobs) {
                T result = job.apply(context);
                results.add(result);
                if (stops.test(result)) {
                    break;
                }
            }
            return results;
        }
        // before any worker reads the context: this may write to it
        ParseTimeout.getOrCreate(context);
        ExecutorService pool = Executors.newFixedThreadPool(Math.min(threads, jobs.size()), r -> {
            Thread t = new Thread(r, "tika-embed-" + THREAD_ID.incrementAndGet());
            t.setDaemon(true);
            return t;
        });
        AtomicBoolean stop = new AtomicBoolean();
        List<Future<T>> futures = new ArrayList<>();
        boolean interrupted = false;
        try {
            for (Function<ParseContext, T> job : jobs) {
                futures.add(pool.submit(() -> {
                    if (stop.get()) {
                        return null;
                    }
                    // a context is single-threaded: one per job
                    ParseContext own = context;
                    if (context != null) {
                        own = new ParseContext();
                        own.copyFrom(context);
                    }
                    T result = job.apply(own);
                    if (stops.test(result)) {
                        stop.set(true);
                    }
                    return result;
                }));
            }
            for (Future<T> future : futures) {
                future.get();
            }
        } catch (InterruptedException e) {
            interrupted = true;
        } catch (ExecutionException e) {
            // rethrown below, once the workers are done
        } finally {
            pool.shutdownNow();
            interrupted |= join(pool);
        }
        try {
            for (Future<T> future : futures) {
                // not done: never started
                T result = future.isDone() ? future.get() : null;
                if (result != null) {
                    results.add(result);
                }
            }
        } catch (InterruptedException e) {
            interrupted = true;
        } catch (ExecutionException e) {
            // the jobs report every exception in their result, so this is an Error
            if (e.getCause() instanceof Error error) {
                throw error;
            }
            throw new IllegalStateException(e.getCause());
        } finally {
            if (interrupted) {
                Thread.currentThread().interrupt();
            }
        }
        return results;
    }

    /** Waits out the workers; true if the wait was interrupted. */
    private static boolean join(ExecutorService pool) {
        boolean interrupted = false;
        while (true) {
            try {
                if (pool.awaitTermination(1, TimeUnit.MINUTES)) {
                    return interrupted;
                }
            } catch (InterruptedException e) {
                interrupted = true;
            }
        }
    }

    // not a bad request: smaller requests would only add to the load
    private static void checkBusy(TikaException e) throws IOException {
        if (e instanceof HttpStatusException status && status.isBusy()) {
            throw new IOException("the engine is busy: " + e.getMessage(), e);
        }
    }

    /** The batch, then its retries if the engine rejected it. Never throws. */
    private static Outcome attempt(Batch batch, ParseContext context) {
        List<Owned> embedded = new ArrayList<>();
        TikaException rejected = null;
        try {
            try {
                batch.whole().send(embedded, context);
            } catch (TikaTimeoutException e) {
                throw e;
            } catch (TikaException e) {
                checkBusy(e);
                List<Request> retries = batch.retries().get();
                if (retries.isEmpty()) {
                    rejected = e;
                }
                for (Request retry : retries) {
                    try {
                        retry.send(embedded, context);
                    } catch (TikaTimeoutException single) {
                        throw single;
                    } catch (TikaException single) {
                        checkBusy(single);
                        rejected = rejected == null ? single : rejected;
                    }
                }
            }
        } catch (IOException | RuntimeException | TikaTimeoutException e) {
            return new Outcome(embedded, rejected, e);
        }
        return new Outcome(embedded, rejected, null);
    }

    /** Writes each destination's chunks at once; a write failure rides on the failure already in flight. */
    private static void write(List<Owned> embedded, Exception inFlight) throws IOException {
        for (List<Owned> byOwner : byOwner(embedded)) {
            List<Chunk> chunks = new ArrayList<>(byOwner.size());
            for (Owned o : byOwner) {
                chunks.add(o.chunk());
            }
            try {
                ChunkTarget.self(byOwner.get(0).owner())
                        .write(chunks, TikaCoreProperties.TIKA_CHUNKS.getName());
            } catch (IOException e) {
                if (inFlight == null) {
                    throw e;
                }
                inFlight.addSuppressed(e);
            }
        }
    }

    /** A chunk and the document it is written to. */
    private record Owned(Chunk chunk, Metadata owner) {
    }

    /**
     * Chunks every unit, then fills each request with the next {@code maxBatchSize} chunks in
     * order, so one request may hold a container's last chunks and an attachment's first.
     * {@code maxChunks} caps the chunks of the whole list; a document that loses chunks to it
     * gets a warning. A rejected request that spans documents is retried one document at a
     * time. A timeout or an {@link IOException} stops the task: the engine is not answering,
     * and every further request would wait as long. What was embedded is written first; see
     * {@link #send}.
     */
    private static void embedText(InferenceBinding binding, List<InferenceUnit> units,
                                  EmbeddingEngine embedder, ParseContext context)
            throws IOException, TikaException {
        List<Owned> owned = textChunks(binding, units);
        int batchSize = Math.max(1, embedder.getMaxBatchSize());
        List<Batch> batches = new ArrayList<>();
        for (int start = 0; start < owned.size(); start += batchSize) {
            List<Owned> batch = owned.subList(start, Math.min(start + batchSize, owned.size()));
            batches.add(new Batch((embedded, ctx) -> {
                vectors(batch, embedder, ctx);
                embedded.addAll(batch);
            }, () -> {
                List<Request> perDocument = new ArrayList<>();
                List<List<Owned>> documents = byOwner(batch);
                // one document: the same request again would get the same answer
                for (List<Owned> document : documents.size() == 1 ? List.<List<Owned>>of() : documents) {
                    perDocument.add((embedded, ctx) -> {
                        vectors(document, embedder, ctx);
                        embedded.addAll(document);
                    });
                }
                return perDocument;
            }));
        }
        send(batches, embedder, context);
    }

    /** The chunks of every unit, in order, capped at {@code maxChunks}: what a request is filled from. */
    private static List<Owned> textChunks(InferenceBinding binding, List<InferenceUnit> units) {
        List<Owned> owned = new ArrayList<>();
        for (InferenceUnit unit : units) {
            String text = unit.getText();
            List<TextChunker.Piece> pieces = binding.getChunker() == null
                    ? List.of(new TextChunker.Piece(0, text.length(), text))
                    : binding.getChunker().pieces(text);
            UnitMarkers markers = new UnitMarkers(text);
            for (TextChunker.Piece piece : pieces) {
                // the engine gets the text without the page, slide and sheet markers
                String own = piece.text();
                // a piece cut out of code has a fence its range does not
                String chunkText = own.length() == piece.end() - piece.start()
                        ? markers.strip(piece.start(), piece.end())
                        : new UnitMarkers(own).strip(0, own.length());
                if (chunkText.isBlank() && chunkText.length() < own.length()) {
                    continue;
                }
                Chunk chunk = new Chunk(chunkText, piece.start(), piece.end());
                for (int page : markers.units(piece.start(), piece.end())) {
                    chunk.getLocators().addPaginated(new PaginatedLocator(page));
                }
                chunk.setProducer(binding.getId());
                chunk.setModality(Modality.TEXT);
                owned.add(new Owned(chunk, unit.getDestination()));
            }
        }
        if (binding.getMaxChunks() >= 0 && owned.size() > binding.getMaxChunks()) {
            for (List<Owned> dropped : byOwner(owned.subList(binding.getMaxChunks(), owned.size()))) {
                dropped.get(0).owner().add(TikaCoreProperties.TIKA_META_EXCEPTION_WARNING,
                        "inference binding " + binding.getId() + " over maxChunks: skipped "
                                + dropped.size() + " chunks");
            }
            owned = owned.subList(0, binding.getMaxChunks());
        }
        return owned;
    }

    private static void vectors(List<Owned> batch, EmbeddingEngine embedder,
                                ParseContext context) throws IOException, TikaException {
        List<String> texts = new ArrayList<>(batch.size());
        for (Owned o : batch) {
            texts.add(o.chunk().getText());
        }
        List<float[]> vectors = embedder.embedTexts(texts, context);
        for (int i = 0; i < batch.size(); i++) {
            batch.get(i).chunk().setVector(vectors.get(i));
        }
    }

    /** Runs of chunks sharing a document, in first-seen order. */
    private static List<List<Owned>> byOwner(List<Owned> owned) {
        List<List<Owned>> groups = new ArrayList<>();
        Map<Metadata, List<Owned>> byOwner = new IdentityHashMap<>();
        for (Owned o : owned) {
            List<Owned> group = byOwner.get(o.owner());
            if (group == null) {
                group = new ArrayList<>();
                byOwner.put(o.owner(), group);
                groups.add(group);
            }
            group.add(o);
        }
        return groups;
    }

    /**
     * Cuts every unit on the document's {@code media} grid and embeds one channel per cell;
     * the cell's id is the chunk's correlator, so a second binding on the other channel writes
     * a chunk that groups with this one.
     * <p>
     * Contract, per unit: a unit without the channel is skipped; a unit whose probe fails is
     * reported once and the next unit runs. The cells are cut and sent a window at a time, a
     * window being the engine's {@code maxBatchSize} x {@code maxConcurrentRequests} cells:
     * its cuts share {@code media-formats.segmentThreads} cores between the ffmpeg running at
     * once, are sent like any other batches (see {@link #send}), written, and deleted before
     * the next window is cut. The duration is the file's own claim: at the first cell with
     * nothing in it the unit ends, with what came before it embedded and a warning on its
     * document. A cell whose cut fails or is over {@code maxBytes} is skipped and reported; a
     * request the engine rejects is retried one cell at a time from the same cut files. The
     * unit's temp dir is gone on every exit. A timeout or an
     * {@link IOException}, cutting or sending, stops the whole task; the windows before it,
     * and whatever the failing window embedded, are already written.
     */
    private static void embedMedia(InferenceBinding binding, List<InferenceUnit> units,
                                   EmbeddingEngine embedder, ParseContext context)
            throws IOException, TikaException {
        MediaConfig config = mediaConfig(context);
        MediaFormats formats = mediaFormats(context);
        if (!segmenter.available()) {
            for (InferenceUnit unit : units) {
                unit.getDestination().add(TikaCoreProperties.TIKA_META_EXCEPTION_WARNING,
                        "inference binding " + binding.getId()
                                + ": skipped, ffmpeg/ffprobe not on the PATH");
            }
            return;
        }
        Modality modality = binding.getModality();
        int cap = config.getMaxSegments() >= 0 ? config.getMaxSegments() : Integer.MAX_VALUE;
        if (binding.getMaxChunks() >= 0) {
            cap = Math.min(cap, binding.getMaxChunks());
        }
        int batchSize = Math.max(1, embedder.getMaxBatchSize());
        TikaException first = null;
        for (InferenceUnit unit : units) {
            MediaSegmenter.Probe probe;
            try {
                probe = segmenter.probe(unit.getPath(), formats, context);
            } catch (MediaSegmenter.Timeout t) {
                throw t;
            } catch (TikaException e) {
                // one unreadable file does not cost the others their vectors
                first = first == null ? e : first;
                continue;
            }
            if (modality == Modality.AUDIO ? !probe.hasAudio() : !probe.hasVideo()) {
                continue;
            }
            int cells = MediaSegmenter.count(probe.durationMs(), config, cap);
            Path dir = Files.createTempDirectory("tika-media-");
            // on disk at once: the cuts of one round of requests
            int window = (int) Math.min(Integer.MAX_VALUE,
                    (long) batchSize * Math.max(1, embedder.getMaxConcurrentRequests()));
            try {
                boolean ended = false;
                for (int from = 0, to = 0; from < cells && !ended; from = to) {
                    to = (int) Math.min((long) from + window, cells);
                    List<Cut> cuts = new ArrayList<>();
                    try {
                        // the cores are shared out: few cells get several threads each, many get one
                        int atOnce = Math.max(1, Math.min(to - from, formats.getSegmentThreads()));
                        int threads = formats.getSegmentThreads() / atOnce;
                        List<Function<ParseContext, Cut>> jobs = new ArrayList<>();
                        for (int i = from; i < to; i++) {
                            MediaSegmenter.Cell cell = MediaSegmenter.cell(i, probe.durationMs(), config);
                            jobs.add(ctx -> cut(binding, unit, cell, modality, dir, formats, threads, ctx));
                        }
                        for (Cut cut : each(jobs, atOnce, c -> c.fatal() != null, context)) {
                            if (cut.fatal() != null) {
                                rethrow(cut.fatal());
                            }
                            if (cut.pastEnd()) {
                                // the declared duration overstates the file: no later cell is cut
                                ended = true;
                                unit.getDestination().add(TikaCoreProperties.TIKA_META_EXCEPTION_WARNING,
                                        "inference binding " + binding.getId() + ": nothing to embed from "
                                                + cut.cell().startMs() + " ms on, of the "
                                                + probe.durationMs() + " ms the file declares");
                                break;
                            }
                            if (cut.rejected() != null) {
                                first = first == null ? cut.rejected() : first;
                            } else {
                                cuts.add(cut);
                            }
                        }
                        if (Thread.currentThread().isInterrupted()) {
                            throw new IOException("interrupted while cutting " + unit.getPath().getFileName());
                        }
                        List<Batch> batches = new ArrayList<>();
                        for (int start = 0; start < cuts.size(); start += batchSize) {
                            List<Cut> batch = cuts.subList(start, Math.min(start + batchSize, cuts.size()));
                            batches.add(new Batch((embedded, ctx) -> embedCuts(binding, unit, batch,
                                    modality, embedder, ctx, embedded), () -> {
                                List<Request> singly = new ArrayList<>();
                                for (Cut cut : batch.size() == 1 ? List.<Cut>of() : batch) {
                                    singly.add((embedded, ctx) -> embedCuts(binding, unit, List.of(cut),
                                            modality, embedder, ctx, embedded));
                                }
                                return singly;
                            }));
                        }
                        send(batches, embedder, context);
                    } catch (MediaSegmenter.Timeout | TikaTimeoutException t) {
                        throw t;
                    } catch (TikaException e) {
                        // a rejected request costs its cells; the next window still runs
                        first = first == null ? e : first;
                    } finally {
                        for (Cut cut : cuts) {
                            delete(cut.path());
                        }
                    }
                }
            } finally {
                deleteTree(dir);
            }
        }
        if (first != null) {
            throw first;
        }
    }

    private static MediaConfig mediaConfig(ParseContext context) throws IOException, TikaException {
        try {
            MediaConfig config = ParseContextConfig.getConfig(context, MediaConfig.KEY, MediaConfig.class,
                    new MediaConfig());
            // a programmatic block skipped the loader's check
            config.initialize();
            return config;
        } catch (TikaConfigException e) {
            throw new TikaException("invalid \"media\" in parse-context", e);
        }
    }

    private static MediaFormats mediaFormats(ParseContext context) throws TikaException {
        try {
            MediaFormats formats = MediaFormats.get(context);
            formats.initialize();
            return formats;
        } catch (TikaConfigException e) {
            throw new TikaException("invalid \"media-formats\" in parse-context", e);
        }
    }

    private static void deleteTree(Path dir) {
        try (Stream<Path> paths = Files.list(dir)) {
            paths.forEach(EmbedTask::delete);
            Files.deleteIfExists(dir);
        } catch (IOException ignored) {
            // as below
        }
    }

    private static void delete(Path path) {
        try {
            Files.deleteIfExists(path);
        } catch (IOException ignored) {
            // best effort; the file is under the JVM's temp dir
        }
    }

    /**
     * A cell's cut file, or why there is none: the cell alone is skipped, the task stops, or
     * (none of the three) the file ended before the cell.
     */
    private record Cut(MediaSegmenter.Cell cell, Path path, TikaException rejected, Exception fatal) {
        boolean pastEnd() {
            return path == null && rejected == null && fatal == null;
        }
    }

    /** One ffmpeg; a cut over maxBytes is deleted at once. Never throws. */
    private static Cut cut(InferenceBinding binding, InferenceUnit unit, MediaSegmenter.Cell cell,
                           Modality modality, Path dir, MediaFormats formats,
                           int threads, ParseContext context) {
        try {
            Path path = segmenter.cut(unit.getPath(), cell, modality, dir, formats, threads,
                    context);
            if (binding.getMaxBytes() >= 0 && Files.size(path) > binding.getMaxBytes()) {
                Files.deleteIfExists(path);
                return new Cut(cell, null,
                        new TikaException("segment " + cell.index() + " is over maxBytes"), null);
            }
            return new Cut(cell, path, null, null);
        } catch (MediaSegmenter.Timeout | TikaTimeoutException | IOException | RuntimeException e) {
            return new Cut(cell, null, null, e);
        } catch (MediaSegmenter.PastEnd e) {
            return new Cut(cell, null, null, null);
        } catch (TikaException e) {
            return new Cut(cell, null, e, null);
        }
    }

    /** One request for a batch of cuts. */
    private static void embedCuts(InferenceBinding binding, InferenceUnit unit, List<Cut> cuts,
                                  Modality modality, EmbeddingEngine embedder,
                                  ParseContext context, List<Owned> embedded)
            throws IOException, TikaException {
        List<MediaInput> inputs = new ArrayList<>(cuts.size());
        String mime = MediaSegmenter.mimeType(modality);
        for (Cut cut : cuts) {
            inputs.add(new MediaInput(Files.readAllBytes(cut.path()), mime, modality));
        }
        List<float[]> vectors = embedder.embedMedia(inputs, context);
        for (int i = 0; i < cuts.size(); i++) {
            Owned owned = cellChunk(binding, unit, cuts.get(i).cell(), modality);
            owned.chunk().setVector(vectors.get(i));
            embedded.add(owned);
        }
    }

    /** A cell's chunk, without its vector, tagged for the unit's destination. */
    private static Owned cellChunk(InferenceBinding binding, InferenceUnit unit,
                                   MediaSegmenter.Cell cell, Modality modality) {
        Chunk chunk = new Chunk(null, new Locators()
                .addTemporal(new TemporalLocator(cell.startMs(), cell.endMs())));
        chunk.setProducer(binding.getId());
        chunk.setModality(modality);
        chunk.setCorrelator(MediaSegmenter.correlator(unit.getTargetIdPath(), cell));
        ChunkTarget target = ChunkTarget.of(unit);
        target.tag(List.of(chunk));
        return new Owned(chunk, target.getMetadata());
    }

    /** Embeds the batch and adds each unit's chunk, tagged for its destination, to {@code embedded}. */
    private static void embed(InferenceBinding binding, List<InferenceUnit> batch,
                              EmbeddingEngine embedder, ParseContext context, List<Owned> embedded)
            throws IOException, TikaException {
        List<byte[]> images = new ArrayList<>(batch.size());
        List<String> mimeTypes = new ArrayList<>(batch.size());
        for (InferenceUnit unit : batch) {
            images.add(unit.getBytes());
            mimeTypes.add(unit.getType().getBaseType().toString());
        }
        List<float[]> vectors = embedder.embedImages(images, mimeTypes, context);
        for (int i = 0; i < batch.size(); i++) {
            Owned owned = unitChunk(binding, batch.get(i));
            owned.chunk().setVector(vectors.get(i));
            embedded.add(owned);
        }
    }

    /** An image's or a page's chunk, without its vector, tagged for the unit's destination. */
    private static Owned unitChunk(InferenceBinding binding, InferenceUnit unit) {
        Locators locators = new Locators();
        String page = unit.getTarget().get(TikaPagedText.PAGE_NUMBER);
        if (unit.getPage() > 0) {
            locators.addPaginated(new PaginatedLocator(unit.getPage()));
        } else if (page != null) {
            locators.addPaginated(new PaginatedLocator(Integer.parseInt(page)));
        }
        Chunk chunk = new Chunk(null, locators);
        chunk.setProducer(binding.getId());
        chunk.setModality(binding.getModality());
        ChunkTarget target = ChunkTarget.of(unit);
        target.tag(List.of(chunk));
        return new Owned(chunk, target.getMetadata());
    }

    /**
     * The chunks {@link #run} would send, into the window instead: the same code builds them,
     * and nothing here reaches an engine or the documents' metadata. Returns the first
     * candidate-level rejection (a segment that would not cut, a file that would not probe),
     * which costs the window that candidate and nothing else; throws what stops the window.
     */
    private static TikaException capture(InferenceBinding binding, List<InferenceUnit> units,
                                         ChunkCapture capture, ParseContext context)
            throws IOException, TikaException {
        if (binding.getInput() == InputKind.TEXT) {
            for (Owned owned : textChunks(binding, units)) {
                int index = capture.claim();
                long bytes = owned.chunk().getText().getBytes(StandardCharsets.UTF_8).length;
                if (capture.admit(index, bytes)) {
                    capture.put(index, ChunkSerializer.toJson(owned.chunk()));
                } else if (capture.isFull()) {
                    return null;
                }
            }
            return null;
        }
        if (binding.getInput() == InputKind.MEDIA) {
            return captureMedia(binding, units, capture, context);
        }
        // images and pages: the dispatcher admitted these units, in this order
        List<Integer> admitted = capture.admitted();
        if (admitted.size() != units.size()) {
            throw new TikaException("chunk window admitted " + admitted.size() + " units, got "
                    + units.size());
        }
        for (int i = 0; i < units.size(); i++) {
            InferenceUnit unit = units.get(i);
            capture.put(admitted.get(i), ChunkSerializer.toJson(unitChunk(binding, unit).chunk()),
                    unit.getType().getBaseType().toString(), unit.getPath());
        }
        return null;
    }

    /**
     * As {@link #embedMedia}, cutting only the cells of the window: the ones before it are
     * numbered from the probe alone, and cutting stops with the wave that fills it.
     */
    private static TikaException captureMedia(InferenceBinding binding, List<InferenceUnit> units,
                                              ChunkCapture capture, ParseContext context)
            throws IOException, TikaException {
        MediaConfig config = mediaConfig(context);
        MediaFormats formats = mediaFormats(context);
        if (!segmenter.available()) {
            // as the embed run: the file's audio and video are skipped, and said to be
            return new TikaException("ffmpeg/ffprobe not on the PATH");
        }
        Modality modality = binding.getModality();
        int cap = config.getMaxSegments() >= 0 ? config.getMaxSegments() : Integer.MAX_VALUE;
        if (binding.getMaxChunks() >= 0) {
            cap = Math.min(cap, binding.getMaxChunks());
        }
        String mime = MediaSegmenter.mimeType(modality);
        TikaException first = null;
        for (InferenceUnit unit : units) {
            if (capture.isFull()) {
                break;
            }
            MediaSegmenter.Probe probe;
            try {
                probe = segmenter.probe(unit.getPath(), formats, context);
            } catch (MediaSegmenter.Timeout t) {
                throw t;
            } catch (TikaException e) {
                first = first == null ? e : first;
                continue;
            }
            if (modality == Modality.AUDIO ? !probe.hasAudio() : !probe.hasVideo()) {
                continue;
            }
            int cells = MediaSegmenter.count(probe.durationMs(), config, cap);
            long cutEndMs = cells == 0 ? 0
                    : MediaSegmenter.cell(cells - 1, probe.durationMs(), config).endMs();
            if (cells == cap && cutEndMs < probe.durationMs()
                    && capture.getWindow().getIndex() == 0) {
                // said once, on the first window: the rest of the file is not coming
                unit.getDestination().add(TikaCoreProperties.TIKA_META_EXCEPTION_WARNING,
                        binding.getId() + ": " + cap + " segments is the limit; nothing after "
                                + cutEndMs / 1000 + " s of "
                                + probe.durationMs() / 1000 + " s is cut");
            }
            int base = capture.claimed();
            capture.skip(cells);
            int from = 0;
            while (from < cells && !capture.wants(base + from)) {
                from++;
            }
            if (from == cells) {
                continue;
            }
            Path dir = Files.createTempDirectory("tika-media-");
            try {
                // one cut first: its size says how many more the window has room for
                int width = 1;
                long largest = 0;
                boolean ended = false;
                for (int start = from; start < cells && !capture.isFull() && !ended; ) {
                    int wave = (int) Math.min(width, (long) cells - start);
                    int threads = Math.max(1, formats.getSegmentThreads() / wave);
                    List<Function<ParseContext, Cut>> jobs = new ArrayList<>();
                    for (int i = start; i < start + wave; i++) {
                        MediaSegmenter.Cell cell = MediaSegmenter.cell(i, probe.durationMs(), config);
                        jobs.add(ctx -> cut(binding, unit, cell, modality, dir, formats, threads, ctx));
                    }
                    start += wave;
                    for (Cut cut : each(jobs, wave, c -> c.fatal() != null, context)) {
                        if (cut.fatal() != null) {
                            rethrow(cut.fatal());
                        }
                        if (cut.pastEnd()) {
                            // the declared duration overstates the file: no later cell is cut
                            ended = true;
                            unit.getDestination().add(TikaCoreProperties.TIKA_META_EXCEPTION_WARNING,
                                    "inference binding " + binding.getId() + ": nothing to embed from "
                                            + cut.cell().startMs() + " ms on, of the "
                                            + probe.durationMs() + " ms the file declares");
                            break;
                        }
                        if (cut.rejected() != null) {
                            first = first == null ? cut.rejected() : first;
                            continue;
                        }
                        int index = base + cut.cell().index();
                        long bytes = ChunkCapture.encodedLength(Files.size(cut.path()));
                        largest = Math.max(largest, bytes);
                        if (capture.admit(index, bytes)) {
                            capture.put(index, ChunkSerializer.toJson(
                                    cellChunk(binding, unit, cut.cell(), modality).chunk()),
                                    mime, cut.path());
                        }
                    }
                    if (Thread.currentThread().isInterrupted()) {
                        throw new IOException("interrupted while cutting " + unit.getPath().getFileName());
                    }
                    if (largest > 0) {
                        long room = capture.remaining() / largest;
                        if (room == 0 && start < cells && !ended) {
                            capture.stopAt(base + start);
                        }
                        width = (int) Math.max(1, Math.min(formats.getSegmentThreads(), room));
                    }
                }
            } finally {
                deleteTree(dir);
            }
        }
        return first;
    }
}
