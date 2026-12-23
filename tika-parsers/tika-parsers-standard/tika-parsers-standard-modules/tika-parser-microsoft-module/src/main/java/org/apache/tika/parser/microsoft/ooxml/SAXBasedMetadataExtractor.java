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

import java.io.InputStream;
import java.math.BigDecimal;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.format.DateTimeParseException;
import java.util.Date;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

import org.apache.poi.openxml4j.opc.OPCPackage;
import org.apache.poi.openxml4j.opc.PackagePart;
import org.apache.poi.openxml4j.opc.PackageProperties;
import org.apache.poi.openxml4j.opc.PackageRelationship;
import org.apache.poi.openxml4j.opc.PackageRelationshipCollection;
import org.xml.sax.Attributes;
import org.xml.sax.helpers.DefaultHandler;

import org.apache.tika.exception.TikaException;
import org.apache.tika.exception.XMLParserLimitException;
import org.apache.tika.metadata.DublinCore;
import org.apache.tika.metadata.Metadata;
import org.apache.tika.metadata.Office;
import org.apache.tika.metadata.OfficeOpenXMLCore;
import org.apache.tika.metadata.OfficeOpenXMLExtended;
import org.apache.tika.metadata.PagedText;
import org.apache.tika.metadata.Property;
import org.apache.tika.metadata.TikaCoreProperties;
import org.apache.tika.parser.ParseContext;
import org.apache.tika.parser.microsoft.SummaryExtractor;

/**
 * SAX-based metadata extractor for OOXML documents that reads document properties
 * directly from the OPC package without needing POIXMLProperties or ooxml-lite schemas.
 * <p>
 * Core properties are read from {@link PackagePropertiesPart} (OPC level).
 * Extended properties (app.xml) and custom properties (custom.xml) are parsed with SAX.
 */
class SAXBasedMetadataExtractor extends MetadataExtractor {

    private static final String EXTENDED_PROPERTIES_REL =
            "http://schemas.openxmlformats.org/officeDocument/2006/relationships/extended-properties";
    private static final String CUSTOM_PROPERTIES_REL =
            "http://schemas.openxmlformats.org/officeDocument/2006/relationships/custom-properties";

    /**
     * Hard cap on the accumulated text-content of a single property element.
     * Real OOXML property values are at most a few hundred bytes; anything beyond
     * this is either corruption or an attacker trying to drive memory or CPU
     * pressure (cf. the {@code <vt:decimal>} BigDecimal DoS where a 1M-digit
     * literal compresses ~1000:1 in deflate). 64 KB leaves headroom for any
     * legitimate value while bounding the slow-path inputs decisively.
     */
    static final int MAX_TEXT_BUFFER_LENGTH = 64 * 1024;

    /**
     * Hard cap on the {@code <vt:decimal>} text length passed to
     * {@link BigDecimal#BigDecimal(String)}. JDK 17's parser is O(n²) in the
     * digit count, so even a 64 KB string costs noticeable CPU. Real-world
     * decimal values fit in well under 50 digits; 256 is generous.
     */
    static final int MAX_DECIMAL_LENGTH = 256;

    private final OPCPackage opcPackage;
    private final ParseContext parseContext;

    SAXBasedMetadataExtractor(OPCPackage opcPackage, ParseContext parseContext) {
        this.opcPackage = opcPackage;
        this.parseContext = parseContext;
    }

    @Override
    public void extract(Metadata metadata) throws TikaException {
        extractCoreProperties(metadata);
        extractExtendedProperties(metadata);
        extractCustomProperties(metadata);
    }

