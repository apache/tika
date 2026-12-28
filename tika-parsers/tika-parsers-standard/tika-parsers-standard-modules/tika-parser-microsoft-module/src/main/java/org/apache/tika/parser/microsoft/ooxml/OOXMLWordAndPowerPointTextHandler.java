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


import java.util.ArrayDeque;
import java.util.Date;
import java.util.Deque;
import java.util.Map;

import org.apache.poi.util.StringUtil;
import org.xml.sax.Attributes;
import org.xml.sax.SAXException;
import org.xml.sax.helpers.DefaultHandler;

import org.apache.tika.utils.TikaDates;

/**
 * This class is intended to handle anything that might contain IBodyElements:
 * main document, headers, footers, notes, slides, etc.
 * <p>
 * <p/>
 * <p>
 * This class does not generally check for namespaces, and it can be applied
 * to PPTX and DOCX for text extraction.
 * <p>
 * <p/>
 * This can be used to scrape content from charts.  It currently ignores
 * formula (&lt;c:f/&gt;) elements
 * <p>
 * <p/>
 * This does not work with .xlsx or .vsdx.
 * <p>
 * TODO: move this into POI?
 */

public class OOXMLWordAndPowerPointTextHandler extends DefaultHandler {


    public final static String W_NS =
            "http://schemas.openxmlformats.org/wordprocessingml/2006/main";
    private final static String R = "r";
    private final static String FLD = "fld";
    private final static String RPR = "rPr";
    private final static String P = "p";
    private final static String P_STYLE = "pStyle";
    private final static String R_STYLE = "rStyle";
    private final static String PPR = "pPr";
    private final static String PPR_CHANGE = "pPrChange";
    private final static String T = "t";
    private final static String TAB = "tab";
    // w:sym, a symbol by its code in the font
    private final static String SYM = "sym";
    // w16se:symEx, a symbol by its Unicode code point; the font is only a rendering hint
    private final static String SYM_EX = "symEx";
    private final static String SYM_EX_NS =
            "http://schemas.microsoft.com/office/word/2015/wordml/symex";
    private final static String B = "b";
    private final static String ILVL = "ilvl";
    private final static String NUM_ID = "numId";
    private final static String TC = "tc";
    private final static String TR = "tr";
    private final static String I = "i";
    private final static String U = "u";
    private final static String STRIKE = "strike";
    private final static String VERT_ALIGN = "vertAlign";
    private final static String NUM_PR = "numPr";
    private final static String BR = "br";
    private final static String NO_BREAK_HYPHEN = "noBreakHyphen";
    private final static String SOFT_HYPHEN = "softHyphen";
    private final static String HYPERLINK = "hyperlink";
    private final static String HLINK_CLICK = "hlinkClick"; //pptx hlink
    private final static String TBL = "tbl";
    private final static String TBL_PR = "tblPr";
    private final static String TBL_PR_CHANGE = "tblPrChange";
    private final static String TBL_STYLE = "tblStyle";
    private final static String TBL_LOOK = "tblLook";
    private final static String PIC = "pic";
    private final static String PICT = "pict";
    private final static String IMAGEDATA = "imagedata";
    private final static String BLIP = "blip";
    private final static String CHOICE = "Choice";
    private final static String FALLBACK = "Fallback";
    private final static String OLE_OBJECT = "OLEObject";
    private final static String CR = "cr";
    private final static String V = "v";
    private final static String RUBY = "ruby"; //phonetic section
    private final static String RT = "rt"; //phonetic run
    private static final String VAL = "val";
    private static final String SLIDE = "sld";
    private static final String SHOW = "show";
    private static final String TIMING = "timing"; // p:timing — slide animations
    private final static String MC_NS =
            "http://schemas.openxmlformats.org/markup-compatibility/2006";
    private final static String O_NS = "urn:schemas-microsoft-com:office:office";
    private final static String PIC_NS = "http://schemas.openxmlformats.org/drawingml/2006/picture";
    private final static String DRAWING_MAIN_NS =
            "http://schemas.openxmlformats.org/drawingml/2006/main";
    private final static String V_NS = "urn:schemas-microsoft-com:vml";
    private final static String C_NS = "http://schemas.openxmlformats.org/drawingml/2006/chart";
    private final static String M_NS =
            "http://schemas.openxmlformats.org/officeDocument/2006/math";
    private final static String O_MATH = "oMath";
    private final static String M_E = "e";
    private final static String M_SUB = "sub";
    private final static String M_SUP = "sup";
    private final static String M_DEG = "deg";
    private final static String M_DEN = "den";
    private final static String M_LIM = "lim";
    private final static String M_FNAME = "fName";
    private final static String M_CHR = "chr";
    private final static String M_TYPE = "type";
    private final static String M_BEG_CHR = "begChr";
    private final static String M_END_CHR = "endChr";
    private final static String M_SEP_CHR = "sepChr";
    private final static String OFFICE_DOC_RELATIONSHIP_NS =
            "http://schemas.openxmlformats.org/officeDocument/2006/relationships";
    private final static char[] TAB_CHAR = new char[]{'\t'};
    private final static char NEWLINE = '\n';
    private final static String BOOKMARK_START = "bookmarkStart";
    private final static String BOOKMARK_END = "bookmarkEnd";
    private final static String FOOTNOTE_REFERENCE = "footnoteReference";
    private final static String INS = "ins";
    private final static String DEL = "del";
    private final static String DEL_TEXT = "delText";
    private final static String MOVE_FROM = "moveFrom";
    private final static String MOVE_TO = "moveTo";
    private final static String ENDNOTE_REFERENCE = "endnoteReference";
    private final static String COMMENT_REFERENCE = "commentReference";
    private static final String TEXTBOX = "textbox";
    private static final String TXBX = "txbx"; // DrawingML text box (wps:txbx in mc:Choice)
    private final static String FLD_CHAR = "fldChar";
    private final static String INSTR_TEXT = "instrText";
    private final static String FLD_SIMPLE = "fldSimple";
    private final static String INSTR = "instr";
    // bounds the field stack; past it the outermost frame is dropped so that
    // unclosed fields cannot hide later ones
    private final static int MAX_FIELD_DEPTH = 64;
    private final static String FLD_CHAR_TYPE = "fldCharType";
    // DrawingML hyperlinks on shapes/pictures
    private final static String HLINK_HOVER = "hlinkHover";
    private final static String C_NV_PR = "cNvPr";
    // VML shape hyperlinks
    private final static String SHAPE = "shape";
    private final static String HREF = "href";

