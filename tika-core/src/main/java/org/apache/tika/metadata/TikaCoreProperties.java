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
package org.apache.tika.metadata;

import org.apache.tika.utils.StringUtils;

/**
 * Contains a core set of basic Tika metadata properties, which all parsers
 * will attempt to supply (where the file format permits). These are all
 * defined in terms of other standard namespaces.
 * <p>
 * Users of Tika who wish to have consistent metadata across file formats
 * can make use of these Properties, knowing that where present they will
 * have consistent semantic meaning between different file formats. (No
 * matter if one file format calls it Title, another Long-Title and another
 * Long-Name, if they all mean the same thing as defined by
 * {@link DublinCore#TITLE} then they will all be present as such)
 * <p>
 * For now, most of these properties are composite ones including the deprecated
 * non-prefixed String properties from the Metadata class. In Tika 2.0, most
 * of these will revert back to simple assignments.
 *
 * @since Apache Tika 1.2
 */
@SuppressWarnings("deprecation")
public interface TikaCoreProperties {

    /**
     * The common delimiter used between the namespace abbreviation and the property name
     */
    String NAMESPACE_PREFIX_DELIMITER = ":";

    /**
     * Prefix for the Tika-native metadata namespace: keys that Tika itself asserts about
     * the parse (not values copied out of the document). These keys are owned, normalized
     * to kebab-case, and trusted; a file-controlled key can never enter this namespace via a
     * String write (see {@link ReservedNamespaces} and the guard in {@code Metadata}).
     * <p>
     * Renamed from {@code X-TIKA:} to {@code tk:} in 4.0.0; see {@link #LEGACY_TIKA_META_PREFIX}.
     */
    String TIKA_META_PREFIX = "tk" + NAMESPACE_PREFIX_DELIMITER;

    /**
     * The pre-4.0.0 Tika-native prefix. Retained only so the reserved-key guard keeps rejecting
     * forged {@code X-TIKA:} keys during the 4.x window; Tika no longer writes it. Consumers must
     * migrate to {@link #TIKA_META_PREFIX} ({@code tk:}) — see the 3.x-to-4.x metadata key table.
     */
    String LEGACY_TIKA_META_PREFIX = "X-TIKA" + NAMESPACE_PREFIX_DELIMITER;

    /**
     * Template factory for digest keys: {@code tk:digest:<suffix>}, e.g.
     * {@code tk:digest:SHA-256} or {@code tk:digest:SHA-256:BASE32} (algorithm[:encoding],
     * config-supplied by a {@code Digester}, never document-derived). Validates only that
     * {@code suffix} is non-empty and contains no whitespace — the shape constraint is
     * hygiene, not security, since the input is trusted config.
     *
     * @since Apache Tika 4.0.0
     */
    static Property digestProperty(String suffix) {
        if (StringUtils.isBlank(suffix)) {
            throw new IllegalArgumentException("digest suffix must not be blank");
        }
        for (int i = 0; i < suffix.length(); i++) {
            if (Character.isWhitespace(suffix.charAt(i))) {
                throw new IllegalArgumentException(
                        "digest suffix must not contain whitespace: '" + suffix + "'");
            }
        }
        return Property.reservedInternalText(
                TIKA_META_PREFIX + "digest" + NAMESPACE_PREFIX_DELIMITER + suffix);
    }

    Property EMBEDDED_DEPTH = Property.reservedInternalInteger(TIKA_META_PREFIX + "embedded-depth");

    /**
     * This tracks the embedded file paths based on the name of embedded files
     * where available.
     * <p/>
     * This field should be treated with great care and should NOT
     * be used for creating a directory structure to write out attachments
     * because: there may be path collisions or illegal characters or other mayhem.
     * <p/>
     * For a more robust path, see {@link TikaCoreProperties#EMBEDDED_ID_PATH}.
     */
    Property EMBEDDED_RESOURCE_PATH =
            Property.reservedInternalText(TIKA_META_PREFIX + "embedded-resource-path");


