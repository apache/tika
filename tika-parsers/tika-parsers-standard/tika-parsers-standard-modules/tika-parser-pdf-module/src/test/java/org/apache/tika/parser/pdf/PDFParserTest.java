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
package org.apache.tika.parser.pdf;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.logging.Level;
import java.util.logging.Logger;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import org.apache.commons.io.IOUtils;
import org.apache.pdfbox.pdmodel.PDDocument;
import org.apache.pdfbox.pdmodel.PDPage;
import org.apache.pdfbox.pdmodel.PDPageContentStream;
import org.apache.pdfbox.pdmodel.common.PDRectangle;
import org.apache.pdfbox.pdmodel.font.PDType1Font;
import org.apache.pdfbox.pdmodel.font.Standard14Fonts;
import org.apache.pdfbox.pdmodel.interactive.documentnavigation.outline.PDDocumentOutline;
import org.apache.pdfbox.pdmodel.interactive.documentnavigation.outline.PDOutlineItem;
import org.apache.pdfbox.pdmodel.interactive.documentnavigation.outline.PDOutlineNode;
import org.apache.pdfbox.util.Matrix;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Disabled;
import org.junit.jupiter.api.Test;
import org.xml.sax.ContentHandler;
import org.xml.sax.SAXException;

import org.apache.tika.Tika;
import org.apache.tika.TikaTest;
import org.apache.tika.config.loader.TikaLoader;
import org.apache.tika.exception.AccessPermissionException;
import org.apache.tika.exception.EncryptedDocumentException;
import org.apache.tika.exception.TikaException;
import org.apache.tika.exception.TikaTimeoutException;
import org.apache.tika.extractor.DocumentSelector;
import org.apache.tika.io.TikaInputStream;
import org.apache.tika.metadata.Font;
import org.apache.tika.metadata.HttpHeaders;
import org.apache.tika.metadata.Metadata;
import org.apache.tika.metadata.PDF;
import org.apache.tika.metadata.PagedText;
import org.apache.tika.metadata.TIFF;
import org.apache.tika.metadata.TikaCoreProperties;
import org.apache.tika.metadata.TikaPagedText;
import org.apache.tika.metadata.XMP;
import org.apache.tika.metadata.XMPDC;
import org.apache.tika.metadata.XMPMM;
import org.apache.tika.metadata.XMPPDF;
import org.apache.tika.mime.MediaType;
import org.apache.tika.parser.AutoDetectParser;
import org.apache.tika.parser.AutoDetectParserConfig;
import org.apache.tika.parser.CompositeParser;
import org.apache.tika.parser.MetadataOnlyParse;
import org.apache.tika.parser.ParseContext;
import org.apache.tika.parser.Parser;
import org.apache.tika.parser.PasswordProvider;
import org.apache.tika.parser.enricher.CompositeContentEnricher;
import org.apache.tika.parser.enricher.ContentEnricher;
import org.apache.tika.parser.enricher.ContentEnrichers;
import org.apache.tika.parser.enricher.TextRecognizer;
import org.apache.tika.parser.enricher.TextRecognizerSelection;
import org.apache.tika.parser.hook.ParseHook;
import org.apache.tika.parser.hook.ParseHooks;
import org.apache.tika.parser.inference.InputKind;
import org.apache.tika.parser.pages.PagesConfig;
import org.apache.tika.parser.pages.TextPolicy;
import org.apache.tika.renderer.ImageFormat;
import org.apache.tika.renderer.RenderingTracker;
import org.apache.tika.sax.BodyContentHandler;
import org.apache.tika.sax.ContentHandlerDecorator;
import org.apache.tika.sax.ToXMLContentHandler;
import org.apache.tika.sax.XHTMLContentHandler;
import org.apache.tika.utils.XMLReaderUtils;

/**
 * Test case for parsing pdf files.
 */
public class PDFParserTest extends TikaTest {

    public static Level PDFBOX_LOG_LEVEL = Level.INFO;

    @BeforeAll
    public static void setup() {
        //remember default logging level, but turn off for PDFParserTest
        PDFBOX_LOG_LEVEL = Logger.getLogger("org.apache.pdfbox").getLevel();
        Logger.getLogger("org.apache.pdfbox").setLevel(Level.OFF);
    }

    @AfterAll
    public static void tearDown() {
        //return to regular logging level
        Logger.getLogger("org.apache.pdfbox").setLevel(PDFBOX_LOG_LEVEL);
    }

    private static int substringCount(String needle, String haystack) {
        int upto = -1;
        int count = 0;
        while (true) {
            final int next = haystack.indexOf(needle, upto);
            if (next == -1) {
                break;
            }
            count++;
            upto = next + 1;
        }

        return count;
    }

    @Test
    public void testPdfParsing() throws Exception {

        XMLResult r = getXML("testPDF.pdf");
        Metadata metadata = r.metadata;
        String xml = r.xml;
        assertEquals("application/pdf", metadata.get(HttpHeaders.CONTENT_TYPE));
        assertEquals("Bertrand Delacr\u00e9taz", metadata.get(TikaCoreProperties.CREATOR));
        assertEquals("Firefox", metadata.get(TikaCoreProperties.CREATOR_TOOL));
        assertEquals("Apache Tika - Apache Tika", metadata.get(TikaCoreProperties.TITLE));

        // Can't reliably test dates yet - see TIKA-451
//        assertEquals("Sat Sep 15 10:02:31 BST 2007", metadata.get(Metadata.CREATION_DATE));
//        assertEquals("Sat Sep 15 10:02:31 BST 2007", metadata.get(Metadata.LAST_MODIFIED));

        assertContains("Apache Tika", xml);
        assertContains("Tika - Content Analysis Toolkit", xml);
        assertContains("incubator", xml);
        assertContains("Apache Software Foundation", xml);
        // testing how the end of one paragraph is separated from start of the next one
        assertTrue(!xml.contains("ToolkitApache"), "should have word boundary after headline");
        assertTrue(!xml.contains("libraries.Apache"),
                "should have word boundary between paragraphs");
    }

    @Test
    public void testFontNameExtraction() throws Exception {
        PDFParserConfig config = new PDFParserConfig();
        config.setExtractFontNames(true);
        ParseContext pc = new ParseContext();
        pc.set(PDFParserConfig.class, config);
        XMLResult r = getXML("testPDFVarious.pdf", pc);
        assertContains("ABCDEE+Calibri", r.metadata.get(Font.FONT_NAME));
    }

    @Test
    public void testGarbageBeforeHeader() throws Exception {
        Metadata metadata = getXML("testPDF_garbageBeforeHeader.pdf").metadata;
        assertEquals("application/pdf", metadata.get(Metadata.CONTENT_TYPE));
    }
    
    @Test
    public void testPdfParsingMetadataOnly() throws Exception {
    
        Metadata metadata = getXML("testPDF.pdf").metadata;
        assertEquals("application/pdf", metadata.get(HttpHeaders.CONTENT_TYPE));
        assertEquals("Bertrand Delacr\u00e9taz", metadata.get(TikaCoreProperties.CREATOR));
        assertEquals("Firefox", metadata.get(TikaCoreProperties.CREATOR_TOOL));
        assertEquals("Apache Tika - Apache Tika", metadata.get(TikaCoreProperties.TITLE));
    }

    @Test
    public void testCustomMetadataInPDDocInfo() throws Exception {

        XMLResult r = getXML("testPDF-custommetadata.pdf");
        Metadata metadata = r.metadata;
        assertEquals("application/pdf", metadata.get(HttpHeaders.CONTENT_TYPE));
        assertEquals("Document author", metadata.get(TikaCoreProperties.CREATOR));
        assertEquals("Document title", metadata.get(TikaCoreProperties.TITLE));

        assertEquals("Custom Value", metadata.get(PDF.PDF_DOC_INFO_CUSTOM_PREFIX + "Custom Property"));

        assertEquals("Array Entry 1", metadata.get(PDF.PDF_DOC_INFO_CUSTOM_PREFIX + "Custom Array"));
        assertEquals(2, metadata.getValues(PDF.PDF_DOC_INFO_CUSTOM_PREFIX + "Custom Array").length);
        assertEquals("Array Entry 1", metadata.getValues(PDF.PDF_DOC_INFO_CUSTOM_PREFIX + "Custom Array")[0]);
        assertEquals("Array Entry 2", metadata.getValues(PDF.PDF_DOC_INFO_CUSTOM_PREFIX + "Custom Array")[1]);

        assertContains("Hello World!", r.xml);
    }

    /**
     * PDFs can be "protected" with the default password. This means
     * they're encrypted (potentially both text and metadata),
     * but we can decrypt them easily.
     */
    @Test
    public void testProtectedPDF() throws Exception {
        XMLResult r = getXML("testPDF_protected.pdf");
        Metadata metadata = r.metadata;
        assertEquals("true", metadata.get("pdf:encrypted"));
        assertEquals("application/pdf", metadata.get(HttpHeaders.CONTENT_TYPE));
        assertEquals("The Bank of England", metadata.get(TikaCoreProperties.CREATOR));
        assertEquals("Speeches by Andrew G Haldane",
                metadata.get(TikaCoreProperties.SUBJECT));
        assertEquals(
                "Rethinking the Financial Network, Speech by Andrew G Haldane, " +
                        "Executive Director, Financial Stability " +
                        "delivered at the Financial Student " +
                        "Association, Amsterdam on 28 April 2009",
                metadata.get(TikaCoreProperties.TITLE));

        assertContains("RETHINKING THE FINANCIAL NETWORK", r.xml);
        assertContains("On 16 November 2002", r.xml);
        assertContains("In many important respects", r.xml);


        // Try again with an explicit empty password
        ParseContext context = new ParseContext();
        context.set(PasswordProvider.class, new PasswordProvider() {
            public String getPassword(Metadata metadata) {
                return "";
            }
        });
        r = getXML("testPDF_protected.pdf", context);
        metadata = r.metadata;
        assertEquals("true", metadata.get("pdf:encrypted"));

        assertEquals("application/pdf", metadata.get(HttpHeaders.CONTENT_TYPE));
        assertEquals("The Bank of England", metadata.get(TikaCoreProperties.CREATOR));
        assertEquals("Speeches by Andrew G Haldane", metadata.get(TikaCoreProperties.SUBJECT));
        assertEquals(
                "Rethinking the Financial Network, Speech by Andrew G Haldane, " +
                        "Executive Director, Financial Stability delivered at the " +
                        "Financial Student Association, Amsterdam on 28 April 2009",
                metadata.get(TikaCoreProperties.TITLE));

        assertContains("RETHINKING THE FINANCIAL NETWORK", r.xml);
        assertContains("On 16 November 2002", r.xml);
        assertContains("In many important respects", r.xml);

        //now test wrong password
        context.set(PasswordProvider.class, new PasswordProvider() {
            public String getPassword(Metadata metadata) {
                return "WRONG!!!!";
            }
        });

        boolean ex = false;
        ContentHandler handler = new BodyContentHandler();
        metadata = new Metadata();
        try (TikaInputStream tis = getResourceAsStream("/test-documents/testPDF_protected.pdf")) {
            AUTO_DETECT_PARSER.parse(tis, handler, metadata, context);
        } catch (EncryptedDocumentException e) {
            ex = true;
        }
        assertTrue(ex, "encryption exception");
        assertEquals("application/pdf", metadata.get(HttpHeaders.CONTENT_TYPE));
        assertEquals("true", metadata.get("pdf:encrypted"));
        //pdf:encrypted, X-Parsed-By and Content-Type
        assertEquals(9, metadata.names().length, "very little metadata should be parsed");
        assertEquals(0, handler.toString().length());
    }

    /**
     * Two floating text boxes side by side. Word's structure tree lists them in the order
     * they are anchored, right box first, so with tags each box comes out whole in that
     * order; the stripper alone happens to draw the left box first.
     */
    @Test
    public void testTwoTextBoxes() throws Exception {
        String content;
        try (TikaInputStream tis = getResourceAsStream(
                "/test-documents/testPDFTwoTextBoxes.pdf")) {
            content = getText(tis, AUTO_DETECT_PARSER);
        }
        content = content.replaceAll("\\s+", " ");
        assertContains("Left column line 1 Left column line 2", content);
        assertContains("Right column line 1 Right column line 2", content);

        ParseContext context = new ParseContext();
        PDFParserConfig config = new PDFParserConfig();
        config.getMarkedContent().setStrategy(MarkedContentConfig.Strategy.NONE);
        context.set(PDFParserConfig.class, config);
        content = getText("testPDFTwoTextBoxes.pdf", new Metadata(), context);
        content = content.replaceAll("\\s+", " ");
        assertContains(
                "Left column line 1 Left column line 2 Right column line 1 Right column line 2",
                content);
    }

    @Test
    public void testVarious() throws Exception {
        Metadata metadata = new Metadata();
        String content;
        try (TikaInputStream tis = getResourceAsStream("/test-documents/testPDFVarious.pdf")) {
            content = getText(tis, AUTO_DETECT_PARSER, metadata);
        }
        //content = content.replaceAll("\\s+"," ");
        assertContains("Footnote appears here", content);
        assertContains("This is a footnote.", content);
        assertContains("This is the header text.", content);
        assertContains("This is the footer text.", content);
        assertContains("Here is a text box", content);
        assertContains("Bold", content);
        assertContains("italic", content);
        assertContains("underline", content);
        assertContains("superscript", content);
        assertContains("subscript", content);
        assertContains("Here is a citation:", content);
        assertContains("Figure 1 This is a caption for Figure 1", content);
        assertContains("(Kramer)", content);
        assertContains("Row 1 Col 1 Row 1 Col 2 Row 1 Col 3 Row " +
                        "2 Col 1 Row 2 Col 2 Row 2 Col 3",
                content.replaceAll("\\s+", " "));
        assertContains("Row 1 column 1 Row 2 column 1 Row 1 column 2 Row 2 column 2",
                content.replaceAll("\\s+", " "));
        assertContains("This is a hyperlink", content);
        assertContains("Here is a list:", content);
        for (int row = 1; row <= 3; row++) {
            //assertContains("·\tBullet " + row, content);
            //assertContains("\u00b7\tBullet " + row, content);
            assertContains("Bullet " + row, content);
        }
        assertContains("Here is a numbered list:", content);
        for (int row = 1; row <= 3; row++) {
            //assertContains(row + ")\tNumber bullet " + row, content);
            assertContains(row + ") Number bullet " + row, content);
        }

        for (int row = 1; row <= 2; row++) {
            for (int col = 1; col <= 3; col++) {
                assertContains("Row " + row + " Col " + col, content);
            }
        }

        assertContains("Keyword1 Keyword2", content);
        assertContains("Keyword1 Keyword2", metadata.get(TikaCoreProperties.SUBJECT));

        assertContains("Subject is here", content);
        assertContains("Subject is here",
                Arrays.asList(metadata.getValues(TikaCoreProperties.SUBJECT)));

        assertContains("Suddenly some Japanese text:", content);
        // Special version of (GHQ)
        assertContains("\uff08\uff27\uff28\uff31\uff09", content);
        // 6 other characters
        assertContains("\u30be\u30eb\u30b2\u3068\u5c3e" +
                        "\u5d0e\u3001\u6de1\u3005\u3068\u6700\u671f",
                content);

        assertContains("And then some Gothic text:", content);
        // TODO: I saved the word doc as a PDF, but that
        // process somehow, apparently lost the gothic
        // chars, so we cannot test this here:
        //assertContains("\uD800\uDF32\uD800\uDF3f\uD800\uDF44
        // \uD800\uDF39\uD800\uDF43\uD800\uDF3A", content);
    }

