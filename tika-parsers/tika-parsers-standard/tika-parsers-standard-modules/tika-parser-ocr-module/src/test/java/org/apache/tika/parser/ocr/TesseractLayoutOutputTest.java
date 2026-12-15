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

import static java.nio.charset.StandardCharsets.UTF_8;
import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.File;
import java.io.StringReader;
import java.nio.file.Files;
import java.nio.file.Path;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import org.apache.tika.TikaTest;
import org.apache.tika.extractor.ParentMetadata;
import org.apache.tika.metadata.Metadata;
import org.apache.tika.metadata.TikaCoreProperties;
import org.apache.tika.metadata.TikaPagedText;
import org.apache.tika.parser.ParseContext;
import org.apache.tika.sax.ToXMLContentHandler;
import org.apache.tika.sax.XHTMLContentHandler;
import org.apache.tika.utils.XMLReaderUtils;

/** What the parser makes of tesseract's two output files; tesseract itself is not run. */
public class TesseractLayoutOutputTest extends TikaTest {

    private static final String TXT = "Apache Tika\nOCR Testing\n";
    private static final String FROM_TEXT = "<div class=\"ocr\"><p>Apache Tika\nOCR Testing</p>\n</div>";

    @TempDir
    Path tmp;

    private String xml(String txt, String hocr, TesseractOCRConfig config, Metadata metadata)
            throws Exception {
        return xml(txt, hocr, config, metadata, new ParseContext());
    }

    private String xml(String txt, String hocr, TesseractOCRConfig config, Metadata metadata,
                       ParseContext context) throws Exception {
        File txtFile = tmp.resolve("out.txt").toFile();
        File hocrFile = tmp.resolve("out.hocr").toFile();
        Files.deleteIfExists(txtFile.toPath());
        Files.deleteIfExists(hocrFile.toPath());
        if (txt != null) {
            Files.write(txtFile.toPath(), txt.getBytes(UTF_8));
        }
        if (hocr != null) {
            Files.write(hocrFile.toPath(), hocr.getBytes(UTF_8));
        }
        ToXMLContentHandler handler = new ToXMLContentHandler();
        XHTMLContentHandler xhtml = new XHTMLContentHandler(handler, metadata, context);
        xhtml.startDocument();
        new TesseractOCRParser().extract(txtFile, hocrFile, xhtml, metadata, context, config);
        xhtml.endDocument();
        String xml = handler.toString();
        // balanced, whatever was in the files
        XMLReaderUtils.buildDOM(new java.io.StringReader(xml), context);
        return xml;
    }

    private static TesseractOCRConfig hocrOutput() {
        TesseractOCRConfig config = new TesseractOCRConfig();
        config.setOutputType(TesseractOCRConfig.OUTPUT_TYPE.HOCR);
        return config;
    }

    @Test
    public void testParagraphsAndConfidence() throws Exception {
        Metadata metadata = new Metadata();
        String xml = xml(TXT, HOCRReaderTest.fixture("testOCR.hocr"), new TesseractOCRConfig(),
                metadata);
        assertContains("<div class=\"ocr\"><p>Apache Tika\nOCR Testing</p>", xml);
        assertNotContained("title=", xml);
        assertNotContained("<span", xml);
        assertNotContained("class=\"page\"", xml);
        String regions = metadata.get(TikaCoreProperties.OCR_REGIONS);
        assertTrue(regions.matches("\\[\\{\"locators\":\\{\"paginated\":\\[\\{\"page\":1}]}," +
                "\"words\":4,\"mean_confidence\":0\\.9\\d\\d,\"low_confidence_ratio\":0\\.000}]"),
                regions);
        assertArrayEquals(new String[]{"4"}, metadata.getValues(TikaCoreProperties.OCR_WORD_COUNT));
        assertEquals(0.96, Double.parseDouble(metadata.get(TikaCoreProperties.OCR_MEAN_CONFIDENCE)),
                0.02);
        assertContains("tesseract 5.4.1", metadata.get(TesseractOCRParser.OCR_SYSTEM));
        assertNull(metadata.get(TikaCoreProperties.OCR_WARNINGS));
    }

