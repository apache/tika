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

import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.LocalTime;
import java.time.format.DateTimeFormatter;
import java.util.Iterator;
import java.util.LinkedList;
import java.util.List;
import java.util.Queue;

import org.apache.poi.ss.usermodel.BuiltinFormats;
import org.apache.poi.ss.usermodel.DataFormatter;
import org.apache.poi.ss.usermodel.DateUtil;
import org.apache.poi.ss.util.CellAddress;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.xml.sax.Attributes;
import org.xml.sax.SAXException;
import org.xml.sax.helpers.DefaultHandler;

import org.apache.tika.parser.microsoft.FormattingUtils.Tag;
import org.apache.tika.parser.microsoft.ScriptedTextCell;

/**
 * Sheet XML handler for XLSX event-based parsing that uses {@link XSSFStylesShim}
 * and {@link XSSFCommentsShim} instead of POI's XMLBeans-dependent
 * {@code StylesTable} and {@code CommentsTable}.
 * <p>
 * Adapted from Apache POI's {@code XSSFSheetXMLHandler} (Apache 2.0 license).
 */
class TikaSheetXMLHandler extends DefaultHandler {

    private static final Logger LOG = LoggerFactory.getLogger(TikaSheetXMLHandler.class);

    enum XssfDataType {
        BOOLEAN,
        ERROR,
        FORMULA,
        INLINE_STRING,
        SST_STRING,
        NUMBER,
    }

    private final XSSFStylesShim stylesShim;
    private final XSSFCommentsShim commentsShim;
    private final XSSFSharedStringsShim sharedStringsShim;
    private final TikaSheetContentsHandler output;
    private final DataFormatter formatter;
    private final boolean formulasNotResults;
    // reads a cell's <is> the way the shared strings read <si>
    private final XSSFSharedStringsShim.RichTextHandler inlineString;
    // an inlineStr cell may put its text in <v> instead of <is>
    private boolean cellHasInlineString;

    private boolean vIsOpen;
    private boolean fIsOpen;
    private boolean isIsOpen;
    private boolean hfIsOpen;

    private XssfDataType nextDataType;
    // t="d": the value is an ISO 8601 date, as Strict workbooks write dates
    private boolean cellIsIsoDate;
    private final boolean date1904;
    private short formatIndex;
    private String formatString;
    // SUP or SUB if the cell style's font is superscript or subscript
    private Tag cellScriptTag;

    private int rowNum;
    private int nextRowNum;
    private String cellRef;

    private static final long NANOS_PER_DAY = 24L * 60 * 60 * 1_000_000_000L;

    private final StringBuilder value = new StringBuilder(64);
    private final StringBuilder formula = new StringBuilder(64);
    private final StringBuilder headerFooter = new StringBuilder(64);

    private Queue<CellAddress> commentCellRefs;

    TikaSheetXMLHandler(XSSFStylesShim stylesShim,
                         XSSFCommentsShim commentsShim,
                         XSSFSharedStringsShim sharedStringsShim,
                         TikaSheetContentsHandler sheetContentsHandler,
                         DataFormatter dataFormatter,
                         boolean formulasNotResults,
                         boolean includePhoneticRuns,
                         boolean date1904) {
        this.date1904 = date1904;
        this.stylesShim = stylesShim;
        this.commentsShim = commentsShim;
        this.sharedStringsShim = sharedStringsShim;
        this.output = sheetContentsHandler;
        this.formatter = dataFormatter;
        this.formulasNotResults = formulasNotResults;
        this.nextDataType = XssfDataType.NUMBER;
        this.inlineString = new XSSFSharedStringsShim.RichTextHandler("is",
                includePhoneticRuns, stylesShim != null && stylesShim.hasScriptFont());
        initComments(commentsShim);
    }

    TikaSheetXMLHandler(XSSFStylesShim stylesShim,
                         XSSFSharedStringsShim sharedStringsShim,
                         TikaSheetContentsHandler sheetContentsHandler,
                         DataFormatter dataFormatter,
                         boolean formulasNotResults,
                         boolean includePhoneticRuns) {
        this(stylesShim, null, sharedStringsShim, sheetContentsHandler, dataFormatter,
                formulasNotResults, includePhoneticRuns, false);
    }

    private void initComments(XSSFCommentsShim commentsShim) {
        if (commentsShim != null) {
            commentCellRefs = new LinkedList<>();
            for (Iterator<CellAddress> iter = commentsShim.getCellAddresses();
                 iter.hasNext(); ) {
                commentCellRefs.add(iter.next());
            }
        }
    }

