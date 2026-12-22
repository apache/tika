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

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;

public class ChunkCaptureTest {

    /** Pages are admitted during the parse and written after it: a failure between leaves the rest. */
    @Test
    public void testFailureLeavesWhatWasAdmittedAndNotWritten() throws Exception {
        ChunkWindow window = new ChunkWindow();
        window.setIndex(4);
        try (ChunkCapture capture = new ChunkCapture(window, null)) {
            for (int i = 0; i < 7; i++) {
                assertTrue(capture.admit(capture.claim(), 1) == (i >= 4));
            }
            capture.put(4, "{}");
            capture.fail("disk gone");
            assertEquals(5, capture.next(), "5 and 6 were admitted, not written");
        }
        try (ChunkCapture capture = new ChunkCapture(window, null)) {
            capture.fail("before anything");
            assertEquals(4, capture.next());
        }
    }
}
