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
package org.apache.tika.parser.mp4;

import java.io.IOException;
import java.io.InputStream;
import java.math.BigInteger;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;

import com.drew.imaging.isobmff.IsoBoxContext;
import com.drew.imaging.isobmff.IsoBoxReader;
import com.drew.imaging.isobmff.IsoBoxReaders;
import com.drew.imaging.isobmff.IsoStandardLayout;
import com.drew.imaging.mp4.Mp4MetadataReader;
import com.drew.lang.SequentialByteArrayReader;
import com.drew.lang.SequentialReader;
import com.drew.lang.annotations.Nullable;
import com.drew.metadata.mp4.Mp4Directory;
import org.xml.sax.SAXException;

import org.apache.tika.extractor.EmbeddedDocumentUtil;
import org.apache.tika.io.EndianUtils;
import org.apache.tika.metadata.Audio;
import org.apache.tika.metadata.KeyPrefix;
import org.apache.tika.metadata.Metadata;
import org.apache.tika.metadata.QuickTime;
import org.apache.tika.metadata.TikaCoreProperties;
import org.apache.tika.metadata.Video;
import org.apache.tika.parser.ParseContext;
import org.apache.tika.parser.mp4.boxes.ISO6709;
import org.apache.tika.parser.mp4.boxes.TikaUserDataBox;
import org.apache.tika.sax.XHTMLContentHandler;

/**
 * Tika's box readers for metadata-extractor's MP4 walk, run alongside the library's own.
 * <p>
 * They read what the library does not: the whole of {@code udta} (in place of the library's
 * reader), QuickTime {@code keys}/{@code ilst} metadata, a track's edit list, and from the
 * sample descriptions the DRM markers, codec FourCC and average bitrates (TIKA-4779,
 * TIKA-4802) and the Live Photo still image time (TIKA-4777).
 * <p>
 * Each of these reads its box into memory; one whose payload exceeds {@code maxBoxSize}, or
 * the input's length when that is known, is skipped and reported instead. See TIKA-4812.
 */
final class TikaMp4Readers {

    static final String STILL_IMAGE_TIME_KEY = "com.apple.quicktime.still-image-time";

    //QTFF "well-known" metadata item value types
    private static final int QT_TEXT_TYPE = 1;
    private static final int QT_INT_BE_TYPE = 21;
    private static final int QT_UINT_BE_TYPE = 22;
    private static final int QT_FLOAT32_TYPE = 23;
    private static final int QT_FLOAT64_TYPE = 24;

    //QuickTime 'keys' box entries: key names read verbatim from attacker-controlled file bytes.
    private static final KeyPrefix MP4 =
            KeyPrefix.file("mp4:", "QuickTime 'keys' box item names, read verbatim from file bytes");

    //QuickTime stores location as an ISO 6709 string (e.g. +32.4720-084.9952+073.827/)
    private static final String QT_LOCATION_ISO6709 = "com.apple.quicktime.location.ISO6709";

    /**
     * Fixed size of a VisualSampleEntry (ISO/IEC 14496-12) after its box
     * header, up to where the child boxes start: 8 bytes of SampleEntry (6
     * reserved, 2 data reference index) and 70 bytes of visual fields ending
     * with the 32 byte compressor name, the depth and a pre-defined field.
     */
    private static final int VISUAL_ENTRY_SIZE = 78;

    private static final String TRACK = "moov/trak/";
    private static final String SAMPLE_TABLE = TRACK + "mdia/minf/stbl/";
    private static final String[] META = {"meta/", "moov/meta/", TRACK + "meta/"};

    private static final IsoBoxReaders READERS = Mp4MetadataReader.compile(readers());

    private TikaMp4Readers() {
    }

    /** What one parse shares between its readers; stored in the file context. */
    private static final class State {
        final Metadata tikaMetadata;
        final XHTMLContentHandler xhtml;
        final ParseContext parseContext;
        final long maxBoxSize;
        final long inputLength;
        //key names for the current 'meta' box, filled from its 'keys' box and consumed
        //by the following 'ilst' box (e.g. com.apple.quicktime.content.identifier)
        final List<String> quickTimeMetadataKeys = new ArrayList<>();
        //cover images emitted so far, across all udta boxes of the file
        final AtomicInteger coverCount = new AtomicInteger();

