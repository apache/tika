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
package org.apache.tika.fuzzing;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;

/** The harness reports the findings it exists for. */
class FuzzHarnessTest {

    private static final long MB = 1024 * 1024;

    private static volatile byte[] sink;

    @Test
    void reportsOverAllocation() {
        AssertionError e = assertThrows(AssertionError.class,
                () -> FuzzHarness.run(() -> sink = new byte[(int) (64 * MB)], 5, 16 * MB));
        assertTrue(e.getMessage().contains("allocated"), e.getMessage());
    }

    @Test
    void allocationLimitOffAllowsIt() {
        assertDoesNotThrow(() -> FuzzHarness.run(() -> sink = new byte[(int) (64 * MB)], 5, 0));
    }

    @Test
    void firstRunOfATargetIsNotLimited() throws Exception {
        Object key = new Object();
        assertDoesNotThrow(() -> FuzzHarness.runWarm(key,
                () -> sink = new byte[(int) (64 * MB)], 5, 16 * MB));
        assertThrows(AssertionError.class, () -> FuzzHarness.runWarm(key,
                () -> sink = new byte[(int) (64 * MB)], 5, 16 * MB));
    }

    @Test
    void reportsAHangWithTheStuckStack() throws Exception {
        AssertionError e = assertThrows(AssertionError.class,
                () -> FuzzHarness.run(FuzzHarnessTest::spin, 1, 0));
        assertTrue(e.getMessage().contains("did not finish"), e.getMessage());
        assertTrue(e.getStackTrace()[0].getMethodName().contains("spin")
                        || java.util.Arrays.stream(e.getStackTrace())
                        .anyMatch(f -> f.getMethodName().equals("spin")),
                "the stack is the stuck thread's");
        // the next parse gets a fresh worker
        assertDoesNotThrow(() -> FuzzHarness.run(() -> { }, 5, 0));
    }

    private static void spin() {
        while (true) {
            Thread.onSpinWait();
        }
    }
}
