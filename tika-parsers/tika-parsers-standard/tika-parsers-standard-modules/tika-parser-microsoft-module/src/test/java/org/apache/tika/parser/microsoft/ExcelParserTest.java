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
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.fail;

import java.io.ByteArrayOutputStream;
import java.text.DecimalFormatSymbols;
import java.util.List;
import java.util.Locale;
import java.util.UUID;

import org.apache.poi.hpsf.CustomProperties;
import org.apache.poi.hpsf.DocumentSummaryInformation;
import org.apache.poi.hssf.record.crypto.Biff8EncryptionKey;
import org.apache.poi.hssf.usermodel.HSSFCell;
import org.apache.poi.hssf.usermodel.HSSFCellStyle;
import org.apache.poi.hssf.usermodel.HSSFFont;
import org.apache.poi.hssf.usermodel.HSSFRichTextString;
import org.apache.poi.hssf.usermodel.HSSFRow;
import org.apache.poi.hssf.usermodel.HSSFSheet;
import org.apache.poi.hssf.usermodel.HSSFWorkbook;
import org.apache.poi.ss.usermodel.Font;
import org.apache.poi.util.LocaleUtil;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.parallel.Isolated;
import org.xml.sax.ContentHandler;

import org.apache.tika.TikaTest;
import org.apache.tika.config.loader.TikaLoader;
import org.apache.tika.detect.DefaultDetector;
import org.apache.tika.detect.Detector;
import org.apache.tika.exception.EncryptedDocumentException;
import org.apache.tika.io.TikaInputStream;
import org.apache.tika.metadata.HttpHeaders;
import org.apache.tika.metadata.Metadata;
import org.apache.tika.metadata.Office;
import org.apache.tika.metadata.OfficeOpenXMLExtended;
import org.apache.tika.metadata.Property;
import org.apache.tika.metadata.TikaCoreProperties;
import org.apache.tika.mime.MediaType;
import org.apache.tika.parser.ParseContext;
import org.apache.tika.parser.Parser;
import org.apache.tika.parser.PasswordProvider;
import org.apache.tika.parser.microsoft.ooxml.OOXMLParser;
import org.apache.tika.sax.BodyContentHandler;
import org.apache.tika.sax.ToMarkdownContentHandler;

//pins the JVM default locale, which is global: no other class may run alongside
@Isolated
public class ExcelParserTest extends TikaTest {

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
    @SuppressWarnings("deprecation") // Checks legacy Tika-1.0 style metadata keys
    public void testExcelParser() throws Exception {
        try (TikaInputStream tis = getResourceAsStream("/test-documents/testEXCEL.xls")) {
            Metadata metadata = new Metadata();
            ContentHandler handler = new BodyContentHandler();
            ParseContext context = new ParseContext();
            context.set(Locale.class, Locale.US);
            new OfficeParser().parse(tis, handler, metadata, context);

            assertEquals("application/vnd.ms-excel", metadata.get(HttpHeaders.CONTENT_TYPE));
            assertEquals("Simple Excel document", metadata.get(TikaCoreProperties.TITLE));
            assertEquals("Keith Bennett", metadata.get(TikaCoreProperties.CREATOR));

            // Mon Oct 01 17:13:56 BST 2007
            assertEquals("2007-10-01T16:13:56Z", metadata.get(TikaCoreProperties.CREATED));

            // Mon Oct 01 17:31:43 BST 2007
            assertEquals("2007-10-01T16:31:43Z", metadata.get(TikaCoreProperties.MODIFIED));

            String content = handler.toString();
            assertContains("Sample Excel Worksheet", content);
            assertContains("Numbers and their Squares", content);
            assertContains("\t\tNumber\tSquare", content);
            assertContains("9", content);
            assertNotContained("9.0", content);
            assertContains("196", content);
            assertNotContained("196.0", content);


            // Won't include missing rows by default
            assertContains("Numbers and their Squares\n\t\tNumber", content);
            assertContains("\tSquare\n\t\t1", content);
        }

        // Request with missing rows
        try (TikaInputStream tis = getResourceAsStream("/test-documents/testEXCEL.xls")) {
            OfficeParserConfig config = new OfficeParserConfig();
            config.setIncludeMissingRows(true);

            Metadata metadata = new Metadata();
            ContentHandler handler = new BodyContentHandler();
            ParseContext context = new ParseContext();
            context.set(Locale.class, Locale.US);
            context.set(OfficeParserConfig.class, config);
            new OfficeParser().parse(tis, handler, metadata, context);

            // Will now have the missing rows, each with a single empty cell
            String content = handler.toString();
            assertContains("Numbers and their Squares\n\t\n\t\n\t\tNumber", content);
            assertContains("\tSquare\n\t\n\t\t1", content);
        }
    }

    @Test
    public void testXlsXlsxAndXlsbMarkSheetsAlikeInMarkdown() throws Exception {
        for (String file : new String[] {"testEXCEL.xls", "testEXCEL.xlsx", "testEXCEL.xlsb"}) {
            String xml = getXML(file).xml;
            int sheets = xml.split("<div class=\"sheet\">", -1).length - 1;
            assertTrue(sheets > 0, file);
            ToMarkdownContentHandler handler = new ToMarkdownContentHandler();
            try (TikaInputStream tis = getResourceAsStream("/test-documents/" + file)) {
                AUTO_DETECT_PARSER.parse(tis, handler, new Metadata(), new ParseContext());
            }
            String md = handler.toString();
            assertContains("<!-- sheet " + sheets + " -->", md);
            assertNotContained("<!-- sheet " + (sheets + 1) + " -->", md);
            assertNotContained("<!-- page", md);
        }
    }