    @Test
    public void testAnnotations() throws Exception {
        String content;
        try (TikaInputStream tis = getResourceAsStream("/test-documents/testAnnotations.pdf")) {
            content = getText(tis, AUTO_DETECT_PARSER);
        }
        content = content.replaceAll("[\\s\u00a0]+", " ");
        assertContains("Here is some text", content);
        assertContains("Here is a comment", content);

        // Test w/ annotation text disabled:
        PDFParser pdfParser = new PDFParser();
        pdfParser.getPDFParserConfig().setExtractAnnotationText(false);
        try (TikaInputStream tis = getResourceAsStream("/test-documents/testAnnotations.pdf")) {
            content = getText(tis, pdfParser);
        }
        content = content.replaceAll("[\\s\u00a0]+", " ");
        assertContains("Here is some text", content);
        assertEquals(-1, content.indexOf("Here is a comment"));

        // annotation text disabled through parsecontext
        ParseContext context = new ParseContext();
        PDFParserConfig config = new PDFParserConfig();
        config.setExtractAnnotationText(false);
        context.set(PDFParserConfig.class, config);
        try (TikaInputStream tis = getResourceAsStream("/test-documents/testAnnotations.pdf")) {
            content = getText(tis, AUTO_DETECT_PARSER, context);
        }
        content = content.replaceAll("[\\s\u00a0]+", " ");
        assertContains("Here is some text", content);
        assertEquals(-1, content.indexOf("Here is a comment"));


        // TIKA-738: make sure no extra </p> tags
        String xml = getXML("testAnnotations.pdf").xml;
        assertEquals(substringCount("<p>", xml), substringCount("</p>", xml));
    }

    // TIKA-981
    @Test
    public void testPopupAnnotation() throws Exception {
        XMLResult r = getXML("testPopupAnnotation.pdf");
        assertContains("this is the note", r.xml);
        assertContains("igalsh", r.xml);
    }

    // TIKA-4622 / PDFBOX-6145 make sure that annotations aren't missed if no page content stream.
    // testLinkAnnotationsButNoContents.pdf = Page 5 of file OLECK2R2YDFFW2RBVX5OBYR2DBLJRJPW.
    // file testPDFFileEmbInAnnotation_noContents.pdf doesn't fail properly with
    // initial PDFBOX-6145 change because file attachments are done separately.
    @Test
    public void testAnnotationNoContents() throws Exception {
        XMLResult r = getXML("testLinkAnnotationsButNoContents.pdf");
        assertContains("www.ScottsdaleAZ.gov/bldgresources/forms.asp", r.xml);
    }

    @Test
    public void testEmbeddedPDFs() throws Exception {
        List<Metadata> metadataList = getRecursiveMetadata("testPDFPackage.pdf");
        assertEquals(3, metadataList.size());
        assertEquals("true", metadataList.get(0).get(PDF.HAS_COLLECTION));
        assertContains("Adobe recommends using Adobe Reader ",
                metadataList.get(0).get(TikaCoreProperties.TIKA_CONTENT));
        assertContains("<p>PDF1", metadataList.get(1).get(TikaCoreProperties.TIKA_CONTENT));
        assertContains("<p>PDF2", metadataList.get(2).get(TikaCoreProperties.TIKA_CONTENT));
    }

    @Test
    public void testPageNumber() throws Exception {
        final XMLResult result = getXML("testPageNumber.pdf");
        final String content = result.xml.replaceAll("\\s+", "");
        assertContains("<p>1</p>", content);
    }

    /**
     * Test to ensure that Links are extracted from the text
     * <p/>
     * Note - the PDF contains the text "This is a hyperlink" which
     * a hyperlink annotation, linking to the tika site, on it. This
     * test will need updating when we're able to apply the annotation
     * to the text itself, rather than following on afterwards as now
     */
    @Test
    public void testLinks() throws Exception {
        final XMLResult result = getXML("testPDFVarious.pdf");
        assertContains("<div class=\"annotation\"><a href=\"http://tika.apache.org/\">" +
                "http://tika.apache.org/</a></div>", result.xml);
    }

    @Test
    public void testDisableAutoSpace() throws Exception {
        PDFParser parser = new PDFParser();
        parser.getPDFParserConfig().setEnableAutoSpace(false);
        XMLResult r = getXML("testExtraSpaces.pdf", parser);

        String content = r.xml.replaceAll("[\\s\u00a0]+", " ");
        // Text is correct when autoSpace is off:
        assertContains("Here is some formatted text", content);

        parser.getPDFParserConfig().setEnableAutoSpace(true);
        r = getXML("testExtraSpaces.pdf", parser);
        content = r.xml.replaceAll("[\\s\u00a0]+", " ");
        // Text is correct when autoSpace is off:

        // Text has extra spaces when autoSpace is on
        assertEquals(-1, content.indexOf("Here is some formatted text"));

        //now try with autodetect
        ParseContext context = new ParseContext();
        PDFParserConfig config = new PDFParserConfig();
        context.set(PDFParserConfig.class, config);
        //default is true
        r = getXML("testExtraSpaces.pdf", context);
        content = r.xml.replaceAll("[\\s\u00a0]+", " ");
        // Text has extra spaces when autoSpace is on
        assertEquals(-1, content.indexOf("Here is some formatted text"));

        config.setEnableAutoSpace(false);
        r = getXML("testExtraSpaces.pdf", parser, context);
        content = r.xml.replaceAll("[\\s\u00a0]+", " ");

        // Text is correct when autoSpace is off:
        assertContains("Here is some formatted text", content);

    }

    @Test
    public void testDuplicateOverlappingText() throws Exception {
        PDFParser parser = new PDFParser();
        // Default is false (keep overlapping text):
        XMLResult r = getXML("testOverlappingText.pdf", parser);
        assertContains("Text the first timeText the second time", r.xml);

        parser.getPDFParserConfig().setSuppressDuplicateOverlappingText(true);
        r = getXML("testOverlappingText.pdf", parser);
        // "Text the first" was dedup'd:
        assertContains("Text the first timesecond time", r.xml);

        //now try with autodetect
        ParseContext context = new ParseContext();
        PDFParserConfig config = new PDFParserConfig();
        context.set(PDFParserConfig.class, config);
        r = getXML("testOverlappingText.pdf", context);
        // Default is false (keep overlapping text):
        assertContains("Text the first timeText the second time", r.xml);

        config.setSuppressDuplicateOverlappingText(true);
        r = getXML("testOverlappingText.pdf", context);
        // "Text the first" was dedup'd:
        assertContains("Text the first timesecond time", r.xml);

    }

    @Test
    public void testIgnoreContentStreamSpaceGlyphs() throws Exception {
        PDFParser parser = new PDFParser();
        // Default is false (keep spaces, don't sort):
        XMLResult r = getXML("testContentStreamSpaceGlyphs.pdf", parser);
        assertContains("(                                      )overlap", r.xml);

        parser.getPDFParserConfig().setIgnoreContentStreamSpaceGlyphs(true);
        r = getXML("testContentStreamSpaceGlyphs.pdf", parser);
        assertContains("( )overlap", r.xml);
        parser.getPDFParserConfig().setSortByPosition(true);
        r = getXML("testContentStreamSpaceGlyphs.pdf", parser);
        assertContains("( overlap )", r.xml);

        //now try with autodetect
        ParseContext context = new ParseContext();
        PDFParserConfig config = new PDFParserConfig();
        context.set(PDFParserConfig.class, config);
        r = getXML("testContentStreamSpaceGlyphs.pdf", context);
        // Default is false (keep spaces, don't sort):
        assertContains("(                                      )overlap", r.xml);

        config.setIgnoreContentStreamSpaceGlyphs(true);
        r = getXML("testContentStreamSpaceGlyphs.pdf", context);
        assertContains("( )overlap", r.xml);
        config.setSortByPosition(true);
        r = getXML("testContentStreamSpaceGlyphs.pdf", context);
        assertContains("( overlap )", r.xml);
    }

    @Test
    public void testSortByPosition() throws Exception {
        PDFParser parser = new PDFParser();
        parser.getPDFParserConfig().setEnableAutoSpace(false);
        // sorting reorders the stripper's lines; the tree would keep the boxes apart
        parser.getPDFParserConfig().getMarkedContent()
                .setStrategy(MarkedContentConfig.Strategy.NONE);
        TikaInputStream tis = getResourceAsStream("/test-documents/testPDFTwoTextBoxes.pdf");
        // Default is false (do not sort):
        String content = getText(tis, parser);
        content = content.replaceAll("\\s+", " ");
        assertContains(
                "Left column line 1 Left column line 2 Right column line 1 Right column line 2",
                content);

        parser.getPDFParserConfig().setSortByPosition(true);
        tis = getResourceAsStream("/test-documents/testPDFTwoTextBoxes.pdf");
        content = getText(tis, parser);
        content = content.replaceAll("\\s+", " ");
        // Column text is now interleaved:
        assertContains(
                "Left column line 1 Right column line 1 Left colu mn line 2 Right column line 2",
                content);

        //now try setting autodetect via parsecontext
        ParseContext context = new ParseContext();
        PDFParserConfig config = new PDFParserConfig();
        config.getMarkedContent().setStrategy(MarkedContentConfig.Strategy.NONE);
        context.set(PDFParserConfig.class, config);
        // Default is false (do not sort):
        content = getText("testPDFTwoTextBoxes.pdf", new Metadata(), context);
        content = content.replaceAll("\\s+", " ");
        assertContains(
                "Left column line 1 Left column line 2 Right column line 1 Right column line 2",
                content);

        config.setSortByPosition(true);
        context.set(PDFParserConfig.class, config);
        content = getText("testPDFTwoTextBoxes.pdf", new Metadata(), context);
        content = content.replaceAll("\\s+", " ");
        // Column text is now interleaved:
        assertContains(
                "Left column line 1 Right column line 1 Left colu mn line 2 Right column line 2",
                content);

    }

    // TIKA-1035
    @Test
    public void testBookmarks() throws Exception {
        String xml = getXML("testPDF_bookmarks.pdf").xml;
        int i = xml.indexOf("Denmark bookmark is here");
        int j = xml.indexOf("</body>");
        assertTrue(i != -1);
        assertTrue(j != -1);
        assertTrue(i < j);
    }

    /** A wide outline (a transcript's word index) is written whole; past the budget the cut is recorded. */
    @Test
    public void testWideBookmarksAndTheBudget() throws Exception {
        for (int n : new int[]{12000, 100500}) {
            try (PDDocument doc = new PDDocument()) {
                doc.addPage(new PDPage(PDRectangle.LETTER));
                PDDocumentOutline outline = new PDDocumentOutline();
                doc.getDocumentCatalog().setDocumentOutline(outline);
                for (int i = 0; i < n / 4; i++) {
                    PDOutlineItem word = new PDOutlineItem();
                    word.setTitle("word" + i);
                    outline.addLast(word);
                    for (int j = 0; j < 3; j++) {
                        PDOutlineItem ref = new PDOutlineItem();
                        ref.setTitle("ref" + i + "-" + j);
                        word.addLast(ref);
                    }
                }
                ByteArrayOutputStream bos = new ByteArrayOutputStream();
                doc.save(bos);
                Metadata metadata = new Metadata();
                String xml;
                try (TikaInputStream tis = TikaInputStream.get(bos.toByteArray())) {
                    ToXMLContentHandler handler = new ToXMLContentHandler();
                    new PDFParser().parse(tis, handler, metadata, new ParseContext());
                    xml = handler.toString();
                }
                int items = xml.split("<li>").length - 1;
                String warn = String.join(" ", metadata.getValues(TikaCoreProperties.TIKA_META_EXCEPTION_WARNING));
                if (n <= 100000) {
                    assertEquals(n, items, "every item written");
                    assertFalse(warn.contains("bookmark outline truncated"), warn);
                } else {
                    assertEquals(100000, items, "cut at the budget");
                    assertContains("bookmark outline truncated at 100000 items", warn);
                }
            }
        }
    }

    /**
     * An outline as deep as the item budget allows, each item the only child of the last,
     * on a thread with a stack a quarter of the default: every title is written, lists nest
     * within the XML limit, and a cycle ends the walk.
     */
    @Test
    public void testDeepAndCyclicBookmarks() throws Exception {
        try (PDDocument doc = new PDDocument()) {
            doc.addPage(new PDPage(PDRectangle.LETTER));
            PDDocumentOutline outline = new PDDocumentOutline();
            doc.getDocumentCatalog().setDocumentOutline(outline);
            PDOutlineNode parent = outline;
            PDOutlineItem first = null;
            for (int i = 0; i < 9000; i++) {
                PDOutlineItem item = new PDOutlineItem();
                item.setTitle("Level " + i);
                parent.addLast(item);
                if (first == null) {
                    first = item;
                }
                parent = item;
            }
            // the deepest item's child is the first: a cycle
            parent.addLast(first);
            ByteArrayOutputStream bos = new ByteArrayOutputStream();
            doc.save(bos);

            String[] xml = new String[1];
            Throwable[] failure = new Throwable[1];
            Thread thread = new Thread(null, () -> {
                try (TikaInputStream tis = TikaInputStream.get(bos.toByteArray())) {
                    ToXMLContentHandler handler = new ToXMLContentHandler();
                    new PDFParser().parse(tis, handler, new Metadata(), new ParseContext());
                    xml[0] = handler.toString();
                } catch (Throwable t) {
                    failure[0] = t;
                }
            }, "bookmarks", 256 * 1024);
            thread.start();
            thread.join();
            assertNull(failure[0], String.valueOf(failure[0]));
            assertContains("<li>Level 0</li>", xml[0]);
            assertContains("<li>Level 8999</li>", xml[0]);
            assertEquals(9000, xml[0].split("<li>Level ").length - 1);
            int depth = 0;
            int deepest = 0;
            for (int i = xml[0].indexOf("<body>"); i >= 0 && i < xml[0].length(); i++) {
                if (xml[0].startsWith("<ul>", i)) {
                    deepest = Math.max(deepest, ++depth);
                } else if (xml[0].startsWith("</ul>", i)) {
                    depth--;
                }
            }
            assertEquals(0, depth);
            assertEquals(50, deepest);
        }
    }

    // TIKA-2303
    @Test
    public void testTurningOffBookmarks() throws Exception {
        PDFParserConfig config = new PDFParserConfig();
        config.setExtractBookmarksText(false);
        ParseContext parseContext = new ParseContext();
        parseContext.set(PDFParserConfig.class, config);
        String xml = getXML("testPDF_bookmarks.pdf", parseContext).xml;
        assertNotContained("Denmark bookmark is here", xml);
    }


    // TIKA-973
    //commented out until test documents that are unambiguously
    //consistent with Apache License v2.0 are contributed.
    //TODO: add back test for AcroForm extraction; test document should include
    //recursive forms
/*    public void testAcroForm() throws Exception{
       Parser p = new AutoDetectParser();
       ParseContext context = new ParseContext();
       InputStream stream = getResourceAsStream("/test-documents/testPDF_acroForm1.pdf");
       String txt = getText(stream, p, context);
       stream.close();

       //simple first level form contents
       assertContains("to: John Doe", txt);
       //checkbox
       assertContains("xpackaging: Yes", txt);
       
       //this guarantees that the form processor
       //worked recursively at least once...i.e. it didn't just
       //take the first form
       stream = getResourceAsStream("/test-documents/testPDF_acroForm2.pdf");
       txt = getText(stream, p, context);
       stream.close();
       assertContains("123 Main St.", txt);
       
       
       //now test with nonsequential parser
       PDFParserConfig config = new PDFParserConfig();
       config.setUseNonSequentialParser(true);
       context.set(PDFParserConfig.class, config);
       stream = getResourceAsStream("/test-documents/testPDF_acroForm1.pdf");
       txt = getText(stream, p, context);
       stream.close();
       
       //simple first level form contents
       assertContains("to: John Doe", txt);
       //checkbox
       assertContains("xpackaging: Yes", txt);
       
       //this guarantees that the form processor
       //worked recursively at least once...i.e. it didn't just
       //take the first form
       stream = getResourceAsStream("/test-documents/testPDF_acroForm2.pdf");
       txt = getText(stream, p, context);
       assertContains("123 Main St.", txt);
       stream.close();     
    }
*/

    //TIKA-1226
    @Test
    public void testSignatureInAcroForm() throws Exception {
        XMLResult result = getXML("testPDF_acroform3.pdf");
        Metadata m = result.metadata;
        assertEquals("true", m.get(PDF.HAS_XMP));
        assertEquals("true", m.get(PDF.HAS_ACROFORM_FIELDS));
        assertEquals("false", m.get(PDF.HAS_XFA));
        assertEquals("true", m.get(PDF.HAS_SIGNATURE_FIELDS));
        assertNull(m.get(TikaCoreProperties.HAS_SIGNATURE));
        assertContains("<li>aTextField: TIKA-1226</li>", result.xml);
    }