        State(Metadata tikaMetadata, XHTMLContentHandler xhtml, ParseContext parseContext,
              long maxBoxSize, long inputLength) {
            this.tikaMetadata = tikaMetadata;
            this.xhtml = xhtml;
            this.parseContext = parseContext;
            this.maxBoxSize = maxBoxSize;
            this.inputLength = inputLength;
        }
    }

    /** What the readers of one track share; stored in its 'trak' context. */
    private static final class TrackState {
        //duration of the track's leading empty edit(s) ('elst' entries with media
        //time -1), in movie timescale units; -1 if the track has none
        long emptyEditDuration = -1;
        //key names declared by a timed metadata track's 'mebx' sample descriptions
        final List<String> keyNames = new ArrayList<>();
        long sampleCount = -1;
    }

    /**
     * @param inputLength total input length in bytes, or -1 if unknown. When known, a box
     *                    that declares more payload than the input holds is skipped rather
     *                    than read.
     */
    static void extract(InputStream inputStream, com.drew.metadata.Metadata mp4Metadata,
                        Metadata tikaMetadata, XHTMLContentHandler xhtml,
                        ParseContext parseContext, long maxBoxSize, long inputLength) {
        IsoBoxContext[] root = new IsoBoxContext[1];
        root[0] = Mp4MetadataReader.newRoot(mp4Metadata, (box, message, cause) -> {
            if (cause != null) {
                //not the directory's errors: the library's error strings bypass the
                //reporting policy
                EmbeddedDocumentUtil.recordException(cause, tikaMetadata, parseContext);
            } else {
                root[0].get(Mp4Directory.class).addError(message);
            }
        });
        root[0].put(State.class,
                new State(tikaMetadata, xhtml, parseContext, maxBoxSize, inputLength));
        READERS.read(inputStream, root[0]);
    }

    private static List<IsoBoxReader> readers() {
        List<IsoBoxReader> readers = new ArrayList<>(Mp4MetadataReader.ALL_READERS);
        //TikaUserDataBox reads all of udta
        readers.remove(Mp4MetadataReader.USER_DATA_READER);
        readers.add(IsoBoxReaders.on(TikaMp4Readers::readUserData,
                "udta", "moov/udta", TRACK + "udta"));
        readers.add(IsoBoxReaders.on(box -> {
            byte[] payload = payload(box);
            if (payload != null) {
                processQuickTimeKeys(payload, box.get(State.class));
            }
        }, paths("keys")));
        readers.add(IsoBoxReaders.on(box -> {
            byte[] payload = payload(box);
            if (payload != null) {
                processQuickTimeItemList(payload, box.get(State.class));
            }
        }, paths("ilst")));
        readers.add(IsoBoxReaders.on(box -> {
            byte[] payload = payload(box);
            TrackState track = track(box);
            if (payload != null && track != null) {
                processEditList(payload, track);
            }
        }, TRACK + "edts/elst"));
        readers.add(IsoBoxReaders.on(TikaMp4Readers::readSampleDescription,
                SAMPLE_TABLE + "stsd"));
        readers.add(IsoBoxReaders.on(TikaMp4Readers::readTimeToSample, SAMPLE_TABLE + "stts"));
        return readers;
    }

    private static String[] paths(String type) {
        String[] paths = new String[META.length];
        for (int i = 0; i < META.length; i++) {
            paths[i] = META[i] + type;
        }
        return paths;
    }

    /**
     * The box's payload, or null (with the skip recorded as a warning) if it is over the
     * cap or claims more than the input holds. Skip-and-continue is deliberate: unlike
     * the TikaMemoryLimitException other parsers throw, it keeps the remaining boxes'
     * metadata.
     */
    @Nullable
    private static byte[] payload(IsoBoxContext box) throws IOException {
        State state = box.get(State.class);
        long length = box.box().payloadSize;
        if (length < 0) {
            return null;
        }
        boolean tooLarge = length > Math.min(state.maxBoxSize, Integer.MAX_VALUE);
        boolean beyondInput = state.inputLength >= 0
                && box.box().payloadOffset + length > state.inputLength;
        if (tooLarge || beyondInput) {
            box.addError("MP4 box '" + box.box().type + "' payload (" + length
                    + " bytes) exceeds the "
                    + (tooLarge ? "maximum of " + state.maxBoxSize + " bytes" : "input size")
                    + "; skipping.");
            return null;
        }
        return box.payload().getBytes((int) length);
    }