    private void extractCoreProperties(Metadata metadata) {
        try {
            PackageProperties props = opcPackage.getPackageProperties();
            if (props == null) {
                return;
            }
            setProperty(metadata, OfficeOpenXMLCore.CATEGORY, props.getCategoryProperty());
            setProperty(metadata, OfficeOpenXMLCore.CONTENT_STATUS,
                    props.getContentStatusProperty());
            setProperty(metadata, TikaCoreProperties.CREATED, props.getCreatedProperty());
            addMultiProperty(metadata, TikaCoreProperties.CREATOR, props.getCreatorProperty());
            setProperty(metadata, TikaCoreProperties.DESCRIPTION,
                    props.getDescriptionProperty());
            setProperty(metadata, TikaCoreProperties.IDENTIFIER, props.getIdentifierProperty());
            addProperty(metadata, DublinCore.SUBJECT, props.getSubjectProperty());
            addProperty(metadata, Office.KEYWORDS, props.getKeywordsProperty());
            setProperty(metadata, TikaCoreProperties.LANGUAGE, props.getLanguageProperty());
            setProperty(metadata, TikaCoreProperties.MODIFIER,
                    props.getLastModifiedByProperty());
            setProperty(metadata, TikaCoreProperties.PRINT_DATE,
                    props.getLastPrintedProperty());
            setProperty(metadata, TikaCoreProperties.MODIFIED, props.getModifiedProperty());
            setProperty(metadata, OfficeOpenXMLCore.REVISION, props.getRevisionProperty());
            setProperty(metadata, TikaCoreProperties.TITLE, props.getTitleProperty());
            setProperty(metadata, OfficeOpenXMLCore.VERSION, props.getVersionProperty());
        } catch (Exception e) {
            //swallow
        }
    }

    private void extractExtendedProperties(Metadata metadata) throws TikaException {
        try {
            PackagePart extPart = getRelatedPart(EXTENDED_PROPERTIES_REL);
            if (extPart == null) {
                return;
            }
            ExtendedPropertiesHandler handler = new ExtendedPropertiesHandler();
            try (InputStream is = extPart.getInputStream()) {
                StrictOOXML.parseSAX(is, handler, parseContext);
            }
            handler.applyTo(metadata);
        } catch (Exception e) {
            failOnLimit(e);
        }
    }

    private void extractCustomProperties(Metadata metadata) throws TikaException {
        try {
            PackagePart custPart = getRelatedPart(CUSTOM_PROPERTIES_REL);
            if (custPart == null) {
                return;
            }
            CustomPropertiesHandler handler = new CustomPropertiesHandler();
            try (InputStream is = custPart.getInputStream()) {
                StrictOOXML.parseSAX(is, handler, parseContext);
            }
            handler.applyTo(metadata);
        } catch (Exception e) {
            failOnLimit(e);
        }
    }

    // anything else is swallowed: the properties are optional
    private static void failOnLimit(Exception e) throws TikaException {
        try {
            XMLParserLimitException.throwIfLimitReached(e);
        } catch (XMLParserLimitException limit) {
            throw new TikaException("XML parser limit reached in the document properties", limit);
        }
    }

    private PackagePart getRelatedPart(String relationshipType) {
        try {
            PackageRelationshipCollection rels =
                    StrictOOXML.relationships(opcPackage, relationshipType);
            if (rels == null || rels.size() == 0) {
                return null;
            }
            PackageRelationship rel = rels.getRelationship(0);
            if (rel == null) {
                return null;
            }
            return opcPackage.getPart(rel);
        } catch (Exception e) {
            return null;
        }
    }

    private <T> void setProperty(Metadata metadata, Property property,
                                 Optional<T> optionalValue) {
        if (!optionalValue.isPresent()) {
            return;
        }
        T value = optionalValue.get();
        if (value instanceof Date) {
            metadata.set(property, (Date) value);
        } else if (value instanceof String) {
            metadata.set(property, (String) value);
        } else if (value instanceof Integer) {
            metadata.set(property, (Integer) value);
        } else if (value instanceof Double) {
            metadata.set(property, (Double) value);
        }
    }