    private boolean isTextTag(String name) {
        if ("v".equals(name)) {
            return true;
        }
        if ("inlineStr".equals(name)) {
            return true;
        }
        return "t".equals(name) && isIsOpen;
    }

    @Override
    public void startElement(String uri, String localName, String qName,
                             Attributes attributes) throws SAXException {
        if (uri != null && !StrictOOXML.isSpreadsheetML(uri)) {
            return;
        }
        if (isIsOpen || "is".equals(localName)) {
            inlineString.startElement(uri, localName, qName, attributes);
        }

        if (isTextTag(localName)) {
            vIsOpen = true;
            if (!isIsOpen) {
                value.setLength(0);
            }
        } else if ("is".equals(localName)) {
            isIsOpen = true;
            cellHasInlineString = true;
        } else if ("f".equals(localName)) {
            formula.setLength(0);
            if (this.nextDataType == XssfDataType.NUMBER) {
                this.nextDataType = XssfDataType.FORMULA;
            }
            String type = attributes.getValue("t");
            if (type != null && type.equals("shared")) {
                String ref = attributes.getValue("ref");
                if (ref != null) {
                    fIsOpen = true;
                }
                // shared-formula reference without a `ref` attribute is not yet supported
            } else {
                fIsOpen = true;
            }
        } else if ("oddHeader".equals(localName) || "evenHeader".equals(localName) ||
                "firstHeader".equals(localName) || "firstFooter".equals(localName) ||
                "oddFooter".equals(localName) || "evenFooter".equals(localName)) {
            hfIsOpen = true;
            headerFooter.setLength(0);
        } else if ("row".equals(localName)) {
            String rowNumStr = attributes.getValue("r");
            if (rowNumStr != null) {
                rowNum = Integer.parseInt(rowNumStr.trim()) - 1;
            } else {
                rowNum = nextRowNum;
            }
            output.startRow(rowNum);
        } else if ("c".equals(localName)) {
            // Cell element — resolve style to format index/string
            this.formula.setLength(0);
            this.cellHasInlineString = false;
            this.nextDataType = XssfDataType.NUMBER;
            this.formatIndex = -1;
            this.formatString = null;
            cellRef = attributes.getValue("r");
            String cellType = attributes.getValue("t");
            String cellStyleStr = attributes.getValue("s");
            this.cellIsIsoDate = "d".equals(cellType);
            int styleIndex = getStyleIndex(cellStyleStr);
            this.cellScriptTag = styleIndex >= 0 ? stylesShim.getScriptTag(styleIndex) : null;

            if ("b".equals(cellType)) {
                nextDataType = XssfDataType.BOOLEAN;
            } else if ("e".equals(cellType)) {
                nextDataType = XssfDataType.ERROR;
            } else if ("inlineStr".equals(cellType)) {
                nextDataType = XssfDataType.INLINE_STRING;
            } else if ("s".equals(cellType)) {
                nextDataType = XssfDataType.SST_STRING;
            } else if ("str".equals(cellType)) {
                nextDataType = XssfDataType.FORMULA;
            } else {
                // Number — resolve format via our styles shim
                if (styleIndex >= 0) {
                    this.formatIndex = stylesShim.getFormatIndex(styleIndex);
                    this.formatString = stylesShim.getFormatString(styleIndex);
                    if (this.formatString == null) {
                        this.formatString =
                                BuiltinFormats.getBuiltinFormat(this.formatIndex);
                    }
                }
            }
        }
    }

    /**
     * @return the cell's cellXfs index, 0 if it has none, or -1 if there are no styles
     */
    private int getStyleIndex(String cellStyleStr) {
        if (stylesShim == null) {
            return -1;
        }
        if (cellStyleStr != null) {
            try {
                return Integer.parseInt(cellStyleStr.trim());
            } catch (NumberFormatException e) {
                LOG.debug("Bad cell style index '{}'", cellStyleStr);
                return -1;
            }
        }
        return stylesShim.getNumCellStyles() > 0 ? 0 : -1;
    }