    private final XWPFBodyContentsHandler bodyContentsHandler;
    private final Map<String, String> linkedRelationships;
    private final OOXMLPictureTracker pictureTracker;
    private final RunProperties currRunProperties = new RunProperties();
    private final ParagraphProperties currPProperties = new ParagraphProperties();
    private final boolean includeTextBox;
    private final boolean concatenatePhoneticRuns;
    private final boolean preferACChoice;
    private final StringBuilder runBuffer = new StringBuilder();
    private final StringBuilder rubyBuffer = new StringBuilder();
    private boolean inR = false;
    //in run or in field. TODO: convert this to an integer because you can have a run within a run
    private boolean inT = false;
    private boolean inRPr = false;
    private boolean inNumPr = false;
    // the paragraph's properties before a tracked change; not its current ones
    private boolean inPPrChange = false;
    private boolean inTblPr = false;
    // the table's properties before a tracked change; not its current ones
    private boolean inTblPrChange = false;
    private String tblStyleId;
    // with no w:tblLook Word applies the first row and first column formatting
    private boolean tblFirstRow = true;
    private boolean tblFirstColumn = true;
    private boolean inRt = false;
    //mechanism used to determine when to
    //signal the start of the p, and still
    //handle p with pPr and those without
    private boolean lastStartElementWasP = false;
    //have we signaled the start of a p?
    //pPr can happen multiple times within a p
    //<p><pPr/><r><t>text</t></r><pPr></p>
    //
    //Stack rather than a single boolean: nested <w:p> (e.g., inside
    //<w:txbxContent>) must not clobber the outer paragraph's "started" marker,
    //or the outer </w:p> will skip its endParagraph and leave <p> open.
    private final java.util.Deque<Boolean> pStartedStack = new java.util.ArrayDeque<>();
    //alternate content can be embedded in itself.
    //need to track depth.
    //preferACChoice controls which branch is processed:
    //  true  -> process Choice, skip Fallback (richer content)
    //  false -> process Fallback, skip Choice (legacy behavior)
    private int inACChoiceDepth = 0;
    private int inACFallbackDepth = 0;
    private boolean inDelText = false;
    //buffers rt in ruby sections (see 17.3.3.25)
    private boolean inTextBox = false;
    private boolean inV = false; //in c:v in chart file
    // True when we're inside a <pPr> that was a direct child of <p> (the first child).
    // Only those pPr elements should trigger startParagraph on close.
    // pPr elements nested inside other elements (e.g., <a:pPr> inside <a:fld>)
    // must not be treated as paragraph-level properties.
    private boolean inParagraphLevelPPr = false;
    // Open fields, innermost last; fields nest, e.g. PAGEREF inside a TOC's HYPERLINK
    private final Deque<FieldFrame> fieldStack = new ArrayDeque<>();
    private int hyperlinkElementDepth = 0;
    private boolean inInstrText = false;
    private int mathDepth = 0;
    // depth of m: elements below m:oMath, to tell a structure's own children from nested ones
    private int mathElementDepth = 0;
    // open structures that have a MathKind, innermost last
    private final Deque<MathFrame> mathFrames = new ArrayDeque<>();
    // "subscript" or "superscript" for each open m:sub, m:sup, m:deg and m:lim, innermost last
    private final Deque<String> mathScripts = new ArrayDeque<>();
    // a space is owed after an m:fName, unless the argument opens with a bracket: sin x, sin(x)
    private boolean functionSpacePending = false;
    private final RunProperties plainRunProperties = new RunProperties();
    private EditType editType =
            EditType.NONE;

    private boolean hiddenSlide = false;
    private boolean hasAnimations = false;

    public OOXMLWordAndPowerPointTextHandler(XWPFBodyContentsHandler bodyContentsHandler,
                                             Map<String, String> hyperlinks) {
        this(bodyContentsHandler, hyperlinks, true, true, true);
    }

    public OOXMLWordAndPowerPointTextHandler(XWPFBodyContentsHandler bodyContentsHandler,
                                             Map<String, String> hyperlinks, boolean includeTextBox,
                                             boolean concatenatePhoneticRuns) {
        this(bodyContentsHandler, hyperlinks, includeTextBox, concatenatePhoneticRuns, true);
    }

    public OOXMLWordAndPowerPointTextHandler(XWPFBodyContentsHandler bodyContentsHandler,
                                             Map<String, String> hyperlinks, boolean includeTextBox,
                                             boolean concatenatePhoneticRuns,
                                             boolean preferACChoice) {
        this.bodyContentsHandler = bodyContentsHandler;
        this.linkedRelationships = hyperlinks;
        this.pictureTracker = new OOXMLPictureTracker(hyperlinks, bodyContentsHandler);
        this.includeTextBox = includeTextBox;
        this.concatenatePhoneticRuns = concatenatePhoneticRuns;
        this.preferACChoice = preferACChoice;
    }

