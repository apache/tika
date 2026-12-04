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
package org.apache.tika.parser.json;

import java.io.IOException;
import java.io.InputStreamReader;
import java.io.Reader;
import java.nio.charset.Charset;
import java.nio.charset.StandardCharsets;
import java.util.Set;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.core.JsonToken;
import org.apache.commons.io.IOUtils;
import org.xml.sax.ContentHandler;
import org.xml.sax.SAXException;

import org.apache.tika.annotation.TikaComponent;
import org.apache.tika.config.ExceptionReporting;
import org.apache.tika.detect.AutoDetectReader;
import org.apache.tika.detect.EncodingDetector;
import org.apache.tika.detect.json.JsonDetector;
import org.apache.tika.detect.json.JsonSniffer;
import org.apache.tika.exception.TikaException;
import org.apache.tika.io.TikaInputStream;
import org.apache.tika.metadata.HttpHeaders;
import org.apache.tika.metadata.Metadata;
import org.apache.tika.metadata.TikaCoreProperties;
import org.apache.tika.mime.MediaType;
import org.apache.tika.parser.AbstractEncodingDetectorParser;
import org.apache.tika.parser.ParseContext;
import org.apache.tika.parser.csv.TextAndCSVParser;
import org.apache.tika.sax.XHTMLContentHandler;
import org.apache.tika.utils.ExceptionUtils;

/**
 * Parser for JSON and JSON Lines. Emits one {@code <p>} per scalar in document order, as {@code key: value}
 * for an object member and the bare value for an array element; a key whose value is an object
 * or array gets a {@code <p>} of its own. Strings are unescaped. Nesting is not marked up.
 * <p>
 * As lenient as {@link JsonSniffer}, and reads every root value, whichever of the two types
 * the document came in as. UTF-16 and UTF-32 are recognized as JSON defines them; otherwise
 * the encoding detector decides, so JSON in a legacy encoding is read too. A document whose
 * start is not JSON (a mislabeled file) goes to {@link TextAndCSVParser}. One that goes wrong
 * later (truncated, or a bad line in JSON Lines) keeps the text up to that point, writes the rest
 * of the input as plain text and records a {@link TikaCoreProperties#TIKA_META_EXCEPTION_WARNING}.
 */
@TikaComponent
public class JsonParser extends AbstractEncodingDetectorParser {

    private static final long serialVersionUID = 6309915468827151347L;

    private static final Set<MediaType> SUPPORTED_TYPES =
            Set.of(JsonDetector.JSON, JsonDetector.JSON_LINES);

    public JsonParser() {
    }

    public JsonParser(EncodingDetector encodingDetector) {
        super(encodingDetector);
    }

    @Override
    public Set<MediaType> getSupportedTypes(ParseContext context) {
        return SUPPORTED_TYPES;
    }

    @Override
    public void parse(TikaInputStream tis, ContentHandler handler, Metadata metadata,
                      ParseContext context) throws IOException, SAXException, TikaException {
        byte[] prefix = new byte[JsonSniffer.PREFIX_LENGTH];
        int n = JsonSniffer.readPrefix(tis, prefix);
        if (JsonSniffer.sniff(prefix, n) == JsonSniffer.Verdict.NOT_JSON) {
            new TextAndCSVParser(getEncodingDetector(context))
                    .parse(tis, handler, metadata, context);
            return;
        }
        tis.setCloseShield();
        try {
            Charset charset = JsonSniffer.charset(prefix, n);
            Reader reader;
            if (StandardCharsets.UTF_8.equals(charset)) {
                // no BOM or NUL pattern: UTF-8, or a legacy encoding
                AutoDetectReader detected =
                        new AutoDetectReader(tis, metadata, getEncodingDetector(context));
                charset = detected.getCharset();
                reader = detected;
            } else {
                IOUtils.skipFully(tis, JsonSniffer.bomLength(prefix, n));
                reader = new InputStreamReader(tis, charset);
            }
            MediaType declared = MediaType.parse(metadata.get(HttpHeaders.CONTENT_TYPE));
            MediaType type = declared == null ? JsonDetector.JSON : declared.getBaseType();
            metadata.set(HttpHeaders.CONTENT_TYPE, new MediaType(type, charset).toString());
            metadata.set(HttpHeaders.CONTENT_ENCODING, charset.name());

            XHTMLContentHandler xhtml = new XHTMLContentHandler(handler, metadata, context);
            xhtml.startDocument();
            TailReader tail = new TailReader(reader);
            try (com.fasterxml.jackson.core.JsonParser json =
                         JsonSniffer.FACTORY.createParser(tail)) {
                try {
                    write(json, xhtml, tail);
                } catch (JsonProcessingException e) {
                    metadata.add(TikaCoreProperties.TIKA_META_EXCEPTION_WARNING,
                            warning(e, json, context));
                    writeRest(tail, xhtml);
                }
            } finally {
                xhtml.endDocument();
            }
        } finally {
            tis.removeCloseShield();
        }
    }

