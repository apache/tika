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
package org.apache.tika.parser.microsoft;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;

import org.apache.poi.hslf.record.ExOleObjStg;
import org.apache.poi.hslf.usermodel.HSLFSlide;
import org.apache.poi.hslf.usermodel.HSLFSlideShow;
import org.apache.poi.hslf.usermodel.HSLFTextBox;
import org.apache.poi.hslf.usermodel.HSLFTextRun;
import org.apache.poi.hssf.usermodel.HSSFSheet;
import org.apache.poi.hssf.usermodel.HSSFWorkbook;
import org.apache.poi.poifs.filesystem.POIFSFileSystem;
import org.apache.poi.util.LocaleUtil;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Disabled;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.parallel.Isolated;
import org.xml.sax.ContentHandler;

import org.apache.tika.TikaTest;
import org.apache.tika.exception.EncryptedDocumentException;
import org.apache.tika.io.TikaInputStream;
import org.apache.tika.metadata.HttpHeaders;
import org.apache.tika.metadata.Metadata;
import org.apache.tika.metadata.Office;
import org.apache.tika.metadata.TikaCoreProperties;
import org.apache.tika.metadata.TikaPagedText;
import org.apache.tika.parser.ParseContext;
import org.apache.tika.sax.BodyContentHandler;
import org.apache.tika.sax.ToMarkdownContentHandler;

//pins the JVM default locale, which is global: no other class may run alongside
@Isolated
public class PowerPointParserTest extends TikaTest {

    //POI formats dates with the JVM default locale's digits whatever locale it is given;
    //pin the default until that is fixed upstream (see TIKA-4920)
    private static Locale USER_LOCALE = null;

    @BeforeAll
    public static void setUpLocale() {
        USER_LOCALE = LocaleUtil.getUserLocale();
    }

    @AfterAll
    public static void tearDownLocale() {
        LocaleUtil.setUserLocale(USER_LOCALE);
        Locale.setDefault(USER_LOCALE);
    }

    @BeforeEach
    public void pinLocale() {
        LocaleUtil.setUserLocale(Locale.US);
        Locale.setDefault(Locale.US);
    }

    @Test
    public void testPowerPointParser() throws Exception {
        try (TikaInputStream tis = getResourceAsStream("/test-documents/testPPT.ppt")) {
            Metadata metadata = new Metadata();
            ContentHandler handler = new BodyContentHandler();
            new OfficeParser().parse(tis, handler, metadata, new ParseContext());

            assertEquals("application/vnd.ms-powerpoint", metadata.get(HttpHeaders.CONTENT_TYPE));
            assertEquals("Sample Powerpoint Slide", metadata.get(TikaCoreProperties.TITLE));
            assertEquals("Keith Bennett", metadata.get(TikaCoreProperties.CREATOR));
            String content = handler.toString();
            assertContains("Sample Powerpoint Slide", content);
            assertContains("Powerpoint X for Mac", content);
        }
    }

    @Test
    public void testPptAndPptxMarkSlidesAlikeInMarkdown() throws Exception {
        for (String file : new String[] {"testPPT_various.ppt", "testPPT_various.pptx"}) {
            String xml = getXML(file).xml;
            int slides = xml.split("<div class=\"slide\">", -1).length - 1;
            assertTrue(slides > 0, file);
            ToMarkdownContentHandler handler = new ToMarkdownContentHandler();
            try (TikaInputStream tis = getResourceAsStream("/test-documents/" + file)) {
                AUTO_DETECT_PARSER.parse(tis, handler, new Metadata(), new ParseContext());
            }
            String md = handler.toString();
            assertContains("<!-- slide " + slides + " -->", md);
            assertNotContained("<!-- slide " + (slides + 1) + " -->", md);
        }
    }

