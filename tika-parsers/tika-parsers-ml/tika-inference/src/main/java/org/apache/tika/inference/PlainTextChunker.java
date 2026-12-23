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

import java.util.ArrayList;
import java.util.List;

import org.apache.tika.annotation.TikaComponent;
import org.apache.tika.config.Initializable;
import org.apache.tika.exception.TikaConfigException;
import org.apache.tika.parser.inference.TextChunker;

/**
 * Chunks text that is not Markdown: a log, a transcript, the output of
 * another extractor. Paragraphs, set apart by a blank line, are gathered
 * into a chunk while they fit; a paragraph too long for one chunk is cut
 * after a sentence, else after a line, else after a word.
 * <p>
 * Nothing in the text is read as markup. A line that starts with
 * {@code #} is not a heading, backticks open no code, a line that starts
 * with {@code |} is not a table row, and {@code <!-- page 3 -->} is text:
 * it stays in the chunk and gives it no page.
 * <p>
 * Sizes are counted as {@link MarkdownChunker} counts them:
 * {@code maxChunkWords}, 500 unless set, and {@code overlapWords}, an
 * eighth of that unless set. No chunk is longer than 12 characters for
 * each of its {@code maxChunkWords}.
 *
 * @since Apache Tika 4.4
 */
@TikaComponent(name = "plain-text-chunker", spi = false)
public class PlainTextChunker implements TextChunker, Initializable {

    // null: not set
    private Integer maxChunkWords;
    private Integer overlapWords;

    @Override
    public void initialize() throws TikaConfigException {
        if (getMaxChunkWords() <= 0) {
            throw new TikaConfigException("plain-text-chunker: maxChunkWords must be > 0");
        }
        if (getOverlapWords() < 0 || getOverlapWords() >= getMaxChunkWords()) {
            throw new TikaConfigException(
                    "plain-text-chunker: overlapWords must be >= 0 and < maxChunkWords");
        }
    }

    public int getMaxChunkWords() {
        return maxChunkWords != null ? maxChunkWords : TextCutter.DEFAULT_MAX_CHUNK_WORDS;
    }

    public void setMaxChunkWords(int maxChunkWords) {
        this.maxChunkWords = maxChunkWords;
    }

    public int getOverlapWords() {
        return overlapWords != null ? overlapWords
                : getMaxChunkWords() / TextCutter.DEFAULT_OVERLAP_DIVISOR;
    }

    public void setOverlapWords(int overlapWords) {
        this.overlapWords = overlapWords;
    }

    @Override
    public List<int[]> spans(String text) {
        List<int[]> spans = new ArrayList<>();
        for (Piece piece : pieces(text)) {
            spans.add(new int[]{piece.start(), piece.end()});
        }
        return spans;
    }

    @Override
    public List<Piece> pieces(String text) {
        List<Piece> pieces = new ArrayList<>();
        if (text == null || text.isEmpty()) {
            return pieces;
        }
        TextCutter.Sizes sizes = new TextCutter.Sizes(getMaxChunkWords(), getOverlapWords(),
                (int) Math.min(Integer.MAX_VALUE,
                        (long) getMaxChunkWords() * TextCutter.CEILING_CHARS_PER_WORD), 0);
        for (Chunk chunk : new TextCutter(sizes, Structure.none(text)).chunk(text)) {
            pieces.add(new Piece(chunk.getStartOffset(), chunk.getEndOffset(), chunk.getText()));
        }
        return pieces;
    }

    @Override
    public boolean readsUnitMarkers() {
        return false;
    }
}