    //TIKA-4756
    @Test
    public void testUnsignedSignatureField() throws Exception {
        // PDF has an AcroForm with /SigFlags 1 and a /Sig type field, but no actual signature value.
        // Should detect the signature field but not report hasSignature.
        Metadata m = getXML("testPDF_sigflags.pdf").metadata;
        assertEquals("true", m.get(PDF.HAS_ACROFORM_FIELDS));
        assertEquals("true", m.get(PDF.HAS_SIGNATURE_FIELDS));
        assertNull(m.get(TikaCoreProperties.HAS_SIGNATURE));
    }

    @Test
    public void testSingleCloseDoc() throws Exception {
        //TIKA-1341
        Metadata m = new Metadata();
        ParseContext c = new ParseContext();
        ContentHandler h = new EventCountingHandler();
        try (TikaInputStream tis = getResourceAsStream("/test-documents/testPDFTripleLangTitle.pdf")) {
            AUTO_DETECT_PARSER.parse(tis, h, m, c);
        }
        assertEquals(1, ((EventCountingHandler) h).getEndDocument());
    }

    @Test
    public void testVersions() throws Exception {

        Map<String, String> dcFormat = new HashMap<>();
        dcFormat.put("4.x", "application/pdf; version=1.3");
        dcFormat.put("5.x", "application/pdf; version=1.4");
        dcFormat.put("6.x", "application/pdf; version=1.5");
        dcFormat.put("7.x", "application/pdf; version=1.6");
        dcFormat.put("8.x", "application/pdf; version=1.7");
        dcFormat.put("9.x", "application/pdf; version=1.7");
        dcFormat.put("10.x", "application/pdf; version=1.7");
        dcFormat.put("11.x.PDFA-1b", "application/pdf; version=1.7");

        Map<String, String> pdfVersions = new HashMap<>();
        pdfVersions.put("4.x", "1.3");
        pdfVersions.put("5.x", "1.4");
        pdfVersions.put("6.x", "1.5");
        pdfVersions.put("7.x", "1.6");
        pdfVersions.put("8.x", "1.7");
        pdfVersions.put("9.x", "1.7");
        pdfVersions.put("10.x", "1.7");
        pdfVersions.put("11.x.PDFA-1b", "1.7");

        Map<String, String> pdfExtensionVersions = new HashMap<>();
        pdfExtensionVersions.put("9.x", "1.7 Adobe Extension Level 3");
        pdfExtensionVersions.put("10.x", "1.7 Adobe Extension Level 8");
        pdfExtensionVersions.put("11.x.PDFA-1b", "1.7 Adobe Extension Level 8");

        for (Map.Entry<String, String> e : dcFormat.entrySet()) {
            String fName = "testPDF_Version." + e.getKey() + ".pdf";

            XMLResult r = getXML(fName);
            boolean foundDC = false;
            String[] vals = r.metadata.getValues("dc:format");
            for (String v : vals) {
                if (v.equals(e.getValue())) {
                    foundDC = true;
                    break;
                }
            }
            assertTrue(foundDC, "dc:format ::" + e.getValue());
            String extensionVersionTruth = pdfExtensionVersions.get(e.getKey());
            if (extensionVersionTruth != null) {
                assertEquals(extensionVersionTruth, r.metadata.get("pdf:pdf-extension-version"),
                        "pdf:pdf-extension-version :: " + extensionVersionTruth);
            }
            assertEquals(pdfVersions.get(e.getKey()),
                    r.metadata.get("pdf:pdf-version"), "pdf:pdf-version");
        }
        //now test full 11.x
        XMLResult r = getXML("testPDF_Version.11.x.PDFA-1b.pdf");
        Set<String> versions = new HashSet<>(Arrays.asList(r.metadata.getValues("dc:format")));

        for (String hit : new String[]{"application/pdf; version=1.7",
                "application/pdf; version=\"1.7 Adobe Extension Level 8\""}) {
            assertTrue(versions.contains(hit), hit);
        }

        assertEquals(r.metadata.get("pdfaid:conformance"), "B", "pdfaid:conformance");
        assertEquals(r.metadata.get("pdfaid:part"), "1", "pdfaid:part");
    }

    @Test
    public void testMultipleAuthors() throws Exception {

        XMLResult r = getXML("testPDF_twoAuthors.pdf");
        List<String> authors = Arrays.asList(r.metadata.getValues(TikaCoreProperties.CREATOR));
        assertContains("Sample Author 1", authors);
        assertContains("Sample Author 2", authors);

    }

    @Test
    public void testMultipleTitles() throws Exception {
        //TIKA-1295 and TIKA-4466
        XMLResult r = getXML("testPDFTripleLangTitle.pdf");
        String[] titles = new String[]{"Hello World", "Bonjour World", "你好世界"};
        assertArrayEquals(titles, r.metadata.getValues(TikaCoreProperties.TITLE));
        assertEquals("Hello World", r.metadata.get(TikaCoreProperties.TITLE.getName() + ":x-default"));
        assertEquals("Bonjour World", r.metadata.get(TikaCoreProperties.TITLE.getName() + ":fr-ca"));
        assertEquals("你好世界", r.metadata.get(TikaCoreProperties.TITLE.getName() + ":zh-cn"));
    }

    @Test
    public void testInlineSelector() throws Exception {

        PDFParserConfig config = new PDFParserConfig();
        config.setExtractInlineImages(true);
        config.setExtractUniqueInlineImagesOnly(false);
        ParseContext context = new ParseContext();
        context.set(org.apache.tika.parser.pdf.PDFParserConfig.class, config);

        List<Metadata> metadatas = getRecursiveMetadata("testPDF_childAttachments.pdf", context);
        int inline = 0;
        int attach = 0;
        for (Metadata m : metadatas) {
            String v = m.get(TikaCoreProperties.EMBEDDED_RESOURCE_TYPE);
            if (v != null) {
                if (v.equals(TikaCoreProperties.EmbeddedResourceType.INLINE.toString())) {
                    inline++;
                } else if (v
                        .equals(TikaCoreProperties.EmbeddedResourceType.ATTACHMENT.toString())) {
                    attach++;
                }
            }
        }
        assertEquals(2, inline);
        assertEquals(2, attach);
        assertEquals(1, metadatas.get(1).getInt(TikaPagedText.PAGE_NUMBER));
        assertEquals(66, metadatas.get(2).getInt(TikaPagedText.PAGE_NUMBER));
        //now try turning off inline

        context.set(org.apache.tika.extractor.DocumentSelector.class, new AvoidInlineSelector());
        inline = 0;
        attach = 0;

        metadatas = getRecursiveMetadata("testPDF_childAttachments.pdf", context);
        for (Metadata m : metadatas) {
            String v = m.get(TikaCoreProperties.EMBEDDED_RESOURCE_TYPE);
            if (v != null) {
                if (v.equals(TikaCoreProperties.EmbeddedResourceType.INLINE.toString())) {
                    inline++;
                } else if (v
                        .equals(TikaCoreProperties.EmbeddedResourceType.ATTACHMENT.toString())) {
                    attach++;
                }
            }
        }
        assertEquals(0, inline);
        assertEquals(2, attach);

    }


    @Test
    public void testInlineConfig() throws Exception {

        List<Metadata> metadatas = getRecursiveMetadata("testPDF_childAttachments.pdf");
        int inline = 0;
        int attach = 0;
        for (Metadata m : metadatas) {
            String v = m.get(TikaCoreProperties.EMBEDDED_RESOURCE_TYPE);
            if (v != null) {
                if (v.equals(TikaCoreProperties.EmbeddedResourceType.INLINE.toString())) {
                    inline++;
                } else if (v
                        .equals(TikaCoreProperties.EmbeddedResourceType.ATTACHMENT.toString())) {
                    attach++;
                }
            }
        }
        assertEquals(0, inline);
        assertEquals(2, attach);

        //now try turning off inline
        PDFParserConfig config = new PDFParserConfig();
        config.setExtractInlineImages(true);
        config.setExtractUniqueInlineImagesOnly(false);

        ParseContext context = new ParseContext();
        context.set(org.apache.tika.parser.pdf.PDFParserConfig.class, config);
        inline = 0;
        attach = 0;

        metadatas = getRecursiveMetadata("testPDF_childAttachments.pdf", context);
        for (Metadata m : metadatas) {
            String v = m.get(TikaCoreProperties.EMBEDDED_RESOURCE_TYPE);
            if (v != null) {
                if (v.equals(TikaCoreProperties.EmbeddedResourceType.INLINE.toString())) {
                    inline++;
                } else if (v
                        .equals(TikaCoreProperties.EmbeddedResourceType.ATTACHMENT.toString())) {
                    attach++;
                }
            }
        }
        assertEquals(2, inline);
        assertEquals(2, attach);
    }

    @Test //TIKA-1376
    public void testEmbeddedFileNameExtraction() throws Exception {
        List<Metadata> metadatas = getRecursiveMetadata("testPDF_multiFormatEmbFiles.pdf");
        assertEquals(5, metadatas.size());
        Metadata firstAttachment = metadatas.get(1);
        assertEquals("Test.txt", firstAttachment.get(TikaCoreProperties.RESOURCE_NAME_KEY),
                "attachment file name");
    }

    @Test //TIKA-1427
    public void testEmbeddedFileMarkup() throws Exception {
        ParseContext context = new ParseContext();
        context.set(org.apache.tika.parser.Parser.class, AUTO_DETECT_PARSER);

        PDFParserConfig config = new PDFParserConfig();
        config.setExtractInlineImages(true);
        config.setExtractUniqueInlineImagesOnly(false);
        context.set(org.apache.tika.parser.pdf.PDFParserConfig.class, config);

        XMLResult r = getXML("testPDF_childAttachments.pdf", context);
        //regular attachment
        assertContains("<div source=\"attachment\" class=\"embedded\" id=\"Unit10.doc\" />", r.xml);
        //inline image
        assertContains("<img src=\"embedded:image-1.tif\" alt=\"image-1.tif\" />", r.xml);

        //doc embedded inside an annotation
        r = getXML("testPDFFileEmbInAnnotation.pdf");
        assertContains("<div source=\"annotationFileAttachment\" class=\"embedded\" id=\"Excel" +
                ".xlsx\" />", r.xml);
    }

    //Access checker tests

    @Test
    public void testLegacyAccessChecking() throws Exception {
        //test that default behavior doesn't throw AccessPermissionException
        for (String file : new String[]{"testPDF_no_extract_no_accessibility_owner_empty.pdf",
                "testPDF_no_extract_yes_accessibility_owner_empty.pdf",}) {
            String xml = getXML(file).xml;
            assertContains("Hello World", xml);
        }

        //now try with the user password
        PasswordProvider provider = new PasswordProvider() {
            @Override
            public String getPassword(Metadata metadata) {
                return "user";
            }
        };

        ParseContext context = new ParseContext();
        context.set(PasswordProvider.class, provider);

        for (String path : new String[]{"testPDF_no_extract_no_accessibility_owner_user.pdf",
                "testPDF_no_extract_yes_accessibility_owner_user.pdf",}) {
            assertContains("Hello World", getXML(path, context).xml);
        }
    }

    @Test
    public void testAccessCheckingEmptyPassword() throws Exception {
        PDFParserConfig config = new PDFParserConfig();

        //don't allow extraction, not even for accessibility
        config.setAccessCheckMode(PDFParserConfig.AccessCheckMode.IGNORE_ACCESSIBILITY_ALLOWANCE);
        ParseContext context = new ParseContext();
        context.set(PDFParserConfig.class, config);

        //test exception for empty password
        for (String path : new String[]{"testPDF_no_extract_no_accessibility_owner_empty.pdf",
                "testPDF_no_extract_yes_accessibility_owner_empty.pdf",}) {
            assertException("/test-documents/" + path, AUTO_DETECT_PARSER, context,
                    AccessPermissionException.class);
        }

        config.setAccessCheckMode(PDFParserConfig.AccessCheckMode.ALLOW_EXTRACTION_FOR_ACCESSIBILITY);
        assertException("/test-documents/" + "testPDF_no_extract_no_accessibility_owner_empty.pdf",
                AUTO_DETECT_PARSER, context, AccessPermissionException.class);

        assertContains("Hello World",
                getXML("testPDF_no_extract_yes_accessibility_owner_empty.pdf", context).xml);
    }

    @Test
    public void testAccessCheckingUserPassword() throws Exception {
        ParseContext context = new ParseContext();

        PDFParserConfig config = new PDFParserConfig();
        //don't allow extraction, not even for accessibility
        config.setAccessCheckMode(PDFParserConfig.AccessCheckMode.IGNORE_ACCESSIBILITY_ALLOWANCE);
        PasswordProvider passwordProvider = new PasswordProvider() {
            @Override
            public String getPassword(Metadata metadata) {
                return "user";
            }
        };

        context.set(PasswordProvider.class, passwordProvider);
        context.set(PDFParserConfig.class, config);

        //test bad passwords
        for (String path : new String[]{"testPDF_no_extract_no_accessibility_owner_empty.pdf",
                "testPDF_no_extract_yes_accessibility_owner_empty.pdf",}) {
            assertException("/test-documents/" + path, AUTO_DETECT_PARSER, context,
                    EncryptedDocumentException.class);
        }

        //bad password is still a bad password
        config.setAccessCheckMode(PDFParserConfig.AccessCheckMode.ALLOW_EXTRACTION_FOR_ACCESSIBILITY);
        for (String path : new String[]{"testPDF_no_extract_no_accessibility_owner_empty.pdf",
                "testPDF_no_extract_yes_accessibility_owner_empty.pdf",}) {
            assertException("/test-documents/" + path, AUTO_DETECT_PARSER, context,
                    EncryptedDocumentException.class);
        }

        //now test documents that require this "user" password
        assertException("/test-documents/" + "testPDF_no_extract_no_accessibility_owner_user.pdf",
                AUTO_DETECT_PARSER, context, AccessPermissionException.class);

        assertContains("Hello World",
                getXML("testPDF_no_extract_yes_accessibility_owner_user.pdf", context).xml);

        config.setAccessCheckMode(PDFParserConfig.AccessCheckMode.IGNORE_ACCESSIBILITY_ALLOWANCE);
        for (String path : new String[]{"testPDF_no_extract_no_accessibility_owner_user.pdf",
                "testPDF_no_extract_yes_accessibility_owner_user.pdf",}) {
            assertException("/test-documents/" + path, AUTO_DETECT_PARSER, context,
                    AccessPermissionException.class);
        }
    }

    @Test
    public void testAccessCheckingOwnerPassword() throws Exception {
        ParseContext context = new ParseContext();

        PDFParserConfig config = new PDFParserConfig();
        //don't allow extraction, not even for accessibility
        config.setAccessCheckMode(PDFParserConfig.AccessCheckMode.ALLOW_EXTRACTION_FOR_ACCESSIBILITY);
        PasswordProvider passwordProvider = new PasswordProvider() {
            @Override
            public String getPassword(Metadata metadata) {
                return "owner";
            }
        };

        context.set(PasswordProvider.class, passwordProvider);
        context.set(PDFParserConfig.class, config);

        //with owner's password, text can be extracted, no matter the
        // AccessibilityChecker's settings
        for (String path : new String[]{"testPDF_no_extract_no_accessibility_owner_user.pdf",
                "testPDF_no_extract_yes_accessibility_owner_user.pdf",
                "testPDF_no_extract_no_accessibility_owner_empty.pdf",
                "testPDF_no_extract_yes_accessibility_owner_empty.pdf",}) {

            assertContains("Hello World", getXML(path, context).xml);
        }

        //really, with owner's password, all extraction is allowed
        config.setAccessCheckMode(PDFParserConfig.AccessCheckMode.IGNORE_ACCESSIBILITY_ALLOWANCE);
        for (String path : new String[]{"testPDF_no_extract_no_accessibility_owner_user.pdf",
                "testPDF_no_extract_yes_accessibility_owner_user.pdf",
                "testPDF_no_extract_no_accessibility_owner_empty.pdf",
                "testPDF_no_extract_yes_accessibility_owner_empty.pdf",}) {
            assertContains("Hello World", getXML(path, context).xml);
        }
    }

    @Test
    public void testNoXMP() throws Exception {
        assertEquals("false", getXML("testPDF.pdf").metadata.get(PDF.HAS_XMP));
    }

