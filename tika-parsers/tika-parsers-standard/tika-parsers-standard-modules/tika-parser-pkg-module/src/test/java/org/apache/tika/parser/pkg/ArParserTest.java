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
package org.apache.tika.parser.pkg;

import static java.nio.charset.StandardCharsets.ISO_8859_1;
import static java.nio.charset.StandardCharsets.US_ASCII;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;
import org.xml.sax.ContentHandler;

import org.apache.tika.io.TikaInputStream;
import org.apache.tika.metadata.Metadata;
import org.apache.tika.sax.BodyContentHandler;

public class ArParserTest extends AbstractPkgTest {


    /**
     * Tests that the ParseContext parser is correctly fired for all the
     * embedded entries.
     */
    @Test
    public void testEmbedded() throws Exception {
        ContentHandler handler = new BodyContentHandler();
        Metadata metadata = new Metadata();

        try (TikaInputStream tis = getResourceAsStream("/test-documents/testARofText.ar")) {
            AUTO_DETECT_PARSER.parse(tis, handler, metadata, trackingContext);
        }

        assertEquals(1, tracker.filenames.size());
        assertEquals(1, tracker.mediatypes.size());
        assertEquals(1, tracker.modifiedAts.size());

        assertEquals("testTXT.txt", tracker.filenames.get(0));

        String modifiedAt = tracker.modifiedAts.get(0);
        assertTrue(modifiedAt.startsWith("201"), "Modified at " + modifiedAt);

        for (String type : tracker.mediatypes) {
            assertNull(type);
        }
        for (String crt : tracker.createdAts) {
            assertNull(crt);
        }

        tracker.reset();
        try (TikaInputStream tis = getResourceAsStream("/test-documents/testARofSND.ar")) {
            AUTO_DETECT_PARSER.parse(tis, handler, metadata, trackingContext);
        }

        assertEquals(1, tracker.filenames.size());
        assertEquals(1, tracker.mediatypes.size());
        assertEquals(1, tracker.modifiedAts.size());
        assertEquals("testAU.au", tracker.filenames.get(0));

        modifiedAt = tracker.modifiedAts.get(0);
        assertTrue(modifiedAt.startsWith("201"), "Modified at " + modifiedAt);

        for (String type : tracker.mediatypes) {
            assertNull(type);
        }
        for (String crt : tracker.createdAts) {
            assertNull(crt);
        }
    }

    /** A static library's symbol table is the linker's index, not a member to extract. */
    @Test
    public void testSymbolTablesAreSkipped() throws Exception {
        java.io.ByteArrayOutputStream ar = new java.io.ByteArrayOutputStream();
        ar.write("!<arch>\n".getBytes(US_ASCII));
        // GNU symbol table: big-endian count and offsets, then NUL-terminated names
        byte[] symtab = "\u0000\u0000\u0000\u0002\u0000\u0000\u0000d\u0000\u0000\u0000dfoo\u0000bar\u0000"
                .getBytes(ISO_8859_1);
        for (String name : new String[]{"/", "/SYM64/", "__.SYMDEF SORTED"}) {
            member(ar, name, symtab);
        }
        member(ar, "notes.txt/", "plain text member\n".getBytes(US_ASCII));

        try (TikaInputStream tis = TikaInputStream.get(ar.toByteArray())) {
            AUTO_DETECT_PARSER.parse(tis, new BodyContentHandler(), new Metadata(), trackingContext);
        }
        assertEquals(java.util.List.of("notes.txt"), tracker.filenames);
    }

    private static void member(java.io.ByteArrayOutputStream ar, String name, byte[] data) {
        ar.writeBytes(String.format(java.util.Locale.ROOT, "%-16s%-12s%-6s%-6s%-8s%-10d`\n",
                name, "0", "0", "0", "644", data.length).getBytes(US_ASCII));
        ar.writeBytes(data);
        if (data.length % 2 == 1) {
            ar.write('\n');
        }
    }
}