    /**
     * This is calculated in {@link org.apache.tika.sax.RecursiveParserWrapperHandler}.
     * It differs from {@link TikaCoreProperties#EMBEDDED_RESOURCE_PATH} in that
     * it is calculated at the end of the full parse of a file. {@link TikaCoreProperties#EMBEDDED_RESOURCE_PATH}
     * is calculated during the parse, and, for some parsers, an embedded file's name isn't known until
     * after its child files have been parsed.
     * <p/>
     * Note that the unknown file count may differ between {@link TikaCoreProperties#EMBEDDED_RESOURCE_PATH}
     * because there should be fewer unknown files when this is calculated. More simply,
     * there is no connection between "embedded-1" in this field and "embedded-1" in
     * {@link TikaCoreProperties#EMBEDDED_RESOURCE_PATH}.
     * <p/>
     * This field should be treated with great care and should NOT
     * be used for creating a directory structure to write out attachments
     * because: there may be path collisions or illegal characters or other mayhem.
     * <p/>
     *
     * For a more robust path, see {@link TikaCoreProperties#EMBEDDED_ID_PATH}.
     */
    Property FINAL_EMBEDDED_RESOURCE_PATH =
            Property.reservedInternalText(TIKA_META_PREFIX + "final-embedded-resource-path");

    /**
     * This tracks the embedded file paths based on the embedded file's
     * {@link TikaCoreProperties#EMBEDDED_ID}.
     */
    Property EMBEDDED_ID_PATH =
            Property.reservedInternalText(TIKA_META_PREFIX + "embedded-id-path");

    /**
     * This is a 1-index counter for embedded files, used by the RecursiveParserWrapper
     */
    Property EMBEDDED_ID =
            Property.reservedInternalInteger(TIKA_META_PREFIX + "embedded-id");

    Property PARSE_TIME_MILLIS = Property.reservedInternalText(TIKA_META_PREFIX + "parse-time-millis");

    /**
     * The handler type used to produce {@link #TIKA_CONTENT}.
     * Value is the {@link org.apache.tika.sax.BasicContentHandlerFactory.HANDLER_TYPE}
     * enum name (e.g. {@code TEXT}, {@code MARKDOWN}, {@code HTML}, {@code XML}).
     */
    Property TIKA_CONTENT_HANDLER_TYPE =
            Property.reservedInternalText(TIKA_META_PREFIX + "content-handler-type");
    Property TIKA_CONTENT = Property.reservedInternalText(TIKA_META_PREFIX + "content");

    /**
     * JSON array of chunks (text segments with optional embedding vectors and locators).
     * Used by inference parsers and metadata filters to attach chunked representations
     * of document content for downstream indexing and semantic search.
     */
    Property TIKA_CHUNKS = Property.reservedInternalJson("tk:chunks");

    /**
     * Doubts a text recognizer has about the text it returned, which is never altered or dropped.
     * Codes are short and tool-neutral: {@code truncated}, {@code repetition}, {@code empty},
     * and {@code skipped:<reason>} for an input it did not read. On a
     * document, the union over the pages or images it had recognized.
     */
    Property OCR_WARNINGS = Property.reservedInternalTextBag(TIKA_META_PREFIX + "ocr-warnings");

    /**
     * What a text recognizer made of each region it found words in: a JSON array with, per
     * region, its {@code locators} as in {@link #TIKA_CHUNKS} (the page; for the image a
     * region came from, its {@code tk:embedded-id-path}), the {@code words} the recognizer
     * gave a confidence, its {@code mean_confidence} in them, 0 to 1 and weighted by word
     * length, and the {@code low_confidence_ratio}, the share of them under 0.5. A
     * recognizer's own certainty: not accuracy, and not comparable between recognizers.
     */
    Property OCR_REGIONS = Property.reservedInternalJson(TIKA_META_PREFIX + "ocr-regions");

    /**
     * The words of all of a document's {@link #OCR_REGIONS}.
     */
    Property OCR_WORD_COUNT = Property.reservedInternalInteger(TIKA_META_PREFIX + "ocr-word-count");

    /**
     * The mean confidence over a document's {@link #OCR_REGIONS}, weighted by their words.
     */
    Property OCR_MEAN_CONFIDENCE =
            Property.reservedInternalReal(TIKA_META_PREFIX + "ocr-mean-confidence");

    /**
     * The inference inputs a parser released for this document (TEXT, PAGES, ...), written
     * only when they differ from the default of its text. The TEXT stage skips a document
     * whose list lacks TEXT, so a PDF released as pages is not embedded twice.
     */
    Property INFERENCE_RELEASED =
            Property.reservedInternalTextBag(TIKA_META_PREFIX + "inference-released");
    /**
     * Use this to store parse exception information in the Metadata object.
     */
    String TIKA_META_EXCEPTION_PREFIX = TIKA_META_PREFIX + "exception" + NAMESPACE_PREFIX_DELIMITER;

