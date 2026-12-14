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
package org.apache.tika.layout;

import static org.apache.tika.sax.XHTMLContentHandler.XHTML;

import java.util.List;
import java.util.Locale;

import org.xml.sax.ContentHandler;
import org.xml.sax.SAXException;
import org.xml.sax.helpers.AttributesImpl;

import org.apache.tika.layout.PositionedLine.Role;

/**
 * Writes pages as XHTML, one page per call. Words are separated by a space and lines by a
 * newline. Without word detail, a paragraph is a {@code p}, or an {@code h1} for the lines the
 * source called a heading. With it, every level is an element that carries its box, in the
 * class names and {@code title} properties of hOCR.
 */
public final class PositionedTextEmitter {

    private final ContentHandler xhtml;
    private final boolean markPages;
    private final String pageSeparator;
    private final boolean wordDetail;
    private int pages;
    private int elements;

    /**
     * @param markPages     whether each page gets a {@code div class="page"}
     * @param pageSeparator written between pages; null or empty for none
     */
    public PositionedTextEmitter(ContentHandler xhtml, boolean markPages, String pageSeparator,
                                 boolean wordDetail) {
        this.xhtml = xhtml;
        this.markPages = markPages;
        this.pageSeparator = pageSeparator == null ? "" : pageSeparator;
        this.wordDetail = wordDetail;
    }

    public void page(PositionedPage page) throws SAXException {
        if (pages++ > 0 && !pageSeparator.isEmpty()) {
            characters(pageSeparator);
        }
        if (markPages) {
            start("div", "page", null);
        }
        elements = 0;
        if (wordDetail) {
            BoundingBox box = Float.isNaN(page.width()) || Float.isNaN(page.height()) ? null :
                    new BoundingBox(0, 0, page.width(), page.height());
            start("div", "ocr_page", title(box, null));
        }
        for (PositionedBlock block : page.blocks()) {
            if (wordDetail) {
                start("div", "ocr_carea", title(block.bbox(), null));
            }
            for (PositionedParagraph paragraph : block.paragraphs()) {
                if (wordDetail) {
                    detailed(paragraph);
                } else {
                    plain(paragraph);
                }
            }
            if (wordDetail) {
                end("div");
            }
        }
        if (wordDetail) {
            end("div");
        }
        if (markPages) {
            end("div");
        }
    }

    // a run of lines with one role is one element
    private void plain(PositionedParagraph paragraph) throws SAXException {
        List<PositionedLine> lines = paragraph.lines();
        int i = 0;
        while (i < lines.size()) {
            Role role = lines.get(i).role();
            String element = role == Role.HEADING ? "h1" : "p";
            String clazz = role == Role.CAPTION ? "caption" : role == Role.PULLOUT ? "pullout" : null;
            // as plain text, a blank line between blocks sets them apart from their own lines
            if (elements++ > 0) {
                characters("\n");
            }
            start(element, clazz, null);
            boolean first = true;
            for (; i < lines.size() && lines.get(i).role() == role; i++) {
                if (!first) {
                    characters("\n");
                }
                first = false;
                words(lines.get(i));
            }
            end(element);
        }
    }

    private void detailed(PositionedParagraph paragraph) throws SAXException {
        AttributesImpl attrs = attributes("ocr_par", title(paragraph.bbox(), null));
        if (paragraph.lang() != null) {
            attrs.addAttribute("", "lang", "lang", "CDATA", paragraph.lang());
        }
        if (paragraph.rightToLeft()) {
            attrs.addAttribute("", "dir", "dir", "CDATA", "rtl");
        }
        xhtml.startElement(XHTML, "p", "p", attrs);
        boolean first = true;
        for (PositionedLine line : paragraph.lines()) {
            if (!first) {
                characters("\n");
            }
            first = false;
            String size = Float.isNaN(line.fontSize()) ? null : "x_size " + number(line.fontSize());
            start("span", lineClass(line.role()), title(line.bbox(), size));
            words(line);
            end("span");
        }
        end("p");
    }

    private void words(PositionedLine line) throws SAXException {
        boolean first = true;
        for (PositionedWord word : line.words()) {
            if (!first) {
                characters(" ");
            }
            first = false;
            if (wordDetail) {
                String confidence = Float.isNaN(word.confidence()) ? null :
                        "x_wconf " + Math.round(word.confidence() * 100);
                start("span", "ocrx_word", title(word.bbox(), confidence));
            }
            characters(word.text());
            if (wordDetail) {
                end("span");
            }
        }
    }

    private static String lineClass(Role role) {
        switch (role) {
            case HEADING:
                return "ocr_header";
            case CAPTION:
                return "ocr_caption";
            case PULLOUT:
                return "ocr_textfloat";
            default:
                return "ocr_line";
        }
    }

    private static String title(BoundingBox box, String property) {
        String bbox = box == null ? null :
                "bbox " + number(box.x0()) + " " + number(box.y0()) + " " + number(box.x1()) +
                        " " + number(box.y1());
        if (bbox == null) {
            return property;
        }
        return property == null ? bbox : bbox + "; " + property;
    }

    private static String number(float f) {
        if (f == Math.rint(f)) {
            return Long.toString((long) f);
        }
        return String.format(Locale.ROOT, "%.2f", f);
    }

    private static AttributesImpl attributes(String clazz, String title) {
        AttributesImpl attrs = new AttributesImpl();
        if (clazz != null) {
            attrs.addAttribute("", "class", "class", "CDATA", clazz);
        }
        if (title != null) {
            attrs.addAttribute("", "title", "title", "CDATA", title);
        }
        return attrs;
    }

    private void start(String element, String clazz, String title) throws SAXException {
        xhtml.startElement(XHTML, element, element, attributes(clazz, title));
    }

    private void end(String element) throws SAXException {
        xhtml.endElement(XHTML, element, element);
    }

    private void characters(String s) throws SAXException {
        xhtml.characters(s.toCharArray(), 0, s.length());
    }
}
