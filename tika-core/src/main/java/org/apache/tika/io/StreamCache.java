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
package org.apache.tika.io;

import java.io.BufferedOutputStream;
import java.io.Closeable;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.io.RandomAccessFile;
import java.nio.channels.SeekableByteChannel;
import java.nio.file.Path;
import java.util.Arrays;

import org.apache.tika.exception.TempLimitReachedException;

/**
 * Package-private cache that stores bytes in memory up to a threshold,
 * then spills to a temporary file. Supports reading from any offset.
 */
class StreamCache implements Closeable {

    private static final int DEFAULT_MEMORY_THRESHOLD = 1024 * 1024; // 1MB

    // Max size of the in-memory byte[] (a single JVM array); with a budget we grow past the
    // per-object threshold but never past this.
    private static final int MAX_ARRAY_SIZE = Integer.MAX_VALUE - 8;

    private final int memoryThreshold;
    private final TemporaryResources tmp;

    // Optional shared memory budget; when non-null it governs the memory-vs-spill decision
    // instead of the fixed per-object memoryThreshold.
    private final CacheMemoryBudget budget;
    private long reserved;
    // In-memory channels handed out that still reference memoryBuffer (see maybeReleaseReserved)
    private int channelPins;

    // Memory storage (null after spill)
    private byte[] memoryBuffer;
    private int memorySize;

    // File storage (null until spill)
    private String suffix;
    private Path spillFile;
    // one long-lived read handle; opening per read cost ~37x on byte-at-a-time readers
    private RandomAccessFile reader;
    // a window over the spill file: byte-at-a-time readers otherwise pay a seek and a read each
    private final byte[] window = new byte[8192];
    private long windowStart = -1;
    private int windowLength;
    private OutputStream spillOutputStream;
    // what spillOutputStream buffers; closed directly after a failure, never flushed again
    private OutputStream spillRaw;
    private long totalSize;

    private boolean closed;
    // a write to the spill file failed: the cache has a hole and is never usable again
    private Exception failure;

    /**
     * Suffix up front: a threshold spill precedes any getPath(suffix) call (TIKA-3903).
     * A non-null {@code budget} allows in-memory growth past the per-object threshold.
     */
    StreamCache(TemporaryResources tmp, String suffix, CacheMemoryBudget budget) {
        this(tmp, suffix, DEFAULT_MEMORY_THRESHOLD, budget);
    }

    StreamCache(TemporaryResources tmp, String suffix, int memoryThreshold, CacheMemoryBudget budget) {
        this.tmp = tmp;
        this.suffix = suffix;
        this.memoryThreshold = memoryThreshold;
        this.budget = budget;
        this.memoryBuffer = new byte[Math.min(memoryThreshold, 8192)];
        this.memorySize = 0;
        this.totalSize = 0;
    }

    /**
     * Append a single byte to the cache.
     */
    void append(int b) throws IOException {
        checkUsable();

        if (memoryBuffer != null && canKeepInMemory(1)) {
            ensureMemoryCapacity(memorySize + 1);
            memoryBuffer[memorySize++] = (byte) b;
        } else {
            spillToFile();
            try {
                spillOutputStream.write(b);
            } catch (IOException | TempLimitReachedException e) {
                fail(e);
                throw e;
            }
        }
        totalSize++;
    }

    /**
     * Append multiple bytes to the cache.
     */
    void append(byte[] b, int off, int len) throws IOException {
        checkUsable();

        if (memoryBuffer != null && canKeepInMemory(len)) {
            ensureMemoryCapacity(memorySize + len);
            System.arraycopy(b, off, memoryBuffer, memorySize, len);
            memorySize += len;
        } else {
            spillToFile();
            try {
                spillOutputStream.write(b, off, len);
            } catch (IOException | TempLimitReachedException e) {
                fail(e);
                throw e;
            }
        }
        totalSize += len;
    }

    private void checkUsable() throws IOException {
        if (closed) {
            throw new IOException("StreamCache is closed");
        }
        if (failure instanceof IOException) {
            throw (IOException) failure;
        }
        if (failure != null) {
            throw (RuntimeException) failure;
        }
    }