    @Test
    public void testVarious() throws Exception {
        Metadata metadata = new Metadata();
        String xml = getXML("testPPT_various.ppt", metadata).xml;
        assertContains("<p>Footnote appears here<sup>[1]</sup></p>", xml);
        assertContains("<p><sup>[1]</sup> This is a footnote.</p>", xml);
        assertContains("<p>This is the header text.</p>", xml);
        assertContains("<p>This is the footer text.</p>", xml);
        assertContainsCount("<p>Here is a text box</p>", xml, 1);
        assertContains("<p>Bold ", xml);
        assertContains("italic underline <sup>superscript</sup> <sub>subscript</sub>", xml);
        assertContains("underline", xml);
        assertContains("superscript", xml);
        assertContains("subscript", xml);
        assertContains("<p>Here is a citation:", xml);
        assertContains("Figure 1 This is a caption for Figure 1", xml);
        assertContains("(Kramer)", xml);
        assertContains("<table><tr>\t<td>Row 1 Col 1</td>", xml);
        assertContains("<td>Row 2 Col 2</td>\t<td>Row 2 Col 3</td></tr>", xml);
        assertContains("<p>Row 1 column 1</p>", xml);
        assertContains("<p>Row 2 column 2</p>", xml);
        assertContains("<p><a href=\"http://tika.apache.org/\">This is a hyperlink</a>", xml);
        assertContains("<p>Here is a list:", xml);
        for (int row = 1; row <= 3; row++) {
            //assertContains("·\tBullet " + row, content);
            //assertContains("\u00b7\tBullet " + row, content);
            assertContains("<li>Bullet " + row, xml);
        }
        assertContains("Here is a numbered list:", xml);
        for (int row = 1; row <= 3; row++) {
            //assertContains(row + ")\tNumber bullet " + row, content);
            //assertContains(row + ") Number bullet " + row, content);
            // TODO: OOXMLExtractor fails to number the bullets:
            assertContains("<li>Number bullet " + row, xml);
        }

        for (int row = 1; row <= 2; row++) {
            for (int col = 1; col <= 3; col++) {
                assertContains("Row " + row + " Col " + col, xml);
            }
        }

        assertContains("Keyword1 Keyword2", xml);
        assertEquals("Keyword1 Keyword2", metadata.get(Office.KEYWORDS));
        assertContains("Keyword1 Keyword2",
                Arrays.asList(metadata.getValues(TikaCoreProperties.SUBJECT)));


        assertContains("Subject is here", xml);
        assertContains("Subject is here",
                Arrays.asList(metadata.getValues(TikaCoreProperties.SUBJECT)));


        assertContains("Suddenly some Japanese text:", xml);
        // Special version of (GHQ)
        assertContains("\uff08\uff27\uff28\uff31\uff09", xml);
        // 6 other characters
        assertContains("\u30be\u30eb\u30b2\u3068\u5c3e\u5d0e\u3001\u6de1\u3005\u3068\u6700\u671f",
                xml);

        assertContains("And then some Gothic text:", xml);
        assertContains("\uD800\uDF32\uD800\uDF3f\uD800\uDF44\uD800\uDF39\uD800\uDF43\uD800\uDF3A",
                xml);
    }

    @Test
    @Disabled("not sure why this isn't working")
    public void testSkipHeaderFooter() throws Exception {
        //now test turning off header/footer
        OfficeParserConfig config = new OfficeParserConfig();
        config.setIncludeHeadersAndFooters(false);
        ParseContext context = new ParseContext();
        context.set(OfficeParserConfig.class, config);
        String xml = getXML("testPPT_various.ppt", context).xml;
        //"This is the header text" should show up as a notes header
        //however, it is currently being extracted while we process notes
        //as just a regular HSLFTextParagraph with a value of "false"
        //for p.isHeaderOrFooter().
        assertNotContained("This is the header text", xml);

    }

    @Test
    public void testMasterFooter() throws Exception {
        ContentHandler handler = new BodyContentHandler();
        Metadata metadata = new Metadata();

        try (TikaInputStream tis = getResourceAsStream("/test-documents/testPPT_masterFooter.ppt")) {
            new OfficeParser().parse(tis, handler, metadata, new ParseContext());
        }

        String content = handler.toString();
        assertContains("Master footer is here", content);

        // Make sure boilerplate text didn't come through:
        assertEquals(-1, content.indexOf("Click to edit Master"));

        //TIKA-1171, POI-62591
        assertEquals(-1, content.indexOf("*"));
    }

