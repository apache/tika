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
package org.apache.tika.parser.epub;

import static java.nio.charset.StandardCharsets.UTF_8;

import java.io.IOException;
import java.io.InputStream;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.Enumeration;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

import org.apache.commons.compress.archivers.zip.ZipArchiveEntry;
import org.apache.commons.compress.archivers.zip.ZipFile;
import org.apache.commons.io.IOUtils;
import org.apache.commons.lang3.StringUtils;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.xml.sax.Attributes;
import org.xml.sax.ContentHandler;
import org.xml.sax.SAXException;
import org.xml.sax.helpers.AttributesImpl;
import org.xml.sax.helpers.DefaultHandler;

import org.apache.tika.annotation.TikaComponent;
import org.apache.tika.exception.EncryptedDocumentException;
import org.apache.tika.exception.TikaException;
import org.apache.tika.exception.WriteLimitReachedException;
import org.apache.tika.extractor.EmbeddedDocumentExtractor;
import org.apache.tika.extractor.EmbeddedDocumentUtil;
import org.apache.tika.io.TemporaryResources;
import org.apache.tika.io.TikaInputStream;
import org.apache.tika.metadata.HttpHeaders;
import org.apache.tika.metadata.Metadata;
import org.apache.tika.metadata.TikaCoreProperties;
import org.apache.tika.mime.MediaType;
import org.apache.tika.parser.ParseContext;
import org.apache.tika.parser.Parser;
import org.apache.tika.parser.xml.DcXMLParser;
import org.apache.tika.sax.BodyContentHandler;
import org.apache.tika.sax.ContentHandlerDecorator;
import org.apache.tika.sax.EmbeddedContentHandler;
import org.apache.tika.sax.XHTMLBalancingHandler;
import org.apache.tika.sax.XHTMLContentHandler;
import org.apache.tika.utils.XMLReaderUtils;
import org.apache.tika.zip.utils.ZipEntryPaths;
import org.apache.tika.zip.utils.ZipFileHelper;

/**
 * Epub parser
 */
@TikaComponent
public class EpubParser implements Parser {

    private static final Logger LOG = LoggerFactory.getLogger(EpubParser.class);

    /**
     * Serial version UID
     */
    private static final long serialVersionUID = 215176772484050550L;

    private static final Set<MediaType> SUPPORTED_TYPES = Collections.unmodifiableSet(
            new HashSet<>(Arrays.asList(MediaType.application("epub+zip"),
                    MediaType.application("x-ibooks+zip"))));

    private static final String META_INF_ENCRYPTION = "META-INF/encryption.xml";
    private Parser meta = new DcXMLParser();

    private Parser opf = new OPFParser();
    private Parser content = new EpubContentParser();

    public Parser getMetaParser() {
        return meta;
    }

    public void setMetaParser(Parser meta) {
        this.meta = meta;
    }

    public Parser getContentParser() {
        return content;
    }

    public void setContentParser(Parser content) {
        this.content = content;
    }

    public Set<MediaType> getSupportedTypes(ParseContext context) {
        return SUPPORTED_TYPES;
    }

    public void parse(TikaInputStream tis, ContentHandler handler, Metadata metadata,
                      ParseContext context) throws IOException, SAXException, TikaException {
        // Because an EPub file is often made up of multiple XHTML files,
        //  we need explicit control over the start and end of the document
        XHTMLContentHandler xhtml = new XHTMLContentHandler(handler, metadata, context);
        xhtml.startDocument();
        IOException caughtException = null;
        EpubNormalizingHandler normalizer =
                new EpubNormalizingHandler(new BodyContentHandler(xhtml));
        ContentHandler childHandler = new EmbeddedContentHandler(normalizer);
        Set<String> encryptedItems = Collections.EMPTY_SET;
        try {
            encryptedItems = bufferedParse(tis, childHandler, normalizer, xhtml, metadata, context);
        } catch (IOException e) {
            caughtException = e;
        }
        // Finish everything
        xhtml.endDocument();
        if (caughtException != null) {
            throw caughtException;
        }
        maybeThrowEncryptedException(encryptedItems);
    }

