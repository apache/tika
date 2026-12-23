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

import java.io.IOException;
import java.io.InputStream;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.zip.ZipException;

import org.apache.poi.openxml4j.exceptions.InvalidFormatException;
import org.apache.poi.openxml4j.opc.PackagePart;
import org.apache.poi.openxml4j.opc.PackagePartName;
import org.apache.poi.openxml4j.opc.PackageRelationship;
import org.apache.poi.openxml4j.opc.PackageRelationshipCollection;
import org.apache.poi.openxml4j.opc.PackageRelationshipTypes;
import org.apache.poi.openxml4j.opc.PackagingURIHelper;
import org.apache.poi.openxml4j.opc.TargetMode;
import org.apache.poi.xslf.usermodel.XSLFRelation;
import org.xml.sax.Attributes;
import org.xml.sax.SAXException;
import org.xml.sax.helpers.DefaultHandler;

import org.apache.tika.exception.TikaException;
import org.apache.tika.exception.WriteLimitReachedException;
import org.apache.tika.exception.XMLParserLimitException;
import org.apache.tika.extractor.EmbeddedDocumentUtil;
import org.apache.tika.metadata.Metadata;
import org.apache.tika.metadata.Office;
import org.apache.tika.metadata.PageAnchoring;
import org.apache.tika.parser.ParseContext;
import org.apache.tika.parser.microsoft.ooxml.xslf.XSLFEventBasedPowerPointExtractor;
import org.apache.tika.sax.EmbeddedContentHandler;
import org.apache.tika.sax.XHTMLContentHandler;

/**
 * SAX/Streaming pptx extractior
 */
public class SXSLFPowerPointExtractorDecorator extends AbstractOOXMLExtractor {

    private final static String HANDOUT_MASTER =
            "http://schemas.openxmlformats.org/officeDocument/2006/relationships/handoutMaster";

    //a pptx file should have one of these "main story" parts
    private final static String[] MAIN_STORY_PART_RELATIONS =
            new String[]{XSLFRelation.MAIN.getContentType(),
                    XSLFRelation.PRESENTATION_MACRO.getContentType(),
                    XSLFRelation.PRESENTATIONML.getContentType(),
                    XSLFRelation.PRESENTATIONML_TEMPLATE.getContentType(),
                    XSLFRelation.MACRO.getContentType(),
                    XSLFRelation.MACRO_TEMPLATE.getContentType(),
                    XSLFRelation.THEME_MANAGER.getContentType()


                    //TODO: what else
            };

    private final Metadata metadata;
    // PowerPoint 365's threaded comments, ppt/comments/modernComment_*.xml and ppt/authors.xml
    private static final String MODERN_COMMENTS_RELATION =
            "http://schemas.microsoft.com/office/2018/10/relationships/comments";
    private static final String MODERN_AUTHORS_RELATION =
            "http://schemas.microsoft.com/office/2018/10/relationships/authors";

    private final CommentAuthors commentAuthors = new CommentAuthors();
    private PackagePart mainDocument = null;
    /**
     * Pre-pass index of embedded-image absolute part name → set of
     * 1-based slide numbers referencing that image.  Populated during
     * {@link #getMainDocumentParts()} so that {@link #getPagesForEmbeddedTarget(URI)}
     * can answer per-target lookups even after the deduplication done by
     * {@code AbstractOOXMLExtractor.handleEmbeddedParts} would otherwise hide
     * the second-and-later references.
     */
    private final Map<String, Set<Integer>> picturePages = new HashMap<>();
    private List<PackageRelationship> slideRelationships = null;

    public SXSLFPowerPointExtractorDecorator(Metadata metadata, ParseContext context,
                                             XSLFEventBasedPowerPointExtractor extractor) {
        super(context, extractor.getPackage());
        this.metadata = metadata;
        for (String contentType : MAIN_STORY_PART_RELATIONS) {
            List<PackagePart> pps = getPartsByContentType(opcPackage, contentType);
            if (pps.size() > 0) {
                mainDocument = pps.get(0);
                break;
            }
        }
    }

