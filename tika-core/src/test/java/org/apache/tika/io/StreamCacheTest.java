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

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.io.IOException;
import java.io.InputStream;

import org.junit.jupiter.api.Test;

public class StreamCacheTest {

    @Test
    public void testZeroLengthReadAtEndOfStream() throws IOException {
        try (TemporaryResources tmp = new TemporaryResources();
                StreamCache cache = new StreamCache(tmp, null, 1024, null)) {
            cache.append(new byte[] {1, 2, 3}, 0, 3);
            try (InputStream stream = cache.getInputStreamFrom(0)) {
                byte[] buffer = new byte[3];
                assertEquals(3, stream.read(buffer, 0, 3));
                assertEquals(0, stream.read(buffer, 0, 0));
                assertEquals(-1, stream.read(buffer, 0, 3));
            }
        }
    }
}
