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
package org.apache.tika.parser.microsoft.ooxml;

import static java.nio.charset.StandardCharsets.UTF_8;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTimeoutPreemptively;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.ByteArrayOutputStream;
import java.time.Duration;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

import org.junit.jupiter.api.Test;

import org.apache.tika.TikaTest;
import org.apache.tika.io.TikaInputStream;
import org.apache.tika.metadata.Metadata;
import org.apache.tika.metadata.Office;
import org.apache.tika.metadata.TikaCoreProperties;
import org.apache.tika.parser.ParseContext;
import org.apache.tika.parser.microsoft.OfficeParserConfig;

public class OOXMLPoiParityTest extends TikaTest {

    private static final String REL =
            "http://schemas.openxmlformats.org/officeDocument/2006/relationships";
    private static final String PKG_REL =
            "http://schemas.openxmlformats.org/package/2006/relationships";
    private static final String PML =
            "http://schemas.openxmlformats.org/presentationml/2006/main";
    private static final String DML = "http://schemas.openxmlformats.org/drawingml/2006/main";
    private static final String P188 =
            "http://schemas.microsoft.com/office/powerpoint/2018/8/main";
    private static final String MS_REL =
            "http://schemas.microsoft.com/office/2018/10/relationships";
    private static final String WML = "xmlns:w=\"http://schemas.openxmlformats.org/"
            + "wordprocessingml/2006/main\"";

    @Test
    public void testXlsxEscapes() throws Exception {
        String sst = "<sst " + sml(false) + ">"
                + "<si><t>line1_x000D__x000A_line2</t></si>"
                + "<si><t>_x0041_BC</t></si>"
                + "<si><r><t>run_x0042_</t></r><r><rPr><b/></rPr><t>two</t></r></si>"
                // _x005F_ escapes the underscore of a literal _xHHHH_
                + "<si><t>lit_x005F_x0041_</t></si>"
                + "<si><t>not_x00G1_hex_x41_short_x0041</t></si>"
                + "</sst>";
        String sheet = "<worksheet " + sml(false) + "><sheetData><row r=\"1\">"
                + "<c r=\"A1\" t=\"s\"><v>0</v></c><c r=\"B1\" t=\"s\"><v>1</v></c>"
                + "<c r=\"C1\" t=\"s\"><v>2</v></c><c r=\"D1\" t=\"s\"><v>3</v></c>"
                + "<c r=\"E1\" t=\"s\"><v>4</v></c>"
                + "<c r=\"F1\" t=\"inlineStr\"><is><t>in_x0043_line</t></is></c>"
                + "<c r=\"G1\" t=\"str\"><f>\"x\"</f><v>formula_x0044_</v></c>"
                // a run that closes inside a <t> ends before the <t> is decoded
                + "<c r=\"H1\" t=\"inlineStr\"><is><t>_x0041__x0041_<r><rPr>"
                + "<vertAlign val=\"superscript\"/></rPr>BB</r></t></is></c>"
                + "</row></sheetData></worksheet>";
        String comments = "<comments " + sml(false) + "><authors><author>Author</author>"
                + "</authors><commentList><comment ref=\"A1\" authorId=\"0\"><text><r>"
                + "<t>com_x0046_ment</t></r></text></comment></commentList></comments>";
        String xml = parse(xlsx(sst, sheet, comments, false, false));
        assertContains("line1\r\nline2", xml.replace("&#13;", "\r"));
        assertContains("<td>ABC</td>", xml);
        assertContains("<td>runBtwo</td>", xml);
        assertContains("<td>lit_x0041_</td>", xml);
        assertContains("<td>not_x00G1_hex_x41_short_x0041</td>", xml);
        assertContains("<td>inCline</td>", xml);
        assertContains("<td>formulaD</td>", xml);
        assertContains("<td>AABB</td>", xml);
        assertContains("comFment", xml);
    }

    @Test
    public void testXStringDecoder() {
        assertEquals("A", XStringDecoder.decode("_x0041_"));
        assertEquals("aAb", XStringDecoder.decode("a_x0041_b"));
        assertEquals("AB", XStringDecoder.decode("_x0041__x0042_"));
        assertEquals("_x0041_", XStringDecoder.decode("_x005F_x0041_"));
        assertEquals("_x_x0041", XStringDecoder.decode("_x_x0041"));
        assertEquals("_xA", XStringDecoder.decode("_x_x0041_"));
        assertEquals("_x004", XStringDecoder.decode("_x004"));
        // a surrogate pair is two escapes
        assertEquals("\uD83D\uDE00", XStringDecoder.decode("_xD83D__xDE00_"));
        assertEquals("_x\u0661234_", XStringDecoder.decode("_x\u0661234_"));
    }

    @Test
    public void testXStringDecoderIsLinear() {
        String escapes = "_x0041_".repeat(2_000_000);
        assertEquals("A".repeat(2_000_000), assertTimeoutPreemptively(Duration.ofSeconds(10),
                () -> XStringDecoder.decode(escapes)));
    }

