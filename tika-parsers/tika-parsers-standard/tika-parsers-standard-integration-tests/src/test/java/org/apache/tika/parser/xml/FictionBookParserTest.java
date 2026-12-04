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

import java.io.InputStream;
import java.util.List;

import org.junit.jupiter.api.Test;

import org.apache.tika.TikaTest;
import org.apache.tika.extractor.ContainerExtractor;
import org.apache.tika.extractor.ParserContainerExtractor;
import org.apache.tika.io.TikaInputStream;
import org.apache.tika.metadata.Metadata;
import org.apache.tika.metadata.TikaCoreProperties;
import org.apache.tika.parser.ParseContext;

public class FictionBookParserTest extends TikaTest {

    @Test
    public void testEmbedded() throws Exception {
        try (InputStream input = FictionBookParserTest.class
                .getResourceAsStream("/test-documents/test.fb2")) {
            ContainerExtractor extractor = new ParserContainerExtractor();
            TikaInputStream tis = TikaInputStream.get(input);
            ParseContext parseContext = new ParseContext();
            assertEquals(true, extractor.isSupported(tis, parseContext));

            // Process it
            TikaTest.TrackingHandler handler = new TikaTest.TrackingHandler();
            extractor.extract(tis, null, handler, parseContext);

            assertEquals(2, handler.filenames.size());
        }
    }

    @Test
    public void testCoverIsThumbnailAndBodyImageInline() throws Exception {
        List<Metadata> metadataList = getRecursiveMetadata("test.fb2");
        assertEquals(3, metadataList.size());
        for (Metadata m : metadataList.subList(1, metadataList.size())) {
            String name = m.get(TikaCoreProperties.RESOURCE_NAME_KEY);
            String type = m.get(TikaCoreProperties.EMBEDDED_RESOURCE_TYPE);
            if ("cover.jpg".equals(name)) {
                assertEquals(TikaCoreProperties.EmbeddedResourceType.THUMBNAIL.toString(), type);
            } else {
                assertEquals(TikaCoreProperties.EmbeddedResourceType.INLINE.toString(), type, name);
            }
        }
    }
}
