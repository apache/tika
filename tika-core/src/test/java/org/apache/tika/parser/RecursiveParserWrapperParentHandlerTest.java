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
package org.apache.tika.parser;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.Collections;
import java.util.List;
import java.util.Set;

import org.junit.jupiter.api.Test;
import org.xml.sax.ContentHandler;
import org.xml.sax.SAXException;

import org.apache.tika.exception.TikaException;
import org.apache.tika.extractor.EmbeddedDocumentExtractor;
import org.apache.tika.extractor.EmbeddedDocumentUtil;
import org.apache.tika.extractor.ParentContentHandler;
import org.apache.tika.io.TikaInputStream;
import org.apache.tika.metadata.HttpHeaders;
import org.apache.tika.metadata.Metadata;
import org.apache.tika.metadata.TikaCoreProperties;
import org.apache.tika.mime.MediaType;
import org.apache.tika.mime.MediaTypeRegistry;
import org.apache.tika.sax.BasicContentHandlerFactory;
import org.apache.tika.sax.BodyContentHandler;
import org.apache.tika.sax.EmbeddedContentHandler;
import org.apache.tika.sax.RecursiveParserWrapperHandler;
import org.apache.tika.sax.XHTMLContentHandler;

/**
 * The {@link ParentContentHandler} of an embedded document is the handler of the document
 * that holds it, at every depth (TIKA-5096).
 */
public class RecursiveParserWrapperParentHandlerTest {

    private static final MediaType DECK = MediaType.application("x-deck");

    /** A deck (0) holds a sheet (1), which holds an image (2) that writes to its parent. */
    private static class DeckParser implements Parser {
        @Override
        public Set<MediaType> getSupportedTypes(ParseContext context) {
            return Collections.singleton(DECK);
        }

        @Override
        public void parse(TikaInputStream stream, ContentHandler handler, Metadata metadata,
                          ParseContext context) throws IOException, SAXException, TikaException {
            int level = Integer.parseInt(new String(stream.readAllBytes(), StandardCharsets.UTF_8));
            if (level == 2) {
                handler = new EmbeddedContentHandler(new BodyContentHandler(
                        context.get(ParentContentHandler.class).getContentHandler()));
            }
            XHTMLContentHandler xhtml = new XHTMLContentHandler(handler, metadata, context);
            xhtml.startDocument();
            xhtml.element("p", level == 0 ? "deck" : level == 1 ? "sheet" : "image");
            if (level < 2) {
                Metadata child = new Metadata();
                child.set(HttpHeaders.CONTENT_TYPE, DECK.toString());
                EmbeddedDocumentExtractor extractor =
                        EmbeddedDocumentUtil.getEmbeddedDocumentExtractor(context);
                try (TikaInputStream tis = TikaInputStream.get(
                        String.valueOf(level + 1).getBytes(StandardCharsets.UTF_8))) {
                    extractor.parseEmbedded(tis, xhtml, child, context, false);
                }
            }
            xhtml.endDocument();
        }
    }

    @Test
    public void testParentIsTheHoldingDocumentNotTheRoot() throws Exception {
        RecursiveParserWrapper wrapper = new RecursiveParserWrapper(
                new CompositeParser(new MediaTypeRegistry(), new DeckParser()));
        RecursiveParserWrapperHandler handler = new RecursiveParserWrapperHandler(
                new BasicContentHandlerFactory(BasicContentHandlerFactory.HANDLER_TYPE.TEXT, -1));
        Metadata metadata = new Metadata();
        metadata.set(HttpHeaders.CONTENT_TYPE, DECK.toString());
        try (TikaInputStream tis = TikaInputStream.get("0".getBytes(StandardCharsets.UTF_8))) {
            wrapper.parse(tis, handler, metadata, new ParseContext());
        }
        List<Metadata> documents = handler.getMetadataList();
        assertEquals(3, documents.size());
        for (Metadata document : documents) {
            String content = document.get(TikaCoreProperties.TIKA_CONTENT);
            content = content == null ? "" : content.strip().replaceAll("\\s+", " ");
            switch (document.getInt(TikaCoreProperties.EMBEDDED_DEPTH)) {
                case 0 -> assertEquals("deck", content);
                case 1 -> assertEquals("sheet image", content);
                default -> assertEquals("", content);
            }
        }
    }
}
