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

/**
 * A page's word confidences in three numbers.
 *
 * @param wordCount words that have text and carry a confidence
 * @param mean      weighted by word length; NaN with no such word
 * @param lowRatio  share of those words under the cutoff; NaN with no such word
 */
public record ConfidenceRollup(int wordCount, float mean, float lowRatio) {

    public static ConfidenceRollup of(PositionedPage page, float cutoff) {
        int words = 0;
        int low = 0;
        long chars = 0;
        double weighted = 0;
        for (PositionedBlock block : page.blocks()) {
            for (PositionedParagraph paragraph : block.paragraphs()) {
                for (PositionedLine line : paragraph.lines()) {
                    for (PositionedWord word : line.words()) {
                        float confidence = word.confidence();
                        if (Float.isNaN(confidence) || word.text().isEmpty()) {
                            continue;
                        }
                        words++;
                        int length = word.text().codePointCount(0, word.text().length());
                        chars += length;
                        weighted += (double) confidence * length;
                        if (confidence < cutoff) {
                            low++;
                        }
                    }
                }
            }
        }
        if (words == 0) {
            return new ConfidenceRollup(0, Float.NaN, Float.NaN);
        }
        return new ConfidenceRollup(words, (float) (weighted / chars), (float) low / words);
    }
}