    @Test
    public void testPptxModernComments() throws Exception {
        String alice = "{11111111-AAAA-4BBB-8CCC-000000000001}";
        String bob = "{11111111-AAAA-4BBB-8CCC-000000000002}";
        String authors = "<p188:authorLst xmlns:p188=\"" + P188 + "\">"
                + "<p188:author id=\"" + alice + "\" name=\"Alice Author\" initials=\"AA\" "
                + "userId=\"a\" providerId=\"AD\"/>"
                + "<p188:author id=\"" + bob + "\" name=\"Bob Builder\" userId=\"b\" "
                + "providerId=\"AD\"/></p188:authorLst>";
        // the replies come before the text of the comment they reply to
        String comments = "<p188:cmLst xmlns:p188=\"" + P188 + "\" xmlns:a=\"" + DML + "\">"
                + "<p188:cm id=\"{22222222-AAAA-4BBB-8CCC-000000000001}\" authorId=\"" + alice
                + "\" created=\"2026-12-21T09:30:00.000\">"
                + "<p188:replyLst><p188:reply id=\"{22222222-AAAA-4BBB-8CCC-000000000002}\" "
                + "authorId=\"" + bob + "\" created=\"2026-12-21T09:31:00.000\">"
                + "<p188:txBody><a:bodyPr/><a:lstStyle/><a:p><a:r><a:t>First reply</a:t></a:r>"
                + "</a:p><a:p><a:r><a:t>second line</a:t></a:r></a:p></p188:txBody>"
                + "</p188:reply></p188:replyLst>"
                + "<p188:txBody><a:bodyPr/><a:lstStyle/><a:p><a:r><a:t>Open thread: a question"
                + "</a:t></a:r></a:p></p188:txBody></p188:cm>"
                + "<p188:cm id=\"{22222222-AAAA-4BBB-8CCC-000000000004}\" authorId=\"" + bob
                + "\" status=\"resolved\" created=\"2026-12-21T09:30:00.000\">"
                + "<p188:txBody><a:bodyPr/><a:lstStyle/><a:p><a:r><a:t>Resolved thread: please fix"
                + "</a:t></a:r></a:p></p188:txBody></p188:cm></p188:cmLst>";
        XMLResult r = parseResult(zip(pptxParts(authors, comments)));
        assertContains("<p class=\"slide-comment\"><b>Alice Author (AA)</b>"
                + "Open thread: a question</p>", r.xml);
        assertContains("<p class=\"slide-comment-reply\"><b>Bob Builder</b>First reply\n"
                + "second line</p>", r.xml);
        assertContains("<p class=\"slide-comment\"><b>Bob Builder</b>"
                + "Resolved thread: please fix</p>", r.xml);
        assertTrue(r.xml.indexOf("Open thread") < r.xml.indexOf("First reply"));
        assertEquals(List.of("Alice Author", "Bob Builder"), sorted(
                r.metadata.getValues(Office.COMMENT_PERSONS)));
    }

    @Test
    public void testDocxSymEx() throws Exception {
        String xml = getXML("testWORD_symEx.docx").xml;
        assertContains("Symbols: [\uD83D\uDE00] [\uD835\uDFD8]", xml);
    }

    @Test
    public void testDocxSymExInAlternateContent() throws Exception {
        String document = "<w:document " + WML + " xmlns:mc=\"http://schemas.openxmlformats.org/"
                + "markup-compatibility/2006\" xmlns:w16se=\"http://schemas.microsoft.com/office/"
                + "word/2015/wordml/symex\"><w:body><w:p><w:r><w:t>emoji [</w:t>"
                + "<mc:AlternateContent><mc:Choice Requires=\"w16se\"><w16se:symEx "
                + "w16se:font=\"Segoe UI Emoji\" w16se:char=\"1F600\"/></mc:Choice>"
                + "<mc:Fallback><w:t>\uD83D\uDE00</w:t></mc:Fallback></mc:AlternateContent>"
                + "<w:t>]</w:t></w:r></w:p></w:body></w:document>";
        byte[] docx = zip(docxParts(document));
        for (boolean preferChoice : new boolean[]{true, false}) {
            OfficeParserConfig config = new OfficeParserConfig();
            config.setPreferAlternateContentChoice(preferChoice);
            ParseContext context = new ParseContext();
            context.set(OfficeParserConfig.class, config);
            try (TikaInputStream tis = TikaInputStream.get(docx)) {
                assertContains("emoji [\uD83D\uDE00]",
                        getXML(tis, AUTO_DETECT_PARSER, new Metadata(), context).xml);
            }
        }
    }

    @Test
    public void testDocxSym() throws Exception {
        String document = "<w:document " + WML + "><w:body>"
                + "<w:p><w:r><w:t>Temp 25</w:t></w:r><w:r><w:sym w:font=\"Symbol\" "
                + "w:char=\"F0B0\"/></w:r><w:r><w:t>C</w:t></w:r></w:p>"
                + "<w:p><w:r><w:t>Limit [</w:t><w:sym w:font=\"Symbol\" w:char=\"F0A3\"/>"
                // the same character without the private use offset
                + "<w:sym w:font=\"Symbol\" w:char=\"00A3\"/><w:t>] 5 mg</w:t></w:r></w:p>"
                + "<w:p><w:r><w:t>not from POI [</w:t>" + symbols("F027", "F05C", "F0AC", "F0B5",
                        "F0B7", "F0C1", "F07F", "F0F0", "F0FF") + "<w:t>]</w:t></w:r></w:p>"
                + "<w:p><w:r><w:t>none [</w:t><w:sym w:font=\"Wingdings\" w:char=\"F0FC\"/>"
                + "<w:sym w:font=\"Symbol\" w:char=\"zz\"/><w:sym w:font=\"Symbol\" "
                + "w:char=\"-1\"/><w:sym w:font=\"Symbol\" w:char=\"7FFFFFFF\"/>"
                + "<w:sym w:font=\"Symbol\"/><w:sym w:char=\"F0B0\"/><w:t>]</w:t></w:r></w:p>"
                + "</w:body></w:document>";
        String xml;
        try (TikaInputStream tis = TikaInputStream.get(zip(docxParts(document)))) {
            xml = getXML(tis, AUTO_DETECT_PARSER, new Metadata(), new ParseContext()).xml;
        }
        assertContains("Temp 25\u00B0C", xml);
        assertContains("Limit [\u2264\u2264] 5 mg", xml);
        assertContains("not from POI [\u220B\u2234\u2190\u221D\u2022\u2111]", xml);
        assertContains("none []", xml);
    }

