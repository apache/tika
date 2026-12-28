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
package org.apache.tika.parser.ogg;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;

import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Base64;
import java.util.List;

import org.gagravarr.vorbis.VorbisComments;
import org.junit.jupiter.api.Test;
import org.xml.sax.ContentHandler;
import org.xml.sax.helpers.DefaultHandler;

import org.apache.tika.extractor.EmbeddedDocumentExtractor;
import org.apache.tika.io.TikaInputStream;
import org.apache.tika.metadata.Audio;
import org.apache.tika.metadata.HttpHeaders;
import org.apache.tika.metadata.Metadata;
import org.apache.tika.metadata.TikaCoreProperties;
import org.apache.tika.metadata.XMPDM;
import org.apache.tika.parser.ParseContext;
import org.apache.tika.sax.XHTMLContentHandler;

/**
 * Tests the mapping of Vorbis-style comments shared by all Ogg family parsers
 * (Vorbis, Opus, Speex, FLAC). The comments are fed into
 * {@link OggAudioParser#extractComments} directly; building a valid Ogg
 * container around them would exercise the container library rather than the
 * mapping under test.
 */
public class OggAudioParserTest {

    @Test
    public void testCopyrightCommentIsMapped() throws Exception {
        Metadata metadata = extractComments("copyright", "Test Copyright");

        assertEquals("Test Copyright", metadata.get(XMPDM.COPYRIGHT));
        //like vendor, the raw comment stays available under the vorbis: name
        assertEquals("Test Copyright", metadata.get("vorbis:copyright"));
    }

    @Test
    public void testAdditionalCopyrightCommentsAreKept() throws Exception {
        Metadata metadata = extractComments("copyright", "Test Copyright",
                "copyright", "Second Copyright");

        //xmpDM:copyright is single-valued: the first comment wins, while the
        //vorbis: passthrough keeps all values
        assertEquals("Test Copyright", metadata.get(XMPDM.COPYRIGHT));
        assertArrayEquals(new String[]{"Test Copyright", "Second Copyright"},
                metadata.getValues("vorbis:copyright"));
    }

    @Test
    public void testTrackAndDiscTotals() throws Exception {
        Metadata metadata = extractComments("tracknumber", "3/12",
                "discnumber", "1", "disctotal", "2");

        assertEquals("3", metadata.get(XMPDM.TRACK_NUMBER));
        assertEquals("12", metadata.get(Audio.TRACK_COUNT));
        assertEquals("3/12", metadata.get(Audio.RAW_TRACK_NUMBER));
        assertEquals("1", metadata.get(XMPDM.DISC_NUMBER));
        assertEquals("2", metadata.get(Audio.DISC_COUNT));
    }

    @Test
    public void testDegenerateTrackValues() throws Exception {
        Metadata metadata = extractComments("tracknumber", "3/of twelve",
                "discnumber", "/2");

        //non-numeric parts stay out of the typed properties but survive raw
        assertEquals("3", metadata.get(XMPDM.TRACK_NUMBER));
        assertNull(metadata.get(Audio.TRACK_COUNT));
        assertEquals("3/of twelve", metadata.get(Audio.RAW_TRACK_NUMBER));
        assertNull(metadata.get(XMPDM.DISC_NUMBER));
        assertEquals("2", metadata.get(Audio.DISC_COUNT));
        assertEquals("/2", metadata.get(Audio.RAW_DISC_NUMBER));
    }

    @Test
    public void testExplicitTotalWinsOverCombinedForm() throws Exception {
        Metadata metadata = extractComments("tracknumber", "3/12",
                "totaltracks", "14");

        assertEquals("3", metadata.get(XMPDM.TRACK_NUMBER));
        assertEquals("14", metadata.get(Audio.TRACK_COUNT));
    }

