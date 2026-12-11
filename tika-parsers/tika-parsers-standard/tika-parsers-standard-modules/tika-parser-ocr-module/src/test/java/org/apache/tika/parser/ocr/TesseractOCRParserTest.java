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
package org.apache.tika.parser.ocr;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.fail;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.InvalidPathException;
import java.nio.file.Path;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import org.apache.tika.TikaTest;
import org.apache.tika.config.TikaConfig;
import org.apache.tika.config.TikaTaskTimeout;
import org.apache.tika.exception.TikaConfigException;
import org.apache.tika.exception.TikaException;
import org.apache.tika.io.TikaInputStream;
import org.apache.tika.metadata.Metadata;
import org.apache.tika.metadata.TikaCoreProperties;
import org.apache.tika.mime.MediaType;
import org.apache.tika.parser.AutoDetectParser;
import org.apache.tika.parser.ParseContext;
import org.apache.tika.parser.Parser;
import org.apache.tika.parser.image.BPGParser;
import org.apache.tika.parser.image.HeifParser;
import org.apache.tika.parser.image.ICNSParser;
import org.apache.tika.parser.image.ImageParser;
import org.apache.tika.parser.image.JpegParser;
import org.apache.tika.parser.image.PSDParser;
import org.apache.tika.parser.image.TiffParser;
import org.apache.tika.parser.image.WebPParser;
import org.apache.tika.sax.BodyContentHandler;

public class TesseractOCRParserTest extends TikaTest {

    public static boolean canRun() throws TikaConfigException {
        TesseractOCRParser p = new TesseractOCRParser();
        p.initialize(Collections.EMPTY_MAP);
        return p.hasTesseract();
    }


    @Test
    public void testNonImageIsRefused() throws Exception {
        assumeTrue(canRun(), "can run OCR");
        byte[] notAnImage = "this is not an image".getBytes(StandardCharsets.UTF_8);
        try (TikaInputStream tis = TikaInputStream.get(notAnImage)) {
            TikaException e = assertThrows(TikaException.class,
                    () -> new TesseractOCRParser().parse(tis, new BodyContentHandler(),
                            new Metadata(), new ParseContext()));
            assertEquals("TesseractOCRParser input is not an image tesseract accepts",
                    e.getMessage());
        }
    }

    @Test
    public void testUnreadableImageIsRefused() throws Exception {
        assumeTrue(canRun(), "can run OCR");
        TesseractOCRParser p = new TesseractOCRParser();
        p.initialize(Collections.emptyMap());
        try (TikaInputStream tis = TikaInputStream.get(pngSignatureOnly())) {
            TikaException e = assertThrows(TikaException.class,
                    () -> p.parse(tis, new BodyContentHandler(), new Metadata(), new ParseContext()));
            // tesseract's words for a name from a list: the file was not its argument
            assertContains("cannot be read", e.getMessage());
        }
    }

    private static byte[] pngSignatureOnly() {
        byte[] png = new byte[64];
        System.arraycopy(new byte[]{(byte) 0x89, 'P', 'N', 'G', '\r', '\n', 0x1a, '\n'}, 0, png, 0, 8);
        return png;
    }

    @Test
    public void testUnreadableTiffWithPageNumberIsRefused() throws Exception {
        assumeTrue(canRun(), "can run OCR");
        byte[] tiff = new byte[64];
        System.arraycopy(new byte[]{'I', 'I', 42, 0, 8, 0, 0, 0}, 0, tiff, 0, 8);
        TesseractOCRConfig config = new TesseractOCRConfig();
        config.addOtherTesseractConfig("tessedit_page_number", "1");
        ParseContext context = new ParseContext();
        context.set(TesseractOCRConfig.class, config);
        TesseractOCRParser p = new TesseractOCRParser();
        p.initialize(Collections.emptyMap());
        try (TikaInputStream tis = TikaInputStream.get(tiff)) {
            // tesseract exits 0 with no output here
            TikaException e = assertThrows(TikaException.class,
                    () -> p.parse(tis, new BodyContentHandler(), new Metadata(), context));
            assertContains("could not read the image", e.getMessage());
        }
    }