    @Override
    public void endElement(String uri, String localName, String qName)
            throws SAXException {
        if (uri != null && !StrictOOXML.isSpreadsheetML(uri)) {
            return;
        }
        if (isIsOpen) {
            inlineString.endElement(uri, localName, qName);
        }

        if (isTextTag(localName)) {
            vIsOpen = false;
            if (!isIsOpen) {
                outputCell();
                value.setLength(0);
            }
        } else if ("f".equals(localName)) {
            fIsOpen = false;
        } else if ("is".equals(localName)) {
            isIsOpen = false;
            outputCell();
            value.setLength(0);
        } else if ("row".equals(localName)) {
            checkForEmptyCellComments(EmptyCellCommentsCheckType.END_OF_ROW);
            output.endRow(rowNum);
            nextRowNum = rowNum + 1;
        } else if ("sheetData".equals(localName)) {
            checkForEmptyCellComments(EmptyCellCommentsCheckType.END_OF_SHEET_DATA);
            output.endSheet();
        } else if ("oddHeader".equals(localName) || "evenHeader".equals(localName) ||
                "firstHeader".equals(localName)) {
            hfIsOpen = false;
            output.headerFooter(headerFooter.toString(), true, localName);
        } else if ("oddFooter".equals(localName) || "evenFooter".equals(localName) ||
                "firstFooter".equals(localName)) {
            hfIsOpen = false;
            output.headerFooter(headerFooter.toString(), false, localName);
        }
    }

    @Override
    public void characters(char[] ch, int start, int length) throws SAXException {
        if (isIsOpen) {
            inlineString.characters(ch, start, length);
        }
        if (vIsOpen) {
            value.append(ch, start, length);
        }
        if (fIsOpen) {
            formula.append(ch, start, length);
        }
        if (hfIsOpen) {
            headerFooter.append(ch, start, length);
        }
    }

    private void outputCell() {
        String thisStr = null;
        ScriptedTextCell scripted = null;

        if (formulasNotResults && formula.length() > 0) {
            thisStr = formula.toString();
        } else {
            switch (nextDataType) {
                case BOOLEAN:
                    char first = value.charAt(0);
                    thisStr = first == '0' ? "FALSE" : "TRUE";
                    break;
                case ERROR:
                    thisStr = "ERROR:" + value;
                    break;
                case FORMULA:
                    if (formulasNotResults) {
                        thisStr = formula.toString();
                    } else {
                        String fv = value.toString();
                        if (cellIsIsoDate) {
                            thisStr = formatIsoDate(fv);
                        } else if (this.formatString != null) {
                            try {
                                double d = Double.parseDouble(fv.trim());
                                thisStr = formatter.formatRawCellContents(
                                        d, this.formatIndex, this.formatString, date1904);
                            } catch (Exception e) {
                                thisStr = XStringDecoder.decode(fv);
                            }
                        } else {
                            thisStr = XStringDecoder.decode(fv);
                        }
                    }
                    break;
                case INLINE_STRING:
                    if (cellHasInlineString) {
                        thisStr = inlineString.getText();
                        scripted = toScriptedText(inlineString.getRuns());
                    } else {
                        thisStr = XStringDecoder.decode(value.toString());
                    }
                    break;
                case SST_STRING:
                    String sstIndex = value.toString().trim();
                    if (!sstIndex.isEmpty() && sharedStringsShim != null) {
                        try {
                            int idx = Integer.parseInt(sstIndex);
                            if (idx >= 0 && idx < sharedStringsShim.getCount()) {
                                thisStr = sharedStringsShim.getItemAt(idx);
                                scripted = toScriptedText(
                                        sharedStringsShim.getScriptedRunsAt(idx));
                            }
                        } catch (NumberFormatException ex) {
                            LOG.error("Failed to parse SST index '{}'", sstIndex, ex);
                        }
                    }
                    break;
                case NUMBER:
                    String n = value.toString();
                    if (cellIsIsoDate) {
                        thisStr = formatIsoDate(n);
                    } else if (this.formatString != null && !n.isEmpty()) {
                        try {
                            thisStr = formatter.formatRawCellContents(
                                    Double.parseDouble(n.trim()),
                                    this.formatIndex, this.formatString, date1904);
                        } catch (Exception e) {
                            thisStr = n;
                        }
                    } else {
                        thisStr = n;
                    }
                    break;
                default:
                    thisStr = "(TODO: Unexpected type: " + nextDataType + ")";
                    break;
            }
        }

        if (scripted == null && cellScriptTag != null) {
            scripted = new ScriptedTextCell().append(thisStr, cellScriptTag);
        }

        checkForEmptyCellComments(EmptyCellCommentsCheckType.CELL);
        XSSFCommentsShim.CommentData comment = commentsShim != null ?
                commentsShim.findCellComment(new CellAddress(cellRef)) : null;
        if (scripted != null && scripted.hasScript()) {
            output.scriptedCell(cellRef, scripted, comment);
        } else {
            output.cell(cellRef, thisStr, comment);
        }
    }