    @Test
    public void testMusicBrainzReplayGainAndAcoustId() throws Exception {
        Metadata metadata = extractComments(
                "MUSICBRAINZ_TRACKID", "11111111-1111-1111-1111-111111111111",
                "MUSICBRAINZ_RELEASETRACKID", "22222222-2222-2222-2222-222222222222",
                "MUSICBRAINZ_ALBUMID", "33333333-3333-3333-3333-333333333333",
                "MUSICBRAINZ_ARTISTID", "44444444-4444-4444-4444-444444444444",
                "MUSICBRAINZ_ARTISTID", "55555555-5555-5555-5555-555555555555",
                "replaygain_track_gain", "-7.25 dB",
                "REPLAYGAIN_TRACK_PEAK", "0.988553",
                "REPLAYGAIN_ALBUM_GAIN", "+1.5 dB",
                "REPLAYGAIN_REFERENCE_LOUDNESS", "89.0 dB",
                "ACOUSTID_ID", "66666666-6666-6666-6666-666666666666",
                "ACOUSTID_FINGERPRINT", "AQADtEmiRJkS");

        //the comment named track id holds the recording id, the track id
        //is in the release track id comment
        assertEquals("11111111-1111-1111-1111-111111111111",
                metadata.get(Audio.MUSICBRAINZ_RECORDING_ID));
        assertEquals("22222222-2222-2222-2222-222222222222",
                metadata.get(Audio.MUSICBRAINZ_TRACK_ID));
        assertEquals("33333333-3333-3333-3333-333333333333",
                metadata.get(Audio.MUSICBRAINZ_ALBUM_ID));
        assertArrayEquals(new String[]{"44444444-4444-4444-4444-444444444444",
                "55555555-5555-5555-5555-555555555555"},
                metadata.getValues(Audio.MUSICBRAINZ_ARTIST_ID));
        assertEquals("-7.25", metadata.get(Audio.REPLAYGAIN_TRACK_GAIN));
        assertEquals("0.988553", metadata.get(Audio.REPLAYGAIN_TRACK_PEAK));
        assertEquals("1.5", metadata.get(Audio.REPLAYGAIN_ALBUM_GAIN));
        assertEquals("89.0 dB", metadata.get(Audio.REPLAYGAIN_REFERENCE_LOUDNESS));
        assertEquals("66666666-6666-6666-6666-666666666666", metadata.get(Audio.ACOUSTID_ID));
        assertEquals("AQADtEmiRJkS", metadata.get(Audio.ACOUSTID_FINGERPRINT));
        assertEquals("11111111-1111-1111-1111-111111111111",
                metadata.get("vorbis:musicbrainz_trackid"));
    }

    @Test
    public void testReplayGainNumbersKeepTheirDigits() throws Exception {
        Metadata metadata = extractComments("REPLAYGAIN_TRACK_GAIN", "-.5 dB",
                "REPLAYGAIN_TRACK_PEAK", "0.000123",
                "REPLAYGAIN_ALBUM_PEAK", "1.000000");

        assertEquals("-0.5", metadata.get(Audio.REPLAYGAIN_TRACK_GAIN));
        assertEquals("0.000123", metadata.get(Audio.REPLAYGAIN_TRACK_PEAK));
        assertEquals("1.000000", metadata.get(Audio.REPLAYGAIN_ALBUM_PEAK));
    }

    @Test
    public void testGainThatIsNotANumberIsLeftOut() throws Exception {
        Metadata metadata = extractComments("REPLAYGAIN_TRACK_GAIN", "loud");

        assertNull(metadata.get(Audio.REPLAYGAIN_TRACK_GAIN));
        assertEquals("loud", metadata.get("vorbis:replaygain_track_gain"));
    }

    /**
     * A metadata_block_picture comment becomes an embedded document with
     * the declared mime type, description and picture type, while the raw
     * base64 block stays out of the vorbis passthrough metadata.
     */
    @Test
    public void testMetadataBlockPictureBecomesEmbeddedDocument() throws Exception {
        String block = pictureBlock(4, "Back cover");//picture type: cover (back)

        List<Metadata> pictures = new ArrayList<>();
        ParseContext context = collectingContext(pictures);

        Metadata metadata = extractComments(context, "metadata_block_picture", block);

        assertEquals(1, pictures.size());
        Metadata pictureMetadata = pictures.get(0);
        assertEquals("image/jpeg", pictureMetadata.get(HttpHeaders.CONTENT_TYPE));
        //the only picture is the file's thumbnail, front cover or not
        assertEquals(TikaCoreProperties.EmbeddedResourceType.THUMBNAIL.toString(),
                pictureMetadata.get(TikaCoreProperties.EMBEDDED_RESOURCE_TYPE));
        assertEquals("Back cover", pictureMetadata.get(TikaCoreProperties.TITLE));
        assertEquals("Cover (back)", pictureMetadata.get(TikaCoreProperties.DESCRIPTION));
        assertNull(metadata.get("vorbis:metadata_block_picture"));
    }