    @Test
    public void testExcelParserFormatting() throws Exception {
        try (TikaInputStream tis = getResourceAsStream("/test-documents/testEXCEL-formats.xls")) {
            Metadata metadata = new Metadata();
            ParseContext context = new ParseContext();
            context.set(Locale.class, Locale.US);
            ContentHandler handler = new BodyContentHandler();
            new OfficeParser().parse(tis, handler, metadata, context);

            assertEquals("application/vnd.ms-excel", metadata.get(HttpHeaders.CONTENT_TYPE));

            String content = handler.toString();

            // Number #,##0.00
            assertContains("1,599.99", content);
            assertContains("-1,599.99", content);

            // Currency $#,##0.00;[Red]($#,##0.00)
            assertContains("$1,599.99", content);
            assertContains("($1,599.99)", content);

            // Scientific 0.00E+00
            // poi <=3.8beta1 returns 1.98E08, newer versions return 1.98+E08
            assertTrue(content.contains("1.98E08") || content.contains("1.98E+08"));
            assertTrue(content.contains("-1.98E08") || content.contains("-1.98E+08"));

            // Percentage.
            assertContains("2.50%", content);
            // Excel rounds up to 3%, but that requires Java 1.6 or later
            if (System.getProperty("java.version").startsWith("1.5")) {
                assertContains("2%", content);
            } else {
                assertContains("3%", content);
            }

            // Time Format: h:mm
            assertContains("6:15", content);
            assertContains("18:15", content);

            // Date Format: d-mmm-yy
            assertContains("17-May-07", content);

            // Date Format: m/d/yy
            assertContains("10/3/09", content);

            // Date/Time Format: m/d/yy h:mm
            assertContains("1/19/08 4:35", content);

            // Fraction (2.5): # ?/?
            assertContains("2 1/2", content);


            // Below assertions represent outstanding formatting issues to be addressed
            // they are included to allow the issues to be progressed with the Apache POI
            // team - See TIKA-103.

            /*************************************************************************
             // Custom Number (0 "dollars and" .00 "cents")
             assertContains("19 dollars and .99 cents", content);

             // Custom Number ("At" h:mm AM/PM "on" dddd mmmm d"," yyyy)
             assertContains("At 4:20 AM on Thursday May 17, 2007", content);
             **************************************************************************/

        }
    }

    @Test
    public void testExcelParserPassword() throws Exception {
        try (TikaInputStream tis = getResourceAsStream(
                "/test-documents/testEXCEL_protected_passtika.xls")) {
            Metadata metadata = new Metadata();
            ContentHandler handler = new BodyContentHandler();
            ParseContext context = new ParseContext();
            context.set(Locale.class, Locale.US);
            new OfficeParser().parse(tis, handler, metadata, context);
            fail("Document is encrypted, shouldn't parse");
        } catch (EncryptedDocumentException e) {
            // Good
        }

        // Try again, this time with the password
        try (TikaInputStream tis = getResourceAsStream(
                "/test-documents/testEXCEL_protected_passtika.xls")) {
            Metadata metadata = new Metadata();
            ContentHandler handler = new BodyContentHandler();
            ParseContext context = new ParseContext();
            context.set(Locale.class, Locale.US);
            context.set(PasswordProvider.class, new PasswordProvider() {
                @Override
                public String getPassword(Metadata metadata) {
                    return "tika";
                }
            });
            new OfficeParser().parse(tis, handler, metadata, context);

            assertEquals("application/vnd.ms-excel", metadata.get(HttpHeaders.CONTENT_TYPE));

            assertNull(metadata.get(TikaCoreProperties.TITLE));
            assertEquals("Antoni", metadata.get(TikaCoreProperties.CREATOR));
            assertEquals("2011-11-25T09:52:48Z", metadata.get(TikaCoreProperties.CREATED));

            String content = handler.toString();
            assertContains("This is an Encrypted Excel spreadsheet", content);
            assertNotContained("9.0", content);
        }
    }

    @Test
    public void testPasswordThreadLocalRestored() throws Exception {
        String sentinel = "sentinel-" + UUID.randomUUID();
        String original = Biff8EncryptionKey.getCurrentUserPassword();
        try {
            Biff8EncryptionKey.setCurrentUserPassword(sentinel);

            try (TikaInputStream tis = getResourceAsStream(
                    "/test-documents/testEXCEL_protected_passtika.xls")) {
                ParseContext context = new ParseContext();
                context.set(PasswordProvider.class, metadata -> "tika");
                new OfficeParser().parse(tis, new BodyContentHandler(), new Metadata(), context);
            }
            assertEquals(sentinel, Biff8EncryptionKey.getCurrentUserPassword());

            try (TikaInputStream tis = getResourceAsStream(
                    "/test-documents/testEXCEL_protected_passtika.xls")) {
                new OfficeParser().parse(tis, new BodyContentHandler(), new Metadata(),
                        new ParseContext());
                fail("Document is encrypted, shouldn't parse");
            } catch (EncryptedDocumentException e) {
                assertEquals(sentinel, Biff8EncryptionKey.getCurrentUserPassword());
            }
        } finally {
            Biff8EncryptionKey.setCurrentUserPassword(original);
        }
    }