    // asked for hOCR, a caller gets tesseract's own
    @Test
    public void testHOCROutputIsTesseracts() throws Exception {
        Metadata metadata = new Metadata();
        String xml = xml(TXT, HOCRReaderTest.fixture("testOCR.hocr"), hocrOutput(), metadata);
        assertContains("<div class=\"ocr\"><div class=\"ocr_page\" id=\"page_1\"", xml);
        assertContains("ppageno 0", xml);
        assertContains("baseline ", xml);
        assertContains(" id=\"word_1_1\"", xml);
        assertContains("x_wconf 96", xml);
        assertNotContained("ocr-capabilities", xml);
        assertArrayEquals(new String[]{"4"}, metadata.getValues(TikaCoreProperties.OCR_WORD_COUNT));
    }

    // the words of the layout as tesseract's text output has them
    private static String textOf(String hocr, String pageSeparator) throws Exception {
        StringBuilder text = new StringBuilder();
        HOCRReader.read(new StringReader(hocr), page -> {
            page.blocks().forEach(b -> b.paragraphs().forEach(p -> p.lines().forEach(l -> {
                l.words().forEach(w -> text.append(w.text()).append(' '));
                text.append('\n');
            })));
            text.append(pageSeparator);
        });
        return text.toString();
    }

    @Test
    public void testHeadings() throws Exception {
        String hocr = HOCRReaderTest.fixture("testJournalParser_p1.hocr");
        String xml = xml(textOf(hocr, "\f"), hocr, new TesseractOCRConfig(), new Metadata());
        assertContains("<p class=\"heading\">Scalability of Controlling Heterogenous Stress-\nEngineered MEMS", xml);
        assertContains("<p>", xml);
        xml = xml(textOf(hocr, "\f"), hocr, hocrOutput(), new Metadata());
        assertNotContained("class=\"heading\"", xml);
        assertContains("<span class=\"ocr_header\"", xml);
    }

    @Test
    public void testPages() throws Exception {
        String hocr = HOCRReaderTest.fixture("testTIFF_multipage.hocr");
        Metadata metadata = new Metadata();
        String xml = xml(textOf(hocr, "\f"), hocr, new TesseractOCRConfig(), metadata);
        assertEquals(2, xml.split("<div class=\"page\">", -1).length - 1, xml);
        String regions = metadata.get(TikaCoreProperties.OCR_REGIONS);
        assertEquals(2, regions.split("\"page\":", -1).length - 1, regions);
        assertContains("{\"page\":1}", regions);
        assertContains("{\"page\":2}", regions);
        assertEquals(1, metadata.getValues(TikaCoreProperties.OCR_WORD_COUNT).length);
        assertNull(metadata.get(TikaCoreProperties.OCR_WARNINGS));

        xml = xml(textOf(hocr, "\f"), hocr, hocrOutput(), new Metadata());
        assertEquals(2, xml.split("<div class=\"page\"><div class=\"ocr_page\"", -1).length - 1, xml);

        // older versions write the separator after the last page too
        TesseractOCRConfig separated = new TesseractOCRConfig();
        separated.setPageSeparator("PAGEBREAK");
        metadata = new Metadata();
        xml = xml(textOf(hocr, "PAGEBREAK"), hocr, separated, metadata);
        assertNotContained("class=\"page\"", xml);
        assertEquals(1, xml.split("PAGEBREAK", -1).length - 1, xml);
        assertContains("<p>", xml);
        assertNull(metadata.get(TikaCoreProperties.OCR_WARNINGS));
    }

