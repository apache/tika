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
package org.apache.tika.mime;

import static java.nio.charset.StandardCharsets.ISO_8859_1;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;

import org.junit.jupiter.api.Test;

import org.apache.tika.io.TikaInputStream;
import org.apache.tika.metadata.Metadata;
import org.apache.tika.metadata.TikaCoreProperties;
import org.apache.tika.parser.ParseContext;

/**
 * Formats found as application/octet-stream in Common Crawl; headers are synthesized
 * from the shapes seen there.
 */
public class NicheFormatDetectionTest {

    private static final MimeTypes MIME_TYPES = MimeTypes.getDefaultMimeTypes();

    @Test
    public void testFec() throws Exception {
        MediaType fec = MediaType.application("x-fec");
        assertDetected(fec, "HDR\u001cFEC\u001c8.3\u001cCMDI CRIMSON FILER\u001c5.0\u001c\u001c\n");
        assertTrue(MIME_TYPES.getMediaTypeRegistry().isSpecializationOf(fec, MediaType.TEXT_PLAIN));
    }

    @Test
    public void testGarminGdb() throws Exception {
        assertDetected(MediaType.application("x-garmin-gdb"),
                "MsRcf\u0000\u0002\u0000\u0000\u0000Dm\u0000");
    }

    @Test
    public void testGettextCatalog() throws Exception {
        MediaType mo = MediaType.application("x-gettext-translation");
        assertDetected(mo, "Þ\u0012\u0004\u0095\u0000\u0000\u0000\u0000\u008e\u0005\u0000\u0000");
        assertDetected(mo, "\u0095\u0004\u0012Þ\u0000\u0000\u0000\u0000\u0000\u0000\u0005\u008e");
        // minor revision 1: msgfmt output with system-dependent strings
        assertDetected(mo, "Þ\u0012\u0004\u0095\u0001\u0000\u0000\u0000");
        assertDetected(mo, "\u0095\u0004\u0012Þ\u0000\u0000\u0000\u0001");
        // unknown revision
        assertDetected(MediaType.OCTET_STREAM, "Þ\u0012\u0004\u0095\u0000\u0007\u0000\u0000");
    }

    @Test
    public void testMpqAndWarcraft() throws Exception {
        MediaType mpq = MediaType.application("x-mpq");
        assertDetected(mpq, "MPQ\u001a \u0000\u0000\u0000");
        assertDetected(mpq, "MPQ\u001b\u0000\u0002\u0000\u0000");
        assertDetected(MediaType.OCTET_STREAM, "MPQ\u001a\u0099\u0000\u0000\u0000");
        assertDetected(MediaType.application("x-warcraft3-map"), "HM3W\u0000\u0000\u0000\u0000Map");
        assertDetected(MediaType.application("x-warcraft3-replay"),
                "Warcraft III recorded game\u001a\u0000");
    }

    @Test
    public void testBinaryDiffs() throws Exception {
        MediaType vcdiff = MediaType.application("x-vcdiff");
        assertDetected(vcdiff, "ÖÃÄ\u0000\u0005");
        assertDetected(vcdiff, "ÖÃÄ\u0000\u0000");
        // open-vcdiff SDCH interleaved format
        assertDetected(vcdiff, "ÖÃÄS\u0000");
        // undefined Hdr_Indicator bits
        assertDetected(MediaType.OCTET_STREAM, "ÖÃÄ\u0000\u0010");
        assertDetected(MediaType.application("x-xdelta"), "%XDZ004%\u0000\u0000");
    }

    @Test
    public void testSid() throws Exception {
        MediaType sid = MediaType.audio("prs.sid");
        assertDetected(sid, "RSID\u0000\u0002\u0000|");
        assertDetected(sid, "PSID\u0000\u0001\u0000v");
        assertDetected(MediaType.OCTET_STREAM, "PSID\u0000\t\u0000v");
    }

    @Test
    public void testPaintShopPro() throws Exception {
        assertDetected(MediaType.image("x-paintshoppro"),
                "Paint Shop Pro Image File\n\u001a\u0000\u0000\u0000\u0000\u0000");
    }