    /**
     * TIKA-214 - Ensure we extract labels etc from Charts
     */
    @Test
    public void testExcelParserCharts() throws Exception {
        try (TikaInputStream tis = getResourceAsStream("/test-documents/testEXCEL-charts.xls")) {
            Metadata metadata = new Metadata();
            ParseContext context = new ParseContext();
            context.set(Locale.class, Locale.US);
            ContentHandler handler = new BodyContentHandler();
            new OfficeParser().parse(tis, handler, metadata, context);

            assertEquals("application/vnd.ms-excel", metadata.get(HttpHeaders.CONTENT_TYPE));

            String content = handler.toString();

            // The first sheet has a pie chart
            assertContains("charttabyodawg", content);
            assertContains("WhamPuff", content);

            // The second sheet has a bar chart and some text
            assertContains("Sheet1", content);
            assertContains("Test Excel Spreasheet", content);
            assertContains("foo", content);
            assertContains("bar", content);
            assertContains("fizzlepuff", content);
            assertContains("whyaxis", content);
            assertContains("eksaxis", content);

            // The third sheet has some text
            assertContains("Sheet2", content);
            assertContains("dingdong", content);
        }
    }

    @Test
    public void testJXL() throws Exception {
        try (TikaInputStream tis = getResourceAsStream("/test-documents/jxl.xls")) {
            Metadata metadata = new Metadata();
            ContentHandler handler = new BodyContentHandler(-1);
            ParseContext context = new ParseContext();
            context.set(Locale.class, Locale.US);
            new OfficeParser().parse(tis, handler, metadata, context);

            assertEquals("application/vnd.ms-excel", metadata.get(HttpHeaders.CONTENT_TYPE));
            String content = handler.toString();
            assertContains("Number Formats", content);
        }
    }

    @Test
    public void testWorksSpreadsheet70() throws Exception {
        try (TikaInputStream tis = getResourceAsStream(
                "/test-documents/testWORKSSpreadsheet7.0.xlr")) {
            Metadata metadata = new Metadata();
            ContentHandler handler = new BodyContentHandler(-1);
            ParseContext context = new ParseContext();
            context.set(Locale.class, Locale.US);
            new OfficeParser().parse(tis, handler, metadata, context);

            String content = handler.toString();
            assertContains("Microsoft Works", content);
        }
    }


    /**
     * Excel 5 and 95 are older formats, and only get basic support
     */
    @Test
    public void testExcel95() throws Exception {
        Detector detector = new DefaultDetector();
        MediaType type;
        Metadata m;

        // First try detection of Excel 5
        m = new Metadata();
        m.add(TikaCoreProperties.RESOURCE_NAME_KEY, "excel_5.xls");
        try (TikaInputStream tis = getResourceAsStream("/test-documents/testEXCEL_5.xls")) {
            type = detector.detect(tis, m, new ParseContext());
            assertEquals("application/vnd.ms-excel", type.toString());
        }

        // Now Excel 95
        m = new Metadata();
        m.add(TikaCoreProperties.RESOURCE_NAME_KEY, "excel_95.xls");
        try (TikaInputStream tis = getResourceAsStream("/test-documents/testEXCEL_95.xls")) {
            type = detector.detect(tis, m, new ParseContext());
            assertEquals("application/vnd.ms-excel", type.toString());
        }

        // OfficeParser can handle it
        assertEquals(true,
                (new OfficeParser()).getSupportedTypes(new ParseContext()).contains(type));

        // OOXMLParser won't handle it
        assertEquals(false,
                (new OOXMLParser()).getSupportedTypes(new ParseContext()).contains(type));


        // Parse the Excel 5 file
        m = new Metadata();
        try (TikaInputStream tis = getResourceAsStream("/test-documents/testEXCEL_5.xls")) {
            ContentHandler handler = new BodyContentHandler(-1);
            ParseContext context = new ParseContext();
            context.set(Locale.class, Locale.US);
            AUTO_DETECT_PARSER.parse(tis, handler, m, context);

            String content = handler.toString();

            // Sheet names
            assertContains("Feuil1", content);
            assertContains("Feuil3", content);

            // Text
            assertContains("Sample Excel", content);
            assertContains("Number", content);

            // Numbers
            assertContains("15", content);
            assertContains("225", content);

            // Metadata was also fetched
            assertEquals("Simple Excel document", m.get(TikaCoreProperties.TITLE));
            assertEquals("Keith Bennett", m.get(TikaCoreProperties.CREATOR));
        }

        // Parse the Excel 95 file
        m = new Metadata();
        try (TikaInputStream tis = getResourceAsStream("/test-documents/testEXCEL_95.xls")) {
            ContentHandler handler = new BodyContentHandler(-1);
            ParseContext context = new ParseContext();
            context.set(Locale.class, Locale.US);
            AUTO_DETECT_PARSER.parse(tis, handler, m, context);

            String content = handler.toString();

            // Sheet name
            assertContains("Foglio1", content);

            // Very boring file, no actual text or numbers!

            // Metadata was also fetched
            assertEquals(null, m.get(TikaCoreProperties.TITLE));
            assertEquals("Marco Quaranta", m.get(Office.LAST_AUTHOR));
        }
    }

