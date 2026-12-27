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
package org.apache.tika.parser.mp3;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
import java.util.List;

import org.junit.jupiter.api.Test;

import org.apache.tika.TikaTest;
import org.apache.tika.io.TikaInputStream;
import org.apache.tika.metadata.Audio;
import org.apache.tika.metadata.HttpHeaders;
import org.apache.tika.metadata.Metadata;
import org.apache.tika.metadata.TikaCoreProperties;
import org.apache.tika.metadata.XMPDM;
import org.apache.tika.parser.ParseContext;
import org.apache.tika.parser.audio.MusicTags;
import org.apache.tika.sax.BodyContentHandler;

/**
 * Test case for parsing mp3 files.
 */
public class Mp3ParserTest extends TikaTest {

    /**
     * Checks the duration of an MP3 file.
     *
     * @param metadata the metadata object
     * @param expected the expected duration, rounded as seconds
     */
    private static void checkDuration(Metadata metadata, int expected) {
        assertEquals(expected,
                Math.round(Float.parseFloat(metadata.get(XMPDM.DURATION))),
                "wrong duration");
    }

    /**
     * Test that with only ID3v1 tags, we get some information out
     */
    @Test
    public void testMp3ParsingID3v1() throws Exception {

        Metadata metadata = new Metadata();
        String content = getText("testMP3id3v1.mp3", metadata);

        assertEquals("audio/mpeg", metadata.get(HttpHeaders.CONTENT_TYPE));
        assertEquals("Test Title", metadata.get(TikaCoreProperties.TITLE));
        assertEquals("Test Artist", metadata.get(TikaCoreProperties.CREATOR));

        assertContains("Test Title", content);
        assertContains("Test Artist", content);
        assertContains("Test Album", content);
        assertContains("2008", content);
        assertContains("Test Comment", content);
        assertContains("Rock", content);

        assertEquals("MPEG 3 Layer III Version 1", metadata.get("mp3:version"));
        assertEquals("44100", metadata.get(XMPDM.AUDIO_SAMPLE_RATE));
        assertEquals("1", metadata.get(Audio.CHANNELS));
        checkDuration(metadata, 2);
    }

    /**
     * Test that with only ID3v2 tags, we get the full
     * set of information out.
     */
    @Test
    public void testMp3ParsingID3v2() throws Exception {
        Metadata metadata = new Metadata();
        String content = getText("testMP3id3v2.mp3", metadata);

        // Check core properties
        assertEquals("audio/mpeg", metadata.get(HttpHeaders.CONTENT_TYPE));
        assertEquals("Test Title", metadata.get(TikaCoreProperties.TITLE));
        assertEquals("Test Artist", metadata.get(TikaCoreProperties.CREATOR));

        // Check the textual contents
        assertContains("Test Title", content);
        assertContains("Test Artist", content);
        assertContains("Test Album", content);
        assertContains("2008", content);
        assertContains("Test Comment", content);
        assertContains("Rock", content);
        assertContains(", track 1", content);
        assertContains(", disc 1", content);

        // Check un-typed audio properties
        assertEquals("MPEG 3 Layer III Version 1", metadata.get("mp3:version"));
        assertEquals("44100", metadata.get(XMPDM.AUDIO_SAMPLE_RATE));
        assertEquals("1", metadata.get(Audio.CHANNELS));
        assertEquals("128000", metadata.get(Audio.BITRATE));
        assertEquals("false", metadata.get(Audio.IS_VARIABLE_BITRATE));

        // Check XMPDM-typed audio properties
        assertEquals("Test Album", metadata.get(XMPDM.ALBUM));
        assertEquals("Test Artist", metadata.get(XMPDM.ARTIST));
        assertEquals("Test Album Artist", metadata.get(XMPDM.ALBUM_ARTIST));
        assertEquals(null, metadata.get(XMPDM.COMPOSER));
        assertEquals("Test Copyright", metadata.get(XMPDM.COPYRIGHT));
        assertEquals("2008", metadata.get(XMPDM.RELEASE_DATE));
        assertEquals("Rock", metadata.get(XMPDM.GENRE));
        assertEquals("XXX - ID3v1 Comment\nTest Comment",
                metadata.get(XMPDM.LOG_COMMENT.getName()));
        assertEquals("1", metadata.get(XMPDM.TRACK_NUMBER));
        //TPOS "1/1" is normalized into number and total; the raw form survives
        assertEquals("1", metadata.get(XMPDM.DISC_NUMBER));
        assertEquals("1", metadata.get(Audio.DISC_COUNT));
        assertEquals("1/1", metadata.get(Audio.RAW_DISC_NUMBER));
        assertEquals("1", metadata.get(XMPDM.COMPILATION));

        assertEquals("44100", metadata.get(XMPDM.AUDIO_SAMPLE_RATE));
        assertEquals("Mono", metadata.get(XMPDM.AUDIO_CHANNEL_TYPE));
        assertEquals("MP3", metadata.get(XMPDM.AUDIO_COMPRESSOR));
        checkDuration(metadata, 2);
    }