    @Test
    public void testElastoManiaLevel() throws Exception {
        MediaType lev = MediaType.application("x-elasto-mania-level");
        assertDetected(lev, "POT14\u0000\u0000");
        assertDetected(lev, "POT06\u0000\u0000");
    }

    @Test
    public void testBinaryPgpKeys() throws Exception {
        MediaType keys = MediaType.application("pgp-keys");
        // public key, 2-byte length, RSA
        assertDetected(keys, "\u0099\u0001\r\u0004ABCD\u0001");
        // secret key, 1-byte length, EdDSA
        assertDetected(keys, "\u0094X\u0004ABCD\u0016");
        assertDetected(MediaType.OCTET_STREAM, "\u0099\u0001\r\u0004ABCD\u0007");
        // new-format v6 Ed25519 public and secret keys, as in RFC 9580 A.3 and A.4
        assertDetected(keys, "Æ*\u0006c\u0087\u007fã\u001b\u0000\u0000\u0000 ");
        assertDetected(keys, "ÅK\u0006c\u0087\u007fã\u001b\u0000\u0000\u0000 ");
        // new-format v4 RSA public key, 2-byte length
        assertDetected(keys, "ÆÁ\r\u0004ABCD\u0001");
        assertDetected(MediaType.OCTET_STREAM, "Æ*\u0006c\u0087\u007fã\u0007");
    }

    @Test
    public void testRetroArchivesAndGames() throws Exception {
        assertDetected(MediaType.application("x-stuffit"), "SIT!\u0000\u0003\u0000$abrLau");
        assertDetected(MediaType.application("vnd.symbian.install"), "z\u001a \u0010\u0000\u0000\u0000\u0000");
        assertDetected(MediaType.application("x-ms-reader"), "ITOLITLS\u0001\u0000\u0000\u0000");
        assertDetected(MediaType.application("x-lrzip"), "LRZI\u0000\u0006");
        assertDetected(MediaType.application("x-glulx"), "Glul\u0000\u0003\u0001\u0000");
        assertDetected(MediaType.video("x-flc"), "abcd\u0012¯\u0016\u0000ABCD\b\u0000");
        assertDetected(MediaType.video("x-fli"), "abcd\u0011¯\u0016\u0000ABCD\b\u0000");
    }

    @Test
    public void testAudioModulesAndApe() throws Exception {
        assertDetected(MediaType.audio("x-ape"), "MAC \u0096\u000f4\u0000");
        assertDetected(MediaType.audio("x-s3m"), "unknown" + "\u0000".repeat(21) + "\u001a\u0010"
                + "\u0000".repeat(14) + "SCRM");
    }

    @Test
    public void testMusicAndAudioFormats() throws Exception {
        assertDetected(MediaType.application("x-nwc"), "[NWZ]\u0000xÚ");
        assertDetected(MediaType.application("x-nwc"), "[NoteWorthy ArtWare]\u0000");
        assertDetected(MediaType.application("x-finale"), "ENIGMA BINARY FILE\u0000");
        assertDetected(MediaType.audio("x-rex2"), "CAT \u0000\t\u0000\u0000REX2HEAD");
        assertDetected(MediaType.audio("x-mfi"), "melo\u0000\u0000\u0011#\u0000]\u0001\u0001\u0004vers");
        assertDetected(MediaType.OCTET_STREAM, "melody\u0000\u0000\u0000\u0000\u0000\u0000\u0000\u0000\u0000");
    }