    @Test
    public void testPDFEncodedStringsInXMP() throws Exception {
        //TIKA-1678
        XMLResult r = getXML("testPDF_PDFEncodedStringInXMP.pdf");
        assertEquals("Microsoft", r.metadata.get(TikaCoreProperties.TITLE));
    }

    @Test
    public void testXFAExtractionBasic() throws Exception {
        XMLResult r = getXML("testPDF_XFA_govdocs1_258578.pdf");
        Metadata m = r.metadata;
        assertEquals("true", m.get(PDF.HAS_XFA));
        assertEquals("true", m.get(PDF.HAS_ACROFORM_FIELDS));
        assertEquals("true", m.get(PDF.HAS_XMP));
        //contains content existing only in the "regular" pdf
        assertContains("Mount Rushmore National Memorial", r.xml);
        //contains xfa fields and data
        assertContains("<li fieldName=\"School_Name\">School Name: my_school</li>", r.xml);
        //This file does not have multiple values for a given key.
        //It is not actually a useful test for TIKA-4171. We should
        //find a small example test file and run something like this.
        Matcher matcher = Pattern.compile("<li fieldName=").matcher(r.xml);
        int listItems = 0;
        while (matcher.find()) {
            listItems++;
        }
        assertEquals(27, listItems);
    }

    @Test
    public void testXFAOnly() throws Exception {
        ParseContext context = new ParseContext();
        PDFParserConfig config = new PDFParserConfig();
        config.setIfXFAExtractOnlyXFA(true);
        context.set(PDFParserConfig.class, config);
        String xml = getXML("testPDF_XFA_govdocs1_258578.pdf", context).xml;
        assertContains("<body><div class=\"xfa_content\">", xml);
        assertContains("<li fieldName=\"Room_1\">Room [1]: my_room1</li>", xml);

        assertNotContained("Mount Rushmore National Memorial", xml);
    }

    @Test //TIKA-4744
    public void testMalformedXFADivBalanced() throws Exception {
        // A PDF whose XFA stream is malformed used to leave <div class=
        // "xfa_content"> open: XFAExtractor.extract opened the div first and
        // then threw XMLStreamException from reader.next(), the caller logged
        // and fell through to AcroForm fallback (which emitted its own divs
        // nested inside the unclosed xfa_content), and endDocument failed
        // with </body> not matching topmost <div>.
        // getXML wraps the handler in StrictXHTMLValidator, so any imbalance
        // would throw before the assertions.
        XMLResult r = getXML("testPDF_malformedXFA.pdf");
        // Caller recorded the XMLStreamException as a warning rather than a
        // fatal -- confirm that didn't change.
        String[] warnings = r.metadata.getValues(
                TikaCoreProperties.TIKA_META_EXCEPTION_WARNING);
        boolean xfaWarningPresent = false;
        for (String w : warnings) {
            if (w.contains("XFAExtractor")) {
                xfaWarningPresent = true;
                break;
            }
        }
        assertTrue(xfaWarningPresent, "expected an XFAExtractor warning");
    }

    @Test
    public void testXMPMM() throws Exception {

        Metadata m = getXML("testPDF_twoAuthors.pdf").metadata;
        assertEquals("uuid:0e46913c-72b9-40c0-8232-69e362abcd1e", m.get(XMPMM.DOCUMENTID));

        m = getXML("testPDF_Version.11.x.PDFA-1b.pdf").metadata;
        assertEquals("uuid:cccee1fc-51b3-4b52-ac86-672af3974d25", m.get(XMPMM.DOCUMENTID));

        //now test for 7 elements in each parallel array
        //from the history section
        assertArrayEquals(
                new String[]{"uuid:0313504b-a0b0-4dac-a9f0-357221f2eadf",
                    "uuid:edc4279e-0d5f-465e-b13e-1298402fd11c",
                    "uuid:f565b775-43f3-4a9a-8541-e98c4115db6d",
                    "uuid:9fd5e0a8-14a5-4920-ad7f-870c0b8ee65f",
                    "uuid:09b6cfba-efde-4e07-a77f-70de858cc0aa",
                    "uuid:1e4ffbd7-dabc-4aae-801c-15b3404ade36",
                    "uuid:c1669773-a6ca-4bdd-aade-519030d0af00"},
                m.getValues(XMPMM.HISTORY_EVENT_INSTANCEID));

        assertArrayEquals(
                new String[]{"converted", "converted", "converted", "converted", "converted",
                        "converted", "converted"}, m.getValues(XMPMM.HISTORY_ACTION));

        assertArrayEquals(
                new String[]{"Preflight", "Preflight", "Preflight", "Preflight", "Preflight",
                        "Preflight", "Preflight"}, m.getValues(XMPMM.HISTORY_SOFTWARE_AGENT));

        assertArrayEquals(
                new String[]{"2014-03-04T22:50:41Z", "2014-03-04T22:50:42Z", "2014-03-04T22:51:34Z",
                        "2014-03-04T22:51:36Z", "2014-03-04T22:51:37Z", "2014-03-04T22:52:22Z",
                        "2014-03-04T22:54:48Z"}, m.getValues(XMPMM.HISTORY_WHEN));
    }

    @Test
    public void testSkipBadPage() throws Exception {
        //test file comes from govdocs1
        //can't use TikaTest shortcuts because of exception
        ContentHandler handler = new BodyContentHandler(-1);
        Metadata m = new Metadata();
        ParseContext context = new ParseContext();
        try (TikaInputStream tis = getResourceAsStream("/test-documents/testPDF_bad_page_303226.pdf")) {
            AUTO_DETECT_PARSER.parse(tis, handler, m, context);
        }
        //as of PDFBox 2.0.28, exceptions are no longer thrown for this problem
        String content = handler.toString();
        assertEquals(0, m.getValues(TikaCoreProperties.TIKA_META_EXCEPTION_WARNING).length);
        //assertContains("Unknown dir", m.get(TikaCoreProperties.TIKA_META_EXCEPTION_WARNING));
        assertContains("1309.61", content);

        //now try throwing exception immediately
        PDFParserConfig config = new PDFParserConfig();
        config.setCatchIntermediateIOExceptions(false);
        context.set(PDFParserConfig.class, config);

        handler = new BodyContentHandler(-1);
        m = new Metadata();
        try (TikaInputStream tis = getResourceAsStream("/test-documents/testPDF_bad_page_303226.pdf")) {
            AUTO_DETECT_PARSER.parse(tis, handler, m, context);
        }
        content = handler.toString();
        assertEquals(0, m.getValues(TikaCoreProperties.TIKA_META_EXCEPTION_WARNING).length);
        assertContains("1309.61", content);
    }

    @Test
    public void testInitializationViaConfig() throws Exception {
        Path configPath = Path.of(getClass().getResource(
                "/org/apache/tika/parser/pdf/tika-config.json").toURI());
        TikaLoader loader = TikaLoader.load(configPath);
        Parser p = loader.loadAutoDetectParser();

        String text =
                getText(getResourceAsStream("/test-documents/testPDFTwoTextBoxes.pdf"), p);
        text = text.replaceAll("\\s+", " ");

        // Column text is now interleaved:
        assertContains(
                "Left column line 1 Right column line 1 " +
                        "Left colu mn line 2 Right column line 2",
                text);

        //test overriding underlying settings with PDFParserConfig
        ParseContext pc = new ParseContext();
        PDFParserConfig config = new PDFParserConfig();
        config.setSortByPosition(false);
        pc.set(PDFParserConfig.class, config);
        text = getText("testPDFTwoTextBoxes.pdf", p, new Metadata(), pc);
        text = text.replaceAll("\\s+", " ");
        // Column text is not interleaved:
        assertContains("Left column line 1 Left column line 2 ", text);

        //test a new PDFParserConfig and setting another value
        //this tests that a new PDFParserConfig completely resets
        //behavior
        config = new PDFParserConfig();
        config.pages().render().setDpi(10000);
        config.pages().setText(TextPolicy.EXTRACT);
        pc.set(PDFParserConfig.class, config);
        text = getText("testPDFTwoTextBoxes.pdf", p, new Metadata(), pc);
        text = text.replaceAll("\\s+", " ");

        // Column text is not interleaved:
        assertContains("Left column line 1 Left column line 2 ", text);
    }

    // Moved to tika-parsers-standard-package PDFParserTest.testInitializationOfNonPrimitivesViaJsonConfig

    @Test
    public void testDiffTitles() throws Exception {
        //different titles in xmp vs docinfo
        Metadata m = getXML("testPDF_diffTitles.pdf").metadata;
        assertEquals("this is a new title", m.get(PDF.DOC_INFO_TITLE));
        assertEquals("Sample Title", m.get(TikaCoreProperties.TITLE));
    }

    @Test
    public void testMaxLength() throws Exception {
        TikaInputStream tis = getResourceAsStream("/test-documents/testPDF.pdf");
        String content = new Tika().parseToString(tis, new Metadata(), 100);
        assertTrue(content.length() == 100);
        assertContains("Tika - Content", content);
    }

    @Test
    public void testConfiguringMoreParams() throws Exception {
        Path configPath = Path.of(getClass().getResource(
                "/org/apache/tika/parser/pdf/tika-inline-config.json").toURI());
        TikaLoader loader = TikaLoader.load(configPath);
        AutoDetectParser p = (AutoDetectParser) loader.loadAutoDetectParser();
        //make absolutely certain the functionality works!
        List<Metadata> metadata = getRecursiveMetadata("testOCR.pdf", p);
        assertEquals(2, metadata.size());
        Map<MediaType, Parser> parsers = p.getParsers();
        Parser composite = parsers.get(MediaType.application("pdf"));
        Parser pdfParser =
                ((CompositeParser) composite).getParsers().get(MediaType.application("pdf"));
        assertTrue(pdfParser instanceof PDFParser);
        PDFParserConfig pdfParserConfig = ((PDFParser) pdfParser).getPDFParserConfig();
        assertEquals(PDFParserConfig.AccessCheckMode.ALLOW_EXTRACTION_FOR_ACCESSIBILITY,
                pdfParserConfig.getAccessCheckMode());
        assertEquals(true, pdfParserConfig.isExtractInlineImages());
        assertEquals(false, pdfParserConfig.isExtractUniqueInlineImagesOnly());
        // the 4.0 "ocr" block and the "pages" block both land on pages
        PagesConfig pages = pdfParserConfig.getPages();
        assertEquals(314, pages.getRender().getDpi());
        assertEquals(List.of(InputKind.PAGES), pages.getInference());
        assertEquals(0.9f, pages.getRender().getImageQuality(), .01f);
        assertEquals(ImageFormat.JPEG, pages.getRender().getImageFormat());
        assertEquals(524288000, pdfParserConfig.getMaxMainMemoryBytes());
        assertEquals(false, pdfParserConfig.isCatchIntermediateIOExceptions());
    }

    //TODO: figure out how to test jp2 embedded with OCR

    private void assertException(String path, Parser parser, ParseContext context, Class expected) {
        boolean noEx = false;
        TikaInputStream tis = getResourceAsStream(path);
        try {
            String text = getText(tis, parser, context);
            noEx = true;
        } catch (Exception e) {
            assertEquals(expected, e.getClass(), "Not the right exception: " + path);
        } finally {
            IOUtils.closeQuietly(tis);
        }
        assertFalse(noEx, path + " should have thrown exception");
    }

    @Test
    public void testLanguageMetadata() throws Exception {
        assertEquals("de-CH",
                getXML("testPDF-custommetadata.pdf").metadata.get(TikaCoreProperties.LANGUAGE));
        assertEquals("zh-CN",
                getXML("testPDFFileEmbInAnnotation.pdf").metadata.get(TikaCoreProperties.LANGUAGE));
    }

    @Test
    public void testAngles() throws Exception {
        PDFParserConfig pdfParserConfig = new PDFParserConfig();
        pdfParserConfig.setDetectAngles(true);
        ParseContext parseContext = new ParseContext();
        parseContext.set(PDFParserConfig.class, pdfParserConfig);
        String xml = getXML("testPDF_angles.pdf", parseContext).xml;
        //make sure there is only one page!
        assertContainsCount("<div class=\"page\">", xml, 1);
        assertContains("IN-DEMAND", xml);
        assertContains("natural underground", xml);
        assertContains("transport mined materials", xml);
    }

    @Test
    public void testAnglesOnPageRotation() throws Exception {
        PDFParserConfig pdfParserConfig = new PDFParserConfig();
        pdfParserConfig.setDetectAngles(true);
        ParseContext parseContext = new ParseContext();
        parseContext.set(PDFParserConfig.class, pdfParserConfig);
        String xml = getXML("testPDF_rotated.pdf", parseContext).xml;
        assertContains("until a further review indicates that the infrastructure", xml);
    }

    //TIKA-5073
    @Test
    public void testSuperscriptSubscript() throws Exception {
        String xml = getXML("testPDF_supSub.pdf", supSubContext(true)).xml;
        assertContains("Article 5<sup>1</sup> says water is H<sub>2</sub>O", xml);
        assertContains("<sup>34</sup>5 is the article for boron", xml);
        assertContains("<sub>9</sub>32 is the article for hydrogen", xml);
        assertContains("The article for bronze is 38<sup>12</sup>", xml);
        assertContains("Article 7 says oxygen is O<sub>2</sub>", xml);
        assertContains("<sup>3</sup>6 is the article for silver whereas gold is article 12<sup>4</sup>",
                xml);
        assertContains("<sub>3</sub>7 is the article for silver whereas gold is article 13<sub>4</sub>",
                xml);
        assertContains("Article 5<sup>1 2</sup> says more about water", xml);
        assertContains("Article 7<sub>3 5</sub> says more about oxygen", xml);
        // four characters is over the cap: left untagged
        assertContains("Article 51&lt;5&gt; says more about water", xml);
        assertContains("Article 73&lt;8&gt; says more about oxygen", xml);
        assertContains("Article 18<sup>3</sup> says oxygen is in article 50<sub>2</sub>", xml);
        assertContains("Article 7<sub>2</sub>\n<sup>19</sup> says more about oxygen", xml);

        // tags only: the text is what it is with detection off
        assertEquals(getText("testPDF_supSub.pdf", new Metadata(), supSubContext(false)),
                getText("testPDF_supSub.pdf", new Metadata(), supSubContext(true)));
    }

    //TIKA-5073
    @Test
    public void testSuperscriptSubscriptWithAngles() throws Exception {
        ParseContext context = new ParseContext();
        context.setJsonConfig("pdf-parser",
                "{\"detectSuperscriptSubscript\": true, \"detectAngles\": true}");
        String xml = getXML("testPDF_supSub.pdf", context).xml;
        assertContains("Article 5<sup>1</sup> says water is H<sub>2</sub>O", xml);
        assertContains("Article 5<sup>1 2</sup> says more about water", xml);
    }

    //TIKA-5073
    @Test
    public void testSuperscriptSubscriptOffByDefault() throws Exception {
        String xml = getXML("testPDF_supSub.pdf").xml;
        assertNotContained("<sup>", xml);
        assertNotContained("<sub>", xml);
        assertContains("Article 51 says water is H2O", xml);
    }

    //TIKA-5073
    @Test
    public void testSuperscriptSubscriptUpsideDown() throws Exception {
        // a page drawn turned 180 degrees has a negative text matrix scale
        ByteArrayOutputStream bos = new ByteArrayOutputStream();
        try (PDDocument doc = new PDDocument()) {
            PDPage page = new PDPage();
            doc.addPage(page);
            PDType1Font font = new PDType1Font(Standard14Fonts.FontName.HELVETICA);
            try (PDPageContentStream cs = new PDPageContentStream(doc, page)) {
                cs.transform(Matrix.getRotateInstance(Math.PI, 612, 792));
                cs.beginText();
                cs.setFont(font, 12);
                cs.newLineAtOffset(72, 700);
                cs.showText("Yes");
                cs.newLineAtOffset(0, -20);
                cs.showText("Water is H");
                cs.setFont(font, 7);
                cs.setTextRise(-3);
                cs.showText("2");
                cs.setTextRise(0);
                cs.setFont(font, 12);
                cs.showText("O");
                cs.endText();
            }
            doc.save(bos);
        }
        String xml = getXML(TikaInputStream.get(bos.toByteArray()), AUTO_DETECT_PARSER,
                new Metadata(), supSubContext(true)).xml;
        assertContains("Water is H<sub>2</sub>O", xml);
        assertNotContained("<sup>", xml);
    }

