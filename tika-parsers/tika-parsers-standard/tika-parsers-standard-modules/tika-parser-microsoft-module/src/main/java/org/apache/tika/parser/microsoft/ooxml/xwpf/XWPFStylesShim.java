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
package org.apache.tika.parser.microsoft.ooxml.xwpf;

import java.io.IOException;
import java.io.InputStream;
import java.util.HashMap;
import java.util.Map;
import java.util.function.Function;

import org.apache.poi.openxml4j.opc.PackagePart;
import org.xml.sax.Attributes;
import org.xml.sax.SAXException;
import org.xml.sax.helpers.DefaultHandler;

import org.apache.tika.exception.TikaException;
import org.apache.tika.parser.ParseContext;
import org.apache.tika.parser.microsoft.ooxml.OOXMLWordAndPowerPointTextHandler;
import org.apache.tika.utils.XMLReaderUtils;

/**
 * Scrapes from styles.xml each style's name, its basedOn parent and whether
 * its own run properties set bold or italics.
 */
public class XWPFStylesShim {

    /**
     * Empty singleton to be used when there is no style info
     */
    public static final XWPFStylesShim EMPTY_STYLES = new EmptyXWPFStyles();

    // bounds basedOn chains, including cyclic ones
    private static final int MAX_BASED_ON_DEPTH = 32;
    // Word itself caps style names at 253 characters
    private static final int MAX_STYLE_NAME_LENGTH = 255;

    private final Map<String, StyleInfo> styles = new HashMap<>();
    private String defaultParagraphStyleId;
    private String defaultTableStyleId;

    private XWPFStylesShim() {

    }

    public XWPFStylesShim(PackagePart part, ParseContext parseContext)
            throws IOException, TikaException, SAXException {

        try (InputStream is = part.getInputStream()) {
            onDocumentLoad(parseContext, is);
        }
    }

    private void onDocumentLoad(ParseContext parseContext, InputStream stream)
            throws TikaException, IOException, SAXException {
        XMLReaderUtils
                .parseSAX(stream, new StylesStripper(), parseContext);
    }

    /**
     * @param styleId
     * @return style's name or null if styleId is null or can't be found
     */
    public String getStyleName(String styleId) {
        if (styleId == null) {
            return null;
        }
        StyleInfo info = styles.get(styleId);
        return info == null ? null : info.name;
    }

    /**
     * @return whether the style, or the nearest style it is based on that says
     * either way, sets bold; false if none does
     */
    public boolean isBold(String styleId) {
        return Boolean.TRUE.equals(getBold(styleId));
    }

    /**
     * @return what the style, or the nearest style it is based on that says either way,
     * says about bold; null if none does
     */
    public Boolean getBold(String styleId) {
        return nearest(styleId, info -> info.bold);
    }

    /**
     * @return whether the style, or the nearest style it is based on that says
     * either way, sets italics; false if none does
     */
    public boolean isItalics(String styleId) {
        return Boolean.TRUE.equals(getItalics(styleId));
    }

    /**
     * @return what the style, or the nearest style it is based on that says either way,
     * says about italics; null if none does
     */
    public Boolean getItalics(String styleId) {
        return nearest(styleId, info -> info.italics);
    }

    /**
     * @param tableStyleId the table's style, or null for the default table style
     * @param firstRow     whether the cell is in the first row and the table's look
     *                     turns the first-row formatting on
     * @param firstCol     the same for the first column
     * @return what the table style says about bold for a cell; null if nothing
     */
    public Boolean getTableBold(String tableStyleId, boolean firstRow, boolean firstCol) {
        String id = tableStyleId == null ? defaultTableStyleId : tableStyleId;
        Boolean b = firstRow ? nearest(id, info -> info.firstRowBold) : null;
        if (b == null && firstCol) {
            b = nearest(id, info -> info.firstColBold);
        }
        return b != null ? b : nearest(id, info -> info.bold);
    }

    /**
     * As {@link #getTableBold(String, boolean, boolean)}, for italics
     */
    public Boolean getTableItalics(String tableStyleId, boolean firstRow, boolean firstCol) {
        String id = tableStyleId == null ? defaultTableStyleId : tableStyleId;
        Boolean b = firstRow ? nearest(id, info -> info.firstRowItalics) : null;
        if (b == null && firstCol) {
            b = nearest(id, info -> info.firstColItalics);
        }
        return b != null ? b : nearest(id, info -> info.italics);
    }