    private void updateMimeType(InputStream is, Metadata metadata) throws IOException {
        String type = IOUtils.toString(is, UTF_8);
        //often has trailing new lines
        if (type != null) {
            type = type.trim();
        }
        metadata.set(HttpHeaders.CONTENT_TYPE, type);

    }

    private Set<String> bufferedParse(TikaInputStream tis, ContentHandler bodyHandler,
                               EpubNormalizingHandler normalizer,
                               XHTMLContentHandler xhtml, Metadata metadata, ParseContext context)
            throws IOException, TikaException, SAXException {
        // DefaultZipContainerDetector opens (and salvages, if needed) the ZipFile and
        // stashes it on the TikaInputStream. Reuse it when present; otherwise open ourselves.
        if (tis.getOpenContainer() instanceof ZipFile) {
            return bufferedParseZipFile((ZipFile) tis.getOpenContainer(), bodyHandler,
                    normalizer, xhtml, metadata, context);
        }
        try (ZipFile zipFile = ZipFileHelper.open(tis, null)) {
            return bufferedParseZipFile(zipFile, bodyHandler, normalizer, xhtml, metadata, context);
        }
    }

    private Set<String> bufferedParseZipFile(ZipFile zipFile, ContentHandler bodyHandler,
                                         EpubNormalizingHandler normalizer,
                                         XHTMLContentHandler xhtml, Metadata metadata,
                                         ParseContext context)
            throws IOException, TikaException, SAXException {

        String rootOPF = getRoot(zipFile, context);
        LOG.trace("epub bufferedParseZipFile: rootOPF={}", rootOPF);
        if (rootOPF == null) {
            // No container.xml and no .opf — typical of truncated epubs where
            // the OPF lives past the truncation point.  Fall back to iterating
            // the recoverable HTML/XHTML entries in stored order so we still
            // emit partial content (matching 3.x's streamingParse contract),
            // then throw to signal the result is incomplete.
            LOG.trace("epub fallback: rootOPF=null, streaming all html entries");
            return fallbackParseAllHtmlEntries(zipFile, bodyHandler, normalizer, metadata, context,
                    "no OPF found in (possibly truncated) container");
        }
        ZipArchiveEntry zae = zipFile.getEntry(rootOPF);
        LOG.trace("epub OPF entry: zae={} canReadEntryData={}",
                zae, zae == null ? "n/a" : zipFile.canReadEntryData(zae));
        if (zae == null || !zipFile.canReadEntryData(zae)) {
            LOG.trace("epub fallback: OPF entry missing/unreadable, streaming all html entries");
            return fallbackParseAllHtmlEntries(zipFile, bodyHandler, normalizer, metadata, context,
                    "OPF entry missing or unreadable in (possibly truncated) container");
        }
        try (TikaInputStream tis = entryStream(zipFile, zae)) {
            opf.parse(tis, new DefaultHandler(), metadata, context);
        }

        ContentOrderScraper contentOrderScraper = new ContentOrderScraper();
        try (InputStream is = zipFile.getInputStream(zae)) {
            XMLReaderUtils.parseSAX(is, contentOrderScraper, context);
        }
        LOG.trace("epub OPF parsed: spine items={}, manifest entries={}",
                contentOrderScraper.contentItems.size(),
                contentOrderScraper.locationMap.size());
        if (contentOrderScraper.contentItems.isEmpty()) {
            LOG.trace("epub fallback: empty spine, streaming all html entries");
            return fallbackParseAllHtmlEntries(zipFile, bodyHandler, normalizer, metadata, context,
                    "OPF declared no spine items in (possibly truncated) container");
        }
        extractMetadata(zipFile, metadata, context);
        Map<String, Boolean> encryptionEntries = checkForDRM(zipFile);
        Set<String> encryptedItems = new HashSet<>(encryptionEntries.keySet());
        for (HRefMediaPair pair : contentOrderScraper.locationMap.values()) {
            String path = ZipEntryPaths.resolve(rootOPF, pair.href);
            if (isFont(pair.media) && Boolean.TRUE.equals(encryptionEntries.get(path))) {
                encryptedItems.remove(path);
            }
        }
        Set<String> processed = new HashSet<>();
        Set<String> bodyImages = new HashSet<>();
        Set<SAXException> saxExceptions = new HashSet<>();
        int spineSeen = 0, spineParsed = 0, spineMissing = 0, spineNonHtml = 0;
        for (String id : contentOrderScraper.contentItems) {
            spineSeen++;
            HRefMediaPair hRefMediaPair = contentOrderScraper.locationMap.get(id);
            if (hRefMediaPair != null && hRefMediaPair.href != null) {
                //we need to test for xhtml/xml because the content parser
                //expects that.
                boolean shouldParse = false;
                String href = hRefMediaPair.href.toLowerCase(Locale.US);
                if (hRefMediaPair.media != null) {
                    String mediaType = hRefMediaPair.media.toLowerCase(Locale.US);
                    if (mediaType.contains("html")) {
                        shouldParse = true;
                    }
                } else if (href.endsWith("htm") || href.endsWith("html") || href.endsWith(".xml")) {
                    shouldParse = true;
                }
                if (shouldParse) {
                    String path = ZipEntryPaths.resolve(rootOPF, hRefMediaPair.href);
                    //if content is encrypted, do not parse it, throw an exception now
                    if (encryptedItems.contains(path)) {
                        maybeThrowEncryptedException(encryptedItems);
                    }
                    zae = path == null ? null : zipFile.getEntry(path);
                    if (zae != null) {
                        try (TikaInputStream tis = entryStream(zipFile, zae)) {
                            content.parse(tis, new ImageRefHandler(bodyHandler, path, bodyImages),
                                    metadata, context);
                            spineParsed++;
                        } catch (SAXException e) {
                            if (WriteLimitReachedException.isWriteLimitReached(e)) {
                                throw e;
                            }
                            saxExceptions.add(e);
                            // The aborted spine item may have left <svg>,
                            // <g>, <p>, etc. open on the wire. Close them
                            // before the next item (or the outer </body>)
                            // emits, otherwise the validator sees cross-
                            // nested events.
                            normalizer.drainOpenElements();
                        } catch (IOException ioe) {
                            LOG.trace("epub spine read IOException on {}: {}", path, ioe.toString());
                            // Same risk as the SAX path: the partial parse may
                            // have left elements open. Drain before rethrow so
                            // subsequent spine items and the outer </body>
                            // don't land on a corrupted stack.
                            normalizer.drainOpenElements();
                            throw ioe;
                        } finally {
                            processed.add(id);
                        }
                    } else {
                        spineMissing++;
                        LOG.trace("epub spine: getEntry({}) returned null (truncated?)", path);
                    }
                } else {
                    spineNonHtml++;
                }
            }
        }
        LOG.trace("epub spine summary: seen={} parsed={} missing={} non-html={}",
                spineSeen, spineParsed, spineMissing, spineNonHtml);

        //now handle embedded files
        EmbeddedDocumentExtractor embeddedDocumentExtractor =
                EmbeddedDocumentUtil.getEmbeddedDocumentExtractor(context);
        for (String id : contentOrderScraper.locationMap.keySet()) {
            if (!processed.contains(id)) {
                HRefMediaPair hRefMediaPair = contentOrderScraper.locationMap.get(id);
                String fullPath = ZipEntryPaths.resolve(rootOPF, hRefMediaPair.href);
                if (fullPath == null || encryptionEntries.containsKey(fullPath)) {
                    continue;
                }
                if (shouldHandleEmbedded(hRefMediaPair.media)) {
                    handleEmbedded(zipFile, fullPath, hRefMediaPair,
                            id.equals(contentOrderScraper.getCoverId()),
                            bodyImages.contains(fullPath),
                            embeddedDocumentExtractor, xhtml, metadata, context);
                }
            }
        }
        //throw SAXException if any from the parse of the body contents
        for (SAXException e : saxExceptions) {
            throw e;
        }
        // If spine items referenced entries not in the (possibly salvaged)
        // zip — typical of truncated epubs where the OPF survived but later
        // chapters didn't — throw IOException so the outer parse() flushes
        // the partial content already in xhtml and signals incompleteness.
        // This restores 3.x's partial-content-plus-exception contract.
        if (spineMissing > 0) {
            throw new IOException("EPUB: " + spineMissing + " of "
                    + spineSeen + " spine items missing from (possibly truncated) "
                    + "container; emitted " + spineParsed + " recovered chapters");
        }
        return encryptedItems;
    }