    @Nullable
    private static TrackState track(IsoBoxContext box) {
        IsoBoxContext trak = box.ancestor("trak");
        if (trak == null) {
            return null;
        }
        TrackState track = trak.get(TrackState.class);
        if (track == null) {
            track = new TrackState();
            trak.put(TrackState.class, track);
        }
        return track;
    }

    private static void readUserData(IsoBoxContext box) throws IOException {
        byte[] payload = payload(box);
        if (payload == null) {
            return;
        }
        State state = box.get(State.class);
        try {
            new TikaUserDataBox("udta", payload, state.tikaMetadata, state.xhtml,
                    state.parseContext, state.coverCount)
                    .addMetadata(box.get(Mp4Directory.class));
        } catch (SAXException e) {
            throw new IOException(e);
        }
    }

    private static void readSampleDescription(IsoBoxContext box) throws IOException {
        String handler = IsoStandardLayout.handlerType(box);
        boolean sound = "soun".equals(handler);
        boolean video = "vide".equals(handler);
        boolean meta = "meta".equals(handler);
        if (!sound && !video && !meta) {
            return;
        }
        byte[] payload = payload(box);
        if (payload == null) {
            return;
        }
        Metadata tikaMetadata = box.get(State.class).tikaMetadata;
        if (sound) {
            Mp4SampleEntries.walk(payload,
                    (fourCC, b, start, end) -> soundEntry(fourCC, b, start, end, tikaMetadata));
        } else if (video) {
            Mp4SampleEntries.walk(payload,
                    (fourCC, b, start, end) -> videoEntry(fourCC, b, start, end, tikaMetadata));
        } else {
            TrackState track = track(box);
            if (track != null) {
                readMebxKeyNames(new SequentialByteArrayReader(payload), track.keyNames);
                maybeEmitStillImageTime(box, track);
            }
        }
    }

    private static void readTimeToSample(IsoBoxContext box) throws IOException {
        if (!"meta".equals(IsoStandardLayout.handlerType(box))) {
            return;
        }
        byte[] payload = payload(box);
        TrackState track = track(box);
        if (payload == null || track == null) {
            return;
        }
        SequentialReader reader = new SequentialByteArrayReader(payload);
        reader.skip(4); //1 byte version + 3 bytes flags
        long entryCount = reader.getUInt32();
        long samples = 0;
        for (long i = 0; i < entryCount && reader.available() >= 8; i++) {
            samples += reader.getUInt32(); //sample count
            reader.skip(4);                //sample delta
        }
        track.sampleCount = samples;
        maybeEmitStillImageTime(box, track);
    }

    /**
     * A QuickTime timed metadata track (handler type 'meta') declares its key names in
     * 'mebx' sample descriptions (ISO 14496-12 boxed metadata). For a single-sample track
     * declaring {@code com.apple.quicktime.still-image-time}, the presentation time of
     * that sample is emitted as {@link QuickTime#STILL_IMAGE_TIME}.
     * <p>
     * Apple Live Photo videos mark the moment the paired still image was captured this
     * way: a leading empty edit delays the track's single one-tick sample to the still
     * moment. Without a leading empty edit the sample presents at 0, so 0 is emitted (the
     * still is the first frame); with more than one sample the track's start is not the
     * time of any single sample and nothing is emitted. The sample value itself is a
     * constant -1 marker, so the moov boxes alone are sufficient and mdat is never read.
     * See TIKA-4777.
     * <p>
     * Emits once the sample description and the time-to-sample table have both been seen
     * (their order within 'stbl' is not fixed).
     */
    private static void maybeEmitStillImageTime(IsoBoxContext box, TrackState track) {
        if (track.sampleCount != 1 || !track.keyNames.contains(STILL_IMAGE_TIME_KEY)) {
            return;
        }
        Metadata tikaMetadata = box.get(State.class).tikaMetadata;
        Long timescale = box.get(Mp4Directory.class).getLongObject(Mp4Directory.TAG_TIME_SCALE);
        long movieTimescale = timescale == null ? 0 : timescale;
        if (track.emptyEditDuration <= 0) {
            //no leading empty edit: the sample presents at 0, the still is
            //the first frame
            tikaMetadata.set(QuickTime.STILL_IMAGE_TIME, 0L);
        } else if (movieTimescale > 0
                && track.emptyEditDuration <= Long.MAX_VALUE / 1_000_000L) {
            tikaMetadata.set(QuickTime.STILL_IMAGE_TIME,
                    track.emptyEditDuration * 1_000_000L / movieTimescale);
        }
        track.keyNames.clear();
    }

