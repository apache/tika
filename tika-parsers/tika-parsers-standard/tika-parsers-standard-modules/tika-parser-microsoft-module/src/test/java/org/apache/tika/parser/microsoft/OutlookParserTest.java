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
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.io.StringWriter;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import javax.xml.transform.OutputKeys;
import javax.xml.transform.sax.SAXTransformerFactory;
import javax.xml.transform.sax.TransformerHandler;
import javax.xml.transform.stream.StreamResult;

import org.apache.poi.poifs.filesystem.DirectoryNode;
import org.apache.poi.poifs.filesystem.POIFSFileSystem;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.xml.sax.ContentHandler;

import org.apache.tika.TikaTest;
import org.apache.tika.config.loader.TikaLoader;
import org.apache.tika.io.TikaInputStream;
import org.apache.tika.metadata.HttpHeaders;
import org.apache.tika.metadata.MAPI;
import org.apache.tika.metadata.Message;
import org.apache.tika.metadata.Metadata;
import org.apache.tika.metadata.RTFMetadata;
import org.apache.tika.metadata.TikaCoreProperties;
import org.apache.tika.parser.ParseContext;
import org.apache.tika.parser.Parser;
import org.apache.tika.sax.BasicContentHandlerFactory;
import org.apache.tika.sax.BodyContentHandler;
import org.apache.tika.test.TestLocales;
import org.apache.tika.utils.XMLReaderUtils;

/**
 * Test case for parsing Outlook files.
 */
public class OutlookParserTest extends TikaTest {

    @Test
    public void testDateFromTransportHeader() throws Exception {
        //TIKA-4959: test-outlook.msg with the MAPI date properties removed;
        //only the "Date:" transport header remains
        Metadata metadata = getXML("testMSG_dateHeaderOnly.msg").metadata;
        assertNull(metadata.get("mapi:last-modification-time"));
        assertEquals("2007-04-05T16:26:06Z", metadata.get(TikaCoreProperties.CREATED));
        assertEquals("2007-04-05T16:26:06Z", metadata.get(TikaCoreProperties.MODIFIED));

        //same file, Date: header replaced with a non-date: no fallback value at all
        metadata = getXML("testMSG_dateHeaderUnparseable.msg").metadata;
        assertEquals("not a date at all, sorry, nope",
                metadata.get(Message.MESSAGE_RAW_HEADER_PREFIX + "Date"));
        assertNull(metadata.get(TikaCoreProperties.CREATED));
        assertNull(metadata.get(TikaCoreProperties.MODIFIED));
    }

    @Test
    public void testOutlookParsing() throws Exception {

        ContentHandler handler = new BodyContentHandler();
        Metadata metadata = new Metadata();

        try (TikaInputStream tis = getResourceAsStream("/test-documents/test-outlook.msg")) {
            AUTO_DETECT_PARSER.parse(tis, handler, metadata, new ParseContext());
        }
        assertEquals("application/vnd.ms-outlook", metadata.get(HttpHeaders.CONTENT_TYPE));
        assertEquals("Microsoft Outlook Express 6", metadata.get(TikaCoreProperties.TITLE));
        assertEquals("Nouvel utilisateur de Outlook Express",
                metadata.get(Message.MESSAGE_RECIPIENT_ADDRESS));
        assertEquals("L'\u00C9quipe Microsoft Outlook Express",
                metadata.get(TikaCoreProperties.CREATOR));

        //ensure that "raw" header is correctly decoded
        assertEquals("L'\u00C9quipe Microsoft Outlook Express <msoe@microsoft.com>",
                metadata.get(Message.MESSAGE_RAW_HEADER_PREFIX + "From"));

        assertEquals("Nouvel utilisateur de Outlook Express",
                metadata.get(Message.MESSAGE_TO_EMAIL));

        assertEquals("", metadata.get(Message.MESSAGE_TO_NAME));

        assertEquals("Nouvel utilisateur de Outlook Express",
                metadata.get(Message.MESSAGE_TO_DISPLAY_NAME));

        // Stored as Thu, 5 Apr 2007 09:26:06 -0700
        assertEquals("2007-04-05T16:26:06Z", metadata.get(TikaCoreProperties.CREATED));

        //TIKA-4798: dcterms:modified should reflect the message date, not
        //PR_LAST_MODIFICATION_TIME, which for a .msg file records when the file's
        //underlying storage was last written (e.g. resaved/exported to disk), and
        //can be much later than when the message was actually sent/received.
        assertEquals("2007-04-05T16:26:06Z", metadata.get(TikaCoreProperties.MODIFIED));
        assertEquals("2007-10-05T05:37:49Z", metadata.get("mapi:last-modification-time"));

        String content = handler.toString();
        assertNotContained("Microsoft Outlook Express 6", content);
        assertNotContained("L'\u00C9quipe Microsoft Outlook Express", content);
        assertNotContained("Nouvel utilisateur de Outlook Express", content);


        //now try with inlining select headers
        ParseContext parseContext = new ParseContext();
        OfficeParserConfig officeParserConfig = new OfficeParserConfig();
        officeParserConfig.setWriteSelectHeadersInBody(true);
        parseContext.set(OfficeParserConfig.class, officeParserConfig);
        content = getText("test-outlook.msg", new Metadata(), parseContext);
        assertTrue(content.startsWith("Microsoft Outlook Express 6"));
    }

