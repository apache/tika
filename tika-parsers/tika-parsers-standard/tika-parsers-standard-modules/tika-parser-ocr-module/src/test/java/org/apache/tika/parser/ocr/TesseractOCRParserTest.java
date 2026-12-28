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
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.fail;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.InvalidPathException;
import java.nio.file.Path;
import java.util.List;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.junit.jupiter.params.provider.ValueSource;

import org.apache.tika.TikaTest;
import org.apache.tika.config.TimeoutLimits;
import org.apache.tika.config.loader.TikaLoader;
import org.apache.tika.exception.TikaConfigException;
import org.apache.tika.exception.TikaException;
import org.apache.tika.io.TikaInputStream;
import org.apache.tika.metadata.Metadata;
import org.apache.tika.metadata.TikaCoreProperties;
import org.apache.tika.mime.MediaType;
import org.apache.tika.parser.ParseContext;
import org.apache.tika.parser.Parser;
import org.apache.tika.parser.inference.EngineRegistry;
import org.apache.tika.sax.BodyContentHandler;
import org.apache.tika.sax.ToMarkdownContentHandler;
import org.apache.tika.sax.ToXMLContentHandler;

public class TesseractOCRParserTest extends TikaTest {

    public static boolean canRun() throws TikaConfigException {
        TesseractOCRParser p = new TesseractOCRParser();
        p.initialize();
        return p.hasTesseract();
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
        try (TikaInputStream tis = TikaInputStream.get(pngSignatureOnly())) {
            TikaException e = assertThrows(TikaException.class,
                    () -> new TesseractOCRParser().parse(tis, new BodyContentHandler(),
                            new Metadata(), new ParseContext()));
            // tesseract's words for a name from a list: the file was not its argument
            assertContains("cannot be read", e.getMessage());
        }
    }

    private static byte[] pngSignatureOnly() {
        byte[] png = new byte[64];
        System.arraycopy(new byte[]{(byte) 0x89, 'P', 'N', 'G', '\r', '\n', 0x1a, '\n'}, 0, png, 0, 8);
        return png;
    }

    @ParameterizedTest
    @EnumSource(TesseractOCRConfig.OUTPUT_TYPE.class)
    public void testUnreadableTiffWithPageNumberIsRefused(TesseractOCRConfig.OUTPUT_TYPE type)
            throws Exception {
        assumeTrue(canRun(), "can run OCR");
        byte[] tiff = new byte[64];
        System.arraycopy(new byte[]{'I', 'I', 42, 0, 8, 0, 0, 0}, 0, tiff, 0, 8);
        TesseractOCRConfig config = new TesseractOCRConfig();
        config.setOutputType(type);
        config.addOtherTesseractConfig("tessedit_page_number", "1");
        ParseContext context = new ParseContext();
        context.set(TesseractOCRConfig.class, config);
        try (TikaInputStream tis = TikaInputStream.get(tiff)) {
            // tesseract exits 0 with no page in its output here
            TikaException e = assertThrows(TikaException.class,
                    () -> new TesseractOCRParser().parse(tis, new BodyContentHandler(),
                            new Metadata(), context));
            assertContains("could not read the image", e.getMessage());
        }
    }

    @Test
    public void testDefaultOutput() throws Exception {
        assumeTrue(canRun(), "can run OCR");
        XMLResult r = getXML("testOCR.jpg", getMetadata(MediaType.image("jpeg")));
        assertContains("<div class=\"ocr\"><p>Apache Tika", r.xml);
        assertNull(r.metadata.get(TikaCoreProperties.OCR_WORD_COUNT));
        assertNull(r.metadata.get(TikaCoreProperties.OCR_REGIONS));
    }