    /**
     * Ensures that custom OLE2 (HPSF) properties are extracted
     */
    @Test
    public void testCustomProperties() throws Exception {
        Metadata metadata = new Metadata();

        try (TikaInputStream tis = getResourceAsStream(
                "/test-documents/testEXCEL_custom_props.xls")) {
            ContentHandler handler = new BodyContentHandler(-1);
            ParseContext context = new ParseContext();
            context.set(Locale.class, Locale.US);
            new OfficeParser().parse(tis, handler, metadata, context);
        }

        assertEquals("application/vnd.ms-excel", metadata.get(HttpHeaders.CONTENT_TYPE));
        assertNull(metadata.get(TikaCoreProperties.CREATOR));
        assertNull(metadata.get(TikaCoreProperties.MODIFIER));
        assertEquals("2011-08-22T13:45:54Z", metadata.get(TikaCoreProperties.MODIFIED));
        assertEquals("2006-09-12T15:06:44Z", metadata.get(TikaCoreProperties.CREATED));
        assertEquals("Microsoft Excel", metadata.get(OfficeOpenXMLExtended.APPLICATION));
        assertEquals("true", metadata.get("custom:myCustomBoolean"));
        assertEquals("3", metadata.get("custom:myCustomNumber"));
        assertEquals("MyStringValue", metadata.get("custom:MyCustomString"));
        assertEquals("2010-12-30T22:00:00Z", metadata.get("custom:MyCustomDate"));
        assertEquals("2010-12-29T22:00:00Z", metadata.get("custom:myCustomSecondDate"));
    }

    /**
     * Custom property names are document-controlled; parsing twice must not leak them
     * into the static Property registry (KeyPrefix mints are unregistered).
     */
    @Test
    public void testCustomPropertiesNotInterned() throws Exception {
        for (int i = 0; i < 2; i++) {
            Metadata metadata = new Metadata();
            try (TikaInputStream tis = getResourceAsStream(
                    "/test-documents/testEXCEL_custom_props.xls")) {
                ContentHandler handler = new BodyContentHandler(-1);
                ParseContext context = new ParseContext();
                context.set(Locale.class, Locale.US);
                new OfficeParser().parse(tis, handler, metadata, context);
            }
            assertEquals("true", metadata.get("custom:myCustomBoolean"));
        }
        assertNull(Property.get("custom:myCustomBoolean"));
        assertNull(Property.get("custom:myCustomNumber"));
        assertNull(Property.get("custom:MyCustomString"));
        assertNull(Property.get("custom:MyCustomDate"));

        // Double-typed custom properties are the same registry-growth exposure;
        // no checked-in fixture has one, so build one in memory.
        byte[] xls = xlsWithDoubleCustomProperty();
        for (int i = 0; i < 2; i++) {
            Metadata metadata = new Metadata();
            try (TikaInputStream tis = TikaInputStream.get(xls)) {
                new OfficeParser().parse(tis, new BodyContentHandler(-1), metadata, new ParseContext());
            }
            assertEquals("3.14", metadata.get("custom:myCustomDouble"));
        }
        assertNull(Property.get("custom:myCustomDouble"));
    }

    private byte[] xlsWithDoubleCustomProperty() throws Exception {
        try (HSSFWorkbook wb = new HSSFWorkbook()) {
            wb.createSheet("Sheet1");
            wb.createInformationProperties();
            DocumentSummaryInformation dsi = wb.getDocumentSummaryInformation();
            CustomProperties cps = dsi.getCustomProperties();
            if (cps == null) {
                cps = new CustomProperties();
            }
            cps.put("myCustomDouble", 3.14);
            dsi.setCustomProperties(cps);
            ByteArrayOutputStream bos = new ByteArrayOutputStream();
            wb.write(bos);
            return bos.toByteArray();
        }
    }

    @Test
    public void testHeaderAndFooterExtraction() throws Exception {
        try (TikaInputStream tis = getResourceAsStream(
                "/test-documents/testEXCEL_headers_footers.xls")) {
            Metadata metadata = new Metadata();
            ContentHandler handler = new BodyContentHandler();
            ParseContext context = new ParseContext();
            context.set(Locale.class, Locale.UK);
            new OfficeParser().parse(tis, handler, metadata, context);

            assertEquals("application/vnd.ms-excel", metadata.get(HttpHeaders.CONTENT_TYPE));
            assertEquals("Internal spreadsheet", metadata.get(TikaCoreProperties.TITLE));
            assertEquals("Aeham Abushwashi", metadata.get(TikaCoreProperties.CREATOR));

            String content = handler.toString();
            assertContains("John Smith1", content);
            assertContains("John Smith50", content);
            assertContains("1 Corporate HQ", content);
            assertContains("Header - Corporate Spreadsheet", content);
            assertContains("Header - For Internal Use Only", content);
            assertContains("Header - Author: John Smith", content);
            assertContains("Footer - Corporate Spreadsheet", content);
            assertContains("Footer - For Internal Use Only", content);
            assertContains("Footer - Author: John Smith", content);
        }
    }