    /**
     * Test case for TIKA-197
     *
     * @see <a href="https://issues.apache.org/jira/browse/TIKA-197">TIKA-197</a>
     */
    @Test
    public void testMultipleCopies() throws Exception {
        ContentHandler handler = new BodyContentHandler();
        Metadata metadata = new Metadata();

        try (TikaInputStream tis = getResourceAsStream("/test-documents/testMSG.msg")) {
            AUTO_DETECT_PARSER.parse(tis, handler, metadata, new ParseContext());
        }

        assertEquals("application/vnd.ms-outlook", metadata.get(HttpHeaders.CONTENT_TYPE));

        String content = handler.toString();
        Pattern pattern = Pattern.compile("From");
        Matcher matcher = pattern.matcher(content);
        assertFalse(matcher.find());

        //test that last header is added
        assertContains("29 Jan 2009 19:17:10.0163 (UTC) FILETIME=[2ED25E30:01C98246]",
                Arrays.asList(metadata.getValues(
                        Message.MESSAGE_RAW_HEADER_PREFIX + "X-OriginalArrivalTime")));
        //confirm next line is added correctly
        assertContains("from athena.apache.org (HELO athena.apache.org) (140.211.11.136)\n" +
                        "    by apache.org (qpsmtpd/0.29) with ESMTP; Thu, 29 Jan 2009 11:17:08 " +
                        "-0800",
                Arrays.asList(metadata.getValues(Message.MESSAGE_RAW_HEADER_PREFIX + "Received")));
        assertEquals("EX", metadata.get(MAPI.SENT_BY_SERVER_TYPE));
        assertEquals("NOTE", metadata.get(MAPI.MESSAGE_CLASS));
        assertEquals("Jukka Zitting", metadata.get(Message.MESSAGE_FROM_NAME));
        assertEquals("jukka.zitting@gmail.com", metadata.get(Message.MESSAGE_FROM_EMAIL));
        assertEquals("Jukka Zitting", metadata.get(MAPI.FROM_REPRESENTING_NAME));
        assertEquals("jukka.zitting@gmail.com", metadata.get(MAPI.FROM_REPRESENTING_EMAIL));

        //to-name is empty, make sure that we get an empty string.
        assertEquals("tika-dev@lucene.apache.org", metadata.get(Message.MESSAGE_TO_EMAIL));
        assertEquals("tika-dev@lucene.apache.org", metadata.get(Message.MESSAGE_TO_DISPLAY_NAME));
        assertEquals("", metadata.get(Message.MESSAGE_TO_NAME));

    }