    @Override
    public void startDocument() throws SAXException {
    }

    @Override
    public void endDocument() throws SAXException {
    }

    @Override
    public void startPrefixMapping(String prefix, String uri) throws SAXException {
    }

    @Override
    public void endPrefixMapping(String prefix) throws SAXException {
    }

    /**
     * Returns true if content should be skipped due to AlternateContent handling.
     * When preferACChoice is true, skip Fallback; when false, skip Choice.
     */
    private boolean inSkippedAlternateContent() {
        if (preferACChoice) {
            return inACFallbackDepth > 0;
        } else {
            return inACChoiceDepth > 0;
        }
    }

    @Override
    public void startElement(String uri, String localName, String qName, Attributes atts)
            throws SAXException {
        //TODO: checkBox, textBox, headerReference, footerReference, commentRangeEnd

        if (PPR_CHANGE.equals(localName)) {
            inPPrChange = true;
        }
        if (lastStartElementWasP && PPR.equals(localName)) {
            // pPr is the first child of <p> — this is a paragraph-level pPr.
            // Defer startParagraph until </pPr> so properties (style, numbering) are set first.
            inParagraphLevelPPr = true;
        } else if (lastStartElementWasP) {
            // First child of <p> is not pPr — start paragraph immediately with defaults.
            bodyContentsHandler.startParagraph(currPProperties);
            markCurrentParagraphStarted();
        }

        lastStartElementWasP = false;

        if (uri != null && uri.equals(MC_NS)) {
            if (CHOICE.equals(localName)) {
                inACChoiceDepth++;
            } else if (FALLBACK.equals(localName)) {
                inACFallbackDepth++;
            }
        }

        if (inSkippedAlternateContent()) {
            return;
        }

        if (!includeTextBox && (localName.equals(TEXTBOX) || localName.equals(TXBX))) {
            inTextBox = true;
            return;
        }
        //these are sorted descending by frequency within docx files
        //in our regression corpus.
        //yes, I know, likely premature optimization...
        if (mathDepth > 0 && M_NS.equals(uri) && !O_MATH.equals(localName)) {
            startMathElement(localName, atts);
        }
        if (RPR.equals(localName)) {
            inRPr = true;
            if (inR && DRAWING_MAIN_NS.equals(uri)) {
                String baseline = atts.getValue("baseline");
                if (baseline != null) {
                    currRunProperties.setBaselineOffset(baseline);
                }
            }
        } else if (O_MATH.equals(localName) && M_NS.equals(uri)) {
            if (mathDepth++ == 0) {
                bodyContentsHandler.startMath();
            }
        } else if (R.equals(localName)) {
            inR = true;
        } else if (T.equals(localName)) {
            inT = true;
        } else if (TAB.equals(localName)) {
            runBuffer.append(TAB_CHAR);
        } else if (SYM.equals(localName) && W_NS.equals(uri)) {
            appendSym(atts.getValue(W_NS, "font"), atts.getValue(W_NS, "char"));
        } else if (SYM_EX.equals(localName) && SYM_EX_NS.equals(uri)) {
            appendSymEx(atts.getValue(SYM_EX_NS, "char"));
        } else if (P.equals(localName)) {
            lastStartElementWasP = true;
            // Push a fresh frame for this <w:p>. A nested <w:p> (e.g., inside
            // <w:txbxContent>) must not share the outer paragraph's started-flag,
            // or the outer </w:p>'s endParagraph either fires twice (older bug)
            // or gets skipped (after the pStarted guard fix), and the XHTML
            // <p>/<p> stream desyncs either way.
            pStartedStack.push(Boolean.FALSE);
        } else if (B.equals(localName)) { //TODO: add bCs
            if (inR && inRPr) {
                currRunProperties.setBold(getOnOff(atts, true));
            }
        } else if (TC.equals(localName)) {
            bodyContentsHandler.startTableCell();
        } else if (P_STYLE.equals(localName)) {
            if (!inPPrChange) {
                currPProperties.setStyleID(atts.getValue(W_NS, "val"));
            }
        } else if (R_STYLE.equals(localName)) {
            if (inR && inRPr) {
                currRunProperties.setStyleID(atts.getValue(W_NS, "val"));
            }
        } else if (I.equals(localName)) { //TODO: add iCs
            //rprs don't have to be inR; ignore those that aren't
            if (inR && inRPr) {
                currRunProperties.setItalics(getOnOff(atts, true));
            }
        } else if (STRIKE.equals(localName)) {
            if (inR && inRPr) {
                currRunProperties.setStrike(getOnOff(atts, true));
            }
        } else if (U.equals(localName)) {
            if (inR && inRPr) {
                currRunProperties.setUnderline(getStringVal(atts));
            }
        } else if (VERT_ALIGN.equals(localName)) {
            if (inR && inRPr) {
                currRunProperties.setVerticalAlign(getStringVal(atts));
            }
        } else if (TR.equals(localName)) {
            bodyContentsHandler.startTableRow();
        } else if (NUM_PR.equals(localName)) {
            inNumPr = !inPPrChange;
        } else if (ILVL.equals(localName)) {
            if (inNumPr) {
                currPProperties.setIlvl(getIntVal(atts));
            }
        } else if (NUM_ID.equals(localName)) {
            if (inNumPr) {
                currPProperties.setNumId(getIntVal(atts));
            }
        } else if (BR.equals(localName)) {
            runBuffer.append(NEWLINE);
        } else if (NO_BREAK_HYPHEN.equals(localName)) {
            // <w:noBreakHyphen/> — emit U+2011 NON-BREAKING HYPHEN
            runBuffer.append('\u2011');
        } else if (SOFT_HYPHEN.equals(localName)) {
            // <w:softHyphen/> — emit U+00AD SOFT HYPHEN (invisible hyphenation hint)
            runBuffer.append('\u00AD');
        } else if (BOOKMARK_START.equals(localName)) {
            String name = atts.getValue(W_NS, "name");
            String id = atts.getValue(W_NS, "id");
            bodyContentsHandler.startBookmark(id, name);
        } else if (BOOKMARK_END.equals(localName)) {
            String id = atts.getValue(W_NS, "id");
            bodyContentsHandler.endBookmark(id);
        } else if (HYPERLINK.equals(localName)) { //docx hyperlink
            hyperlinkElementDepth++;
            String hyperlinkId = atts.getValue(OFFICE_DOC_RELATIONSHIP_NS, "id");
            String hyperlink = null;
            if (hyperlinkId != null) {
                hyperlink = linkedRelationships.get(hyperlinkId);
                bodyContentsHandler.hyperlinkStart(hyperlink);
            } else {
                String anchor = atts.getValue(W_NS, "anchor");
                if (anchor != null) {
                    anchor = "#" + anchor;
                }
                bodyContentsHandler.hyperlinkStart(anchor);
            }
        } else if (HLINK_CLICK.equals(localName)) { //pptx hyperlink
            String hyperlinkId = atts.getValue(OFFICE_DOC_RELATIONSHIP_NS, "id");
            String hyperlink = null;
            if (hyperlinkId != null) {
                hyperlink = linkedRelationships.get(hyperlinkId);
                if (inR) {
                    // hlinkClick inside a run — treat as run property.
                    // FormattingTagManager opens/closes <a> with the run lifecycle.
                    currRunProperties.setHlinkClickUrl(hyperlink);
                } else if (hyperlink != null) {
                    // hlinkClick on a shape/picture (not in a run) — emit as self-closing ref
                    bodyContentsHandler.externalRef("hlinkClick", hyperlink);
                }
            }
        } else if (TBL.equals(localName)) {
            bodyContentsHandler.startTable();
        } else if (TBL_PR_CHANGE.equals(localName)) {
            inTblPrChange = true;
        } else if (TBL_PR.equals(localName)) {
            if (!inTblPrChange) {
                inTblPr = true;
                tblStyleId = null;
                tblFirstRow = true;
                tblFirstColumn = true;
            }
        } else if (TBL_STYLE.equals(localName)) {
            if (inTblPr && !inTblPrChange) {
                tblStyleId = atts.getValue(W_NS, "val");
            }
        } else if (TBL_LOOK.equals(localName)) {
            if (inTblPr && !inTblPrChange) {
                readTableLook(atts);
            }
        } else if (BLIP.equals(localName)) { //check for DRAWING_NS
            pictureTracker.setBlipRId(atts.getValue(OFFICE_DOC_RELATIONSHIP_NS, "embed"));
        } else if ("cNvPr".equals(localName)) { //check for PIC_NS?
            pictureTracker.setDescription(atts.getValue("", "descr"));
        } else if (PIC.equals(localName)) {
            pictureTracker.startPic(); //check for PIC_NS?
        } //TODO: add sdt, sdtPr, sdtContent goes here statistically
        else if (FOOTNOTE_REFERENCE.equals(localName)) {
            String id = atts.getValue(W_NS, "id");
            bodyContentsHandler.footnoteReference(id);
        } else if (IMAGEDATA.equals(localName)) {
            pictureTracker.setImageDataRId(atts.getValue(OFFICE_DOC_RELATIONSHIP_NS, "id"));
            pictureTracker.setImageDataDescription(atts.getValue(O_NS, "title"));
        } else if (INS.equals(localName)) {
            startEditedSection(editType.INSERT, atts);
        } else if (DEL_TEXT.equals(localName)) {
            inDelText = true;
        } else if (DEL.equals(localName)) {
            startEditedSection(editType.DELETE, atts);
        } else if (MOVE_TO.equals(localName)) {
            startEditedSection(EditType.MOVE_TO, atts);
        } else if (MOVE_FROM.equals(localName)) {
            startEditedSection(editType.MOVE_FROM, atts);
        } else if (OLE_OBJECT.equals(localName)) { //check for O_NS?
            String type = null;
            String refId = null;
            String progId = null;
            for (int i = 0; i < atts.getLength(); i++) {
                String attLocalName = atts.getLocalName(i);
                String attValue = atts.getValue(i);
                if (attLocalName.equals("Type")) {
                    type = attValue;
                } else if (OFFICE_DOC_RELATIONSHIP_NS.equals(atts.getURI(i)) &&
                        attLocalName.equals("id")) {
                    refId = attValue;
                } else if ("ProgID".equals(attLocalName)) {
                    progId = attValue;
                }
            }
            if ("Embed".equals(type)) {
                String emfRId = pictureTracker.getImageDataRId();
                bodyContentsHandler.embeddedOLERef(refId, progId, emfRId);
            } else if ("Link".equals(type)) {
                bodyContentsHandler.linkedOLERef(refId);
            }
        } else if (CR.equals(localName)) {
            runBuffer.append(NEWLINE);
        } else if (ENDNOTE_REFERENCE.equals(localName)) {
            String id = atts.getValue(W_NS, "id");
            bodyContentsHandler.endnoteReference(id);
        } else if (COMMENT_REFERENCE.equals(localName)) {
            String id = atts.getValue(W_NS, "id");
            bodyContentsHandler.commentReference(id);
        } else if (V.equals(localName) && C_NS.equals(uri)) { // in value in a chart
            inV = true;
        } else if (RT.equals(localName)) {
            inRt = true;
        } else if (SLIDE.equals(localName)) {
            String val = atts.getValue("show");
            if ("0".equals(val) || "false".equals(val)) {
                hiddenSlide = true;
            }
        } else if (TIMING.equals(localName)) {
            hasAnimations = true;
        } else if (FLD_CHAR.equals(localName)) {
            String fldCharType = atts.getValue(W_NS, FLD_CHAR_TYPE);
            if ("begin".equals(fldCharType)) {
                beginField();
            } else if ("separate".equals(fldCharType)) {
                separateField();
            } else if ("end".equals(fldCharType)) {
                endField();
            }
        } else if (FLD_SIMPLE.equals(localName) && W_NS.equals(uri)) {
            beginField();
            String instr = atts.getValue(W_NS, INSTR);
            if (instr != null) {
                fieldStack.peekLast().instr.append(instr);
            }
            separateField();
        } else if (INSTR_TEXT.equals(localName)) {
            inInstrText = true;
        } else if (HLINK_HOVER.equals(localName)) {
            // DrawingML hover hyperlink on shapes/pictures
            String hyperlinkId = atts.getValue(OFFICE_DOC_RELATIONSHIP_NS, "id");
            if (hyperlinkId != null) {
                String hyperlink = linkedRelationships.get(hyperlinkId);
                if (hyperlink != null) {
                    bodyContentsHandler.externalRef("hlinkHover", hyperlink);
                }
            }
        } else if (SHAPE.equals(localName) && V_NS.equals(uri)) {
            // VML shape with href attribute
            String href = atts.getValue(HREF);
            if (href == null) {
                href = atts.getValue(O_NS, HREF);
            }
            if (href != null && !href.isEmpty()) {
                bodyContentsHandler.externalRef("vml-shape-href", href);
            }
        }

    }