    @Test
    public void testUnreadableLayoutFallsBackToText() throws Exception {
        String hocr = HOCRReaderTest.fixture("testOCR.hocr");
        for (String bad : new String[]{hocr.substring(0, hocr.indexOf("Testing")), "",
                hocr.replace("</span>", "</div>")}) {
            Metadata metadata = new Metadata();
            String xml = xml(TXT, bad, new TesseractOCRConfig(), metadata);
            assertContains(FROM_TEXT, xml);
            assertEquals(1, xml.split("Apache", -1).length - 1, xml);
            assertEquals("layout-unreadable", metadata.get(TikaCoreProperties.OCR_WARNINGS));
            assertNull(metadata.get(TikaCoreProperties.OCR_WORD_COUNT));
        }
    }

    // on a page its layout pass calls empty, tesseract can still write words to the text
    @Test
    public void testLayoutDoesNotCostAWordOfTheText() throws Exception {
        String hocr = HOCRReaderTest.fixture("testOCR.hocr");
        String oneWordShort = hocr.replaceFirst("<span class='ocrx_word'[^>]*>Tika</span>", "");
        assertNotContained("Tika", oneWordShort);
        for (String layout : new String[]{oneWordShort, hocr.replace("ocrx_word", "other"),
                hocr.replace(">OCR<", ">0CR<")}) {
            Metadata metadata = new Metadata();
            assertContains(FROM_TEXT, xml(TXT, layout, new TesseractOCRConfig(), metadata));
            assertEquals("layout-incomplete", metadata.get(TikaCoreProperties.OCR_WARNINGS));
        }
        // word boxes were asked for: they are given, with the warning
        Metadata metadata = new Metadata();
        String xml = xml(TXT, oneWordShort, hocrOutput(), metadata);
        assertContains("ocrx_word", xml);
        assertNotContained("Tika", xml);
        assertEquals("layout-incomplete", metadata.get(TikaCoreProperties.OCR_WARNINGS));

        // a blank page is complete
        metadata = new Metadata();
        xml = xml("\n\f", hocr.replace("ocrx_word", "other"), new TesseractOCRConfig(), metadata);
        assertContains("class=\"ocr\"", xml);
        assertNotContained("Apache", xml);
        assertNull(metadata.get(TikaCoreProperties.OCR_WARNINGS));
        assertNull(metadata.get(TikaCoreProperties.OCR_WORD_COUNT));
        assertNull(metadata.get(TikaCoreProperties.OCR_REGIONS));
    }

    // a page render knows its page; the text of an inline image lands in its parent's content
    @Test
    public void testRegionsOfAPageAndOfAnInlineImage() throws Exception {
        String hocr = HOCRReaderTest.fixture("testOCR.hocr");
        for (boolean inline : new boolean[]{true, false}) {
            Metadata parent = new Metadata();
            ParseContext context = new ParseContext();
            context.set(ParentMetadata.class, new ParentMetadata(parent));
            for (int page = 3; page <= 4; page++) {
                Metadata metadata = new Metadata();
                metadata.set(TikaPagedText.PAGE_NUMBER, page);
                metadata.set(TikaCoreProperties.EMBEDDED_ID_PATH, "/" + page);
                metadata.set(TikaCoreProperties.EMBEDDED_RESOURCE_TYPE,
                        (inline ? TikaCoreProperties.EmbeddedResourceType.INLINE :
                                TikaCoreProperties.EmbeddedResourceType.ATTACHMENT).name());
                xml(TXT, hocr, new TesseractOCRConfig(), metadata, context);
                assertContains("{\"paginated\":[{\"page\":" + page + "}]}",
                        metadata.get(TikaCoreProperties.OCR_REGIONS));
                assertEquals("4", metadata.get(TikaCoreProperties.OCR_WORD_COUNT));
            }
            if (!inline) {
                assertNull(parent.get(TikaCoreProperties.OCR_REGIONS));
                continue;
            }
            String regions = parent.get(TikaCoreProperties.OCR_REGIONS);
            assertContains("[{\"locators\":{\"paginated\":[{\"page\":3}],\"embedded\":" +
                    "[{\"id_path\":\"/3\"}]},\"words\":4,", regions);
            assertContains("},{\"locators\":{\"paginated\":[{\"page\":4}]," +
                    "\"embedded\":[{\"id_path\":\"/4\"}]},\"words\":4,", regions);
            assertEquals("8", parent.get(TikaCoreProperties.OCR_WORD_COUNT));
            assertEquals(0.96, Double.parseDouble(parent.get(TikaCoreProperties.OCR_MEAN_CONFIDENCE)),
                    0.02);
        }
    }