    /**
     * Use this to store warnings that happened during the parse.
     */
    String TIKA_META_WARN_PREFIX = TIKA_META_PREFIX + "warn" + NAMESPACE_PREFIX_DELIMITER;

    //exception in main file
    Property CONTAINER_EXCEPTION =
            Property.reservedInternalText(TIKA_META_EXCEPTION_PREFIX + "container-exception");

    //exception in an embedded file
    Property EMBEDDED_EXCEPTION =
            Property.reservedInternalTextBag(TIKA_META_EXCEPTION_PREFIX + "embedded-exception");

    //exception handling the raw bytes of an embedded file by an EmbeddedDocumentByteStore
    Property EMBEDDED_BYTES_EXCEPTION =
            Property.reservedInternalTextBag(TIKA_META_EXCEPTION_PREFIX + "embedded-bytes-exception");

    //warning while parsing in an embedded file
    Property EMBEDDED_WARNING =
            Property.reservedInternalTextBag(TIKA_META_EXCEPTION_PREFIX + "embedded-warning");

    /**
     * Identifies the embedded {@link org.apache.tika.parser.Parser} that produced
     * {@link #EMBEDDED_EXCEPTION}, when known.
     */
    Property EMBEDDED_PARSER =
            Property.reservedInternalText(TIKA_META_EXCEPTION_PREFIX + "embedded-parser");

    Property WRITE_LIMIT_REACHED =
            Property.reservedInternalBoolean(TIKA_META_EXCEPTION_PREFIX + "write-limit-reached");

    Property EMBEDDED_RESOURCE_LIMIT_REACHED =
            Property.reservedInternalBoolean(TIKA_META_EXCEPTION_PREFIX + "embedded-resource-limit-reached");

    Property EMBEDDED_DEPTH_LIMIT_REACHED =
            Property.reservedInternalBoolean(TIKA_META_EXCEPTION_PREFIX + "embedded-depth-limit-reached");

    /**
     * External DTDs and entities this document's XML referenced, by system id (public id
     * when there is none). Tika never resolves them; this records what the document would
     * have fetched. At most {@link org.apache.tika.parser.ParseRecord#MAX_EXTERNAL_REFERENCES}
     * are listed; {@link #XML_EXTERNAL_REFERENCE_COUNT} is the full count. XML that a
     * third-party library parses with its own parser (OOXML package parts, plists, feeds) is
     * not seen.
     */
    Property XML_EXTERNAL_REFERENCE =
            Property.reservedInternalTextBag(TIKA_META_PREFIX + "xml-external-reference");

    Property XML_EXTERNAL_REFERENCE_COUNT =
            Property.reservedInternalInteger(TIKA_META_PREFIX + "xml-external-reference-count");

    //on the container: an embedded document recorded an XML_EXTERNAL_REFERENCE
    Property XML_EXTERNAL_REFERENCE_EMBEDDED =
            Property.reservedInternalBoolean(TIKA_META_PREFIX + "xml-external-reference-embedded");

    //total timeout exhausted mid-parse; remaining embedded docs were skipped, not attempted
    Property TASK_DEADLINE_REACHED =
            Property.reservedInternalBoolean(TIKA_META_EXCEPTION_PREFIX + "task-deadline-reached");

    /**
     * Use this to store exceptions caught during a parse that are
     * non-fatal, e.g. if a parser is in lenient mode and more
     * content can be extracted if we ignore an exception thrown by
     * a dependency.
     */
    Property TIKA_META_EXCEPTION_WARNING =
            Property.reservedInternalTextBag(TIKA_META_EXCEPTION_PREFIX + "warn");

    /**
     * This means that metadata keys or metadata values were truncated.
     * If there is an "include" filter, this should not be set if
     * a field is not in the "include" set.
     */
    Property TRUNCATED_METADATA =
            Property.reservedInternalBoolean(TIKA_META_WARN_PREFIX + "truncated-metadata");

    /**
     * This indicates that only a portion of the file content was provided for detection.
     * Detectors should check this flag and may adjust their behavior accordingly
     * (e.g., not returning a detection result that requires reading to end of file).
     */
    Property TRUNCATED_CONTENT_FOR_DETECTION =
            Property.reservedInternalBoolean(TIKA_META_PREFIX + "truncated-content-for-detection");