    // the value from the style or from the nearest style it is based on that has one
    private Boolean nearest(String styleId, Function<StyleInfo, Boolean> property) {
        StyleInfo info = styleId == null ? null : styles.get(styleId);
        for (int i = 0; info != null && i < MAX_BASED_ON_DEPTH; i++) {
            Boolean value = property.apply(info);
            if (value != null) {
                return value;
            }
            info = info.basedOn == null ? null : styles.get(info.basedOn);
        }
        return null;
    }

    /**
     * @return the w:vertAlign value of the style or the nearest style it is based on
     * that sets one; null if none does
     */
    public String getVerticalAlign(String styleId) {
        StyleInfo info = styles.get(styleId);
        for (int i = 0; info != null && i < MAX_BASED_ON_DEPTH; i++) {
            if (info.vertAlign != null) {
                return info.vertAlign;
            }
            info = info.basedOn == null ? null : styles.get(info.basedOn);
        }
        return null;
    }

    /**
     * @return the id of the style this one is based on, or null
     */
    public String getBasedOn(String styleId) {
        StyleInfo info = styles.get(styleId);
        return info == null ? null : info.basedOn;
    }

    /**
     * @return the id of the default paragraph style, or null
     */
    public String getDefaultParagraphStyleId() {
        return defaultParagraphStyleId;
    }

    /**
     * @return the w:numId of the style or of the nearest style it is based on that sets
     * one; -1 if none does
     */
    public int getNumId(String styleId) {
        StyleInfo info = styles.get(styleId);
        for (int i = 0; info != null && i < MAX_BASED_ON_DEPTH; i++) {
            if (info.numId >= 0) {
                return info.numId;
            }
            info = info.basedOn == null ? null : styles.get(info.basedOn);
        }
        return -1;
    }

    /**
     * @return the w:ilvl of the style or of the nearest style it is based on that sets
     * one; -1 if none does
     */
    public int getIlvl(String styleId) {
        StyleInfo info = styles.get(styleId);
        for (int i = 0; info != null && i < MAX_BASED_ON_DEPTH; i++) {
            if (info.ilvl >= 0) {
                return info.ilvl;
            }
            info = info.basedOn == null ? null : styles.get(info.basedOn);
        }
        return -1;
    }

    private static class StyleInfo {
        String name;
        String basedOn;
        int numId = -1;
        int ilvl = -1;
        Boolean bold;
        Boolean italics;
        // a table style's w:tblStylePr blocks for the first row and the first column
        Boolean firstRowBold;
        Boolean firstRowItalics;
        Boolean firstColBold;
        Boolean firstColItalics;
        String vertAlign;
    }

    private static class EmptyXWPFStyles extends XWPFStylesShim {

        @Override
        public String getStyleName(String styleId) {
            return null;
        }

        @Override
        public Boolean getBold(String styleId) {
            return null;
        }

        @Override
        public Boolean getItalics(String styleId) {
            return null;
        }

        @Override
        public int getNumId(String styleId) {
            return -1;
        }

        @Override
        public int getIlvl(String styleId) {
            return -1;
        }

        @Override
        public String getVerticalAlign(String styleId) {
            return null;
        }
    }

    private class StylesStripper extends DefaultHandler {

        StyleInfo current = null;
        // depth below the current <w:style>; its own rPr is at 1, toggles at 2
        int depth = 0;
        boolean inStyleRPr = false;
        boolean inStylePPr = false;
        boolean inStyleNumPr = false;
        // "firstRow" or "firstCol" inside that w:tblStylePr, else null
        String region = null;
        boolean inRegionRPr = false;