    /**
     * @see org.apache.poi.xslf.extractor.XSLFPowerPointExtractor#getText()
     */
    protected void buildXHTML(XHTMLContentHandler xhtml) throws SAXException, IOException {

        loadCommentAuthors();
        addCommentAuthorMetadata();

        int hiddenSlideCount = 0;
        for (PackageRelationship slideRel : getSlideRelationships()) {
            PackagePart slidePart;
            try {
                slidePart = safeGetRelatedPart(mainDocument, slideRel);
            } catch (InvalidFormatException e) {
                EmbeddedDocumentUtil.recordException(e, metadata, context);
                continue;
            }
            if (slidePart == null) {
                continue;
            }
            xhtml.startElement("div", "class", "slide");
            try {
                hiddenSlideCount += handleSlidePart(slidePart, xhtml);
            } catch (ZipException e) {
                EmbeddedDocumentUtil.recordException(e, metadata, context);
            }
            xhtml.endElement("div");
        }
        if (hiddenSlideCount > 0) {
            metadata.set(Office.NUM_HIDDEN_SLIDES, hiddenSlideCount);
        }

        if (config.isIncludeSlideMasterContent()) {
            handleGeneralTextContainingPart(XSLFRelation.SLIDE_MASTER.getRelation(), "slide-master",
                    mainDocument, metadata, new PlaceHolderSkipper(
                            new OOXMLWordAndPowerPointTextHandler(
                                    new OOXMLTikaBodyPartHandler(xhtml),
                                    new HashMap<>())));

            handleGeneralTextContainingPart(HANDOUT_MASTER, "slide-handout-master", mainDocument,
                    metadata,
                    new OOXMLWordAndPowerPointTextHandler(new OOXMLTikaBodyPartHandler(xhtml),
                            new HashMap<>()));
        }
    }

    /**
     * Slide relationships in presentation order ({@code p:sldIdLst}), not in the
     * relationship-id order POI iterates. Slides related but absent from the list go last.
     */
    private List<PackageRelationship> getSlideRelationships() throws XMLParserLimitException {
        if (slideRelationships != null) {
            return slideRelationships;
        }
        slideRelationships = new ArrayList<>();
        PackageRelationshipCollection slidesPRC = null;
        try {
            slidesPRC = StrictOOXML.relationships(mainDocument, XSLFRelation.SLIDE.getRelation());
        } catch (InvalidFormatException e) {
            EmbeddedDocumentUtil.recordException(e, metadata, context);
        }
        if (slidesPRC == null || slidesPRC.size() == 0) {
            return slideRelationships;
        }
        Map<String, PackageRelationship> remaining = new LinkedHashMap<>();
        for (PackageRelationship rel : slidesPRC) {
            remaining.put(rel.getId(), rel);
        }
        SlideIdListHandler handler = new SlideIdListHandler();
        boolean parsed = false;
        try (InputStream stream = mainDocument.getInputStream()) {
            StrictOOXML.parseSAX(stream, handler, context);
            parsed = true;
        } catch (TikaException | SAXException | IOException e) {
            XMLParserLimitException.throwIfLimitReached(e);
            EmbeddedDocumentUtil.recordException(e, metadata, context);
        }
        for (String rId : handler.rIds) {
            PackageRelationship rel = remaining.remove(rId);
            if (rel != null) {
                slideRelationships.add(rel);
            }
        }
        if (parsed && !remaining.isEmpty()) {
            metadata.set(Office.NUM_UNLISTED_SLIDES, remaining.size());
        }
        slideRelationships.addAll(remaining.values());
        return slideRelationships;
    }