    /**
     * When content is truncated for detection, this stores the number of bytes
     * that were actually buffered for detection. This can be used by detectors
     * to set appropriate mark limits.
     */
    Property DETECTION_CONTENT_LENGTH =
            Property.reservedInternalInteger(TIKA_META_PREFIX + "detection-content-length");

    /**
     * Use this to store exceptions caught while trying to read the
     * stream of an embedded resource.  Do not use this if there is
     * a parse exception on the embedded resource.
     */
    Property TIKA_META_EXCEPTION_EMBEDDED_STREAM =
            Property.reservedInternalTextBag(TIKA_META_EXCEPTION_PREFIX + "embedded-stream-exception");
    Property TIKA_PARSED_BY = Property.reservedInternalTextBag(TIKA_META_PREFIX + "parsed-by");

    /**
     * Use this to store a record of all parsers that touched a given file
     * in the container file's metadata.
     */
    Property TIKA_PARSED_BY_FULL_SET = Property.reservedInternalTextBag(TIKA_META_PREFIX + "parsed-by-full-set");

    Property TIKA_DETECTED_LANGUAGE = Property.reservedExternalTextBag(TIKA_META_PREFIX +
            "detected-language");

    Property TIKA_DETECTED_LANGUAGE_CONFIDENCE = Property.reservedExternalTextBag(TIKA_META_PREFIX +
            "detected-language-confidence");

    Property TIKA_DETECTED_LANGUAGE_CONFIDENCE_RAW = Property.reservedExternalRealSeq(TIKA_META_PREFIX +
            "detected-language-confidence-raw");

    Property RESOURCE_NAME_KEY = Property.reservedInternalText(TIKA_META_PREFIX + "resource-name");

    /**
     * Indicates that the file extension on the resource name was inferred by Tika
     * (e.g., from content type detection) rather than provided by the original document.
     */
    Property RESOURCE_NAME_EXTENSION_INFERRED =
            Property.reservedExternalBoolean(TIKA_META_PREFIX + "resource-name-extension-inferred");

    Property EMBEDDED_RELATIONSHIP_ID = Property.reservedInternalText(TIKA_META_PREFIX + "embedded-relationship-id");

    /** The name backing {@link #EMBEDDED_RESOURCE_TYPE}, not a settable key on its own --
     * {@code Metadata#set(EMBEDDED_RESOURCE_TYPE_KEY, ...)} throws (reserved namespace). */
    String EMBEDDED_RESOURCE_TYPE_KEY = "tk:embedded-resource-type";
    /**
     * Some file formats can store information about their original
     * file name/location or about their attachment's original file name/location
     * within the file.
     */
    Property ORIGINAL_RESOURCE_NAME =
            Property.reservedInternalTextBag(TIKA_META_PREFIX + "orig-resource-name");
    /**
     * This should be used to store the path (relative or full)
     * of the source/container file, including the file name,
     * e.g. doc/path/to/my_pdf.pdf
     * <p>
     * This can also be used for a primary key within a database.
     */
    Property SOURCE_PATH = Property.reservedInternalText(TIKA_META_PREFIX + "source-path");

    /**
     * This records the metadata as stored within a file for an embedded file's path
     * including the file name. For example a zip file may include an msg with this path: /my-emails/important/this.msg
     */
    Property INTERNAL_PATH = Property.reservedInternalText(TIKA_META_PREFIX + "internal-path");

