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
package org.apache.tika.parser.mp4.boxes;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;

import org.junit.jupiter.api.Test;
import org.xml.sax.helpers.DefaultHandler;

import org.apache.tika.metadata.Audio;
import org.apache.tika.metadata.Metadata;
import org.apache.tika.metadata.TikaCoreProperties;
import org.apache.tika.parser.ParseContext;
import org.apache.tika.sax.XHTMLContentHandler;

public class TikaUserDataBoxTest {

    /**
     * A meta/mdir udta whose ilst-search hits a sub-box declaring a length below
     * the 8-byte header used to reach the next box: {@code reader.skip(len - 8)}
     * would be a negative skip, which threw {@link IllegalArgumentException} (not
     * IOException, so it escaped MP4Reader's catch). It must now raise a caught
     * {@link IOException} instead, so the udta walk aborts and the problem is
     * recorded rather than either crashing or silently mis-reading. See TIKA-4812.
     */
    @Test
    public void testIlstSearchMalformedSubBoxLength() {
        ByteBuffer buf = ByteBuffer.allocate(40); //big-endian by default
        buf.putInt(40);                                 //meta box size (>4)
        buf.put("meta".getBytes(StandardCharsets.ISO_8859_1));
        buf.putInt(0);                                  //version and flags
        buf.putInt(20);                                 //-> lengthToStartOfList = 16, so no skip
        buf.put("hdlr".getBytes(StandardCharsets.ISO_8859_1));
        buf.putInt(0);
        buf.putInt(0);
        buf.put("mdir".getBytes(StandardCharsets.ISO_8859_1)); //handler subtype -> MDIR path
        buf.putInt(4);                                  //malformed sub-box length (< 8)
        buf.put("free".getBytes(StandardCharsets.ISO_8859_1)); //!= ilst -> enters the search loop

        Metadata metadata = new Metadata();
        XHTMLContentHandler xhtml = new XHTMLContentHandler(new DefaultHandler(), metadata);
        assertThrows(IOException.class, () ->
                new TikaUserDataBox("udta", buf.array(), metadata, xhtml, new ParseContext()));
    }

    @Test
    public void testFreeformItems() throws Exception {
        byte[] ilst = box("ilst",
                freeform("com.apple.iTunes", "MusicBrainz Track Id",
                        "11111111-1111-1111-1111-111111111111"),
                freeform("com.apple.iTunes", "MusicBrainz Artist Id",
                        "44444444-4444-4444-4444-444444444444",
                        "55555555-5555-5555-5555-555555555555"),
                freeform("com.apple.iTunes", "replaygain_track_gain", "-7.25 dB"),
                freeform("org.example", "MusicBrainz Album Id", "from another namespace"),
                //an item after the freeform ones is still read
                box("\u00A9nam", data("Test Title")));
        byte[] hdlr = box("hdlr", new byte[8], "mdir".getBytes(StandardCharsets.ISO_8859_1));
        byte[] meta = box("meta", new byte[4], hdlr, ilst);

        Metadata metadata = new Metadata();
        XHTMLContentHandler xhtml = new XHTMLContentHandler(new DefaultHandler(), metadata);
        xhtml.startDocument();
        new TikaUserDataBox("udta", meta, metadata, xhtml, new ParseContext());

        assertEquals("11111111-1111-1111-1111-111111111111",
                metadata.get(Audio.MUSICBRAINZ_RECORDING_ID));
        assertArrayEquals(new String[]{"44444444-4444-4444-4444-444444444444",
                "55555555-5555-5555-5555-555555555555"},
                metadata.getValues(Audio.MUSICBRAINZ_ARTIST_ID));
        assertEquals("-7.25", metadata.get(Audio.REPLAYGAIN_TRACK_GAIN));
        assertNull(metadata.get(Audio.MUSICBRAINZ_ALBUM_ID));
        assertEquals("Test Title", metadata.get(TikaCoreProperties.TITLE));
    }

    @Test
    public void testMalformedFreeformItemsAreSkipped() throws Exception {
        byte[] name = box("name", new byte[4], "MusicBrainz Album Id".getBytes(
                StandardCharsets.UTF_8));
        byte[] mean = box("mean", new byte[4], "com.apple.iTunes".getBytes(
                StandardCharsets.UTF_8));
        byte[] beyondTheItem = data("33333333-3333-3333-3333-333333333333");
        ByteBuffer.wrap(beyondTheItem).putInt(4096);
        byte[] belowTheHeader = data("33333333-3333-3333-3333-333333333333");
        ByteBuffer.wrap(belowTheHeader).putInt(4);
        byte[] binary = box("data", new byte[]{0, 0, 0, (byte) 0x80, 0, 0, 0, 0},
                new byte[]{1, 2, 3});
        byte[] ilst = box("ilst",
                box("----", mean, name, beyondTheItem),
                box("----", mean, name, belowTheHeader),
                box("----", mean, name, binary),
                box("\u00A9nam", data("Test Title")));
        byte[] hdlr = box("hdlr", new byte[8], "mdir".getBytes(StandardCharsets.ISO_8859_1));
        byte[] meta = box("meta", new byte[4], hdlr, ilst);

        Metadata metadata = new Metadata();
        XHTMLContentHandler xhtml = new XHTMLContentHandler(new DefaultHandler(), metadata);
        xhtml.startDocument();
        new TikaUserDataBox("udta", meta, metadata, xhtml, new ParseContext());

        assertNull(metadata.get(Audio.MUSICBRAINZ_ALBUM_ID));
        assertEquals("Test Title", metadata.get(TikaCoreProperties.TITLE));
    }

    private static byte[] freeform(String mean, String name, String... values) {
        byte[][] atoms = new byte[values.length + 2][];
        atoms[0] = box("mean", new byte[4], mean.getBytes(StandardCharsets.UTF_8));
        atoms[1] = box("name", new byte[4], name.getBytes(StandardCharsets.UTF_8));
        for (int i = 0; i < values.length; i++) {
            atoms[i + 2] = data(values[i]);
        }
        return box("----", atoms);
    }

    private static byte[] data(String value) {
        //value type 1 (UTF-8) and an empty locale
        return box("data", new byte[]{0, 0, 0, 1, 0, 0, 0, 0},
                value.getBytes(StandardCharsets.UTF_8));
    }

    private static byte[] box(String type, byte[]... parts) {
        int size = 8;
        for (byte[] part : parts) {
            size += part.length;
        }
        ByteBuffer buf = ByteBuffer.allocate(size);
        buf.putInt(size);
        buf.put(type.getBytes(StandardCharsets.ISO_8859_1));
        for (byte[] part : parts) {
            buf.put(part);
        }
        return buf.array();
    }
}
