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

import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.Map;
import java.util.zip.ZipEntry;
import java.util.zip.ZipInputStream;
import java.util.zip.ZipOutputStream;
import javax.xml.parsers.SAXParser;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;

import org.apache.tika.TikaTest;
import org.apache.tika.exception.TikaException;
import org.apache.tika.exception.XMLParserLimitException;
import org.apache.tika.io.TikaInputStream;
import org.apache.tika.metadata.Metadata;
import org.apache.tika.parser.ParseContext;
import org.apache.tika.utils.XMLReaderUtils;

/**
 * A part cut short by an XML parser limit fails the parse; it is not a warning.
 */
public class OOXMLParserLimitTest extends TikaTest {

    @ParameterizedTest
    @ValueSource(strings = {"testWORD.docx", "testEXCEL.xlsx", "testPPT.pptx"})
    public void testLimitFailsTheParse(String file) throws Exception {
        ParseContext context = maxElementDepth(3);
        assertLimit(assertThrows(TikaException.class, () -> getXML(file, context)));
    }

    // the limit is reached in a part read before the body, and only there
    @Test
    public void testLimitInDocxNotesAndComments() throws Exception {
        String w = "xmlns:w=\"http://schemas.openxmlformats.org/wordprocessingml/2006/main\"";
        String rel = "http://schemas.openxmlformats.org/officeDocument/2006/relationships";
        String deep = "<w:tbl><w:tr><w:tc><w:p><w:r><w:t>deep</w:t></w:r></w:p></w:tc></w:tr>"
                + "</w:tbl>";
        String document = "<w:document " + w + "><w:body><w:p><w:r><w:t>body</w:t></w:r>"
                + "</w:p></w:body></w:document>";

        Map<String, String> footnotes = OOXMLPoiParityTest.docxParts(document);
        footnotes.put("word/_rels/document.xml.rels", OOXMLPoiParityTest.rels(
                OOXMLPoiParityTest.rel("rId1", rel + "/footnotes", "footnotes.xml")));
        footnotes.put("word/footnotes.xml", "<w:footnotes " + w + "><w:footnote w:id=\"2\">"
                + deep + "</w:footnote></w:footnotes>");

        Map<String, String> replies = OOXMLPoiParityTest.docxParts(document);
        replies.put("word/_rels/document.xml.rels", OOXMLPoiParityTest.rels(
                OOXMLPoiParityTest.rel("rId1", "http://schemas.microsoft.com/office/2011/"
                        + "relationships/commentsExtended", "commentsExtended.xml")));
        replies.put("word/commentsExtended.xml", "<w15:commentsEx xmlns:w15=\"http://schemas."
                + "microsoft.com/office/word/2012/wordml\"><a><b><c><d><e><f/></e></d></c></b>"
                + "</a></w15:commentsEx>");

        for (Map<String, String> parts : new Map[]{footnotes, replies}) {
            byte[] docx = OOXMLPoiParityTest.zip(parts);
            assertLimit(assertThrows(TikaException.class, () -> {
                try (TikaInputStream tis = TikaInputStream.get(docx)) {
                    getXML(tis, AUTO_DETECT_PARSER, new Metadata(), maxElementDepth(6));
                }
            }));
        }
    }

    // one part is replaced by XML deeper than the limit; the rest of the file is within it
    @ParameterizedTest
    @CsvSource({"testWORD.docx,word/settings.xml", "testWORD.docx,word/webSettings.xml",
            "testWORD.docx,word/styles.xml", "testWORD.docx,word/numbering.xml",
            "testWORD.docx,word/footnotes.xml", "testWORD.docx,word/endnotes.xml",
            "testWORD.docx,docProps/app.xml", "testWORD_custom_props.docx,docProps/custom.xml",
            "testPPT_comment.pptx,ppt/presentation.xml",
            "testPPT_comment.pptx,ppt/commentAuthors.xml",
            "testPPT_comment.pptx,ppt/comments/comment1.xml",
            "testPPT_comment.pptx,docProps/app.xml",
            "testComment.xlsx,xl/comments1.xml", "testComment.xlsx,xl/workbook.xml",
            "testComment.xlsx,xl/styles.xml", "testComment.xlsx,xl/sharedStrings.xml",
            "testComment.xlsx,docProps/app.xml",
            "testEXCEL_custom_props.xlsx,docProps/custom.xml"})
    public void testLimitInOnePart(String file, String partName) throws Exception {
        int limit = 64;
        byte[] original;
        try (InputStream is = getResourceAsStream("/test-documents/" + file)) {
            original = is.readAllBytes();
        }
        try (TikaInputStream tis = TikaInputStream.get(original)) {
            getXML(tis, AUTO_DETECT_PARSER, new Metadata(), maxElementDepth(limit));
        }

        byte[] deep = ("<a>".repeat(limit + 10) + "</a>".repeat(limit + 10))
                .getBytes(StandardCharsets.UTF_8);
        boolean replaced = false;
        ByteArrayOutputStream bos = new ByteArrayOutputStream();
        try (ZipInputStream zis = new ZipInputStream(new ByteArrayInputStream(original));
                ZipOutputStream zos = new ZipOutputStream(bos)) {
            for (ZipEntry entry = zis.getNextEntry(); entry != null; entry = zis.getNextEntry()) {
                zos.putNextEntry(new ZipEntry(entry.getName()));
                if (entry.getName().equals(partName)) {
                    zos.write(deep);
                    replaced = true;
                } else {
                    zis.transferTo(zos);
                }
                zos.closeEntry();
            }
        }
        assertTrue(replaced, partName);
        assertLimit(assertThrows(TikaException.class, () -> {
            try (TikaInputStream tis = TikaInputStream.get(bos.toByteArray())) {
                getXML(tis, AUTO_DETECT_PARSER, new Metadata(), maxElementDepth(limit));
            }
        }), partName);
    }

    private static ParseContext maxElementDepth(int depth) throws Exception {
        // a parser of our own: a system property would leak into POI's cached factories
        SAXParser saxParser = XMLReaderUtils.getSAXParser();
        saxParser.setProperty("jdk.xml.maxElementDepth", depth);
        ParseContext context = new ParseContext();
        context.set(SAXParser.class, saxParser);
        return context;
    }

    private static void assertLimit(TikaException e) {
        assertLimit(e, "");
    }

    private static void assertLimit(TikaException e, String message) {
        boolean limit = false;
        for (Throwable t = e; t != null; t = t.getCause()) {
            limit |= t instanceof XMLParserLimitException;
        }
        assertTrue(limit, message + " " + e);
    }
}
