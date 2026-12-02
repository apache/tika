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
package org.apache.tika.parser.microsoft.rtf.jflex;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.Reader;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;

import org.junit.jupiter.api.Test;
import org.xml.sax.ContentHandler;
import org.xml.sax.SAXException;
import org.xml.sax.helpers.DefaultHandler;

import org.apache.tika.exception.TempLimitReachedException;
import org.apache.tika.exception.TikaException;
import org.apache.tika.extractor.EmbeddedDocumentExtractor;
import org.apache.tika.io.TempBytesBudget;
import org.apache.tika.io.TikaInputStream;
import org.apache.tika.metadata.Metadata;
import org.apache.tika.metadata.RTFMetadata;
import org.apache.tika.metadata.TikaCoreProperties;
import org.apache.tika.parser.ParseContext;

/**
 * Tests for {@link RTFEmbeddedHandler} driven by the JFlex tokenizer,
 * both standalone and integrated into the decapsulator.
 */
public class RTFEmbeddedHandlerTest {

    private static ParseContext buildContext(List<Metadata> extracted) {
        ParseContext context = new ParseContext();
        context.set(EmbeddedDocumentExtractor.class, new EmbeddedDocumentExtractor() {
            @Override
            public boolean shouldParseEmbedded(Metadata metadata, ParseContext parseContext) {
                return true;
            }

            @Override
            public void parseEmbedded(TikaInputStream stream, ContentHandler handler,
                                      Metadata metadata, ParseContext parseContext,
                                      boolean outputHtml) {
                Metadata copy = new Metadata();
                for (String name : metadata.names()) {
                    for (String val : metadata.getValues(name)) {
                        copy.reconstruct(name, val, true);
                    }
                }
                extracted.add(copy);
            }
        });
        return context;
    }

    /**
     * Process an RTF file through the tokenizer + state + embedded handler directly.
     */
    private List<Metadata> extractEmbeddedDirect(String resourceName)
            throws IOException, SAXException, TikaException {
        List<Metadata> extracted = new ArrayList<>();
        ParseContext context = buildContext(extracted);
        ContentHandler handler = new DefaultHandler();
        RTFEmbeddedHandler embHandler = new RTFEmbeddedHandler(handler, context, 20 * 1024);
        RTFState state = new RTFState();

        try (InputStream is = getClass().getResourceAsStream("/test-documents/" + resourceName);
             Reader reader = new InputStreamReader(is, StandardCharsets.US_ASCII)) {

            RTFTokenizer tokenizer = new RTFTokenizer(reader);
            RTFToken tok;

            while ((tok = tokenizer.yylex()) != null) {
                if (tok.getType() == RTFTokenType.EOF) {
                    break;
                }
                boolean consumed = state.processToken(tok);
                if (!consumed) {
                    RTFGroupState closingGroup =
                            (tok.getType() == RTFTokenType.GROUP_CLOSE)
                                    ? state.getLastClosedGroup() : null;
                    embHandler.processToken(tok, state, closingGroup);
                }
            }
        }
        return extracted;
    }

    @Test
    public void testEmbeddedFiles() throws Exception {
        List<Metadata> embedded = extractEmbeddedDirect("testRTFEmbeddedFiles.rtf");
        assertTrue(embedded.size() > 0,
                "should extract at least one embedded object from testRTFEmbeddedFiles.rtf");
    }

    @Test
    public void testPictExtraction() throws Exception {
        // Verifies the handler doesn't crash on a typical RTF file
        extractEmbeddedDirect("testRTF.rtf");
    }

    @Test
    public void testEmbeddedObjectMetadata() throws Exception {
        List<Metadata> embedded = extractEmbeddedDirect("testRTFEmbeddedFiles.rtf");
        if (embedded.size() > 0) {
            boolean hasName = false;
            for (Metadata m : embedded) {
                String name = m.get(TikaCoreProperties.RESOURCE_NAME_KEY);
                if (name != null && !name.isEmpty()) {
                    hasName = true;
                    break;
                }
            }
            assertTrue(hasName, "at least one embedded should have a resource name");
        }
    }

