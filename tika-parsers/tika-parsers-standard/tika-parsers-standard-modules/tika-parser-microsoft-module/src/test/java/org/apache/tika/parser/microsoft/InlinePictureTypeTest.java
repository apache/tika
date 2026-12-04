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
package org.apache.tika.parser.microsoft;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayList;
import java.util.List;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import org.apache.tika.TikaTest;
import org.apache.tika.metadata.HttpHeaders;
import org.apache.tika.metadata.Metadata;
import org.apache.tika.metadata.RTFMetadata;
import org.apache.tika.metadata.TikaCoreProperties;

/** Pictures in the body of a Microsoft document are INLINE (TIKA-5097). */
public class InlinePictureTypeTest extends TikaTest {

    @ParameterizedTest
    @ValueSource(strings = {"testWORD_1img.doc", "pictures.ppt", "testEXCEL_1img.xls"})
    public void testPicturesAreInline(String file) throws Exception {
        List<Metadata> metadataList = getRecursiveMetadata(file);
        int pictures = 0;
        for (Metadata m : metadataList.subList(1, metadataList.size())) {
            String type = m.get(TikaCoreProperties.EMBEDDED_RESOURCE_TYPE);
            String mime = m.get(HttpHeaders.CONTENT_TYPE);
            if (mime == null || !mime.startsWith("image/")
                    || TikaCoreProperties.EmbeddedResourceType.THUMBNAIL.name().equals(type)) {
                continue;
            }
            pictures++;
            assertEquals(TikaCoreProperties.EmbeddedResourceType.INLINE.name(), type,
                    m.get(TikaCoreProperties.EMBEDDED_RESOURCE_PATH));
        }
        assertTrue(pictures > 0, "no pictures in " + file);
    }

    // direct children only: nested containers (gzip'd emz, attached files) type their own
    @ParameterizedTest
    @ValueSource(strings = {"testWORD2003.xml", "testWORD_2003ml.xml", "testWORD_2006ml.xml"})
    public void testWordXmlPicturesAreInline(String file) throws Exception {
        int pictures = 0;
        for (Metadata m : directChildren(file)) {
            String mime = m.get(HttpHeaders.CONTENT_TYPE);
            if (mime != null && mime.startsWith("image/")) {
                pictures++;
                assertType(TikaCoreProperties.EmbeddedResourceType.INLINE, m);
            }
        }
        assertTrue(pictures > 0, "no pictures in " + file);
    }

    @Test
    public void testWordMLObjectPreviewIsInline() throws Exception {
        int previews = 0;
        for (Metadata m : directChildren("testWORD2003.xml")) {
            String name = m.get(TikaCoreProperties.RESOURCE_NAME_KEY);
            if (name != null && name.endsWith(".emz")) {
                previews++;
                assertType(TikaCoreProperties.EmbeddedResourceType.INLINE, m);
            } else if ("oledata.mso".equals(name)) {
                assertNull(m.get(TikaCoreProperties.EMBEDDED_RESOURCE_TYPE));
            }
        }
        assertTrue(previews > 0);
    }

    @Test
    public void testRTFPictsAreInline() throws Exception {
        int picts = 0;
        int objects = 0;
        for (Metadata m : directChildren("testRTFEmbeddedFiles.rtf")) {
            // only a \pict carries rtf_meta:thumbnail; \objdata payloads do not
            if (m.get(RTFMetadata.THUMBNAIL) != null) {
                picts++;
                assertType(TikaCoreProperties.EmbeddedResourceType.INLINE, m);
            } else {
                objects++;
                assertNull(m.get(TikaCoreProperties.EMBEDDED_RESOURCE_TYPE),
                        m.get(TikaCoreProperties.EMBEDDED_RESOURCE_PATH));
            }
        }
        assertTrue(picts > 0, "no picts");
        assertTrue(objects > 0, "no objects");
    }

    private List<Metadata> directChildren(String file) throws Exception {
        List<Metadata> metadataList = getRecursiveMetadata(file);
        List<Metadata> children = new ArrayList<>();
        for (Metadata m : metadataList.subList(1, metadataList.size())) {
            String path = m.get(TikaCoreProperties.EMBEDDED_RESOURCE_PATH);
            if (path != null && path.lastIndexOf('/') == 0) {
                children.add(m);
            }
        }
        return children;
    }

    private static void assertType(TikaCoreProperties.EmbeddedResourceType expected, Metadata m) {
        assertEquals(expected.name(), m.get(TikaCoreProperties.EMBEDDED_RESOURCE_TYPE),
                m.get(TikaCoreProperties.EMBEDDED_RESOURCE_PATH));
    }
}
