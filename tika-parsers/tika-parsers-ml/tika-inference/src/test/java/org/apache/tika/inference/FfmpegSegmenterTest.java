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

import static java.nio.charset.StandardCharsets.UTF_8;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

import java.io.InterruptedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import org.apache.tika.exception.TikaConfigException;
import org.apache.tika.exception.TikaException;
import org.apache.tika.parser.ParseContext;
import org.apache.tika.parser.inference.MediaConfig;
import org.apache.tika.parser.inference.MediaFormats;
import org.apache.tika.parser.inference.Modality;
import org.apache.tika.utils.ProcessUtils;

/** The grid and the probe parser need no ffmpeg; the last test synthesizes a tagged mp3. */
public class FfmpegSegmenterTest {

    @TempDir
    Path tmp;

    @Test
    public void testCells() throws Exception {
        MediaConfig config = new MediaConfig();
        // defaults 25/5: [0,25] [20,44]; the next start (40) is inside the last cell
        assertEquals(2, MediaSegmenter.count(44_000, config, Integer.MAX_VALUE),
                "a tail inside the previous cell's overlap is not a cell");
        MediaSegmenter.Cell last = MediaSegmenter.cell(1, 44_000, config);
        assertEquals(20_000, last.startMs());
        assertEquals(44_000, last.endMs());
        assertEquals(1, MediaSegmenter.count(25_000, config, Integer.MAX_VALUE));
        assertEquals(2, MediaSegmenter.count(30_000, config, Integer.MAX_VALUE),
                "a 30 s file is two cells: no cell may reach a 30 s audio cap");
        assertEquals(3, MediaSegmenter.count(65_000, config, Integer.MAX_VALUE));
        assertEquals(1, MediaSegmenter.count(1_000, config, Integer.MAX_VALUE));
        assertEquals(0, MediaSegmenter.count(0, config, Integer.MAX_VALUE));
        // a container may claim any duration: the cap bounds the work, not the claim
        assertEquals(3, MediaSegmenter.count(Long.MAX_VALUE / 2, config, 3));
        assertEquals(Integer.MAX_VALUE,
                MediaSegmenter.count(Long.MAX_VALUE, config, Integer.MAX_VALUE),
                "counted, never listed");
        config.getSegment().setOverlap(-5);
        assertThrows(TikaException.class, () -> MediaSegmenter.count(52_000, config, 10),
                "a negative overlap would leave gaps");
        config.getSegment().setOverlap(25);
        assertThrows(TikaException.class, () -> MediaSegmenter.count(52_000, config, 10),
                "overlap equal to the window is a zero stride");
    }

    /** A cut that starts past the last packet is refused, for sound and for picture. */
    @Test
    public void testCutPastTheEndIsNotAFile() throws Exception {
        FfmpegSegmenter segmenter = new FfmpegSegmenter();
        assumeTrue(segmenter.available(), "ffmpeg not on the PATH");
        Path clip = tmp.resolve("clip.mp4");
        assertEquals(0, ProcessUtils.execute(new ProcessBuilder("ffmpeg", "-loglevel", "error",
                "-y", "-f", "lavfi", "-i", "testsrc=duration=2:size=64x64:rate=5",
                "-f", "lavfi", "-i", "sine=frequency=440:duration=2", "-c:v", "libx264",
                "-c:a", "aac", clip.toString()), 60_000, 10_000, 10_000).getExitValue());
        Path dir = Files.createDirectory(tmp.resolve("cuts"));
        MediaSegmenter.Cell past = new MediaSegmenter.Cell(3, 60_000, 85_000);
        for (Modality modality : List.of(Modality.AUDIO, Modality.VISUAL)) {
            assertThrows(MediaSegmenter.PastEnd.class, () -> segmenter.cut(clip, past, modality,
                    dir, new MediaFormats(), 1, new ParseContext()), modality.toString());
        }
        try (java.util.stream.Stream<Path> left = Files.list(dir)) {
            assertEquals(0, left.count(), "no empty file is left behind");
        }
        assertTrue(Files.size(segmenter.cut(clip, new MediaSegmenter.Cell(0, 0, 2_000),
                Modality.VISUAL, dir, new MediaFormats(), 1, new ParseContext())) > 0);
    }