    @Test
    public void testHeaderAndFooterNotExtraction() throws Exception {
        ParseContext context = new ParseContext();
        context.set(Locale.class, Locale.UK);

        OfficeParserConfig officeParserConfig = new OfficeParserConfig();
        officeParserConfig.setIncludeHeadersAndFooters(false);
        context.set(OfficeParserConfig.class, officeParserConfig);

        XMLResult xmlResult = getXML("testEXCEL_headers_footers.xls", context);
        assertEquals("application/vnd.ms-excel", xmlResult.metadata.get(HttpHeaders.CONTENT_TYPE));
        String content = xmlResult.xml;
        assertContains("John Smith1", content);
        assertContains("John Smith50", content);
        assertContains("1 Corporate HQ", content);
        assertNotContained("Header - Corporate Spreadsheet", content);
        assertNotContained("Header - For Internal Use Only", content);
        assertNotContained("Header - Author: John Smith", content);
        assertNotContained("Footer - Corporate Spreadsheet", content);
        assertNotContained("Footer - For Internal Use Only", content);
        assertNotContained("Footer - Author: John Smith", content);

        //now test configuration via tika-config
        Parser configuredParser = TikaLoader.load(
                getConfigPath(ExcelParserTest.class, "tika-config-headers-footers.json"))
                .loadAutoDetectParser();
        content = getXML("testEXCEL_headers_footers.xls", configuredParser).xml;
        assertContains("John Smith1", content);
        assertContains("John Smith50", content);
        assertContains("1 Corporate HQ", content);
        assertNotContained("Header - Corporate Spreadsheet", content);
        assertNotContained("Header - For Internal Use Only", content);
        assertNotContained("Header - Author: John Smith", content);
        assertNotContained("Footer - Corporate Spreadsheet", content);
        assertNotContained("Footer - For Internal Use Only", content);
        assertNotContained("Footer - Author: John Smith", content);
    }


    @Test
    public void testHyperlinksInXLS() throws Exception {
        String xml = getXML("testEXCEL_hyperlinks.xls").xml;
        //external url
        assertContains("<a href=\"http://tika.apache.org/\">", xml);
        //mail url
        assertContains("<a href=\"mailto:user@tika.apache.org?subject=help\">", xml);
        //external linked file
        assertContains("<a href=\"linked_file.txt.htm\">", xml);

        //TODO: not extracting these yet
        //link on textbox
//        assertContains("<a href=\"http://tika.apache.org/1.12/gettingstarted.html\">", xml);
    }


    @Test
    public void testBigIntegersWGeneralFormat() throws Exception {
        //TIKA-2025
        String xml = getXML("testEXCEL_big_numbers.xls").xml;
        assertContains("123456789012345", xml);//15 digit number
        assertContains("123456789012346", xml);//15 digit formula
        Locale locale = LocaleUtil.getUserLocale();
        DecimalFormatSymbols symbols = new DecimalFormatSymbols(locale);
        //16 digit number is treated as scientific notation as is the 16 digit formula
        assertContains("1" + symbols.getDecimalSeparator() + "23456789012345E+15</td>\t" + "<td>1" +
                symbols.getDecimalSeparator() + "23456789012345E+15", xml);
    }

    @Test
    public void testMacros() throws Exception {
        //test default is "don't extract macros"
        for (Metadata metadata : getRecursiveMetadata("testEXCEL_macro.xls")) {
            if (metadata.get(HttpHeaders.CONTENT_TYPE).equals("text/x-vbasic")) {
                fail("Shouldn't have extracted macros as default");
            }
        }

        //now test that they were extracted
        ParseContext context = new ParseContext();
        OfficeParserConfig officeParserConfig = new OfficeParserConfig();
        officeParserConfig.setExtractMacros(true);
        context.set(OfficeParserConfig.class, officeParserConfig);

        Metadata minExpected = new Metadata();
        minExpected.addTrusted(TikaCoreProperties.TIKA_CONTENT.getName(), "Sub Dirty()");
        minExpected.addTrusted(TikaCoreProperties.TIKA_CONTENT.getName(), "dirty dirt dirt");
        minExpected.add(HttpHeaders.CONTENT_TYPE, "text/x-vbasic");
        minExpected.add(TikaCoreProperties.EMBEDDED_RESOURCE_TYPE,
                TikaCoreProperties.EmbeddedResourceType.MACRO.toString());

        assertContainsAtLeast(minExpected, getRecursiveMetadata("testEXCEL_macro.xls", context));

        //test configuring via config file
        Parser parser = TikaLoader.load(
                getConfigPath(ExcelParserTest.class, "tika-config-macros.json"))
                .loadAutoDetectParser();
        assertContainsAtLeast(minExpected, getRecursiveMetadata("testEXCEL_macro.xls", parser));
    }

    @Test
    public void testTextBox() throws Exception {
        String xml = getXML("testEXCEL_textbox.xls").xml;
        assertContains("autoshape", xml);
    }