    private void loadCommentAuthors() throws XMLParserLimitException {
        loadCommentAuthors(XSLFRelation.COMMENT_AUTHORS.getRelation());
        loadCommentAuthors(MODERN_AUTHORS_RELATION);
    }

    private void loadCommentAuthors(String relation) throws XMLParserLimitException {
        PackageRelationshipCollection prc = null;
        try {
            prc = StrictOOXML.relationships(mainDocument, relation);
        } catch (InvalidFormatException e) {
            EmbeddedDocumentUtil.recordException(e, metadata, context);
        }
        if (prc == null || prc.size() == 0) {
            return;
        }

        for (int i = 0; i < prc.size(); i++) {
            PackagePart commentAuthorsPart = null;
            try {
                commentAuthorsPart = safeGetRelatedPart(mainDocument, prc.getRelationship(i));
            } catch (InvalidFormatException e) {
                EmbeddedDocumentUtil.recordException(e, metadata, context);
            }
            if (commentAuthorsPart == null) {
                continue;
            }
            try (InputStream stream = commentAuthorsPart.getInputStream()) {
                StrictOOXML.parseSAX(stream,
                        new XSLFCommentAuthorHandler(commentAuthors), context);

            } catch (TikaException | SAXException | IOException e) {
                XMLParserLimitException.throwIfLimitReached(e);
                EmbeddedDocumentUtil.recordException(e, metadata, context);
            }
        }

    }

    private void addCommentAuthorMetadata() {
        for (String name : commentAuthors.nameMap.values()) {
            if (name != null && !name.isBlank()) {
                metadata.add(Office.COMMENT_PERSONS, name);
            }
        }
    }

    /**
     * @return 1 if the slide is hidden, 0 otherwise
     */
    private int handleSlidePart(PackagePart slidePart, XHTMLContentHandler xhtml)
            throws IOException, SAXException {
        Map<String, String> linkedRelationships =
                loadLinkedRelationships(slidePart, false, metadata);

        int hidden = 0;
        xhtml.startElement("div", "class", "slide-content");
        OOXMLTikaBodyPartHandler bodyHandler = new OOXMLTikaBodyPartHandler(xhtml, metadata);
        try (InputStream stream = slidePart.getInputStream()) {
            OOXMLWordAndPowerPointTextHandler wordAndPPTHandler =
                    new OOXMLWordAndPowerPointTextHandler(bodyHandler, linkedRelationships);
            StrictOOXML.parseSAX(stream,
                    new EmbeddedContentHandler(wordAndPPTHandler), context);
            if (wordAndPPTHandler.isHiddenSlide()) {
                metadata.set(Office.HAS_HIDDEN_SLIDES, true);
                hidden = 1;
            }
            if (wordAndPPTHandler.hasAnimations()) {
                metadata.set(Office.HAS_ANIMATIONS, true);
            }
        } catch (SAXException e) {
            // Truncated/malformed slide XML can leave the body handler with
            // unclosed <p>, <td>, etc. on the wire. Close them before the
            // </div> below so subsequent slides -- and the outer </body> --
            // land in a balanced spot.
            WriteLimitReachedException.throwIfWriteLimitReached(e);
            XMLParserLimitException.throwIfLimitReached(e);
            EmbeddedDocumentUtil.recordException(e, metadata, context);
            bodyHandler.closeAnyPending();
        } catch (TikaException | IOException e) {
            EmbeddedDocumentUtil.recordException(e, metadata, context);
            bodyHandler.closeAnyPending();
        }

        xhtml.endElement("div");

        if (config.isIncludeSlideMasterContent()) {
            handleGeneralTextContainingPart(XSLFRelation.SLIDE_LAYOUT.getRelation(),
                    "slide-master-content", slidePart, metadata, new PlaceHolderSkipper(
                            new OOXMLWordAndPowerPointTextHandler(
                                    new OOXMLTikaBodyPartHandler(xhtml), linkedRelationships)));
        }
        if (config.isIncludeSlideNotes()) {
            handleGeneralTextContainingPart(XSLFRelation.NOTES.getRelation(), "slide-notes",
                    slidePart, metadata,
                    new OOXMLWordAndPowerPointTextHandler(new OOXMLTikaBodyPartHandler(xhtml),
                            linkedRelationships));
            if (config.isIncludeSlideMasterContent()) {
                handleGeneralTextContainingPart(XSLFRelation.NOTES_MASTER.getRelation(),
                        "slide-notes-master", slidePart, metadata,
                        new OOXMLWordAndPowerPointTextHandler(new OOXMLTikaBodyPartHandler(xhtml),
                                linkedRelationships));

            }
        }
        handleGeneralTextContainingPart(XSLFRelation.COMMENTS.getRelation(), null, slidePart,
                metadata, new XSLFCommentsHandler(xhtml, commentAuthors));
        handleGeneralTextContainingPart(MODERN_COMMENTS_RELATION, null, slidePart,
                metadata, new XSLFModernCommentsHandler(xhtml, commentAuthors));

        handleGeneralTextContainingPart(AbstractOOXMLExtractor.RELATION_DIAGRAM_DATA,
                "diagram-data", slidePart, metadata,
                new OOXMLWordAndPowerPointTextHandler(new OOXMLTikaBodyPartHandler(xhtml),
                        linkedRelationships));

        handleGeneralTextContainingPart(XSLFRelation.CHART.getRelation(), "chart", slidePart,
                metadata, new OOXMLWordAndPowerPointTextHandler(new OOXMLTikaBodyPartHandler(xhtml),
                        linkedRelationships));
        return hidden;
    }