    private <T> void addProperty(Metadata metadata, Property property,
                                 Optional<T> optionalValue) {
        if (!optionalValue.isPresent()) {
            return;
        }
        T value = optionalValue.get();
        if (value instanceof String) {
            metadata.add(property, (String) value);
        }
    }

    private void addMultiProperty(Metadata metadata, Property property,
                                  Optional<String> value) {
        if (!value.isPresent()) {
            return;
        }
        SummaryExtractor.addMulti(metadata, property, value.get());
    }

    /**
     * Append SAX {@code characters()} content to {@code buf}, but stop accepting
     * once {@link #MAX_TEXT_BUFFER_LENGTH} is reached. Excess characters are
     * silently dropped; truncated values still flow through downstream parsing
     * (which will either accept the prefix or reject it as a NumberFormatException).
     */
    static void appendCapped(StringBuilder buf, char[] ch, int start, int length) {
        if (buf.length() >= MAX_TEXT_BUFFER_LENGTH) {
            return;
        }
        int remaining = MAX_TEXT_BUFFER_LENGTH - buf.length();
        buf.append(ch, start, Math.min(length, remaining));
    }

    /**
     * SAX handler for docProps/app.xml (extended properties).
     */
    static class ExtendedPropertiesHandler extends DefaultHandler {

        private String application;
        private String appVersion;
        private String company;
        private String manager;
        private String notes;
        private String presentationFormat;
        private String template;
        private int totalTime;
        private int docSecurity;
        private int pages;
        private int slides;
        private int paragraphs;
        private int lines;
        private int words;
        private int characters;
        private int charactersWithSpaces;

        private String currentElement;
        private final StringBuilder textBuffer = new StringBuilder();

        @Override
        public void startElement(String uri, String localName, String qName, Attributes atts) {
            currentElement = localName;
            textBuffer.setLength(0);
        }

        @Override
        public void characters(char[] ch, int start, int length) {
            appendCapped(textBuffer, ch, start, length);
        }

        @Override
        public void endElement(String uri, String localName, String qName) {
            if (!localName.equals(currentElement)) {
                return;
            }
            String val = textBuffer.toString().trim();
            if (val.isEmpty()) {
                currentElement = null;
                return;
            }
            switch (localName) {
                case "Application":
                    application = val;
                    break;
                case "AppVersion":
                    appVersion = val;
                    break;
                case "Company":
                    company = val;
                    break;
                case "Manager":
                    manager = val;
                    break;
                case "Notes":
                    notes = val;
                    break;
                case "PresentationFormat":
                    presentationFormat = val;
                    break;
                case "Template":
                    template = val;
                    break;
                case "TotalTime":
                    totalTime = safeParseInt(val);
                    break;
                case "DocSecurity":
                    docSecurity = safeParseInt(val);
                    break;
                case "Pages":
                    pages = safeParseInt(val);
                    break;
                case "Slides":
                    slides = safeParseInt(val);
                    break;
                case "Paragraphs":
                    paragraphs = safeParseInt(val);
                    break;
                case "Lines":
                    lines = safeParseInt(val);
                    break;
                case "Words":
                    words = safeParseInt(val);
                    break;
                case "Characters":
                    characters = safeParseInt(val);
                    break;
                case "CharactersWithSpaces":
                    charactersWithSpaces = safeParseInt(val);
                    break;
                default:
                    break;
            }
            currentElement = null;
        }

        private int safeParseInt(String val) {
            try {
                // Handle unsigned int overflow (TIKA-2055)
                long l = Long.parseLong(val);
                if (l > Integer.MAX_VALUE || l < 0) {
                    return 0;
                }
                return (int) l;
            } catch (NumberFormatException e) {
                return 0;
            }
        }