    @Test
    public void testOutputTypeIsLastArgument() throws Exception {
        TesseractOCRConfig config = new TesseractOCRConfig();
        config.addOtherTesseractConfig("tessedit_page_number", "1");
        for (boolean nameOnStdin : new boolean[]{true, false}) {
            List<String> cmd = new TesseractOCRParser().command("input", nameOnStdin,
                    new File("out"), config);
            assertEquals("txt", cmd.get(cmd.size() - 1));
            assertEquals(nameOnStdin, cmd.contains("stream_filelist=1"));
            if (nameOnStdin) {
                assertTrue(cmd.indexOf("tessedit_page_number=-1") >
                        cmd.indexOf("tessedit_page_number=1"));
            }
        }
        config.setPageSegMode("0");
        List<String> cmd = new TesseractOCRParser().command("input", true, new File("out"), config);
        assertEquals("tessedit_page_number=-1", cmd.get(cmd.size() - 1));
    }

    @Test
    public void testInputNameOnStdinOff() throws Exception {
        assumeTrue(canRun(), "can run OCR");
        TesseractOCRParser p = new TesseractOCRParser();
        p.setInputNameOnStdin(false);
        p.initialize(Collections.emptyMap());
        BodyContentHandler handler = new BodyContentHandler();
        try (InputStream is = getResourceAsStream("/test-documents/testOCR_spacing.png")) {
            p.parse(is, handler, new Metadata(), new ParseContext());
        }
        assertContains("The quick", handler.toString());

        try (TikaInputStream tis = TikaInputStream.get(pngSignatureOnly())) {
            TikaException e = assertThrows(TikaException.class,
                    () -> p.parse(tis, new BodyContentHandler(), new Metadata(), new ParseContext()));
            assertNotContained("cannot be read", e.getMessage());
        }
    }

    @Test
    public void testFileNameOutsideAscii(@TempDir Path tmp) throws Exception {
        assumeTrue(canRun(), "can run OCR");
        Path image;
        try (InputStream is = getResourceAsStream("/test-documents/testOCR_spacing.png")) {
            image = tmp.resolve("\u00e9\u6587.png");
            Files.copy(is, image);
        } catch (InvalidPathException | IOException e) {
            assumeTrue(false, "file system does not allow the name");
            return;
        }
        TesseractOCRParser p = new TesseractOCRParser();
        p.initialize(Collections.emptyMap());
        BodyContentHandler handler = new BodyContentHandler();
        try (TikaInputStream tis = TikaInputStream.get(image)) {
            p.parse(tis, handler, new Metadata(), new ParseContext());
        }
        assertContains("The quick", handler.toString());
    }

    @Test
    public void testPageNumberIsIgnoredForSinglePageImage() throws Exception {
        assumeTrue(canRun(), "can run OCR");
        TesseractOCRConfig config = new TesseractOCRConfig();
        config.addOtherTesseractConfig("tessedit_page_number", "1");
        ParseContext context = new ParseContext();
        context.set(TesseractOCRConfig.class, config);
        assertContains("The quick",
                getXML("testOCR_spacing.png", getMetadata(MediaType.image("png")), context).xml);
    }

    @Test
    public void testInterwordSpacing() throws Exception {
        assumeTrue(canRun(), "can run OCR");

        //default
        String xml = getXML("testOCR_spacing.png", getMetadata(MediaType.image("png"))).xml;
        assertContains("The quick", xml);

        TesseractOCRConfig tesseractOCRConfigconfig = new TesseractOCRConfig();
        tesseractOCRConfigconfig.setPreserveInterwordSpacing(true);
        ParseContext parseContext = new ParseContext();
        parseContext.set(TesseractOCRConfig.class, tesseractOCRConfigconfig);

        //with preserve interwordspacing "on"
        //allow some flexibility in case Tesseract is computing spaces
        //somewhat differently in different versions/OS's, etc.
        xml = getXML("testOCR_spacing.png", getMetadata(MediaType.image("png")), parseContext).xml;
        Matcher m = Pattern.compile("The\\s{5,20}quick").matcher(xml);
        assertTrue(m.find());
    }