    /**
     * Test that cover art in an ID3v2 APIC frame becomes an embedded
     * document, with no extra metadata on the audio document itself
     */
    @Test
    public void testMp3ParsingID3v2CoverArt() throws Exception {
        List<Metadata> metadataList = getRecursiveMetadata("testMP3_coverArt.mp3");

        assertEquals(2, metadataList.size());
        assertEquals("audio/mpeg", metadataList.get(0).get(HttpHeaders.CONTENT_TYPE));

        Metadata pictureMetadata = metadataList.get(1);
        assertEquals("image/png", pictureMetadata.get(HttpHeaders.CONTENT_TYPE));
        //the front cover is the file's thumbnail
        assertEquals(TikaCoreProperties.EmbeddedResourceType.THUMBNAIL.toString(),
                pictureMetadata.get(TikaCoreProperties.EMBEDDED_RESOURCE_TYPE));
        assertEquals("Test Cover", pictureMetadata.get(TikaCoreProperties.TITLE));
        assertEquals("Cover (front)", pictureMetadata.get(TikaCoreProperties.DESCRIPTION));
    }

    /**
     * Test that a file with several APIC frames yields one embedded
     * document per picture, in file order. The first frame is larger
     * than 127 bytes, so this also exercises the synchsafe frame sizes
     * of ID3v2.4: reading them as plain integers desyncs the frame walk
     * and loses every picture after the first
     */
    @Test
    public void testMp3ParsingID3v24MultipleCovers() throws Exception {
        assertTwoCovers("testMP3_twoCovers.mp3");
    }

    /**
     * Test the same two pictures in an ID3v2.3 tag, whose frame sizes
     * are plain integers
     */
    @Test
    public void testMp3ParsingID3v23MultipleCovers() throws Exception {
        assertTwoCovers("testMP3v23_twoCovers.mp3");
    }

    private void assertTwoCovers(String fileName) throws Exception {
        List<Metadata> metadataList = getRecursiveMetadata(fileName);

        assertEquals(3, metadataList.size());
        assertEquals("audio/mpeg", metadataList.get(0).get(HttpHeaders.CONTENT_TYPE));

        //the 64x40 front cover comes first in the file,
        //the 30x30 back cover second
        Metadata front = metadataList.get(1);
        assertEquals("image/png", front.get(HttpHeaders.CONTENT_TYPE));
        assertEquals(TikaCoreProperties.EmbeddedResourceType.THUMBNAIL.toString(),
                front.get(TikaCoreProperties.EMBEDDED_RESOURCE_TYPE));
        assertEquals("Front Cover", front.get(TikaCoreProperties.TITLE));
        assertEquals("Cover (front)", front.get(TikaCoreProperties.DESCRIPTION));

        Metadata back = metadataList.get(2);
        assertEquals("image/png", back.get(HttpHeaders.CONTENT_TYPE));
        assertEquals(TikaCoreProperties.EmbeddedResourceType.INLINE.toString(),
                back.get(TikaCoreProperties.EMBEDDED_RESOURCE_TYPE));
        assertEquals("Back Cover", back.get(TikaCoreProperties.TITLE));
        assertEquals("Cover (back)", back.get(TikaCoreProperties.DESCRIPTION));
    }

    /**
     * Test that metadata is added before xhtml content
     * is written...so that more metadata shows up in the xhtml
     */
    @Test
    public void testAddingToMetadataBeforeWriting() throws Exception {
        String content = getXML("testMP3id3v1.mp3").xml;
        assertContains("<meta name=\"xmpDM:audioSampleRate\" content=\"44100\"", content);
        assertContains("<meta name=\"xmpDM:duration\" content=\"2.455", content);
        assertContains("meta name=\"xmpDM:audioChannelType\" content=\"Mono\"", content);
    }

    /**
     * Test that with both id3v2 and id3v1, we prefer the
     * details from id3v2
     */
    @Test
    public void testMp3ParsingID3v1v2() throws Exception {
        Metadata metadata = new Metadata();
        String content = getText("testMP3id3v1_v2.mp3", metadata);

        assertEquals("audio/mpeg", metadata.get(HttpHeaders.CONTENT_TYPE));
        assertEquals("Test Title", metadata.get(TikaCoreProperties.TITLE));
        assertEquals("Test Artist", metadata.get(TikaCoreProperties.CREATOR));

        assertContains("Test Title", content);
        assertContains("Test Artist", content);
        assertContains("Test Album", content);
        assertContains("2008", content);
        assertContains("Test Comment", content);
        assertContains("Rock", content);

        assertEquals("MPEG 3 Layer III Version 1", metadata.get("mp3:version"));
        assertEquals("44100", metadata.get(XMPDM.AUDIO_SAMPLE_RATE));
        assertEquals("1", metadata.get(Audio.CHANNELS));
        checkDuration(metadata, 2);
    }

