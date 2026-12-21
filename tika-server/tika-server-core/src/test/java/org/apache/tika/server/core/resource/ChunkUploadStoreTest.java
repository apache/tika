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

    @Test
    public void testKeptUploadIsReadByKeyUntilRemoved() throws Exception {
        try (ChunkUploadStore store = new ChunkUploadStore(dir, 100, 60_000)) {
            String key;
            try (ChunkUploadStore.Upload upload = store.add(bytes(10), "a.pdf")) {
                key = upload.key();
                assertNotNull(key);
                assertTrue(Files.exists(dir.resolve(upload.relativeName())));
            }
            try (ChunkUploadStore.Upload again = store.get(key)) {
                assertEquals(10, again.size());
                assertEquals("a.pdf", again.fileName());
                // removed while a request reads it: the file outlives that request, not the key
                assertTrue(store.remove(key));
                assertNull(store.get(key));
                assertEquals(1, files());
            }
            assertEquals(0, files());
            assertFalse(store.remove(key));
        }
    }

    @Test
    public void testUploadPastTheQuotaIsNotKept() throws Exception {
        try (ChunkUploadStore store = new ChunkUploadStore(dir, 15, 60_000)) {
            ChunkUploadStore.Upload first = store.add(bytes(10), null);
            first.close();
            try (ChunkUploadStore.Upload second = store.add(bytes(10), null)) {
                assertNull(second.key());
                assertEquals(2, files());
            }
            assertEquals(1, files(), "an upload that is not kept goes with its request");
            assertTrue(store.remove(first.key()));
            try (ChunkUploadStore.Upload third = store.add(bytes(10), null)) {
                assertNotNull(third.key(), "the removed upload gave its bytes back");
            }
        }
    }

    @Test
    public void testNothingIsKeptWhenTheStoreIsOff() throws Exception {
        try (ChunkUploadStore store = new ChunkUploadStore(dir, 0, 60_000)) {
            try (ChunkUploadStore.Upload upload = store.add(bytes(10), null)) {
                assertNull(upload.key());
            }
            assertEquals(0, files());
        }
    }

    @Test
    public void testIdleUploadExpiresButOneInUseDoesNot() throws Exception {
        try (ChunkUploadStore store = new ChunkUploadStore(dir, 100, 1)) {
            ChunkUploadStore.Upload upload = store.add(bytes(10), null);
            String key = upload.key();
            Thread.sleep(50);
            try (ChunkUploadStore.Upload inUse = store.get(key)) {
                assertNotNull(inUse, "held by the request that added it");
            }
            upload.close();
            Thread.sleep(50);
            assertNull(store.get(key));
        }
    }
}