        void applyTo(Metadata metadata) {
            setIfNotNull(metadata, OfficeOpenXMLExtended.APPLICATION, application);
            setIfNotNull(metadata, OfficeOpenXMLExtended.APP_VERSION, appVersion);
            setIfNotNull(metadata, TikaCoreProperties.PUBLISHER, company);
            setIfNotNull(metadata, OfficeOpenXMLExtended.COMPANY, company);
            if (manager != null) {
                SummaryExtractor.addMulti(metadata, OfficeOpenXMLExtended.MANAGER, manager);
            }
            setIfNotNull(metadata, OfficeOpenXMLExtended.NOTES, notes);
            setIfNotNull(metadata, OfficeOpenXMLExtended.PRESENTATION_FORMAT, presentationFormat);
            setIfNotNull(metadata, OfficeOpenXMLExtended.TEMPLATE, template);
            setIfPositive(metadata, OfficeOpenXMLExtended.TOTAL_TIME, totalTime);
            setIfPositive(metadata, OfficeOpenXMLExtended.DOC_SECURITY, docSecurity);
            metadata.set(OfficeOpenXMLExtended.DOC_SECURITY_STRING,
                    getDocSecurityString(docSecurity));

            if (pages > 0) {
                metadata.set(PagedText.N_PAGES, pages);
            } else if (slides > 0) {
                metadata.set(PagedText.N_PAGES, slides);
            }

            setIfPositive(metadata, Office.PAGE_COUNT, pages);
            setIfPositive(metadata, Office.SLIDE_COUNT, slides);
            setIfPositive(metadata, Office.PARAGRAPH_COUNT, paragraphs);
            setIfPositive(metadata, Office.LINE_COUNT, lines);
            setIfPositive(metadata, Office.WORD_COUNT, words);
            setIfPositive(metadata, Office.CHARACTER_COUNT, characters);
            setIfPositive(metadata, Office.CHARACTER_COUNT_WITH_SPACES, charactersWithSpaces);
        }

        private void setIfNotNull(Metadata metadata, Property property, String value) {
            if (value != null) {
                metadata.set(property, value);
            }
        }

        private void setIfPositive(Metadata metadata, Property property, int value) {
            if (value > 0) {
                metadata.set(property, value);
            }
        }

        private String getDocSecurityString(int flag) {
            switch (flag) {
                case 0:
                    return OfficeOpenXMLExtended.SECURITY_NONE;
                case 1:
                    return OfficeOpenXMLExtended.SECURITY_PASSWORD_PROTECTED;
                case 2:
                    return OfficeOpenXMLExtended.SECURITY_READ_ONLY_RECOMMENDED;
                case 4:
                    return OfficeOpenXMLExtended.SECURITY_READ_ONLY_ENFORCED;
                case 8:
                    return OfficeOpenXMLExtended.SECURITY_LOCKED_FOR_ANNOTATIONS;
                default:
                    return OfficeOpenXMLExtended.SECURITY_UNKNOWN;
            }
        }
    }

    /**
     * SAX handler for docProps/custom.xml (custom properties).
     */
    static class CustomPropertiesHandler extends DefaultHandler {

        private static final String VT_NS =
                "http://schemas.openxmlformats.org/officeDocument/2006/docPropsVTypes";

        //plain name->value staging, not Metadata/Property: names are document-controlled,
        //so applyTo() writes via the KeyPrefix route, never registering a Property
        private final Map<String, String> customValues = new LinkedHashMap<>();
        private final Set<String> dateValueNames = new HashSet<>();
        private String currentPropertyName;
        private String currentValueType;
        private final StringBuilder textBuffer = new StringBuilder();

        @Override
        public void startElement(String uri, String localName, String qName, Attributes atts) {
            if ("property".equals(localName)) {
                currentPropertyName = atts.getValue("name");
                currentValueType = null;
            } else if (VT_NS.equals(uri) && currentPropertyName != null
                    && currentValueType == null) {
                // First vt: child under <property> wins. The == null guard keeps
                // <vt:vector>/<vt:array> containers latched as the type so their
                // inner children (vt:lpstr, vt:i4, ...) don't get re-emitted as
                // a scalar custom property. The container itself falls through
                // the endElement switch's default branch (no emit), matching the
                // prior POI path that explicitly skipped vector/array.
                currentValueType = localName;
                textBuffer.setLength(0);
            }
        }