    @Test
    public void testInlineImageTheContainerGaveNoPage() throws Exception {
        Metadata parent = new Metadata();
        ParseContext context = new ParseContext();
        context.set(ParentMetadata.class, new ParentMetadata(parent));
        Metadata metadata = new Metadata();
        metadata.set(TikaCoreProperties.EMBEDDED_ID_PATH, "/1");
        metadata.set(TikaCoreProperties.EMBEDDED_RESOURCE_TYPE,
                TikaCoreProperties.EmbeddedResourceType.INLINE.name());
        xml(TXT, HOCRReaderTest.fixture("testOCR.hocr"), new TesseractOCRConfig(), metadata, context);
        assertContains("{\"paginated\":[{\"page\":1}]}", metadata.get(TikaCoreProperties.OCR_REGIONS));
        assertContains("[{\"locators\":{\"embedded\":[{\"id_path\":\"/1\"}]},\"words\":4,",
                parent.get(TikaCoreProperties.OCR_REGIONS));
    }

    @Test
    public void testTextAloneHasParagraphsAndPages() throws Exception {
        String txt = "one\ntwo\n\nthree\n\n\n\fFour  spaced\n\f";
        // the handler ends each block with a new line of its own
        String xml = xml(txt, null, new TesseractOCRConfig(), new Metadata()).replaceAll("(</p>|</div>)\n", "$1");
        assertContains("<div class=\"ocr\"><div class=\"page\"><p>one\ntwo</p>\n<p>three</p></div>" +
                "<div class=\"page\"><p>Four  spaced</p></div></div>", xml);

        TesseractOCRConfig separated = new TesseractOCRConfig();
        separated.setPageSeparator("PAGEBREAK");
        xml = xml("one\n\ntwo\nPAGEBREAK\nPAGEBREAKthree\nPAGEBREAK", null, separated, new Metadata())
                .replaceAll("(</p>|</div>)\n", "$1");
        assertContains("<div class=\"ocr\"><p>one</p>\n<p>two</p>PAGEBREAKPAGEBREAK<p>three</p></div>", xml);

        // one page, no text
        xml = xml("\n\f", null, new TesseractOCRConfig(), new Metadata());
        assertContains("<div class=\"ocr\"></div>", xml.replace(" />", "></div>"));
    }

    @Test
    public void testNoLayoutFile() throws Exception {
        Metadata metadata = new Metadata();
        assertContains(FROM_TEXT, xml(TXT, null, new TesseractOCRConfig(), metadata));
        assertNull(metadata.get(TikaCoreProperties.OCR_WARNINGS));
    }

    @Test
    public void testNoFiles() throws Exception {
        assertNotContained("class=\"ocr\"", xml(null, null, new TesseractOCRConfig(), new Metadata()));
    }

    @Test
    public void testInterwordSpacingComesFromTheText() throws Exception {
        TesseractOCRConfig config = new TesseractOCRConfig();
        config.setPreserveInterwordSpacing(true);
        Metadata metadata = new Metadata();
        String xml = xml("Apache      Tika\n", HOCRReaderTest.fixture("testOCR.hocr"), config, metadata);
        assertContains("<div class=\"ocr\"><p>Apache      Tika</p>\n</div>", xml);
        assertEquals("4", metadata.get(TikaCoreProperties.OCR_WORD_COUNT));
    }
}