    /**
     * Fallback used when the OPF can't be located or parsed (typically a
     * truncated epub where the OPF lives past the truncation point).
     * Iterates the zip's entries in stored order and parses any HTML/XHTML/XML
     * entry, mirroring 3.x's {@code streamingParse} behaviour.  Throws
     * IOException at the end so the outer parse() flushes the partial content
     * and the caller learns that extraction was incomplete.
     */
    private Set<String> fallbackParseAllHtmlEntries(ZipFile zipFile,
                                                   ContentHandler bodyHandler,
                                                   EpubNormalizingHandler normalizer,
                                                   Metadata metadata,
                                                   ParseContext context,
                                                   String reason)
            throws IOException, TikaException, SAXException {
        // Try to recover mimetype + metadata.xml even in the fallback path,
        // since they may be present even when the OPF isn't.
        try {
            extractMetadata(zipFile, metadata, context);
        } catch (Exception e) {
            LOG.trace("epub fallback: extractMetadata threw {}", e.toString());
        }
        int parsed = 0;
        int failed = 0;
        Enumeration<ZipArchiveEntry> entries = zipFile.getEntries();
        while (entries.hasMoreElements()) {
            ZipArchiveEntry entry = entries.nextElement();
            String name = entry.getName().toLowerCase(Locale.US);
            if (!(name.endsWith(".xhtml") || name.endsWith(".html")
                    || name.endsWith(".htm") || name.endsWith(".xml"))) {
                continue;
            }
            // Skip the OPF file if we somehow have one but it didn't parse
            // upstream — body handler isn't the right place for it.
            if (name.endsWith(".opf")) {
                continue;
            }
            if (!zipFile.canReadEntryData(entry)) {
                continue;
            }
            try (TikaInputStream tis = entryStream(zipFile, entry)) {
                content.parse(tis, bodyHandler, metadata, context);
                parsed++;
            } catch (SAXException e) {
                if (WriteLimitReachedException.isWriteLimitReached(e)) {
                    throw e;
                }
                failed++;
                LOG.trace("epub fallback: SAX failure on {}: {}", entry.getName(), e.toString());
                // Close any tags the aborted parse left open.
                normalizer.drainOpenElements();
            } catch (IOException e) {
                failed++;
                LOG.trace("epub fallback: IO failure on {}: {}", entry.getName(), e.toString());
                // Same drain need as the SAX path: a partial parse before the
                // IO failure may have left elements open for the next iter.
                normalizer.drainOpenElements();
            }
        }
        LOG.trace("epub fallback summary: parsed={} failed={}", parsed, failed);
        // Always throw — the caller asked for an EPUB and we couldn't follow
        // the spine.  Partial content was emitted to xhtml; outer parse()
        // flushes it.
        throw new IOException("EPUB: fallback recovery (" + reason
                + "); recovered " + parsed + " HTML/XHTML entries"
                + (failed > 0 ? " (" + failed + " failed)" : ""));
    }

