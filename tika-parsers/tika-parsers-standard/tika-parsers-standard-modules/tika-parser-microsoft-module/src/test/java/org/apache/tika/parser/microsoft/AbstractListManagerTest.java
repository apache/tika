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
package org.apache.tika.parser.microsoft;

import static org.junit.jupiter.api.Assertions.assertEquals;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

import org.apache.tika.parser.microsoft.AbstractListManager.LevelTuple;
import org.apache.tika.parser.microsoft.AbstractListManager.ParagraphLevelCounter;

public class AbstractListManagerTest {

    @ParameterizedTest
    @CsvSource({
            "lowerLetter, 26, z", "lowerLetter, 27, aa", "lowerLetter, 28, bb",
            "lowerLetter, 53, aaa", "lowerLetter, 780, zzzzzzzzzzzzzzzzzzzzzzzzzzzzzz",
            "lowerLetter, 781, 781", "lowerLetter, 2147483647, 2147483647", "lowerLetter, 0, ''",
            "upperLetter, 28, BB",
            "decimalZero, 9, 09", "decimalZero, 10, 10", "decimalZero, 100, 100",
            "ordinal, 1, 1st", "ordinal, 2, 2nd", "ordinal, 3, 3rd", "ordinal, 4, 4th",
            "ordinal, 11, 11th", "ordinal, 12, 12th", "ordinal, 13, 13th", "ordinal, 21, 21st",
            "ordinal, 111, 111th", "ordinal, 122, 122nd"
    })
    public void testNumberFormats(String numFmt, int number, String expected) {
        ParagraphLevelCounter counter = new ParagraphLevelCounter(
                new LevelTuple[]{new LevelTuple(number, -1, "(%1)", numFmt, false)});
        assertEquals("(" + expected + ") ", counter.incrementLevel(0, null));
    }

    @Test
    public void testLegalNumbering() {
        ParagraphLevelCounter counter = new ParagraphLevelCounter(new LevelTuple[]{
                new LevelTuple(1, -1, "Article %1.", "upperRoman", false),
                new LevelTuple(9, -1, "Section %1.%2", "decimalZero", true)});
        assertEquals("Article I. ", counter.incrementLevel(0, null));
        assertEquals("Section 1.09 ", counter.incrementLevel(1, null));
        assertEquals("Section 1.10 ", counter.incrementLevel(1, null));
    }

    @Test
    public void testLegalNumberingUnderDecimalZero() {
        ParagraphLevelCounter counter = new ParagraphLevelCounter(new LevelTuple[]{
                new LevelTuple(1, -1, "%1", "decimalZero", false),
                new LevelTuple(1, -1, "%1.%2", "decimal", true)});
        assertEquals("01 ", counter.incrementLevel(0, null));
        assertEquals("01.1 ", counter.incrementLevel(1, null));
    }
}