    /**
     * The frames of testMP3vbr.mp3 alternate between 128 and 192 kbps, so
     * the reported bitrate is the average and the stream is variable rate.
     */
    @Test
    public void testMp3VariableBitRate() throws Exception {
        Metadata metadata = new Metadata();
        getText("testMP3vbr.mp3", metadata);

        assertEquals("audio/mpeg", metadata.get(HttpHeaders.CONTENT_TYPE));
        assertEquals("160000", metadata.get(Audio.BITRATE));
        assertEquals("true", metadata.get(Audio.IS_VARIABLE_BITRATE));
    }

    /**
     * The first frame of testMP3cbrInfoTag.mp3 is an 'Info' tag frame
     * written at 128 kbps while the audio frames are 320 kbps. The tag frame
     * must not show up in the bitrate statistics: the file is constant rate
     * at 320 kbps, not variable rate.
     */
    @Test
    public void testMp3ConstantBitRateWithInfoTagFrame() throws Exception {
        Metadata metadata = new Metadata();
        getText("testMP3cbrInfoTag.mp3", metadata);

        assertEquals("audio/mpeg", metadata.get(HttpHeaders.CONTENT_TYPE));
        assertEquals("320000", metadata.get(Audio.BITRATE));
        assertEquals("false", metadata.get(Audio.IS_VARIABLE_BITRATE));
    }

    /**
     * Test that with only ID3v2 tags, of version 2.4, we get the full
     * set of information out.
     */
    @Test
    public void testMp3ParsingID3v24() throws Exception {
        Metadata metadata = new Metadata();
        String content = getText("testMP3id3v24.mp3", metadata);

        assertEquals("audio/mpeg", metadata.get(HttpHeaders.CONTENT_TYPE));
        assertEquals("Test Title", metadata.get(TikaCoreProperties.TITLE));
        assertEquals("Test Artist", metadata.get(TikaCoreProperties.CREATOR));

        assertContains("Test Title", content);
        assertContains("Test Artist", content);
        assertContains("Test Album", content);
        assertContains("2008", content);
        assertContains("Test Comment", content);
        assertContains("Rock", content);
        assertContains(", disc 1", content);

        assertEquals("MPEG 3 Layer III Version 1", metadata.get("mp3:version"));
        assertEquals("44100", metadata.get(XMPDM.AUDIO_SAMPLE_RATE));
        assertEquals("1", metadata.get(Audio.CHANNELS));
        checkDuration(metadata, 2);

        // Check XMPDM-typed audio properties
        assertEquals("Test Album", metadata.get(XMPDM.ALBUM));
        assertEquals("Test Artist", metadata.get(XMPDM.ARTIST));
        assertEquals("Test Album Artist", metadata.get(XMPDM.ALBUM_ARTIST));
        assertEquals(null, metadata.get(XMPDM.COMPOSER));
        assertEquals("Test Copyright", metadata.get(XMPDM.COPYRIGHT));
        assertEquals("2008", metadata.get(XMPDM.RELEASE_DATE));
        assertEquals("Rock", metadata.get(XMPDM.GENRE));
        assertEquals("1", metadata.get(XMPDM.COMPILATION));

        //TRCK "3/12" is normalized into number and total; the raw form survives
        assertEquals("3", metadata.get(XMPDM.TRACK_NUMBER));
        assertEquals("12", metadata.get(Audio.TRACK_COUNT));
        assertEquals("3/12", metadata.get(Audio.RAW_TRACK_NUMBER));
        assertEquals("1", metadata.get(XMPDM.DISC_NUMBER));
    }

    /**
     * Tests that a file with characters not in the ISO 8859-1
     * range is correctly handled
     */
    @Test
    public void testMp3ParsingID3i18n() throws Exception {
        Metadata metadata = new Metadata();
        String content = getText("testMP3i18n.mp3", metadata);

        assertEquals("audio/mpeg", metadata.get(HttpHeaders.CONTENT_TYPE));
        assertEquals("Une chason en Fran\u00e7ais", metadata.get(TikaCoreProperties.TITLE));
        assertEquals("Test Artist \u2468\u2460", metadata.get(TikaCoreProperties.CREATOR));
        assertEquals("Test Artist \u2468\u2460", metadata.get(XMPDM.ARTIST));
        assertEquals("Test Album \u2460\u2468", metadata.get(XMPDM.ALBUM));

        assertEquals("Eng - Comment Desc\nThis is a \u1357\u2468\u2460 Comment",
                metadata.get(XMPDM.LOG_COMMENT));

        assertEquals("MPEG 3 Layer III Version 1", metadata.get("mp3:version"));
        assertEquals("44100", metadata.get(XMPDM.AUDIO_SAMPLE_RATE));
        assertEquals("1", metadata.get(Audio.CHANNELS));
        checkDuration(metadata, 2);
    }