    static void readMebxKeyNames(SequentialReader reader, List<String> keyNames)
            throws IOException {
        reader.skip(4); //1 byte version + 3 bytes flags
        long entryCount = reader.getUInt32();
        for (long i = 0; i < entryCount; i++) {
            long entrySize = reader.getUInt32();
            String format = reader.getString(4, StandardCharsets.ISO_8859_1);
            //also reject sizes beyond the remaining payload: a crafted size
            //like 0xFFFFFFFF would turn negative in the int cast below
            if (entrySize < 16 || entrySize - 8 > reader.available()) {
                return;
            }
            byte[] entry = reader.getBytes((int) entrySize - 8);
            if ("mebx".equals(format)) {
                //6 bytes reserved + 2 bytes data reference index, then the boxes
                parseMebxKeyNames(entry, 8, entry.length, keyNames);
            }
        }
    }

    /**
     * Extracts the key names declared by a 'mebx' sample entry: a 'keys' box
     * containing one child box per key (typed by the local key id), each of
     * which holds a 'keyd' key declaration of namespace plus key name.
     */
    private static void parseMebxKeyNames(byte[] b, int start, int end, List<String> keyNames) {
        int pos = start;
        while (pos + 8 <= end) {
            long size = readUInt32(b, pos);
            if (size < 8 || pos + size > end) {
                break;
            }
            if ("keys".equals(boxType(b, pos + 4))) {
                int keyPos = pos + 8;
                int keysEnd = (int) (pos + size);
                while (keyPos + 8 <= keysEnd) {
                    long keySize = readUInt32(b, keyPos);
                    if (keySize < 8 || keyPos + keySize > keysEnd) {
                        break;
                    }
                    int declPos = keyPos + 8;
                    int keyEnd = (int) (keyPos + keySize);
                    while (declPos + 8 <= keyEnd) {
                        long declSize = readUInt32(b, declPos);
                        if (declSize < 8 || declPos + declSize > keyEnd) {
                            break;
                        }
                        //'keyd' payload: 4 bytes namespace (e.g. mdta), then the name
                        if ("keyd".equals(boxType(b, declPos + 4)) && declSize > 12) {
                            keyNames.add(new String(b, declPos + 12,
                                    (int) declSize - 12, StandardCharsets.UTF_8));
                        }
                        declPos += (int) declSize;
                    }
                    keyPos += (int) keySize;
                }
            }
            pos += (int) size;
        }
    }

    private static String boxType(byte[] b, int off) {
        return new String(b, off, 4, StandardCharsets.ISO_8859_1);
    }

    static void soundEntry(String fourCC, byte[] b, int start, int end, Metadata tikaMetadata) {
        int children = -1;
        if (start + Mp4SampleEntries.SAMPLE_ENTRY_FIELDS + 2 <= end) {
            //after the SampleEntry fields come the version-dependent fixed
            //sound fields, starting with the 2 byte version, then child boxes
            int version = EndianUtils.getUShortBE(b, start + Mp4SampleEntries.SAMPLE_ENTRY_FIELDS);
            children = start + soundEntrySize(version);
        }
        //protected streams replace the codec FourCC with a protected sample
        //entry format, 'drms' (FairPlay) or 'enca' (ISO common encryption),
        //and keep the original one in a child 'sinf'/'frma' box
        if (Mp4SampleEntries.isProtected(fourCC)) {
            tikaMetadata.set(Audio.HAS_DRM, true);
            if (children >= 0) {
                String original = Mp4SampleEntries.originalFormat(b, children, end);
                if (original != null) {
                    fourCC = original;
                }
            }
        }
        if (fourCC != null) {
            tikaMetadata.set(Audio.FOURCC, fourCC);
        }
        if (children >= 0) {
            int bitRate = findEsdsAverageBitRate(b, children, end, 0);
            if (bitRate > 0) {
                tikaMetadata.set(Audio.BITRATE, bitRate);
            }
        }
    }