    /**
     * The bytes that could not be written are gone from the source too, so nothing read
     * from this cache afterwards could be trusted: every later call rethrows {@code e}.
     */
    private void fail(Exception e) {
        failure = e;
        memoryBuffer = null;
        memorySize = 0;
        maybeReleaseReserved();
        OutputStream raw = spillRaw;
        spillOutputStream = null;
        spillRaw = null;
        // not the buffered stream: its close would flush, and fail the same way again
        if (raw != null) {
            try {
                raw.close();
            } catch (IOException ignored) {
                //the first failure is the one to report
            }
        }
    }

    /**
     * Decide whether {@code additional} more bytes can stay in memory. Content up to the
     * per-object threshold always may (budget or not, so budget exhaustion is never worse
     * than the no-budget default); beyond it, the shared budget must cover the *capacity*
     * the backing array will actually grow to (arrays grow in doubling steps, so logical
     * bytes would under-count real heap). Invariant:
     * {@code reserved == max(0, memoryBuffer.length - memoryThreshold)}.
     */
    private boolean canKeepInMemory(int additional) {
        long needed = memorySize + (long) additional;
        if (needed <= memoryThreshold) {
            return true;
        }
        if (budget == null || needed > MAX_ARRAY_SIZE) {
            return false;
        }
        if (needed <= memoryBuffer.length) {
            return true;
        }
        long targetCapacity =
                Math.min(MAX_ARRAY_SIZE, Math.max((long) memoryBuffer.length * 2, needed));
        long delta = targetCapacity - Math.max(memoryThreshold, memoryBuffer.length);
        if (budget.tryReserve(delta) != delta) {
            return false;
        }
        reserved += delta;
        return true;
    }

    /** Releases the reservation once the buffer is no longer held by this cache (spilled or
     *  closed) AND no handed-out in-memory channel still pins the array. */
    private void maybeReleaseReserved() {
        if (budget != null && reserved > 0 && channelPins == 0 &&
                (closed || memoryBuffer == null)) {
            budget.release(reserved);
            reserved = 0;
        }
    }

    private void ensureMemoryCapacity(int needed) {
        if (needed <= memoryBuffer.length) {
            return;
        }
        // With a budget, growth is capped at the reserved capacity (see canKeepInMemory)
        long cap = (budget == null) ? memoryThreshold
                : Math.min((long) memoryThreshold + reserved, MAX_ARRAY_SIZE);
        int newSize = (int) Math.min(cap, Math.max((long) memoryBuffer.length * 2, needed));
        byte[] newBuffer = new byte[newSize];
        System.arraycopy(memoryBuffer, 0, newBuffer, 0, memorySize);
        memoryBuffer = newBuffer;
    }

    private void spillToFile() throws IOException {
        checkUsable();
        if (spillFile != null) {
            return; // Already spilled
        }

        spillFile = tmp.createTempFile(suffix);
        // registered after the file so tmp.close() releases these handles before deleting it,
        // and so a caller that disposes tmp without closing this cache does not leak them
        tmp.addResource(this);
        spillRaw = tmp.newOutputStream(spillFile);
        spillOutputStream = new BufferedOutputStream(spillRaw);

        // Write existing memory content to file
        if (memorySize > 0) {
            try {
                spillOutputStream.write(memoryBuffer, 0, memorySize);
            } catch (IOException | TempLimitReachedException e) {
                fail(e);
                throw e;
            }
        }

        // Release memory buffer
        memoryBuffer = null;
        memorySize = 0;
        maybeReleaseReserved();
    }

    /**
     * Read a single byte at the given position.
     */
    int readAt(long position) throws IOException {
        checkUsable();
        if (position < 0 || position >= totalSize) {
            return -1;
        }

        if (memoryBuffer != null) {
            return memoryBuffer[(int) position] & 0xFF;
        }
        if (position < windowStart || position >= windowStart + windowLength) {
            flushSpillStream();
            RandomAccessFile raf = reader();
            raf.seek(position);
            windowLength = Math.max(0, raf.read(window, 0, window.length));
            windowStart = position;
            if (windowLength == 0) {
                return -1;
            }
        }
        return window[(int) (position - windowStart)] & 0xFF;
    }

    /**
     * Read multiple bytes starting at the given position.
     */
    int readAt(long position, byte[] b, int off, int len) throws IOException {
        checkUsable();
        if (position < 0 || position >= totalSize) {
            return -1;
        }

        int available = (int) Math.min(len, totalSize - position);

        if (memoryBuffer != null) {
            System.arraycopy(memoryBuffer, (int) position, b, off, available);
            return available;
        }
        if (position >= windowStart && position + available <= windowStart + windowLength) {
            System.arraycopy(window, (int) (position - windowStart), b, off, available);
            return available;
        }
        flushSpillStream();
        RandomAccessFile raf = reader();
        raf.seek(position);
        return raf.read(b, off, available);
    }