    @Test
    public void testGameAndConsoleFormats() throws Exception {
        assertDetected(MediaType.application("x-gbx"), "GBX\u0006\u0000BUCR");
        assertDetected(MediaType.application("x-gbx"), "GBX\u0003\u0000BUC");
        assertDetected(MediaType.OCTET_STREAM, "GBX\t\u0000BUCR");
        assertDetected(MediaType.application("x-ps3-package"), "\u007fPKG\u0080\u0000\u0000\u0001");
        assertDetected(MediaType.application("x-ps3-package"), "\u007fPKG\u0000\u0000\u0000\u0001");
        assertDetected(MediaType.application("x-ps3-theme"), "P3TF\u0000\u0000\u0001\u0010");
        assertDetected(MediaType.application("x-trainz-cdp"), "ACS$\u0001\u0000\u0000\u0000\u0000\u0000\u0000\u0000");
        assertDetected(MediaType.application("x-spectrum-rzx"), "RZX!\u0000\f");
        assertDetected(MediaType.image("x-quake-sprite"), "IDSP\u0002\u0000\u0000\u0000");
    }

    @Test
    public void testArchivesAndPackages() throws Exception {
        assertDetected(MediaType.application("x-nufx"), "NõFélå§³");
        assertDetected(MediaType.application("x-lzx"), "LZX\u0000\f\u0000\n\u0004");
        assertDetected(MediaType.application("x-mikrotik-npk"), "\u001eñÐº");
        assertDetected(MediaType.application("x-clamav-diff"), "ClamAV-Diff:119:526:");
        assertDetected(MediaType.application("x-clamav-database"), "ClamAV-VDB:01 Jan 2020");
    }

    @Test
    public void testCasioFxInterface() throws Exception {
        StringBuilder fxi = new StringBuilder("20");
        for (char c : "\u001fFX-INTERFACE - YELLOW COMPUTING".toCharArray()) {
            fxi.append((char) (c ^ 0xe7));
        }
        assertDetected(MediaType.application("x-casio-fxi"), fxi.toString());
    }

    @Test
    public void testModelAndCadFormats() throws Exception {
        assertDetected(MediaType.parse("model/gltf-binary"), "glTF\u0002\u0000\u0000\u0000ð@\u001c\u0000");
        assertDetected(MediaType.application("x-blender"), "BLENDER-v300REND");
        assertDetected(MediaType.application("x-blender"), "BLENDER_v244REND");
        // 5.0 header layout
        assertDetected(MediaType.application("x-blender"), "BLENDER17-01v0500REND");
        assertDetected(MediaType.application("x-fbx"), "Kaydara FBX Binary  \u0000\u001a\u0000");
        assertDetected(MediaType.application("x-jw-cad"), "JwwData.¼\u0002\u0000\u0000");
        assertDetected(MediaType.application("x-fastcad"), "FCW (FastCAD for Windows) 6.20.0\r\n\u001a");
        assertDetected(MediaType.application("x-source-bsp"), "VBSP\u0014\u0000\u0000\u0000");
        assertDetected(MediaType.OCTET_STREAM, "VBSP\u0002\u0000\u0000\u0000");
    }

    @Test
    public void testGameAudioAndDataFormats() throws Exception {
        assertDetected(MediaType.application("x-unreal-uz"),
                "Ò\u0004\u0000\u0000\u0011FCommandoReg.utx\u0000¡É");
        assertDetected(MediaType.audio("x-soundfont"), "RIFF\u0000\u0010\u0000\u0000sfbkLIST");
        assertDetected(MediaType.application("x-zsync"), "zsync: 0.6.2\nFilename: x.tcz\n");
        assertDetected(MediaType.application("x-wfdb-annotation"),
                "\u0000X\u0017ü## time resolution: 250\u0000\u0000");
    }

