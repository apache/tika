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

import java.io.Serializable;

import org.apache.tika.annotation.TikaComponent;
import org.apache.tika.renderer.RenderSettings;

/**
 * A request for one window of a document's chunks instead of an engine call: the chunks of
 * one input kind, from {@code index} on, until {@code maxBytes} of payload. Internal to
 * tika-server's {@code /chunk}, which sets it and refuses a request's own; no other pipes
 * front end supports it, and one that passes a caller's parse-context through should
 * refuse it too. Chunks are numbered in
 * the order the embed task would send them, counting every candidate, so a page that fails
 * to render or a segment over the size limit keeps its number.
 *
 * @since Apache Tika 4.4
 */
@TikaComponent(name = "chunk-window", spi = false)
public class ChunkWindow implements Serializable {

    private static final long serialVersionUID = 1L;

    public static final String KEY = "chunk-window";
    /** Appended to the emit key: the window's chunks, a JSON array. */
    public static final String CHUNKS_SUFFIX = "-chunks.json";
    /** Appended to the emit key: how many chunks the window holds and where the next starts. */
    public static final String SUMMARY_SUFFIX = "-chunk-window.json";

    private InputKind input = InputKind.TEXT;
    private Modality modality;
    private int index;
    private long maxBytes = 1024 * 1024;
    private int maxChunkWords = -1;
    private int overlapWords = -1;
    private boolean plainText;
    private boolean probe;
    private int segmentSeconds = -1;
    private int segmentOverlap = -1;
    private RenderSettings render;

    public InputKind getInput() {
        return input;
    }

    public void setInput(InputKind input) {
        this.input = input;
    }

    /** MEDIA only: AUDIO or VISUAL. */
    public Modality getModality() {
        return modality;
    }

    public void setModality(Modality modality) {
        this.modality = modality;
    }

    /** The first chunk wanted, 0-based. */
    public int getIndex() {
        return index;
    }

    public void setIndex(int index) {
        this.index = index;
    }

    /**
     * Payload bytes a window holds, text as UTF-8 and files as base64. The first chunk of a
     * window is returned whatever its size.
     */
    public long getMaxBytes() {
        return maxBytes;
    }

    public void setMaxBytes(long maxBytes) {
        this.maxBytes = maxBytes;
    }

    /**
     * Counts the candidates and produces none of them: nothing is rendered, cut or copied.
     * How a caller learns whether an input has anything at {@code index} or after.
     */
    public boolean isProbe() {
        return probe;
    }

    public void setProbe(boolean probe) {
        this.probe = probe;
    }

    /** TEXT only; -1 for the chunker's default. */
    public int getMaxChunkWords() {
        return maxChunkWords;
    }

    public void setMaxChunkWords(int maxChunkWords) {
        this.maxChunkWords = maxChunkWords;
    }

    /** TEXT only; -1 for the chunker's default. */
    public int getOverlapWords() {
        return overlapWords;
    }

    public void setOverlapWords(int overlapWords) {
        this.overlapWords = overlapWords;
    }

    /** TEXT only: the text is not Markdown, and is cut by the plain-text chunker. */
    public boolean isPlainText() {
        return plainText;
    }

    public void setPlainText(boolean plainText) {
        this.plainText = plainText;
    }

    /** MEDIA only: the {@code media.segment} length; -1 for the configured one. */
    public int getSegmentSeconds() {
        return segmentSeconds;
    }

    public void setSegmentSeconds(int segmentSeconds) {
        this.segmentSeconds = segmentSeconds;
    }

    /** MEDIA only; -1 for the configured overlap. */
    public int getSegmentOverlap() {
        return segmentOverlap;
    }

    public void setSegmentOverlap(int segmentOverlap) {
        this.segmentOverlap = segmentOverlap;
    }

    /**
     * PAGES only: laid over the configured {@code pages.render}, which bounds it; null for
     * the configured settings.
     */
    public RenderSettings getRender() {
        return render;
    }

    public void setRender(RenderSettings render) {
        this.render = render;
    }
}