    private static String symbols(String... codes) {
        StringBuilder sb = new StringBuilder();
        for (String code : codes) {
            sb.append("<w:sym w:font=\"Symbol\" w:char=\"").append(code).append("\"/>");
        }
        return sb.toString();
    }

    @Test
    public void testDocxSymbolsInExcludedText() throws Exception {
        String run = "<w:r>" + symbols("F0B0") + "<w16se:symEx w16se:font=\"Segoe UI Emoji\" "
                + "w16se:char=\"1F600\"/></w:r>";
        String deleted = "<w:del w:id=\"1\" w:author=\"a\">" + run + "</w:del>";
        String movedFrom = "<w:moveFrom w:id=\"1\" w:author=\"a\">" + run + "</w:moveFrom>";
        String textBox = "<w:r><w:pict><v:shape><v:textbox><w:txbxContent><w:p>" + run
                + "</w:p></w:txbxContent></v:textbox></v:shape></w:pict></w:r>";
        for (String excluded : new String[]{deleted, movedFrom, textBox}) {
            String document = "<w:document " + WML + " xmlns:v=\"urn:schemas-microsoft-com:vml\" "
                    + "xmlns:w16se=\"http://schemas.microsoft.com/office/word/2015/wordml/symex\">"
                    + "<w:body><w:p>" + excluded + "</w:p></w:body></w:document>";
            byte[] docx = zip(docxParts(document));
            for (boolean include : new boolean[]{true, false}) {
                OfficeParserConfig config = new OfficeParserConfig();
                config.setIncludeDeletedContent(include);
                config.setIncludeMoveFromContent(include);
                config.setIncludeShapeBasedContent(include);
                ParseContext context = new ParseContext();
                context.set(OfficeParserConfig.class, config);
                try (TikaInputStream tis = TikaInputStream.get(docx)) {
                    String xml = getXML(tis, AUTO_DETECT_PARSER, new Metadata(), context).xml;
                    assertEquals(include, xml.contains("\u00B0"), excluded);
                    assertEquals(include, xml.contains("\uD83D\uDE00"), excluded);
                }
            }
        }
    }

    @Test
    public void testDocxSymbolsInFieldInstruction() throws Exception {
        String degree = symbols("F0B0") + "<w16se:symEx w16se:font=\"Segoe UI Emoji\" "
                + "w16se:char=\"1F600\"/>";
        String begin = "<w:r><w:fldChar w:fldCharType=\"begin\"/></w:r>";
        String separate = "<w:r><w:fldChar w:fldCharType=\"separate\"/></w:r>";
        String end = "<w:r><w:fldChar w:fldCharType=\"end\"/></w:r>";
        String document = "<w:document " + WML
                + " xmlns:w16se=\"http://schemas.microsoft.com/office/word/2015/wordml/symex\">"
                // an index entry has an instruction and no result
                + "<w:body><w:p><w:r><w:t>at 25</w:t>" + symbols("F0B0") + "<w:t>C</w:t></w:r>"
                + begin + "<w:r><w:instrText> XE \"25</w:instrText>" + degree
                + "<w:instrText>C\" </w:instrText></w:r>" + end
                // text again once the field has ended
                + "<w:r>" + symbols("F0B3") + "</w:r></w:p>"
                + "<w:p>" + begin + "<w:r><w:instrText> QUOTE </w:instrText>" + degree + "</w:r>"
                + separate + "<w:r><w:t>result [</w:t>" + symbols("F0A3") + "<w:t>]</w:t></w:r>"
                + end + "</w:p></w:body></w:document>";
        String xml;
        try (TikaInputStream tis = TikaInputStream.get(zip(docxParts(document)))) {
            xml = getXML(tis, AUTO_DETECT_PARSER, new Metadata(), new ParseContext()).xml;
        }
        assertContains("at 25\u00B0C", xml);
        assertContains("result [\u2264]", xml);
        assertContains("\u2265", xml);
        assertEquals(1, xml.chars().filter(c -> c == '\u00B0').count(), xml);
        assertFalse(xml.contains("\uD83D\uDE00"), xml);
    }

    @Test
    public void testDocxSymbolsInPhoneticGuide() throws Exception {
        String document = "<w:document " + WML
                + " xmlns:w16se=\"http://schemas.microsoft.com/office/word/2015/wordml/symex\">"
                + "<w:body><w:p><w:r><w:ruby><w:rt><w:r><w:t>rt</w:t>" + symbols("F0B0")
                + "<w16se:symEx w16se:font=\"Segoe UI Emoji\" w16se:char=\"1F600\"/></w:r></w:rt>"
                + "<w:rubyBase><w:r><w:t>base</w:t></w:r></w:rubyBase></w:ruby></w:r></w:p>"
                + "</w:body></w:document>";
        byte[] docx = zip(docxParts(document));
        for (boolean concatenate : new boolean[]{true, false}) {
            OfficeParserConfig config = new OfficeParserConfig();
            config.setConcatenatePhoneticRuns(concatenate);
            ParseContext context = new ParseContext();
            context.set(OfficeParserConfig.class, config);
            try (TikaInputStream tis = TikaInputStream.get(docx)) {
                String xml = getXML(tis, AUTO_DETECT_PARSER, new Metadata(), context).xml;
                assertContains(concatenate ? "base (rt\u00B0\uD83D\uDE00)" : "base", xml);
                assertEquals(concatenate, xml.contains("\u00B0"), xml);
                assertEquals(concatenate, xml.contains("\uD83D\uDE00"), xml);
            }
        }
    }