    /**
     * Tests that a file with the last frame slightly
     * truncated does not cause an EOF and does
     * not lead to an infinite loop.
     */
    @Test
    public void testMp3ParsingID3i18nTruncated() throws Exception {
        Metadata metadata = new Metadata();
        String content = getText("testMP3i18n_truncated.mp3", metadata);

        assertEquals("audio/mpeg", metadata.get(HttpHeaders.CONTENT_TYPE));
        assertEquals("Une chason en Fran\u00e7ais", metadata.get(TikaCoreProperties.TITLE));
        assertEquals("Test Artist \u2468\u2460", metadata.get(TikaCoreProperties.CREATOR));
        assertEquals("Test Artist \u2468\u2460", metadata.get(XMPDM.ARTIST));
        assertEquals("Test Album \u2460\u2468", metadata.get(XMPDM.ALBUM));

        assertEquals("Eng - Comment Desc\nThis is a \u1357\u2468\u2460 Comment",
                metadata.get(XMPDM.LOG_COMMENT));

        assertEquals("MPEG 3 Layer III Version 1", metadata.get("mp3:version"));
        assertEquals("44100", metadata.get(XMPDM.AUDIO_SAMPLE_RATE));
        assertEquals("1", metadata.get(Audio.CHANNELS));
        checkDuration(metadata, 2);
    }

    /**
     * Tests that a file with both lyrics and
     * ID3v2 tags gets both extracted correctly
     */
    @Test
    public void testMp3ParsingLyrics() throws Exception {

        // Note - our test file has a lyrics tag, but lacks any
        //  lyrics in the tags, so we can't test that bit
        // TODO Find a better sample file
        Metadata metadata = new Metadata();
        String content = getText("testMP3lyrics.mp3", metadata);

        //a real 192 kbps constant bitrate file
        assertEquals("192000", metadata.get(Audio.BITRATE));
        assertEquals("false", metadata.get(Audio.IS_VARIABLE_BITRATE));

        assertEquals("audio/mpeg", metadata.get(HttpHeaders.CONTENT_TYPE));
        assertEquals("Test Title", metadata.get(TikaCoreProperties.TITLE));
        assertEquals("Test Artist", metadata.get(TikaCoreProperties.CREATOR));

        assertContains("Test Title", content);
        assertContains("Test Artist", content);
        assertContains("Test Album", content);
        assertContains("2008", content);
        assertContains("Test Comment", content);
        assertContains("Rock", content);

        assertEquals("MPEG 3 Layer III Version 1", metadata.get("mp3:version"));
        assertEquals("44100", metadata.get(XMPDM.AUDIO_SAMPLE_RATE));
        assertEquals("2", metadata.get(Audio.CHANNELS));
        checkDuration(metadata, 1);
    }

    @Test
    public void testID3v2Frame() throws Exception {
        byte[] empty = new byte[]{0x49, 0x44, 0x33, 3, 1, 0, 0, 0, 0, 0};

        assertEquals(11, ID3v2Frame.getInt(new byte[]{0, 0, 0, 0x0b}));
        assertEquals(257, ID3v2Frame.getInt(new byte[]{0, 0, 1, 1}));

        ID3v2Frame f =
                (ID3v2Frame) ID3v2Frame.createFrameIfPresent(TikaInputStream.get(empty));
        assertEquals(3, f.getMajorVersion());
        assertEquals(1, f.getMinorVersion());
        assertEquals(0, f.getFlags());
        assertEquals(0, f.getLength());
        assertEquals(0, f.getData().length);

        assertEquals("", ID3v2Frame.getTagString(f.getData(), 0, 0));
        assertEquals("", ID3v2Frame.getTagString(new byte[]{0, 0, 0, 0}, 0, 3));
        assertEquals("A", ID3v2Frame.getTagString(new byte[]{(byte) 'A', 0, 0, 0}, 0, 3));
    }

    @Test
    public void testTIKA1589_noId3ReturnsDurationCorrectly() throws Exception {
        assertEquals("2.4555110931396484", getXML("testMP3noid3.mp3").metadata.get(XMPDM.DURATION));
    }

