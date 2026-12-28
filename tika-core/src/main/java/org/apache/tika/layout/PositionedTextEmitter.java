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

import org.xml.sax.ContentHandler;
import org.xml.sax.SAXException;
import org.xml.sax.helpers.AttributesImpl;

import org.apache.tika.layout.PositionedLine.Role;

/**
 * Writes pages as XHTML, one page per call. Words are separated by a space and lines by a
 * newline. A paragraph is a {@code p}, with the class {@code heading}, {@code caption} or
 * {@code pullout} for the lines the source called one.
 */
public final class PositionedTextEmitter {

    private final ContentHandler xhtml;
    private final boolean markPages;
    private final String pageSeparator;
    private int pages;
    private int elements;

    /**
     * @param markPages     whether each page gets a {@code div class="page"}
     * @param pageSeparator written between pages; null or empty for none
     */
    public PositionedTextEmitter(ContentHandler xhtml, boolean markPages, String pageSeparator) {
        this.xhtml = xhtml;
        this.markPages = markPages;
        this.pageSeparator = pageSeparator == null ? "" : pageSeparator;
    }

    public void page(PositionedPage page) throws SAXException {
        if (pages++ > 0 && !pageSeparator.isEmpty()) {
            characters(pageSeparator);
        }
        if (markPages) {
            start("div", "page");
        }
        elements = 0;
        for (PositionedBlock block : page.blocks()) {
            for (PositionedParagraph paragraph : block.paragraphs()) {
                plain(paragraph);
            }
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
            String clazz = clazz(role);
            // as plain text, a blank line between blocks sets them apart from their own lines
            if (elements++ > 0) {
                characters("\n");
            }
            start("p", clazz);
            boolean first = true;
            for (; i < lines.size() && lines.get(i).role() == role; i++) {
                if (!first) {
                    characters("\n");
                }
                first = false;
                words(lines.get(i));
            }
            end("p");
        }
    }

    // the source's label is a class, not an element: it is too often wrong to be an h1
    private static String clazz(Role role) {
        return switch (role) {
            case HEADING -> "heading";
            case CAPTION -> "caption";
            case PULLOUT -> "pullout";
            default -> null;
        };
    }

    private void words(PositionedLine line) throws SAXException {
        boolean first = true;
        for (PositionedWord word : line.words()) {
            if (!first) {
                characters(" ");
            }
            first = false;
            characters(word.text());
        }
    }

    private void start(String element, String clazz) throws SAXException {
        AttributesImpl attrs = new AttributesImpl();
        if (clazz != null) {
            attrs.addAttribute("", "class", "class", "CDATA", clazz);
        }
        xhtml.startElement(XHTML, element, element, attrs);
    }

    private void end(String element) throws SAXException {
        xhtml.endElement(XHTML, element, element);
    }

    private void characters(String s) throws SAXException {
        xhtml.characters(s.toCharArray(), 0, s.length());
    }
}