    @Test
    public void testPictIsChargedToTheTempBudget() throws Exception {
        String rtf = "{\\rtf1\\ansi\\ansicpg1252\\fromhtml1 \\deff0{\\*\\htmltag <p>hi</p>}{\\pict\\wmetafile8 "
                + "01".repeat(20000) + "}}";
        byte[] bytes = rtf.getBytes(StandardCharsets.US_ASCII);

        List<Metadata> unlimited = new ArrayList<>();
        new RTFHtmlDecapsulator(new DefaultHandler(), buildContext(unlimited)).extract(bytes);
        assertEquals(1, unlimited.size());

        List<Metadata> limited = new ArrayList<>();
        ParseContext context = buildContext(limited);
        // one buffer's worth fits and is charged; the next flush is refused
        TempBytesBudget budget = new TempBytesBudget(10_000);
        context.set(TempBytesBudget.class, budget);
        assertThrows(TempLimitReachedException.class,
                () -> new RTFHtmlDecapsulator(new DefaultHandler(), context).extract(bytes));
        assertEquals(0, limited.size(), "a pict past the budget is not extracted");
        assertEquals(0, budget.getReservedBytes());
    }

    @Test
    public void testTempFileOfAnUnclosedPictIsStillDeleted() throws Exception {
        // the file ends inside the group, so only the handler's own close() ends the pict
        String rtf = "{\\rtf1\\ansi\\ansicpg1252\\fromhtml1 \\deff0{\\*\\htmltag <p>hi</p>}{\\pict\\wmetafile8 "
                + "01".repeat(20000);
        TempBytesBudget budget = new TempBytesBudget(10_000);
        ParseContext context = buildContext(new ArrayList<>());
        context.set(TempBytesBudget.class, budget);
        try {
            new RTFHtmlDecapsulator(new DefaultHandler(), context)
                    .extract(rtf.getBytes(StandardCharsets.US_ASCII));
        } catch (IOException | TempLimitReachedException e) {
            //the refused flush; what matters is what is left behind
        }
        assertTrue(budget.isLimitReached());
        assertEquals(0, budget.getReservedBytes(), "the pict's temp file was not released");
    }

    @Test
    public void testBinPayloadInPict() throws Exception {
        List<Metadata> extracted = new ArrayList<>();
        RTFHtmlDecapsulator decapsulator =
                new RTFHtmlDecapsulator(new DefaultHandler(), buildContext(extracted));
        // 4 raw bytes: a brace, a backslash-digit, and a high byte
        byte[] rtf = "{\\rtf1\\fromhtml1 {\\*\\htmltag <p>hi</p>}{\\pict\\bin4 }\\1\u00ff}}".getBytes(StandardCharsets.ISO_8859_1);
        decapsulator.extract(rtf);
        assertEquals(1, extracted.size());
        assertEquals("4", extracted.get(0).get("Content-Length"));
    }

    @Test
    public void testNoFromHtmlExtractsNothing() throws Exception {
        // the caller re-parses with RTFParser, which extracts the pict itself
        List<Metadata> extracted = new ArrayList<>();
        RTFHtmlDecapsulator decapsulator =
                new RTFHtmlDecapsulator(new DefaultHandler(), buildContext(extracted));
        byte[] rtf = "{\\rtf1\\ansi{\\pict\\pngblip 89504e47}}".getBytes(StandardCharsets.US_ASCII);
        assertNull(decapsulator.extract(rtf));
        assertEquals(0, extracted.size());
    }

    @Test
    public void testTruncatedBinIsReported() throws Exception {
        RTFHtmlDecapsulator decapsulator =
                new RTFHtmlDecapsulator(new DefaultHandler(), buildContext(new ArrayList<>()));
        byte[] rtf = "{\\rtf1\\fromhtml1 {\\*\\htmltag <p>hi</p>}{\\pict\\bin100 ab"
                .getBytes(StandardCharsets.US_ASCII);
        String html = decapsulator.extract(rtf);
        assertTrue(html.contains("<p>hi</p>"), html);
        assertEquals(1, decapsulator.getWarnings().size());
    }

    @Test
    public void testOverLimitPictIsDroppedOnce() throws Exception {
        // 1 KB limit, 4 KB picture: one warning, not one per byte past the limit
        List<Metadata> extracted = new ArrayList<>();
        RTFHtmlDecapsulator decapsulator =
                new RTFHtmlDecapsulator(new DefaultHandler(), buildContext(extracted), 1);
        StringBuilder rtf = new StringBuilder("{\\rtf1\\fromhtml1 {\\*\\htmltag <p>hi</p>}{\\pict\\bin4096 ");
        for (int i = 0; i < 4096; i++) {
            rtf.append('x');
        }
        rtf.append("}}");
        decapsulator.extract(rtf.toString().getBytes(StandardCharsets.US_ASCII));
        assertEquals(0, extracted.size());
        assertEquals(1, decapsulator.getWarnings().size());
    }