    private void startEditedSection(EditType editType, Attributes atts) throws SAXException {
        String editAuthor = atts.getValue(W_NS, "author");
        String editDateString = atts.getValue(W_NS, "date");
        Date editDate = null;
        if (editDateString != null) {
            editDate = TikaDates.parse(editDateString).filter(TikaDates.ParsedDate::isFullPrecision)
                    .map(d -> Date.from(d.toInstant())).orElse(null);
        }
        bodyContentsHandler.startEditedSection(editAuthor, editDate, editType);
        this.editType = editType;
    }

    private String getStringVal(Attributes atts) {
        String valString = atts.getValue(W_NS, VAL);
        if (valString != null) {
            return valString;
        }
        return "";
    }

    /**
     * Reads a {@code ST_OnOff} {@code w:val} attribute: {@code "0"}/{@code "false"}/
     * {@code "off"} are off, anything else (including absent) follows the supplied
     * default. The toggle elements (&lt;w:b/&gt;, &lt;w:i/&gt;, &lt;w:strike/&gt;)
     * default to on when {@code w:val} is absent, but must respect an explicit
     * {@code w:val="0"} that turns the toggle off (overriding a style-inherited on).
     */
    private boolean getOnOff(Attributes atts, boolean defaultValue) {
        String v = atts.getValue(W_NS, VAL);
        if (v == null) {
            return defaultValue;
        }
        return !("0".equals(v) || "false".equals(v) || "off".equals(v));
    }