    /**
     * The front cover is the thumbnail even when another picture comes
     * first; the others are inline pictures.
     */
    @Test
    public void testFrontCoverIsTheThumbnail() throws Exception {
        List<Metadata> pictures = new ArrayList<>();
        ParseContext context = collectingContext(pictures);

        extractComments(context, "metadata_block_picture", pictureBlock(4, "Back cover"),
                "metadata_block_picture", pictureBlock(3, "Front cover"),
                "metadata_block_picture", pictureBlock(8, "Artist"));

        assertEquals(3, pictures.size());
        assertEquals(TikaCoreProperties.EmbeddedResourceType.INLINE.toString(),
                pictures.get(0).get(TikaCoreProperties.EMBEDDED_RESOURCE_TYPE));
        assertEquals("Front cover", pictures.get(1).get(TikaCoreProperties.TITLE));
        assertEquals(TikaCoreProperties.EmbeddedResourceType.THUMBNAIL.toString(),
                pictures.get(1).get(TikaCoreProperties.EMBEDDED_RESOURCE_TYPE));
        assertEquals(TikaCoreProperties.EmbeddedResourceType.INLINE.toString(),
                pictures.get(2).get(TikaCoreProperties.EMBEDDED_RESOURCE_TYPE));
    }

    /**
     * Builds a base64 metadata_block_picture comment holding a jpeg of the
     * given picture type and description.
     */
    private static String pictureBlock(int pictureType, String descriptionText) {
        byte[] pictureData = new byte[]{1, 2, 3, 4};
        byte[] mime = "image/jpeg".getBytes(StandardCharsets.ISO_8859_1);
        byte[] description = descriptionText.getBytes(StandardCharsets.UTF_8);
        ByteBuffer buffer = ByteBuffer.allocate(4 + 4 + mime.length + 4 + description.length +
                16 + 4 + pictureData.length);
        buffer.putInt(pictureType);
        buffer.putInt(mime.length).put(mime);
        buffer.putInt(description.length).put(description);
        buffer.putInt(1).putInt(1).putInt(24).putInt(0);//width, height, depth, colors
        buffer.putInt(pictureData.length).put(pictureData);
        return Base64.getEncoder().encodeToString(buffer.array());
    }

    private static ParseContext collectingContext(List<Metadata> pictures) {
        ParseContext context = new ParseContext();
        context.set(EmbeddedDocumentExtractor.class, new EmbeddedDocumentExtractor() {
            @Override
            public boolean shouldParseEmbedded(Metadata metadata, ParseContext parseContext) {
                return true;
            }

            @Override
            public void parseEmbedded(TikaInputStream stream, ContentHandler handler,
                    Metadata metadata, ParseContext parseContext, boolean outputHtml) {
                pictures.add(metadata);
            }
        });
        return context;
    }

    private static Metadata extractComments(String... keysAndValues) throws Exception {
        return extractComments(new ParseContext(), keysAndValues);
    }

    /**
     * Runs the given key/value comment pairs through the shared comment
     * extraction and returns the resulting metadata.
     */
    private static Metadata extractComments(ParseContext context, String... keysAndValues)
            throws Exception {
        VorbisComments comments = new VorbisComments();
        comments.addComment("title", "Test Title");
        comments.addComment("artist", "Test Artist");
        comments.addComment("album", "Test Album");
        for (int i = 0; i < keysAndValues.length; i += 2) {
            comments.addComment(keysAndValues[i], keysAndValues[i + 1]);
        }

        Metadata metadata = new Metadata();
        XHTMLContentHandler xhtml = new XHTMLContentHandler(new DefaultHandler(), metadata);
        xhtml.startDocument();
        //emit the returned pictures, as the parsers do
        OggAudioParser.extractPictures(
                OggAudioParser.extractComments(metadata, xhtml, comments),
                xhtml, context);
        xhtml.endDocument();
        return metadata;
    }
}
