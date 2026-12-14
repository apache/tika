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
package org.apache.tika.parser.ocr;

import java.io.FilterReader;
import java.io.IOException;
import java.io.Reader;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.List;

import org.xml.sax.Attributes;
import org.xml.sax.SAXException;
import org.xml.sax.helpers.DefaultHandler;

import org.apache.tika.exception.TikaException;
import org.apache.tika.layout.BoundingBox;
import org.apache.tika.layout.PositionedBlock;
import org.apache.tika.layout.PositionedLine;
import org.apache.tika.layout.PositionedLine.Role;
import org.apache.tika.layout.PositionedPage;
import org.apache.tika.layout.PositionedParagraph;
import org.apache.tika.layout.PositionedWord;
import org.apache.tika.parser.ParseContext;
import org.apache.tika.utils.XMLReaderUtils;

/**
 * Reads hOCR as tesseract 4 and 5 write it. Elements are known by their class tokens alone,
 * a level the file leaves out is supplied, and a {@code title} property this does not know is
 * ignored.
 */
final class HOCRReader {

    interface PageSink {
        void page(PositionedPage page) throws SAXException;
    }

    private HOCRReader() {
    }

    /**
     * @return the content of the {@code ocr-system} meta element, or null
     */
    static String read(Reader hocr, PageSink sink)
            throws IOException, SAXException, TikaException {
        Handler handler = new Handler(sink);
        // its own context: the DTD the hOCR names is tesseract's reference, not the document's
        XMLReaderUtils.parseSAX(new XmlCharFilter(hocr), handler, new ParseContext());
        return handler.ocrSystem;
    }

    private enum Kind {
        PAGE, BLOCK, PARAGRAPH, LINE, WORD, CHAR, ALTERNATIVE, OTHER
    }

    private static final class Handler extends DefaultHandler {
        private final PageSink sink;
        private final Deque<Kind> open = new ArrayDeque<>();
        private String ocrSystem;

        private List<PositionedBlock> blocks;
        private float pageWidth;
        private float pageHeight;

        private List<PositionedParagraph> paragraphs;
        private BoundingBox blockBox;

        private List<PositionedLine> lines;
        private BoundingBox paragraphBox;
        private String lang;
        private boolean rightToLeft;

        private List<PositionedWord> words;
        private BoundingBox lineBox;
        private Role role;
        private float lineSize;

        private StringBuilder text;
        private BoundingBox wordBox;
        private float confidence;
        private float wordSize;
        private boolean hasChars;
        private int inChar;
        private int inAlternative;

        Handler(PageSink sink) {
            this.sink = sink;
        }

        @Override
        public void startElement(String uri, String local, String name, Attributes atts)
                throws SAXException {
            String element = local == null || local.isEmpty() ? name : local;
            if ("meta".equals(element) && "ocr-system".equals(atts.getValue("name"))) {
                ocrSystem = atts.getValue("content");
            }
            Kind kind = kind(atts.getValue("class"));
            String title = atts.getValue("title");
            if (kind == Kind.CHAR && (title == null || !title.contains("x_bboxes"))) {
                // lstm_choice_mode: the candidates for a character, after the word's own text
                kind = Kind.ALTERNATIVE;
            } else if (text != null && kind != Kind.CHAR) {
                kind = Kind.OTHER;
            }
            open.push(kind);
            switch (kind) {
                case PAGE:
                    endPage();
                    blocks = new ArrayList<>();
                    BoundingBox page = bbox(title);
                    pageWidth = page == null ? Float.NaN : page.width();
                    pageHeight = page == null ? Float.NaN : page.height();
                    break;
                case BLOCK:
                    endBlock();
                    startPage();
                    paragraphs = new ArrayList<>();
                    blockBox = bbox(title);
                    break;
                case PARAGRAPH:
                    endParagraph();
                    startBlock();
                    lines = new ArrayList<>();
                    paragraphBox = bbox(title);
                    lang = atts.getValue("lang");
                    rightToLeft = "rtl".equalsIgnoreCase(atts.getValue("dir"));
                    break;
                case LINE:
                    endLine();
                    startParagraph();
                    words = new ArrayList<>();
                    lineBox = bbox(title);
                    role = role(atts.getValue("class"));
                    lineSize = number(title, "x_size");
                    break;
                case WORD:
                    startLine();
                    text = new StringBuilder();
                    wordBox = bbox(title);
                    float wconf = number(title, "x_wconf");
                    confidence = Float.isNaN(wconf) ? Float.NaN : Math.max(0, Math.min(1, wconf / 100));
                    wordSize = number(title, "x_fsize");
                    hasChars = false;
                    inChar = 0;
                    break;
                case CHAR:
                    if (text != null) {
                        hasChars = true;
                        inChar++;
                    }
                    break;
                case ALTERNATIVE:
                    inAlternative++;
                    break;
                default:
                    break;
            }
        }

        @Override
        public void endElement(String uri, String local, String name) throws SAXException {
            Kind kind = open.isEmpty() ? Kind.OTHER : open.pop();
            switch (kind) {
                case PAGE:
                    endPage();
                    break;
                case BLOCK:
                    endBlock();
                    break;
                case PARAGRAPH:
                    endParagraph();
                    break;
                case LINE:
                    endLine();
                    break;
                case WORD:
                    endWord();
                    break;
                case CHAR:
                    if (text != null) {
                        inChar--;
                    }
                    break;
                case ALTERNATIVE:
                    inAlternative--;
                    break;
                default:
                    break;
            }
        }