    private static ParseContext supSubContext(boolean detect) {
        ParseContext context = new ParseContext();
        context.setJsonConfig("pdf-parser", "{\"detectSuperscriptSubscript\": " + detect + "}");
        return context;
    }

    @Test
    public void testUnmappedUnicodeStats() throws Exception {
        List<Metadata> metadataList = getRecursiveMetadata("testPDF_bad_page_303226.pdf", true);
        Metadata m = metadataList.get(0);
        int[] totalChars = m.getIntValues(PDF.CHARACTERS_PER_PAGE);
        int[] unmappedUnicodeChars = m.getIntValues(PDF.UNMAPPED_UNICODE_CHARS_PER_PAGE);
        int totalUnmappedChars = m.getInt(PDF.TOTAL_UNMAPPED_UNICODE_CHARS);
        float overallPercentage =
                Float.parseFloat(m.get(PDF.OVERALL_PERCENTAGE_UNMAPPED_UNICODE_CHARS));

        //weird issue with pdfbox 2.0.20
        //this test passes in my IDE, but does not pass with mvn clean install from commandline
        if (totalChars[15] > 0) {
            assertEquals(3805, totalChars[15]);
            assertEquals(120, unmappedUnicodeChars[15]);
            assertEquals(126, totalUnmappedChars);
            assertEquals(0.00146, overallPercentage, 0.0001f);
            assertTrue(Boolean.parseBoolean(m.get(PDF.CONTAINS_NON_EMBEDDED_FONT)));
            assertFalse(Boolean.parseBoolean(m.get(PDF.CONTAINS_DAMAGED_FONT)));
        }
        //confirm all works with angles
        PDFParserConfig pdfParserConfig = new PDFParserConfig();
        pdfParserConfig.setDetectAngles(true);
        ParseContext parseContext = new ParseContext();
        parseContext.set(PDFParserConfig.class, pdfParserConfig);
        metadataList = getRecursiveMetadata("testPDF_bad_page_303226.pdf", parseContext, true);
        m = metadataList.get(0);
        totalChars = m.getIntValues(PDF.CHARACTERS_PER_PAGE);
        unmappedUnicodeChars = m.getIntValues(PDF.UNMAPPED_UNICODE_CHARS_PER_PAGE);
        if (totalChars[15] > 0) {
            assertEquals(3805, totalChars[15]);
            assertEquals(120, unmappedUnicodeChars[15]);
        }

    }

    @Test
    public void testNPEInPDFParserConfig() {
        //TIKA-3091
        PDFParserConfig config = new PDFParserConfig();
        //don't care about values; want to make sure no NPE is thrown
        String txt = config.toString();
        config.hashCode();
        config.equals(new PDFParserConfig());
    }

    @Test //TIKA-3041
    @Disabled("turn back on if we add file from PDFBOX-52")
    public void testPDFBox52() throws Exception {
        PDFParserConfig config = new PDFParserConfig();
        config.setExtractInlineImages(true);
        config.setExtractUniqueInlineImagesOnly(false);
        ParseContext context = new ParseContext();
        context.set(PDFParserConfig.class, config);

        List<Metadata> metadataList = getRecursiveMetadata("testPDF_PDFBOX-52.pdf", context);
        int max = 0;
        Matcher matcher = Pattern.compile("image(\\d+)").matcher("");
        for (Metadata m : metadataList) {
            String n = m.get(TikaCoreProperties.RESOURCE_NAME_KEY);

            if (n != null && matcher.reset(n).find()) {
                int i = Integer.parseInt(matcher.group(1));
                if (i > max) {
                    max = i;
                }
            }
        }
        assertEquals(37, metadataList.size());
        assertEquals(35, max);
    }

    @Test
    public void testXMPBasicSchema() throws Exception {
        //TIKA-3101
        List<Metadata> metadataList = getRecursiveMetadata("testPDF_XMPBasicSchema.pdf");
        Metadata m = metadataList.get(0);
        //these two fields derive from the basic schema in the XMP, not dublin core
        assertEquals("Hewlett-Packard MFP", m.get(XMP.CREATOR_TOOL));
        assertEquals("1998-08-29T14:53:15Z", m.get(XMP.CREATE_DATE));
    }

    @Test
    public void testXMPPDFSchema() throws Exception {
        //as of this writing, we don't currently have any pdfs in our
        //test suite with data that is different btwn pdf doc info and xmp. :(
        Metadata metadata = getXML("testPopupAnnotation.pdf").metadata;
        assertEquals("IBM Lotus Symphony 3.0", metadata.get(PDF.PRODUCER));
    }

    @Test
    public void testExtractInlineImageMetadata() throws Exception {
        ParseContext context = new ParseContext();
        PDFParserConfig config = new PDFParserConfig();
        config.setExtractInlineImageMetadataOnly(true);
        context.set(PDFParserConfig.class, config);
        List<Metadata> metadataList = getRecursiveMetadata("testOCR.pdf", context);
        assertNull(context.get(MetadataOnlyParse.class));
        assertEquals(2, metadataList.size());
        assertEquals("image/png", metadataList.get(1).get(HttpHeaders.CONTENT_TYPE));
        assertEquals("/image-0.png",
                metadataList.get(1).get(TikaCoreProperties.EMBEDDED_RESOURCE_PATH));
        assertEquals(261, (int) metadataList.get(1).getInt(TIFF.IMAGE_LENGTH));
        assertEquals(934, (int) metadataList.get(1).getInt(TIFF.IMAGE_WIDTH));
        assertEquals("image-0.png", metadataList.get(1).get(TikaCoreProperties.RESOURCE_NAME_KEY));
    }

    @Test
    public void testExtractInlineImageMetadataThrowOnZeroBytesFalse() throws Exception {
        //TIKA-4749: in metadata-only mode the inline image is registered via a
        //placeholder pseudo-parse. With throwOnZeroBytes=false that placeholder used
        //to be handed to a real parser (image/OCR), recording a spurious embedded
        //exception. The MetadataOnlyParse marker must make it skip the parse instead.
        ParseContext context = new ParseContext();
        PDFParserConfig config = new PDFParserConfig();
        config.setExtractInlineImageMetadataOnly(true);
        context.set(PDFParserConfig.class, config);

        AutoDetectParser p = new AutoDetectParser();
        AutoDetectParserConfig adpc = new AutoDetectParserConfig();
        adpc.setThrowOnZeroBytes(false);
        p.setAutoDetectParserConfig(adpc);

        List<Metadata> metadataList =
                getRecursiveMetadata("testOCR.pdf", p, new Metadata(), context, false);
        assertNull(context.get(MetadataOnlyParse.class));
        assertEquals(2, metadataList.size());
        Metadata image = metadataList.get(1);
        assertEquals("image/png", image.get(HttpHeaders.CONTENT_TYPE));
        assertEquals(261, (int) image.getInt(TIFF.IMAGE_LENGTH));
        assertEquals(934, (int) image.getInt(TIFF.IMAGE_WIDTH));
        //the placeholder must not be dispatched to any content parser. Without the
        //fix it is (EmptyParser here; ImageParser+TesseractOCRParser when tesseract
        //is installed, which is what records the spurious embedded exception).
        assertEquals(0, image.getValues(TikaCoreProperties.TIKA_PARSED_BY).length);
        assertNull(image.get(TikaCoreProperties.EMBEDDED_EXCEPTION));
    }

    /**
     * Simple class to count end of document events.  If functionality is useful,
     * move to org.apache.tika in src/test
     */
    private static class EventCountingHandler extends ContentHandlerDecorator {
        private int endDocument = 0;

        @Override
        public void endDocument() {
            endDocument++;
        }

        public int getEndDocument() {
            return endDocument;
        }
    }

    private static class AvoidInlineSelector implements DocumentSelector {

        @Override
        public boolean select(Metadata metadata) {
            String v = metadata.get(TikaCoreProperties.EMBEDDED_RESOURCE_TYPE);
            if (v != null && v.equals(TikaCoreProperties.EmbeddedResourceType.INLINE.toString())) {
                return false;
            }
            return true;
        }
    }

    @Test
    public void testDeeplyEmbeddedAttachments() throws Exception {
        //test file comes from pdfcpu issue #120: https://github.com/pdfcpu/pdfcpu/issues/201
        //in our regression corpus: pdfcpu-201-0.zip-0.pdf");
        List<Metadata> metadataList = getRecursiveMetadata(
                "testPDF_deeplyEmbeddedAttachments.pdf");
        assertEquals(21, metadataList.size());
    }

    @Test
    public void testEmbeddedRichMedia() throws Exception {
        List<Metadata> metadata = getRecursiveMetadata("testFlashInPDF.pdf");
        assertEquals(2, metadata.size());
        assertEquals("application/x-shockwave-flash", metadata.get(1).get(HttpHeaders.CONTENT_TYPE));
        assertEquals("TestMovie02.swf", metadata.get(1).get(TikaCoreProperties.RESOURCE_NAME_KEY));
        assertEquals("15036", metadata.get(1).get(HttpHeaders.CONTENT_LENGTH));
        assertEquals("RichMedia", metadata.get(0).getValues(PDF.ANNOTATION_SUBTYPES)[0]);
        assertEquals("RM1", metadata.get(0).getValues(PDF.ANNOTATION_TYPES)[0]);
    }


    @Test
    public void testCustomGraphicsEngineFactory() throws Exception {
        Path configPath = Path.of(getClass().getResource(
                "tika-config-custom-graphics-engine.json").toURI());
        TikaLoader loader = TikaLoader.load(configPath);
        Parser p = loader.loadAutoDetectParser();

        // Parse a PDF with inline images to trigger the custom graphics engine factory
        List<Metadata> metadataList = getRecursiveMetadata("testPDF_JBIG2.pdf", p);

        // Verify the custom factory was used
        // Note: customParam uses default value since JSON config uses class name string
        // (polymorphic config with params requires @JsonTypeInfo on base class)
        Metadata metadata = metadataList.get(0);
        assertEquals("true", metadata.get(MyCustomImageGraphicsEngineFactory.CUSTOM_FACTORY_USED),
                "Custom graphics engine factory should have been used");
        assertEquals("default", metadata.get(MyCustomImageGraphicsEngineFactory.CUSTOM_PARAM_KEY),
                "customParam should have default value when using class name string config");
    }

    @Test
    public void testAI() throws Exception {
        //This is file 1508.ai on PDFBOX-3385
        //I changed the extension to pdf to make sure that the detection is
        //coming from the structural chek we're now doing.
        List<Metadata> metadataList = getRecursiveMetadata("testPDF_AdobeIllustrator.pdf");
        assertEquals("application/illustrator", metadataList.get(0).get(HttpHeaders.CONTENT_TYPE));
        //we should try to find a small illustrator file xmp and the structural
        //components we're looking for.
    }

    @Test
    public void testThrowOnEncryptedPayload() throws Exception {
        PDFParserConfig pdfParserConfig = new PDFParserConfig();
        pdfParserConfig.setThrowOnEncryptedPayload(true);
        ParseContext parseContext = new ParseContext();
        parseContext.set(PDFParserConfig.class, pdfParserConfig);
        assertThrows(EncryptedDocumentException.class, () -> {
            getRecursiveMetadata("testMicrosoftIRMServices.pdf", parseContext);
        });
    }

    @Test
    public void testAFRelationshipAndException() throws Exception {
        List<Metadata> metadataList = getRecursiveMetadata("testMicrosoftIRMServices.pdf");
        assertEquals(2, metadataList.size());
        assertEquals("EncryptedPayload", metadataList.get(1).get(PDF.ASSOCIATED_FILE_RELATIONSHIP));
        assertContains("EncryptedDocumentException",
                metadataList.get(1).get(TikaCoreProperties.EMBEDDED_EXCEPTION));

    }
    @Test
    public void testDefaultPDFOCR() throws Exception {
        //test that even with no ocr -- there is no tesseract ocr parser in this module --
        // AUTO mode would have returned one page that would have been OCR'd had there been OCR.
        List<Metadata> metadataList = getRecursiveMetadata("testOCR.pdf");
        assertEquals(1, metadataList.size());
        assertEquals(1, metadataList.get(0).getInt(PDF.OCR_PAGE_COUNT));
    }

    /**
     * TIKA-4883: under AUTO with an engine, a page whose text triggers OCR reaches the
     * handler as OCR output only, and every other page keeps its extracted text. At a 2%
     * unmapped-glyph threshold, page 16 of testPDF_bad_page_303226.pdf is the only trigger.
     */
    @Test
    public void testAutoOcrReplacesTriggeredPageOnly() throws Exception {
        PDFParserConfig config = autoOcrTriggeringPage16();
        ParseContext context = new ParseContext();
        context.set(PDFParserConfig.class, config);
        context.set(Parser.class, mockOcrParser(config, "MOCK_OCR_CONTENT"));
        Metadata metadata = new Metadata();

        String xml = parsePdfToXml("testPDF_bad_page_303226.pdf", metadata, context);

        assertContainsCount("MOCK_OCR_CONTENT", xml, 1);
        assertNotContained("42936", xml);
        assertContains("ANABOLIC", xml);
        assertContains("1308.44", xml);
        assertEquals(1, metadata.getInt(PDF.OCR_PAGE_COUNT));
        assertWellFormed(xml);
    }

    /** TIKA-4883: AUTO with no engine runs as NO_OCR; the would-be page keeps its text. */
    @Test
    public void testAutoOcrWithoutEngineKeepsText() throws Exception {
        PDFParserConfig config = autoOcrTriggeringPage16();
        ParseContext context = new ParseContext();
        context.set(PDFParserConfig.class, config);
        Metadata metadata = new Metadata();

        String xml = parsePdfToXml("testPDF_bad_page_303226.pdf", metadata, context);

        assertContains("42936", xml);
        assertEquals(1, metadata.getInt(PDF.OCR_PAGE_COUNT),
                "pages OCR would have run on are still counted");
    }

    /** TIKA-4883: an OCR timeout on the triggering page falls back to that page's text. */
    @Test
    public void testAutoOcrTimeoutFallsBackToText() throws Exception {
        PDFParserConfig config = autoOcrTriggeringPage16();
        ParseContext context = new ParseContext();
        context.set(PDFParserConfig.class, config);
        context.set(Parser.class, timingOutOcrParser(config));
        Metadata metadata = new Metadata();
        ToXMLContentHandler handler = new ToXMLContentHandler();
        TikaException thrown = null;
        try (TikaInputStream tis =
                     getResourceAsStream("/test-documents/testPDF_bad_page_303226.pdf")) {
            new PDFParser().parse(tis, handler, metadata, context);
        } catch (TikaException e) {
            thrown = e;
        }
        String xml = handler.toString();

        assertContains("42936", xml);
        assertContains("1308.44", xml);
        assertNotNull(thrown, "the recorded timeout still surfaces once every page is done");
        assertWellFormed(xml);
    }

    /**
     * A discovered engine's IOException is recorded, the page keeps its text, later pages
     * still parse, and the failure surfaces at the end (TIKA-4884).
     */
    @Test
    public void testAutoOcrEngineFailureFallsBackToText() throws Exception {
        PDFParserConfig config = autoOcrTriggeringPage16();
        ParseContext context = new ParseContext();
        context.set(PDFParserConfig.class, config);
        context.set(Parser.class, failingOcrParser(config));
        Metadata metadata = new Metadata();
        ToXMLContentHandler handler = new ToXMLContentHandler();
        TikaException thrown = null;
        try (TikaInputStream tis =
                     getResourceAsStream("/test-documents/testPDF_bad_page_303226.pdf")) {
            new PDFParser().parse(tis, handler, metadata, context);
        } catch (TikaException e) {
            thrown = e;
        }
        String xml = handler.toString();

        assertContains("42936", xml);
        assertContains("1308.44", xml);
        assertContains("simulated engine failure", String.join("\n",
                metadata.getValues(TikaCoreProperties.TIKA_META_EXCEPTION_WARNING)));
        assertNotNull(thrown, "the recorded failure still surfaces once every page is done");
        assertWellFormed(xml);
    }