    @Test
    public void testPrinterJobs() throws Exception {
        MediaType pcl = MediaType.application("vnd.hp-pcl");
        MediaType pclxl = MediaType.application("vnd.hp-pclxl");
        assertDetected(pclxl, "\u001b%-12345X@PJL COMMENT x\r\n@PJL ENTER LANGUAGE = PCLXL\r\n");
        assertDetected(pclxl, ") HP-PCL XL;3;0;Comment");
        assertDetected(pcl, "\u001b%-12345X@PJL JOB\r\n@PJL ENTER LANGUAGE=PCL\r\n\u001bE");
        assertDetected(pcl, "\u001b%-12345X@PJL ENTER LANGUAGE=PCL\u001bE\u001b&l0O");
        // driver headers can put the command past 1K
        String longJob = "\u001b%-12345X" + "@PJL COMMENT padding\r\n".repeat(80) + "@PJL ENTER LANGUAGE=PCLXL\r\n";
        try (TikaInputStream tis = TikaInputStream.get(longJob.getBytes(ISO_8859_1))) {
            assertEquals(pclxl, MIME_TYPES.detect(tis, new Metadata(), new ParseContext()));
        }
        assertDetected(pcl, "\u001b%-12345X\u001bE\u001b&u600D");
        assertDetected(pcl, "\u001bE\u001b&l0O\u001b&l0H");
        assertDetected(MediaType.application("postscript"),
                "\u001b%-12345X@PJL\r\n@PJL ENTER LANGUAGE = POSTSCRIPT\r\n%!PS");
    }

    @Test
    public void testAfpDumpsAndMetafiles() throws Exception {
        assertDetected(MediaType.application("vnd.ibm.modcap"), "Z\u0000\u0010Ó¨Æ\u0000\u0000");
        assertDetected(MediaType.application("x-dmp"), "MDMP\u0093§\u0000\u0000");
        assertDetected(MediaType.application("x-windows-kernel-dump"), "PAGEDU64DU64");
        assertDetected(MediaType.image("x-svm"), "VCLMTF\u0001\u0000");
        assertDetected(MediaType.parse("application/vnd.lotus-1-2-3;version=97+9.x"),
                "\u0000\u0000\u001a\u0000\u0005\u0010\u0004\u0000");
    }

    @Test
    public void testIdentifiedCrawlClusters() throws Exception {
        assertDetected(MediaType.application("x-promethean-flipchart"),
                " Bamboo \u0007\u0000\u0006\u0000\u0000\u00001\u0000.\u00000\u0000");
        StringBuilder casio = new StringBuilder();
        for (char c : "USBPower1\u0000\u0010\u0000\u0010\u0000".toCharArray()) {
            casio.append((char) (~c & 0xff));
        }
        assertDetected(MediaType.application("x-casio-g1m"), casio.toString());
        assertDetected(MediaType.application("x-haihaisoft-drm"),
                "XDRM\u0000\u0000\u0000\n\u0000\u0003HEAD\u0000\u0000\u0000Ñ\u0000\u0003<XDRMHEADER>");
        assertDetected(MediaType.application("x-navitel-map"),
                "PMGC\u0005\u0000Ò\u000f\u0004\u0000\f\u0000\u0000\u0000\u0000\u0000"
                        + "\u0084Sÿ\u0018\u0084\u0000\u0000\u0000\u0084\u0000\u0000\u0000");
    }