        @Override
        public void startElement(String uri, String localName, String qName, Attributes atts)
                throws SAXException {
            if (current != null) {
                depth++;
            }
            if (uri != null && !OOXMLWordAndPowerPointTextHandler.W_NS.equals(uri)) {
                return;
            }
            if ("style".equals(localName)) {
                String styleId =
                        atts.getValue(OOXMLWordAndPowerPointTextHandler.W_NS, "styleId");
                if (styleId != null) {
                    current = new StyleInfo();
                    styles.put(styleId, current);
                    depth = 0;
                    if (defaultParagraphStyleId == null
                            && "paragraph".equals(atts.getValue(
                                    OOXMLWordAndPowerPointTextHandler.W_NS, "type"))
                            && isOn(atts.getValue(
                                    OOXMLWordAndPowerPointTextHandler.W_NS, "default"))) {
                        defaultParagraphStyleId = styleId;
                    }
                    if (defaultTableStyleId == null
                            && "table".equals(atts.getValue(
                                    OOXMLWordAndPowerPointTextHandler.W_NS, "type"))
                            && isOn(atts.getValue(
                                    OOXMLWordAndPowerPointTextHandler.W_NS, "default"))) {
                        defaultTableStyleId = styleId;
                    }
                }
            } else if (current == null) {
                return;
            } else if (depth == 1 && "name".equals(localName)) {
                String name = getVal(atts);
                current.name = name != null && name.length() > MAX_STYLE_NAME_LENGTH
                        ? name.substring(0, MAX_STYLE_NAME_LENGTH) : name;
            } else if (depth == 1 && "basedOn".equals(localName)) {
                current.basedOn = getVal(atts);
            } else if (depth == 1 && "rPr".equals(localName)) {
                inStyleRPr = true;
            } else if (depth == 1 && "pPr".equals(localName)) {
                inStylePPr = true;
            } else if (depth == 1 && "tblStylePr".equals(localName)) {
                String type = atts.getValue(OOXMLWordAndPowerPointTextHandler.W_NS, "type");
                region = "firstRow".equals(type) || "firstCol".equals(type) ? type : null;
            } else if (depth == 2 && region != null && "rPr".equals(localName)) {
                inRegionRPr = true;
            } else if (depth == 3 && inRegionRPr && "b".equals(localName)) {
                if ("firstRow".equals(region)) {
                    current.firstRowBold = getOnOff(atts);
                } else {
                    current.firstColBold = getOnOff(atts);
                }
            } else if (depth == 3 && inRegionRPr && "i".equals(localName)) {
                if ("firstRow".equals(region)) {
                    current.firstRowItalics = getOnOff(atts);
                } else {
                    current.firstColItalics = getOnOff(atts);
                }
            } else if (depth == 2 && inStylePPr && "numPr".equals(localName)) {
                inStyleNumPr = true;
            } else if (depth == 3 && inStyleNumPr && "numId".equals(localName)) {
                current.numId = getInt(atts);
            } else if (depth == 3 && inStyleNumPr && "ilvl".equals(localName)) {
                current.ilvl = getInt(atts);
            } else if (depth == 2 && inStyleRPr && "b".equals(localName)) {
                current.bold = getOnOff(atts);
            } else if (depth == 2 && inStyleRPr && "i".equals(localName)) {
                current.italics = getOnOff(atts);
            } else if (depth == 2 && inStyleRPr && "vertAlign".equals(localName)) {
                current.vertAlign = getVal(atts);
            }
        }

        @Override
        public void endElement(String uri, String localName, String qName) throws SAXException {
            if (current == null) {
                return;
            }
            if (depth == 0) {
                current = null;
                return;
            }
            if (depth == 1) {
                inStyleRPr = false;
                inStylePPr = false;
                region = null;
            }
            if (depth == 2) {
                inStyleNumPr = false;
                inRegionRPr = false;
            }
            depth--;
        }

        private String getVal(Attributes atts) {
            return atts.getValue(OOXMLWordAndPowerPointTextHandler.W_NS, "val");
        }

        private int getInt(Attributes atts) {
            String v = getVal(atts);
            try {
                return v == null ? -1 : Integer.parseInt(v.trim());
            } catch (NumberFormatException e) {
                return -1;
            }
        }

        private boolean getOnOff(Attributes atts) {
            String v = getVal(atts);
            return v == null || !("0".equals(v) || "false".equals(v) || "off".equals(v));
        }

        private boolean isOn(String v) {
            return "1".equals(v) || "true".equals(v) || "on".equals(v);
        }
    }

}
