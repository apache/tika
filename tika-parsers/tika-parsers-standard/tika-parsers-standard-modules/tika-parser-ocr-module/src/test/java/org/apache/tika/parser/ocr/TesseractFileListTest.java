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

import static java.nio.charset.StandardCharsets.ISO_8859_1;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

import java.io.BufferedReader;
import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Collections;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CopyOnWriteArrayList;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.xml.sax.ContentHandler;

import org.apache.tika.TikaTest;
import org.apache.tika.exception.TikaException;
import org.apache.tika.io.TikaInputStream;
import org.apache.tika.metadata.HttpHeaders;
import org.apache.tika.metadata.Metadata;
import org.apache.tika.metadata.TikaCoreProperties;
import org.apache.tika.parser.ParseContext;
import org.apache.tika.parser.Parser;
import org.apache.tika.sax.BodyContentHandler;

/**
 * Tesseract reads an input it does not recognize as an image as a list of image names,
 * paths or URLs (CVE-2026-149058). None of these inputs may get the canary image's text
 * into the output, or a request to the listener.
 */
public class TesseractFileListTest extends TikaTest {

    private static final String CANARY_TEXT = "quick";
    // NUL ends the list for tesseract; the control bytes keep detection from calling it text
    private static final String PAD = "\0\u0001\u0002\u0003\u0004\u0005\u0006".repeat(64);
    private static final String[] TIFF_SIGNATURES = {"II*\0", "MM\0*", "II+\0", "MM\0+"};

    @TempDir
    Path tmp;

    private Path canary;

    @BeforeEach
    public void setUp() throws Exception {
        assumeTrue(TesseractOCRParserTest.canRun(), "can run OCR");
        canary = tmp.resolve("canary.png");
        try (InputStream is = getResourceAsStream("/test-documents/testOCR_spacing.png")) {
            Files.copy(is, canary);
        }
    }

    @Test
    public void canaryIsReadable() throws Exception {
        assertContains(CANARY_TEXT, parse(AUTO_DETECT_PARSER, canary, new Metadata(), new ParseContext()));
    }

    @Test
    public void fileListTypedByNameIsNotRead() throws Exception {
        Path list = write("x.png", canary + "\n" + PAD);
        Metadata metadata = new Metadata();
        String text = parse(AUTO_DETECT_PARSER, list, metadata, new ParseContext());
        // typed from the name alone, which is what routes it to OCR
        assertEquals("image/png", metadata.get(HttpHeaders.CONTENT_TYPE));
        assertNotContained(CANARY_TEXT, text);
    }

    @Test
    public void fileListNeverReachesTesseract() throws Exception {
        Path list = write("x.png", canary + "\n" + PAD);
        try (TikaInputStream tis = TikaInputStream.get(list)) {
            TikaException e = assertThrows(TikaException.class,
                    () -> parser().parse(tis, new BodyContentHandler(-1),
                            new Metadata(), new ParseContext()));
            assertEquals("TesseractOCRParser input is not an image tesseract accepts",
                    e.getMessage());
        }
    }

    @Test
    public void acceptedSignatureIsNotReadAsList() throws Exception {
        for (String signature : new String[]{
                "\u0089PNG\r\n\u001a\n",
                "\u00ff\u00d8\u00ff\n",
                "II*\0\n",
                "MM\0*\n",
                "II+\0\n",
                "MM\0+\n",
                "BM\n",
                "GIF87a\n",
                "GIF89a\n",
                "P1\n", "P2\n", "P3\n", "P4\n", "P5\n", "P6\n",
                "\0\0\0\fjP  \r\n\u0087\n"}) {
            Path list = write("x.png", signature + canary + "\n" + PAD);
            assertNotContained(CANARY_TEXT,
                    parse(parser(), list, new Metadata(), new ParseContext()));
        }
    }

