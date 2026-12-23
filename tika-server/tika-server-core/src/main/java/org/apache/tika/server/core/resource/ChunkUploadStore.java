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

import java.io.Closeable;
import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.function.LongSupplier;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * The uploads /chunk holds. Every request's file is spooled here while it is parsed and is
 * deleted with the request unless the request {@link #keep keeps} it under a key for the
 * caller's next window. Kept uploads total at most {@code maxBytes}; one is dropped
 * {@code ttlMillis} after its last use, or sooner, the longest idle first, to make room for
 * another. Keys are random: one names a file only to whoever was handed it, and no key a
 * caller sends is ever part of a path.
 */
public class ChunkUploadStore implements Closeable {

    private static final Logger LOG = LoggerFactory.getLogger(ChunkUploadStore.class);
    private static final String PREFIX = "tika-chunk-";

    /** An upload in use by one request. */
    public final class Upload implements Closeable {
        private final Entry entry;
        private boolean closed;

        private Upload(Entry entry) {
            this.entry = entry;
        }

        /** The key it is kept under, null when it is not kept. */
        public String key() {
            synchronized (ChunkUploadStore.this) {
                return entry.kept ? entry.key : null;
            }
        }

        /** The file's name in the input temp directory, as the fetcher takes it. */
        public String relativeName() {
            return entry.path.getFileName().toString();
        }

        public long size() {
            return entry.size;
        }

        /** The caller's name for it: a hint for detection, and nothing else. */
        public String fileName() {
            return entry.fileName;
        }

        /** The request it served did something for its caller: the time to live starts over. */
        public void touch() {
            synchronized (ChunkUploadStore.this) {
                entry.lastUsedNanos = clock.getAsLong();
            }
        }

        @Override
        public void close() {
            synchronized (ChunkUploadStore.this) {
                if (closed) {
                    return;
                }
                closed = true;
                entry.inUse--;
                if (!entry.kept && entry.inUse == 0) {
                    release(entry);
                }
            }
        }
    }

    private static final class Entry {
        private final String key;
        private final Path path;
        private final long size;
        private final String fileName;
        private int inUse;
        private long lastUsedNanos;
        private boolean kept;
        // counted in used: from keep until the file is deleted
        private boolean charged;
        // taken out of the store: not to be kept again
        private boolean dropped;

        private Entry(String key, Path path, long size, String fileName) {
            this.key = key;
            this.path = path;
            this.size = size;
            this.fileName = fileName;
        }
    }

    private final Path directory;
    private final long maxBytes;
    private final long ttlNanos;
    private final Map<String, Entry> entries = new HashMap<>();
    private final ScheduledExecutorService sweeper;
    private final LongSupplier clock;
    private long used;

    public ChunkUploadStore(Path directory, long maxBytes, long ttlMillis) {
        this(directory, maxBytes, ttlMillis, System::nanoTime);
    }

    /** {@code nanoClock} in place of the system's, for a test that cannot wait. */
    ChunkUploadStore(Path directory, long maxBytes, long ttlMillis, LongSupplier nanoClock) {
        this.clock = nanoClock;
        this.directory = directory;
        this.maxBytes = maxBytes;
        this.ttlNanos = TimeUnit.MILLISECONDS.toNanos(ttlMillis);
        if (maxBytes > 0) {
            sweeper = Executors.newSingleThreadScheduledExecutor(r -> {
                Thread t = new Thread(r, "tika-chunk-store-sweeper");
                t.setDaemon(true);
                return t;
            });
            long period = Math.max(1000, ttlMillis / 4);
            sweeper.scheduleWithFixedDelay(this::sweep, period, period, TimeUnit.MILLISECONDS);
        } else {
            sweeper = null;
        }
    }

    /** Spools the body for this request; it is gone with the request unless {@link #keep kept}. */
    public Upload spool(InputStream body, String fileName) throws IOException {
        String key = UUID.randomUUID().toString();
        Path path = directory.resolve(PREFIX + key);
        long size;
        try {
            size = Files.copy(body, path, StandardCopyOption.REPLACE_EXISTING);
        } catch (IOException | RuntimeException e) {
            delete(path);
            throw e;
        }
        Entry entry = new Entry(key, path, size, fileName);
        entry.inUse = 1;
        return new Upload(entry);
    }

    /**
     * Keeps the upload past its request, if it fits once the idle uploads that have waited
     * longest are dropped. False when it does not, or when nothing is kept.
     */
    public synchronized boolean keep(Upload upload) {
        Entry entry = upload.entry;
        if (entry.kept) {
            return true;
        }
        if (upload.closed || entry.dropped || maxBytes <= 0 || entry.size > maxBytes) {
            return false;
        }
        if (used + entry.size > maxBytes) {
            List<Entry> idle = new ArrayList<>();
            long idleBytes = 0;
            for (Entry e : entries.values()) {
                if (e.inUse == 0) {
                    idle.add(e);
                    idleBytes += e.size;
                }
            }
            if (used - idleBytes + entry.size > maxBytes) {
                return false;
            }
            idle.sort(Comparator.comparingLong(e -> e.lastUsedNanos));
            for (Entry e : idle) {
                if (used + entry.size <= maxBytes) {
                    break;
                }
                entries.remove(e.key);
                drop(e);
            }
        }
        used += entry.size;
        entry.charged = true;
        entry.kept = true;
        entry.lastUsedNanos = clock.getAsLong();
        entries.put(entry.key, entry);
        return true;
    }

    /** The upload kept under the key, or null when there is none: unknown, expired or removed. */
    public synchronized Upload get(String key) {
        Entry entry = key == null ? null : entries.get(key);
        if (entry == null || expired(entry)) {
            return null;
        }
        entry.inUse++;
        return new Upload(entry);
    }

    /** Whether the key named a kept upload. A request still reading it keeps its file until it ends. */
    public synchronized boolean remove(String key) {
        Entry entry = key == null ? null : entries.remove(key);
        if (entry == null) {
            return false;
        }
        drop(entry);
        return true;
    }

    /** Bytes of kept uploads, and of removed ones a request is still reading. */
    public synchronized long keptBytes() {
        return used;
    }

    private boolean expired(Entry entry) {
        return entry.inUse == 0 && clock.getAsLong() - entry.lastUsedNanos > ttlNanos;
    }

    private synchronized void sweep() {
        entries.values().removeIf(entry -> {
            if (!expired(entry)) {
                return false;
            }
            drop(entry);
            return true;
        });
    }

    // holds the lock; the caller has taken the entry out of the map
    private void drop(Entry entry) {
        entry.kept = false;
        entry.dropped = true;
        if (entry.inUse == 0) {
            release(entry);
        }
    }

    // holds the lock; nothing reads the file any more
    private void release(Entry entry) {
        if (entry.charged) {
            used -= entry.size;
            entry.charged = false;
        }
        delete(entry.path);
    }

    private static void delete(Path path) {
        try {
            Files.deleteIfExists(path);
        } catch (IOException e) {
            LOG.warn("could not delete a chunk upload: {}", path.getFileName(), e);
        }
    }

    @Override
    public synchronized void close() {
        if (sweeper != null) {
            sweeper.shutdownNow();
        }
        for (Entry entry : entries.values()) {
            delete(entry.path);
        }
        entries.clear();
        used = 0;
    }
}
