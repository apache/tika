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

import org.xml.sax.ContentHandler;

import org.apache.tika.metadata.HttpHeaders;
import org.apache.tika.metadata.Metadata;
import org.apache.tika.metadata.TikaCoreProperties;
import org.apache.tika.parser.ParseContext;
import org.apache.tika.sax.BodyContentHandler;
import org.apache.tika.sax.EmbeddedContentHandler;
import org.apache.tika.sax.TeeContentHandler;

/**
 * Where the text recognized in an inline image (embedded resource type {@code INLINE}) is
 * written when documents are handled one by one, as in /rmeta and tika-pipes. Any other
 * image, an inline part that is not an image, and any parse without a
 * {@link ParentContentHandler}, writes to its own handler.
 *
 * @since Apache Tika 4.3
 */
public enum InlineImageText {
    /** The image's own content. */
    IMAGE,
    /** The content of the document that holds the image; the image's own stays empty. */
    PARENT,
    /** Both. */
    BOTH;

    /**
     * @param handler the image's own handler
     * @return the handler a recognizer should write the image's text to
     */
    public ContentHandler route(ContentHandler handler, Metadata metadata, ParseContext context) {
        if (this == IMAGE) {
            return handler;
        }
        ParentContentHandler parent = context.get(ParentContentHandler.class);
        if (parent == null) {
            return handler;
        }
        String type = metadata.get(TikaCoreProperties.EMBEDDED_RESOURCE_TYPE);
        if (!TikaCoreProperties.EmbeddedResourceType.INLINE.name().equals(type)) {
            return handler;
        }
        // a mislabelled document keeps its own text
        String mime = metadata.get(HttpHeaders.CONTENT_TYPE);
        if (mime == null || !mime.startsWith("image/")) {
            return handler;
        }
        ContentHandler toParent = new EmbeddedContentHandler(
                new BodyContentHandler(parent.getContentHandler()));
        if (this == PARENT) {
            return toParent;
        }
        return new TeeContentHandler(toParent, handler);
    }
}