    private boolean isCurrentParagraphStarted() {
        Boolean top = pStartedStack.peek();
        return top != null && top;
    }

    private void markCurrentParagraphStarted() {
        if (!pStartedStack.isEmpty()) {
            pStartedStack.pop();
        }
        pStartedStack.push(Boolean.TRUE);
    }

    // newer files spell the look out as attributes; older ones have only the w:val bitmask
    private void readTableLook(Attributes atts) {
        String firstRow = atts.getValue(W_NS, "firstRow");
        String firstColumn = atts.getValue(W_NS, "firstColumn");
        if (firstRow != null || firstColumn != null) {
            tblFirstRow = isOn(firstRow);
            tblFirstColumn = isOn(firstColumn);
            return;
        }
        int look = 0;
        String val = atts.getValue(W_NS, VAL);
        if (val != null) {
            try {
                look = Integer.parseInt(val.trim(), 16);
            } catch (NumberFormatException e) {
                //swallow
            }
        }
        tblFirstRow = (look & 0x0020) != 0;
        tblFirstColumn = (look & 0x0080) != 0;
    }

    private static boolean isOn(String v) {
        return "1".equals(v) || "true".equals(v) || "on".equals(v);
    }

    private int getIntVal(Attributes atts) {
        String valString = atts.getValue(W_NS, VAL);
        if (valString != null) {
            try {
                return Integer.parseInt(valString);
            } catch (NumberFormatException e) {
                //swallow
            }
        }
        return -1;
    }

