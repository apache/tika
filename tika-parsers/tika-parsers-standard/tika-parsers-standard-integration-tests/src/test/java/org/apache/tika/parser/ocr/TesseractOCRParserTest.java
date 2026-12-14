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
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

import java.io.IOException;
import java.nio.file.Paths;
import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Disabled;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.DisabledIfSystemProperty;

import org.apache.tika.TikaTest;
import org.apache.tika.config.ParseContextConfig;
import org.apache.tika.config.loader.TikaLoader;
import org.apache.tika.config.loader.TikaObjectMapperFactory;
import org.apache.tika.exception.TikaConfigException;
import org.apache.tika.extractor.InlineImageText;
import org.apache.tika.metadata.Metadata;
import org.apache.tika.metadata.PDF;
import org.apache.tika.metadata.TIFF;
import org.apache.tika.metadata.TikaCoreProperties;
import org.apache.tika.mime.MediaType;
import org.apache.tika.parser.DefaultParser;
import org.apache.tika.parser.ParseContext;
import org.apache.tika.parser.Parser;
import org.apache.tika.parser.image.ImageMetadataExtractor;
import org.apache.tika.parser.image.ImageParser;
import org.apache.tika.parser.pdf.PDFParserConfig;
import org.apache.tika.sax.BasicContentHandlerFactory;

public class TesseractOCRParserTest extends TikaTest {

    public static boolean canRun() throws TikaConfigException {
        TesseractOCRParser p = new TesseractOCRParser();
        return p.hasTesseract();
    }


    /*
    Check that if Tesseract is told to skip OCR,
    the TesseractOCRParser claims to not support
    any file types. So, the standard image parser is called instead.
     */
    @Test
    public void offersNoTypesIfNotFound() throws Exception {
        TesseractOCRParser parser = new TesseractOCRParser();
        DefaultParser defaultParser = new DefaultParser();
        MediaType png = MediaType.image("png");

        // With an invalid path, will offer no types
        TesseractOCRConfig skipOcrConfig = new TesseractOCRConfig();
        skipOcrConfig.setSkipOcr(true);

        ParseContext parseContext = new ParseContext();
        parseContext.set(TesseractOCRConfig.class, skipOcrConfig);

        // No types offered
        assertEquals(0, parser.getSupportedTypes(parseContext).size());

        // And DefaultParser won't use us
        assertEquals(ImageParser.class, defaultParser.getParsers(parseContext).get(png).getClass());
    }

    @Test
    public void testDefaultPDFOCR() throws Exception {
        List<Metadata> metadataList = getRecursiveMetadata("testOCR.pdf");
        assertEquals(1, metadataList.size());
        assertEquals(1, metadataList.get(0).getInt(PDF.OCR_PAGE_COUNT));
    }

    @Test
    public void testPDFOCR() throws Exception {
        assumeTrue(canRun(), "can run OCR");
        String resource = "testOCR.pdf";
        String[] nonOCRContains = new String[0];
        testBasicOCR(resource, nonOCRContains, 2);
    }

    @Disabled("this requires manually moving the default tessdata directory")
    @Test
    public void testTessdataConfig() throws Exception {
        TikaLoader loader = TikaLoader.load(
                Paths.get(TesseractOCRParserTest.class.getResource("tesseract-config.json").toURI()));
        Parser p = loader.loadAutoDetectParser();
        List<Metadata> metadataList = getRecursiveMetadata("testOCR.pdf", p);
        assertContains("Happy New Year 2003!", metadataList.get(0).get(TikaCoreProperties.TIKA_CONTENT));
    }

    @Test
    public void testDOCXOCR() throws Exception {
        String resource = "testOCR.docx";
        String[] nonOCRContains = {"This is some text.", "Here is an embedded image:"};
        testBasicOCR(resource, nonOCRContains, 3);
    }

    @Test
    public void testPPTXOCR() throws Exception {
        String resource = "testOCR.pptx";
        String[] nonOCRContains = {"This is some text"};
        testBasicOCR(resource, nonOCRContains, 3);
    }

    @Test
    public void testOCROutputsHOCR() throws Exception {
        assumeTrue(canRun(), "can run OCR");

        String resource = "testOCR.pdf";

        String[] nonOCRContains = new String[0];
        String contents =
                runOCR(resource, nonOCRContains, 2, BasicContentHandlerFactory.HANDLER_TYPE.XML,
                        TesseractOCRConfig.OUTPUT_TYPE.HOCR);

        assertContains("<span class=\"ocrx_word\" title=\"bbox ", contents);
        assertNotContained(" id=\"word_1_1\"", contents);
        assertContains("Happy</span>", contents);

    }

