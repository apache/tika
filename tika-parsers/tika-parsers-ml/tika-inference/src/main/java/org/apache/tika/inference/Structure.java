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
package org.apache.tika.inference;

import java.util.List;

/**
 * What a text's format adds to its paragraphs, sentences and words for
 * {@link TextCutter}: where it has sections, and what in it has to stay
 * whole or be closed where it is cut. One per document. Offsets are into
 * the document's text.
 */
interface Structure {

    /** The text in sections, as {@code [start, end)} pairs: a chunk holds text of one only. */
    List<int[]> sections();

    /** Whether {@code offset} is inside a block that is one piece: a blank line there is no paragraph break. */
    boolean inBlock(int offset);

    /** Where a chunk that starts at {@code start} has to end by; {@code end} if anywhere. */
    int endBy(int start, int end);

    /** Where to cut instead of at {@code cut}, for a piece that starts at {@code from}. */
    int cutAt(int from, int cut);

    /** The last place at or before {@code cut}, after {@code from}, that a piece can be cut at. */
    int cutBack(int from, int cut);

    /** Where a chunk may start instead of at {@code start}. */
    int startAt(int start);

    /** The text of the chunk {@code [start, end)}: the document's, with what opens and closes what it cuts. */
    String wrap(int start, int end);

    /** Whether the line at {@code lineStart} is a row, before {@code limit}: a cut goes between rows. */
    boolean rowAt(int lineStart, int limit);

    /** Whether {@code [start, end)} has no text of its own, and so is no chunk. */
    boolean empty(int start, int end);

    /** Whether a unit starts in {@code [from, end)} at or before {@code start}: the chunk there overlaps nothing before it. */
    boolean startsUnit(int from, int start, int end);

    /** Plain text: one section, nothing that is not text. */
    static Structure none(String text) {
        return new Structure() {
            @Override
            public List<int[]> sections() {
                return List.<int[]>of(new int[]{0, text.length()});
            }

            @Override
            public boolean inBlock(int offset) {
                return false;
            }

            @Override
            public int endBy(int start, int end) {
                return end;
            }

            @Override
            public int cutAt(int from, int cut) {
                return cut;
            }

            @Override
            public int cutBack(int from, int cut) {
                return cut;
            }

            @Override
            public int startAt(int start) {
                return start;
            }

            @Override
            public String wrap(int start, int end) {
                return text.substring(start, end);
            }

            @Override
            public boolean rowAt(int lineStart, int limit) {
                return false;
            }

            @Override
            public boolean empty(int start, int end) {
                return false;
            }

            @Override
            public boolean startsUnit(int from, int start, int end) {
                return false;
            }
        };
    }
}