    /**
     * @return the items in encryption.xml, and for each whether it is only obfuscated
     */
    private Map<String, Boolean> checkForDRM(ZipFile zipFile) throws IOException, TikaException,
            SAXException {
        ZipArchiveEntry zae = zipFile.getEntry(META_INF_ENCRYPTION);
        if (zae == null) {
            return Collections.emptyMap();
        }
        try (InputStream is = zipFile.getInputStream(zae)) {
            return EncryptionHandler.parse(is, new ParseContext());
        }
    }

    private void maybeThrowEncryptedException(Set<String> encryptedItems)
            throws EncryptedDocumentException {
        if (encryptedItems.size() == 0) {
            return;
        }
        StringBuilder sb = new StringBuilder();
        sb.append("EPUB contains encrypted items: ");
        int added = 0;
        for (String u : encryptedItems) {
            if (sb.length() > 500) {
                sb.append(" and others...");
                break;
            }
            if (added++ > 0) {
                sb.append(", ");
            }
            sb.append(u);
        }
        throw new EncryptedDocumentException(sb.toString());
    }

    private static boolean isFont(String media) {
        if (media == null) {
            return false;
        }
        String lc = media.toLowerCase(Locale.ROOT);
        return lc.contains("font") || lc.contains("opentype");
    }