    /**
     * In PowerPoint files, slides have things embedded in them,
     * and slide drawings which have the images
     */
    @Override
    protected List<PackagePart> getMainDocumentParts() throws TikaException {
        List<PackagePart> parts = new ArrayList<>();
        //TODO: consider: getPackage().getPartsByName(Pattern.compile("/ppt/embeddings/.*?
        //TODO: consider: getPackage().getPartsByName(Pattern.compile("/ppt/media/.*?
        List<PackageRelationship> slideRels;
        try {
            slideRels = getSlideRelationships();
        } catch (XMLParserLimitException e) {
            throw new TikaException("XML parser limit reached in the presentation part", e);
        }
        for (int i = 0; i < slideRels.size(); i++) {
            PackagePart slidePart = null;
            try {
                slidePart = safeGetRelatedPart(mainDocument, slideRels.get(i));
            } catch (InvalidFormatException e) {
                EmbeddedDocumentUtil.recordException(e, metadata, context);
            }
            recordPicturePageRefs(slidePart, i + 1);
            addSlideParts(slidePart, parts);
        }

        parts.add(mainDocument);
        for (String rel : new String[]{XSLFRelation.SLIDE_MASTER.getRelation(), HANDOUT_MASTER}) {

            PackageRelationshipCollection prc = null;
            try {
                prc = StrictOOXML.relationships(mainDocument, rel);
            } catch (InvalidFormatException e) {
                EmbeddedDocumentUtil.recordException(e, metadata, context);
            }
            if (prc != null) {
                for (int i = 0; i < prc.size(); i++) {
                    PackagePart pp = null;
                    try {
                        pp = safeGetRelatedPart(mainDocument, prc.getRelationship(i));
                    } catch (InvalidFormatException e) {
                        EmbeddedDocumentUtil.recordException(e, metadata, context);
                    }
                    if (pp != null) {
                        parts.add(pp);
                    }
                }
            }
        }

        return parts;
    }