    @Test
    @Disabled("not working")
    public void testTurningOffMasterFooter() throws Exception {
        //now test turning off master content
        OfficeParserConfig config = new OfficeParserConfig();
        config.setIncludeSlideMasterContent(false);
        ParseContext context = new ParseContext();
        context.set(OfficeParserConfig.class, config);
        assertNotContained("Master footer", getXML("testPPT_masterFooter.ppt", context).xml);
    }

    /**
     * TIKA-712 Master Slide Text from PPT and PPTX files
     * should be extracted too
     */
    @Test
    public void testMasterText() throws Exception {
        ContentHandler handler = new BodyContentHandler();
        Metadata metadata = new Metadata();

        try (TikaInputStream tis = getResourceAsStream("/test-documents/testPPT_masterText.ppt")) {
            new OfficeParser().parse(tis, handler, metadata, new ParseContext());
        }

        String content = handler.toString();
        assertContains("Text that I added to the master slide", content);

        // Make sure boilerplate text didn't come through:
        assertEquals(-1, content.indexOf("Click to edit Master"));

        //TIKA-1171, POI-62591
        assertEquals(-1, content.indexOf("*"));

        //now test turning off master content
        OfficeParserConfig config = new OfficeParserConfig();
        config.setIncludeSlideMasterContent(false);
        ParseContext context = new ParseContext();
        context.set(OfficeParserConfig.class, config);
        content = getXML("testPPT_masterText.ppt", context).xml;
        assertNotContained("Text that I added", content);

    }

    @Test
    public void testMasterText2() throws Exception {
        ContentHandler handler = new BodyContentHandler();
        Metadata metadata = new Metadata();

        try (TikaInputStream tis = getResourceAsStream("/test-documents/testPPT_masterText2.ppt")) {
            new OfficeParser().parse(tis, handler, metadata, new ParseContext());
        }

        String content = handler.toString();
        assertContains("Text that I added to the master slide", content);

        // Make sure boilerplate text didn't come through:
        assertEquals(-1, content.indexOf("Click to edit Master"));
        //TIKA-1171, POI-62591
        assertEquals(-1, content.indexOf("*"));

        //now test turning off master content
        OfficeParserConfig config = new OfficeParserConfig();
        config.setIncludeSlideMasterContent(false);
        ParseContext context = new ParseContext();
        context.set(OfficeParserConfig.class, config);
        content = getXML("testPPT_masterText2.ppt", context).xml;
        assertNotContained("Text that I added", content);

    }

    /**
     * Ensures that custom OLE2 (HPSF) properties are extracted
     */
    @Test
    public void testCustomProperties() throws Exception {
        Metadata metadata = new Metadata();

        try (TikaInputStream tis = getResourceAsStream("/test-documents/testPPT_custom_props.ppt")) {
            ContentHandler handler = new BodyContentHandler(-1);
            ParseContext context = new ParseContext();
            context.set(Locale.class, Locale.US);
            new OfficeParser().parse(tis, handler, metadata, context);
        }

        assertEquals("application/vnd.ms-powerpoint", metadata.get(HttpHeaders.CONTENT_TYPE));
        assertEquals("JOUVIN ETIENNE", metadata.get(TikaCoreProperties.CREATOR));
        assertEquals("EJ04325S", metadata.get(TikaCoreProperties.MODIFIER));
        assertEquals("2011-08-22T13:32:58Z", metadata.get(TikaCoreProperties.MODIFIED));
        assertEquals("2011-08-22T13:30:53Z", metadata.get(TikaCoreProperties.CREATED));
        assertEquals("1", metadata.get(Office.SLIDE_COUNT));
        assertEquals("3", metadata.get(Office.WORD_COUNT));
        assertEquals("Test extraction properties pptx", metadata.get(TikaCoreProperties.TITLE));
        assertEquals("true", metadata.get("custom:myCustomBoolean"));
        assertEquals("3", metadata.get("custom:myCustomNumber"));
        assertEquals("MyStringValue", metadata.get("custom:MyCustomString"));
        assertEquals("2010-12-30T22:00:00Z", metadata.get("custom:MyCustomDate"));
        assertEquals("2010-12-29T22:00:00Z", metadata.get("custom:myCustomSecondDate"));
    }