    //TIKA-2346
    @Test
    public void testTurningOffTextBoxExtractionExcel() throws Exception {
        ParseContext pc = new ParseContext();
        OfficeParserConfig officeParserConfig = new OfficeParserConfig();
        officeParserConfig.setIncludeShapeBasedContent(false);
        pc.set(OfficeParserConfig.class, officeParserConfig);
        String xml = getXML("testEXCEL_textbox.xls", pc).xml;
        assertNotContained("autoshape", xml);
    }

    @Test
    public void testPhoneticStrings() throws Exception {
        //This unit test and test file come from Apache POI 51519.xlsx

        //test default concatenates = true
        assertContains("\u65E5\u672C\u30AA\u30E9\u30AF\u30EB \u30CB\u30DB\u30F3",
                getXML("testEXCEL_phonetic.xls").xml);

        //test turning it off
        OfficeParserConfig officeParserConfig = new OfficeParserConfig();
        officeParserConfig.setConcatenatePhoneticRuns(false);
        ParseContext pc = new ParseContext();
        pc.set(OfficeParserConfig.class, officeParserConfig);
        assertNotContained("\u65E5\u672C\u30AA\u30E9\u30AF\u30EB \u30CB\u30DB\u30F3",
                getXML("testEXCEL_phonetic.xls", pc).xml);

        //test configuring via config file
        Parser parser = TikaLoader.load(
                getConfigPath(ExcelParserTest.class, "tika-config-exclude-phonetic.json"))
                .loadAutoDetectParser();
        assertNotContained("\u65E5\u672C\u30AA\u30E9\u30AF\u30EB \u30CB\u30DB\u30F3",
                getXML("testEXCEL_phonetic.xls", parser).xml);

    }

    @Test
    public void testLabelsAreExtracted() throws Exception {
        String xml = getXML("testEXCEL_labels-govdocs-515858.xls").xml;
        assertContains("Morocco", xml);
    }

    @Test
    public void testWorkBookInCapitals() throws Exception {
        String xml = getXML("testEXCEL_WORKBOOK_in_capitals.xls").xml;
        assertContains("Inventarliste", xml);
    }

    @Test
    public void testDateFormat() throws Exception {
        Parser p = TikaLoader.load(
                getConfigPath(ExcelParserTest.class, "tika-config-custom-date-override.json"))
                .loadAutoDetectParser();
        String xml = getXML("testEXCEL_dateFormats.xls", p).xml;
        assertContains("2018-09-20", xml);
        assertContains("1996-08-10", xml);
    }

    @Test
    public void testExtraMetadata() throws Exception {
        List<Metadata> metadataList = getRecursiveMetadata("testEXCEL_extra_metadata.xls");
        Metadata m = metadataList.get(0);
        assertEquals("Unknown Author", m.getValues(Office.COMMENT_PERSONS)[0]);
        assertEquals("true", m.get(Office.HAS_HIDDEN_COLUMNS));
        assertEquals("true", m.get(Office.HAS_HIDDEN_ROWS));
        assertEquals("true", m.get(Office.PROTECTED_WORKSHEET));
        assertEquals("hidden-sheet", m.getValues(Office.HIDDEN_SHEET_NAMES)[0]);
        assertEquals("very-hidden-sheet", m.getValues(Office.VERY_HIDDEN_SHEET_NAMES)[0]);
        assertEquals("true", m.get(Office.HAS_COMMENTS));
        assertEquals("true", m.get(Office.HAS_HIDDEN_COLUMNS));
    }

    /**
     * Test extraction of external data connections from XLSX files.
     * These can be used to exfiltrate data or load malicious content.
     */
    @Test
    public void testDataConnections() throws Exception {
        List<Metadata> metadataList = getRecursiveMetadata("testDataConnections.xlsx");
        Metadata m = metadataList.get(0);
        // Check metadata flags are set
        assertEquals("true", m.get(Office.HAS_DATA_CONNECTIONS));
        assertEquals("true", m.get(Office.HAS_WEB_QUERIES));

        String xml = getXML("testDataConnections.xlsx").xml;
        // Test web query extraction
        assertContains("class=\"external-ref-webQuery\"", xml);
        assertContains("http://example.com/data.html", xml);
        // Test database connection extraction
        assertContains("class=\"external-ref-dbConnection\"", xml);
        assertContains("db.example.org", xml);
        // Test text file import
        assertContains("class=\"external-ref-textFileImport\"", xml);
        assertContains("http://example.net/data.csv", xml);
    }

    /**
     * Test detection of DDE links in Excel files.
     * DDE (Dynamic Data Exchange) links are a security risk as they can execute commands.
     */
    @Test
    public void testDdeLinks() throws Exception {
        List<Metadata> metadataList = getRecursiveMetadata("testDdeLink.xlsx");
        Metadata m = metadataList.get(0);
        // Check DDE link metadata flag is set
        assertEquals("true", m.get(Office.HAS_DDE_LINKS));
        // Also check external links flag since DDE is in externalLinks
        assertEquals("true", m.get(Office.HAS_EXTERNAL_LINKS));

        String xml = getXML("testDdeLink.xlsx").xml;
        // Test DDE link extraction (service|topic format)
        assertContains("class=\"external-ref-ddeLink\"", xml);
        assertContains("cmd|", xml);
    }