    /** An untagged file has no body text: no "null" album and no duration paragraph (TIKA-4907). */
    @Test
    public void testNoId3HasEmptyBody() throws Exception {
        Metadata metadata = new Metadata();
        String content = getText("testMP3noid3.mp3", metadata);
        assertEquals("", content.trim());
        assertEquals("2.4555110931396484", metadata.get(XMPDM.DURATION));
    }

    /** The duration lives in metadata only; a tagged file's body no longer repeats it. */
    @Test
    public void testDurationNotInBody() throws Exception {
        Metadata metadata = new Metadata();
        String content = getText("testMP3id3v2.mp3", metadata);
        assertContains("Test Title", content);
        assertFalse(content.contains(metadata.get(XMPDM.DURATION)), content);
    }

    /**
     * This test will do nothing, unless you've downloaded the
     * mp3 file from TIKA-424 - the file cannot be
     * distributed with Tika.
     * This test will check for the complicated set of ID3v2.4
     * tags.
     */
    @Test
    public void testTIKA424() throws Exception {
        assumeTrue(
                Mp3ParserTest.class.getResourceAsStream("/test-documents/test2.mp3") != null);

        Metadata metadata = new Metadata();
        String content = getText("test2.mp3", metadata);

        assertEquals("audio/mpeg", metadata.get(HttpHeaders.CONTENT_TYPE));
        assertEquals("Plus loin vers l'ouest", metadata.get(TikaCoreProperties.TITLE));
        assertEquals("Merzhin", metadata.get(TikaCoreProperties.CREATOR));

        assertContains("Plus loin vers l'ouest", content);

        assertEquals("MPEG 3 Layer III Version 1", metadata.get("mp3:version"));
        assertEquals("44100", metadata.get(XMPDM.AUDIO_SAMPLE_RATE));
        assertEquals("2", metadata.get(Audio.CHANNELS));
    }

    /**
     * This tests that we can handle without errors (but perhaps not
     * all content) a file with a very very large ID3 frame that
     * has been truncated before the end of the ID3 tags.
     * In this case, it is a file with JPEG data in the ID3, which
     * is truncated before the end of the JPEG bit of the ID3 frame.
     */
    @Test
    public void testTIKA474() throws Exception {
        Metadata metadata = new Metadata();
        String content = getText("testMP3truncated.mp3", metadata);

        // Check we could get the headers from the start
        assertEquals("audio/mpeg", metadata.get(HttpHeaders.CONTENT_TYPE));
        assertEquals("Girl you have no faith in medicine", metadata.get(TikaCoreProperties.TITLE));
        assertEquals("The White Stripes", metadata.get(TikaCoreProperties.CREATOR));

        assertContains("Girl you have no faith in medicine", content);
        assertContains("The White Stripes", content);
        assertContains("Elephant", content);
        assertContains("2003", content);

        // File lacks any audio frames, so we can't know these
        assertEquals(null, metadata.get("mp3:version"));
        assertEquals(null, metadata.get(XMPDM.AUDIO_SAMPLE_RATE));
        assertEquals(null, metadata.get(Audio.CHANNELS));
    }

    @Test
    public void testId3v2TruncatedFrameHeader() throws Exception {
        //an ID3v2.3 tag with a valid TIT2 frame followed by a partial frame header
        //("TI"): now that the tag body is no longer zero-padded (TIKA-4812), the
        //RawTag walk must stop at the short tail instead of reading past it and
        //throwing ArrayIndexOutOfBoundsException out of the handler constructor.
        ByteArrayOutputStream tag = new ByteArrayOutputStream();
        tag.write(new byte[]{'I', 'D', '3', 3, 0, 0}); //ID3v2.3, no flags
        tag.write(new byte[]{0, 0, 0, 18});            //synchsafe body size = 18
        tag.write("TIT2".getBytes(StandardCharsets.ISO_8859_1));
        tag.write(new byte[]{0, 0, 0, 6});             //frame size = 6 (plain int, v2.3)
        tag.write(new byte[]{0, 0});                   //frame flags
        tag.write(new byte[]{0});                      //ISO-8859-1 encoding
        tag.write("Hello".getBytes(StandardCharsets.ISO_8859_1));
        tag.write("TI".getBytes(StandardCharsets.ISO_8859_1)); //truncated next frame header

        ID3v2Frame frame = (ID3v2Frame) ID3v2Frame.createFrameIfPresent(
                TikaInputStream.get(tag.toByteArray()));
        ID3v23Handler handler = new ID3v23Handler(frame);
        assertEquals("Hello", handler.getTitle());
    }