    /**
     * This is currently used to identify Content-Type that may be
     * included within a document, such as in html documents
     * (e.g. <meta http-equiv="content-type" content="text/html; charset=UTF-8">)
     * , or the value might come from outside the document.  This information
     * may be faulty and should be treated only as a hint.
     */
    Property CONTENT_TYPE_HINT = Property.reservedInternalText(TIKA_META_PREFIX + "content-type-hint");
    /**
     * This is used by users to override detection with the override detector.
     */
    Property CONTENT_TYPE_USER_OVERRIDE =
            Property.reservedInternalText(TIKA_META_PREFIX + "content-type-override");
    /**
     * This is used by parsers to override detection of embedded resources
     * with the override detector.
     */
    Property CONTENT_TYPE_PARSER_OVERRIDE =
            Property.reservedInternalText(TIKA_META_PREFIX + "content-type-parser-override");
    /**
     * This is set by DefaultDetector to store the result of MimeTypes (magic byte)
     * detection. This allows downstream detectors to use it as a hint without
     * re-running magic detection.
     */
    Property CONTENT_TYPE_MAGIC_DETECTED =
            Property.reservedInternalText(TIKA_META_PREFIX + "content-type-magic-detected");
    /**
     * @see DublinCore#FORMAT
     */
    Property FORMAT = DublinCore.FORMAT;
    /**
     * @see DublinCore#IDENTIFIER
     */
    Property IDENTIFIER = DublinCore.IDENTIFIER;
    /**
     * @see DublinCore#CONTRIBUTOR
     */
    Property CONTRIBUTOR = DublinCore.CONTRIBUTOR;
    /**
     * @see DublinCore#COVERAGE
     */
    Property COVERAGE = DublinCore.COVERAGE;
    /**
     * @see DublinCore#CREATOR
     */
    Property CREATOR = DublinCore.CREATOR;
    /**
     * @see Office#LAST_AUTHOR
     */
    Property MODIFIER = Office.LAST_AUTHOR;
    /**
     * @see XMP#CREATOR_TOOL
     */
    Property CREATOR_TOOL = XMP.CREATOR_TOOL;
    /**
     * @see DublinCore#LANGUAGE
     */
    Property LANGUAGE = DublinCore.LANGUAGE;
    /**
     * @see DublinCore#PUBLISHER
     */
    Property PUBLISHER = DublinCore.PUBLISHER;
    /**
     * @see DublinCore#RELATION
     */
    Property RELATION = DublinCore.RELATION;
    /**
     * @see DublinCore#RIGHTS
     */
    Property RIGHTS = DublinCore.RIGHTS;
    /**
     * @see DublinCore#SOURCE
     */
    Property SOURCE = DublinCore.SOURCE;
    /**
     * @see DublinCore#TYPE
     */
    Property TYPE = DublinCore.TYPE;
    /**
     * @see DublinCore#TITLE
     */
    Property TITLE = DublinCore.TITLE;

    // Descriptive properties
    /**
     * @see DublinCore#DESCRIPTION
     */
    Property DESCRIPTION = DublinCore.DESCRIPTION;
    /**
     * {@link DublinCore#SUBJECT}; should include both subject and keywords
     * if a document format has both.  See also {@link Office#KEYWORDS}.
     */
    Property SUBJECT = DublinCore.SUBJECT;
    /**
     * @see DublinCore#DATE
     */
    Property CREATED = DublinCore.CREATED;

    // Date related properties
    /**
     * @see DublinCore#MODIFIED
     * @see Office#SAVE_DATE
     */
    Property MODIFIED = DublinCore.MODIFIED;
    /**
     * @see Office#PRINT_DATE
     */
    Property PRINT_DATE = Office.PRINT_DATE;
    /**
     * @see XMP#METADATA_DATE
     */
    Property METADATA_DATE = XMP.METADATA_DATE;
    /**
     * @see Geographic#LATITUDE
     */
    Property LATITUDE = Geographic.LATITUDE;


    // Geographic related properties
    /**
     * @see Geographic#LONGITUDE
     */
    Property LONGITUDE = Geographic.LONGITUDE;
    /**
     * @see Geographic#ALTITUDE
     */
    Property ALTITUDE = Geographic.ALTITUDE;
    /**
     * @see XMP#RATING
     */
    Property RATING = XMP.RATING;

    /**
     * This is the number of images (as in a multi-frame gif) returned by
     * Java's {@link javax.imageio.ImageReader#getNumImages(boolean)}.  See
     * the javadocs for known limitations.
     */
    Property NUM_IMAGES = Property.reservedInternalInteger("tk:num-images");

    // Comment and rating properties
    /**
     * @see OfficeOpenXMLExtended#COMMENTS
     */
    Property COMMENTS = OfficeOpenXMLExtended.COMMENTS;
    /**
     * Embedded resource type property
     */
    Property EMBEDDED_RESOURCE_TYPE = Property.reservedInternalClosedChoice(EMBEDDED_RESOURCE_TYPE_KEY,
            EmbeddedResourceType.ATTACHMENT.toString(), EmbeddedResourceType.INLINE.toString(),
            EmbeddedResourceType.METADATA.toString(), EmbeddedResourceType.MACRO.toString(),
            EmbeddedResourceType.THUMBNAIL.toString(), EmbeddedResourceType.RENDERING.toString());
    Property HAS_SIGNATURE = Property.reservedInternalBoolean("tk:has-signature");

