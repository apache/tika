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

import java.io.IOException;

import org.xml.sax.ContentHandler;
import org.xml.sax.SAXException;

import org.apache.tika.io.TikaInputStream;
import org.apache.tika.metadata.Metadata;
import org.apache.tika.parser.ParseContext;

/**
 * Implementations are typically bound as a single shared instance reused across concurrent
 * parses (see {@link ParsingEmbeddedDocumentExtractor#INSTANCE}) -- do not cache per-parse
 * state on {@code this}; read it from the {@link ParseContext} parameter on each call instead.
 */
public interface EmbeddedDocumentExtractor {
    /**
     * Determines whether the given embedded document should be parsed.
     * <p>
     * Note: Implementations may throw {@link org.apache.tika.exception.EmbeddedLimitReachedException}
     * (a RuntimeException) if a limit is exceeded and throwing is configured.
     *
     * @param metadata     the metadata for the embedded document
     * @param parseContext the parse context of the enclosing parse
     * @return true if the embedded document should be parsed
     */
    boolean shouldParseEmbedded(Metadata metadata, ParseContext parseContext);

    /**
     * Processes the supplied embedded resource, calling the delegating
     * parser with the appropriate details.
     *
     * @param stream       The embedded resource
     * @param handler      The handler to use
     * @param metadata     The metadata for the embedded resource
     * @param parseContext The parse context
     * @param outputHtml   Should we write the resource's file name as a heading, or has the
     *                     parser already done so?
     * @throws org.xml.sax.SAXException
     * @throws java.io.IOException
     */
    void parseEmbedded(TikaInputStream stream, ContentHandler handler, Metadata metadata, ParseContext parseContext,
                       boolean outputHtml) throws SAXException, IOException;
}