    /**
     * Size of a sound sample entry after its box header, up to where the
     * child boxes start: 28 bytes for version 0, 44 for version 1 (four extra
     * 32-bit QuickTime fields), 64 for version 2.
     */
    private static int soundEntrySize(int version) {
        if (version == 1) {
            return 44;
        }
        if (version == 2) {
            return 64;
        }
        return 28;
    }

    //real files nest 'wave' at most one level; this only bounds crafted input,
    //where a deep chain of nested 'wave' boxes would otherwise recurse until the
    //stack overflows (an uncaught Error, not caught by the box walk or CompositeParser).
    //See TIKA-4812.
    private static final int MAX_WAVE_DEPTH = 10;

    /**
     * Scans the child boxes of a sample entry for an 'esds' box and returns
     * its average bitrate, or 0 if there is none. QuickTime version 1/2
     * entries may nest the 'esds' inside a 'wave' extension box.
     */
    private static int findEsdsAverageBitRate(byte[] b, int pos, int end, int depth) {
        if (depth > MAX_WAVE_DEPTH) {
            return 0;
        }
        while (pos >= 0 && pos + 8 <= end) {
            long size = EndianUtils.getUIntBE(b, pos);
            if (size < 8 || size > end - pos) {
                return 0;
            }
            String type = Mp4SampleEntries.fourCC(b, pos + 4);
            if ("esds".equals(type)) {
                return readEsdsAverageBitRate(b, pos + 8, pos + (int) size);
            }
            if ("wave".equals(type)) {
                int nested = findEsdsAverageBitRate(b, pos + 8, pos + (int) size, depth + 1);
                if (nested > 0) {
                    return nested;
                }
            }
            pos += (int) size;
        }
        return 0;
    }

    /**
     * Extracts the average bitrate from an 'esds' box body, or returns 0 if
     * the descriptors cannot be walked. The chain is an ES_Descriptor (tag
     * 0x03) with three optional fields signalled by its flags byte, followed
     * by a DecoderConfigDescriptor (tag 0x04) whose fixed fields end with the
     * maximum and average bitrates.
     */
    private static int readEsdsAverageBitRate(byte[] b, int pos, int end) {
        //4 bytes version and flags, then the ES descriptor
        pos += 4;
        if (pos >= end || b[pos] != 0x03) {
            return 0;
        }
        pos = skipDescriptorLength(b, pos + 1);
        if (pos + 3 > end) {
            return 0;
        }
        //ES_ID (2 bytes), then a flags/priority byte announcing the
        //optional stream dependence, URL and OCR fields
        int flags = b[pos + 2] & 0xFF;
        pos += 3;
        if ((flags & 0x80) != 0) {
            pos += 2;
        }
        if ((flags & 0x40) != 0) {
            if (pos >= end) {
                return 0;
            }
            pos += 1 + (b[pos] & 0xFF);
        }
        if ((flags & 0x20) != 0) {
            pos += 2;
        }
        if (pos >= end || b[pos] != 0x04) {
            return 0;
        }
        pos = skipDescriptorLength(b, pos + 1);
        //object type (1), stream type (1), buffer size (3), max bitrate (4)
        pos += 9;
        if (pos + 4 > end) {
            return 0;
        }
        long averageBitRate = EndianUtils.getUIntBE(b, pos);
        return averageBitRate > 0 && averageBitRate <= Integer.MAX_VALUE
                ? (int) averageBitRate : 0;
    }

    /**
     * Skips a descriptor's variable length encoding (bytes with the high bit
     * set continue the length) and returns the position of the payload.
     */
    private static int skipDescriptorLength(byte[] b, int pos) {
        while (pos < b.length && (b[pos] & 0x80) != 0) {
            pos++;
        }
        return pos + 1;
    }