        @Override
        public void characters(char[] ch, int start, int length) {
            if (text == null || inAlternative > 0) {
                return;
            }
            // with character boxes, the text between them is indentation
            if (hasChars && inChar == 0) {
                return;
            }
            text.append(ch, start, length);
        }

        @Override
        public void endDocument() throws SAXException {
            endPage();
        }

        private void startPage() {
            if (blocks == null) {
                blocks = new ArrayList<>();
                pageWidth = Float.NaN;
                pageHeight = Float.NaN;
            }
        }

        private void startBlock() {
            startPage();
            if (paragraphs == null) {
                paragraphs = new ArrayList<>();
                blockBox = null;
            }
        }

        private void startParagraph() {
            startBlock();
            if (lines == null) {
                lines = new ArrayList<>();
                paragraphBox = null;
                lang = null;
                rightToLeft = false;
            }
        }

        private void startLine() {
            startParagraph();
            if (words == null) {
                words = new ArrayList<>();
                lineBox = null;
                role = Role.BODY;
                lineSize = Float.NaN;
            }
        }

        private void endWord() {
            if (text == null) {
                return;
            }
            String word = hasChars ? text.toString().replaceAll("\\s+", "") : text.toString().strip();
            text = null;
            if (!word.isEmpty()) {
                words.add(new PositionedWord(word, wordBox, confidence, wordSize));
            }
        }

        private void endLine() {
            endWord();
            if (words == null) {
                return;
            }
            if (!words.isEmpty()) {
                lines.add(new PositionedLine(words, lineBox, role, lineSize));
            }
            words = null;
        }

        private void endParagraph() {
            endLine();
            if (lines == null) {
                return;
            }
            if (!lines.isEmpty()) {
                paragraphs.add(new PositionedParagraph(lines, paragraphBox, lang, rightToLeft));
            }
            lines = null;
        }

        private void endBlock() {
            endParagraph();
            if (paragraphs == null) {
                return;
            }
            if (!paragraphs.isEmpty()) {
                blocks.add(new PositionedBlock(paragraphs, blockBox));
            }
            paragraphs = null;
        }

        // a page with no text is still a page
        private void endPage() throws SAXException {
            endBlock();
            if (blocks == null) {
                return;
            }
            List<PositionedBlock> done = blocks;
            blocks = null;
            sink.page(new PositionedPage(done, pageWidth, pageHeight));
        }

        private static Kind kind(String classes) {
            if (classes == null) {
                return Kind.OTHER;
            }
            for (String token : classes.trim().split("\\s+")) {
                switch (token) {
                    case "ocr_page":
                        return Kind.PAGE;
                    case "ocr_carea":
                        return Kind.BLOCK;
                    case "ocr_par":
                        return Kind.PARAGRAPH;
                    case "ocr_line":
                    case "ocrx_line":
                    case "ocr_header":
                    case "ocr_caption":
                    case "ocr_textfloat":
                        return Kind.LINE;
                    case "ocrx_word":
                        return Kind.WORD;
                    case "ocrx_cinfo":
                        return Kind.CHAR;
                    default:
                        break;
                }
            }
            return Kind.OTHER;
        }

        private static Role role(String classes) {
            for (String token : classes.trim().split("\\s+")) {
                switch (token) {
                    case "ocr_header":
                        return Role.HEADING;
                    case "ocr_caption":
                        return Role.CAPTION;
                    case "ocr_textfloat":
                        return Role.PULLOUT;
                    default:
                        break;
                }
            }
            return Role.BODY;
        }

        private static BoundingBox bbox(String title) {
            String[] values = property(title, "bbox");
            if (values == null || values.length < 4) {
                return null;
            }
            try {
                return new BoundingBox(Float.parseFloat(values[0]), Float.parseFloat(values[1]),
                        Float.parseFloat(values[2]), Float.parseFloat(values[3]));
            } catch (NumberFormatException e) {
                return null;
            }
        }

        private static float number(String title, String key) {
            String[] values = property(title, key);
            if (values == null || values.length == 0) {
                return Float.NaN;
            }
            try {
                return Float.parseFloat(values[0]);
            } catch (NumberFormatException e) {
                return Float.NaN;
            }
        }

        // title is "key value...; key value..."
        private static String[] property(String title, String key) {
            if (title == null) {
                return null;
            }
            for (String property : title.split(";")) {
                String[] tokens = property.trim().split("\\s+");
                if (tokens.length > 1 && tokens[0].equals(key)) {
                    String[] values = new String[tokens.length - 1];
                    System.arraycopy(tokens, 1, values, 0, values.length);
                    return values;
                }
            }
            return null;
        }
    }

    /** Tesseract writes recognized control characters as they are; XML admits few of them. */
    private static final class XmlCharFilter extends FilterReader {
        XmlCharFilter(Reader in) {
            super(in);
        }

        @Override
        public int read() throws IOException {
            int c = super.read();
            return c < 0 ? c : clean((char) c);
        }

        @Override
        public int read(char[] buffer, int off, int len) throws IOException {
            int n = super.read(buffer, off, len);
            for (int i = off; i < off + n; i++) {
                buffer[i] = clean(buffer[i]);
            }
            return n;
        }

        private static char clean(char c) {
            if (c < 0x20 && c != '\t' && c != '\n' && c != '\r' || c == 0xFFFE || c == 0xFFFF) {
                return '�';
            }
            return c;
        }
    }
}