    private boolean shouldHandleEmbedded(String media) {
        if (media == null) {
            return true;
        }
        String lc = media.toLowerCase(Locale.US);
        if (lc.contains("css")) {
            return false;
        } else if (lc.contains("svg")) {
            return false;
        } else if (lc.endsWith("/xml")) {
            return false;
        } else if (lc.contains("x-ibooks")) {
            return false;
        } else if (lc.equals("application/x-dtbncx+xml")) {
            return false;
        }
        return true;
    }

    /**
     * @param cover whether this is the publication's cover image, emitted as
     *              the {@link TikaCoreProperties.EmbeddedResourceType#THUMBNAIL}
     */
    /** Re-opened from the zip on rewind rather than cached: the entry is in the container already. */
    private static TikaInputStream entryStream(ZipFile zipFile, ZipArchiveEntry entry) {
        return TikaInputStream.get(() -> zipFile.getInputStream(entry), new TemporaryResources(), null);
    }

    private void handleEmbedded(ZipFile zipFile, String fullPath, HRefMediaPair hRefMediaPair,
                                boolean cover, boolean bodyImage,
                                EmbeddedDocumentExtractor embeddedDocumentExtractor,
                                XHTMLContentHandler xhtml, Metadata parentMetadata,
                                ParseContext context)
            throws IOException, SAXException, TikaException {
        ZipArchiveEntry ze = zipFile.getEntry(fullPath);
        if (ze == null || !zipFile.canReadEntryData(ze)) {
            return;
        }
        Metadata embeddedMetadata = Metadata.newInstance(context);
        if (!StringUtils.isBlank(hRefMediaPair.media)) {
            embeddedMetadata.set(HttpHeaders.CONTENT_TYPE, hRefMediaPair.media);
        }
        embeddedMetadata.set(TikaCoreProperties.RESOURCE_NAME_KEY, fullPath);
        if (cover) {
            embeddedMetadata.set(TikaCoreProperties.EMBEDDED_RESOURCE_TYPE,
                    TikaCoreProperties.EmbeddedResourceType.THUMBNAIL.toString());
        } else if (bodyImage) {
            embeddedMetadata.set(TikaCoreProperties.EMBEDDED_RESOURCE_TYPE,
                    TikaCoreProperties.EmbeddedResourceType.INLINE.toString());
        }
        if (!embeddedDocumentExtractor.shouldParseEmbedded(embeddedMetadata, context)) {
            return;
        }

        //open once now so a broken entry is recorded here, not mid-parse
        try {
            zipFile.getInputStream(ze).close();
        } catch (IOException e) {
            EmbeddedDocumentUtil.recordEmbeddedStreamException(e, parentMetadata, context);
            return;
        }
        TikaInputStream tis = entryStream(zipFile, ze);

        xhtml.startElement("div", "class", "embedded");
        try {
            boolean outputHtml = true;
            if ((hRefMediaPair.media != null && hRefMediaPair.media.contains("font"))
                    || hRefMediaPair.href.startsWith("fonts")) {
                outputHtml = false;
            }
            embeddedDocumentExtractor
                    .parseEmbedded(tis, new EmbeddedContentHandler(xhtml), embeddedMetadata, context, outputHtml);

        } finally {
            IOUtils.closeQuietly(tis);
        }
        xhtml.endElement("div");
    }