    /** The drain is complete: give the doubling slack back to the budget. */
    void trim() {
        if (memoryBuffer == null || memoryBuffer.length - memorySize <= 8192) {
            return;
        }
        memoryBuffer = Arrays.copyOf(memoryBuffer, Math.max(memorySize, 1));
        long target = Math.max(0, (long) memoryBuffer.length - memoryThreshold);
        if (budget != null && reserved > target) {
            budget.release(reserved - target);
            reserved = target;
        }
    }

    /**
     * Get an InputStream that reads from the given offset.
     */
    InputStream getInputStreamFrom(long offset) throws IOException {
        return new CacheInputStream(offset);
    }

    private RandomAccessFile reader() throws IOException {
        if (reader == null) {
            reader = new RandomAccessFile(spillFile.toFile(), "r");
        }
        return reader;
    }

    private void flushSpillStream() throws IOException {
        if (spillOutputStream != null) {
            try {
                spillOutputStream.flush();
            } catch (IOException | TempLimitReachedException e) {
                fail(e);
                throw e;
            }
        }
    }

    /**
     * Force all content to a file and return the path.
     * After this call, the cache is in file-backed mode.
     */
    Path toFile() throws IOException {
        checkUsable();
        if (spillFile == null) {
            spillToFile();
        }
        flushSpillStream();
        return spillFile;
    }

    /**
     * Finish writing (drain remaining source bytes) and return the file path.
     */
    Path toFile(InputStream remainingSource, String suffix) throws IOException {
        this.suffix = suffix;
        // Copy remaining bytes from source
        byte[] buffer = new byte[8192];
        int n;
        while ((n = remainingSource.read(buffer)) != -1) {
            append(buffer, 0, n);
        }
        return toFile();
    }

    /**
     * Number of bytes currently cached.
     */
    long size() {
        return totalSize;
    }

    /**
     * The spill file, or null while the content is still in memory or after a failed
     * write left the file incomplete. Never creates one.
     */
    Path spillFilePath() {
        return failure == null ? spillFile : null;
    }

    boolean isFileBacked() {
        return failure == null && spillFile != null;
    }

    /**
     * If the full content is currently held in memory (not spilled, not closed), returns a
     * read-only random-access channel over it (no copy, no disk). Otherwise {@code null}.
     * The caller is responsible only for content that has actually been cached so far.
     */
    SeekableByteChannel getInMemorySeekableByteChannel() {
        if (closed || memoryBuffer == null) {
            return null;
        }
        // The channel pins the array: the budget reservation is held until this cache no
        // longer needs the buffer (spill/close) AND all handed-out channels are closed.
        channelPins++;
        return new MemorySeekableByteChannel(memoryBuffer, memorySize, () -> {
            channelPins--;
            maybeReleaseReserved();
        });
    }

    @Override
    public void close() throws IOException {
        if (closed) {
            return;
        }
        closed = true;
        memoryBuffer = null;
        maybeReleaseReserved();
        // not the buffered stream: its flush could be refused, for bytes about to be deleted
        OutputStream out = spillRaw;
        RandomAccessFile raf = reader;
        spillOutputStream = null;
        spillRaw = null;
        reader = null;
        TemporaryResources.closeAll(out, raf);   // both, even if one throws; file deletion is tmp's
    }

    /**
     * Inner class for reading from the cache at a specific offset.
     */
    private class CacheInputStream extends InputStream {
        private long position;

        CacheInputStream(long startOffset) {
            this.position = startOffset;
        }

        @Override
        public int read() throws IOException {
            if (position >= totalSize) {
                return -1;
            }
            int b = readAt(position);
            if (b != -1) {
                position++;
            }
            return b;
        }

        @Override
        public int read(byte[] b, int off, int len) throws IOException {
            if (len == 0) {
                return 0;
            }
            if (position >= totalSize) {
                return -1;
            }
            int n = StreamCache.this.readAt(position, b, off, len);
            if (n > 0) {
                position += n;
            }
            return n;
        }
    }
}