        @Override
        public void characters(char[] ch, int start, int length) {
            appendCapped(textBuffer, ch, start, length);
        }

        @Override
        public void endElement(String uri, String localName, String qName) {
            if (VT_NS.equals(uri) && currentValueType != null &&
                    localName.equals(currentValueType) && currentPropertyName != null) {
                // Legacy POI's typed accessors (getLpwstr/getLpstr/getBstr) returned
                // the raw element text, while numeric/date/bool accessors yielded
                // already-normalized forms. Mirror that here: keep whitespace in
                // strings, work with the trimmed form everywhere else.
                String raw = textBuffer.toString();
                String trimmed = raw.trim();
                switch (currentValueType) {
                    case "lpwstr":
                    case "lpstr":
                    case "bstr":
                        customValues.put(currentPropertyName, raw);
                        break;
                    case "filetime":
                    case "date":
                        dateValueNames.add(currentPropertyName);
                        customValues.put(currentPropertyName, trimmed);
                        break;
                    case "bool":
                        // xs:boolean lexical space is {true,false,1,0}. Legacy POI
                        // routed through Boolean.toString(getBool()) so consumers
                        // doing "true".equals(...) never saw the 1/0 form. Anything
                        // outside the lexical space is dropped, not stored verbatim.
                        if ("1".equals(trimmed) || "true".equals(trimmed)) {
                            customValues.put(currentPropertyName, "true");
                        } else if ("0".equals(trimmed) || "false".equals(trimmed)) {
                            customValues.put(currentPropertyName, "false");
                        }
                        break;
                    case "i1":
                    case "i2":
                    case "i4":
                    case "int":
                    case "ui1":
                    case "ui2":
                        customValues.put(currentPropertyName, trimmed);
                        break;
                    case "i8":
                    case "ui4":
                    case "ui8":
                    case "uint":
                        customValues.put(currentPropertyName, trimmed);
                        break;
                    case "r4":
                    case "r8":
                        customValues.put(currentPropertyName, trimmed);
                        break;
                    case "decimal":
                        // BigDecimal(String) is O(n²) on JDK 17; cap the input
                        // length to keep an attacker-controlled <vt:decimal>
                        // from burning CPU. Real values are < 50 chars; 256 is
                        // generous. See ooxml-bigdecimal-dos.
                        if (trimmed.length() > MAX_DECIMAL_LENGTH) {
                            break;
                        }
                        try {
                            BigDecimal d = new BigDecimal(trimmed);
                            customValues.put(currentPropertyName, d.toPlainString());
                        } catch (NumberFormatException e) {
                            //swallow
                        }
                        break;
                    default:
                        break;
                }
                currentValueType = null;
            } else if ("property".equals(localName)) {
                currentPropertyName = null;
                // Defensive: if a malformed custom.xml left a vt: container open
                // (e.g. <vt:vector> without a matching close before </property>),
                // make sure the next property doesn't inherit it.
                currentValueType = null;
            }
        }

        void applyTo(Metadata metadata) {
            for (Map.Entry<String, String> entry : customValues.entrySet()) {
                String name = entry.getKey();
                if (dateValueNames.contains(name)) {
                    Instant instant = null;
                    try {
                        instant = OffsetDateTime.parse(entry.getValue()).toInstant();
                    } catch (DateTimeParseException e) {
                        //fall through: keep the raw text
                    }
                    if (instant == null) {
                        metadata.add(Office.USER_DEFINED, name, entry.getValue());
                    } else {
                        metadata.add(Office.USER_DEFINED, name, instant);
                    }
                } else {
                    metadata.add(Office.USER_DEFINED, name, entry.getValue());
                }
            }
        }
    }
}