    @Override
    public void endElement(String uri, String localName, String qName) throws SAXException {

        if (CHOICE.equals(localName)) {
            inACChoiceDepth--;
        } else if (FALLBACK.equals(localName)) {
            inACFallbackDepth--;
        }
        if (inSkippedAlternateContent()) {
            return;
        }

        if (!includeTextBox && (localName.equals(TEXTBOX) || localName.equals(TXBX))) {
            inTextBox = false;
            return;
        }
        if (mathDepth > 0 && M_NS.equals(uri) && !O_MATH.equals(localName)) {
            endMathElement(localName);
        }
        if (PIC.equals(localName)) { //PIC_NS
            pictureTracker.endPicture();
            return;
        } else if (RPR.equals(localName)) {
            inRPr = false;
        } else if (O_MATH.equals(localName) && M_NS.equals(uri)) {
            if (mathDepth > 0 && --mathDepth == 0) {
                mathElementDepth = 0;
                mathFrames.clear();
                mathScripts.clear();
                functionSpacePending = false;
                bodyContentsHandler.endMath();
            }
        } else if (R.equals(localName)) {
            handleEndOfRun();
        } else if (T.equals(localName)) {
            inT = false;
        } else if (NUM_PR.equals(localName)) {
            inNumPr = false;
        } else if (PPR_CHANGE.equals(localName)) {
            inPPrChange = false;
        } else if (PPR.equals(localName) && inParagraphLevelPPr && !inPPrChange) {
            // Only process as paragraph properties if this pPr was a direct child of <p>.
            // pPr inside other elements (e.g., <a:fld> fields) must be ignored.
            if (!isCurrentParagraphStarted()) {
                bodyContentsHandler.startParagraph(currPProperties);
                markCurrentParagraphStarted();
            }
            currPProperties.reset();
            inParagraphLevelPPr = false;
        } else if (P.equals(localName)) {
            if (runBuffer.length() > 0) {
                //<p><tab></p>...this will treat that as if it were
                //a run...TODO: should we swallow whitespace that doesn't occur in a run?
                bodyContentsHandler.run(currRunProperties, runBuffer.toString());
                runBuffer.setLength(0);
            }
            // Only fire endParagraph if startParagraph was actually called for this <w:p>.
            // A self-closing <w:p/> (e.g., inside <w:txbxContent>) has no children, so
            // neither the </pPr> branch nor the lastStartElementWasP branch fires
            // startParagraph -- but endElement(p) still runs. Without this guard the
            // body handler's pDepth counter desyncs and the outer paragraph's </p> gets
            // emitted prematurely, leaving the XHTML stack mismatched at endDocument.
            boolean started = pStartedStack.isEmpty() ? false : pStartedStack.pop();
            if (started) {
                bodyContentsHandler.endParagraph();
            }
            // Clear the "first child of p" trigger so the next outer-level startElement
            // doesn't spuriously fire startParagraph for this already-closed <w:p/>.
            lastStartElementWasP = false;
        } else if (TBL_PR_CHANGE.equals(localName)) {
            inTblPrChange = false;
        } else if (TBL_PR.equals(localName)) {
            if (inTblPr && !inTblPrChange) {
                bodyContentsHandler.tableProperties(tblStyleId, tblFirstRow, tblFirstColumn);
                inTblPr = false;
            }
        } else if (TC.equals(localName)) {
            bodyContentsHandler.endTableCell();
        } else if (TR.equals(localName)) {
            bodyContentsHandler.endTableRow();
        } else if (TBL.equals(localName)) {
            bodyContentsHandler.endTable();
        } else if (FLD.equals(localName)) {
            handleEndOfRun();
        } else if (DEL_TEXT.equals(localName)) {
            inDelText = false;
        } else if (INS.equals(localName) || DEL.equals(localName) || MOVE_TO.equals(localName) ||
                MOVE_FROM.equals(localName)) {
            editType = EditType.NONE;
        } else if (HYPERLINK.equals(localName)) {
            hyperlinkElementDepth--;
            bodyContentsHandler.hyperlinkEnd();
        } else if (FLD_SIMPLE.equals(localName) && W_NS.equals(uri)) {
            endField();
        } else if (PICT.equals(localName)) {
            pictureTracker.endPicture();
        } else if (V.equals(localName) && C_NS.equals(uri)) { // in value in a chart
            inV = false;
            handleEndOfRun();
        } else if (RT.equals(localName)) {
            inRt = false;
        } else if (RUBY.equals(localName)) {
            handleEndOfRuby();
        } else if (INSTR_TEXT.equals(localName)) {
            inInstrText = false;
        }
    }

    private void handleEndOfRuby() throws SAXException {
        if (rubyBuffer.length() > 0) {
            if (concatenatePhoneticRuns) {
                bodyContentsHandler.run(currRunProperties, " (" + rubyBuffer.toString() + ")");
            }
            rubyBuffer.setLength(0);
        }
    }

    /**
     * OMML keeps much of what an equation shows out of its text runs: the brackets of an
     * m:d, the operator of an m:nary, the radical sign, the fraction bar, and the position
     * of scripts and matrix cells. Write those out so f(x), a fraction or a matrix does not
     * flatten to a run of letters.
     */
    private void startMathElement(String localName, Attributes atts) throws SAXException {
        mathElementDepth++;
        MathFrame f = mathFrames.peekLast();
        int below = f == null ? -1 : mathElementDepth - f.depth;
        if (below == 2 && f.children == 0) {
            f.property(localName, firstCodePoint(atts.getValue(M_NS, "val")),
                    atts.getValue(M_NS, "val"));
        } else if (below == 1 && !localName.endsWith("Pr")) {
            String before = f.beforeChild(localName);
            if (f.kind == MathKind.DELIMITER && f.children == 0 && !before.isEmpty()) {
                functionSpacePending = false;
            }
            mathText(before);
            f.children++;
        } else if (below == 2 && f.kind == MathKind.MATRIX && M_E.equals(localName)) {
            mathText(f.cells++ == 0 ? "" : " ");
        }
        MathKind kind = MathKind.of(localName);
        if (kind != null) {
            mathFrames.addLast(new MathFrame(kind, mathElementDepth));
        } else if (M_SUB.equals(localName) || M_DEG.equals(localName)) {
            mathScripts.addLast(M_SUB.equals(localName) ? "subscript" : "superscript");
        } else if (M_SUP.equals(localName)) {
            mathScripts.addLast("superscript");
        } else if (M_LIM.equals(localName)) {
            mathScripts.addLast(f != null && f.kind == MathKind.LIMIT_LOWER ? "subscript" : "superscript");
        }
    }

