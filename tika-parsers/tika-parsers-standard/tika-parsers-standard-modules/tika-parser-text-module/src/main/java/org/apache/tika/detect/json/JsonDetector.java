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
package org.apache.tika.detect.json;

import java.io.IOException;

import org.apache.tika.annotation.TikaComponent;
import org.apache.tika.detect.Detector;
import org.apache.tika.io.TikaInputStream;
import org.apache.tika.metadata.Metadata;
import org.apache.tika.metadata.TikaCoreProperties;
import org.apache.tika.mime.MediaType;
import org.apache.tika.parser.ParseContext;

/**
 * Detects JSON from content: the first {@link JsonSniffer#PREFIX_LENGTH} bytes must parse as
 * JSON objects or arrays with at least one key or string. One value is
 * {@code application/json}, several are {@code application/x-ndjson} (JSON Lines). JSON has
 * no magic, and text quoted in a JSON string can match another type's: {@code <html>},
 * {@code %PDF-}. Returns only the generic types; a more specific JSON type found by name
 * still wins in {@code DefaultDetector}.
 */
@TikaComponent
public class JsonDetector implements Detector {

    private static final long serialVersionUID = -4718365402973214680L;

    public static final MediaType JSON = MediaType.application("json");
    public static final MediaType JSON_LINES = MediaType.application("x-ndjson");

    private static final int HEAD_LENGTH = 16;

    @Override
    public MediaType detect(TikaInputStream tis, Metadata metadata, ParseContext parseContext)
            throws IOException {
        if (tis == null) {
            return MediaType.OCTET_STREAM;
        }
        // almost every document is ruled out by its first byte
        byte[] head = new byte[HEAD_LENGTH];
        int n = JsonSniffer.readPrefix(tis, head);
        if (n == 0 || !JsonSniffer.plausibleStart(head, n)) {
            return MediaType.OCTET_STREAM;
        }
        byte[] prefix = new byte[JsonSniffer.PREFIX_LENGTH];
        n = JsonSniffer.readPrefix(tis, prefix);
        switch (JsonSniffer.sniff(prefix, n)) {
            case JSON:
                // one value in view, in a file whose name says JSON Lines
                return JSON_LINES.toString().equals(
                        metadata.get(TikaCoreProperties.CONTENT_TYPE_MAGIC_DETECTED))
                        ? JSON_LINES : JSON;
            case JSON_LINES:
                return JSON_LINES;
            default:
                return MediaType.OCTET_STREAM;
        }
    }
}
