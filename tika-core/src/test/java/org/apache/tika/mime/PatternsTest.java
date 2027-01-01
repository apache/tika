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
package org.apache.tika.mime;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.fail;

import java.util.List;
import java.util.regex.PatternSyntaxException;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import org.apache.tika.metadata.Metadata;
import org.apache.tika.metadata.TikaCoreProperties;
import org.apache.tika.parser.ParseContext;

public class PatternsTest {
    private final MimeTypes fullTypes = MimeTypes.getDefaultMimeTypes();

    private Patterns patterns;
    private MimeTypes types;
    private MimeType text;

    @BeforeEach
    public void setUp() throws MimeTypeException {
        patterns = new Patterns(new MediaTypeRegistry());
        types = new MimeTypes();
        text = types.forName("text/plain");
    }

    /**
     * Test add()
     */
    @Test
    public void testAdd() throws MimeTypeException {
        try {
            patterns.add(null, text);
            fail("Expected IllegalArgumentException");
        } catch (IllegalArgumentException e) {
            // expected result
        }
        try {
            patterns.add("", null);
            fail("Expected IllegalArgumentException");
        } catch (IllegalArgumentException e) {
            // expected result
        }
        try {
            patterns.add(null, null);
            fail("Expected IllegalArgumentException");
        } catch (IllegalArgumentException e) {
            // expected result
        }
    }

    /**
     * Test matches()
     */
    @Test
    public void testMatches() {
        try {
            patterns.matches(null);
            fail("Expected IllegalArgumentException");
        } catch (IllegalArgumentException e) {
            // expected result
        }
    }

    @Test
    public void testRejectedMimeTypePatternDoesNotPoisonLookups() throws Exception {
        types.addPattern(text, "file[0-9]+", true);
        assertThrows(PatternSyntaxException.class, () -> types.addPattern(text, "invalid(", true));
        ParseContext context = new ParseContext();
        Metadata metadata = new Metadata();
        metadata.set(TikaCoreProperties.RESOURCE_NAME_KEY, "file7");
        assertEquals(text.getType(), types.detect(null, metadata, context));
        metadata.set(TikaCoreProperties.RESOURCE_NAME_KEY, "unknown");
        assertEquals(MediaType.OCTET_STREAM, types.detect(null, metadata, context));
        types.addPattern(text, "other[0-9]+", true);
        metadata.set(TikaCoreProperties.RESOURCE_NAME_KEY, "other2");
        assertEquals(text.getType(), types.detect(null, metadata, context));
    }

    @Test
    public void testExtension() throws MimeTypeException {
        MimeType doc = types.forName("application/vnd.ms-word");
        patterns.add("*.doc", doc);

        assertEquals(".doc", doc.getExtension());
    }

    @Test
    public void testExtensions() throws Exception {
        MimeType jpeg = fullTypes.forName("image/jpeg");

        assertEquals(".jpg", jpeg.getExtension());

        List<String> extensions = jpeg.getExtensions();
        assertTrue(extensions.size() > 1);
        assertTrue(extensions.contains(".jpg"));
        assertTrue(extensions.contains(".jpeg"));
    }


    @Test
    public void testSerializationRoundTrip() throws Exception {
        patterns.add("*ile*.txt", text);
        Patterns copy = roundTrip(patterns);
        // compiledGlobs is transient; the glob path must rebuild it lazily
        assertEquals(text, copy.matches("file7.txt"));
    }

    @Test
    public void testRejectedRegexAfterDeserialization() throws Exception {
        patterns.add("file[0-9]+", true, text);
        Patterns copy = roundTrip(patterns);
        assertThrows(PatternSyntaxException.class, () -> copy.add("invalid(", true, text));
        assertEquals(text, copy.matches("file7"));
        assertNull(copy.matches("unknown"));
    }

    private static Patterns roundTrip(Patterns patterns) throws Exception {
        java.io.ByteArrayOutputStream bos = new java.io.ByteArrayOutputStream();
        try (java.io.ObjectOutputStream oos = new java.io.ObjectOutputStream(bos)) {
            oos.writeObject(patterns);
        }
        try (java.io.ObjectInputStream ois = new java.io.ObjectInputStream(
                new java.io.ByteArrayInputStream(bos.toByteArray()))) {
            return (Patterns) ois.readObject();
        }
    }
}