    /**
     * An engine's TikaException (a remote OCR service answering 401) is handled like its
     * IOException: recorded, the page keeps its text, later pages parse, the failure surfaces
     * at the end. Before, it escaped as "Unable to end a page" and lost every page's text.
     */
    @Test
    public void testAutoOcrEngineRefusalFallsBackToText() throws Exception {
        PDFParserConfig config = autoOcrTriggeringPage16();
        ParseContext context = new ParseContext();
        context.set(PDFParserConfig.class, config);
        context.set(Parser.class, refusingOcrParser(config));
        Metadata metadata = new Metadata();
        ToXMLContentHandler handler = new ToXMLContentHandler();
        TikaException thrown = null;
        try (TikaInputStream tis =
                     getResourceAsStream("/test-documents/testPDF_bad_page_303226.pdf")) {
            new PDFParser().parse(tis, handler, metadata, context);
        } catch (TikaException e) {
            thrown = e;
        }
        String xml = handler.toString();

        assertContains("42936", xml);
        assertContains("ANABOLIC", xml);
        assertContains("1308.44", xml);
        assertContains("HTTP 401", String.join("\n",
                metadata.getValues(TikaCoreProperties.TIKA_META_EXCEPTION_WARNING)));
        assertNotNull(thrown, "the recorded refusal still surfaces once every page is done");
        assertWellFormed(xml);
    }

    /** TIKA-4883: once maxPagesToOcr is exhausted, later triggering pages keep their text. */
    @Test
    public void testAutoOcrMaxPagesFallsBackToText() throws Exception {
        PDFParserConfig config = new PDFParserConfig();
        // every page is under the char threshold, so every page triggers
        auto(config, 0.02f, 1_000_000);
        config.pages().ocr().setMaxPages(1);
        ParseContext context = new ParseContext();
        context.set(PDFParserConfig.class, config);
        context.set(Parser.class, mockOcrParser(config, "MOCK_OCR_CONTENT"));
        Metadata metadata = new Metadata();

        String xml = parsePdfToXml("testPDF_bookmarks.pdf", metadata, context);

        assertContainsCount("MOCK_OCR_CONTENT", xml, 1);
        assertContainsCount("This is a page about", xml, 1);
        assertContains("Denmark", xml);
        assertEquals(2, metadata.getInt(PDF.OCR_PAGE_COUNT));
        assertEquals(List.of("skipped:max-pages"),
                List.of(metadata.getValues(TikaCoreProperties.OCR_WARNINGS)));
    }

    /** The max-pages warning marks only a document the cap actually cut short. */
    @Test
    public void testAutoOcrMaxPagesUnderCapNoWarning() throws Exception {
        PDFParserConfig config = new PDFParserConfig();
        auto(config, 0.02f, 1_000_000);
        config.pages().ocr().setMaxPages(2);
        ParseContext context = new ParseContext();
        context.set(PDFParserConfig.class, config);
        context.set(Parser.class, mockOcrParser(config, "MOCK_OCR_CONTENT"));
        Metadata metadata = new Metadata();

        String xml = parsePdfToXml("testPDF_bookmarks.pdf", metadata, context);

        assertContainsCount("MOCK_OCR_CONTENT", xml, 2);
        assertEquals(0, metadata.getValues(TikaCoreProperties.OCR_WARNINGS).length);
    }

    /** With no engine nothing would have been OCR'd, so the cap cut nothing short. */
    @Test
    public void testAutoOcrMaxPagesNoEngineNoWarning() throws Exception {
        PDFParserConfig config = new PDFParserConfig();
        auto(config, 0.02f, 1_000_000);
        config.pages().ocr().setMaxPages(1);
        ParseContext context = new ParseContext();
        context.set(PDFParserConfig.class, config);
        Metadata metadata = new Metadata();

        parsePdfToXml("testPDF_bookmarks.pdf", metadata, context);

        assertEquals(2, metadata.getInt(PDF.OCR_PAGE_COUNT));
        assertEquals(0, metadata.getValues(TikaCoreProperties.OCR_WARNINGS).length);
    }

    /** TIKA-4883: inline-image markers are written after the recorded text and survive OCR. */
    @Test
    public void testAutoOcrKeepsInlineImageMarkers() throws Exception {
        PDFParserConfig config = new PDFParserConfig();
        config.setExtractInlineImageMetadataOnly(true);
        ParseContext context = new ParseContext();
        context.set(PDFParserConfig.class, config);
        context.set(Parser.class, mockOcrParser(config, "MOCK_OCR_CONTENT"));
        Metadata metadata = new Metadata();

        String xml = parsePdfToXml("testOCR.pdf", metadata, context);

        assertContains("MOCK_OCR_CONTENT", xml);
        assertContains("<img src=\"embedded:", xml);
        assertEquals(1, metadata.getInt(PDF.OCR_PAGE_COUNT));
        assertWellFormed(xml);
    }

    /** TIKA-4883: an engine that returns without writing text leaves the page's text alone. */
    @Test
    public void testAutoOcrEngineWithoutTextKeepsText() throws Exception {
        PDFParserConfig config = autoOcrTriggeringPage16();
        ParseContext context = new ParseContext();
        context.set(PDFParserConfig.class, config);
        context.set(Parser.class, mockOcrParser(config, null));
        Metadata metadata = new Metadata();

        String xml = parsePdfToXml("testPDF_bad_page_303226.pdf", metadata, context);

        assertContains("42936", xml);
        assertEquals(1, metadata.getInt(PDF.OCR_PAGE_COUNT));
    }

    /**
     * TIKA-4883: a configured enricher that is not a TextRecognizer still runs on the
     * rendered page (embeddings, tags) but never displaces the extracted text.
     */
    @Test
    public void testAutoOcrAnnotatingEnricherKeepsText() throws Exception {
        PageEnricher annotator = new PageEnricher(null, false);
        PDFParser parser = new PDFParser();
        parser.setContentEnrichers(new CompositeContentEnricher(List.of(annotator)));
        ParseContext context = new ParseContext();
        context.set(PDFParserConfig.class, autoOcrTriggeringPage16());
        Metadata metadata = new Metadata();

        String xml = parsePdfToXml(parser, "testPDF_bad_page_303226.pdf", metadata, context);

        assertContains("42936", xml);
        assertEquals(1, annotator.calls, "the render is still enriched");
        assertEquals(1, metadata.getInt(PDF.OCR_PAGE_COUNT));
    }

    /** TIKA-4883: a configured TextRecognizer supersedes the triggering page's text. */
    @Test
    public void testAutoOcrConfiguredRecognizerReplacesText() throws Exception {
        PageEnricher recognizer = new PageEnricher("MOCK_OCR_CONTENT", true);
        PDFParser parser = new PDFParser();
        parser.setContentEnrichers(new CompositeContentEnricher(List.of(recognizer)));
        ParseContext context = new ParseContext();
        context.set(PDFParserConfig.class, autoOcrTriggeringPage16());
        Metadata metadata = new Metadata();

        String xml = parsePdfToXml(parser, "testPDF_bad_page_303226.pdf", metadata, context);

        assertContainsCount("MOCK_OCR_CONTENT", xml, 1);
        assertNotContained("42936", xml);
        assertContains("ANABOLIC", xml);
        assertEquals(1, recognizer.calls);
        assertWellFormed(xml);
    }

    /**
     * Pages rendered as embedded documents are enriched once, by the PDF parser: the text
     * recognizer where the OCR strategy says so, every other enricher on every page. The
     * embedded copy of a render is parsed but not enriched again.
     */
    @Test
    public void testRenderedPagesEnrichedOnceByPdfParser() throws Exception {
        for (PDFParserConfig.IMAGE_STRATEGY imageStrategy : List.of(
                PDFParserConfig.IMAGE_STRATEGY.RENDER_PAGES_AT_PAGE_END,
                PDFParserConfig.IMAGE_STRATEGY.RENDER_PAGES_BEFORE_PARSE)) {
            PageEnricher recognizer = new PageEnricher("MOCK_OCR_CONTENT", true);
            PageAnnotator annotator = new PageAnnotator();
            CompositeContentEnricher enrichers =
                    new CompositeContentEnricher(List.of(recognizer, annotator));
            PDFParser parser = new PDFParser();
            parser.setContentEnrichers(enrichers);
            EnrichingImageParser imageParser = new EnrichingImageParser(enrichers);
            PDFParserConfig config = autoOcrTriggeringPage16();
            config.setImageStrategy(imageStrategy);
            config.pages().render().setDpi(20);
            ParseContext context = new ParseContext();
            context.set(PDFParserConfig.class, config);
            context.set(Parser.class, new AutoDetectParser(imageParser));
            Metadata metadata = new Metadata();

            String xml = parsePdfToXml(parser, "testPDF_bad_page_303226.pdf", metadata, context);

            String label = imageStrategy.name();
            assertEquals(19, imageParser.parsed, label + ": every render is an embedded document");
            assertEquals(1, recognizer.calls, label + ": the recognizer sees the verdict page only");
            assertEquals(19, annotator.calls, label + ": the annotator sees each page once");
            assertContainsCount("MOCK_OCR_CONTENT", xml, 1);
            assertNotContained("42936", xml);
            assertContains("ANABOLIC", xml);
            assertEquals(1, metadata.getInt(PDF.OCR_PAGE_COUNT));
            assertEquals(19, metadata.get(TikaCoreProperties.TIKA_CHUNKS).split("\"page\":").length - 1,
                    label + ": one chunk per page on the PDF itself");
        }
    }

    /** NO_OCR governs recognizers only: rendered pages are still annotated, once. */
    @Test
    public void testNoOcrStillAnnotatesRenderedPages() throws Exception {
        PageEnricher recognizer = new PageEnricher("MOCK_OCR_CONTENT", true);
        PageAnnotator annotator = new PageAnnotator();
        CompositeContentEnricher enrichers =
                new CompositeContentEnricher(List.of(recognizer, annotator));
        PDFParser parser = new PDFParser();
        parser.setContentEnrichers(enrichers);
        EnrichingImageParser imageParser = new EnrichingImageParser(enrichers);
        PDFParserConfig config = new PDFParserConfig();
        config.pages().setText(TextPolicy.EXTRACT);
        config.pages().emit().setEnabled(true);
        config.pages().render().setDpi(20);
        ParseContext context = new ParseContext();
        context.set(PDFParserConfig.class, config);
        context.set(Parser.class, new AutoDetectParser(imageParser));
        Metadata metadata = new Metadata();

        String xml = parsePdfToXml(parser, "testPDF_bookmarks.pdf", metadata, context);

        assertEquals(2, imageParser.parsed);
        assertEquals(0, recognizer.calls);
        assertEquals(2, annotator.calls);
        assertNotContained("MOCK_OCR_CONTENT", xml);
        assertEquals(0, metadata.getInt(PDF.OCR_PAGE_COUNT));
    }

    /** maxPagesToOcr budgets the recognizer; the annotator still sees every rendered page. */
    @Test
    public void testOcrBudgetDoesNotBudgetAnnotators() throws Exception {
        PageEnricher recognizer = new PageEnricher("MOCK_OCR_CONTENT", true);
        PageAnnotator annotator = new PageAnnotator();
        CompositeContentEnricher enrichers =
                new CompositeContentEnricher(List.of(recognizer, annotator));
        PDFParser parser = new PDFParser();
        parser.setContentEnrichers(enrichers);
        PDFParserConfig config = new PDFParserConfig();
        config.pages().setText(TextPolicy.EXTRACT_AND_OCR);
        config.pages().ocr().setMaxPages(1);
        config.pages().emit().setEnabled(true);
        config.pages().render().setDpi(20);
        ParseContext context = new ParseContext();
        context.set(PDFParserConfig.class, config);
        context.set(Parser.class, new AutoDetectParser(new EnrichingImageParser(enrichers)));
        Metadata metadata = new Metadata();

        String xml = parsePdfToXml(parser, "testPDF_bookmarks.pdf", metadata, context);

        assertEquals(1, recognizer.calls);
        assertEquals(2, annotator.calls);
        assertContainsCount("MOCK_OCR_CONTENT", xml, 1);
    }

    /** OCR_ONLY with the budget spent still annotates a rendered page once. */
    @Test
    public void testOcrOnlyBudgetAnnotatesOnce() throws Exception {
        PageEnricher recognizer = new PageEnricher("MOCK_OCR_CONTENT", true);
        PageAnnotator annotator = new PageAnnotator();
        CompositeContentEnricher enrichers =
                new CompositeContentEnricher(List.of(recognizer, annotator));
        PDFParser parser = new PDFParser();
        parser.setContentEnrichers(enrichers);
        PDFParserConfig config = new PDFParserConfig();
        config.pages().setText(TextPolicy.OCR);
        config.pages().ocr().setMaxPages(1);
        config.pages().emit().setEnabled(true);
        config.pages().render().setDpi(20);
        ParseContext context = new ParseContext();
        context.set(PDFParserConfig.class, config);
        Metadata metadata = new Metadata();

        String xml = parsePdfToXml(parser, "testPDF_bookmarks.pdf", metadata, context);

        assertEquals(1, recognizer.calls);
        assertEquals(2, annotator.calls);
        assertContainsCount("MOCK_OCR_CONTENT", xml, 1);
    }

    /** Records what the parse hooks are offered; wants pages when told to. */
    private static class PageHook implements ParseHook {
        final List<Integer> pages = new ArrayList<>();
        final List<Long> sizes = new ArrayList<>();
        Metadata document;
        boolean wantsPages;
        int wantsPagesCalls = 0;
        // null takes every page
        Set<Integer> wanted;
        final List<Integer> asked = new ArrayList<>();

        @Override
        public boolean wantsPage(MediaType renderType, Metadata document, int page,
                                 ParseContext context) {
            asked.add(page);
            return wanted == null || wanted.contains(page);
        }

        @Override
        public boolean wantsPages(MediaType renderType, Metadata document, ParseContext context) {
            wantsPagesCalls++;
            return wantsPages;
        }

        @Override
        public void offerPage(MediaType type, Metadata document, Metadata parent, int page,
                              Path bytes, ParseContext context) throws IOException {
            assertEquals("image/png", type.toString());
            pages.add(page);
            sizes.add(Files.size(bytes));
            this.document = document;
        }
    }

    /** The PDF parser under the auto-detect parser, which seeds the hooks. */
    private static AutoDetectParser hooked(PDFParser parser, PageHook hook) {
        AutoDetectParser adp = new AutoDetectParser(parser);
        adp.setParseHooks(new ParseHooks(List.of(hook)));
        return adp;
    }

    private static void auto(PDFParserConfig config, float unmappedPerPage, int totalPerPage) {
        config.pages().ocr().auto().setUnmappedUnicodeCharsPerPage(unmappedPerPage);
        config.pages().ocr().auto().setTotalCharsPerPage(totalPerPage);
    }

    private static PDFParserConfig pagesForInference(TextPolicy strategy) {
        PDFParserConfig config = new PDFParserConfig();
        config.pages().setText(strategy);
        config.pages().render().setDpi(20);
        config.pages().setInference(List.of(InputKind.PAGES));
        return config;
    }

    /** One render per page feeds OCR and inference alike; every page is offered once. */
    @Test
    public void testPagesOfferedOncePerPageFromOneRender() throws Exception {
        for (TextPolicy strategy : List.of(TextPolicy.EXTRACT_AND_OCR,
                TextPolicy.OCR, TextPolicy.EXTRACT)) {
            PageEnricher recognizer = new PageEnricher("MOCK_OCR_CONTENT", true);
            PDFParser parser = new PDFParser();
            parser.setContentEnrichers(new CompositeContentEnricher(List.of(recognizer)));
            PageHook hook = new PageHook();
            hook.wantsPages = true;
            ParseContext context = new ParseContext();
            context.set(PDFParserConfig.class, pagesForInference(strategy));
            RenderingTracker tracker = new RenderingTracker();
            context.set(RenderingTracker.class, tracker);
            Metadata metadata = new Metadata();
            try (TikaInputStream tis = getResourceAsStream("/test-documents/testPDF_bookmarks.pdf")) {
                hooked(parser, hook).parse(tis, new ToXMLContentHandler(), metadata, context);
            }
            String label = strategy.name();
            assertEquals(List.of(1, 2), hook.pages, label);
            assertSame(metadata, hook.document, label + ": the pages belong to the PDF");
            assertTrue(hook.sizes.get(0) > 0, label + ": the render has bytes");
            assertEquals(2, tracker.getNextId() - 1, label + ": one render per page");
            assertEquals(strategy == TextPolicy.EXTRACT ? 0 : 2, recognizer.calls, label);
            assertArrayEquals(new String[]{"PAGES"},
                    metadata.getValues(TikaCoreProperties.INFERENCE_RELEASED),
                    label + ": the PDF says it released its pages, not its text");
        }
    }