    @Test
    public void testDeveloperArtifacts() throws Exception {
        assertDetected(MediaType.application("x-gcov-data"), "adcg*504qc\u0000\u0000");
        assertDetected(MediaType.application("x-gcov-notes"), "oncg*204\u0000\u0000");
        assertDetected(MediaType.application("x-python-bytecode"), "\u0003ó\r\nSc\u0000\u0000");
        assertDetected(MediaType.application("x-python-bytecode"), "U\r\r\n\u0000\u0000\u0000\u0000");
        // CPython magic numbers: 3.0 is 3131, 3.14 is 3627, 3.15 starts at 3650
        // 3.0: mtime, then the code object; 3.6: mtime and source size, then a FLAG_REF code object
        assertDetected(MediaType.application("x-python-bytecode"), ";\f\r\nABCDc\u0000\u0000");
        assertDetected(MediaType.application("x-python-bytecode"), "3\r\r\nABCD\u0010\u0000\u0000\u0000ã");
        // text with a one-character first line and CR CR LF endings
        assertDetected(MediaType.OCTET_STREAM, " \r\r\n      \r\r\n");
        assertDetected(MediaType.application("x-python-bytecode"), "+\u000e\r\n\u0000\u0000\u0000\u0000");
        assertDetected(MediaType.application("x-python-bytecode"), "B\u000e\r\n\u0000\u0000\u0000\u0000");
        assertDetected(MediaType.application("x-python-pickle"), "\u0080\u0002}q\u0000(U\tcollector");
        assertDetected(MediaType.application("x-python-pickle"), "\u0080\u0004\u0095\u0010\u0000\u0000\u0000");
        assertDetected(MediaType.application("x-lucene-index"), "?×l\u0017\u0013Lucene62SegmentInfo");
        assertDetected(MediaType.application("x-git-pack"), "PACK\u0000\u0000\u0000\u0002\u0000\u0000\u0000\u0003");
        assertDetected(MediaType.application("x-libreoffice-pack"),
                "PACK\u0000\u0000\u0000\u0001\u0000\u0000\u0002!\u000e\u009dEb\u0000\u0000\u0001\u0017xÚ");
        // two entries: the zlib stream after the 24-byte entry table tells it from a git pack
        assertDetected(MediaType.application("x-libreoffice-pack"),
                "PACK\u0000\u0000\u0000\u0002\u0000\u0000(\u0092\u008aSø¸\u0000\u0000\u0005\u0003"
                        + "\u0000\u0000\b{\u0088\u009eaÈ\u0000\u0000\u0001ÑxÚÅ\u009a");
        assertDetected(MediaType.application("x-git-pack"),
                "PACK\u0000\u0000\u0000\u0002\u0000\u0000\u0000:\u009b\u000fx\u009c\u009dËKj");
        assertDetected(MediaType.OCTET_STREAM, "PACK\u0000\u0000\u0000\u0000\u0000\u0000\u0002!");
    }

    @Test
    public void testOfficeProfileCaches() throws Exception {
        MediaType cache = MediaType.application("x-openoffice-registry-cache");
        assertDetected(cache, "'\u0011\u0000\u0003\u0080\u0000\u0000\u0012320m12(Build:9483)\u0000\u0000\u0000\u0001");
        assertDetected(cache, "'\u0011\u0000\u0003\u0080\u0000\u0000\u0011300m15(Build:9379)\u0000\u0000\u0000\u0001");
        assertDetected(MediaType.OCTET_STREAM, "'\u0011\u0000\u0003\u0080\u0000\u0000\u0012320m12 Build 9483");
    }

    @Test
    public void testRpmHeader() throws Exception {
        assertDetected(MediaType.application("x-rpm-header"),
                "\u008e­è\u0001\u0000\u0000\u0000\u0000\u0000\u0000\u00009\u0000\u0000T\u0080");
        assertDetected(MediaType.OCTET_STREAM, "\u008e­è\u0001\u0001\u0000\u0000\u0000\u0000\u0000\u00009");
        assertDetected(MediaType.application("x-rpm"), "í«îÛ\u0003\u0000\u0000\u0000");
    }

    @Test
    public void testPdfJsBinaryCMap() throws Exception {
        MediaType bcmap = MediaType.application("x-pdfjs-bcmap");
        String comment = "àRCopyright 1990-2009 Adobe Systems Incorporated.\nAll rights";
        // flags byte: bit 0 vertical, bits 1-2 the CMap type
        assertDetected(bcmap, "\u0002" + comment);
        assertDetected(bcmap, "\u0003" + comment);
        assertDetected(bcmap, "\u0004" + comment);
    }

    @Test
    public void testHobbyFormats() throws Exception {
        MediaType puz = MediaType.application("x-crossword");
        assertDetected(puz, "\u000e\u0000ACROSS&DOWN\u0000\u0002ºKÙá\u0083û\\æE1.2\u0000\u0000");
        assertDetected(puz, "=EACROSS&DOWN\u0000\u0002ªKÂ3\u0083ë\u0001ÇQ1.3\u0000\u0000");
        assertDetected(MediaType.OCTET_STREAM, "ACROSS&DOWN\u0000\u0002ºKÙá");
        MediaType tape = MediaType.application("x-commodore-tape");
        assertDetected(tape, "C64 tape image file" + "\u0000".repeat(13) + "\u0001\u0001\u001e\u0000\u0001\u0000");
        assertDetected(tape, "C64S tape file\r\nDemo tape\u001a......\u0000\u0001\u001e\u0000\u0001\u0000");
        assertDetected(tape, "C64-TAPE-RAW\u0001\u0000\u0000\u0000");
        assertDetected(MediaType.OCTET_STREAM, "C64 tape image file" + "\u0000".repeat(13) + "\t\t");
    }