    /**
     * Test case for TIKA-395, to ensure parser works for new Outlook formats.
     *
     * @see <a href="https://issues.apache.org/jira/browse/TIKA-395">TIKA-395</a>
     */
    @Test
    public void testOutlookNew() throws Exception {
        ContentHandler handler = new BodyContentHandler();
        Metadata metadata = new Metadata();

        try (TikaInputStream tis = getResourceAsStream("/test-documents/test-outlook2003.msg")) {
            AUTO_DETECT_PARSER.parse(tis, handler, metadata, new ParseContext());
        }
        assertEquals("application/vnd.ms-outlook", metadata.get(HttpHeaders.CONTENT_TYPE));
        assertEquals("Welcome to Microsoft Office Outlook 2003",
                metadata.get(TikaCoreProperties.TITLE));
        assertEquals("Welcome to Microsoft Office Outlook 2003",
                metadata.get(TikaCoreProperties.SUBJECT));
        assertEquals("Welcome to Microsoft Office Outlook 2003",
                metadata.get(TikaCoreProperties.DESCRIPTION));

        String content = handler.toString();
        assertContains("Outlook 2003", content);
        assertContains("Streamlined Mail Experience", content);
        assertContains("Navigation Pane", content);

        //make sure these are parallel
        assertEquals("", metadata.get(Message.MESSAGE_TO_EMAIL));
        assertEquals("New Outlook User", metadata.get(Message.MESSAGE_TO_NAME));
        assertEquals("New Outlook User", metadata.get(Message.MESSAGE_TO_DISPLAY_NAME));

    }

    @Test
    public void testOutlookHTMLVersion() throws Exception {
        Metadata metadata = new Metadata();

        // Check the HTML version
        StringWriter sw = new StringWriter();
        SAXTransformerFactory factory = XMLReaderUtils.getSAXTransformerFactory();
        TransformerHandler handler = factory.newTransformerHandler();
        handler.getTransformer().setOutputProperty(OutputKeys.METHOD, "xml");
        handler.getTransformer().setOutputProperty(OutputKeys.INDENT, "yes");
        handler.setResult(new StreamResult(sw));

        try (TikaInputStream tis = getResourceAsStream("/test-documents/testMSG_chinese.msg")) {
            AUTO_DETECT_PARSER.parse(tis, handler, metadata, new ParseContext());
        }

        // As the HTML version should have been processed, ensure
        //  we got some of the links
        String content = sw.toString();
        assertNotContained("<dd>tests.chang@fengttt.com</dd>", content);
        assertContains("<p>Alfresco MSG format testing", content);
        assertContains("<li>1", content);
        assertContains("<li>2", content);

        // Make sure we don't have nested html docs
        assertEquals(2, content.split("<body>").length);
        assertEquals(2, content.split("<\\/body>").length);

        // Make sure that the Chinese actually came through
        assertContains("\u5F35\u6BD3\u502B", metadata.get(TikaCoreProperties.CREATOR));
        assertContains("\u9673\u60E0\u73CD", content);

        assertEquals("tests.chang@fengttt.com", metadata.get(Message.MESSAGE_TO_EMAIL));

        assertEquals("Tests Chang@FT (張毓倫)", metadata.get(MAPI.FROM_REPRESENTING_NAME));
        assertEquals("/O=FT GROUP/OU=FT/CN=RECIPIENTS/CN=LYDIACHANG",
                metadata.get(MAPI.FROM_REPRESENTING_EMAIL));

        assertEquals("c=TW;a= ;p=FT GROUP;l=FTM02-110329085248Z-89735\u0000",
                metadata.get(MAPI.SUBMISSION_ID));
        assertEquals("<EBB9951D34EA4B41B70AB946CF3FB6EC1A297D98@ftm02.FT.FTG.COM>",
                metadata.get(MAPI.INTERNET_MESSAGE_ID));
        // POI LocaleUtil.getLocaleCalendar dates MAPI times in the default calendar (TIKA-4920)
        if (!TestLocales.nonGregorianDefault()) {
            assertTrue(metadata.get(MAPI.SUBMISSION_ACCEPTED_AT_TIME).startsWith("2011-03-29"));
            assertTrue(metadata.get(MAPI.CLIENT_SUBMIT_TIME).startsWith("2011-03-29"));
            assertTrue(metadata.get("mapi:message-delivery-time").startsWith("2011-03-29"));
            assertTrue(metadata.get("mapi:last-modification-time").startsWith("2011-03-29"));
            assertTrue(metadata.get("mapi:creation-time").startsWith("2011-03-29"));
        }
    }