    // TIKA-1024
    @Test
    public void testNakedUTF16BOM() throws Exception {
        Metadata metadata = getXML("testNakedUTF16BOM.mp3").metadata;
        assertEquals("audio/mpeg", metadata.get(HttpHeaders.CONTENT_TYPE));
        assertEquals("", metadata.get(XMPDM.GENRE));
    }

    // each body used to abort the parse of readable audio (AIOOBE / SIOOBE / NPE)
    @Test
    public void testMalformedCommentFrameIsSkipped() throws Exception {
        byte[][] bodies = {
                new byte[0],                                  // empty body
                new byte[]{1},                                // no language
                new byte[]{0, 'e', 'n'},                      // truncated language
                new byte[]{5, 'e', 'n', 'g', 'D', 'e', 's', 'c', 0, 'T'}, // 0x05 = unknown encoding
                new byte[]{1, 'e', 'n', 'g', 0}               // ends before the double byte terminator
        };
        for (byte[] body : bodies) {
            String name = "COMM body of length " + body.length;
            Metadata metadata = new Metadata();
            try (TikaInputStream tis = TikaInputStream.get(mp3WithFrame("COMM", body))) {
                new Mp3Parser().parse(tis, new BodyContentHandler(-1), metadata, new ParseContext());
            }
            assertEquals("audio/mpeg", metadata.get(HttpHeaders.CONTENT_TYPE), name);
            // audio behind the broken tag is still read
            assertEquals("44100", metadata.get(XMPDM.AUDIO_SAMPLE_RATE), name);
        }
    }

    @Test
    public void testMusicBrainzReplayGainAndAcoustId() throws Exception {
        byte[] mp3 = mp3WithFrames(
                id3Frame("UFID", latin1("http://musicbrainz.org\u0000"
                        + "11111111-1111-1111-1111-111111111111")),
                id3Frame("UFID", latin1("http://www.cddb.com/id3/taginfo1.html\u0000other")),
                id3Frame("TXXX", latin1("\u0000MusicBrainz Release Track Id\u0000"
                        + "22222222-2222-2222-2222-222222222222")),
                id3Frame("TXXX", utf16("MusicBrainz Album Id",
                        "33333333-3333-3333-3333-333333333333")),
                //ID3v2.3 has no multiple values, taggers join the ids with a slash
                id3Frame("TXXX", latin1("\u0000MusicBrainz Artist Id\u0000"
                        + "44444444-4444-4444-4444-444444444444/"
                        + "55555555-5555-5555-5555-555555555555")),
                id3Frame("TXXX", latin1("\u0000replaygain_track_gain\u0000-7.25 dB")),
                id3Frame("TXXX", latin1("\u0000REPLAYGAIN_TRACK_PEAK\u00000.988553")),
                id3Frame("TXXX", latin1("\u0000Acoustid Id\u0000"
                        + "66666666-6666-6666-6666-666666666666")),
                id3Frame("TXXX", latin1("\u0000Some Other Tag\u0000value")));
        Metadata metadata = new Metadata();
        try (TikaInputStream tis = TikaInputStream.get(mp3)) {
            new Mp3Parser().parse(tis, new BodyContentHandler(-1), metadata, new ParseContext());
        }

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
        assertEquals("66666666-6666-6666-6666-666666666666", metadata.get(Audio.ACOUSTID_ID));
    }

    @Test
    public void testId3v24UserTextWithMultipleValues() throws Exception {
        byte[] body = ("\u0003MusicBrainz Artist Id\u0000"
                + "44444444-4444-4444-4444-444444444444\u0000"
                + "55555555-5555-5555-5555-555555555555").getBytes(StandardCharsets.UTF_8);
        ByteArrayOutputStream tag = new ByteArrayOutputStream();
        tag.write(new byte[]{'I', 'D', '3', 4, 0, 0});
        byte[] ufid = latin1("http://musicbrainz.org\u0000"
                + "11111111-1111-1111-1111-111111111111");
        tag.write(synchsafe(body.length + ufid.length + 20));
        tag.write("TXXX".getBytes(StandardCharsets.ISO_8859_1));
        tag.write(new byte[]{0, 0, 0, (byte) body.length, 0, 0});
        tag.write(body);

        tag.write("UFID".getBytes(StandardCharsets.ISO_8859_1));
        tag.write(new byte[]{0, 0, 0, (byte) ufid.length, 0, 0});
        tag.write(ufid);

        Metadata metadata = new Metadata();
        try (TikaInputStream tis = TikaInputStream.get(tag.toByteArray())) {
            ID3v2Frame frame = (ID3v2Frame) ID3v2Frame.createFrameIfPresent(tis);
            for (ID3Tags.ID3Comment userText : new ID3v24Handler(frame).getUserTexts()) {
                MusicTags.add(metadata, userText.getDescription(), userText.getText());
            }
        }

        assertArrayEquals(new String[]{"44444444-4444-4444-4444-444444444444",
                "55555555-5555-5555-5555-555555555555"},
                metadata.getValues(Audio.MUSICBRAINZ_ARTIST_ID));
        assertEquals("11111111-1111-1111-1111-111111111111",
                metadata.get(Audio.MUSICBRAINZ_RECORDING_ID));
    }