    @Test
    public void testSystemDataFormats() throws Exception {
        assertDetected(MediaType.application("tzif"), "TZif2\u0000\u0000\u0000\u0000\u0000");
        assertDetected(MediaType.application("x-mozlz4"), "mozLz40\u0000]\u0000\u0000\u0000{\"type\"");
        assertDetected(MediaType.image("jxr"), "II¼\u0001 \u0000\u0000\u0000");
        assertDetected(MediaType.application("x-intel-aml"),
                "SSDTÈ\u0000\u0000\u0000\u0001\u008eBOCHS BXPCSSDT");
    }

    @Test
    public void testScienceFormats() throws Exception {
        assertDetected(MediaType.application("x-nexrad-level3"),
                "SDUS63 KSGF 280002\r\r\nDODSGF\r\r\n\u0000®L­");
        assertDetected(MediaType.OCTET_STREAM, "SDUS63 KSGF 280002\r\nDODSGF\r\n");
        assertDetected(MediaType.application("x-bigbed"), "ëò\u0089\u0087\u0004\u0000\b\u0000");
        assertDetected(MediaType.application("x-bigwig"), "&ü\u008f\u0088\u0004\u0000\n\u0000");
        assertDetected(MediaType.OCTET_STREAM, "&ü\u008f\u0088\t\u0000\n\u0000");
        assertDetected(MediaType.application("x-ucsc-2bit"), "C'A\u001a\u0000\u0000\u0000\u0000î");
        assertDetected(MediaType.application("x-ucsc-2bit"), "C'A\u001a\u0001\u0000\u0000\u0000s");
        assertDetected(MediaType.application("x-bam"), "BAM\u0001j\u0006\u0000\u0000@HD\tVN:1.0");
        assertDetected(MediaType.application("x-bam-index"), "BAI\u0001\u0016\u0000\u0000\u0000");
        assertDetected(MediaType.application("x-osm-pbf"), "\u0000\u0000\u0000\u000e\n\tOSMHeader\u0018");
        assertDetected(MediaType.application("x-ligo-frame"), "IGWD\u0000\b\u0001\u0002");
    }

    @Test
    public void testDiskAndFirmwareImages() throws Exception {
        assertDetected(MediaType.application("x-qemu-disk"), "QFIû\u0000\u0000\u0000\u0003");
        assertDetected(MediaType.OCTET_STREAM, "QFIû\u0000\u0000\u0000\u0007");
        assertDetected(MediaType.application("x-imagedisk"), "IMD 1.18: 12/07/2013  8:49:58\r\n\u001a");
        assertDetected(MediaType.application("x-mame-chd"), "MComprHD\u0000\u0000\u0000|\u0000\u0000\u0000\u0005");
        assertDetected(MediaType.application("x-device-tree-blob"),
                "Ð\rþí\u0000µCè\u0000\u0000\u00008\u0000µ?ü\u0000\u0000\u0000(\u0000\u0000\u0000\u0011");
        assertDetected(MediaType.OCTET_STREAM,
                "Ð\rþí\u0000µCè\u0000\u0000\u00008\u0000µ?ü\u0000\u0000\u0000(\u0000\u0000\u0000\u0002");
        StringBuilder uimage = new StringBuilder("'\u0005\u0019V");
        uimage.append("\u0000".repeat(24)).append("\u0005\u0002\u0002\u0003DD-WRT");
        assertDetected(MediaType.application("x-uboot-image"), uimage.toString());
        assertDetected(MediaType.application("x-ubi-image"), "UBI#\u0001\u0000\u0000\u0000");
        assertDetected(MediaType.application("x-amiga-executable"),
                "\u0000\u0000\u0003ó\u0000\u0000\u0000\u0000\u0000\u0000\u0000\u0002\u0000\u0000\u0000\u0000");
    }