    @Test
    public void testOutlookForwarded() throws Exception {
        Metadata metadata = new Metadata();

        // Check the HTML version
        StringWriter sw = new StringWriter();
        SAXTransformerFactory factory = XMLReaderUtils.getSAXTransformerFactory();
        TransformerHandler handler = factory.newTransformerHandler();
        handler.getTransformer().setOutputProperty(OutputKeys.METHOD, "xml");
        handler.getTransformer().setOutputProperty(OutputKeys.INDENT, "yes");
        handler.setResult(new StreamResult(sw));

        try (TikaInputStream tis = getResourceAsStream("/test-documents/testMSG_forwarded.msg")) {
            AUTO_DETECT_PARSER.parse(tis, handler, metadata, new ParseContext());
        }

        // Make sure we don't have nested docs
        String content = sw.toString();
        assertEquals(2, content.split("<body>").length);
        assertEquals(2, content.split("<\\/body>").length);
        assertEquals("01ccb5408a75b6cf3ad7837949b698499034202313ef000002a160", metadata.get(MAPI.CONVERSATION_INDEX));
        assertEquals("<C8508767C15DBF40A21693142739EA8D564D18FDA1@EXVMBX018-1.exch018.msoutlookonline.net>",
                metadata.get(MAPI.INTERNET_REFERENCES));
        assertEquals("<C8508767C15DBF40A21693142739EA8D564D18FDA1@EXVMBX018-1.exch018.msoutlookonline.net>",
                metadata.get(MAPI.IN_REPLY_TO_ID));

        assertEquals("true", metadata.get(RTFMetadata.CONTAINS_ENCAPSULATED_HTML));
    }

    @Test
    public void testEmbeddedPath() throws Exception {
        List<Metadata> metadataList = getRecursiveMetadata("testMSG_att_msg.msg");
        assertEquals("/Test Attachment.msg", metadataList.get(1).get(TikaCoreProperties.EMBEDDED_RESOURCE_PATH));
        assertEquals("/smbprn.00009008.KdcPjl.pdf", metadataList.get(2).get(TikaCoreProperties.EMBEDDED_RESOURCE_PATH));
        assertEquals("true", metadataList.get(0).get(RTFMetadata.CONTAINS_ENCAPSULATED_HTML));
    }

    @Test
    public void testOutlookHTMLfromRTF() throws Exception {

        //test default behavior
        List<Metadata> metadataList = getRecursiveMetadata("test-outlook2003.msg");
        assertNotContained("<dd>New Outlook User</dd>", metadataList.get(0).get(TikaCoreProperties.TIKA_CONTENT));

        //test legacy behavior with the configuration set
        Metadata metadata = new Metadata();

        // Check the HTML version
        StringWriter sw = new StringWriter();
        SAXTransformerFactory factory = XMLReaderUtils.getSAXTransformerFactory();
        TransformerHandler handler = factory.newTransformerHandler();
        handler.getTransformer().setOutputProperty(OutputKeys.METHOD, "xml");
        handler.getTransformer().setOutputProperty(OutputKeys.INDENT, "yes");
        handler.setResult(new StreamResult(sw));

        try (TikaInputStream tis = getResourceAsStream("/test-documents/test-outlook2003.msg")) {
            AUTO_DETECT_PARSER.parse(tis, handler, metadata, new ParseContext());
        }

        // The encapsulated HTML should have been extracted and parsed through JSoupParser
        String content = sw.toString().replaceAll("[\\r\\n\\t]+", " ").replaceAll(" +", " ");
        assertNotContained("<dd>New Outlook User</dd>", content);
        assertContains("designed to help you", content);
        assertContains(
                "<a href=\"http://r.office.microsoft.com/r/rlidOutlookWelcomeMail10?clid=1033\">" +
                        "Cached Exchange Mode</a>",
                content);

        // Link - check text around it, and the link itself
        assertContains("sign up for a free subscription", content);
        assertContains("Office Newsletter", content);
        assertContains("newsletter will be sent to you", content);
        assertContains("http://r.office.microsoft.com/r/rlidNewsletterSignUp?clid=1033", content);

        // Make sure we don't have nested html docs
        assertEquals(2, content.split("<body>").length);
        assertEquals(2, content.split("<\\/body>").length);

        assertEquals("true", metadata.get(RTFMetadata.CONTAINS_ENCAPSULATED_HTML));
    }