    // TIKA-1025
    @Test
    public void testEmbeddedPlacedholder() throws Exception {
        XMLResult result = getXML("testPPT_embedded2.ppt");
        assertContains("<div class=\"embedded\" id=\"1\" />", result.xml);
        assertContains("<div class=\"embedded\" id=\"14\" />", result.xml);
    }

    // TIKA-817
    @Test
    public void testAutoDatePPT() throws Exception {
        //decision was made in POI-52367 not to generate
        //autodate automatically.  For pptx, where value is stored,
        //value is extracted.  For ppt, however, no date is extracted.
        XMLResult result = getXML("testPPT_autodate.ppt");
        assertContains("<div class=\"slide-content\"><p>Now</p>", result.xml);
    }

    @Test
    public void testCommentAuthorship() throws Exception {
        XMLResult r = getXML("testPPT_comment.ppt");
        assertContains("<p class=\"slide-comment\"><b>Allison, Timothy B. (ATB)", r.xml);
    }

    @Test
    public void testMacros() throws Exception {
        Metadata minExpected = new Metadata();
        minExpected.addTrusted(TikaCoreProperties.TIKA_CONTENT.getName(), "Sub Embolden()");
        minExpected.addTrusted(TikaCoreProperties.TIKA_CONTENT.getName(), "Sub Italicize()");
        minExpected.add(HttpHeaders.CONTENT_TYPE, "text/x-vbasic");
        minExpected.add(TikaCoreProperties.EMBEDDED_RESOURCE_TYPE,
                TikaCoreProperties.EmbeddedResourceType.MACRO.toString());

        ParseContext parseContext = new ParseContext();
        OfficeParserConfig officeParserConfig = new OfficeParserConfig();
        officeParserConfig.setExtractMacros(true);
        parseContext.set(OfficeParserConfig.class, officeParserConfig);


        List<Metadata> metadataList = getRecursiveMetadata("testPPT_macros.ppt", parseContext);
        assertContainsAtLeast(minExpected, metadataList);
    }


    @Test
    public void testSkippingBadCompressedObj() throws Exception {
        //test file is from govdocs1: 258642.ppt
        //TIKA-2130
        XMLResult r = getXML("testPPT_skipBadCompressedObject.ppt");
        assertContains("NASA Human", r.xml);
        assertEquals(2, r.metadata
                .getValues(TikaCoreProperties.TIKA_META_EXCEPTION_WARNING).length);
        assertContains("incorrect data check",
                r.metadata.get(TikaCoreProperties.TIKA_META_EXCEPTION_WARNING));

        List<Metadata> metadataList = getRecursiveMetadata("testPPT_skipBadCompressedObject.ppt");
        assertEquals(2, metadataList.get(0)
                .getValues(TikaCoreProperties.TIKA_META_EXCEPTION_WARNING).length);
        assertContains("incorrect data check",
                metadataList.get(0).get(TikaCoreProperties.TIKA_META_EXCEPTION_WARNING));
    }

    @Test
    public void testEncrypted() throws Exception {
        assertThrows(EncryptedDocumentException.class, () -> {
            getXML("testPPT_protected_passtika.ppt");
        });
    }

