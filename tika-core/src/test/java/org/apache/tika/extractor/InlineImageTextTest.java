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

import org.junit.jupiter.api.Test;
import org.xml.sax.ContentHandler;

import org.apache.tika.metadata.HttpHeaders;
import org.apache.tika.metadata.Metadata;
import org.apache.tika.metadata.TikaCoreProperties;
import org.apache.tika.parser.ParseContext;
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