    private void extractMetadata(ZipFile zipFile, Metadata metadata, ParseContext context)
            throws IOException, TikaException, SAXException {
        ZipArchiveEntry zae = zipFile.getEntry("mimetype");
        if (zae != null && zipFile.canReadEntryData(zae)) {
            try (InputStream is = zipFile.getInputStream(zae)) {
                updateMimeType(is, metadata);
            }
        }
        zae = zipFile.getEntry("metadata.xml");
        if (zae != null && zipFile.canReadEntryData(zae)) {
            try (TikaInputStream tis = entryStream(zipFile, zae)) {
                meta.parse(tis, new DefaultHandler(), metadata, context);
            }
        }
    }

    private String getRoot(ZipFile zipFile, ParseContext context)
            throws IOException, TikaException, SAXException {
        ZipArchiveEntry container = zipFile.getEntry("META-INF/container.xml");
        if (container != null) {
            RootFinder rootFinder = new RootFinder();
            try (InputStream is = zipFile.getInputStream(container)) {
                XMLReaderUtils.parseSAX(is, rootFinder, context);
            }
            return rootFinder.root;
        } else {
            Enumeration<ZipArchiveEntry> entryEnum = zipFile.getEntries();
            while (entryEnum.hasMoreElements()) {
                ZipArchiveEntry ze = entryEnum.nextElement();
                if (ze.getName().toLowerCase(Locale.US).endsWith(".opf") &&
                        zipFile.canReadEntryData(ze)) {
                    return ze.getName();
                }
            }
            return null;
        }
    }

    private static class RootFinder extends DefaultHandler {
        String root = null;

        @Override
        public void startElement(String uri, String localName, String name, Attributes atts)
                throws SAXException {
            if ("rootfile".equalsIgnoreCase(localName)) {
                root = XMLReaderUtils.getAttrValue("full-path", atts);
            }
        }
    }

    private static class ContentOrderScraper extends DefaultHandler {

        Map<String, HRefMediaPair> locationMap = new HashMap<>();
        List<String> contentItems = new ArrayList<>();
        //the cover image: EPUB 3 marks its manifest item with the
        //cover-image property, EPUB 2 names the item id in a cover meta
        String coverImageItem;
        String coverMetaItem;
        boolean inManifest = false;
        boolean inSpine = false;

        /**
         * The manifest id of the cover image, or null if the OPF names none.
         */
        String getCoverId() {
            return coverImageItem != null ? coverImageItem : coverMetaItem;
        }

        @Override
        public void startElement(String uri, String localName, String name, Attributes atts)
                throws SAXException {
            if ("manifest".equalsIgnoreCase(localName)) {
                inManifest = true;
            } else if ("spine".equalsIgnoreCase(localName)) {
                inSpine = true;
            }
            if (inManifest) {
                if ("item".equalsIgnoreCase(localName)) {
                    String id = XMLReaderUtils.getAttrValue("id", atts);
                    String href = XMLReaderUtils.getAttrValue("href", atts);
                    String mime = XMLReaderUtils.getAttrValue("media-type", atts);
                    if (id != null && href != null) {
                        locationMap.put(id, new HRefMediaPair(href, mime));
                        String properties = XMLReaderUtils.getAttrValue("properties", atts);
                        if (coverImageItem == null && properties != null
                                && Arrays.asList(properties.trim().split("\\s+"))
                                .contains("cover-image")) {
                            coverImageItem = id;
                        }
                    }
                }
            } else if ("meta".equalsIgnoreCase(localName) && coverMetaItem == null
                    && "cover".equals(XMLReaderUtils.getAttrValue("name", atts))) {
                String content = XMLReaderUtils.getAttrValue("content", atts);
                if (!StringUtils.isBlank(content)) {
                    coverMetaItem = content.trim();
                }
            }
            if (inSpine) {
                if ("itemRef".equalsIgnoreCase(localName)) {
                    String id = XMLReaderUtils.getAttrValue("idref", atts);
                    if (id != null) {
                        contentItems.add(id);
                    }
                }
            }
        }