    Property SIGNATURE_NAME = Property.reservedInternalTextBag("tk:signature:name");
    Property SIGNATURE_DATE = Property.reservedInternalDateBag("tk:signature:date");
    Property SIGNATURE_LOCATION = Property.reservedInternalTextBag("tk:signature:location");
    Property SIGNATURE_REASON = Property.reservedInternalTextBag("tk:signature:reason");
    Property SIGNATURE_FILTER = Property.reservedInternalTextBag("tk:signature:filter");
    Property SIGNATURE_CONTACT_INFO = Property.reservedInternalTextBag("tk:signature:contact-info");

    //is the file encrypted
    Property IS_ENCRYPTED = Property.reservedInternalBoolean(TIKA_META_PREFIX + "encrypted");

    /**
     * When an EncodingDetector detects an encoding, the encoding should be stored in this field.
     * This is different from {@link HttpHeaders#CONTENT_ENCODING} because that is what a parser
     * chooses to use for processing a file. If an EncodingDetector returns "null", a parser
     * may choose to use a default encoding. We want to differentiate between a parser using a
     * default encoding and the output of an EncodingDetector.
     */
    Property DETECTED_ENCODING = Property.reservedExternalText(TIKA_META_PREFIX + "detected-encoding");


    /**
     * This should be the simple class name for the EncodingDetectors whose detected encoding
     * was used in the parse.
     */
    Property ENCODING_DETECTOR = Property.reservedExternalText(TIKA_META_PREFIX + "encoding-detector");

    /**
     * Diagnostic trace showing which encoding detectors ran and what each returned,
     * plus the arbitration method used when detectors disagreed.
     * Example: {@code "HtmlEncodingDetector->UTF-8, Icu4jEncodingDetector->windows-1256 (scored)"}
     */
    Property ENCODING_DETECTION_TRACE =
            Property.reservedExternalText(TIKA_META_PREFIX + "encoding-detection-trace");

    /**
     * The charset actually used to decode the stream when a superset override was applied.
     * When the detected encoding (reported in Content-Type and {@link #DETECTED_ENCODING}) is
     * a subset of a safer, broader charset (e.g. EUC-KR is a subset of x-windows-949, or
     * GB2312 is a subset of GB18030), Tika decodes using the superset charset to avoid
     * mojibake on extension characters. This field records the superset charset name so
     * callers know which codec was actually used. Absent when detection and decoding use
     * the same charset.
     */
    Property DECODED_CHARSET =
            Property.reservedExternalText(TIKA_META_PREFIX + "decoded-charset");

    /**
     * General metadata key for the count of non-final versions available within a file.  This
     * was added initially to support generalizing incremental updates in PDF.
     */
    Property VERSION_COUNT = Property.reservedExternalInteger(TIKA_META_PREFIX + "version-count");

    /**
     * General metadata key for the version number of a given file that contains
     * earlier versions within it.  This number is 0-indexed for the earliest version.
     * The latest version does not have this metadata value.  This was added initially
     * to support generalizing incremental updates in PDF.
     */
    Property VERSION_NUMBER = Property.reservedExternalInteger(TIKA_META_PREFIX + "version-number");

    Property PIPES_RESULT = Property.reservedExternalText(TIKA_META_PREFIX + "pipes-result");
    /**
     * A file might contain different types of embedded documents.
     * The most common is the ATTACHMENT.
     * <p>
     * An INLINE embedded resource should be used for embedded image
     * files that are used to render the page image (as in PDXObjImages in PDF files).
     * <p>
     * A MACRO is code that is embedded in the document and is intended
     * to be executable within the application that opens the document.  This
     * includes traditional macros within Microsoft Office files and
     * javascript within PDFActions.  This would not include, e.g., an
     * .exe file embedded in a .zip file.
     * <p>
     * A VERSION is an earlier version of the file as in incremental updates.
     * The initial use case for this is incremental updates in PDFs, but
     * it could be applied to other file formats as well where earlier versions
     * are recoverable. See also {@link PDF#INCREMENTAL_UPDATE_NUMBER}
     * <p>
     * Not all parsers have yet implemented this.
     */
    enum EmbeddedResourceType {
        INLINE, //image that is intended to be displayed in a rendering of the file
        ATTACHMENT,//standard attachment as in email
        MACRO, //any code that is intended to be run by the application
        METADATA, //e.g. xmp, xfa
        FONT,//embedded font files
        THUMBNAIL, //TODO: set this in parsers that handle thumbnails
        RENDERING, //if a file has been rendered
        VERSION, //an earlier version of a file
        ALTERNATE_FORMAT_CHUNK //OOXML inline alternate format chunk
    }
}
