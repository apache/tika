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
package org.apache.tika.layout;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayList;
import java.util.List;

import org.junit.jupiter.api.Test;

import org.apache.tika.layout.PositionedLine.Role;

public class ConfidenceRollupTest {

    private static PositionedPage page(Object... wordsAndConfidences) {
        List<PositionedWord> words = new ArrayList<>();
        for (int i = 0; i < wordsAndConfidences.length; i += 2) {
            words.add(new PositionedWord((String) wordsAndConfidences[i], null,
                    (Float) wordsAndConfidences[i + 1], Float.NaN));
        }
        PositionedLine line = new PositionedLine(words, null, Role.BODY, Float.NaN);
        return new PositionedPage(List.of(new PositionedBlock(
                List.of(new PositionedParagraph(List.of(line), null, null, false)), null)),
                Float.NaN, Float.NaN);
    }

    @Test
    public void testMeanIsWeightedByLength() {
        // nine characters at 1.0, one at 0.0
        ConfidenceRollup rollup = ConfidenceRollup.of(page("ninechars", 1f, "x", 0f), 0.5f);
        assertEquals(2, rollup.wordCount());
        assertEquals(0.9f, rollup.mean(), 0.0001f);
        assertEquals(0.5f, rollup.lowRatio(), 0.0001f);
    }

    @Test
    public void testLengthIsInCodePoints() {
        // one code point each
        ConfidenceRollup rollup = ConfidenceRollup.of(page("😀", 1f, "x", 0f), 0.5f);
        assertEquals(0.5f, rollup.mean(), 0.0001f);
    }

    @Test
    public void testWordsWithoutTextAreNotCounted() {
        ConfidenceRollup rollup = ConfidenceRollup.of(page("", 0.1f), 0.5f);
        assertEquals(0, rollup.wordCount());
        rollup = ConfidenceRollup.of(page("", 0.1f, "b", 0.8f), 0.5f);
        assertEquals(1, rollup.wordCount());
        assertEquals(0.8f, rollup.mean(), 0.0001f);
    }

    @Test
    public void testCutoffIsExclusive() {
        ConfidenceRollup rollup = ConfidenceRollup.of(page("a", 0.5f, "b", 0.49f), 0.5f);
        assertEquals(0.5f, rollup.lowRatio(), 0.0001f);
    }

    @Test
    public void testWordsWithoutConfidenceAreNotCounted() {
        ConfidenceRollup rollup = ConfidenceRollup.of(page("a", Float.NaN, "b", 0.8f), 0.5f);
        assertEquals(1, rollup.wordCount());
        assertEquals(0.8f, rollup.mean(), 0.0001f);

        rollup = ConfidenceRollup.of(page("a", Float.NaN), 0.5f);
        assertEquals(0, rollup.wordCount());
        assertTrue(Float.isNaN(rollup.mean()));
        assertTrue(Float.isNaN(rollup.lowRatio()));

        rollup = ConfidenceRollup.of(new PositionedPage(List.of(), 1, 1), 0.5f);
        assertEquals(0, rollup.wordCount());
    }
}