    @Test
    public void testParserContentTypeOverride() throws Exception {
        assumeTrue(canRun(), "can run OCR");
        //this tests that the content-type is not overwritten by the ocr parser
        // override content type
        List<Metadata> metadata = getRecursiveMetadata("testOCR.pdf", AUTO_DETECT_PARSER,
                BasicContentHandlerFactory.HANDLER_TYPE.XML);
        assertContains("<meta name=\"Content-Type\" content=\"application/pdf\" />",
                metadata.get(0).get(TikaCoreProperties.TIKA_CONTENT));
    }

    private void testBasicOCR(String resource, String[] nonOCRContains, int numMetadatas)
            throws Exception {
        assumeTrue(canRun(), "can run OCR");

        String contents = runOCR(resource, nonOCRContains, numMetadatas,
                BasicContentHandlerFactory.HANDLER_TYPE.TEXT, TesseractOCRConfig.OUTPUT_TYPE.TXT);
        if (canRun()) {
            if (resource.substring(resource.lastIndexOf('.')).equals(".jpg")) {
                assertContains("Apache", contents);
            } else {
                assertContains("Happy New Year 2003!", contents);
            }
        }
    }

    private String runOCR(String resource, String[] nonOCRContains, int numMetadatas,
                          BasicContentHandlerFactory.HANDLER_TYPE handlerType,
                          TesseractOCRConfig.OUTPUT_TYPE outputType) throws Exception {
        TesseractOCRConfig config = new TesseractOCRConfig();
        config.setOutputType(outputType);

        PDFParserConfig pdfConfig = new PDFParserConfig();
        pdfConfig.setExtractInlineImages(true);

        ParseContext parseContext = new ParseContext();
        parseContext.set(TesseractOCRConfig.class, config);
        parseContext.set(PDFParserConfig.class, pdfConfig);

        List<Metadata> metadataList =
                getRecursiveMetadata(resource, AUTO_DETECT_PARSER, handlerType, parseContext);
        assertEquals(numMetadatas, metadataList.size());

        StringBuilder contents = new StringBuilder();
        for (Metadata m : metadataList) {
            contents.append(m.get(TikaCoreProperties.TIKA_CONTENT));
        }

        for (String needle : nonOCRContains) {
            assertContains(needle, contents.toString());
        }
        assertTrue(metadataList.get(0).names().length > 10);
        assertTrue(metadataList.get(1).names().length > 10);
        //test at least one value
        assertEquals("deflate", metadataList.get(1).get("img:Compression CompressionTypeName"));

        //make sure that tesseract is showing up in the full set of "parsed bys"
        assertContains(TesseractOCRParser.class.getName(),
                Arrays.asList(metadataList.get(0).getValues(TikaCoreProperties.TIKA_PARSED_BY_FULL_SET)));

        return contents.toString();
    }

    @Test
    public void testSingleImage() throws Exception {
        assumeTrue(canRun(), "can run OCR");
        String xml = getXML("testOCR.jpg").xml;
        assertContains("OCR Testing", xml);
        //test metadata extraction
        assertContains("<meta name=\"img:Image Width\" content=\"136 pixels\" />", xml);

        //TIKA-2169
        assertContainsCount("<html", xml, 1);
        assertContainsCount("<title", xml, 1);
        assertContainsCount("</title", xml, 1);
        assertContainsCount("<body", xml, 1);
        assertContainsCount("</body", xml, 1);
        assertContainsCount("</html", xml, 1);

        assertContains("content=\"image/jpeg\"", xml);
    }