    /** A page the hooks decline is not rendered for them; every page is asked about, in order. */
    @Test
    public void testDeclinedPageIsNotRendered() throws Exception {
        PageHook hook = new PageHook();
        hook.wantsPages = true;
        hook.wanted = Set.of(2);
        ParseContext context = new ParseContext();
        context.set(PDFParserConfig.class, pagesForInference(TextPolicy.EXTRACT));
        RenderingTracker tracker = new RenderingTracker();
        context.set(RenderingTracker.class, tracker);
        try (TikaInputStream tis = getResourceAsStream("/test-documents/testPDF_bookmarks.pdf")) {
            hooked(new PDFParser(), hook).parse(tis, new ToXMLContentHandler(), new Metadata(),
                    context);
        }
        assertEquals(List.of(1, 2), hook.asked);
        assertEquals(List.of(2), hook.pages);
        assertEquals(1, tracker.getNextId() - 1, "one render: the page that was wanted");
    }

    /** Nothing renders for inference unless the config says PAGES and a hook wants them. */
    @Test
    public void testPagesNotRenderedUnlessWanted() throws Exception {
        PageHook unasked = new PageHook();
        ParseContext context = new ParseContext();
        PDFParserConfig config = new PDFParserConfig();
        config.pages().setText(TextPolicy.EXTRACT);
        context.set(PDFParserConfig.class, config);
        RenderingTracker tracker = new RenderingTracker();
        context.set(RenderingTracker.class, tracker);
        try (TikaInputStream tis = getResourceAsStream("/test-documents/testPDF_bookmarks.pdf")) {
            hooked(new PDFParser(), unasked).parse(tis, new ToXMLContentHandler(),
                    new Metadata(), context);
        }
        assertEquals(0, unasked.wantsPagesCalls, "the default input is TEXT: hooks are not asked");
        assertTrue(unasked.pages.isEmpty());

        PageHook unwilling = new PageHook();
        context = new ParseContext();
        context.set(PDFParserConfig.class, pagesForInference(TextPolicy.EXTRACT));
        context.set(RenderingTracker.class, tracker);
        try (TikaInputStream tis = getResourceAsStream("/test-documents/testPDF_bookmarks.pdf")) {
            hooked(new PDFParser(), unwilling).parse(tis, new ToXMLContentHandler(),
                    new Metadata(), context);
        }
        assertEquals(1, unwilling.wantsPagesCalls, "asked once per document");
        assertTrue(unwilling.pages.isEmpty());
        assertEquals(0, tracker.getNextId() - 1, "no binding wants pages: nothing is rendered");
    }

    /** NONE: no text from the stream or an engine, no engine complaint, pages still offered. */
    @Test
    public void testTextNoneRendersForInferenceAndWritesNoText() throws Exception {
        PageEnricher recognizer = new PageEnricher("MOCK_OCR_CONTENT", true);
        PDFParser parser = new PDFParser();
        parser.setContentEnrichers(new CompositeContentEnricher(List.of(recognizer)));
        PageHook hook = new PageHook();
        hook.wantsPages = true;
        ParseContext context = new ParseContext();
        context.set(PDFParserConfig.class, pagesForInference(TextPolicy.NONE));
        Metadata metadata = new Metadata();
        ToXMLContentHandler handler = new ToXMLContentHandler();
        try (TikaInputStream tis = getResourceAsStream("/test-documents/testPDF_bookmarks.pdf")) {
            hooked(parser, hook).parse(tis, handler, metadata, context);
        }
        assertEquals(List.of(1, 2), hook.pages, "pages are rendered and offered");
        assertEquals(0, recognizer.calls, "no OCR");
        String xml = handler.toString();
        assertNotContained("MOCK_OCR_CONTENT", xml);
        assertNotContained("Denmark", xml);
        assertEquals("2", metadata.get(PagedText.N_PAGES), "metadata is still extracted");

        // no engine at all: NONE never asks for one
        context = new ParseContext();
        context.set(PDFParserConfig.class, pagesForInference(TextPolicy.NONE));
        xml = parsePdfToXml(new PDFParser(), "testPDF_bookmarks.pdf", new Metadata(), context);
        assertNotContained("Denmark", xml);
    }

    /** The 4.0 ocr.strategy spellings map onto pages.text; the later write wins. */
    @Test
    public void testOcrStrategyAlias() throws Exception {
        PDFParserConfig config = new PDFParserConfig();
        assertNull(config.getPages().getText(), "an empty overlay");
        assertEquals(TextPolicy.AUTO, PagesConfig.resolve(null, config.getPages()).getText(),
                "default");
        for (Map.Entry<OcrConfig.Strategy, TextPolicy> e : Map.of(
                OcrConfig.Strategy.NO_OCR, TextPolicy.EXTRACT,
                OcrConfig.Strategy.OCR_ONLY, TextPolicy.OCR,
                OcrConfig.Strategy.OCR_AND_TEXT_EXTRACTION, TextPolicy.EXTRACT_AND_OCR,
                OcrConfig.Strategy.AUTO, TextPolicy.AUTO).entrySet()) {
            OcrConfig ocr = new OcrConfig();
            ocr.setStrategy(e.getKey());
            config.setOcr(ocr);
            assertEquals(e.getValue(), config.getPages().getText());
        }
        config.pages().setText(TextPolicy.NONE);
        assertEquals(TextPolicy.NONE, config.getPages().getText(), "the later write wins");
        config.getPages().setText(TextPolicy.OCR);
        assertEquals(TextPolicy.OCR, config.getPages().getText(), "getPages() is the overlay");
    }

    /** The request's switch: no OCR, text kept, and OCR_ONLY does not complain about an engine. */
    @Test
    public void testRecognizersOffPerRequest() throws Exception {
        TextRecognizerSelection off = new TextRecognizerSelection();
        off.setEnabled(false);

        PageEnricher recognizer = new PageEnricher("MOCK_OCR_CONTENT", true);
        PDFParser parser = new PDFParser();
        parser.setContentEnrichers(new CompositeContentEnricher(List.of(recognizer)));
        ParseContext context = new ParseContext();
        context.set(PDFParserConfig.class, autoOcrTriggeringPage16());
        context.set(TextRecognizerSelection.class, off);
        String xml = parsePdfToXml(parser, "testPDF_bad_page_303226.pdf", new Metadata(), context);
        assertEquals(0, recognizer.calls);
        assertNotContained("MOCK_OCR_CONTENT", xml);
        // the verdict page keeps its extracted text
        assertContains("42936", xml);

        PDFParserConfig ocrOnly = new PDFParserConfig();
        ocrOnly.pages().setText(TextPolicy.OCR);
        context = new ParseContext();
        context.set(PDFParserConfig.class, ocrOnly);
        context.set(TextRecognizerSelection.class, off);
        xml = parsePdfToXml(parser, "testPDF_bookmarks.pdf", new Metadata(), context);
        assertEquals(0, recognizer.calls);
        assertNotContained("MOCK_OCR_CONTENT", xml);
    }

    /** Annotating enricher for image/png: writes one chunk per render, never text. */
    private static class PageAnnotator implements Parser, ContentEnricher {
        private static final long serialVersionUID = 1L;
        int calls = 0;

        @Override
        public Set<MediaType> getSupportedTypes(ParseContext context) {
            return Collections.singleton(MediaType.image("png"));
        }

        @Override
        public void parse(TikaInputStream tis, ContentHandler handler, Metadata metadata,
                          ParseContext context) throws IOException, SAXException, TikaException {
            calls++;
            metadata.setTrusted(TikaCoreProperties.TIKA_CHUNKS.getName(),
                    "[{\"page\":" + metadata.get(TikaPagedText.PAGE_NUMBER) + "}]");
            XHTMLContentHandler xhtml = new XHTMLContentHandler(handler, metadata);
            xhtml.startDocument();
            xhtml.endDocument();
        }
    }

    /** Stands in for image-parser: dispatches image/png to the content enrichers. */
    private static class EnrichingImageParser implements Parser {
        private static final long serialVersionUID = 1L;
        private final CompositeContentEnricher enrichers;
        int parsed = 0;

        EnrichingImageParser(CompositeContentEnricher enrichers) {
            this.enrichers = enrichers;
        }

        @Override
        public Set<MediaType> getSupportedTypes(ParseContext context) {
            return Collections.singleton(MediaType.image("png"));
        }

        @Override
        public void parse(TikaInputStream tis, ContentHandler handler, Metadata metadata,
                          ParseContext context) throws IOException, SAXException, TikaException {
            parsed++;
            Parser enricher =
                    ContentEnrichers.get(enrichers, MediaType.image("png"), metadata, context);
            if (enricher != null) {
                enricher.parse(tis, handler, metadata, context);
                return;
            }
            XHTMLContentHandler xhtml = new XHTMLContentHandler(handler, metadata);
            xhtml.startDocument();
            xhtml.endDocument();
        }
    }

    /** Enricher for image/png that writes the given text (none if null). */
    private static class PageEnricher implements Parser, TextRecognizer {
        private static final long serialVersionUID = 1L;
        private final String text;
        private final boolean recognizes;
        int calls = 0;

        PageEnricher(String text, boolean recognizes) {
            this.text = text;
            this.recognizes = recognizes;
        }

        @Override
        public boolean recognizesText(ParseContext context) {
            return recognizes;
        }

        @Override
        public Set<MediaType> getSupportedTypes(ParseContext context) {
            return Collections.singleton(MediaType.image("png"));
        }

        @Override
        public void parse(TikaInputStream tis, ContentHandler handler, Metadata metadata,
                          ParseContext context) throws IOException, SAXException, TikaException {
            calls++;
            XHTMLContentHandler xhtml = new XHTMLContentHandler(handler, metadata);
            xhtml.startDocument();
            if (text != null) {
                xhtml.characters(text);
            }
            xhtml.endDocument();
        }
    }

    private static PDFParserConfig autoOcrTriggeringPage16() {
        PDFParserConfig config = new PDFParserConfig();
        auto(config, 0.02f, 10);
        return config;
    }

    /**
     * Calls PDFParser directly: RecursiveParserWrapper installs its own Parser.class entry
     * in the context, which would clobber the mock engine.
     */
    private String parsePdfToXml(String name, Metadata metadata, ParseContext context)
            throws Exception {
        return parsePdfToXml(new PDFParser(), name, metadata, context);
    }

    private String parsePdfToXml(PDFParser parser, String name, Metadata metadata,
                                 ParseContext context) throws Exception {
        ToXMLContentHandler handler = new ToXMLContentHandler();
        try (TikaInputStream tis = getResourceAsStream("/test-documents/" + name)) {
            parser.parse(tis, handler, metadata, context);
        }
        return handler.toString();
    }

    private static void assertWellFormed(String xml) throws Exception {
        XMLReaderUtils.buildDOM(new ByteArrayInputStream(xml.getBytes(StandardCharsets.UTF_8)));
    }

    private static MediaType ocrMediaType(PDFParserConfig config) {
        return MediaType.image(config.getPages().getRender() == null
                ? "png" : config.getPages().getRender().getImageFormat().getFormatName());
    }

    /** A classpath OCR engine, found by interface. */
    private abstract static class MockEngine implements Parser, TextRecognizer {
        private static final long serialVersionUID = 1L;
    }

    private static Parser mockOcrParser(PDFParserConfig config, String text) {
        return new MockEngine() {
            @Override
            public Set<MediaType> getSupportedTypes(ParseContext context) {
                return Collections.singleton(ocrMediaType(config));
            }

            @Override
            public void parse(TikaInputStream tis, ContentHandler handler, Metadata metadata,
                              ParseContext context) throws IOException, SAXException, TikaException {
                XHTMLContentHandler xhtml = new XHTMLContentHandler(handler, metadata);
                xhtml.startDocument();
                if (text != null) {
                    xhtml.characters(text);
                }
                xhtml.endDocument();
            }
        };
    }

    /** A hosted engine refusing the request: the VLM parsers wrap HTTP errors this way. */
    private static Parser refusingOcrParser(PDFParserConfig config) {
        return new MockEngine() {
            @Override
            public Set<MediaType> getSupportedTypes(ParseContext context) {
                return Collections.singleton(ocrMediaType(config));
            }

            @Override
            public void parse(TikaInputStream tis, ContentHandler handler, Metadata metadata,
                              ParseContext context) throws TikaException {
                throw new TikaException("HTTP 401 from https://ocr.example/v1/chat/completions");
            }
        };
    }

    private static Parser failingOcrParser(PDFParserConfig config) {
        return new MockEngine() {
            @Override
            public Set<MediaType> getSupportedTypes(ParseContext context) {
                return Collections.singleton(ocrMediaType(config));
            }

            @Override
            public void parse(TikaInputStream tis, ContentHandler handler, Metadata metadata,
                              ParseContext context) throws IOException {
                throw new IOException("simulated engine failure");
            }
        };
    }

    private static Parser timingOutOcrParser(PDFParserConfig config) {
        return new MockEngine() {
            @Override
            public Set<MediaType> getSupportedTypes(ParseContext context) {
                return Collections.singleton(ocrMediaType(config));
            }

            @Override
            public void parse(TikaInputStream tis, ContentHandler handler, Metadata metadata,
                              ParseContext context) throws IOException, SAXException, TikaException {
                throw new TikaTimeoutException("simulated OCR timeout", 1000, 1000);
            }
        };
    }

    /**
     * TIKA-4813 follow-up: a single page's OCR call timing out must not abort the whole
     * document -- earlier and later pages' content must still reach the handler, and the
     * timeout must still be recorded (not silently swallowed) rather than the parse
     * quietly reporting success as if nothing happened.
     */
    @Test
    public void testOCRPageTimeoutDoesNotAbortWholeDocument() throws Exception {
        PDFParserConfig config = new PDFParserConfig();
        config.pages().setText(TextPolicy.OCR);

        ParseContext context = new ParseContext();
        context.set(PDFParserConfig.class, config);
        context.set(Parser.class, new MockEngine() {
            @Override
            public Set<MediaType> getSupportedTypes(ParseContext context) {
                return Collections.singleton(ocrMediaType(config));
            }

            @Override
            public void parse(TikaInputStream tis, ContentHandler handler, Metadata metadata,
                              ParseContext context) throws IOException, SAXException, TikaException {
                OCRPageCounter counter = context.get(OCRPageCounter.class);
                int currentPage = counter.getCount();
                if (currentPage == 2) {
                    throw new TikaTimeoutException("simulated OCR timeout on page 2", 1000, 1000);
                }
                // A raw handler.characters() call is silently dropped here: the caller
                // wraps this parser's handler in a BodyContentHandler, which only passes
                // through characters() between its own <body> start/end events -- a real
                // OCR parser (Tesseract, etc.) always writes through XHTMLContentHandler,
                // which emits that wrapper itself, so mirror that here too.
                XHTMLContentHandler xhtml = new XHTMLContentHandler(handler, metadata);
                xhtml.startDocument();
                xhtml.characters("OCR-PAGE-" + currentPage + "-TEXT");
                xhtml.endDocument();
            }
        });

        // Call PDFParser directly rather than going through RecursiveParserWrapper/
        // AutoDetectParser (as getRecursiveMetadata does): RecursiveParserWrapper installs
        // its own Parser.class entry in the ParseContext for its embedded-recursion
        // bookkeeping, clobbering the mock set above before AbstractPDF2XHTML's
        // constructor ever reads it.
        Metadata metadata = new Metadata();
        ToXMLContentHandler xmlHandler = new ToXMLContentHandler();
        TikaException thrown = null;
        try (TikaInputStream tis = getResourceAsStream("/test-documents/testPDF_bookmarks.pdf")) {
            new PDFParser().parse(tis, xmlHandler, metadata, context);
        } catch (TikaException e) {
            thrown = e;
        }
        String xml = xmlHandler.toString();

        // testPDF_bookmarks.pdf has 2 pages; OCR_ONLY forces OCR on every page regardless
        // of real text content, so page 1 succeeds and page 2's mock throws.
        assertContainsCount("<div class=\"page\">", xml, 1);
        assertContainsCount("<div class=\"page\" />", xml, 1);
        assertContains("OCR-PAGE-1-TEXT", xml);
        assertNotContained("OCR-PAGE-2-TEXT", xml);
        assertEquals(2, metadata.getInt(PDF.OCR_PAGE_COUNT),
                "both pages must have been attempted, not just the one before the timeout");

        assertNotNull(thrown,
                "the recorded timeout must still surface as an overall parse failure once " +
                        "every page has been attempted, not be silently swallowed");
        boolean sawTikaTimeoutExceptionInChain = false;
        for (Throwable t = thrown; t != null; t = t.getCause()) {
            if (t instanceof TikaTimeoutException) {
                sawTikaTimeoutExceptionInChain = true;
                break;
            }
        }
        assertTrue(sawTikaTimeoutExceptionInChain,
                "the original TikaTimeoutException must be reachable in the cause chain");

        boolean sawTimeoutWarning = false;
        for (String warning : metadata.getValues(TikaCoreProperties.TIKA_META_EXCEPTION_WARNING)) {
            if (warning.contains("simulated OCR timeout on page 2")) {
                sawTimeoutWarning = true;
            }
        }
        assertTrue(sawTimeoutWarning,
                "the timeout must be recorded, not silently dropped, once caught and continued past");
    }