    private void endMathElement(String localName) throws SAXException {
        MathFrame f = mathFrames.peekLast();
        if (f != null && mathElementDepth == f.depth) {
            mathFrames.removeLast();
            mathText(f.atEnd());
        } else if (M_SUB.equals(localName) || M_SUP.equals(localName) || M_DEG.equals(localName)
                || M_LIM.equals(localName)) {
            mathScripts.pollLast();
            if (f != null && mathElementDepth == f.depth + 1) {
                mathText(f.afterChild(localName));
            }
        } else if (f != null && mathElementDepth == f.depth + 1 && !localName.endsWith("Pr")) {
            mathText(f.afterChild(localName));
            if (f.kind == MathKind.FUNCTION && M_FNAME.equals(localName)) {
                functionSpacePending = true;
            }
        }
        if (mathElementDepth > 0) {
            mathElementDepth--;
        }
    }

    private void mathText(String text) throws SAXException {
        if (!text.isEmpty() && !mathTextSuppressed()) {
            if (functionSpacePending) {
                functionSpacePending = false;
                text = " " + text;
            }
            plainRunProperties.reset();
            applyMathScript(plainRunProperties);
            bodyContentsHandler.run(plainRunProperties, text);
        }
    }

    // where characters() drops the equation's letters, drop its structure too
    private boolean mathTextSuppressed() throws SAXException {
        return (!includeTextBox && inTextBox)
                || (editType == EditType.MOVE_FROM && !bodyContentsHandler.isIncludeMoveFromText());
    }

    // m:sub, m:sup, m:deg and m:lim content is lowered or raised; the innermost wins
    private void applyMathScript(RunProperties properties) {
        if (!mathScripts.isEmpty()) {
            properties.setVerticalAlign(mathScripts.peekLast());
        }
    }

    // ST_Char is at most one character; an absent or empty val means no character
    private static String firstCodePoint(String val) {
        return val == null || val.isEmpty() ? "" : val.substring(0, val.offsetByCodePoints(0, 1));
    }

    private enum MathKind {
        DELIMITER("d"), FRACTION("f"), RADICAL("rad"), NARY("nary"), MATRIX("m"), EQUATION_ARRAY("eqArr"),
        FUNCTION("func"), LIMIT_LOWER("limLow"), LIMIT_UPPER("limUpp"), ACCENT("acc");

        private final String localName;

        MathKind(String localName) {
            this.localName = localName;
        }

        static MathKind of(String localName) {
            for (MathKind k : values()) {
                if (k.localName.equals(localName)) {
                    return k;
                }
            }
            return null;
        }
    }

    private static class MathFrame {
        private final MathKind kind;
        private final int depth;
        // children that are not property elements, so far
        private int children = 0;
        private int cells = 0;
        private String begin = "(";
        private String end = ")";
        private String separator = "|";
        // m:chr: the n-ary operator, an integral by default; the accent, a combining circumflex
        private String operator;
        private boolean bar = true;
        private boolean signWritten = false;

        MathFrame(MathKind kind, int depth) {
            this.kind = kind;
            this.depth = depth;
            this.operator = kind == MathKind.ACCENT ? "\u0302" : "\u222B";
        }

        void property(String localName, String chr, String val) {
            if (kind == MathKind.DELIMITER && M_BEG_CHR.equals(localName)) {
                begin = chr;
            } else if (kind == MathKind.DELIMITER && M_END_CHR.equals(localName)) {
                end = chr;
            } else if (kind == MathKind.DELIMITER && M_SEP_CHR.equals(localName)) {
                separator = chr;
            } else if ((kind == MathKind.NARY || kind == MathKind.ACCENT) && M_CHR.equals(localName)) {
                operator = chr;
            } else if (kind == MathKind.FRACTION && M_TYPE.equals(localName)) {
                bar = !"noBar".equals(val);
            }
        }

        String beforeChild(String localName) {
            switch (kind) {
                case DELIMITER:
                    return M_E.equals(localName) ? (children == 0 ? begin : separator) : "";
                case FRACTION:
                    return M_DEN.equals(localName) ? (bar ? "/(" : " (") : "(";
                case NARY:
                    return children == 0 ? operator : "";
                case RADICAL:
                    return M_E.equals(localName) ? sign() + "(" : "";
                case MATRIX:
                    cells = 0;
                    return children == 0 ? "" : "\n";
                case EQUATION_ARRAY:
                    return children == 0 ? "" : "\n";
                default:
                    return "";
            }
        }

        String afterChild(String localName) {
            if (kind == MathKind.FRACTION) {
                return ")";
            }
            // the index of a root is written raised, before the sign
            return kind == MathKind.RADICAL && M_DEG.equals(localName) ? sign() : "";
        }

        String atEnd() {
            switch (kind) {
                case DELIMITER:
                    return children == 0 ? begin + end : end;
                case RADICAL:
                    return sign() + (children == 0 ? "" : ")");
                case NARY:
                    return children == 0 ? operator : "";
                case ACCENT:
                    return operator;
                default:
                    return "";
            }
        }

        private String sign() {
            if (signWritten) {
                return "";
            }
            signWritten = true;
            return "\u221A";
        }
    }

    private void handleEndOfRun() throws SAXException {
        if (mathDepth > 0) {
            applyMathScript(currRunProperties);
            if (functionSpacePending && runBuffer.length() > 0) {
                functionSpacePending = false;
                runBuffer.insert(0, ' ');
            }
        }
        bodyContentsHandler.run(currRunProperties, runBuffer.toString());
        inR = false;
        runBuffer.setLength(0);
        currRunProperties.reset();
    }

    // POI maps only the Symbol font to Unicode; a symbol in Wingdings, for example, is left out
    private void appendSym(String font, String hex) throws SAXException {
        if (hex == null || !"Symbol".equalsIgnoreCase(font) || inExcludedText()) {
            return;
        }
        try {
            int code = Integer.parseInt(hex, 16);
            // the private use offset is optional
            (inRt ? rubyBuffer : runBuffer).append(mapSymbol(code < 0x100 ? code + 0xF000 : code));
        } catch (IllegalArgumentException e) {
            //swallow
        }
    }

