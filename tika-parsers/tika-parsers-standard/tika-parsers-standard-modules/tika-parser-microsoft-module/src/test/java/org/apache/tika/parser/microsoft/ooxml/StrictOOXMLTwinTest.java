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
package org.apache.tika.parser.microsoft.ooxml;

import static java.nio.charset.StandardCharsets.ISO_8859_1;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;

import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;
import java.util.TreeMap;
import java.util.stream.Collectors;
import java.util.zip.ZipEntry;
import java.util.zip.ZipInputStream;
import java.util.zip.ZipOutputStream;

import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import org.apache.tika.TikaTest;
import org.apache.tika.io.TikaInputStream;
import org.apache.tika.metadata.Metadata;
import org.apache.tika.metadata.TikaCoreProperties;

/**
 * A Transitional file rewritten with the Strict namespaces and relationship types gives
 * the same text, embedded files and properties as the original.
 */
public class StrictOOXMLTwinTest extends TikaTest {

    private static final String[] COMPARED_PREFIXES =
            {"custom:", "extended-properties:", "dc:", "dcterms:", "meta:", "Content-Type"};

    @ParameterizedTest
    @ValueSource(strings = {"testEXCEL_macro.xlsm", "testWORD_macros.docm",
            "testPPT_macros.pptm", "testDdeLink.xlsx", "testDataConnections.xlsx",
            "testEXCEL_custom_props.xlsx", "testWORD_custom_props.docx",
            "testPPT_custom_props.pptx", "testEXCEL_charts.xlsx", "testWORD_charts.docx",
            "testPPT_charts.pptx", "testEXCEL_diagramData.xlsx", "testWORD_diagramData.docx",
            "testPPT_diagramData.pptx", "testComment.xlsx", "testWORD_features.docx",
            "testPPT_various.pptx", "EmbeddedDocument.docx", "testExcel_embeddedPDF.xlsx"})
    public void testSameAsTransitional(String file) throws Exception {
        List<Metadata> transitional = getRecursiveMetadata(file);
        List<Metadata> strict;
        try (InputStream is = getResourceAsStream("/test-documents/" + file);
                TikaInputStream tis = TikaInputStream.get(strict(is))) {
            strict = getRecursiveMetadata(tis, false);
        }
        assertFalse(body(transitional.get(0)).isBlank());
        assertEquals(transitional.size(), strict.size());
        for (int i = 0; i < transitional.size(); i++) {
            assertEquals(body(transitional.get(i)), body(strict.get(i)), "body of " + i);
        }
        assertEquals(compared(transitional.get(0)), compared(strict.get(0)));
        assertEquals(exceptions(transitional.get(0)), exceptions(strict.get(0)));
    }

    // the head repeats metadata that differs, e.g. the file's name
    private static String body(Metadata metadata) {
        String xhtml = metadata.get(TikaCoreProperties.TIKA_CONTENT);
        return xhtml.substring(xhtml.indexOf("<body"));
    }

    private static List<String> exceptions(Metadata metadata) {
        return Arrays.stream(metadata.names()).filter(n -> n.startsWith("tk:exception"))
                .sorted().collect(Collectors.toList());
    }

    private static TreeMap<String, List<String>> compared(Metadata metadata) {
        TreeMap<String, List<String>> values = new TreeMap<>();
        for (String name : metadata.names()) {
            for (String prefix : COMPARED_PREFIXES) {
                if (name.startsWith(prefix)) {
                    values.put(name, List.of(metadata.getValues(name)));
                }
            }
        }
        return values;
    }

    private static byte[] strict(InputStream transitional) throws Exception {
        ByteArrayOutputStream bos = new ByteArrayOutputStream();
        try (ZipInputStream zis = new ZipInputStream(transitional);
                ZipOutputStream zos = new ZipOutputStream(bos)) {
            for (ZipEntry e = zis.getNextEntry(); e != null; e = zis.getNextEntry()) {
                byte[] bytes = zis.readAllBytes();
                String name = e.getName().toLowerCase(Locale.ROOT);
                if (!"[content_types].xml".equals(name) && (name.endsWith(".xml")
                        || name.endsWith(".rels") || name.endsWith(".vml"))) {
                    bytes = strict(new String(bytes, ISO_8859_1)).getBytes(ISO_8859_1);
                }
                zos.putNextEntry(new ZipEntry(e.getName()));
                zos.write(bytes);
                zos.closeEntry();
            }
        }
        return bos.toByteArray();
    }

    private static String strict(String xml) {
        String ooxml = "http://purl.oclc.org/ooxml/";
        return xml.replaceAll("http://schemas\\.openxmlformats\\.org/(officeDocument|"
                        + "spreadsheetml|wordprocessingml|presentationml|drawingml)/2006/",
                        ooxml + "$1/")
                // the two names that Strict spells differently
                .replace(ooxml + "officeDocument/relationships/extended-properties",
                        ooxml + "officeDocument/relationships/extendedProperties")
                .replace(ooxml + "officeDocument/relationships/custom-properties",
                        ooxml + "officeDocument/relationships/customProperties")
                .replace(ooxml + "officeDocument/extended-properties",
                        ooxml + "officeDocument/extendedProperties")
                .replace(ooxml + "officeDocument/custom-properties",
                        ooxml + "officeDocument/customProperties");
    }
}