    /** The arguments that bound a cut: its span, its threads, the formats, and no empty output. */
    @Test
    public void testCommand() {
        MediaFormats formats = new MediaFormats();
        formats.setAllowedFormats(List.of("mov", "wav"));
        MediaSegmenter.Cell cell = new MediaSegmenter.Cell(3, 60_000, 85_500);
        Path media = tmp.resolve("in.mp4");
        for (boolean audio : new boolean[]{true, false}) {
            Path out = tmp.resolve(audio ? "3.ogg" : "3.mp4");
            List<String> cmd = FfmpegSegmenter.command(media, cell, audio, out, formats, 2);
            String at = String.join(" ", cmd);
            assertEquals("ffmpeg", cmd.get(0));
            assertEquals(out.toAbsolutePath().toString(), cmd.get(cmd.size() - 1), at);
            int input = cmd.indexOf("-i");
            assertEquals(media.toAbsolutePath().toString(), cmd.get(input + 1), at);
            // input options: after -i they would apply to the output, or not at all
            for (String[] option : new String[][]{{"-ss", "60.000"}, {"-t", "25.500"},
                    {"-format_whitelist", "mov,wav"}, {"-abort_on", "empty_output"},
                    {"-threads", "2"}, {"-filter_threads", "2"}}) {
                int i = cmd.indexOf(option[0]);
                assertTrue(i >= 0 && i < input, option[0] + " before the input: " + at);
                assertEquals(option[1], cmd.get(i + 1), at);
            }
            assertTrue(cmd.contains("-nostdin"), at);
            assertEquals(audio, cmd.contains("-vn"), at);
            assertEquals(!audio, cmd.contains("-an"), at);
            // the encoder's own count, after the input
            assertEquals(audio ? -1 : 1, Integer.signum(cmd.lastIndexOf("-threads") - input), at);
        }
        List<String> none = FfmpegSegmenter.command(media, cell, true, tmp.resolve("o"), formats, 0);
        assertEquals("1", none.get(none.indexOf("-threads") + 1),
                "never zero threads: ffmpeg reads that as all cores");
    }

    /** An interrupt is not reported as the parse running out of time. */
    @Test
    public void testInterruptIsNotATimeout() throws Exception {
        FfmpegSegmenter segmenter = new FfmpegSegmenter();
        assumeTrue(segmenter.available(), "ffmpeg not on the PATH");
        Path clip = tmp.resolve("clip.wav");
        assertEquals(0, ProcessUtils.execute(new ProcessBuilder("ffmpeg", "-loglevel", "error",
                "-y", "-f", "lavfi", "-i", "sine=frequency=440:duration=2",
                clip.toString()), 60_000, 10_000, 10_000).getExitValue());
        Path dir = Files.createDirectory(tmp.resolve("cuts"));
        try {
            Thread.currentThread().interrupt();
            assertThrows(InterruptedIOException.class, () -> segmenter.cut(clip,
                    new MediaSegmenter.Cell(0, 0, 2_000), Modality.AUDIO, dir, new MediaFormats(),
                    1, new ParseContext()));
            assertTrue(Thread.currentThread().isInterrupted(), "the flag is the caller's to see");
            assertThrows(InterruptedIOException.class,
                    () -> segmenter.probe(clip, new MediaFormats(), new ParseContext()));
        } finally {
            Thread.interrupted();
        }
        try (java.util.stream.Stream<Path> left = Files.list(dir)) {
            assertEquals(0, left.count(), "no partial cut is left behind");
        }
    }

    @Test
    public void testCorrelatorAndMime() {
        MediaSegmenter.Cell cell = new MediaSegmenter.Cell(0, 25_000, 55_000);
        assertEquals("t:25000-55000", MediaSegmenter.correlator(null, cell));
        assertEquals("/1:t:25000-55000", MediaSegmenter.correlator("/1", cell),
                "an embedded document's cells are its own");
        assertEquals("audio/ogg", MediaSegmenter.mimeType(Modality.AUDIO));
        assertEquals("video/mp4", MediaSegmenter.mimeType(Modality.VISUAL));
    }

    /** Cover art is a one-frame video stream; it is not a picture channel, wherever it sits. */
    @Test
    public void testProbeParse() throws Exception {
        MediaSegmenter.Probe p = FfmpegSegmenter.parse(
                "codec_type=audio\nDISPOSITION:attached_pic=0\n"
                + "codec_type=video\nDISPOSITION:attached_pic=1\nduration=5.5\n");
        assertTrue(p.hasAudio());
        assertFalse(p.hasVideo());
        assertEquals(5500, p.durationMs());
        p = FfmpegSegmenter.parse(
                "codec_type=video\nDISPOSITION:attached_pic=0\n"
                + "codec_type=audio\nDISPOSITION:attached_pic=0\n"
                + "codec_type=video\nDISPOSITION:attached_pic=1\nduration=70\n");
        assertTrue(p.hasVideo(), "the film is still a film with a poster attached");
        assertTrue(p.hasAudio());
        p = FfmpegSegmenter.parse("codec_type=video\nDISPOSITION:attached_pic=0\nduration=1\n");
        assertTrue(p.hasVideo());
        assertFalse(p.hasAudio());
        assertThrows(TikaException.class, () -> FfmpegSegmenter.parse("codec_type=audio\nduration=N/A\n"));
        assertThrows(TikaException.class, () -> FfmpegSegmenter.parse("codec_type=audio\n"));
    }