    @Test
    public void testGroups() throws Exception {
        List<Metadata> metadataList = getRecursiveMetadata("testPPT_groups.ppt");
        //two pictures and the SummaryInformation thumbnail
        assertEquals(4, metadataList.size());
        String content = metadataList.get(0).get(TikaCoreProperties.TIKA_CONTENT);
        //this tests that we're ignoring text shapes at depth=0
        //i.e. POI has already included them in the slide's getTextParagraphs()
        assertContainsCount("Text box1", content, 1);


        //the WordArt and text box count tests will fail
        //if this content is available via getTextParagraphs() of the slide in POI
        //i.e. when POI is fixed, these tests will fail, and
        //we'll have to remove the workaround in HSLFExtractor's extractGroupText(...)
        assertContainsCount("WordArt1", content, 1);
        assertContainsCount("WordArt2", content, 1);
        assertContainsCount("Ungrouped text box", content, 1);//should only be 1
        assertContains("Text box2", content);
        assertContains("Text box3", content);
        assertContains("Text box4", content);
        assertContains("Text box5", content);

        //see below -- need to extract hyperlinks
        assertContains("tika", content);
        assertContains("MyTitle", content);

        String path1 = metadataList.get(1).get(TikaCoreProperties.EMBEDDED_RESOURCE_PATH);
        assertTrue(path1.contains("."), "embedded resource should have extension: " + path1);

        String path2 = metadataList.get(2).get(TikaCoreProperties.EMBEDDED_RESOURCE_PATH);
        assertTrue(path2.contains("."), "embedded resource should have extension: " + path2);

    }

    @Disabled("until we add smart text extraction")
    @Test
    public void testSmartArtText() throws Exception {
        String content = getXML("testPPT_groups.ppt").xml;
        assertContains("smart1", content);
    }

    @Disabled("until we fix hyperlink extraction from text boxes")
    @Test
    public void testHyperlinksInTextBoxes() throws Exception {
        String content = getXML("testPPT_groups.ppt").xml;
        assertContains("href=\"http://tika.apache.org", content);
    }

    @Test
    public void testEmbeddedXLSInOLEObject() throws Exception {
        List<Metadata> metadataList = getRecursiveMetadata("testPPT_oleWorkbook.ppt");
        //the workbook, its picture and the SummaryInformation thumbnail
        assertEquals(4, metadataList.size());
        Metadata xlsx = metadataList.get(1);
        assertContains("<h1>Sheet1</h1>", xlsx.get(TikaCoreProperties.TIKA_CONTENT));
        assertContains("<td>1</td>", xlsx.get(TikaCoreProperties.TIKA_CONTENT));
        assertEquals("application/vnd.openxmlformats-officedocument.spreadsheetml.sheet",
                xlsx.get(HttpHeaders.CONTENT_TYPE));

    }

    @Test
    public void testPptxPicturePageNumbersMultiSlide() throws Exception {
        // testPPT_embedded_two_slides.pptx references image4.png, image5.gif
        // and image6.png from BOTH slide1 and slide2 (other media parts in
        // /ppt/media/ are OLE-object preview thumbnails not referenced from
        // any slide).  Each slide-referenced image should carry
        // PAGE_NUMBERS=[1,2] and PAGE_NUMBER unset.
        List<String> slideReferencedImages = Arrays.asList(
                "/ppt/media/image4.png", "/ppt/media/image5.gif", "/ppt/media/image6.png");
        List<Metadata> metadataList =
                getRecursiveMetadata("testPPT_embedded_two_slides.pptx");
        int imagesChecked = 0;
        for (Metadata m : metadataList) {
            String path = m.get(TikaCoreProperties.INTERNAL_PATH);
            if (path == null || !slideReferencedImages.contains(path)) {
                continue;
            }
            assertArrayEquals(new int[]{1, 2},
                    m.getIntValues(TikaPagedText.PAGE_NUMBERS),
                    "image " + path + " should be tagged with both slide numbers");
            assertNull(m.get(TikaPagedText.PAGE_NUMBER),
                    "PAGE_NUMBER should be unset for multi-slide image: " + path);
            imagesChecked++;
        }
        assertEquals(3, imagesChecked,
                "expected three slide-referenced images in testPPT_embedded_two_slides.pptx");
    }