        @Override
        public void endElement(String uri, String localName, String name) throws SAXException {
            if ("manifest".equalsIgnoreCase(localName)) {
                inManifest = false;
            } else if ("spine".equalsIgnoreCase(localName)) {
                inSpine = false;
            }
        }
    }

    /**
     * Collects the entries that a spine document shows as pictures:
     * html img/@src and svg image/@href.
     */
    private static class ImageRefHandler extends ContentHandlerDecorator {
        private final String from;
        private final Set<String> refs;

        ImageRefHandler(ContentHandler handler, String from, Set<String> refs) {
            super(handler);
            this.from = from;
            this.refs = refs;
        }

        @Override
        public void startElement(String uri, String localName, String name, Attributes atts)
                throws SAXException {
            String ref = null;
            if ("img".equalsIgnoreCase(localName)) {
                ref = XMLReaderUtils.getAttrValue("src", atts);
            } else if ("image".equalsIgnoreCase(localName)) {
                ref = XMLReaderUtils.getAttrValue("href", atts);
            }
            String path = ZipEntryPaths.resolve(from, ref);
            if (path != null) {
                refs.add(path);
            }
            super.startElement(uri, localName, name, atts);
        }
    }

    private static class HRefMediaPair {
        private final String href;
        private final String media;

        HRefMediaPair(String href, String media) {
            this.href = href;
            this.media = media;
        }

        @Override
        public String toString() {
            return "HRefMediaPair{" + "href='" + href + '\'' + ", media='" + media + '\'' + '}';
        }
    }


    private static class EncryptionHandler extends DefaultHandler {
        /**
         * Font obfuscation, by the EPUB specification and by Adobe. A font that uses it must
         * be listed in encryption.xml, but it does not make the book encrypted.
         */
        private static final Set<String> FONT_OBFUSCATION =
                Set.of("http://www.idpf.org/2008/embedding", "http://ns.adobe.com/pdf/enc#RC");

        private static Map<String, Boolean> parse(InputStream is, ParseContext parseContext)
                throws TikaException, IOException, SAXException {
            EncryptionHandler handler = new EncryptionHandler();
            XMLReaderUtils.parseSAX(is, handler, parseContext);
            return handler.items;
        }

        private final Map<String, Boolean> items = new HashMap<>();
        private String algorithm = null;
        private String previousElement = null;

        @Override
        public void startElement(String uri, String localName, String qName, Attributes attributes) {
            // the method of an EncryptedData is its first child; an EncryptedKey has its own
            if ("EncryptionMethod".equals(localName) && "EncryptedData".equals(previousElement)) {
                algorithm = XMLReaderUtils.getAttrValue("Algorithm", attributes);
            } else if ("CipherReference".equals(localName)) {
                String encryptedUri = XMLReaderUtils.getAttrValue("URI", attributes);
                if (encryptedUri != null) {
                    String path = ZipEntryPaths.resolve("", encryptedUri);
                    boolean obfuscated =
                            algorithm != null && FONT_OBFUSCATION.contains(algorithm);
                    items.merge(path != null ? path : encryptedUri, obfuscated,
                            Boolean::logicalAnd);
                }
            }
            previousElement = localName;
        }

        @Override
        public void endElement(String uri, String localName, String qName) {
            if ("EncryptedData".equals(localName)) {
                algorithm = null;
            }
        }
    }

    /**
     * Forwards only the XHTML elements Tika's output uses and a fixed set of attributes
     * (no style, no event handlers); a chapter is otherwise free to send any element with
     * any attribute. Text inside other elements is kept; script and style are dropped whole.
     * Names go out as local names, without namespaces.
     */
    private static class EpubNormalizingHandler extends XHTMLBalancingHandler {