    @Test
    public void testLvm2PhysicalVolume() throws Exception {
        // shape of a real PV head: label in sector 1, then the plain-text metadata area, NUL-padded
        byte[] pv = new byte[65536];
        put(pv, 512, "LABELONE\u0001\u0000\u0000\u0000\u0000\u0000\u0000\u0000\u00124Vx"
                + " \u0000\u0000\u0000LVM2 001GrGmYSpRtWuJ2jjvcotig2BBbGti9eb1");
        put(pv, 4096, "\u0000\u0000\u0000\u0000 LVM2 x[5A%r0N*>\u0001\u0000\u0000\u0000");
        StringBuilder md = new StringBuilder();
        for (int i = 0; md.length() < 30000; i++) {
            md.append("vg_9df50eae51435de103afa36d79a62268 {\nid = \"8pzwQF-whnT-830d-n45h-mKB0-hepD-xi309V\"\n"
                    + "seqno = ").append(i).append("\nformat = \"lvm2\"\n"
                    + "status = [\"RESIZEABLE\", \"READ\", \"WRITE\"]\nflags = []\nextent_size = 8192\n"
                    + "max_lv = 0\nmax_pv = 0\n}\n").append("\u0000".repeat(200));
        }
        put(pv, 4608, md.toString());
        assertEquals(MediaType.application("x-lvm2"), detect(pv));
        // without the label the text/binary classifier reads this prefix as text
        put(pv, 512, "\u0000".repeat(8));
        assertEquals(MediaType.TEXT_PLAIN, detect(pv));
    }

    @Test
    public void testSqlServerCompact() throws Exception {
        // header of a Windows HLK package part (SQL CE 4.0)
        String head = "°Ôòs\u0000\u0000\u0000\u0000\n\u0000\u0000\u0000\u0000\u0000\u0000\u0000"
                + "\u0000\t=\u0000\u0001\u0000\u0000\u0000\u000e\u0000\u0000\u0000";
        assertDetected(MediaType.application("x-sqlserver-compact"), head);
        assertDetected(MediaType.OCTET_STREAM, head.substring(0, 4) + "\u0001" + head.substring(5));
    }

    private static void put(byte[] dest, int offset, String latin1) {
        byte[] b = latin1.getBytes(ISO_8859_1);
        System.arraycopy(b, 0, dest, offset, b.length);
    }

    private static MediaType detect(byte[] bytes) throws IOException {
        try (TikaInputStream tis = TikaInputStream.get(bytes)) {
            return MIME_TYPES.detect(tis, new Metadata(), new ParseContext());
        }
    }

    @Test
    public void testMediaFormats() throws Exception {
        assertDetected(MediaType.image("vnd.ms-dds"), "DDS |\u0000\u0000\u0000\u0007\u0010\n\u0000");
        assertDetected(MediaType.audio("x-ym"), "YM6!LeOnArD!\u0000\u0000\u001b§");
        assertDetected(MediaType.audio("x-ym"), "YM3!\u0000\u0000\u0001@");
        assertDetected(MediaType.application("x-vst-preset"), "CcnK\u0000\u0000\u0000dFxCk\u0000\u0000\u0000\u0001");
        assertDetected(MediaType.OCTET_STREAM, "CcnK\u0000\u0000\u0000dABCD");
        assertDetected(MediaType.application("x-jw-cad"), "jw_cad(c)data....");
    }