    @Test
    public void testFromHtmlWithoutHtmlExtractsNothing() throws Exception {
        // \fromhtml but no HTML: the body is RTF, and RTFParser extracts the pict
        List<Metadata> extracted = new ArrayList<>();
        RTFHtmlDecapsulator decapsulator =
                new RTFHtmlDecapsulator(new DefaultHandler(), buildContext(extracted));
        byte[] rtf = "{\\rtf1\\ansi\\fromhtml1 {\\pict\\pngblip 89504e47}body text}"
                .getBytes(StandardCharsets.US_ASCII);
        assertNull(decapsulator.extract(rtf));
        assertEquals(0, extracted.size());
    }

    @Test
    public void testEmbeddedAroundHtml() throws Exception {
        List<Metadata> extracted = new ArrayList<>();
        RTFHtmlDecapsulator decapsulator =
                new RTFHtmlDecapsulator(new DefaultHandler(), buildContext(extracted));
        // picts before, nested inside, and after the HTML; one never closes
        byte[] rtf = ("{\\rtf1\\ansi\\fromhtml1 {\\pict\\pngblip 8950}"
                + "{\\*\\htmltag <p>hi</p>}"
                + "{\\*\\shppict{\\pict\\pngblip 89504e}}"
                + "{\\object\\objemb{\\result{\\pict\\pngblip 89504e47}}}"
                + "{\\*\\htmltag <p>bye</p>}"
                + "{\\pict\\pngblip 89504e470d").getBytes(StandardCharsets.US_ASCII);
        String html = decapsulator.extract(rtf);
        assertEquals("<p>hi</p><p>bye</p>", html);
        assertEquals(3, extracted.size());
        assertEquals("2", extracted.get(0).get("Content-Length"));
        assertEquals("3", extracted.get(1).get("Content-Length"));
        assertEquals("4", extracted.get(2).get("Content-Length"));
        assertEquals("true", extracted.get(2).get(RTFMetadata.THUMBNAIL));
    }

    @Test
    public void testEmbeddedOutsideAnyGroupIsNotReadTwice() throws Exception {
        List<Metadata> extracted = new ArrayList<>();
        RTFHtmlDecapsulator decapsulator =
                new RTFHtmlDecapsulator(new DefaultHandler(), buildContext(extracted));
        // a pict after the document's closing brace must not pull in the one before it
        byte[] rtf = ("{\\rtf1\\ansi\\fromhtml1 {\\*\\htmltag <p>hi</p>}"
                + "{\\pict\\pngblip 8950}}"
                + "\\pict\\pngblip 89504e}").getBytes(StandardCharsets.US_ASCII);
        decapsulator.extract(rtf);
        assertEquals(2, extracted.size());
        assertEquals("2", extracted.get(0).get("Content-Length"));
        assertEquals("3", extracted.get(1).get("Content-Length"));
    }

    @Test
    public void testOffsetPassMatchesFullPass() throws Exception {
        // real RTF with objects and picts: the second pass, reading only the
        // recorded groups, must find what one pass over the whole file finds
        int total = 0;
        for (String name : new String[]{"testRTFEmbeddedFiles.rtf", "testRTFEmbeddedLink.rtf",
                "testRTFRegularImages.rtf", "testBinControlWord.rtf", "testRTFTIKA_2883.rtf",
                "testRTFTIKA_2899.rtf", "testRTFVarious.rtf", "testRTF.rtf"}) {
            byte[] rtf;
            try (InputStream is = getClass().getResourceAsStream("/test-documents/" + name)) {
                rtf = is.readAllBytes();
            }
            List<String> expected = summarize(extractEmbeddedDirect(name));
            List<Metadata> extracted = new ArrayList<>();
            RTFHtmlDecapsulator decapsulator = new RTFHtmlDecapsulator(
                    new DefaultHandler(), buildContext(extracted), 20 * 1024);
            decapsulator.extractHtml(rtf);
            decapsulator.extractEmbedded(rtf);
            assertEquals(expected, summarize(extracted), name);
            total += expected.size();
        }
        assertTrue(total > 10, "expected the sample files to hold objects, saw " + total);
    }

    private static List<String> summarize(List<Metadata> embedded) {
        List<String> ret = new ArrayList<>();
        for (Metadata m : embedded) {
            // unnamed objects are named after a random temp file
            String name = m.get(TikaCoreProperties.RESOURCE_NAME_KEY)
                    .replaceAll("apache-tika-\\d+", "tmp");
            ret.add(name + " "
                    + m.get("Content-Length") + " " + m.get(RTFMetadata.THUMBNAIL));
        }
        return ret;
    }
}