    @Test
    public void testId3v22UserTextAndFileId() throws Exception {
        byte[] txx = latin1("\u0000MusicBrainz Album Id\u0000"
                + "33333333-3333-3333-3333-333333333333");
        byte[] ufi = latin1("http://musicbrainz.org\u0000"
                + "11111111-1111-1111-1111-111111111111");
        ByteArrayOutputStream tag = new ByteArrayOutputStream();
        tag.write(new byte[]{'I', 'D', '3', 2, 0, 0});
        tag.write(synchsafe(txx.length + ufi.length + 12));
        tag.write(latin1("TXX"));
        tag.write(new byte[]{0, 0, (byte) txx.length});
        tag.write(txx);
        tag.write(latin1("UFI"));
        tag.write(new byte[]{0, 0, (byte) ufi.length});
        tag.write(ufi);

        Metadata metadata = new Metadata();
        try (TikaInputStream tis = TikaInputStream.get(tag.toByteArray())) {
            ID3v2Frame frame = (ID3v2Frame) ID3v2Frame.createFrameIfPresent(tis);
            for (ID3Tags.ID3Comment userText : new ID3v22Handler(frame).getUserTexts()) {
                MusicTags.add(metadata, userText.getDescription(), userText.getText());
            }
        }

        assertEquals("33333333-3333-3333-3333-333333333333",
                metadata.get(Audio.MUSICBRAINZ_ALBUM_ID));
        assertEquals("11111111-1111-1111-1111-111111111111",
                metadata.get(Audio.MUSICBRAINZ_RECORDING_ID));
    }

    @Test
    public void testUserTextInBigEndianUtf16() throws Exception {
        ByteArrayOutputStream body = new ByteArrayOutputStream();
        body.write(2);
        body.write("MusicBrainz Album Id".getBytes(StandardCharsets.UTF_16BE));
        body.write(new byte[]{0, 0});
        body.write("33333333-3333-3333-3333-333333333333".getBytes(StandardCharsets.UTF_16BE));
        Metadata metadata = new Metadata();
        try (TikaInputStream tis = TikaInputStream.get(
                mp3WithFrame("TXXX", body.toByteArray()))) {
            new Mp3Parser().parse(tis, new BodyContentHandler(-1), metadata, new ParseContext());
        }

        assertEquals("33333333-3333-3333-3333-333333333333",
                metadata.get(Audio.MUSICBRAINZ_ALBUM_ID));
    }

    private static byte[] synchsafe(int size) {
        return new byte[]{0, 0, (byte) (size >> 7 & 0x7f), (byte) (size & 0x7f)};
    }

    private static byte[] latin1(String text) {
        return text.getBytes(StandardCharsets.ISO_8859_1);
    }

    private static byte[] utf16(String description, String text) throws Exception {
        ByteArrayOutputStream body = new ByteArrayOutputStream();
        body.write(1);
        body.write(description.getBytes(StandardCharsets.UTF_16));
        body.write(new byte[]{0, 0});
        body.write(text.getBytes(StandardCharsets.UTF_16));
        return body.toByteArray();
    }

    // wraps the audio of testMP3noid3.mp3 in an ID3v2.3 tag holding the single given frame
    /**
     * The thumbnail follows the picture types, not the file order: a back
     * cover that comes first stays INLINE, the front cover behind it is
     * the THUMBNAIL.
     */
    @Test
    public void testBackCoverBeforeFrontCover() throws Exception {
        byte[] mp3 = mp3WithFrames(
                id3Frame("APIC", apicBody(4, "the back")),
                id3Frame("APIC", apicBody(3, "the front")));
        try (TikaInputStream tis = TikaInputStream.get(mp3)) {
            List<Metadata> metadataList =
                    getRecursiveMetadata(tis, new Metadata(), new ParseContext(), false);
            assertEquals(3, metadataList.size());
            assertEquals("Cover (back)", metadataList.get(1).get(TikaCoreProperties.DESCRIPTION));
            assertEquals(TikaCoreProperties.EmbeddedResourceType.INLINE.name(),
                    metadataList.get(1).get(TikaCoreProperties.EMBEDDED_RESOURCE_TYPE));
            assertEquals("Cover (front)", metadataList.get(2).get(TikaCoreProperties.DESCRIPTION));
            assertEquals(TikaCoreProperties.EmbeddedResourceType.THUMBNAIL.name(),
                    metadataList.get(2).get(TikaCoreProperties.EMBEDDED_RESOURCE_TYPE));
        }
    }