    @Test
    public void testDocxSdtRowsAndRuns() throws Exception {
        assertContains("<td>SDT Cell 1</td>\t<td>SDT Cell 2</td>",
                getXML("testWORD_sdt_table_row.docx").xml);
        String xml = getXML("testWORD_sdt_paragraph.docx").xml;
        assertContains("<p>Before <b>SDT Run with RPr</b> After</p>", xml);
        assertContains("<p>Before No RPr SDT Run without RPr After</p>", xml);
        assertContains("<p><b>First</b> Middle <i>Second</i></p>", xml);
    }

    @Test
    public void testXlsxThreadedComment() throws Exception {
        XMLResult r = getXML("testEXCEL_threaded_comment.xlsx");
        assertContains("<div class=\"threaded-comment\"><p>testing", r.xml);
        assertEquals("true", r.metadata.get(Office.HAS_COMMENTS));
    }

    @Test
    public void testStrictXlsxRelatedParts() throws Exception {
        String sst = "<sst " + sml(true) + "><si><t>strict cell</t></si></sst>";
        String sheet = "<worksheet " + sml(true) + " xmlns:r=\"http://purl.oclc.org/"
                + "ooxml/officeDocument/relationships\"><sheetData><row r=\"1\">"
                + "<c r=\"A1\" t=\"s\"><v>0</v></c>"
                + "<c r=\"B1\" t=\"inlineStr\"><is><t>inline</t></is></c>"
                // an index past the end of the shared strings is an empty cell
                + "<c r=\"C1\" t=\"s\"><v>99</v></c>"
                + "<c r=\"D1\" t=\"d\"><v>2008-01-04T00:00:00Z</v></c>"
                + "<c r=\"E1\" s=\"1\" t=\"d\"><v>2008-01-04T00:00:00Z</v></c>"
                + "<c r=\"F1\" s=\"1\" t=\"d\"><v>2008-01-05</v></c>"
                + "<c r=\"G1\" s=\"1\" t=\"d\"><v>not a date</v></c>"
                + "</row></sheetData><hyperlinks><hyperlink ref=\"A1\" r:id=\"rId2\"/>"
                + "</hyperlinks><drawing r:id=\"rId3\"/></worksheet>";
        String comments = "<comments " + sml(true) + "><authors><author>Author</author>"
                + "</authors><commentList><comment ref=\"A1\" authorId=\"0\"><text><r>"
                + "<t>strict comment</t></r></text></comment></commentList></comments>";
        Map<String, String> parts = xlsxParts(sst, sheet, comments, true, false);
        String rel = "http://purl.oclc.org/ooxml/officeDocument/relationships";
        parts.put("xl/worksheets/_rels/sheet1.xml.rels", "<Relationships xmlns=\"" + PKG_REL
                + "\">" + rel("rId1", rel + "/comments", "../comments1.xml")
                + "<Relationship Id=\"rId2\" Type=\"" + rel + "/hyperlink\" "
                + "Target=\"http://tika.apache.org/strict\" TargetMode=\"External\"/>"
                + rel("rId3", rel + "/drawing", "../drawings/drawing1.xml")
                + rel("rId4", rel + "/package", "../embeddings/note.txt")
                + "</Relationships>");
        parts.put("[Content_Types].xml", parts.get("[Content_Types].xml").replace("</Types>",
                override("/xl/embeddings/note.txt", "text/plain")
                        + override("/xl/embeddings/chart.txt", "text/plain") + "</Types>"));
        parts.put("xl/embeddings/note.txt", "strict embedded");
        parts.put("xl/_rels/workbook.xml.rels",
                rels(rel("rId1", rel + "/worksheet", "worksheets/sheet1.xml")
                        + rel("rId2", rel + "/sharedStrings", "sharedStrings.xml")
                        + rel("rId3", rel + "/styles", "styles.xml")));
        parts.put("xl/styles.xml", "<styleSheet " + sml(true) + "><numFmts count=\"1\">"
                + "<numFmt numFmtId=\"164\" formatCode=\"yyyy/mm/dd\"/></numFmts>"
                + "<fonts count=\"1\"><font/></fonts><cellXfs count=\"2\"><xf numFmtId=\"0\"/>"
                + "<xf numFmtId=\"164\" applyNumberFormat=\"1\"/></cellXfs></styleSheet>");
        parts.put("xl/drawings/_rels/drawing1.xml.rels",
                rels(rel("rId1", rel + "/chart", "../charts/chart1.xml")));
        // a part that only the chart refers to
        parts.put("xl/charts/_rels/chart1.xml.rels",
                rels(rel("rId1", rel + "/package", "../embeddings/chart.txt")));
        parts.put("xl/embeddings/chart.txt", "chart embedded");
        parts.put("xl/charts/chart1.xml", "<c:chartSpace xmlns:c=\"http://purl.oclc.org/ooxml/"
                + "drawingml/chart\" xmlns:a=\"http://purl.oclc.org/ooxml/drawingml/main\">"
                + "<c:chart><c:title><c:tx><c:rich><a:bodyPr/><a:p><a:r><a:t>strict chart</a:t>"
                + "</a:r></a:p></c:rich></c:tx></c:title><c:plotArea><c:barChart><c:ser><c:cat>"
                + "<c:strRef><c:strCache><c:pt idx=\"0\"><c:v>chartvalue</c:v></c:pt>"
                + "</c:strCache></c:strRef></c:cat></c:ser></c:barChart></c:plotArea></c:chart>"
                + "</c:chartSpace>");
        parts.put("xl/drawings/drawing1.xml", "<xdr:wsDr xmlns:xdr=\"http://purl.oclc.org/"
                + "ooxml/drawingml/spreadsheetDrawing\" xmlns:a=\"http://purl.oclc.org/ooxml/"
                + "drawingml/main\"><xdr:twoCellAnchor><xdr:sp><xdr:txBody><a:bodyPr/><a:p>"
                + "<a:r><a:t>strict shape</a:t></a:r></a:p></xdr:txBody></xdr:sp>"
                + "</xdr:twoCellAnchor></xdr:wsDr>");
        byte[] xlsx = zip(parts);
        String xml = parse(xlsx);
        assertContains("<td>strict cell", xml);
        assertContains("strict chart", xml);
        assertContains("chartvalue", xml);
        assertContains("<p>strict shape</p>", xml);
        assertContains("<a href=\"http://tika.apache.org/strict\">", xml);
        // an ISO 8601 date cell (t="d") takes its cell's date format, if it has one
        assertContains("<td>2008-01-04T00:00:00Z</td>", xml);
        assertContains("<td>2008/01/04</td>", xml);
        assertContains("<td>2008/01/05</td>", xml);
        assertContains("<td>not a date</td>", xml);
        assertContains("<td>inline</td>", xml);
        assertContains("strict comment", xml);
        try (TikaInputStream tis = TikaInputStream.get(xlsx)) {
            List<Metadata> metadataList = getRecursiveMetadata(tis, false);
            assertEquals(3, metadataList.size());
            assertContains("strict embedded",
                    metadataList.get(1).get(TikaCoreProperties.TIKA_CONTENT));
            assertContains("chart embedded",
                    metadataList.get(2).get(TikaCoreProperties.TIKA_CONTENT));
        }
    }