    @Test
    public void testMAPIMessageClasses() throws Exception {

        for (String messageClass : new String[]{"Appointment", "Contact", "Post", "StickyNote",
                "Task"}) {
            testMsgClass(messageClass, getXML("testMSG_" + messageClass + ".msg").metadata);
        }

        testMsgClass("NOTE", getXML("test-outlook2003.msg").metadata);
    }

    private void testMsgClass(String expected, Metadata metadata) {
        assertTrue(expected.equalsIgnoreCase(
                                metadata.get(MAPI.MESSAGE_CLASS).replaceAll("_", "")),
                expected + ", but got: " + metadata.get(MAPI.MESSAGE_CLASS));
    }

    @Test
    public void testAppointmentExtendedMetadata() throws Exception {
        List<Metadata> metadataList = getRecursiveMetadata("testMSG_Appointment.msg");
        Metadata m = metadataList.get(0);
        assertTrue(m.get("mapi:property:PidLidAppointmentEndWhole").contains("2017-02-28T19"));
        assertTrue(m.get("mapi:property:PidLidAppointmentStartWhole").contains("2017-02-28T18"));
        assertTrue(m.get("mapi:property:PidLidClipStart").contains("2017-02-28T18"));
        assertTrue(m.get("mapi:property:PidLidClipEnd").contains("2017-02-28T19"));
        assertTrue(m.get("mapi:property:PidLidCommonStart").contains("2017-02-28T18"));
        assertTrue(m.get("mapi:property:PidLidCommonEnd").contains("2017-02-28T19"));
        assertTrue(m.get("mapi:property:PidLidReminderSignalTime").contains("4501-01-01T00"));
        assertTrue(m.get("mapi:property:PidLidReminderTime").contains("2017-02-28T18"));
        assertTrue(m.get("mapi:property:PidLidValidFlagStringProof").contains("2017-02-28T18:42"));
        assertEquals("0", m.get("mapi:property:PidLidAppointmentSequence"));
        assertEquals("false", m.get("mapi:property:PidLidRecurring"));
        assertEquals("true", m.get(RTFMetadata.CONTAINS_ENCAPSULATED_HTML));

    }

    @Test
    public void testTaskExtendedMetadata() throws Exception {
        List<Metadata> metadataList = getRecursiveMetadata("testMSG_Task.msg");
        Metadata m = metadataList.get(0);
        assertTrue(m.get("mapi:property:PidLidToDoOrdinalDate").contains("2017-02-28T18:44"));
        assertTrue(m.get("mapi:property:PidLidValidFlagStringProof").contains("2017-02-28T18:44"));
        assertEquals("0", m.get("mapi:property:PidLidTaskActualEffort"));
        assertEquals("false", m.get("mapi:property:PidLidTeamTask"));
    }

    @Test
    public void testContactExtendedMetadata() throws Exception {
        List<Metadata> metadataList = getRecursiveMetadata("testMSG_Contact.msg");
        Metadata m = metadataList.get(0);
        assertEquals("2017-02-28T18:41:37Z", m.get("mapi:property:PidLidValidFlagStringProof"));
    }


