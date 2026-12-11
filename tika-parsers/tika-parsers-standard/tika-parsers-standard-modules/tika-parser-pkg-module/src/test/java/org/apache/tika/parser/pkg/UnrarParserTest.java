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
package org.apache.tika.parser.pkg;

import static java.nio.charset.StandardCharsets.UTF_8;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.fail;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.xml.sax.ContentHandler;

import org.apache.tika.exception.EncryptedDocumentException;
import org.apache.tika.extractor.EmbeddedDocumentExtractor;
import org.apache.tika.io.TikaInputStream;
import org.apache.tika.metadata.Metadata;
import org.apache.tika.metadata.TikaCoreProperties;
import org.apache.tika.parser.ParseContext;
import org.apache.tika.parser.Parser;
import org.apache.tika.sax.BodyContentHandler;
import org.apache.tika.sax.XHTMLContentHandler;
import org.apache.tika.utils.ProcessUtils;

/**
 * Test case for parsing unrar files.
 */
public class UnrarParserTest extends AbstractPkgTest {

    /**
     * Note - we don't currently support Encrypted RAR files,
     * so all we can do is throw a helpful exception
     */
    @Test
    public void testEncryptedRar() throws Exception {
        assumeTrue(ProcessUtils.checkCommand("unrar"));
        Parser parser = new UnrarParser();

        try (TikaInputStream tis = getResourceAsStream("/test-documents/test-documents-enc.rar")) {
            Metadata metadata = new Metadata();
            ContentHandler handler = new BodyContentHandler();

            // Note - we don't currently support encrypted RAR
            // files so we can't check the contents
            parser.parse(tis, handler, metadata, trackingContext);
            fail("No support yet for Encrypted RAR files");
        } catch (EncryptedDocumentException e) {
            // Good, as expected right now
        }
    }

    // a link in the extracted tree may point anywhere on the host
    @Test
    public void testLinksAreNotFollowed(@TempDir Path tmp) throws Exception {
        Path outside = Files.createDirectory(tmp.resolve("outside"));
        Files.write(outside.resolve("secret.txt"), "secret".getBytes(UTF_8));
        Path extracted = Files.createDirectory(tmp.resolve("extracted"));
        Files.write(extracted.resolve("entry.txt"), "entry".getBytes(UTF_8));
        try {
            Files.createSymbolicLink(extracted.resolve("file-link.txt"),
                    outside.resolve("secret.txt"));
            Files.createSymbolicLink(extracted.resolve("dir-link"), outside);
        } catch (UnsupportedOperationException | IOException e) {
            assumeTrue(false, "cannot create symbolic links here");
        }
        List<String> seen = new ArrayList<>();
        EmbeddedDocumentExtractor recorder = new EmbeddedDocumentExtractor() {
            @Override
            public boolean shouldParseEmbedded(Metadata metadata, ParseContext context) {
                return true;
            }

            @Override
            public void parseEmbedded(TikaInputStream tis, ContentHandler handler,
                                      Metadata metadata, ParseContext context,
                                      boolean outputHtml) throws IOException {
                seen.add(metadata.get(TikaCoreProperties.ORIGINAL_RESOURCE_NAME) + "="
                        + new String(tis.readAllBytes(), UTF_8));
            }
        };
        ParseContext context = new ParseContext();
        XHTMLContentHandler xhtml =
                new XHTMLContentHandler(new BodyContentHandler(), new Metadata(), context);
        new UnrarParser().processDirectory(extracted, extracted, xhtml, recorder, context);
        assertEquals(List.of("entry.txt=entry"), seen);
    }
}