    /**
     * Records every image relationship of {@code slidePart} against the
     * given 1-based {@code slideNumber}.  Called once per slide during the
     * pre-pass in {@link #getMainDocumentParts()}.  When the same image is
     * referenced from multiple slides, both slide numbers end up in the
     * set so {@link org.apache.tika.metadata.TikaPagedText#PAGE_NUMBERS}
     * ends up multi-valued.  Keyed by absolute part name (e.g.
     * {@code /ppt/media/image1.png}) so the lookup matches what
     * {@link AbstractOOXMLExtractor#applyEmbeddedAnchorMetadata} sees
     * &mdash; relative target URIs from different sources can clash and
     * are not stable lookup keys.
     */
    private void recordPicturePageRefs(PackagePart slidePart, int slideNumber) {
        if (slidePart == null) {
            return;
        }
        PackageRelationshipCollection prc;
        try {
            prc = StrictOOXML.relationships(slidePart, PackageRelationshipTypes.IMAGE_PART);
        } catch (InvalidFormatException e) {
            EmbeddedDocumentUtil.recordException(e, metadata, context);
            return;
        }
        if (prc == null) {
            return;
        }
        for (PackageRelationship rel : prc) {
            if (rel.getTargetMode() != TargetMode.INTERNAL) {
                continue;
            }
            PackagePart imagePart;
            try {
                imagePart = slidePart.getRelatedPart(rel);
            } catch (InvalidFormatException | IllegalArgumentException e) {
                EmbeddedDocumentUtil.recordException(e, metadata, context);
                continue;
            }
            if (imagePart == null) {
                continue;
            }
            picturePages
                    .computeIfAbsent(imagePart.getPartName().getName(),
                            k -> new LinkedHashSet<>())
                    .add(slideNumber);
        }
    }

    @Override
    protected void applyEmbeddedAnchorMetadata(PackagePart part, Metadata metadata) {
        // Pre-pass keys by absolute part name (canonical zip path).
        PageAnchoring.applyPageMetadata(metadata,
                picturePages.get(part.getPartName().getName()));
    }

    private void addSlideParts(PackagePart slidePart, List<PackagePart> parts) {
        if (slidePart == null) {
            return;
        }
        for (String relation : new String[]{XSLFRelation.VML_DRAWING.getRelation(),
                XSLFRelation.SLIDE_LAYOUT.getRelation(), XSLFRelation.NOTES_MASTER.getRelation(),
                XSLFRelation.NOTES.getRelation(), XSLFRelation.CHART.getRelation(),
                XSLFRelation.DIAGRAM_DRAWING.getRelation()}) {
            PackageRelationshipCollection prc = null;
            try {
                prc = StrictOOXML.relationships(slidePart, relation);
            } catch (InvalidFormatException e) {
                EmbeddedDocumentUtil.recordException(e, metadata, context);
            }
            if (prc != null) {
                for (PackageRelationship packageRelationship : prc) {
                    if (packageRelationship.getTargetMode() == TargetMode.INTERNAL) {
                        PackagePartName relName = null;
                        try {
                            relName = PackagingURIHelper
                                    .createPartName(packageRelationship.getTargetURI());
                        } catch (InvalidFormatException e) {
                            EmbeddedDocumentUtil.recordException(e, metadata, context);
                        }
                        if (relName != null) {
                            parts.add(packageRelationship.getPackage().getPart(relName));
                        }
                    }
                }
            }
        }
        //and slide of course
        parts.add(slidePart);

    }

    /** Collects the relationship ids of {@code p:sldIdLst/p:sldId} in document order. */
    private static class SlideIdListHandler extends DefaultHandler {
        private final List<String> rIds = new ArrayList<>();

        @Override
        public void startElement(String uri, String localName, String qName, Attributes atts) {
            if (!"sldId".equals(localName)) {
                return;
            }
            // r:id; the unqualified id attribute is the numeric slide id
            for (int i = 0; i < atts.getLength(); i++) {
                if ("id".equals(atts.getLocalName(i)) && !atts.getURI(i).isEmpty()) {
                    rIds.add(atts.getValue(i));
                    return;
                }
            }
        }
    }
}
