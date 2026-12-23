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
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.ByteArrayInputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicLong;
import java.util.stream.Stream;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

public class ChunkUploadStoreTest {

    @TempDir
    Path dir;

    private static ByteArrayInputStream bytes(int n) {
        return new ByteArrayInputStream(new byte[n]);
    }

    private long files() throws Exception {
        try (Stream<Path> list = Files.list(dir)) {
            return list.count();
        }
    }

    /** Spools, keeps, and lets go of the request's hold; the key of what was kept. */
    private static String kept(ChunkUploadStore store, int size) throws Exception {
        try (ChunkUploadStore.Upload upload = store.spool(bytes(size), null)) {
            assertTrue(store.keep(upload));
            return upload.key();
        }
    }

    @Test
    public void testAnUploadNobodyKeepsGoesWithItsRequest() throws Exception {
        try (ChunkUploadStore store = new ChunkUploadStore(dir, 100, 60_000)) {
            try (ChunkUploadStore.Upload upload = store.spool(bytes(10), "a.pdf")) {
                assertNull(upload.key());
                assertEquals(1, files());
            }
            assertEquals(0, files());
            assertEquals(0, store.keptBytes());
        }
    }

    @Test
    public void testKeptUploadIsReadByKeyUntilRemoved() throws Exception {
        try (ChunkUploadStore store = new ChunkUploadStore(dir, 100, 60_000)) {
            String key;
            try (ChunkUploadStore.Upload upload = store.spool(bytes(10), "a.pdf")) {
                assertTrue(store.keep(upload));
                key = upload.key();
                assertNotNull(key);
                assertTrue(Files.exists(dir.resolve(upload.relativeName())));
            }
            assertEquals(10, store.keptBytes());
            try (ChunkUploadStore.Upload again = store.get(key)) {
                assertEquals(10, again.size());
                assertEquals("a.pdf", again.fileName());
                // removed while a request reads it: the file outlives that request, not the key
                assertTrue(store.remove(key));
                assertNull(store.get(key));
                assertNull(again.key());
                assertEquals(1, files());
                assertEquals(10, store.keptBytes(), "still on disk, so still counted");
                assertFalse(store.keep(again), "a removed upload does not come back");
            }
            assertEquals(0, files());
            assertEquals(0, store.keptBytes());
            assertFalse(store.remove(key));
        }
    }

    @Test
    public void testRoomIsMadeFromTheLongestIdleNeverFromOneInUse() throws Exception {
        AtomicLong now = new AtomicLong();
        try (ChunkUploadStore store = new ChunkUploadStore(dir, 25, 60_000, now::get)) {
            String oldest = kept(store, 10);
            now.addAndGet(1);
            String newer = kept(store, 10);
            // 10 more does not fit: the oldest idle one goes
            String third = kept(store, 10);
            assertNull(store.get(oldest));
            assertEquals(20, store.keptBytes());
            assertEquals(2, files());

            // both in use: nothing can be dropped for a fourth, which then is not kept
            try (ChunkUploadStore.Upload a = store.get(newer); ChunkUploadStore.Upload b = store.get(third);
                    ChunkUploadStore.Upload fourth = store.spool(bytes(10), null)) {
                assertFalse(store.keep(fourth));
                assertNull(fourth.key());
                assertNotNull(a.key());
                assertNotNull(b.key());
            }
            assertEquals(20, store.keptBytes());
            assertEquals(2, files());

            try (ChunkUploadStore.Upload tooBig = store.spool(bytes(26), null)) {
                assertFalse(store.keep(tooBig), "larger than the whole store");
            }
            assertEquals(20, store.keptBytes(), "nothing dropped for what could never fit");
        }
    }

    @Test
    public void testNothingIsKeptWhenTheStoreIsOff() throws Exception {
        try (ChunkUploadStore store = new ChunkUploadStore(dir, 0, 60_000)) {
            try (ChunkUploadStore.Upload upload = store.spool(bytes(10), null)) {
                assertFalse(store.keep(upload));
                assertNull(upload.key());
            }
            assertEquals(0, files());
        }
    }

    @Test
    public void testOnlyAUseThatServedTheCallerRenewsTheLease() throws Exception {
        AtomicLong now = new AtomicLong();
        long step = TimeUnit.MILLISECONDS.toNanos(50);
        try (ChunkUploadStore store = new ChunkUploadStore(dir, 100, 200, now::get)) {
            String key = kept(store, 10);
            // looked up again and again by requests that got nothing: not renewed
            for (int i = 0; i < 6; i++) {
                now.addAndGet(step);
                ChunkUploadStore.Upload looked = store.get(key);
                if (looked != null) {
                    looked.close();
                }
            }
            assertNull(store.get(key), "expired despite the lookups");

            String renewed = kept(store, 10);
            for (int i = 0; i < 6; i++) {
                now.addAndGet(step);
                try (ChunkUploadStore.Upload served = store.get(renewed)) {
                    assertNotNull(served, "round " + i);
                    served.touch();
                }
            }
        }
    }
}