    @Test
    public void testLayoutOutput() throws Exception {
        assumeTrue(canRun(), "can run OCR");
        TesseractOCRConfig config = new TesseractOCRConfig();
        config.setLayout(true);
        ParseContext context = new ParseContext();
        context.set(TesseractOCRConfig.class, config);
        XMLResult r = getXML("testOCR.jpg", getMetadata(MediaType.image("jpeg")), context);
        assertContains("<div class=\"ocr\"><p>Apache Tika", r.xml);
        assertEquals("4", r.metadata.get(TikaCoreProperties.OCR_WORD_COUNT));
        assertNotNull(r.metadata.get(TikaCoreProperties.OCR_MEAN_CONFIDENCE));
        assertNotNull(r.metadata.get(TesseractOCRParser.OCR_SYSTEM));
        // the DTD tesseract's hOCR names is not a reference the image makes
        assertEquals(null, r.metadata.get(TikaCoreProperties.XML_EXTERNAL_REFERENCE_COUNT));
        assertEquals(null, r.metadata.get(TikaCoreProperties.XML_EXTERNAL_REFERENCE));
    }

    @Test
    public void testHOCRRecordsNoExternalReference() throws Exception {
        assumeTrue(canRun(), "can run OCR");
        TesseractOCRConfig config = new TesseractOCRConfig();
        config.setOutputType(TesseractOCRConfig.OUTPUT_TYPE.HOCR);
        ParseContext context = new ParseContext();
        context.set(TesseractOCRConfig.class, config);
        XMLResult r = getXML("testOCR.jpg", new Metadata(), context);
        assertContains("<div class=\"ocr\"><div class=\"ocr_page\"", r.xml);
        // the doctype of tesseract's own output is not a reference in the image
        assertNull(r.metadata.get(TikaCoreProperties.XML_EXTERNAL_REFERENCE));
        assertNull(r.metadata.get(TikaCoreProperties.XML_EXTERNAL_REFERENCE_COUNT));
    }

    @Test
    public void testHOCRWithCharactersXMLDoesNotAllow() throws Exception {
        String hocr = "<?xml version=\"1.0\" encoding=\"UTF-8\"?>\n" +
                "<!DOCTYPE html PUBLIC \"-//W3C//DTD XHTML 1.0 Transitional//EN\"\n" +
                "    \"http://www.w3.org/TR/xhtml1/DTD/xhtml1-transitional.dtd\">\n" +
                "<html xmlns=\"http://www.w3.org/1999/xhtml\">\n <head>\n  <title></title>\n" +
                " </head>\n <body>\n  <div class='ocr_page' id='page_1'>" +
                "<span class='ocrx_word' id='word_1_1'>form\ffeed \u0001 \uFFFE \uD83D\uDE00" +
                "</span></div>\n </body>\n</html>\n";
        ToXMLContentHandler xml = new ToXMLContentHandler();
        xml.startPrefixMapping("", "http://www.w3.org/1999/xhtml");
        try (TikaInputStream tis = TikaInputStream.get(hocr.getBytes(StandardCharsets.UTF_8))) {
            new TesseractOCRParser().extractHOCROutput(tis, xml, false);
        }
        assertContains("form\uFFFDfeed \uFFFD \uFFFD \uD83D\uDE00</span>", xml.toString());
        // nothing from outside the page
        assertTrue(xml.toString().startsWith("<div class=\"ocr\" xmlns=\"http://www.w3.org/1999/xhtml\"><div"), xml.toString());
        assertTrue(xml.toString().endsWith("</div></div>"), xml.toString());
    }