    @Test
    public void testDocxCommentReplies() throws Exception {
        String w = "xmlns:w=\"http://schemas.openxmlformats.org/wordprocessingml/2006/main\" "
                + "xmlns:w14=\"http://schemas.microsoft.com/office/word/2010/wordml\"";
        String document = "<w:document " + w + "><w:body><w:p><w:r><w:t>body text</w:t></w:r>"
                + "<w:r><w:commentReference w:id=\"0\"/></w:r>"
                + "<w:r><w:commentReference w:id=\"1\"/></w:r></w:p></w:body></w:document>";
        // a comment is named by the paraId of its last paragraph
        String comments = "<w:comments " + w + ">"
                + "<w:comment w:id=\"0\" w:author=\"Alice\"><w:p w14:paraId=\"0000000A\">"
                + "<w:r><w:t>a question</w:t></w:r></w:p></w:comment>"
                + "<w:comment w:id=\"1\" w:author=\"Bob\"><w:p w14:paraId=\"0000000B\">"
                + "<w:r><w:t>an answer</w:t></w:r></w:p><w:p w14:paraId=\"0000000c\">"
                + "<w:r><w:t>second paragraph</w:t></w:r></w:p></w:comment></w:comments>";
        String extended = "<w15:commentsEx xmlns:w15=\"http://schemas.microsoft.com/office/"
                + "word/2012/wordml\"><w15:commentEx w15:paraId=\"0000000A\" w15:done=\"1\"/>"
                + "<w15:commentEx w15:paraId=\"0000000C\" w15:paraIdParent=\"0000000A\" "
                + "w15:done=\"1\"/></w15:commentsEx>";
        String ct = "application/vnd.openxmlformats-officedocument.wordprocessingml.";
        Map<String, String> parts = new LinkedHashMap<>();
        parts.put("[Content_Types].xml", types()
                + override("/word/document.xml", ct + "document.main+xml")
                + override("/word/comments.xml", ct + "comments+xml")
                + override("/word/commentsExtended.xml", ct + "commentsExtended+xml")
                + "</Types>");
        parts.put("_rels/.rels", rels(rel("rId1", REL + "/officeDocument",
                "word/document.xml")));
        parts.put("word/_rels/document.xml.rels", rels(rel("rId1", REL + "/comments",
                "comments.xml") + rel("rId2", "http://schemas.microsoft.com/office/2011/"
                + "relationships/commentsExtended", "commentsExtended.xml")));
        parts.put("word/document.xml", document);
        parts.put("word/comments.xml", comments);
        parts.put("word/commentsExtended.xml", extended);
        String xml = parse(zip(parts));
        assertContains("<div class=\"comment\"><p>a question</p>", xml);
        assertContains("<div class=\"comment-reply\"><p>an answer</p>", xml);
        assertContains("second paragraph", xml);
    }