    private Metadata getMetadata(MediaType mediaType) {
        Metadata metadata = new Metadata();
        MediaType ocrMediaType =
                new MediaType(mediaType.getType(), "OCR-" + mediaType.getSubtype());
        metadata.set(TikaCoreProperties.CONTENT_TYPE_PARSER_OVERRIDE, ocrMediaType.toString());
        return metadata;
    }

    private MediaType deOCR(MediaType mediaType) {
        String subtype = mediaType.getSubtype();
        if (subtype.startsWith("ocr-")) {
            subtype = subtype.substring(4);
        }
        return new MediaType(mediaType.getType(), subtype);
    }

    @Test
    public void confirmMultiPageTiffHandling() throws Exception {
        assumeTrue(canRun(), "can run OCR");
        //tesseract should handle multipage tiffs by itself
        //let's confirm that
        String xml = getXML("testTIFF_multipage.tif", getMetadata(MediaType.image("tiff"))).xml;
        //TIKA-4043 -- on some OS/versions of tesseract Page?2 is extracted
        xml = xml.replaceAll("[^A-Za-z0-9]", " ");
        assertContains("Page 2", xml);
    }

    @Test
    public void confirmRuntimeSkipOCR() throws Exception {
        assumeTrue(canRun(), "can run OCR");
        TesseractOCRConfig config = new TesseractOCRConfig();
        config.setSkipOcr(true);
        ParseContext context = new ParseContext();
        context.set(TesseractOCRConfig.class, config);
        String xml =
                getXML("testTIFF_multipage.tif", getMetadata(MediaType.image("tiff")), context).xml;
        //TIKA-4043 -- on some OS/versions of tesseract Page?2 is extracted
        xml = xml.replaceAll("[^A-Za-z0-9]", " ");
        assertNotContained("Page 2", xml);
    }

    @Test
    public void testPositiveRotateOCR() throws Exception {
        assumeTrue(canRun());
        TesseractOCRParser p = new TesseractOCRParser();
        assumeTrue(p.hasImageMagick());
        TesseractOCRConfig config = new TesseractOCRConfig();
        config.setApplyRotation(true);
        config.setResize(100);
        ParseContext parseContext = new ParseContext();
        parseContext.set(TesseractOCRConfig.class, config);
        Metadata metadata = getMetadata(MediaType.image("png"));
        String ocr = getText("testRotated+10.png", p, metadata, parseContext);
        assertEquals("true", metadata.get(TesseractOCRParser.IMAGE_MAGICK));
        assertEquals(10.0, Double.parseDouble(metadata.get(TesseractOCRParser.IMAGE_ROTATION)),
                0.01);
        assertContains("Its had resolving otherwise she contented therefore", ocr);
    }

    @Test
    public void testNegativeRotateOCR() throws Exception {
        TesseractOCRParser p = new TesseractOCRParser();
        assumeTrue(p.hasImageMagick());
        TesseractOCRConfig config = new TesseractOCRConfig();
        config.setApplyRotation(true);
        config.setResize(100);
        ParseContext parseContext = new ParseContext();
        parseContext.set(TesseractOCRConfig.class, config);
        assumeTrue(canRun());
        Metadata metadata = getMetadata(MediaType.image("png"));
        String ocr = getText("testRotated-10.png", p, metadata, parseContext);
        assertEquals("true", metadata.get(TesseractOCRParser.IMAGE_MAGICK));
        assertEquals(-10.0, Double.parseDouble(metadata.get(TesseractOCRParser.IMAGE_ROTATION)),
                0.01);
        assertContains("Its had resolving otherwise she contented therefore", ocr);
    }

