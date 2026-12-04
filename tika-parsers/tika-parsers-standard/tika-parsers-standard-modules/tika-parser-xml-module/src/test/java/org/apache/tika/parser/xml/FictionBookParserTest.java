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
package org.apache.tika.parser.xml;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.util.List;

import org.junit.jupiter.api.Test;
import org.xml.sax.ContentHandler;

import org.apache.tika.TikaTest;
import org.apache.tika.io.TikaInputStream;
import org.apache.tika.metadata.Metadata;
import org.apache.tika.metadata.TikaCoreProperties;
import org.apache.tika.parser.ParseContext;
import org.apache.tika.sax.BodyContentHandler;

public class FictionBookParserTest extends TikaTest {

    @Test
    public void testFB2() throws Exception {
        try (TikaInputStream tis = getResourceAsStream("/test-documents/test.fb2")) {
            Metadata metadata = new Metadata();
            ContentHandler handler = new BodyContentHandler();
            new FictionBookParser().parse(tis, handler, metadata, new ParseContext());
            String content = handler.toString();

            assertContains("1812", content);
        }
    }

    @Test
    public void testBodyImageIsInline() throws Exception {
        List<Metadata> metadataList = getRecursiveMetadata("test.fb2");
        String bodyType = null;
        String coverType = null;
        for (Metadata m : metadataList) {
            String name = m.get(TikaCoreProperties.RESOURCE_NAME_KEY);
            if ("tolstoy_port.png".equals(name)) {
                bodyType = m.get(TikaCoreProperties.EMBEDDED_RESOURCE_TYPE);
            } else if ("cover.jpg".equals(name)) {
                coverType = m.get(TikaCoreProperties.EMBEDDED_RESOURCE_TYPE);
            }
        }
        assertEquals(TikaCoreProperties.EmbeddedResourceType.INLINE.toString(), bodyType);
        assertEquals(TikaCoreProperties.EmbeddedResourceType.THUMBNAIL.toString(), coverType);
    }
}