    @Test
    public void testContentTypeCase() throws Exception {
        String xml = parse(xlsx("<sst " + sml(false) + "><si><t>cased</t></si></sst>",
                "<worksheet " + sml(false) + "><sheetData><row r=\"1\">"
                        + "<c r=\"A1\" t=\"s\"><v>0</v></c></row></sheetData></worksheet>",
                "<comments " + sml(false) + "/>", false, true));
        assertContains("<td>cased</td>", xml);

        Map<String, String> docx = docxParts("<w:document " + WML + "><w:body><w:p><w:r>"
                + "<w:t>cased docx</w:t></w:r></w:p></w:body></w:document>");
        assertContains("cased docx", parse(zip(upperCaseMainType(docx, "document.main+xml"))));

        Map<String, String> pptx = pptxParts("<authorLst xmlns=\"" + P188 + "\"/>",
                "<cmLst xmlns=\"" + P188 + "\"/>");
        assertContains("slide text",
                parse(zip(upperCaseMainType(pptx, "presentation.main+xml"))));
    }

    @Test
    public void testStrictDocx() throws Exception {
        String w = WML + " xmlns:r=\"" + REL + "\"";
        String p = "<w:p><w:r><w:t>";
        String endP = "</w:t></w:r></w:p>";
        Map<String, String> parts = docxParts("<w:document " + w + "><w:body><w:p>"
                + "<w:hyperlink r:id=\"rId9\"><w:r><w:t>link text</w:t></w:r></w:hyperlink>"
                + "<w:r><w:t>body text</w:t></w:r>"
                + "<w:r><w:footnoteReference w:id=\"2\"/></w:r>"
                + "<w:r><w:endnoteReference w:id=\"3\"/></w:r>"
                + "<w:r><w:commentReference w:id=\"0\"/></w:r></w:p></w:body></w:document>");
        parts.put("word/_rels/document.xml.rels", rels(rel("rId1", REL + "/header",
                "header1.xml") + rel("rId2", REL + "/footer", "footer1.xml")
                + rel("rId3", REL + "/footnotes", "footnotes.xml")
                + rel("rId4", REL + "/endnotes", "endnotes.xml")
                + rel("rId5", REL + "/comments", "comments.xml")
                + "<Relationship Id=\"rId9\" Type=\"" + REL + "/hyperlink\" "
                + "Target=\"https://tika.apache.org/\" TargetMode=\"External\"/>"));
        parts.put("word/header1.xml", "<w:hdr " + w + ">" + p + "header text" + endP + "</w:hdr>");
        parts.put("word/footer1.xml", "<w:ftr " + w + ">" + p + "footer text" + endP + "</w:ftr>");
        parts.put("word/footnotes.xml", "<w:footnotes " + w + "><w:footnote w:id=\"2\">" + p
                + "footnote text" + endP + "</w:footnote></w:footnotes>");
        parts.put("word/endnotes.xml", "<w:endnotes " + w + "><w:endnote w:id=\"3\">" + p
                + "endnote text" + endP + "</w:endnote></w:endnotes>");
        parts.put("word/comments.xml", "<w:comments " + w + "><w:comment w:id=\"0\" "
                + "w:author=\"Alice\">" + p + "comment text" + endP + "</w:comment></w:comments>");

        String transitional = parse(zip(parts));
        String strict = parse(zip(strict(parts)));
        for (String expected : new String[]{"body text", "header text", "footer text",
                "footnote text", "endnote text", "comment text",
                "<a href=\"https://tika.apache.org/\">link text</a>"}) {
            assertContains(expected, transitional);
            assertContains(expected, strict);
        }
    }

    @Test
    public void testXlsxDateCells() throws Exception {
        String sheet = "<worksheet " + sml(false) + "><sheetData><row r=\"1\">"
                // ISO 8601 cells: a UTC offset is dropped, and a value may be a time alone
                + "<c r=\"A1\" s=\"3\" t=\"d\"><v>2008-01-04T13:30:00+01:00</v></c>"
                + "<c r=\"B1\" s=\"2\" t=\"d\"><v>13:30:00</v></c>"
                + "<c r=\"C1\" s=\"1\" t=\"d\"><v>2008-01-04Z</v></c>"
                + "<c r=\"D1\" s=\"1\"><v>1</v></c>"
                // a formula's cached result
                + "<c r=\"E1\" s=\"1\" t=\"d\"><f>TODAY()</f><v>2025-12-11</v></c>"
                + "</row></sheetData></worksheet>";
        Map<String, String> parts = xlsxParts("<sst " + sml(false) + "/>", sheet,
                "<comments " + sml(false) + "/>", false, false);
        parts.put("xl/_rels/workbook.xml.rels",
                rels(rel("rId1", REL + "/worksheet", "worksheets/sheet1.xml")
                        + rel("rId2", REL + "/sharedStrings", "sharedStrings.xml")
                        + rel("rId3", REL + "/styles", "styles.xml")));
        parts.put("xl/styles.xml", "<styleSheet " + sml(false) + "><numFmts count=\"3\">"
                + "<numFmt numFmtId=\"164\" formatCode=\"yyyy/mm/dd\"/>"
                + "<numFmt numFmtId=\"165\" formatCode=\"hh:mm\"/>"
                + "<numFmt numFmtId=\"166\" formatCode=\"yyyy/mm/dd hh:mm\"/></numFmts>"
                + "<fonts count=\"1\"><font/></fonts><cellXfs count=\"4\"><xf numFmtId=\"0\"/>"
                + "<xf numFmtId=\"164\" applyNumberFormat=\"1\"/>"
                + "<xf numFmtId=\"165\" applyNumberFormat=\"1\"/>"
                + "<xf numFmtId=\"166\" applyNumberFormat=\"1\"/></cellXfs></styleSheet>");
        String xml = parse(zip(parts));
        assertContains("<td>2008/01/04 13:30</td>", xml);
        assertContains("<td>13:30</td>", xml);
        assertContains("<td>2008/01/04</td>", xml);
        assertContains("<td>1900/01/01</td>", xml);
        assertContains("<td>2025/12/11</td>", xml);

        // the 1904 date system moves a serial number, not an ISO 8601 date
        parts.put("xl/workbook.xml", parts.get("xl/workbook.xml").replace("<sheets>",
                "<workbookPr date1904=\"1\"/><sheets>"));
        xml = parse(zip(parts));
        assertContains("<td>2008/01/04 13:30</td>", xml);
        assertContains("<td>2008/01/04</td>", xml);
        assertContains("<td>1904/01/02</td>", xml);
    }