        private static final String XHTML_NS = "http://www.w3.org/1999/xhtml";

        private static final Set<String> ELEMENTS = Set.of(
                "html", "head", "title", "body",
                "h1", "h2", "h3", "h4", "h5", "h6", "p", "div", "pre", "blockquote", "address",
                "hr", "br",
                "ul", "ol", "li", "dl", "dt", "dd",
                "table", "caption", "thead", "tbody", "tfoot", "tr", "th", "td",
                "a", "img", "span", "q",
                "b", "strong", "i", "em", "u", "s", "strike", "del", "ins", "code", "sup", "sub");

        private static final Set<String> DISCARDED = Set.of("script", "style");

        private static final Map<String, Set<String>> ATTRIBUTES = Map.of(
                "a", Set.of("href"),
                "img", Set.of("src", "alt"),
                "td", Set.of("colspan", "rowspan"),
                "th", Set.of("colspan", "rowspan"));

        private static final Set<String> GLOBAL_ATTRIBUTES =
                Set.of("class", "dir", "id", "lang", "title");

        private static final String XML_NS = "http://www.w3.org/XML/1998/namespace";

        private static final Attributes NO_ATTRIBUTES = new AttributesImpl();

        private int discardDepth;

        public EpubNormalizingHandler(ContentHandler contentHandler) {
            super(contentHandler);
        }

        @Override
        public void startElement(String uri, String localName, String name, Attributes atts)
                throws SAXException {
            String element = localName.toLowerCase(Locale.ROOT);
            if (discardDepth > 0 || DISCARDED.contains(element)) {
                discardDepth++;
                return;
            }
            if (!isKept(uri, element)) {
                return;
            }
            super.startElement(uri, element, element, keptAttributes(element, atts));
        }

        @Override
        public void endElement(String uri, String localName, String name) throws SAXException {
            if (discardDepth > 0) {
                discardDepth--;
                return;
            }
            String element = localName.toLowerCase(Locale.ROOT);
            if (isKept(uri, element)) {
                super.endElement(uri, element, element);
            }
        }

        @Override
        public void characters(char[] ch, int start, int length) throws SAXException {
            if (discardDepth == 0) {
                super.characters(ch, start, length);
            }
        }

        @Override
        public void ignorableWhitespace(char[] ch, int start, int length) throws SAXException {
            if (discardDepth == 0) {
                super.ignorableWhitespace(ch, start, length);
            }
        }

        @Override
        public void drainOpenElements() throws SAXException {
            discardDepth = 0;
            super.drainOpenElements();
        }

        // svg and MathML share local names (a, title) with XHTML
        private static boolean isKept(String uri, String element) {
            return (uri == null || uri.isEmpty() || XHTML_NS.equals(uri))
                    && ELEMENTS.contains(element);
        }

        private static Attributes keptAttributes(String element, Attributes atts) {
            if (atts.getLength() == 0) {
                return NO_ATTRIBUTES;
            }
            Set<String> kept = ATTRIBUTES.getOrDefault(element, Set.of());
            AttributesImpl out = new AttributesImpl();
            for (int i = 0; i < atts.getLength(); i++) {
                String attribute = atts.getLocalName(i);
                String uri = atts.getURI(i);
                // xml:lang goes out as lang; the first of the two wins
                boolean known = uri == null || uri.isEmpty()
                        ? kept.contains(attribute) || GLOBAL_ATTRIBUTES.contains(attribute)
                        : XML_NS.equals(uri) && "lang".equals(attribute);
                if (!known || out.getIndex("", attribute) >= 0) {
                    continue;
                }
                String value = atts.getValue(i);
                if (attribute.endsWith("span") && !value.matches("[0-9]{1,4}")) {
                    continue;
                }
                out.addAttribute("", attribute, attribute, "CDATA", value);
            }
            return out;
        }
    }
}