    private static String mapSymbol(int code) {
        return switch (code) {
            // POI has another character for these; the values are from Adobe's symbol.txt
            case 0xF027 -> "\u220B"; // contains as member
            case 0xF05C -> "\u2234"; // therefore
            case 0xF0AC -> "\u2190"; // leftwards arrow
            case 0xF0B5 -> "\u221D"; // proportional to
            case 0xF0B7 -> "\u2022"; // bullet
            case 0xF0C1 -> "\u2111"; // black-letter capital I
            // not in the font
            case 0xF07F, 0xF0F0, 0xF0FF -> "";
            default -> {
                String symbol = Character.toString(code);
                String mapped = StringUtil.mapMsCodepointString(symbol);
                yield mapped.equals(symbol) ? "" : mapped;
            }
        };
    }

    // where characters() drops the text of a run, drop its symbols too;
    // before the "separate" of a field, a run belongs to the instruction
    private boolean inExcludedText() throws SAXException {
        return (!includeTextBox && inTextBox)
                || (editType == EditType.DELETE && !bodyContentsHandler.isIncludeDeletedText())
                || (editType == EditType.MOVE_FROM && !bodyContentsHandler.isIncludeMoveFromText())
                || (!fieldStack.isEmpty() && !fieldStack.peekLast().separated);
    }

    private void appendSymEx(String hex) throws SAXException {
        if (hex == null || inExcludedText()) {
            return;
        }
        try {
            int codePoint = Integer.parseInt(hex, 16);
            if (codePoint > 0 && Character.isValidCodePoint(codePoint)
                    && !(codePoint >= Character.MIN_SURROGATE
                    && codePoint <= Character.MAX_SURROGATE)) {
                (inRt ? rubyBuffer : runBuffer).appendCodePoint(codePoint);
            }
        } catch (NumberFormatException e) {
            //swallow
        }
    }

    @Override
    public void characters(char[] ch, int start, int length) throws SAXException {

        if (inSkippedAlternateContent()) {
            return;
        } else if (!includeTextBox && inTextBox) {
            return;
        }

        if (editType.equals(EditType.MOVE_FROM) && inT) {
            if (bodyContentsHandler.isIncludeMoveFromText()) {
                appendToBuffer(ch, start, length);
            }
        } else if (inT) {
            appendToBuffer(ch, start, length);
        } else if (bodyContentsHandler.isIncludeDeletedText() && editType.equals(EditType.DELETE)) {
            appendToBuffer(ch, start, length);
        } else if (inV) {
            appendToBuffer(ch, start, length);
            appendToBuffer(TAB_CHAR, 0, 1);
        } else if (inInstrText && !fieldStack.isEmpty()) {
            fieldStack.peekLast().instr.append(ch, start, length);
        }
    }

    private void beginField() {
        if (fieldStack.size() >= MAX_FIELD_DEPTH) {
            fieldStack.pollFirst();
        }
        fieldStack.addLast(new FieldFrame());
    }

    private void separateField() throws SAXException {
        FieldFrame frame = fieldStack.peekLast();
        if (frame == null || frame.separated) {
            return;
        }
        frame.separated = true;
        String instr = frame.instr.toString();
        String url = FieldCodeParser.parseHyperlinkFromInstrText(instr);
        if (url != null) {
            bodyContentsHandler.fieldCodeHyperlinkStart(url);
            frame.linkOpened = true;
            return;
        }
        String bookmark = FieldCodeParser.parseBookmarkRefFromInstrText(instr);
        if (bookmark != null) {
            // a reference inside a link keeps the enclosing link
            if (hyperlinkElementDepth == 0 && !isFieldLinkOpen()) {
                bodyContentsHandler.hyperlinkStart("#" + bookmark);
                frame.linkOpened = true;
            }
            return;
        }
        // external reference fields (INCLUDEPICTURE, INCLUDETEXT, etc.)
        StringBuilder fieldType = new StringBuilder();
        String extUrl = FieldCodeParser.parseExternalRefFromInstrText(instr, fieldType);
        if (extUrl != null) {
            bodyContentsHandler.externalRef(fieldType.toString(), extUrl);
        }
    }

    private void endField() throws SAXException {
        FieldFrame frame = fieldStack.pollLast();
        if (frame != null && frame.linkOpened) {
            bodyContentsHandler.hyperlinkEnd();
        }
    }

    private boolean isFieldLinkOpen() {
        for (FieldFrame f : fieldStack) {
            if (f.linkOpened) {
                return true;
            }
        }
        return false;
    }

    private static class FieldFrame {
        final StringBuilder instr = new StringBuilder();
        boolean separated = false;
        boolean linkOpened = false;
    }

    @Override
    public void ignorableWhitespace(char[] ch, int start, int length) throws SAXException {
        if (inSkippedAlternateContent()) {
            return;
        } else if (!includeTextBox && inTextBox) {
            return;
        }

        if (inT) {
            appendToBuffer(ch, start, length);
        } else if (bodyContentsHandler.isIncludeDeletedText() && inDelText) {
            appendToBuffer(ch, start, length);
        }
    }

    private void appendToBuffer(char[] ch, int start, int length) throws SAXException {
        if (inRt) {
            rubyBuffer.append(ch, start, length);
        } else {
            runBuffer.append(ch, start, length);
        }
    }

    public boolean isHiddenSlide() {
        return hiddenSlide;
    }

    public boolean hasAnimations() {
        return hasAnimations;
    }
}
