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

import java.util.ArrayList;
import java.util.List;

/**
 * Cuts a document's text into the pieces a {@link InputKind#TEXT} binding sends to its engine.
 * Configured per binding under {@code "chunker"}.
 *
 * @since Apache Tika 4.1
 */
public interface TextChunker {

    /** Half-open {@code [start, end)} character ranges of the chunks, in document order. */
    List<int[]> spans(String text);

    /**
     * Whether the text holds Tika's page, slide and sheet markers
     * ({@code <!-- page 3 -->}), which give a chunk its page and are left out of what is
     * sent. False for text that is not Tika's Markdown.
     *
     * @since Apache Tika 4.4
     */
    default boolean readsUnitMarkers() {
        return true;
    }

    /**
     * A chunk: its half-open character range of the document, and the text to send for it.
     *
     * @since Apache Tika 4.4
     */
    record Piece(int start, int end, String text) {
    }

    /**
     * The chunks of {@link #spans} with their text. That is the range's own text unless
     * the chunker has to add to it for the chunk to stand on its own: a markdown chunker
     * closes a code block that it cuts, and opens it again in the next chunk.
     *
     * @since Apache Tika 4.4
     */
    default List<Piece> pieces(String text) {
        List<Piece> pieces = new ArrayList<>();
        for (int[] span : spans(text)) {
            pieces.add(new Piece(span[0], span[1], text.substring(span[0], span[1])));
        }
        return pieces;
    }
}