    @Test
    public void testConfig() throws Exception {
        try (InputStream is = getResourceAsStream("/test-configs/TIKA-2705-tesseract.xml")) {
            TikaConfig config = new TikaConfig(is);
            Parser p = config.getParser();
            Parser tesseractOCRParser =
                    findParser(p, org.apache.tika.parser.ocr.TesseractOCRParser.class);
            assertNotNull(tesseractOCRParser);

            TesseractOCRConfig tesseractOCRConfig =
                    ((TesseractOCRParser) tesseractOCRParser).getDefaultConfig();
            assertEquals(241, tesseractOCRConfig.getTimeoutSeconds());
            assertEquals(TesseractOCRConfig.OUTPUT_TYPE.HOCR,
                    tesseractOCRConfig.getOutputType());
            assertEquals("ceb", tesseractOCRConfig.getLanguage());
            assertEquals(false, tesseractOCRConfig.isApplyRotation());
//            assertContains("myspecial", tesseractOCRConfig.getTesseractPath());
        }
    }


    @Test
    public void testTimeoutOverride() throws Exception {
        assumeTrue(canRun(), "can run OCR");

        try (InputStream is = getResourceAsStream("/test-configs/TIKA-3582-tesseract.xml")) {
            TikaConfig config = new TikaConfig(is);
            Parser p = new AutoDetectParser(config);
            Metadata m = new Metadata();
            ParseContext parseContext = new ParseContext();
            parseContext.set(TikaTaskTimeout.class, new TikaTaskTimeout(50));
            getXML("testRotated+10.png", p, m, parseContext);
            fail("should have thrown a timeout");
        } catch (TikaException e) {
            assertContains("timeout", e.getMessage());
        }
    }

    @Test
    public void testPSM0() throws Exception {
        assumeTrue(canRun(), "can run OCR");
        //this test may be too brittle...e.g. with different versions of tesseract installed
        try (InputStream is = getResourceAsStream("/test-configs/tika-config-psm0.xml")) {
            TikaConfig config = new TikaConfig(is);
            Parser p = new AutoDetectParser(config);
            Metadata m = new Metadata();
            getXML("testRotated+10.png", p, m);
            assertEquals(0, m.getInt(TesseractOCRParser.PSM0_PAGE_NUMBER));
            assertEquals(180, m.getInt(TesseractOCRParser.PSM0_ORIENTATION));
            assertEquals(180, m.getInt(TesseractOCRParser.PSM0_ROTATE));
            assertEquals(5.71,
                    Double.parseDouble(m.get(TesseractOCRParser.PSM0_ORIENTATION_CONFIDENCE)), 0.1);
            assertEquals(0.83,
                    Double.parseDouble(m.get(TesseractOCRParser.PSM0_SCRIPT_CONFIDENCE)),
                    0.1);
            assertEquals("Latin", m.get(TesseractOCRParser.PSM0_SCRIPT));
        }
    }

    @Test
    public void testPreloadLangs() throws Exception {
        assumeTrue(canRun());
        TikaConfig config;
        try (InputStream is = getResourceAsStream(
                "/test-configs/tika-config-tesseract-load-langs.xml")) {
            config = new TikaConfig(is);
        }
        Parser p = config.getParser();
        Parser tesseractOCRParser =
                findParser(p, org.apache.tika.parser.ocr.TesseractOCRParser.class);
        assertNotNull(tesseractOCRParser);
        Set<String> langs = ((TesseractOCRParser) tesseractOCRParser).getLangs();
        assertTrue(langs.size() > 0);

        TesseractOCRConfig tesseractOCRConfig = new TesseractOCRConfig();
        tesseractOCRConfig.setLanguage("zzz");
        ParseContext parseContext = new ParseContext();
        parseContext.set(TesseractOCRConfig.class, tesseractOCRConfig);
        try {
            getRecursiveMetadata("testOCR_spacing.png", new AutoDetectParser(config),
                    getMetadata(MediaType.image("png")), parseContext, false);
            fail("should have thrown exception");
        } catch (TikaException e) {
            //expected
        }

    }

    @Test
    public void testArbitraryParams() throws Exception {
        try (InputStream is = getResourceAsStream(
                "/test-configs/tika-config-tesseract-arbitrary.xml")) {
            TikaConfig config = new TikaConfig(is);
            Parser p = config.getParser();
            Parser tesseractOCRParser =
                    findParser(p, org.apache.tika.parser.ocr.TesseractOCRParser.class);
            assertNotNull(tesseractOCRParser);
            TesseractOCRConfig tesseractOCRConfig =
                    ((TesseractOCRParser) tesseractOCRParser).getDefaultConfig();
            assertEquals("0.75",
                    tesseractOCRConfig.getOtherTesseractConfig().get("textord_initialx_ile"));

            assertEquals("0.15625",
                    tesseractOCRConfig.getOtherTesseractConfig().get("textord_noise_hfract"));
        }
    }