    private static void write(com.fasterxml.jackson.core.JsonParser json, XHTMLContentHandler xhtml,
                              TailReader tail) throws IOException, SAXException {
        String key = null;
        JsonToken token;
        while ((token = json.nextToken()) != null) {
            switch (token) {
                case FIELD_NAME:
                    key = json.currentName();
                    break;
                case START_OBJECT:
                case START_ARRAY:
                    if (key != null) {
                        xhtml.element("p", key);
                        key = null;
                    }
                    break;
                case END_OBJECT:
                case END_ARRAY:
                    break;
                default:
                    String value = json.getText();
                    if (key != null) {
                        xhtml.element("p", value.isEmpty() ? key : key + ": " + value);
                        key = null;
                    } else if (!value.isEmpty()) {
                        xhtml.element("p", value);
                    }
                    break;
            }
            if (token != JsonToken.FIELD_NAME) {
                tail.commit(json.currentLocation().getCharOffset());
            }
        }
    }

    private static String warning(JsonProcessingException e,
                                  com.fasterxml.jackson.core.JsonParser json, ParseContext context) {
        String warning = "Malformed JSON at character " + json.currentLocation().getCharOffset()
                + "; the rest is written as plain text";
        // Jackson's message quotes document content
        ExceptionReporting reporting = ExceptionReporting.get(context);
        if (reporting.getLevel() == ExceptionReporting.Level.FULL) {
            warning += ": " + e.getOriginalMessage();
        }
        return ExceptionUtils.truncate(warning, reporting.getMaxLength());
    }

    private static void writeRest(TailReader tail, XHTMLContentHandler xhtml)
            throws IOException, SAXException {
        boolean open = false;
        String pending = tail.uncommitted();
        if (!pending.isEmpty()) {
            xhtml.startElement("p");
            open = true;
            xhtml.characters(pending);
        }
        char[] buffer = new char[8192];
        int n;
        while ((n = tail.readRest(buffer)) != -1) {
            if (n > 0 && !open) {
                xhtml.startElement("p");
                open = true;
            }
            xhtml.characters(buffer, 0, n);
        }
        if (open) {
            xhtml.endElement("p");
        }
    }

    /**
     * Keeps what Jackson has read past the last token written, so that a parse error can hand
     * the rest of the input back as text. Bounded by Jackson's maximum string length; past
     * that, the uncommitted text is dropped.
     */
    private static final class TailReader extends Reader {

        private static final int MAX_PENDING =
                JsonSniffer.FACTORY.streamReadConstraints().getMaxStringLength();

        private final Reader delegate;
        private final StringBuilder pending = new StringBuilder();
        private long pendingStart;
        private long committed;
        private boolean closed;

        TailReader(Reader delegate) {
            this.delegate = delegate;
        }

        void commit(long offset) {
            committed = offset;
        }

        String uncommitted() {
            trim();
            return pending.toString();
        }

        int readRest(char[] buffer) throws IOException {
            // Jackson closes its source at EOF
            return closed ? -1 : delegate.read(buffer, 0, buffer.length);
        }

        @Override
        public int read(char[] cbuf, int off, int len) throws IOException {
            trim();
            int n = delegate.read(cbuf, off, len);
            if (n > 0) {
                if (pending.length() + n > MAX_PENDING) {
                    pendingStart += pending.length() + n;
                    pending.setLength(0);
                } else {
                    pending.append(cbuf, off, n);
                }
            }
            return n;
        }

        private void trim() {
            long drop = Math.min(committed - pendingStart, pending.length());
            if (drop > 0) {
                pending.delete(0, (int) drop);
                pendingStart += drop;
            }
        }

        @Override
        public void close() throws IOException {
            closed = true;
            delegate.close();
        }
    }
}