    @Test
    public void testPptxPicturePageNumbersSingleSlide() throws Exception {
        // testPPT_2imgs.pptx has all images on slide 1, so each picture
        // should carry PAGE_NUMBERS=[1] AND PAGE_NUMBER=1 (single-page
        // backwards-compatible convention).
        List<Metadata> metadataList = getRecursiveMetadata("testPPT_2imgs.pptx");
        int imagesChecked = 0;
        for (Metadata m : metadataList) {
            String path = m.get(TikaCoreProperties.INTERNAL_PATH);
            if (path == null || !path.startsWith("/ppt/media/image")) {
                continue;
            }
            assertArrayEquals(new int[]{1},
                    m.getIntValues(TikaPagedText.PAGE_NUMBERS),
                    "image " + path + " should report slide 1");
            assertEquals("1", m.get(TikaPagedText.PAGE_NUMBER),
                    "PAGE_NUMBER should equal 1 for single-slide image: " + path);
            imagesChecked++;
        }
        assertTrue(imagesChecked > 0, "expected at least one embedded image");
    }

    @Test
    public void testOleObjectCapRaised() {
        HSLFExtractor.raiseOleObjectLength();
        assertTrue(ExOleObjStg.getMaxRecordLength() >= HSLFExtractor.MAX_OLE_OBJECT_LENGTH);
    }

    // an object over the cap is recorded and skipped; it used to end the loop
    @Test
    public void testOleObjectOverCapKeepsLaterObjects() throws Exception {
        byte[] big = xls("big", 2_000);
        byte[] small = xls("small", 1);
        ByteArrayOutputStream ppt = new ByteArrayOutputStream();
        try (HSLFSlideShow ss = new HSLFSlideShow()) {
            ss.createSlide();
            ss.addEmbed(new POIFSFileSystem(new ByteArrayInputStream(big)));
            ss.addEmbed(new POIFSFileSystem(new ByteArrayInputStream(small)));
            ss.write(ppt);
        }
        HSLFExtractor.raiseOleObjectLength();
        int cap = ExOleObjStg.getMaxRecordLength();
        ExOleObjStg.setMaxRecordLength((big.length + small.length) / 2);
        List<Metadata> metadataList;
        try (TikaInputStream tis = TikaInputStream.get(ppt.toByteArray())) {
            metadataList = getRecursiveMetadata(tis, true);
        } finally {
            ExOleObjStg.setMaxRecordLength(cap);
        }
        List<Metadata> xls = metadataList.stream()
                .filter(m -> "application/vnd.ms-excel".equals(m.get(HttpHeaders.CONTENT_TYPE)))
                .toList();
        assertEquals(1, xls.size());
        assertContains("small0", xls.get(0).get(TikaCoreProperties.TIKA_CONTENT));
        assertContains("exceeds maximum allowed",
                metadataList.get(0).get(TikaCoreProperties.TIKA_META_EXCEPTION_WARNING));
    }

    private static byte[] xls(String text, int rows) throws Exception {
        try (HSSFWorkbook wb = new HSSFWorkbook();
                ByteArrayOutputStream bos = new ByteArrayOutputStream()) {
            HSSFSheet sheet = wb.createSheet();
            for (int r = 0; r < rows; r++) {
                sheet.createRow(r).createCell(0).setCellValue(text + r);
            }
            wb.write(bos);
            return bos.toByteArray();
        }
    }

    //TIKA-5072 a hyperlinked run keeps its superscript
    @Test
    public void testSuperscriptInHyperlink() throws Exception {
        ByteArrayOutputStream ppt = new ByteArrayOutputStream();
        try (HSLFSlideShow ss = new HSLFSlideShow()) {
            HSLFSlide slide = ss.createSlide();
            HSLFTextBox box = slide.createTextBox();
            box.setText("See note");
            HSLFTextRun ref = box.appendText("1", false);
            ref.setSuperscript(30);
            ref.createHyperlink().linkToUrl("https://tika.apache.org/");
            ss.write(ppt);
        }
        String xml;
        try (TikaInputStream tis = TikaInputStream.get(ppt.toByteArray())) {
            xml = getRecursiveMetadata(tis, true).get(0).get(TikaCoreProperties.TIKA_CONTENT);
        }
        assertContains("See note<a href=\"https://tika.apache.org/\"><sup>1</sup></a>", xml);
    }
}