    @Test
    public void testXlsPictureSheetNumbers() throws Exception {
        // testEXCEL_1img.xls has a single embedded image on sheet 1.
        List<Metadata> metadataList = getRecursiveMetadata("testEXCEL_1img.xls");
        int imagesChecked = 0;
        for (Metadata m : metadataList) {
            int[] sheets = m.getIntValues(Office.SHEET_NUMBERS);
            if (sheets.length == 0) {
                continue;
            }
            assertArrayEquals(new int[]{1}, sheets,
                    "embedded resource should be tagged with sheet 1");
            assertEquals("1", m.get(Office.SHEET_NUMBER));
            imagesChecked++;
        }
        assertTrue(imagesChecked > 0, "expected at least one image with sheet metadata");
    }

    @Test
    public void testXlsCorruptPictureKeepsText() throws Exception {
        // testEXCEL_corruptPicture.xls is testEXCEL_1img.xls with the length of the
        // picture's blip record set to -65536. The broken picture must be recorded as an
        // embedded stream exception on the container, not fail the whole parse.
        List<Metadata> metadataList = getRecursiveMetadata("testEXCEL_corruptPicture.xls");
        Metadata container = metadataList.get(0);
        assertNull(container.get(TikaCoreProperties.CONTAINER_EXCEPTION));
        assertContains("Sheet1", container.get(TikaCoreProperties.TIKA_CONTENT));
        assertNotNull(container.get(TikaCoreProperties.TIKA_META_EXCEPTION_EMBEDDED_STREAM));
        assertEquals(1, metadataList.size());
    }

    @Test
    public void testXlsxPictureSheetNumbers() throws Exception {
        // testEXCEL_1img.xlsx has a single image referenced from sheet1
        // (sheet2 has no drawing).  The embedded image's metadata should
        // therefore carry SHEET_NUMBERS=[1] and SHEET_NUMBER=1.
        List<Metadata> metadataList = getRecursiveMetadata("testEXCEL_1img.xlsx");
        int imagesChecked = 0;
        for (Metadata m : metadataList) {
            String path = m.get(TikaCoreProperties.INTERNAL_PATH);
            if (path == null || !path.startsWith("/xl/media/")) {
                continue;
            }
            assertArrayEquals(new int[]{1}, m.getIntValues(Office.SHEET_NUMBERS),
                    "image " + path + " should be tagged with sheet 1");
            assertEquals("1", m.get(Office.SHEET_NUMBER),
                    "SHEET_NUMBER should equal 1 for single-sheet image: " + path);
            imagesChecked++;
        }
        assertEquals(1, imagesChecked, "expected exactly one embedded image");
    }

    @Test
    public void testXlsxAllPicturesOnSheet1() throws Exception {
        // testEXCEL_embeded.xlsx has images referenced from sheet1 (one
        // via drawing1.xml, several via vmlDrawing1.vml).  Every image
        // under /xl/media/ should carry SHEET_NUMBERS=[1] and
        // SHEET_NUMBER=1.  Don't hardcode the count — embedded OLE
        // objects can contribute additional preview thumbnails through
        // their own paths.
        List<Metadata> metadataList = getRecursiveMetadata("testEXCEL_embeded.xlsx");
        int imagesChecked = 0;
        for (Metadata m : metadataList) {
            String path = m.get(TikaCoreProperties.INTERNAL_PATH);
            if (path == null || !path.startsWith("/xl/media/")) {
                continue;
            }
            assertArrayEquals(new int[]{1}, m.getIntValues(Office.SHEET_NUMBERS),
                    "image " + path + " should be tagged with sheet 1");
            assertEquals("1", m.get(Office.SHEET_NUMBER), path);
            imagesChecked++;
        }
        assertTrue(imagesChecked >= 4, "expected at least four embedded images, got " + imagesChecked);
    }

    // POI 6.0.0 throws from SimpleFraction for the second value once the format is cached
    @Test
    public void testFractionOverflowKeepsSheet() throws Exception {
        ByteArrayOutputStream bos = new ByteArrayOutputStream();
        try (HSSFWorkbook wb = new HSSFWorkbook()) {
            HSSFCellStyle style = wb.createCellStyle();
            style.setDataFormat(wb.createDataFormat().getFormat("#\\ ???/???"));
            HSSFSheet sheet = wb.createSheet();
            double[] values = {1.25, 0.00308641975308642};
            for (int i = 0; i < values.length; i++) {
                sheet.createRow(i).createCell(0).setCellValue(values[i]);
                sheet.getRow(i).getCell(0).setCellStyle(style);
            }
            sheet.createRow(2).createCell(0).setCellValue("after");
            wb.write(bos);
        }
        String xml;
        try (TikaInputStream tis = TikaInputStream.get(bos.toByteArray())) {
            xml = getXML(tis, AUTO_DETECT_PARSER, new Metadata()).xml;
        }
        assertContains("1   1/4", xml);
        // falls back to General; POI 6.0.1 shows this as "1/324"
        assertContains("0.0030864198", xml);
        assertContains("after", xml);
    }

