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

import static java.nio.charset.StandardCharsets.UTF_8;
import static org.junit.jupiter.api.Assertions.assertEquals;

import org.junit.jupiter.api.Test;
import org.xml.sax.helpers.DefaultHandler;

import org.apache.tika.io.TikaInputStream;
import org.apache.tika.metadata.Metadata;
import org.apache.tika.metadata.TikaCoreProperties;
import org.apache.tika.parser.ParseContext;

public class OPFParserTest {

    @Test
    public void testPublicationAndModification() throws Exception {
        assertDates("2026-11-11", "2026-12-19",
                "publication", "2026-11-11", "modification", "2026-12-19");
        assertDates("2026-11-11", "2026-12-19",
                "modification", "2026-12-19", "publication", "2026-11-11");
    }

    @Test
    public void testModificationOnly() throws Exception {
        assertDates(null, "2026-12-19", "modification", "2026-12-19");
    }

    @Test
    public void testCreationIsPreferred() throws Exception {
        assertDates("2025-01-02", "2026-12-19", "creation", "2025-01-02",
                "publication", "2026-11-11", "modification", "2026-12-19", "conversion", "2026-12-20");
        assertDates("2025-01-02", null, "creation", "2025-01-02", null, "2026-11-11");
    }

    @Test
    public void testPublicationIsPreferredToOthers() throws Exception {
        assertDates("2026-11-11", null, "publication", "2026-11-11", "conversion", "2026-12-20");
        assertDates("2026-11-11", null, "publication", "2026-11-11", null, "2026-12-20");
    }

    @Test
    public void testDatesWithoutKnownEvent() throws Exception {
        assertDates("2026-11-11", null, null, "2026-11-11");
        assertDates("2026-12-20", null, null, "2026-11-11", "conversion", "2026-12-20");
    }

    /**
     * As for other formats, a modification date is in UTC, and a partial one is left out.
     */
    @Test
    public void testModificationIsNormalized() throws Exception {
        assertDates(null, "2026-12-19T08:00:00Z", "modification", "2026-12-19T10:00:00+02:00");
        assertDates("2025", null, "publication", "2025", "modification", "2026");
    }

    /**
     * @param dates pairs of an event, which may be null, and a date
     */
    private static void assertDates(String created, String modified, String... dates) throws Exception {
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < dates.length; i += 2) {
            sb.append(dates[i] == null ? "<dc:date>" : "<dc:date opf:event=\"" + dates[i] + "\">")
                    .append(dates[i + 1]).append("</dc:date>");
        }
        Metadata metadata = parse(sb.toString());
        assertEquals(created, metadata.get(TikaCoreProperties.CREATED));
        assertEquals(modified, metadata.get(TikaCoreProperties.MODIFIED));
    }

    private static Metadata parse(String dates) throws Exception {
        String opf = "<package xmlns=\"http://www.idpf.org/2007/opf\" version=\"2.0\">"
                + "<metadata xmlns:dc=\"http://purl.org/dc/elements/1.1/\""
                + " xmlns:opf=\"http://www.idpf.org/2007/opf\">" + dates + "</metadata></package>";
        Metadata metadata = new Metadata();
        try (TikaInputStream tis = TikaInputStream.get(opf.getBytes(UTF_8))) {
            new OPFParser().parse(tis, new DefaultHandler(), metadata, new ParseContext());
        }
        return metadata;
    }
}