    @Test
    public void testPostExtendedMetadata() throws Exception {
        List<Metadata> metadataList = getRecursiveMetadata("testMSG_Post.msg");
        Metadata m = metadataList.get(0);
        assertEquals("2017-02-28T18:47:11Z", m.get("mapi:property:PidLidValidFlagStringProof"));
    }


    @Test
    public void testNewlinesInRTFBody() throws Exception {
        List<Metadata> metadataList = getRecursiveMetadata("test-outlook.msg", AUTO_DETECT_PARSER,
                BasicContentHandlerFactory.HANDLER_TYPE.BODY);
        String content = metadataList.get(0).get(TikaCoreProperties.TIKA_CONTENT);
        assertContains("annuaires", content);
        assertContains("Synchronisation", content);
    }

    @Test
    public void testAttachFlagsExtracted() throws Exception {
        // test-outlook2003.msg has 11 JPEG attachments with PidTagAttachFlags=4
        // (ATT_RENDERED_IN_BODY) but no Content-ID
        List<Metadata> metadataList = getRecursiveMetadata("test-outlook2003.msg");
        // first entry is the message itself, rest are attachments
        assertTrue(metadataList.size() > 1, "expected attachments");
        for (int i = 1; i < metadataList.size(); i++) {
            Metadata m = metadataList.get(i);
            assertEquals("4", m.get(MAPI.ATTACH_FLAGS),
                    "attachment " + i + " should have flags=4");
        }
    }

    @Test
    public void testRegularAttachmentsNotMarkedInline() throws Exception {
        // testMSG_att_doc.msg has regular document attachments with flags=0
        // and no Content-ID — they must NOT be marked INLINE
        List<Metadata> metadataList = getRecursiveMetadata("testMSG_att_doc.msg");
        assertTrue(metadataList.size() > 1, "expected attachments");
        for (int i = 1; i < metadataList.size(); i++) {
            Metadata m = metadataList.get(i);
            String resourceType = m.get(TikaCoreProperties.EMBEDDED_RESOURCE_TYPE_KEY);
            assertFalse(
                    TikaCoreProperties.EmbeddedResourceType.INLINE.name().equals(resourceType),
                    "regular attachment " + i + " should not be INLINE");
        }
    }

    @Test
    public void testImageWithFlagsButNoCidNotInline() throws Exception {
        // test-outlook2003.msg has image attachments with ATT_RENDERED_IN_BODY
        // but NO Content-ID. Layer 2 requires CID, so these should NOT be INLINE.
        List<Metadata> metadataList = getRecursiveMetadata("test-outlook2003.msg");
        for (int i = 1; i < metadataList.size(); i++) {
            Metadata m = metadataList.get(i);
            String resourceType = m.get(TikaCoreProperties.EMBEDDED_RESOURCE_TYPE_KEY);
            assertFalse(
                    TikaCoreProperties.EmbeddedResourceType.INLINE.name().equals(resourceType),
                    "image attachment " + i + " without CID should not be INLINE");
        }
    }

    @Test
    public void testNativeBodyIsMetadataOnly() throws Exception {
        //TIKA-5076: declares RTF as native; each body has different text
        Metadata metadata = new Metadata();
        String content = getText("testMSG_nativeBodyRtf.msg", metadata);
        assertEquals("RTF", metadata.get(MAPI.NATIVE_BODY));
        assertArrayEquals(new String[]{"HTML"}, metadata.getValues(MAPI.BODY_TYPES_PROCESSED));
        assertContains("Native HTML body", content);
        assertNotContained("Converted RTF body", content);

        assertNull(getXML("test-outlook.msg").metadata.get(MAPI.NATIVE_BODY));
    }