    /**
     * @return the date in the cell's date format; {@code iso} itself if the cell has no
     * date format or {@code iso} is not a date or date-time
     */
    private String formatIsoDate(String iso) {
        if (formatString == null || !DateUtil.isADateFormat(formatIndex, formatString)) {
            return iso;
        }
        try {
            double excelDate = excelDate(iso.trim());
            return excelDate < 0 ? iso : formatter.formatRawCellContents(excelDate,
                    formatIndex, formatString, date1904);
        } catch (RuntimeException e) {
            return iso;
        }
    }

    // a date, a time or both; a UTC offset is dropped, as the cell shows the time as written
    private double excelDate(String iso) {
        if (iso.indexOf('T') >= 0) {
            return DateUtil.getExcelDate(
                    LocalDateTime.from(DateTimeFormatter.ISO_DATE_TIME.parse(iso)), date1904);
        } else if (iso.indexOf(':') >= 0) {
            return LocalTime.from(DateTimeFormatter.ISO_TIME.parse(iso)).toNanoOfDay()
                    / (double) NANOS_PER_DAY;
        }
        return DateUtil.getExcelDate(
                LocalDate.from(DateTimeFormatter.ISO_DATE.parse(iso)).atStartOfDay(), date1904);
    }

    /**
     * @return the shared string's runs as cell text, a run with no {@code <rPr>} in
     * the cell's font; {@code null} if {@code runs} is {@code null}
     */
    private ScriptedTextCell toScriptedText(List<XSSFSharedStringsShim.Run> runs) {
        if (runs == null) {
            return null;
        }
        ScriptedTextCell text = new ScriptedTextCell();
        for (XSSFSharedStringsShim.Run run : runs) {
            text.append(run.text(), run.hasRPr() ? run.tag() : cellScriptTag);
        }
        return text;
    }

    private void checkForEmptyCellComments(EmptyCellCommentsCheckType type) {
        if (commentCellRefs != null && !commentCellRefs.isEmpty()) {
            if (type == EmptyCellCommentsCheckType.END_OF_SHEET_DATA) {
                while (!commentCellRefs.isEmpty()) {
                    outputEmptyCellComment(commentCellRefs.remove());
                }
                return;
            }

            if (this.cellRef == null) {
                if (type == EmptyCellCommentsCheckType.END_OF_ROW) {
                    while (!commentCellRefs.isEmpty()) {
                        if (commentCellRefs.peek().getRow() == rowNum) {
                            outputEmptyCellComment(commentCellRefs.remove());
                        } else {
                            return;
                        }
                    }
                    return;
                } else {
                    throw new IllegalStateException(
                            "Cell ref should be null only if there are only empty " +
                                    "cells in the row; rowNum: " + rowNum);
                }
            }

            CellAddress nextCommentCellRef;
            do {
                CellAddress cellAddr = new CellAddress(this.cellRef);
                CellAddress peekCellRef = commentCellRefs.peek();
                if (type == EmptyCellCommentsCheckType.CELL &&
                        cellAddr.equals(peekCellRef)) {
                    commentCellRefs.remove();
                    return;
                } else {
                    int comparison = peekCellRef.compareTo(cellAddr);
                    if (comparison > 0 &&
                            type == EmptyCellCommentsCheckType.END_OF_ROW &&
                            peekCellRef.getRow() <= rowNum) {
                        nextCommentCellRef = commentCellRefs.remove();
                        outputEmptyCellComment(nextCommentCellRef);
                    } else if (comparison < 0 &&
                            type == EmptyCellCommentsCheckType.CELL &&
                            peekCellRef.getRow() <= rowNum) {
                        nextCommentCellRef = commentCellRefs.remove();
                        outputEmptyCellComment(nextCommentCellRef);
                    } else {
                        nextCommentCellRef = null;
                    }
                }
            } while (nextCommentCellRef != null && !commentCellRefs.isEmpty());
        }
    }

    private void outputEmptyCellComment(CellAddress cellRef) {
        XSSFCommentsShim.CommentData comment = commentsShim.findCellComment(cellRef);
        output.cell(cellRef.formatAsString(), null, comment);
    }

    private enum EmptyCellCommentsCheckType {
        CELL,
        END_OF_ROW,
        END_OF_SHEET_DATA
    }
}
