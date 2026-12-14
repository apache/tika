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

import java.io.File;
import java.io.StringReader;
import java.nio.file.Files;
import java.nio.file.Path;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import org.apache.tika.TikaTest;
import org.apache.tika.metadata.Metadata;
import org.apache.tika.metadata.TikaCoreProperties;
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
        ParseContext context = new ParseContext();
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
        assertArrayEquals(new String[]{"4"}, metadata.getValues(TikaCoreProperties.OCR_WORD_COUNT));
        assertEquals(0.96, Double.parseDouble(metadata.get(TikaCoreProperties.OCR_MEAN_CONFIDENCE)),
                0.02);
        assertEquals(0d,
                Double.parseDouble(metadata.get(TikaCoreProperties.OCR_LOW_CONFIDENCE_RATIO)), 0d);
        assertContains("tesseract 5.4.1", metadata.get(TesseractOCRParser.OCR_SYSTEM));
        assertNull(metadata.get(TikaCoreProperties.OCR_WARNINGS));
    }

    @Test
    public void testWordDetail() throws Exception {
        String xml = xml(TXT, HOCRReaderTest.fixture("testOCR.hocr"), hocrOutput(), new Metadata());
        assertContains("<div class=\"ocr_page\" title=\"bbox 0 0 136 66\">", xml);
        assertContains("<p class=\"ocr_par\" title=\"bbox 10 6 117 57\" lang=\"eng\">", xml);
        assertContains("<span class=\"ocr_line\" title=\"bbox 10 6 116 24; x_size 18\">", xml);
        assertContains("<span class=\"ocrx_word\" title=\"bbox 10 6 76 24; x_wconf 96\">Apache</span> " +
                "<span class=\"ocrx_word\" title=\"bbox 82 6 116 20; x_wconf 96\">Tika</span></span>\n",
                xml);
        // ids repeat across the images of a container
        assertNotContained(" id=", xml);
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
        assertContains("<h1>Scalability of Controlling Heterogenous Stress-\nEngineered MEMS", xml);
        assertContains("<p>", xml);
        xml = xml(textOf(hocr, "\f"), hocr, hocrOutput(), new Metadata());
        assertNotContained("<h1", xml);
        assertContains("<span class=\"ocr_header\"", xml);
    }

    @Test
    public void testPages() throws Exception {
        String hocr = HOCRReaderTest.fixture("testTIFF_multipage.hocr");
        Metadata metadata = new Metadata();
        String xml = xml(textOf(hocr, "\f"), hocr, new TesseractOCRConfig(), metadata);
        assertEquals(2, xml.split("<div class=\"page\">", -1).length - 1, xml);
        assertEquals(2, metadata.getValues(TikaCoreProperties.OCR_WORD_COUNT).length);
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