    @Test
    public void tiffSignatureIsNotReadAsListAtAnyPageNumber() throws Exception {
        for (String pageNumber : new String[]{"0", "1", "2"}) {
            TesseractOCRConfig config = new TesseractOCRConfig();
            config.addOtherTesseractConfig("tessedit_page_number", pageNumber);
            ParseContext context = new ParseContext();
            context.set(TesseractOCRConfig.class, config);
            for (String signature : TIFF_SIGNATURES) {
                // the list entries at every index tesseract might start from
                Path list = write("x.tif", signature + "\n" + canary + "\n" + canary + "\n"
                        + canary + "\n" + PAD);
                try (TikaInputStream tis = TikaInputStream.get(list)) {
                    BodyContentHandler handler = new BodyContentHandler(-1);
                    TesseractOCRParser p = parser();
                    // an exit value of 0 and no output would pass for a blank image
                    assertThrows(TikaException.class,
                            () -> p.parse(tis, handler, new Metadata(), context));
                    assertNotContained(CANARY_TEXT, handler.toString());
                }
            }
        }
    }

    @Test
    public void urlInAListIsNotFetched() throws Exception {
        String token = UUID.randomUUID().toString();
        List<String> requests = new CopyOnWriteArrayList<>();
        try (ServerSocket listener = new ServerSocket(0, 50, InetAddress.getLoopbackAddress())) {
            Thread acceptor = new Thread(() -> {
                while (!listener.isClosed()) {
                    try (Socket socket = listener.accept();
                         BufferedReader reader = new BufferedReader(
                                 new InputStreamReader(socket.getInputStream(), ISO_8859_1))) {
                        socket.setSoTimeout(2000);
                        String line = reader.readLine();
                        // another test's client may reach a reused port
                        if (line != null && line.contains(token)) {
                            requests.add(line);
                        }
                    } catch (IOException e) {
                        // closed, or a client that sent nothing
                    }
                }
            });
            acceptor.setDaemon(true);
            acceptor.start();
            String url = "http://127.0.0.1:" + listener.getLocalPort() + "/" + token + ".png";
            for (String signature : new String[]{"\u0089PNG\r\n\u001a\n", "GIF89a\n", "II*\0\n",
                    "MM\0*\n"}) {
                Path list = write("x.png", signature + url + "\n" + PAD);
                parse(parser(), list, new Metadata(), new ParseContext());
            }
            Thread.sleep(500);
        }
        assertEquals(List.of(), requests);
    }

    @Test
    public void listReadIsDiscarded() throws Exception {
        // past the signature check, as if Leptonica and Tika disagreed about a signature
        Path dir = Files.createDirectory(tmp.resolve("isolated"));
        Path list = dir.resolve("input");
        Files.write(list, (canary + "\n").getBytes(ISO_8859_1));
        File out = tmp.resolve("out").toFile();
        TikaException e = assertThrows(TikaException.class,
                () -> parser().runTesseract(list, false, out,
                        new TesseractOCRConfig(), new ParseContext()));
        assertEquals("TesseractOCRParser input was not read as an image", e.getMessage());
    }

    @Test
    public void relativeListEntryDoesNotResolve() throws Exception {
        Path dir = Files.createDirectory(tmp.resolve("isolated"));
        Path list = dir.resolve("input");
        // the canary's name, which is not in the directory tesseract runs in
        Files.write(list, "canary.png\n".getBytes(ISO_8859_1));
        File out = tmp.resolve("out").toFile();
        TikaException e = assertThrows(TikaException.class,
                () -> parser().runTesseract(list, false, out,
                        new TesseractOCRConfig(), new ParseContext()));
        // never opened: a failed run, not a discarded read
        assertTrue(e.getMessage().startsWith("TesseractOCRParser bad exit value 1"), e.getMessage());
    }

    private static TesseractOCRParser parser() throws Exception {
        TesseractOCRParser p = new TesseractOCRParser();
        p.initialize(Collections.emptyMap());
        return p;
    }

    private Path write(String name, String content) throws Exception {
        Path p = tmp.resolve(name);
        Files.write(p, content.getBytes(ISO_8859_1));
        return p;
    }

    // text handed to the caller, whether or not the parse ends in an exception
    private String parse(Parser parser, Path path, Metadata metadata, ParseContext context)
            throws Exception {
        ContentHandler handler = new BodyContentHandler(-1);
        metadata.set(TikaCoreProperties.RESOURCE_NAME_KEY, path.getFileName().toString());
        try (TikaInputStream tis = TikaInputStream.get(path)) {
            parser.parse(tis, handler, metadata, context);
        } catch (TikaException e) {
            // the text is what matters here
        }
        return handler.toString();
    }
}
