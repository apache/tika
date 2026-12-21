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
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * The uploads /chunk holds: every request's file while it is parsed, and, within
 * {@code maxBytes}, the ones kept under a key for the caller's next window. A kept upload is
 * dropped {@code ttlMillis} after its last use. Keys are random: one names a file only to
 * whoever was handed it.
 */
public class ChunkUploadStore implements Closeable {

    private static final Logger LOG = LoggerFactory.getLogger(ChunkUploadStore.class);
    private static final String PREFIX = "tika-chunk-";

    /** An upload in use by a request; {@code key} is null when it is not kept. */
    public final class Upload implements Closeable {
        private final Entry entry;
        private final boolean kept;

        private Upload(Entry entry, boolean kept) {
            this.entry = entry;
            this.kept = kept;
        }

        public String key() {
            return kept ? entry.key : null;
        }

        /** The file's name in the input temp directory, as the fetcher takes it. */
        public String relativeName() {
            return entry.path.getFileName().toString();
        }

        public long size() {
            return entry.size;
        }

        public String fileName() {
            return entry.fileName;
        }

        @Override
        public void close() {
            if (!kept) {
                delete(entry.path);
                return;
            }
            synchronized (ChunkUploadStore.this) {
                entry.inUse--;
                entry.lastUsedNanos = System.nanoTime();
                if (entry.removed && entry.inUse == 0) {
                    delete(entry.path);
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
        private boolean removed;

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
    private final Map<String, Entry> entries = new ConcurrentHashMap<>();
    private final ScheduledExecutorService sweeper;
    private long used;

    public ChunkUploadStore(Path directory, long maxBytes, long ttlMillis) {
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

    /** Spools the body, and keeps it under a key if the store has room. */
    public Upload add(InputStream body, String fileName) throws IOException {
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
        synchronized (this) {
            if (maxBytes <= 0 || used + size > maxBytes) {
                return new Upload(entry, false);
            }
            used += size;
            entry.inUse = 1;
            entries.put(key, entry);
        }
        return new Upload(entry, true);
    }

    /** The upload kept under the key, or null when there is none: unknown, expired or deleted. */
    public synchronized Upload get(String key) {
        Entry entry = key == null ? null : entries.get(key);
        if (entry == null || expired(entry)) {
            return null;
        }
        entry.inUse++;
        return new Upload(entry, true);
    }

    /** Whether the key named a kept upload. */
    public synchronized boolean remove(String key) {
        Entry entry = key == null ? null : entries.remove(key);
        if (entry == null) {
            return false;
        }
        drop(entry);
        return true;
    }

    private boolean expired(Entry entry) {
        return entry.inUse == 0 && System.nanoTime() - entry.lastUsedNanos > ttlNanos;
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
        used -= entry.size;
        entry.removed = true;
        if (entry.inUse == 0) {
            delete(entry.path);
        }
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
