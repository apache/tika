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
package org.apache.tika.extractor;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Set;

import org.junit.jupiter.api.Test;
import org.xml.sax.ContentHandler;
import org.xml.sax.SAXException;

import org.apache.tika.exception.TikaException;
import org.apache.tika.io.TikaInputStream;
import org.apache.tika.metadata.HttpHeaders;
import org.apache.tika.metadata.Metadata;
import org.apache.tika.metadata.TikaCoreProperties;
import org.apache.tika.mime.MediaType;
import org.apache.tika.mime.MediaTypeRegistry;
import org.apache.tika.parser.CompositeParser;
import org.apache.tika.parser.ParseContext;
import org.apache.tika.parser.Parser;
import org.apache.tika.parser.RecursiveParserWrapper;
import org.apache.tika.sax.BasicContentHandlerFactory;
import org.apache.tika.sax.RecursiveParserWrapperHandler;
import org.apache.tika.sax.ToTextContentHandler;
import org.apache.tika.sax.XHTMLContentHandler;

public class InlineImageTextTest {

    @Test
    public void testRoutes() throws Exception {
        assertEquals("|ocr", write(InlineImageText.IMAGE, true, true, "image/png"));
        assertEquals("ocr|", write(InlineImageText.PARENT, true, true, "image/png"));
        assertEquals("ocr|ocr", write(InlineImageText.BOTH, true, true, "image/png"));
    }

    @Test
    public void testOnlyInlineImagesWithAParent() throws Exception {
        for (InlineImageText mode : InlineImageText.values()) {
            assertEquals("|ocr", write(mode, false, true, "image/png"), mode.name());
            assertEquals("|ocr", write(mode, true, false, "image/png"), mode.name());
            // labelled inline, but not an image
            assertEquals("|ocr", write(mode, true, true, "application/pdf"), mode.name());
            assertEquals("|ocr", write(mode, true, true, null), mode.name());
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
            content = content == null ? "" : content.strip();
            switch (document.getInt(TikaCoreProperties.EMBEDDED_DEPTH)) {
                case 0 -> assertEquals("deck", content);
                case 1 -> assertEquals("sheet ocr", content.replaceAll("\\s+", " "));
                default -> assertEquals("", content);
            }
        }
    }

    private static final MediaType DECK = MediaType.application("x-deck");
    private static final MediaType PICTURE = MediaType.image("x-deck-picture");

    /** A deck (0) holds a sheet (1) as an attachment; the sheet holds an inline image (2). */
    private static class DeckParser implements Parser {
        @Override
        public Set<MediaType> getSupportedTypes(ParseContext context) {
            return Set.of(DECK, PICTURE);
        }

        @Override
        public void parse(TikaInputStream stream, ContentHandler handler, Metadata metadata,
                          ParseContext context) throws IOException, SAXException, TikaException {
            int level = Integer.parseInt(new String(stream.readAllBytes(), StandardCharsets.UTF_8));
            if (level == 2) {
                handler = InlineImageText.PARENT.route(handler, metadata, context);
            }
            XHTMLContentHandler xhtml = new XHTMLContentHandler(handler, metadata, context);
            xhtml.startDocument();
            xhtml.element("p", level == 0 ? "deck" : level == 1 ? "sheet" : "ocr");
            if (level < 2) {
                Metadata child = new Metadata();
                child.set(HttpHeaders.CONTENT_TYPE, (level == 0 ? DECK : PICTURE).toString());
                child.set(TikaCoreProperties.EMBEDDED_RESOURCE_TYPE, (level == 0
                        ? TikaCoreProperties.EmbeddedResourceType.ATTACHMENT
                        : TikaCoreProperties.EmbeddedResourceType.INLINE).name());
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

    // returns parent text | image text
    private static String write(InlineImageText mode, boolean inline, boolean hasParent,
                                String mime) throws Exception {
        ContentHandler parent = new ToTextContentHandler();
        ContentHandler image = new ToTextContentHandler();
        ParseContext context = new ParseContext();
        if (hasParent) {
            context.set(ParentContentHandler.class, new ParentContentHandler(parent));
        }
        Metadata metadata = new Metadata();
        if (mime != null) {
            metadata.set(HttpHeaders.CONTENT_TYPE, mime);
        }
        metadata.set(TikaCoreProperties.EMBEDDED_RESOURCE_TYPE,
                (inline ? TikaCoreProperties.EmbeddedResourceType.INLINE :
                        TikaCoreProperties.EmbeddedResourceType.ATTACHMENT).name());
        XHTMLContentHandler xhtml = new XHTMLContentHandler(
                mode.route(image, metadata, context), metadata, context);
        xhtml.startDocument();
        xhtml.characters("ocr");
        xhtml.endDocument();
        return parent.toString().strip() + "|" + image.toString().strip();
    }
}