    //TIKA-5071
    @Test
    public void testSupSub() throws Exception {
        for (String file : new String[]{"testEXCEL_supSub.xls", "testEXCEL_supSub.xlsx"}) {
            String xml = getXML(file).xml;
            assertContains("Article 5<sup>1</sup> says water is H<sub>2</sub>O", xml);
            assertContains("<sup>34</sup>5 is the article for boron", xml);
            assertContains("<sub>9</sub>32 is the article for hydrogen", xml);
            assertContains("The article for bronze is 38<sup>12</sup>", xml);
            assertContains("Article 7 says oxygen is O<sub>2</sub>", xml);
            assertContains("<sup>3</sup>6 is the article for silver whereas gold is article 12<sup>4</sup>", xml);
            assertContains("<sub>3</sub>7 is the article for silver whereas gold is article 13<sub>4</sub>", xml);
            assertContains("Article 5<sup>1 2</sup> says more about water", xml);
            assertContains("Article 7<sub>3 5</sub> says more about oxygen", xml);
            assertContains("Article 5<sup>1&lt;5&gt;</sup> says more about water", xml);
            assertContains("Article 7<sub>3&lt;8&gt;</sub> says more about oxygen", xml);
            assertContains("Article 7<sub>2</sub><sup>19</sup> says more about oxygen", xml);
            // number cells whose font is superscript or subscript
            assertContains("<td><sup>805</sup></td>", xml);
            assertContains("<td><sub>219</sub></td>", xml);
            assertNotContained("Article 51 says", xml);

            // the text keeps the characters, without the formatting
            assertContains("Article 51 says water is H2O", getText(file));
        }
    }

    //TIKA-5071 font index 5 is the fifth FONT record (there is no font 4)
    @Test
    public void testSupSubFontIndexAndCellFont() throws Exception {
        ByteArrayOutputStream bos = new ByteArrayOutputStream();
        try (HSSFWorkbook wb = new HSSFWorkbook()) {
            HSSFFont sup = wb.createFont();
            sup.setTypeOffset(Font.SS_SUPER);
            HSSFFont sub = wb.createFont();
            sub.setTypeOffset(Font.SS_SUB);
            HSSFCellStyle subStyle = wb.createCellStyle();
            subStyle.setFont(sub);
            HSSFRow row = wb.createSheet().createRow(0);
            HSSFRichTextString rich = new HSSFRichTextString("E = mc2");
            rich.applyFont(6, 7, sup);
            row.createCell(0).setCellValue(rich);
            // the cell's own font is subscript
            HSSFCell text = row.createCell(1);
            text.setCellValue("n");
            text.setCellStyle(subStyle);
            HSSFCell number = row.createCell(2);
            number.setCellValue(219);
            number.setCellStyle(subStyle);
            row.createCell(3).setCellValue(5);
            // in a subscript cell, a format run's own font replaces the cell's font
            HSSFFont bold = wb.createFont();
            bold.setBold(true);
            HSSFRichTextString allBold = new HSSFRichTextString("pq");
            allBold.applyFont(0, 2, bold);
            HSSFCell allBoldCell = row.createCell(4);
            allBoldCell.setCellValue(allBold);
            allBoldCell.setCellStyle(subStyle);
            HSSFRichTextString tailBold = new HSSFRichTextString("rs");
            tailBold.applyFont(1, 2, bold);
            HSSFCell tailBoldCell = row.createCell(5);
            tailBoldCell.setCellValue(tailBold);
            tailBoldCell.setCellStyle(subStyle);
            wb.write(bos);
        }
        String xml;
        try (TikaInputStream tis = TikaInputStream.get(bos.toByteArray())) {
            xml = getXML(tis, AUTO_DETECT_PARSER, new Metadata()).xml;
        }
        assertContains("<td>E = mc<sup>2</sup></td>", xml);
        assertContains("<td><sub>n</sub></td>", xml);
        assertContains("<td><sub>219</sub></td>", xml);
        assertContains("<td>5</td>", xml);
        assertContains("<td>pq</td>", xml);
        assertContains("<td><sub>r</sub>s</td>", xml);
    }

    //TIKA-5071 the phonetic reading follows a superscript cell as plain text
    @Test
    public void testSupSubPhonetic() throws Exception {
        String base = "日本オラクル";
        ByteArrayOutputStream bos = new ByteArrayOutputStream();
        try (HSSFWorkbook wb = new HSSFWorkbook(
                getResourceAsStream("/test-documents/testEXCEL_phonetic.xls"))) {
            HSSFFont sup = wb.createFont();
            sup.setTypeOffset(Font.SS_SUPER);
            HSSFCellStyle supStyle = wb.createCellStyle();
            supStyle.setFont(sup);
            HSSFSheet sheet = wb.getSheetAt(0);
            for (int r = sheet.getFirstRowNum(); r <= sheet.getLastRowNum(); r++) {
                HSSFRow row = sheet.getRow(r);
                for (int c = 0; row != null && c < row.getLastCellNum(); c++) {
                    HSSFCell cell = row.getCell(c);
                    if (cell != null && cell.toString().contains(base)) {
                        cell.setCellStyle(supStyle);
                    }
                }
            }
            wb.write(bos);
        }
        String xml;
        try (TikaInputStream tis = TikaInputStream.get(bos.toByteArray())) {
            xml = getXML(tis, AUTO_DETECT_PARSER, new Metadata()).xml;
        }
        assertContains("<sup>" + base + "</sup> ニホン", xml);
    }
}