    @Test
    public void testDocxChartOwnedPart() throws Exception {
        Map<String, String> parts = docxParts("<w:document " + WML + "><w:body><w:p><w:r>"
                + "<w:t>body text</w:t></w:r></w:p></w:body></w:document>");
        parts.put("[Content_Types].xml", parts.get("[Content_Types].xml").replace("</Types>",
                override("/word/embeddings/chart.txt", "text/plain") + "</Types>"));
        parts.put("word/_rels/document.xml.rels",
                rels(rel("rId1", REL + "/chart", "charts/chart1.xml")));
        parts.put("word/charts/chart1.xml", "<c:chartSpace xmlns:c=\"http://schemas."
                + "openxmlformats.org/drawingml/2006/chart\"/>");
        parts.put("word/charts/_rels/chart1.xml.rels",
                rels(rel("rId1", REL + "/package", "../embeddings/chart.txt")));
        parts.put("word/embeddings/chart.txt", "chart embedded");
        try (TikaInputStream tis = TikaInputStream.get(zip(parts))) {
            List<Metadata> metadataList = getRecursiveMetadata(tis, false);
            assertEquals(2, metadataList.size());
            assertContains("chart embedded",
                    metadataList.get(1).get(TikaCoreProperties.TIKA_CONTENT));
        }
    }

    @Test
    public void testStrictPptx() throws Exception {
        Map<String, String> parts = pptxParts("<authorLst xmlns=\"" + P188 + "\"/>",
                "<cmLst xmlns=\"" + P188 + "\"/>");
        parts.put("ppt/slides/_rels/slide1.xml.rels", rels(rel("rId1", REL + "/notesSlide",
                "../notesSlides/notesSlide1.xml")));
        parts.put("ppt/notesSlides/notesSlide1.xml", "<p:notes xmlns:p=\"" + PML
                + "\" xmlns:a=\"" + DML + "\"><p:cSld><p:spTree><p:sp><p:txBody><a:bodyPr/>"
                + "<a:p><a:r><a:t>notes text</a:t></a:r></a:p></p:txBody></p:sp></p:spTree>"
                + "</p:cSld></p:notes>");

        String transitional = parse(zip(parts));
        String strict = parse(zip(strict(parts)));
        for (String expected : new String[]{"slide text", "notes text"}) {
            assertContains(expected, transitional);
            assertContains(expected, strict);
        }
    }

    // the same package with the Strict namespaces and relationship types
    private static Map<String, String> strict(Map<String, String> parts) {
        String strictNs = "http://purl.oclc.org/ooxml/";
        Map<String, String> strict = new LinkedHashMap<>();
        for (Map.Entry<String, String> e : parts.entrySet()) {
            String xml = e.getValue();
            if (!"[Content_Types].xml".equals(e.getKey())) {
                xml = xml.replace(REL, strictNs + "officeDocument/relationships")
                        .replace(PML, strictNs + "presentationml/main")
                        .replace(DML, strictNs + "drawingml/main")
                        .replace("http://schemas.openxmlformats.org/wordprocessingml/2006/main",
                                strictNs + "wordprocessingml/main");
            }
            strict.put(e.getKey(), xml);
        }
        return strict;
    }

    private static Map<String, String> upperCaseMainType(Map<String, String> parts,
                                                         String subtypeSuffix) {
        String types = parts.get("[Content_Types].xml");
        int end = types.indexOf(subtypeSuffix) + subtypeSuffix.length();
        int start = types.lastIndexOf('"', end - 1) + 1;
        parts.put("[Content_Types].xml", types.substring(0, start)
                + types.substring(start, end).toUpperCase(Locale.ROOT) + types.substring(end));
        return parts;
    }

    static Map<String, String> docxParts(String document) {
        Map<String, String> parts = new LinkedHashMap<>();
        parts.put("[Content_Types].xml", types() + override("/word/document.xml",
                "application/vnd.openxmlformats-officedocument.wordprocessingml."
                        + "document.main+xml") + "</Types>");
        parts.put("_rels/.rels", rels(rel("rId1", REL + "/officeDocument",
                "word/document.xml")));
        parts.put("word/document.xml", document);
        return parts;
    }

    private static List<String> sorted(String[] values) {
        String[] copy = values.clone();
        Arrays.sort(copy);
        return List.of(copy);
    }

    private String parse(byte[] bytes) throws Exception {
        return parseResult(bytes).xml;
    }

    private XMLResult parseResult(byte[] bytes) throws Exception {
        try (TikaInputStream tis = TikaInputStream.get(bytes)) {
            return getXML(tis, AUTO_DETECT_PARSER, new Metadata());
        }
    }

    private static String sml(boolean strict) {
        return "xmlns=\"" + (strict ? "http://purl.oclc.org/ooxml/spreadsheetml/main"
                : "http://schemas.openxmlformats.org/spreadsheetml/2006/main") + "\"";
    }