    private static void videoEntry(String fourCC, byte[] b, int start, int end,
                                   Metadata tikaMetadata) {
        int children = start + VISUAL_ENTRY_SIZE;
        //the FourCC is the video codec ('avc1', 'hev1', ...) or, for protected
        //streams, the protected sample entry format ('encv'/'drmi') with the
        //original one kept in a child 'sinf'/'frma' box
        if (Mp4SampleEntries.isProtected(fourCC)) {
            String original = Mp4SampleEntries.originalFormat(b, children, end);
            if (original != null) {
                fourCC = original;
            }
        }
        if (fourCC != null) {
            tikaMetadata.set(Video.FOURCC, fourCC);
        }
        int bitRate = findBtrtAverageBitRate(b, children, end);
        if (bitRate > 0) {
            tikaMetadata.set(Video.BITRATE, bitRate);
        }
    }

    /**
     * Scans the child boxes of a sample entry for a 'btrt' BitRateBox and
     * returns its average bitrate, or 0 if there is none. The box body is the
     * decoding buffer size, the maximum bitrate and the average bitrate.
     */
    private static int findBtrtAverageBitRate(byte[] b, int pos, int end) {
        while (pos >= 0 && pos + 8 <= end) {
            long size = EndianUtils.getUIntBE(b, pos);
            if (size < 8 || size > end - pos) {
                return 0;
            }
            if ("btrt".equals(Mp4SampleEntries.fourCC(b, pos + 4)) && pos + 20 <= end) {
                long averageBitRate = EndianUtils.getUIntBE(b, pos + 16);
                return averageBitRate > 0 && averageBitRate <= Integer.MAX_VALUE
                        ? (int) averageBitRate : 0;
            }
            pos += (int) size;
        }
        return 0;
    }

    /**
     * Parses the QuickTime metadata 'keys' box, which maps 1-based indices to key
     * names such as {@code com.apple.quicktime.content.identifier}. The base MP4
     * handler descends into the enclosing 'meta' container but skips 'keys'/'ilst',
     * so this metadata (content identifier, ISO 6709 location, make/model, ...) was
     * previously dropped for QuickTime .mov (and any .mp4 carrying it).
     */
    private static void processQuickTimeKeys(byte[] payload, State state) {
        state.quickTimeMetadataKeys.clear();
        if (payload.length < 8) {
            return;
        }
        //1 byte version + 3 bytes flags, then uint32 entry count
        int pos = 4;
        long entryCount = readUInt32(payload, pos);
        pos += 4;
        for (long i = 0; i < entryCount && pos + 8 <= payload.length; i++) {
            long keySize = readUInt32(payload, pos);
            if (keySize < 8 || pos + keySize > payload.length) {
                return;
            }
            //4 bytes key namespace, then the UTF-8 key name
            state.quickTimeMetadataKeys.add(
                    new String(payload, pos + 8, (int) keySize - 8, StandardCharsets.UTF_8));
            pos += (int) keySize;
        }
    }

    /**
     * Parses the QuickTime metadata 'ilst' box, whose entries are keyed by the
     * 1-based index into the preceding 'keys' box. Each entry holds a 'data' box
     * with the value. UTF-8 text and the numeric "well-known" value types are emitted
     * under their key name; other types (e.g. images, binary plists) are skipped.
     */
    private static void processQuickTimeItemList(byte[] payload, State state) {
        int pos = 0;
        while (pos + 8 <= payload.length) {
            long entrySize = readUInt32(payload, pos);
            if (entrySize < 8 || pos + entrySize > payload.length) {
                return;
            }
            int index = (int) readUInt32(payload, pos + 4);
            int entryEnd = (int) (pos + entrySize);
            int data = pos + 8;
            //inner 'data' box: size(4) type(4) valueType(4) locale(4) value
            if (data + 16 <= entryEnd) {
                long dataSize = readUInt32(payload, data);
                boolean isData = payload[data + 4] == 'd' && payload[data + 5] == 'a'
                        && payload[data + 6] == 't' && payload[data + 7] == 'a';
                if (isData && dataSize >= 16 && data + dataSize <= entryEnd) {
                    int valueType = (int) readUInt32(payload, data + 8);
                    int valueLength = (int) dataSize - 16;
                    if (index >= 1 && index <= state.quickTimeMetadataKeys.size()) {
                        String key = state.quickTimeMetadataKeys.get(index - 1);
                        String value = decodeValue(payload, data + 16, valueLength, valueType);
                        if (value != null) {
                            state.tikaMetadata.add(MP4, key, value);
                            if (key.equals(QT_LOCATION_ISO6709)) {
                                addLocation(value, state.tikaMetadata);
                            }
                        }
                    }
                }
            }
            pos += (int) entrySize;
        }
    }