    private static byte[] apicBody(int pictureType, String description) throws Exception {
        ByteArrayOutputStream body = new ByteArrayOutputStream();
        body.write(0); //ISO-8859-1
        body.write("image/png".getBytes(StandardCharsets.ISO_8859_1));
        body.write(0);
        body.write(pictureType);
        body.write(description.getBytes(StandardCharsets.ISO_8859_1));
        body.write(0);
        body.write(new byte[]{(byte) 0x89, 'P', 'N', 'G', '\r', '\n', 0x1a, '\n'});
        return body.toByteArray();
    }

    private static byte[] id3Frame(String frameId, byte[] body) throws Exception {
        ByteArrayOutputStream frame = new ByteArrayOutputStream();
        frame.write(frameId.getBytes(StandardCharsets.US_ASCII));
        //ID3v2.3 frame sizes are plain 32 bit big endian
        frame.write(new byte[]{(byte) (body.length >>> 24), (byte) (body.length >>> 16),
                (byte) (body.length >>> 8), (byte) body.length});
        frame.write(new byte[]{0, 0});
        frame.write(body);
        return frame.toByteArray();
    }

    private byte[] mp3WithFrames(byte[]... frames) throws Exception {
        byte[] audio;
        try (TikaInputStream tis = getResourceAsStream("/test-documents/testMP3noid3.mp3")) {
            audio = tis.readAllBytes();
        }
        ByteArrayOutputStream body = new ByteArrayOutputStream();
        for (byte[] frame : frames) {
            body.write(frame);
        }
        ByteArrayOutputStream mp3 = new ByteArrayOutputStream();
        mp3.write("ID3".getBytes(StandardCharsets.US_ASCII));
        mp3.write(new byte[]{3, 0, 0});
        //the tag size is synchsafe (7 bits per byte)
        int size = body.size();
        mp3.write(new byte[]{(byte) ((size >>> 21) & 0x7f), (byte) ((size >>> 14) & 0x7f),
                (byte) ((size >>> 7) & 0x7f), (byte) (size & 0x7f)});
        mp3.write(body.toByteArray());
        mp3.write(audio);
        return mp3.toByteArray();
    }

    private byte[] mp3WithFrame(String frameId, byte[] body) throws Exception {
        byte[] audio;
        try (TikaInputStream tis = getResourceAsStream("/test-documents/testMP3noid3.mp3")) {
            audio = tis.readAllBytes();
        }

        ByteArrayOutputStream frame = new ByteArrayOutputStream();
        frame.write(frameId.getBytes(StandardCharsets.US_ASCII));
        // ID3v2.3 frame sizes are plain 32 bit big endian
        frame.write(new byte[]{(byte) (body.length >>> 24), (byte) (body.length >>> 16),
                (byte) (body.length >>> 8), (byte) body.length});
        frame.write(new byte[]{0, 0});
        frame.write(body);
        byte[] frames = frame.toByteArray();

        ByteArrayOutputStream mp3 = new ByteArrayOutputStream();
        mp3.write("ID3".getBytes(StandardCharsets.US_ASCII));
        mp3.write(new byte[]{3, 0, 0});
        // tag size is synchsafe (7 bits/byte), unlike the plain frame size above
        int size = frames.length;
        mp3.write(new byte[]{(byte) ((size >>> 21) & 0x7f), (byte) ((size >>> 14) & 0x7f),
                (byte) ((size >>> 7) & 0x7f), (byte) (size & 0x7f)});
        mp3.write(frames);
        mp3.write(audio);
        return mp3.toByteArray();
    }

    /**
     * MPEG2 layer 3 frames carry 576 samples instead of 1152, so the frame
     * walk must use the halved LSF frame length or it lands mid-frame and
     * the summed duration drifts (TIKA-4791). The fixture is a 22050 Hz CBR
     * file with 79 frames: 79 * 576 / 22050 = 2.06 seconds.
     */
    @Test
    public void testMp3Mpeg2LowSamplingFrequency() throws Exception {
        Metadata metadata = new Metadata();
        getText("testMP3mpeg2.mp3", metadata);

        assertEquals("audio/mpeg", metadata.get(HttpHeaders.CONTENT_TYPE));
        assertEquals("MPEG 3 Layer III Version 2", metadata.get("mp3:version"));
        assertEquals("22050", metadata.get(XMPDM.AUDIO_SAMPLE_RATE));
        assertEquals(2.0637f, Float.parseFloat(metadata.get(XMPDM.DURATION)), 0.005f);
    }
}