    private static byte[] xlsx(String sharedStrings, String sheet, String comments,
                               boolean strict, boolean upperCaseMainType) throws Exception {
        return zip(xlsxParts(sharedStrings, sheet, comments, strict, upperCaseMainType));
    }

    private static Map<String, String> xlsxParts(String sharedStrings, String sheet,
                                                 String comments, boolean strict,
                                                 boolean upperCaseMainType) {
        String rel = strict ? "http://purl.oclc.org/ooxml/officeDocument/relationships" : REL;
        String ct = "application/vnd.openxmlformats-officedocument.spreadsheetml.";
        Map<String, String> parts = new LinkedHashMap<>();
        parts.put("[Content_Types].xml", types()
                + override("/xl/workbook.xml", upperCaseMainType
                ? (ct + "sheet.main+xml").toUpperCase(Locale.ROOT) : ct + "sheet.main+xml")
                + override("/xl/worksheets/sheet1.xml", ct + "worksheet+xml")
                + override("/xl/sharedStrings.xml", ct + "sharedStrings+xml")
                + override("/xl/comments1.xml", ct + "comments+xml") + "</Types>");
        parts.put("_rels/.rels", rels(rel("rId1", rel + "/officeDocument", "xl/workbook.xml")));
        parts.put("xl/_rels/workbook.xml.rels",
                rels(rel("rId1", rel + "/worksheet", "worksheets/sheet1.xml")
                        + rel("rId2", rel + "/sharedStrings", "sharedStrings.xml")));
        parts.put("xl/workbook.xml", "<workbook " + sml(strict) + " xmlns:r=\"" + rel + "\"><sheets>"
                + "<sheet name=\"Sheet1\" sheetId=\"1\" r:id=\"rId1\"/></sheets></workbook>");
        parts.put("xl/worksheets/sheet1.xml", sheet);
        parts.put("xl/worksheets/_rels/sheet1.xml.rels",
                rels(rel("rId1", rel + "/comments", "../comments1.xml")));
        parts.put("xl/sharedStrings.xml", sharedStrings);
        parts.put("xl/comments1.xml", comments);
        return parts;
    }

    private static Map<String, String> pptxParts(String authors, String comments) {
        String ct = "application/vnd.openxmlformats-officedocument.presentationml.";
        Map<String, String> parts = new LinkedHashMap<>();
        parts.put("[Content_Types].xml", types()
                + override("/ppt/presentation.xml", ct + "presentation.main+xml")
                + override("/ppt/slides/slide1.xml", ct + "slide+xml")
                + override("/ppt/authors.xml", "application/vnd.ms-powerpoint.authors+xml")
                + override("/ppt/comments/modernComment_100_0.xml",
                "application/vnd.ms-powerpoint.comments+xml") + "</Types>");
        parts.put("_rels/.rels", rels(rel("rId1", REL + "/officeDocument",
                "ppt/presentation.xml")));
        parts.put("ppt/_rels/presentation.xml.rels",
                rels(rel("rId2", REL + "/slide", "slides/slide1.xml")
                        + rel("rId3", MS_REL + "/authors", "authors.xml")));
        parts.put("ppt/presentation.xml", "<p:presentation xmlns:p=\"" + PML + "\" xmlns:r=\""
                + REL + "\"><p:sldIdLst><p:sldId id=\"256\" r:id=\"rId2\"/></p:sldIdLst>"
                + "</p:presentation>");
        parts.put("ppt/slides/slide1.xml", "<p:sld xmlns:p=\"" + PML + "\" xmlns:a=\"" + DML
                + "\"><p:cSld><p:spTree><p:sp><p:txBody><a:bodyPr/><a:p><a:r><a:t>slide text"
                + "</a:t></a:r></a:p></p:txBody></p:sp></p:spTree></p:cSld></p:sld>");
        parts.put("ppt/slides/_rels/slide1.xml.rels",
                rels(rel("rId1", MS_REL + "/comments", "../comments/modernComment_100_0.xml")));
        parts.put("ppt/authors.xml", authors);
        parts.put("ppt/comments/modernComment_100_0.xml", comments);
        return parts;
    }

    private static String types() {
        return "<Types xmlns=\"http://schemas.openxmlformats.org/package/2006/content-types\">"
                + "<Default Extension=\"rels\" ContentType=\"application/vnd.openxmlformats-"
                + "package.relationships+xml\"/>"
                + "<Default Extension=\"xml\" ContentType=\"application/xml\"/>";
    }

    private static String override(String part, String contentType) {
        return "<Override PartName=\"" + part + "\" ContentType=\"" + contentType + "\"/>";
    }

    static String rel(String id, String type, String target) {
        return "<Relationship Id=\"" + id + "\" Type=\"" + type + "\" Target=\"" + target
                + "\"/>";
    }

    static String rels(String relationships) {
        return "<Relationships xmlns=\"" + PKG_REL + "\">" + relationships + "</Relationships>";
    }

    static byte[] zip(Map<String, String> parts) throws Exception {
        ByteArrayOutputStream bos = new ByteArrayOutputStream();
        try (ZipOutputStream zos = new ZipOutputStream(bos)) {
            for (Map.Entry<String, String> e : parts.entrySet()) {
                zos.putNextEntry(new ZipEntry(e.getKey()));
                zos.write(e.getValue().getBytes(UTF_8));
                zos.closeEntry();
            }
        }
        return bos.toByteArray();
    }
}