    /**
     * Parses an 'elst' edit list and remembers the total duration of the leading
     * empty edits (media time -1, expressed in movie timescale units), which is
     * what delays the track's presentation start. Empty edits after the first
     * normal entry do not delay the track and are ignored. Apple writes the Live
     * Photo still moment as such an empty edit shifting the single one-tick
     * sample of the still-image-time track.
     */
    private static void processEditList(byte[] payload, TrackState track) {
        if (payload.length < 8) {
            return;
        }
        int version = payload[0];
        long entryCount = readUInt32(payload, 4);
        int pos = 8;
        int entrySize = version == 1 ? 20 : 12;
        long leadingEmptyEdits = 0;
        for (long i = 0; i < entryCount && pos + entrySize <= payload.length; i++) {
            long segmentDuration;
            long mediaTime;
            if (version == 1) {
                segmentDuration = readInt64(payload, pos);
                mediaTime = readInt64(payload, pos + 8);
            } else {
                segmentDuration = readUInt32(payload, pos);
                mediaTime = (int) readUInt32(payload, pos + 4);
            }
            if (mediaTime != -1) {
                break;
            }
            leadingEmptyEdits += segmentDuration;
            pos += entrySize;
        }
        if (leadingEmptyEdits > 0) {
            track.emptyEditDuration = leadingEmptyEdits;
        }
    }

    /**
     * Maps an ISO 6709 location string (latitude, longitude, optional altitude) to the
     * standard {@code geo:lat}/{@code geo:long}/{@code geo:alt} properties, in addition to
     * the raw value, so QuickTime location matches the {@code geo:*} output of the udta path.
     */
    private static void addLocation(String iso6709, Metadata tikaMetadata) {
        ISO6709.Location location = ISO6709.parse(iso6709);
        if (location != null) {
            tikaMetadata.set(TikaCoreProperties.LATITUDE, location.latitude);
            tikaMetadata.set(TikaCoreProperties.LONGITUDE, location.longitude);
            if (location.altitude != null) {
                tikaMetadata.set(TikaCoreProperties.ALTITUDE, location.altitude);
            }
        }
    }

    /**
     * Decodes a metadata item value of one of the QTFF "well-known" types to a string,
     * or returns null for types that are not handled (e.g. images or binary plists).
     * Integers may be 1 to 8 bytes wide (e.g. the live-photo.auto flag is a single byte).
     */
    @Nullable
    private static String decodeValue(byte[] b, int off, int len, int valueType) {
        switch (valueType) {
            case QT_TEXT_TYPE:
                return new String(b, off, len, StandardCharsets.UTF_8);
            case QT_INT_BE_TYPE:
            case QT_UINT_BE_TYPE:
                if (len < 1 || len > 8) {
                    return null;
                }
                byte[] intBytes = Arrays.copyOfRange(b, off, off + len);
                return valueType == QT_INT_BE_TYPE
                        ? new BigInteger(intBytes).toString()
                        : new BigInteger(1, intBytes).toString();
            case QT_FLOAT32_TYPE:
                return len == 4 ? String.valueOf(ByteBuffer.wrap(b, off, len).getFloat()) : null;
            case QT_FLOAT64_TYPE:
                return len == 8 ? String.valueOf(ByteBuffer.wrap(b, off, len).getDouble()) : null;
            default:
                return null;
        }
    }

    private static long readUInt32(byte[] b, int off) {
        return ((b[off] & 0xFFL) << 24) | ((b[off + 1] & 0xFFL) << 16)
                | ((b[off + 2] & 0xFFL) << 8) | (b[off + 3] & 0xFFL);
    }

    private static long readInt64(byte[] b, int off) {
        return (readUInt32(b, off) << 32) | readUInt32(b, off + 4);
    }
}