    @Test
    public void getNormalMetadataToo() throws Exception {
        //this should be successful whether or not TesseractOCR is installed/active
        //If tesseract is installed, the internal metadata extraction parser should
        //work; and if tesseract isn't installed, the regular parsers should take over.

        //gif
        Metadata m = getXML("testGIF.gif").metadata;
        assertTrue(m.names().length > 20);
        assertEquals("RGB", m.get(ImageMetadataExtractor.UNKNOWN_IMG_NS + "Chroma ColorSpaceType"));

        //jpg
        m = getXML("testOCR.jpg").metadata;
        assertEquals("136", m.get(TIFF.IMAGE_WIDTH));
        assertEquals("66", m.get(TIFF.IMAGE_LENGTH));
        assertEquals("8", m.get(TIFF.BITS_PER_SAMPLE));
        assertEquals(null, m.get(TIFF.SAMPLES_PER_PIXEL));
        assertContains("This is a test Apache Tika imag", m.get(TikaCoreProperties.COMMENTS));

        //bmp
        m = getXML("testBMP.bmp").metadata;
        assertEquals("100", m.get(TIFF.IMAGE_WIDTH));
        assertEquals("75", m.get(TIFF.IMAGE_LENGTH));

        //png
        m = getXML("testPNG.png").metadata;
        assertEquals("100", m.get(TIFF.IMAGE_WIDTH));
        assertEquals("75", m.get(TIFF.IMAGE_LENGTH));
        assertEquals("UnsignedIntegral", m.get(ImageMetadataExtractor.UNKNOWN_IMG_NS + "Data SampleFormat"));

        //tiff
        m = getXML("testTIFF.tif").metadata;
        assertEquals("100", m.get(TIFF.IMAGE_WIDTH));
        assertEquals("75", m.get(TIFF.IMAGE_LENGTH));
    }

    // TODO TIKA-4923: metadata-extractor lowercases the resolution unit in the default locale (tr/az dotless i)
    @DisabledIfSystemProperty(named = "tika.test.locale", matches = "(tr|az)(-.*)?")
    @Test
    public void getNormalMetadataTooUnknownField() throws Exception {
        Metadata m = getXML("testTIFF.tif").metadata;
        assertEquals("72 dots per inch", m.get(ImageMetadataExtractor.UNKNOWN_IMG_NS + "Exif IFD0:Y Resolution"));
    }

    @Test
    public void testInlineImageTextDefaultsToParent() throws Exception {
        assumeTrue(canRun(), "can run OCR");
        //0 is main doc, 1 is embedded image, 2 is thumbnail
        List<Metadata> metadataList = getRecursiveMetadata("testOCR.pptx", new ParseContext());
        assertEquals(3, metadataList.size());
        assertContains("This is some text", content(metadataList, 0));
        assertContains("Happy New Year 2003", content(metadataList, 0));
        assertNotContained("Happy New Year 2003", content(metadataList, 1));
    }

    @Test
    public void testInlineImageTextBoth() throws Exception {
        assumeTrue(canRun(), "can run OCR");
        List<Metadata> metadataList = inlineImageText(InlineImageText.BOTH);
        assertContains("Happy New Year 2003", content(metadataList, 0));
        assertContains("Happy New Year 2003", content(metadataList, 1));
        assertNotContained("This is some text", content(metadataList, 1));
    }

    @Test
    public void testInlineImageTextImage() throws Exception {
        assumeTrue(canRun(), "can run OCR");
        List<Metadata> metadataList = inlineImageText(InlineImageText.IMAGE);
        assertContains("This is some text", content(metadataList, 0));
        assertNotContained("Happy New Year 2003", content(metadataList, 0));
        assertContains("Happy New Year 2003", content(metadataList, 1));
    }

    @Test
    public void testDeprecatedInlineContentJson() throws Exception {
        ObjectMapper mapper = TikaObjectMapperFactory.getMapper();
        assertEquals(InlineImageText.BOTH,
                mapper.readValue("{\"inlineContent\": true}", TesseractOCRConfig.class)
                        .getInlineImageText());
        assertEquals(InlineImageText.IMAGE,
                mapper.readValue("{\"inlineContent\": false}", TesseractOCRConfig.class)
                        .getInlineImageText());
        TesseractOCRConfig image = new TesseractOCRConfig();
        image.setInlineImageText(InlineImageText.IMAGE);
        String json = mapper.writeValueAsString(image);
        assertNotContained("inlineContent", json);
        assertEquals(InlineImageText.IMAGE,
                mapper.readValue(json, TesseractOCRConfig.class).getInlineImageText());
    }

    private List<Metadata> inlineImageText(InlineImageText inlineImageText) throws Exception {
        TesseractOCRConfig config = new TesseractOCRConfig();
        config.setInlineImageText(inlineImageText);
        ParseContext context = new ParseContext();
        context.set(TesseractOCRConfig.class, config);
        List<Metadata> metadataList = getRecursiveMetadata("testOCR.pptx", context);
        assertEquals(3, metadataList.size());
        return metadataList;
    }

    private static String content(List<Metadata> metadataList, int i) {
        String content = metadataList.get(i).get(TikaCoreProperties.TIKA_CONTENT);
        return content == null ? "" : content;
    }

    //TODO: add unit tests for jp2/jpx/ppm TIKA-2174