    /**
     * tk:chunks written by the OCR-slot parser (e.g. an image-embedding parser) on each
     * rendered page must all reach the parent metadata, not just the first page's.
     */
    @Test
    public void testChunksFromAllOcrPagesReachParent() throws Exception {
        PDFParserConfig config = new PDFParserConfig();
        config.pages().setText(TextPolicy.OCR);

        ParseContext context = new ParseContext();
        context.set(PDFParserConfig.class, config);
        context.set(Parser.class, new MockEngine() {
            @Override
            public Set<MediaType> getSupportedTypes(ParseContext context) {
                return Collections.singleton(ocrMediaType(config));
            }

            @Override
            public void parse(TikaInputStream tis, ContentHandler handler, Metadata metadata,
                              ParseContext context) throws IOException, SAXException, TikaException {
                int currentPage = context.get(OCRPageCounter.class).getCount();
                metadata.setTrusted(TikaCoreProperties.TIKA_CHUNKS.getName(),
                        "[{\"text\":\"chunk-page-" + currentPage + "\"}]");
                XHTMLContentHandler xhtml = new XHTMLContentHandler(handler, metadata);
                xhtml.startDocument();
                xhtml.endDocument();
            }
        });

        Metadata metadata = new Metadata();
        try (TikaInputStream tis = getResourceAsStream("/test-documents/testPDF_bookmarks.pdf")) {
            new PDFParser().parse(tis, new ToXMLContentHandler(), metadata, context);
        }

        String chunks = metadata.get(TikaCoreProperties.TIKA_CHUNKS);
        assertNotNull(chunks);
        assertContains("chunk-page-1", chunks);
        assertContains("chunk-page-2", chunks);
    }

    /** The recognizer's doubts about each rendered page reach the document, each code once. */
    @Test
    public void testOcrWarningsFromAllPagesReachDocument() throws Exception {
        PDFParserConfig config = new PDFParserConfig();
        config.pages().setText(TextPolicy.OCR);

        ParseContext context = new ParseContext();
        context.set(PDFParserConfig.class, config);
        context.set(Parser.class, new MockEngine() {
            @Override
            public Set<MediaType> getSupportedTypes(ParseContext context) {
                return Collections.singleton(ocrMediaType(config));
            }

            @Override
            public void parse(TikaInputStream tis, ContentHandler handler, Metadata metadata,
                              ParseContext context) throws IOException, SAXException, TikaException {
                metadata.add(TikaCoreProperties.OCR_WARNINGS, "repetition");
                if (context.get(OCRPageCounter.class).getCount() == 2) {
                    metadata.add(TikaCoreProperties.OCR_WARNINGS, "truncated");
                }
                XHTMLContentHandler xhtml = new XHTMLContentHandler(handler, metadata);
                xhtml.startDocument();
                xhtml.endDocument();
            }
        });

        Metadata metadata = new Metadata();
        try (TikaInputStream tis = getResourceAsStream("/test-documents/testPDF_bookmarks.pdf")) {
            new PDFParser().parse(tis, new ToXMLContentHandler(), metadata, context);
        }

        assertEquals(java.util.List.of("repetition", "truncated"),
                java.util.Arrays.asList(metadata.getValues(TikaCoreProperties.OCR_WARNINGS)));
    }

    @Test
    public void testOcrWarningsSurviveAFailedPage() throws Exception {
        PDFParserConfig config = new PDFParserConfig();
        config.pages().setText(TextPolicy.OCR);

        ParseContext context = new ParseContext();
        context.set(PDFParserConfig.class, config);
        context.set(Parser.class, new MockEngine() {
            @Override
            public Set<MediaType> getSupportedTypes(ParseContext context) {
                return Collections.singleton(ocrMediaType(config));
            }

            @Override
            public void parse(TikaInputStream tis, ContentHandler handler, Metadata metadata,
                              ParseContext context) throws TikaException {
                metadata.add(TikaCoreProperties.OCR_WARNINGS, "truncated");
                throw new TikaException("the answer could not be read");
            }
        });

        Metadata metadata = new Metadata();
        try (TikaInputStream tis = getResourceAsStream("/test-documents/testPDF_bookmarks.pdf")) {
            // the page failures are reported once the document is done
            assertThrows(TikaException.class, () ->
                    new PDFParser().parse(tis, new ToXMLContentHandler(), metadata, context));
        }

        assertEquals(java.util.List.of("truncated"),
                java.util.Arrays.asList(metadata.getValues(TikaCoreProperties.OCR_WARNINGS)));
    }

    /**
     * A named enricher advertising real image types, with no composite registration at all,
     * receives every rendered page when OCR runs (TIKA-4872).
     */
    @Test
    public void testExplicitContentEnricherReceivesRenderedPages() throws Exception {
        PDFParserConfig config = new PDFParserConfig();
        config.pages().setText(TextPolicy.OCR);
        ParseContext context = new ParseContext();
        context.set(PDFParserConfig.class, config);

        Parser enricher = new Parser() {
            @Override
            public Set<MediaType> getSupportedTypes(ParseContext context) {
                return Collections.singleton(MediaType.image("png"));
            }

            @Override
            public void parse(TikaInputStream tis, ContentHandler handler, Metadata metadata,
                              ParseContext context) throws IOException, SAXException {
                assertEquals("image/png",
                        metadata.get(org.apache.tika.metadata.HttpHeaders.CONTENT_TYPE));
                XHTMLContentHandler xhtml = new XHTMLContentHandler(handler, metadata);
                xhtml.startDocument();
                xhtml.characters("DERIVED-PAGE-" + context.get(OCRPageCounter.class).getCount());
                xhtml.endDocument();
            }
        };
        PDFParser parser = new PDFParser();
        parser.setContentEnrichers(
                new org.apache.tika.parser.enricher.CompositeContentEnricher(List.of(enricher)));

        Metadata metadata = new Metadata();
        ToXMLContentHandler xmlHandler = new ToXMLContentHandler();
        try (TikaInputStream tis = getResourceAsStream("/test-documents/testPDF_bookmarks.pdf")) {
            parser.parse(tis, xmlHandler, metadata, context);
        }
        String xml = xmlHandler.toString();
        assertContains("DERIVED-PAGE-1", xml);
        assertContains("DERIVED-PAGE-2", xml);
    }

    @Test
    public void testMergeChunkArrays() {
        assertEquals("[b]", AbstractPDF2XHTML.mergeChunkArrays(null, "[b]"));
        assertEquals("[b]", AbstractPDF2XHTML.mergeChunkArrays(" ", "[b]"));
        assertEquals("[a,b]", AbstractPDF2XHTML.mergeChunkArrays("[a]", "[b]"));
        assertEquals("[a]", AbstractPDF2XHTML.mergeChunkArrays("[a]", "[]"));
        assertEquals("[b]", AbstractPDF2XHTML.mergeChunkArrays("[]", "[b]"));
        assertEquals("[b]", AbstractPDF2XHTML.mergeChunkArrays("not-an-array", "[b]"));
    }

    /**
     * TODO -- need to test signature extraction
     */

    @Test
    public void testMetadataKeyPrecision() throws Exception {
        //TIKA-4444
        List<Metadata> metadataList = getRecursiveMetadata("testPDF-TIKA-4444.pdf");
        Metadata m = metadataList.get(0);

        assertEquals("xmp-dc-contributor", m.get(TikaCoreProperties.CONTRIBUTOR));
        assertEquals("xmp-dc-creator", m.get(TikaCoreProperties.CREATOR));
        assertEquals("xmp-dc-description", m.get(TikaCoreProperties.DESCRIPTION));
        assertEquals("application/pdf; version=1.3", m.get(TikaCoreProperties.FORMAT));
        assertEquals("xmp-dc-identifier", m.get(TikaCoreProperties.IDENTIFIER));
        assertEquals("xmp-dc-language", m.get(TikaCoreProperties.LANGUAGE));
        assertEquals("xmp-dc-publisher", m.get(TikaCoreProperties.PUBLISHER));
        assertEquals("xmp-dc-relation", m.get(TikaCoreProperties.RELATION));
        assertEquals("xmp-dc-rights", m.get(TikaCoreProperties.RIGHTS));
        assertEquals("xmp-dc-source", m.get(TikaCoreProperties.SOURCE));
        assertEquals("xmp-dc-title", m.get(TikaCoreProperties.TITLE));
        assertEquals("xmp-dc-type", m.get(TikaCoreProperties.TYPE));
        assertEquals("pdf-author", m.get(PDF.DOC_INFO_CREATOR));
        assertEquals("pdf-creator", m.get(PDF.DOC_INFO_CREATOR_TOOL));
        assertEquals("pdf-keywords", m.get(PDF.DOC_INFO_KEY_WORDS));
        assertTrue(m.get(PDF.DOC_INFO_MODIFICATION_DATE).startsWith("2025-06"));
        assertEquals("pypdf-5.6.1", m.get(PDF.DOC_INFO_PRODUCER));
        assertEquals("pdf-subject", m.get(PDF.DOC_INFO_SUBJECT));
        assertEquals("pdf-title", m.get(PDF.DOC_INFO_TITLE));
        assertTrue(m.get(XMP.CREATE_DATE).startsWith("2025-02"));
        assertEquals("xmp-xmp-creator-tool", m.get(XMP.CREATOR_TOOL));
        assertTrue(m.get(XMP.METADATA_DATE).startsWith("2025-02"));
        assertTrue(m.get(XMP.MODIFY_DATE).startsWith("2025-02"));
        assertEquals("xmp-dc-contributor", m.get(XMPDC.CONTRIBUTOR));
        assertEquals("xmp-dc-creator", m.get(XMPDC.CREATOR));
        assertEquals("xmp-dc-description", m.get(XMPDC.DESCRIPTION));
        assertEquals("xmp-dc-identifier", m.get(XMPDC.IDENTIFIER));
        assertEquals("xmp-dc-language", m.get(XMPDC.LANGUAGE));
        assertEquals("xmp-dc-publisher", m.get(XMPDC.PUBLISHER));
        assertEquals("xmp-dc-relation", m.get(XMPDC.RELATION));
        assertEquals("xmp-dc-rights", m.get(XMPDC.RIGHTS));
        assertEquals("xmp-dc-source", m.get(XMPDC.SOURCE));
        assertEquals("xmp-dc-subject", m.get(XMPDC.SUBJECT));
        assertEquals("xmp-dc-title", m.get(XMPDC.TITLE));
        assertEquals("xmp-dc-type", m.get(XMPDC.TYPE));
        assertEquals("xmp-pdf-keywords", m.get(XMPPDF.KEY_WORDS));
        assertEquals("xmp-pdf-version", m.get(XMPPDF.PDF_VERSION));
        assertEquals("xmp-pdf-producer", m.get(XMPPDF.PRODUCER));
        assertEquals("xmp-xmpmm-documentid", m.get(XMPMM.DOCUMENTID));
        assertEquals("13", m.get(PagedText.N_PAGES));

        // keywords/subject from XMP and doc-info merge into SUBJECT; presence is the contract, order is not.
        String[] expectedSubjectVals = new String[]{
                "xmp-pdf-keywords", "xmp-dc-subject", "pdf-keywords", "pdf-subject"
        };
        String[] actualSubjectVals = m.getValues(TikaCoreProperties.SUBJECT);
        assertEquals(expectedSubjectVals.length, actualSubjectVals.length);
        assertEquals(new HashSet<>(Arrays.asList(expectedSubjectVals)),
                new HashSet<>(Arrays.asList(actualSubjectVals)));
    }

    @Test
    public void testMaxPages() throws Exception {
        PDFParser parser = new PDFParser();
        PDFParserConfig config = new PDFParserConfig();
        config.setMaxPages(3);
        ParseContext context = new ParseContext();
        context.set(PDFParserConfig.class, config);

        // testJournalParser.pdf has 10 pages; limiting to 3 must process only the first 3 pages
        String truncated = getText("testJournalParser.pdf", parser, new Metadata(), context);
        String full = getText("testJournalParser.pdf", parser);
        assertTrue(full.length() > truncated.length(),
                "Full parse should yield more content than a 3-page-limited parse");
        assertTrue(truncated.contains("Scalability of Controlling"),
                "Content from page 1 should be present in truncated output");
        assertFalse(truncated.contains("CONCLUSION"),
                "Content from page 10 should not be present in truncated output");
    }

    @Test
    public void testMaxPagesInvalidValue() {
        PDFParserConfig config = new PDFParserConfig();
        assertThrows(IllegalArgumentException.class, () -> config.setMaxPages(0));
        assertThrows(IllegalArgumentException.class, () -> config.setMaxPages(-2));
        config.setMaxPages(-1);
        config.setMaxPages(1);
    }

    // TIKA-4728: handleDestinationOrAction pre-populated class/type on the action div,
    // then processJavaScriptAction appended a second class/type for PDActionJavaScript
    // actions, producing a div with duplicate attributes that SAX parsers reject.
    // TikaTest.getXML wraps with StrictXHTMLValidator, so a regression makes
    // this test throw at the offending SAX event.
    @Test
    public void testExtractActionsXHTMLWellFormed() throws Exception {
        PDFParserConfig config = new PDFParserConfig();
        config.setExtractActions(true);
        ParseContext context = new ParseContext();
        context.set(PDFParserConfig.class, config);
        getXML("testPDF_jsActionOnPage.pdf", context);
    }

    // A page with no /Resources (typical of minimal crafted PDFs) must not NPE font extraction.
    @Test
    public void testExtractFontNamesPageWithoutResources() throws Exception {
        PDFParserConfig config = new PDFParserConfig();
        config.setExtractFontNames(true);
        ParseContext context = new ParseContext();
        context.set(PDFParserConfig.class, config);
        getXML("testPDF_jsActionOnPage.pdf", context);
    }

    /**
    @Test
    public void testWriteLimit() throws Exception {
        for (int i = 0; i < 10000; i += 13) {
            Metadata metadata = testWriteLimit("testPDF_childAttachments.pdf", i);
            assertEquals("true", metadata.get(TikaCoreProperties.WRITE_LIMIT_REACHED));
            int len = metadata.get(TikaCoreProperties.TIKA_CONTENT).length();
            System.out.println(len + " : " + i);
            assertTrue(len <= i);
        }
    }

    private Metadata testWriteLimit(String fileName, int limit) throws Exception {
        BasicContentHandlerFactory factory = new BasicContentHandlerFactory(
                BasicContentHandlerFactory.HANDLER_TYPE.TEXT, limit
        );
        ContentHandler contentHandler = factory.createHandler();
        Metadata metadata = new Metadata();
        ParseContext parseContext = new ParseContext();
        try (TikaInputStream tis = getResourceAsStream("/test-documents/" + fileName)) {
            AUTO_DETECT_PARSER.parse(tis, contentHandler, metadata, parseContext);
        } catch (WriteLimitReachedException e) {
            //e.printStackTrace();
        }
        metadata.set(TikaCoreProperties.TIKA_CONTENT, contentHandler.toString());
        return metadata;
    }*/
}
