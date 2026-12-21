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
package org.apache.tika.parser.inference;

import java.io.Closeable;
import java.io.IOException;
import java.io.OutputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

import org.apache.tika.config.TempLimits;
import org.apache.tika.config.TransientParseState;
import org.apache.tika.io.TemporaryResources;
import org.apache.tika.parser.ParseContext;

/**
 * Where a parse puts the chunks of a {@link ChunkWindow}. While one is in the context the
 * dispatcher and its tasks produce their chunks as usual and hand them here instead of to an
 * engine. Producers {@link #claim} a number for every candidate in order, work only on the
 * ones the window {@link #wants}, and {@link #admit} each by size before they {@link #put}
 * it. The first candidate that does not fit closes the window; nothing after it is taken, so
 * a window is always a run of consecutive candidates.
 *
 * @since Apache Tika 4.4
 */
public final class ChunkCapture implements TransientParseState, Closeable {

    /** One chunk: its JSON object, and for an image or a media segment the file and its type. */
    public record Entry(int index, String json, String mimeType, Path file, long size) {
    }

    private final ChunkWindow window;
    private final InferenceDispatcher dispatcher;
    private final TemporaryResources tmp = new TemporaryResources();
    private final List<Entry> entries = new ArrayList<>();
    private final List<Integer> admitted = new ArrayList<>();
    private int claimed;
    private int stoppedAt = -1;
    private long used;
    private String failure;

    public ChunkCapture(ChunkWindow window, InferenceDispatcher dispatcher) {
        this.window = window;
        this.dispatcher = dispatcher;
    }

    /** Charges this capture's files to the parse's temp budget; call once it is seeded. */
    public void applyTempLimits(ParseContext context) {
        TempLimits.apply(tmp, context);
    }

    public static ChunkCapture get(ParseContext context) {
        return context == null ? null : context.get(ChunkCapture.class);
    }

    public ChunkWindow getWindow() {
        return window;
    }

    /** The dispatcher built for this window; it runs in place of the configured one. */
    public InferenceDispatcher getDispatcher() {
        return dispatcher;
    }

    /** The next candidate's number. */
    public int claim() {
        return claimed++;
    }

    /** Numbers {@code n} candidates nobody will produce. */
    public void skip(int n) {
        claimed += n;
    }

    public int claimed() {
        return claimed;
    }

    /** Whether the candidate is worth producing: in the window, and the window still open. */
    public boolean wants(int index) {
        return !window.isProbe() && stoppedAt < 0 && index >= window.getIndex();
    }

    /** Whether the window is closed: a candidate did not fit. */
    public boolean isFull() {
        return stoppedAt >= 0;
    }

    /**
     * Takes the candidate if it fits or is the window's first; otherwise closes the window
     * at it. {@code payloadBytes} is as {@link ChunkWindow#getMaxBytes} counts them.
     */
    public boolean admit(int index, long payloadBytes) {
        if (!wants(index)) {
            return false;
        }
        if (!admitted.isEmpty() && used + payloadBytes > window.getMaxBytes()) {
            stoppedAt = index;
            return false;
        }
        used += payloadBytes;
        admitted.add(index);
        return true;
    }

    /** Payload bytes the window still has room for; never negative. */
    public long remaining() {
        return Math.max(0, window.getMaxBytes() - used);
    }

    /**
     * Closes a window that holds something at a candidate not worth producing: it would
     * not fit. The next window starts there.
     */
    public void stopAt(int index) {
        if (stoppedAt < 0 && !admitted.isEmpty()) {
            stoppedAt = index;
        }
    }

    /** The admitted candidates, in order. */
    public List<Integer> admitted() {
        return Collections.unmodifiableList(admitted);
    }

    /** An admitted text chunk. */
    public void put(int index, String json) {
        entries.add(new Entry(index, json, null, null, -1));
    }

    /** An admitted chunk with a payload file, which is copied: the caller's is its own to delete. */
    public void put(int index, String json, String mimeType, Path source) throws IOException {
        Path copy = tmp.createTempFile();
        try (OutputStream out = tmp.newOutputStream(copy)) {
            Files.copy(source, out);
        }
        entries.add(new Entry(index, json, mimeType, copy, Files.size(copy)));
    }

    /** A file of this capture's own, deleted with it; write it through {@link #newOutputStream}. */
    public Path createTempFile() throws IOException {
        return tmp.createTempFile();
    }

    public OutputStream newOutputStream(Path tempFile) throws IOException {
        return tmp.newOutputStream(tempFile);
    }

    public List<Entry> entries() {
        return Collections.unmodifiableList(entries);
    }

    /** The first candidate of the next window, or -1 when this one reached the last. */
    public int next() {
        return stoppedAt;
    }

    /**
     * The producer stopped on a failure, not at the end: the window closes after what it
     * holds, so the candidates it did not reach are still to come, and the failure is kept
     * for whoever reads the window.
     */
    public void fail(String message) {
        failure = message == null ? "failed" : message;
        if (stoppedAt < 0) {
            stoppedAt = admitted.isEmpty() ? window.getIndex()
                    : admitted.get(admitted.size() - 1) + 1;
        }
    }

    /** Why the producer stopped early; null when it did not. */
    public String failure() {
        return failure;
    }

    /** The payload size of a file as a window counts it: its base64 length. */
    public static long encodedLength(long bytes) {
        return (bytes + 2) / 3 * 4;
    }

    @Override
    public void close() throws IOException {
        tmp.close();
    }
}