    @Test
    public void testCoverArtIsNotVideo() throws Exception {
        FfmpegSegmenter segmenter = new FfmpegSegmenter();
        assumeTrue(segmenter.available(), "ffmpeg not on the PATH");
        Path plain = tmp.resolve("plain.mp3");
        Path cover = tmp.resolve("cover.png");
        Path tagged = tmp.resolve("cover.mp3");
        assertEquals(0, ProcessUtils.execute(new ProcessBuilder("ffmpeg", "-loglevel", "error",
                "-y", "-f", "lavfi", "-i", "sine=frequency=440:duration=5", "-c:a", "libmp3lame",
                plain.toString()), 60_000, 10_000, 10_000).getExitValue());
        assertEquals(0, ProcessUtils.execute(new ProcessBuilder("ffmpeg", "-loglevel", "error",
                "-y", "-f", "lavfi", "-i", "testsrc=duration=1:size=64x64:rate=1", "-frames:v", "1",
                cover.toString()), 60_000, 10_000, 10_000).getExitValue());
        assertEquals(0, ProcessUtils.execute(new ProcessBuilder("ffmpeg", "-loglevel", "error",
                "-y", "-i", plain.toString(), "-i", cover.toString(), "-map", "0:a", "-map", "1:v",
                "-c:a", "copy", "-c:v", "mjpeg", "-disposition:v", "attached_pic",
                tagged.toString()), 60_000, 10_000, 10_000).getExitValue());
        MediaSegmenter.Probe probe = segmenter.probe(tagged, new MediaFormats(), new ParseContext());
        assertTrue(probe.hasAudio());
        assertFalse(probe.hasVideo());
        assertTrue(probe.durationMs() >= 5000);
    }

    @Test
    public void testScriptNamingAnotherFileIsNotOpened() throws Exception {
        FfmpegSegmenter segmenter = new FfmpegSegmenter();
        assumeTrue(segmenter.available(), "ffmpeg not on the PATH");
        Path other = tmp.resolve("other.wav");
        assertEquals(0, ProcessUtils.execute(new ProcessBuilder("ffmpeg", "-loglevel", "error",
                "-y", "-f", "lavfi", "-i", "sine=frequency=440:duration=5",
                other.toString()), 60_000, 10_000, 10_000).getExitValue());
        assertTrue(segmenter.probe(other, new MediaFormats(), new ParseContext()).hasAudio());
        // a concat script: ffmpeg picks that demuxer from the content, whatever the name
        Path script = tmp.resolve("clip.mp4");
        Files.write(script, "ffconcat version 1.0\nfile 'other.wav'\n".getBytes(UTF_8));
        TikaException e = assertThrows(TikaException.class,
                () -> segmenter.probe(script, new MediaFormats(), new ParseContext()));
        assertEquals("ffmpeg format 'concat' is not in media-formats.allowedFormats", e.getMessage());
        Path dir = Files.createDirectory(tmp.resolve("cuts"));
        assertThrows(TikaException.class, () -> segmenter.cut(script,
                new MediaSegmenter.Cell(0, 0, 3000), Modality.AUDIO, dir, new MediaFormats(),
                1, new ParseContext()));
    }

    @Test
    public void testAllowedFormatsReplacesTheDefault() throws Exception {
        FfmpegSegmenter segmenter = new FfmpegSegmenter();
        assumeTrue(segmenter.available(), "ffmpeg not on the PATH");
        Path wav = tmp.resolve("a.wav");
        assertEquals(0, ProcessUtils.execute(new ProcessBuilder("ffmpeg", "-loglevel", "error",
                "-y", "-f", "lavfi", "-i", "sine=frequency=440:duration=5",
                wav.toString()), 60_000, 10_000, 10_000).getExitValue());
        MediaFormats formats = new MediaFormats();
        formats.setAllowedFormats(List.of("mp3"));
        TikaException e = assertThrows(TikaException.class,
                () -> segmenter.probe(wav, formats, new ParseContext()));
        assertEquals("ffmpeg format 'wav' is not in media-formats.allowedFormats",
                e.getMessage());
    }

    @Test
    public void testAllowedFormatsAreNames() {
        MediaFormats formats = new MediaFormats();
        formats.setAllowedFormats(List.of("wav,mp3"));
        assertThrows(TikaConfigException.class, formats::initialize);
        formats.setAllowedFormats(List.of());
        assertThrows(TikaConfigException.class, formats::initialize);
    }
}