    //to be used to figure out a) what image media types don't have ocr coverage and
    // b) what ocr media types don't have dedicated image parsers
    //this obv requires that tesseract be installed
    //TODO: convert to actual unit test
    //@Test
    public void showCoverage() throws Exception {
        Set<MediaType> imageParserMimes = new HashSet<>();
        for (Parser p : new Parser[]{new BPGParser(), new HeifParser(), new ICNSParser(),
                new ImageParser(), new JpegParser(), new PSDParser(), new TiffParser(),
                new WebPParser(),}) {
            imageParserMimes.addAll(p.getSupportedTypes(new ParseContext()));
        }
        //mime types that Tesseract will cover if there is no existing parser
        //that in turn will call tesseract .. e.g. the mime subtype doesn't start
        //with ocr-
        Set<MediaType> literalTesseractMimes = new HashSet<>();

        //mimes whose subtimes start with ocr-
        Set<MediaType> ocrTesseractMimes = new HashSet<>();
        for (MediaType mt : new TesseractOCRParser().getSupportedTypes(new ParseContext())) {
            if (mt.getSubtype().startsWith("ocr-")) {
                ocrTesseractMimes.add(deOCR(mt));
            } else {
                literalTesseractMimes.add(mt);
            }
        }

        for (MediaType mt : imageParserMimes) {
            if (!ocrTesseractMimes.contains(mt)) {
                System.out.println("tesseract isn't currently configured to handle: " + mt);
            }
        }

        for (MediaType mt : literalTesseractMimes) {
            System.out.println("We don't have dedicated image parsers " +
                    "for these formats, which are handled by tesseract: " + mt);
        }
    }

    @Test
    public void testTrailingSlashInPathBehavior() {

        TesseractOCRParser parser = new TesseractOCRParser();
        parser.setTesseractPath("blah");
        assertEquals("blah" + File.separator, parser.getTesseractPath());
        parser.setTesseractPath("blah" + File.separator);
        assertEquals("blah" + File.separator, parser.getTesseractPath());
        parser.setTesseractPath("");
        assertEquals("", parser.getTesseractPath());

        parser.setTessdataPath("blahdata");
        assertEquals("blahdata" + File.separator, parser.getTessdataPath());
        parser.setTessdataPath("blahdata" + File.separator);
        assertEquals("blahdata" + File.separator, parser.getTessdataPath());
        parser.setTessdataPath("");
        assertEquals("", parser.getTessdataPath());

        parser.setImageMagickPath("imagemagickpath");
        assertEquals("imagemagickpath" + File.separator, parser.getImageMagickPath());
        parser.setImageMagickPath("imagemagickpath" + File.separator);
        assertEquals("imagemagickpath" + File.separator, parser.getImageMagickPath());
        parser.setImageMagickPath("");
        assertEquals("", parser.getImageMagickPath());
    }

    @Test
    public void testBogusPathCheck() {
        //allow path that doesn't actually exist
        TesseractOCRParser parser = new TesseractOCRParser();
        parser.setTesseractPath("blahdeblahblah");
        assertEquals("blahdeblahblah" + File.separator, parser.getTesseractPath());
    }

    @Test
    public void testThreadJoinInLoadingLangs() throws Exception {
        assumeTrue(canRun());
        //make sure that the stream is fully read and
        //we're getting the same answers on several iterations
        Set<String> langs = getLangs();
        assumeTrue(langs.size() > 0);
        for (int i = 0; i < 20; i++) {
            assertEquals(langs, getLangs());
        }
    }

    private Set<String> getLangs() throws Exception {
        TesseractOCRParser p = new TesseractOCRParser();
        p.setPreloadLangs(true);
        p.initialize(Collections.EMPTY_MAP);
        return p.getLangs();
    }
}