    @Test
    public void testOutputTypeIsLastArgument() throws Exception {
        TesseractOCRConfig config = new TesseractOCRConfig();
        config.setLayout(true);
        config.addOtherTesseractConfig("tessedit_page_number", "1");
        for (boolean nameOnStdin : new boolean[]{true, false}) {
            List<String> cmd = new TesseractOCRParser().command("input", nameOnStdin,
                    new File("out"), config);
            assertEquals(List.of("txt", "hocr"), cmd.subList(cmd.size() - 2, cmd.size()));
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
    public void testLayoutIsAskedFor() throws Exception {
        TesseractOCRConfig config = new TesseractOCRConfig();
        List<String> cmd = new TesseractOCRParser().command("input", true, new File("out"), config);
        assertEquals("txt", cmd.get(cmd.size() - 1));
        assertFalse(cmd.contains("hocr"));
        config.setLayout(true);
        cmd = new TesseractOCRParser().command("input", true, new File("out"), config);
        assertEquals(List.of("txt", "hocr"), cmd.subList(cmd.size() - 2, cmd.size()));
        // hOCR output is the layout
        config.setLayout(false);
        config.setOutputType(TesseractOCRConfig.OUTPUT_TYPE.HOCR);
        cmd = new TesseractOCRParser().command("input", true, new File("out"), config);
        assertEquals(List.of("txt", "hocr"), cmd.subList(cmd.size() - 2, cmd.size()));
    }

    @Test
    public void testInputNameOnStdinOff() throws Exception {
        assumeTrue(canRun(), "can run OCR");
        TesseractOCRParser p = new TesseractOCRParser();
        p.getDefaultConfig().setInputNameOnStdin(false);
        BodyContentHandler handler = new BodyContentHandler();
        try (TikaInputStream tis = getResourceAsStream("/test-documents/testOCR_spacing.png")) {
            p.parse(tis, handler, new Metadata(), new ParseContext());
        }
        assertContains("The quick", handler.toString());

        try (TikaInputStream tis = TikaInputStream.get(pngSignatureOnly())) {
            TikaException e = assertThrows(TikaException.class,
                    () -> p.parse(tis, new BodyContentHandler(), new Metadata(), new ParseContext()));
            assertNotContained("cannot be read", e.getMessage());
        }
    }

    @ParameterizedTest
    @ValueSource(strings = {"a\nb.png", "\u00e9\u6587.png"})
    public void testFileNameOutsideAscii(String name, @TempDir Path tmp) throws Exception {
        assumeTrue(canRun(), "can run OCR");
        Path image;
        try {
            image = tmp.resolve(name);
            Files.copy(getResourceAsStream("/test-documents/testOCR_spacing.png"), image);
        } catch (InvalidPathException | IOException e) {
            assumeTrue(false, "file system does not allow the name");
            return;
        }
        BodyContentHandler handler = new BodyContentHandler();
        try (TikaInputStream tis = TikaInputStream.get(image)) {
            new TesseractOCRParser().parse(tis, handler, new Metadata(), new ParseContext());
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

    // no override: detection reaches Tesseract through the image parser
    private Metadata getMetadata(MediaType mediaType) {
        return new Metadata();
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
    public void testMultiPageTiffMarksItsPages() throws Exception {
        assumeTrue(canRun(), "can run OCR");
        String page = "<div class=\"page\">";
        for (TesseractOCRConfig.OUTPUT_TYPE type : TesseractOCRConfig.OUTPUT_TYPE.values()) {
            TesseractOCRConfig config = new TesseractOCRConfig();
            config.setOutputType(type);
            ParseContext context = new ParseContext();
            context.set(TesseractOCRConfig.class, config);
            String xml = getXML("testTIFF_multipage.tif", new Metadata(), context).xml;
            assertEquals(2, xml.split(page, -1).length - 1, type + ": " + xml);
            assertNotContained("\f", xml);
            assertTrue(xml.indexOf(page) > xml.indexOf("<div class=\"ocr\">"), xml);

            context = new ParseContext();
            context.set(TesseractOCRConfig.class, config);
            xml = getXML("testOCR.jpg", new Metadata(), context).xml;
            assertNotContained(page, xml);
            assertNotContained("\f", xml);

            context = new ParseContext();
            context.set(TesseractOCRConfig.class, config);
            ToMarkdownContentHandler markdown = new ToMarkdownContentHandler();
            try (TikaInputStream tis = getResourceAsStream("/test-documents/testTIFF_multipage.tif")) {
                AUTO_DETECT_PARSER.parse(tis, markdown, new Metadata(), context);
            }
            String md = markdown.toString();
            assertContains("<!-- page 1 -->", md);
            assertTrue(md.indexOf("<!-- page 2 -->") > md.indexOf("<!-- page 1 -->"), md);
        }
    }

    @Test
    public void testConfiguredPageSeparatorIsKept() throws Exception {
        assumeTrue(canRun(), "can run OCR");
        TesseractOCRConfig config = new TesseractOCRConfig();
        config.setPageSeparator("PAGEBREAK");
        ParseContext context = new ParseContext();
        context.set(TesseractOCRConfig.class, config);
        String xml = getXML("testTIFF_multipage.tif", new Metadata(), context).xml;
        assertContains("PAGEBREAK", xml);
        assertNotContained("<div class=\"page\">", xml);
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
        config.setEnableImagePreprocessing(true);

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
        TikaLoader loader = TikaLoader.load(
                getConfigPath(TesseractOCRParserTest.class, "tika-config-tesseract-full.json"));
        Parser tesseractOCRParser = (Parser) loader.get(EngineRegistry.class).get("tesseract");
        assertNotNull(tesseractOCRParser);

        TesseractOCRConfig tesseractOCRConfig =
                ((TesseractOCRParser) tesseractOCRParser).getDefaultConfig();
        assertEquals(240_000, tesseractOCRConfig.getTimeoutMillis());
        assertEquals(TesseractOCRConfig.OUTPUT_TYPE.HOCR,
                tesseractOCRConfig.getOutputType());
        assertEquals("ceb", tesseractOCRConfig.getLanguage());
        assertEquals(true, tesseractOCRConfig.isApplyRotation());
    }


    @Test
    public void testTimeoutOverride() throws Exception {
        assumeTrue(canRun(), "can run OCR");

        try {
            Parser p = TikaLoader.load(
                    getConfigPath(TesseractOCRParserTest.class, "TIKA-3582-tesseract.json"))
                    .loadAutoDetectParser();
            Metadata m = new Metadata();
            ParseContext parseContext = new ParseContext();
            parseContext.set(TimeoutLimits.class, new TimeoutLimits(50, 50));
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
        Parser p = TikaLoader.load(
                getConfigPath(TesseractOCRParserTest.class, "tika-config-psm0.json"))
                .loadAutoDetectParser();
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

    @Test
    public void testPreloadLangs() throws Exception {
        assumeTrue(canRun());
        TikaLoader loader = TikaLoader.load(
                getConfigPath(TesseractOCRParserTest.class, "tika-config-tesseract-load-langs.json"));
        Parser tesseractOCRParser = (Parser) loader.get(EngineRegistry.class).get("tesseract");
        assertNotNull(tesseractOCRParser);
        Set<String> langs = ((TesseractOCRParser) tesseractOCRParser).getLangs();
        assertTrue(langs.size() > 0);

        TesseractOCRConfig tesseractOCRConfig = new TesseractOCRConfig();
        tesseractOCRConfig.setLanguage("zzz");
        ParseContext parseContext = new ParseContext();
        parseContext.set(TesseractOCRConfig.class, tesseractOCRConfig);
        try {
            getRecursiveMetadata("testOCR_spacing.png", loader.loadAutoDetectParser(),
                    getMetadata(MediaType.image("png")), parseContext, false);
            fail("should have thrown exception");
        } catch (TikaException e) {
            //expected
        }

    }

    @Test
    public void testArbitraryParams() throws Exception {
        TikaLoader loader = TikaLoader.load(
                getConfigPath(TesseractOCRParserTest.class, "tika-config-tesseract-arbitrary.json"));
        Parser tesseractOCRParser = (Parser) loader.get(EngineRegistry.class).get("tesseract");
        assertNotNull(tesseractOCRParser);
        TesseractOCRConfig tesseractOCRConfig =
                ((TesseractOCRParser) tesseractOCRParser).getDefaultConfig();
        assertEquals("0.75",
                tesseractOCRConfig.getOtherTesseractConfig().get("textord_initialx_ile"));

        assertEquals("0.15625",
                tesseractOCRConfig.getOtherTesseractConfig().get("textord_noise_hfract"));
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
        p.getDefaultConfig().setPreloadLangs(true);
        p.initialize();
        return p.getLangs();
    }
}
