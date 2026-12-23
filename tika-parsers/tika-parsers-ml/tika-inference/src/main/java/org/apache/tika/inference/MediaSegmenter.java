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

import java.io.IOException;
import java.nio.file.Path;

import org.apache.tika.exception.TikaException;
import org.apache.tika.parser.ParseContext;
import org.apache.tika.parser.inference.MediaConfig;
import org.apache.tika.parser.inference.MediaFormats;
import org.apache.tika.parser.inference.Modality;

/**
 * Cuts audio and video into the cells of the document's {@link MediaConfig} grid. Every
 * binding on a document sees the same cells, computed from the probed duration, so their
 * vectors join on the cell.
 */
interface MediaSegmenter {

    /** One cell of the grid, times in ms on the container's presentation timeline. */
    record Cell(int index, long startMs, long endMs) {
    }

    /** What the probe found: length and which channels exist. */
    record Probe(long durationMs, boolean hasAudio, boolean hasVideo) {
    }

    /** The parse's budget ran out under the tool; the caller stops cutting, it does not retry. */
    final class Timeout extends TikaException {
        Timeout(String message) {
            super(message);
        }
    }

    /** Nothing to cut at the cell: the file ends before it, whatever duration it declares. */
    final class PastEnd extends TikaException {
        PastEnd(String message) {
            super(message);
        }
    }

    /** Whether the tool answers; a MEDIA binding stands by without it. */
    boolean available();

    Probe probe(Path media, MediaFormats formats, ParseContext context)
            throws IOException, TikaException;

    /**
     * Writes one cell's audio or picture into {@code dir} and returns the file. Idempotent
     * per cell: an existing cut is returned, not redone, so a retried request re-reads it.
     * {@code threads} is this cut's share of the cores. A cell with nothing in it is a
     * {@link PastEnd}, never an empty file.
     */
    Path cut(Path media, Cell cell, Modality modality, Path dir, MediaFormats formats,
             int threads, ParseContext context)
            throws IOException, TikaException;

    /**
     * How many cells the grid has over a duration: fixed windows, each starting
     * {@code seconds - overlap} after the last, at most {@code cap} of them. A tail inside the
     * previous cell is not a cell. Arithmetic only: the duration is the file's own claim, so
     * nothing is allocated from it.
     */
    static int count(long durationMs, MediaConfig config, int cap) throws TikaException {
        long window = config.getSegment().getSeconds() * 1000L;
        long stride = stride(config);
        if (durationMs <= 0 || cap <= 0) {
            return 0;
        }
        if (durationMs <= window) {
            return 1;
        }
        long afterFirst = (durationMs - window - 1) / stride + 1;
        return (int) Math.min(cap, 1 + afterFirst);
    }

    /** The grid's cell at {@code index}, which must be under {@link #count}. */
    static Cell cell(int index, long durationMs, MediaConfig config) throws TikaException {
        long start = index * stride(config);
        return new Cell(index, start,
                Math.min(start + config.getSegment().getSeconds() * 1000L, durationMs));
    }

    private static long stride(MediaConfig config) throws TikaException {
        long window = config.getSegment().getSeconds() * 1000L;
        long stride = window - config.getSegment().getOverlap() * 1000L;
        if (window <= 0 || stride <= 0 || stride > window) {
            throw new TikaException("media.segment needs seconds > overlap >= 0");
        }
        return stride;
    }

    /** The cell's id on its document: the chunks every binding writes for it carry this. */
    static String correlator(String idPath, Cell cell) {
        return (idPath == null ? "" : idPath + ":") + "t:" + cell.startMs() + "-" + cell.endMs();
    }

    /** The media type of what {@link #cut} writes for a modality. */
    static String mimeType(Modality modality) {
        return modality == Modality.AUDIO ? "audio/ogg" : "video/mp4";
    }
}
