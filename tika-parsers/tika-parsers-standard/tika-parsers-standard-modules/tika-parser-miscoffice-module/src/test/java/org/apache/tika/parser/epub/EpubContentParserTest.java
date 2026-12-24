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
package org.apache.tika.parser.epub;

import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

import org.junit.jupiter.api.Test;

import org.apache.tika.TikaTest;
import org.apache.tika.io.TikaInputStream;
import org.apache.tika.metadata.Metadata;

public class EpubContentParserTest extends TikaTest {

    private static final String XHTML_11 = "html PUBLIC \"-//W3C//DTD XHTML 1.1//EN\" "
            + "\"http://www.w3.org/TR/xhtml11/DTD/xhtml11.dtd\"";

    /**
     * One entity from each of the three sets of XHTML, and the space of the issue.
     */
    @Test
    public void testXhtmlEntities() throws Exception {
        String chapter = "<p>10&nbsp;km, caf&eacute;, &alpha;&lang;, &ldquo;x&rdquo;</p>";
        String expected = "10\u00a0km, caf\u00e9, \u03b1\u2329, \u201cx\u201d";
        assertContains("<p>" + expected + "</p>", xml(XHTML_11, chapter));
        try (TikaInputStream tis = TikaInputStream.get(epub(XHTML_11, chapter))) {
            assertContains(expected, getText(tis, AUTO_DETECT_PARSER));
        }
    }

    @Test
    public void testEntitiesThatAreNotFromXhtml() throws Exception {
        String xml = xml(XHTML_11 + " [<!ENTITY eacute \"OWN\">]",
                "<p>a&eacute;b&unknown;c&amp;nbsp;</p>");
        assertContains("<p>aOWNbc&amp;nbsp;</p>", xml);
    }

    @Test
    public void testEntityInDiscardedElement() throws Exception {
        String xml = xml(XHTML_11, "<style>s&eacute;s</style><p>text</p>");
        assertContains("<p>text</p>", xml);
        assertNotContained("\u00e9", xml);
    }

    private String xml(String doctype, String body) throws Exception {
        try (TikaInputStream tis = TikaInputStream.get(epub(doctype, body))) {
            return getXML(tis, AUTO_DETECT_PARSER, new Metadata()).xml;
        }
    }

    private static byte[] epub(String doctype, String body) throws Exception {
        ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        try (ZipOutputStream zip = new ZipOutputStream(bytes)) {
            put(zip, "mimetype", "application/epub+zip");
            put(zip, "META-INF/container.xml", "<container version=\"1.0\" "
                    + "xmlns=\"urn:oasis:names:tc:opendocument:xmlns:container\"><rootfiles>"
                    + "<rootfile full-path=\"content.opf\" "
                    + "media-type=\"application/oebps-package+xml\"/></rootfiles></container>");
            put(zip, "content.opf", "<package xmlns=\"http://www.idpf.org/2007/opf\" "
                    + "version=\"2.0\"><metadata/><manifest><item id=\"c\" href=\"c.xhtml\" "
                    + "media-type=\"application/xhtml+xml\"/></manifest>"
                    + "<spine><itemref idref=\"c\"/></spine></package>");
            put(zip, "c.xhtml", "<!DOCTYPE " + doctype + "><html "
                    + "xmlns=\"http://www.w3.org/1999/xhtml\"><head><title>t</title></head><body>"
                    + body + "</body></html>");
        }
        return bytes.toByteArray();
    }

    private static void put(ZipOutputStream zip, String name, String content) throws Exception {
        zip.putNextEntry(new ZipEntry(name));
        zip.write(content.getBytes(StandardCharsets.UTF_8));
    }
}