    @Test
    public void testUpdatingConfigs() throws Exception {
        ObjectMapper mapper = TikaObjectMapperFactory.getMapper();

        // Create default config (simulating parser initialization)
        TesseractOCRConfig defaultConfig = new TesseractOCRConfig();
        defaultConfig.setLanguage("eng");
        defaultConfig.setMinFileSizeToOcr(100);
        defaultConfig.setOutputType(TesseractOCRConfig.OUTPUT_TYPE.TXT);
        defaultConfig.addOtherTesseractConfig("k1", "a1");
        defaultConfig.addOtherTesseractConfig("k2", "a2");

        // Create runtime config updates (simulating per-request config)
        Map<String, Object> runtimeUpdates = new HashMap<>();
        runtimeUpdates.put("language", "fra");
        runtimeUpdates.put("minFileSizeToOcr", 1000);
        runtimeUpdates.put("outputType", "HOCR");
        Map<String, String> otherConfig = new HashMap<>();
        otherConfig.put("k1", "b1");
        otherConfig.put("k2", "b2");
        runtimeUpdates.put("otherTesseractConfig", otherConfig);

        // Operator JSON (a preset): otherTesseractConfig is refused in per-request JSON
        ParseContext context = new ParseContext();
        context.setJsonConfig("tesseract-ocr-parser", mapper.writeValueAsString(runtimeUpdates), true);

        // Merge configs using ParseContextConfig
        TesseractOCRConfig mergedConfig = ParseContextConfig.getConfig(
                context, "tesseract-ocr-parser", TesseractOCRConfig.class, defaultConfig);

        // Verify merged config has runtime overrides
        assertEquals("fra", mergedConfig.getLanguage());
        assertEquals(1000, mergedConfig.getMinFileSizeToOcr());
        assertEquals(TesseractOCRConfig.OUTPUT_TYPE.HOCR, mergedConfig.getOutputType());
        assertEquals("b1", mergedConfig.getOtherTesseractConfig().get("k1"));
        assertEquals("b2", mergedConfig.getOtherTesseractConfig().get("k2"));

        // Verify default config was NOT modified (immutability)
        assertEquals("eng", defaultConfig.getLanguage());
        assertEquals(100, defaultConfig.getMinFileSizeToOcr());
        assertEquals(TesseractOCRConfig.OUTPUT_TYPE.TXT, defaultConfig.getOutputType());
        assertEquals("a1", defaultConfig.getOtherTesseractConfig().get("k1"));
        assertEquals("a2", defaultConfig.getOtherTesseractConfig().get("k2"));
    }

    /**
     * Paths name binaries the parser runs and otherTesseractConfig names files the binary
     * opens, so per-request JSON may not set them; operator JSON may.
     */
    @Test
    public void testPerRequestConfigCannotSetOperatorOnlyFields() throws Exception {
        for (String json : new String[]{
                "{\"tesseractPath\": \"/some/path\"}",
                "{\"tessdataPath\": \"/some/path\"}",
                "{\"imageMagickPath\": \"/some/path\"}",
                "{\"trustedPageSeparator\": \"<p/>\"}",
                "{\"otherTesseractConfig\": {\"debug_file\": \"/tmp/anywhere\"}}"}) {
            ParseContext context = new ParseContext();
            context.setJsonConfig("tesseract-ocr-parser", json);
            IOException e = assertThrows(IOException.class, () -> ParseContextConfig.getConfig(
                    context, "tesseract-ocr-parser", TesseractOCRConfig.class, new TesseractOCRConfig()),
                    json);
            assertTrue(e.getMessage().contains("at runtime"), e.getMessage());
        }

        ParseContext context = new ParseContext();
        context.setJsonConfig("tesseract-ocr-parser", "{\"language\": \"fra\", \"skipOcr\": true}");
        TesseractOCRConfig perRequest = ParseContextConfig.getConfig(
                context, "tesseract-ocr-parser", TesseractOCRConfig.class, new TesseractOCRConfig());
        assertEquals("fra", perRequest.getLanguage());
        assertTrue(perRequest.isSkipOcr());

        context = new ParseContext();
        context.setJsonConfig("tesseract-ocr-parser",
                "{\"otherTesseractConfig\": {\"tessedit_char_whitelist\": \"0123456789\"}}", true);
        TesseractOCRConfig operator = ParseContextConfig.getConfig(
                context, "tesseract-ocr-parser", TesseractOCRConfig.class, new TesseractOCRConfig());
        assertEquals("0123456789", operator.getOtherTesseractConfig().get("tessedit_char_whitelist"));
    }
}