    @Test
    public void testEstablishedNamesAreAliases() throws Exception {
        String[][] pairs = {
                {"application/x-palmdoc", "application/x-aportisdoc"},
                {"application/x-acpi-table", "application/x-intel-aml"},
                {"audio/x-sfbk", "audio/x-soundfont"},
                {"application/x-ms-dmp", "application/x-windows-kernel-dump"},
                {"application/x-lz4+json", "application/x-mozlz4"},
                {"application/x-git", "application/x-git-pack"},
                {"application/x-clamav", "application/x-clamav-database"},
                {"image/x-dds", "image/vnd.ms-dds"}};
        for (String[] pair : pairs) {
            assertEquals(MediaType.parse(pair[1]), MIME_TYPES.forName(pair[0]).getType(), pair[0]);
        }
    }

    @Test
    public void testCompiledFormatsThatLookLikeText() throws Exception {
        MediaType elc = MediaType.application("x-elc");
        assertDetected(elc, ";ELC\u0013\u0000\u0000\u0000\n;;; Compiled by");
        assertDetected(elc, ";ELC\u0017\u0000\u0000\u0000\n;;; Compiled", "pymacs.elc");
        assertDetected(MediaType.application("x-lua-bytecode"),
                "\u001bLuaQ\u0000\u0001\u0004\u0004\u0004\b\u0000\u001a\u0000\u0000\u0000@light",
                "gui.lua");
        // the leading '<' used to read as HTML
        assertDetected(MediaType.application("x-qt-translation"),
                "<\u00b8d\u0018\u00ca\u00ef\u009c\u0095\u00cd!\u001c\u00bf`\u00a1\u00bd\u00dd"
                        + "B\u0000\u0000\u0000\u00a0\u0000\u0000\u00001", "REDHAT-582476-0.tgz-167.html");
        assertDetected(MediaType.application("x-selinux-policy-package"),
                "\u008f\u00ff|\u00f9\u0001\u0000\u0000\u0000\u0001\u0000\u0000\u0000\u0010"
                        + "\u0000\u0000\u0000\u008d\u00ff|\u00f9\u000f", "mypol-1.pp");
        assertDetected(MediaType.application("x-pcp-archive"),
                "\u0000\u0000\u0000\u0084P\u0005&\u0002\u0000\u0000\u0001\u0083VT\u0082\u00b6"
                        + "\u0000\u0000\u00fc%\u00ff\u00ff\u00ff\u00ff", "pVZ3Sj.localhost.meta");
    }

    @Test
    public void testFrameMakerBinaryIsNotMif() throws Exception {
        MediaType frame = MediaType.application("vnd.framemaker");
        assertDetected(frame, "<MakerFile 5.5Q>\r\n\u001a\u0000\u0000\b\t\n", "TIKA-1898-0.mif");
        assertDetected(frame, "<MakerFile 7.0H>\r\n\u001a\u0000\u0000\b\t\n");
        assertDetected(MediaType.application("vnd.mif"), "<MIFFile 5.50> # Generated by FrameMaker");
    }

    @Test
    public void testSharedExtensionsAreNotClaimed() throws Exception {
        // .atr Atari disks, .bsp Quake/GoldSrc maps, .lev other games, .flipchart Wacom
        String[][] cases = {
                {"x.atr", "application/x-wfdb-annotation"},
                {"x.bsp", "application/x-source-bsp"},
                {"x.lev", "application/x-elasto-mania-level"},
                {"x.flipchart", "application/x-promethean-flipchart"}};
        for (String[] c : cases) {
            assertNotEquals(MediaType.parse(c[1]), MIME_TYPES.getMimeType(c[0]).getType(), c[0]);
        }
    }

    private static void assertDetected(MediaType expected, String latin1) throws IOException {
        assertDetected(expected, latin1, null);
    }

    private static void assertDetected(MediaType expected, String latin1, String name)
            throws IOException {
        byte[] bytes = new byte[64];
        byte[] header = latin1.getBytes(ISO_8859_1);
        System.arraycopy(header, 0, bytes, 0, header.length);
        Metadata metadata = new Metadata();
        if (name != null) {
            metadata.set(TikaCoreProperties.RESOURCE_NAME_KEY, name);
        }
        try (TikaInputStream tis = TikaInputStream.get(bytes)) {
            assertEquals(expected, MIME_TYPES.detect(tis, metadata, new ParseContext()));
        }
    }
}