    @Test
    public void testExtractAllAlternatives() throws Exception {
        Parser parser = TikaLoader.load(getConfigPath(OutlookParserTest.class,
                "tika-config-extract-all-alternatives-msg.json")).loadAutoDetectParser();
        List<Metadata> metadataList = getRecursiveMetadata("testMSG_nativeBodyRtf.msg", parser);
        assertEquals(4, metadataList.size());
        assertArrayEquals(new String[]{"HTML", "RTF", "TEXT"},
                metadataList.get(0).getValues(MAPI.BODY_TYPES_PROCESSED));
        //each body is its own embedded document, none inline
        String[][] expected = {{"html-body", "Native HTML body"}, {"rtf-body", "Converted RTF body"},
                {"text-body", "Original plain body"}};
        for (String[] e : expected) {
            assertNotContained(e[1], metadataList.get(0).get(TikaCoreProperties.TIKA_CONTENT));
        }
        for (int i = 0; i < expected.length; i++) {
            Metadata body = metadataList.get(i + 1);
            assertEquals(expected[i][0], body.get(TikaCoreProperties.RESOURCE_NAME_KEY));
            assertContains(expected[i][1], body.get(TikaCoreProperties.TIKA_CONTENT));
        }
    }

    @Test
    public void testRtfBodyObjectsAreExtractedOnce(@TempDir Path tmp) throws Exception {
        String pict = "{\\pict\\pngblip 89504e470d0a1a0a}";
        // encapsulated HTML: the decapsulator extracts the pict
        List<Metadata> metadataList = getRecursiveMetadata(msgWithRtfBody(tmp,
                "{\\rtf1\\ansi\\fromhtml1 {\\*\\htmltag <p>hello html</p>}" + pict + "}"), true);
        assertEquals(2, metadataList.size());
        assertEquals("true", metadataList.get(0).get(RTFMetadata.CONTAINS_ENCAPSULATED_HTML));
        assertContains("hello html", metadataList.get(0).get(TikaCoreProperties.TIKA_CONTENT));

        // \fromhtml but no HTML, and plain RTF: the RTF parser extracts it, and only it
        for (String rtf : new String[]{
                "{\\rtf1\\ansi\\fromhtml1 \\pard hello rtf\\par " + pict + "}",
                "{\\rtf1\\ansi\\pard hello rtf\\par " + pict + "}"}) {
            metadataList = getRecursiveMetadata(msgWithRtfBody(tmp, rtf), true);
            assertEquals(2, metadataList.size(), rtf);
            assertEquals("false",
                    metadataList.get(0).get(RTFMetadata.CONTAINS_ENCAPSULATED_HTML));
            assertContains("hello rtf", metadataList.get(0).get(TikaCoreProperties.TIKA_CONTENT));
        }
    }

    /** testMSG.msg with its compressed-RTF body replaced by the given RTF. */
    private Path msgWithRtfBody(Path dir, String rtf) throws Exception {
        byte[] raw = rtf.getBytes(StandardCharsets.US_ASCII);
        // LZFu using literals only: a zero flag byte before every 8 bytes
        ByteArrayOutputStream body = new ByteArrayOutputStream();
        for (int i = 0; i < raw.length; i += 8) {
            body.write(0);
            body.write(raw, i, Math.min(8, raw.length - i));
        }
        ByteBuffer bb = ByteBuffer.allocate(16 + body.size()).order(ByteOrder.LITTLE_ENDIAN);
        bb.putInt(body.size() + 12).putInt(raw.length).putInt(0x75465A4C).putInt(0);
        bb.put(body.toByteArray());

        Path msg = Files.createTempFile(dir, "rtf-body", ".msg");
        try (InputStream is = getResourceAsStream("/test-documents/testMSG.msg");
                POIFSFileSystem fs = new POIFSFileSystem(is);
                OutputStream os = Files.newOutputStream(msg)) {
            DirectoryNode root = fs.getRoot();
            root.getEntry("__substg1.0_10090102").delete();
            root.createDocument("__substg1.0_10090102", new ByteArrayInputStream(bb.array()));
            fs.writeFilesystem(os);
        }
        return msg;
    }
}
