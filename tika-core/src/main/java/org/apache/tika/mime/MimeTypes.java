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
package org.apache.tika.mime;

// JDK imports

import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.io.Serializable;
import java.net.URI;
import java.net.URISyntaxException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import javax.xml.namespace.QName;

import org.apache.tika.Tika;
import org.apache.tika.annotation.TikaComponent;
import org.apache.tika.detect.Detector;
import org.apache.tika.detect.TextBinaryClassifier;
import org.apache.tika.detect.TextDetector;
import org.apache.tika.detect.TextStatistics;
import org.apache.tika.detect.XmlRootExtractor;
import org.apache.tika.io.TikaInputStream;
import org.apache.tika.metadata.HttpHeaders;
import org.apache.tika.metadata.Metadata;
import org.apache.tika.metadata.TikaCoreProperties;
import org.apache.tika.parser.ParseContext;

/**
 * This class is a MimeType repository. It gathers a set of MimeTypes and
 * enables to retrieves a content-type from its name, from a file name, or from
 * a magic character sequence.
 * <p>
 * The MIME type detection methods that take an {@link InputStream} as
 * an argument will never reads more than {@link #getMinLength()} bytes
 * from the stream. Also the given stream is never
 * {@link InputStream#close() closed}, {@link InputStream#mark(int) marked},
 * or {@link InputStream#reset() reset} by the methods. Thus a client can
 * use the {@link InputStream#markSupported() mark feature} of the stream
 * (if available) to restore the stream back to the state it was before type
 * detection if it wants to process the stream based on the detected type.
 */
@TikaComponent(spi = false)
public final class MimeTypes implements Detector, Serializable {

    /**
     * Name of the {@link #rootMimeType root} type, application/octet-stream.
     */
    public static final String OCTET_STREAM = "application/octet-stream";
    private static final MediaType TEXT_BASED_MESSAGE =
            MediaType.parse("text/x-tika-text-based-message");
    /**
     * Name of the {@link #textMimeType text} type, text/plain.
     */
    public static final String PLAIN_TEXT = "text/plain";
    /**
     * Name of the {@link #xmlMimeType xml} type, application/xml.
     */
    public static final String XML = "application/xml";
    // below this share of control bytes, a text glob still wins over binary-looking content
    private static final int BINARY_CONTROL_PERCENT = 5;
    private static final boolean[] SAFE_CONTROL = new boolean[0x20];
    private static final int MIN_TEXT_BEFORE_NUL_TAIL = 128;

    static {
        SAFE_CONTROL['\t'] = true;
        SAFE_CONTROL['\n'] = true;
        SAFE_CONTROL[0x0C] = true;
        SAFE_CONTROL['\r'] = true;
        SAFE_CONTROL[0x1B] = true;
    }
    /**
     * Serial version UID.
     */
    private static final long serialVersionUID = -1350863170146349036L;
    private static final Map<ClassLoader, MimeTypes> CLASSLOADER_SPECIFIC_DEFAULT_TYPES =
            new HashMap<>();
    private static MimeTypes DEFAULT_TYPES = null;
    /**
     * Root type, application/octet-stream.
     */
    private final MimeType rootMimeType;
    private final List<MimeType> rootMimeTypeL;
    /**
     * Text type, text/plain.
     */
    private final MimeType textMimeType;
    /**
     * html type, text/html
     */
    private final MimeType htmlMimeType;
    /**
     * xml type, application/xml
     */
    private final MimeType xmlMimeType;
    /**
     * Registered media types and their aliases.
     */
    private final MediaTypeRegistry registry = new MediaTypeRegistry();
    /**
     * All the registered MimeTypes indexed on their canonical names
     */
    // ConcurrentHashMap: forName reads this outside the lock that mutates it
    private final Map<MediaType, MimeType> types = new ConcurrentHashMap<>();
    /**
     * The patterns matcher
     */
    private final Patterns patterns = new Patterns(registry);
    /**
     * Sorted list of all registered magics
     */
    private final List<Magic> magics = new ArrayList<>();
    /**
     * Sorted list of all registered rootXML
     */
    private final List<MimeType> xmls = new ArrayList<>();

    public MimeTypes() {
        rootMimeType = new MimeType(MediaType.OCTET_STREAM);
        textMimeType = new MimeType(MediaType.TEXT_PLAIN);
        htmlMimeType = new MimeType(MediaType.TEXT_HTML);
        xmlMimeType = new MimeType(MediaType.APPLICATION_XML);

        rootMimeTypeL = Collections.singletonList(rootMimeType);

        add(rootMimeType);
        add(textMimeType);
        add(xmlMimeType);
    }

    /**
     * Get the default MimeTypes. This includes all the build in
     * media types, and any custom override ones present.
     *
     * @return MimeTypes default type registry
     */
    public static synchronized MimeTypes getDefaultMimeTypes() {
        return getDefaultMimeTypes(null);
    }

    /**
     * Get the default MimeTypes. This includes all the built-in
     * media types, and any custom override ones present.
     *
     * @param classLoader to use, if not the default
     * @return MimeTypes default type registry
     */
    public static synchronized MimeTypes getDefaultMimeTypes(ClassLoader classLoader) {
        MimeTypes types = DEFAULT_TYPES;
        if (classLoader != null) {
            types = CLASSLOADER_SPECIFIC_DEFAULT_TYPES.get(classLoader);
        }

        if (types == null) {
            try {
                types = MimeTypesFactory
                        .create("tika-mimetypes.xml", "custom-mimetypes.xml", classLoader);
            } catch (MimeTypeException e) {
                throw new RuntimeException("Unable to parse the default media type registry", e);
            } catch (IOException e) {
                throw new RuntimeException("Unable to read the default media type registry", e);
            }

            if (classLoader == null) {
                DEFAULT_TYPES = types;
            } else {
                CLASSLOADER_SPECIFIC_DEFAULT_TYPES.put(classLoader, types);
            }
        }
        return types;
    }

    /**
     * Find the Mime Content Type of a document from its name.
     * Returns application/octet-stream if no better match is found.
     *
     * @param name of the document to analyze.
     * @return the Mime Content Type of the specified document name
     * @deprecated Use {@link Tika#detect(String)} instead
     */
    @Deprecated
    public MimeType getMimeType(String name) {
        MimeType type = patterns.matches(name);
        if (type != null) {
            return type;
        }
        type = patterns.matches(name.toLowerCase(Locale.ENGLISH));
        if (type != null) {
            return type;
        } else {
            return rootMimeType;
        }
    }

    /**
     * Find the Mime Content Type of a document stored in the given file.
     * Returns application/octet-stream if no better match is found.
     *
     * @param file file to analyze
     * @return the Mime Content Type of the specified document
     * @throws MimeTypeException if the type can't be detected
     * @throws IOException       if the file can't be read
     * @deprecated Use {@link Tika#detect(File)} instead
     */
    @Deprecated
    public MimeType getMimeType(File file) throws MimeTypeException, IOException {
        return forName(new Tika(this).detect(file));
    }

    /**
     * Returns the MIME type that best matches the given first few bytes
     * of a document stream. Returns application/octet-stream if no better
     * match is found.
     * <p>
     * If multiple matches are found, the best (highest priority) matching
     * type is returned. If multiple matches are found with the same priority,
     * then all of these are returned.
     * <p>
     * The given byte array is expected to be at least {@link #getMinLength()}
     * long, or shorter only if the document stream itself is shorter.
     *
     * @param data first few bytes of a document stream
     * @return matching MIME type
     */
    List<MimeType> getMimeType(byte[] data) {
        if (data == null) {
            throw new IllegalArgumentException("Data is missing");
        } else if (data.length == 0) {
            // See https://issues.apache.org/jira/browse/TIKA-483
            return rootMimeTypeL;
        }

        // A UTF-8 BOM in front of binary magic (a server prepending one) is not text
        if (startsWithUtf8Bom(data)) {
            List<MimeType> afterBom = binaryMagicAfterBom(data);
            if (afterBom != null) {
                return afterBom;
            }
        }

        List<MimeType> result = matchMagics(data);
        if (!result.isEmpty()) {
            for (int i = 0; i < result.size(); i++) {
                final MimeType matched = result.get(i);

                // When detecting generic XML (or possibly XHTML),
                // extract the root element and match it against known types
                if ("application/xml".equals(matched.getName()) ||
                        "text/html".equals(matched.getName())) {
                    XmlRootExtractor extractor = new XmlRootExtractor();

                    QName rootElement = extractor.extractRootElement(data);
                    if (rootElement != null) {
                        for (MimeType type : xmls) {
                            if (type.matchesXML(rootElement.getNamespaceURI(),
                                    rootElement.getLocalPart())) {
                                result.set(i, type);
                                break;
                            }
                        }
                    } else if ("application/xml".equals(matched.getName())) {
                        // Our XML magic is higher than our HTML magic
                        // So, if we got here, we might have a HTML file that's
                        //  invalid XML. So, try our HTML magics explicitly (TIKA-2419)
                        boolean isHTML = false;
                        for (Magic magic : magics) {
                            if (!magic.getType().equals(htmlMimeType)) {
                                continue;
                            }
                            if (magic.eval(data)) {
                                isHTML = true;
                                break;
                            }
                        }

                        // Otherwise, downgrade from application/xml to text/plain
                        //  since the document seems not to be well-formed.
                        if (isHTML) {
                            result.set(i, htmlMimeType);
                        } else {
                            result.set(i, textMimeType);
                        }
                    }
                }
            }
            return result;
        }

        byte[] content = withoutNulTail(data);
        if (content.length >= TextBinaryClassifier.MIN_LENGTH) {
            return TextBinaryClassifier.isText(content) ? Collections.singletonList(textMimeType)
                    : rootMimeTypeL;
        }
        // too short for the classifier: plain text only if no control bytes are found
        try {
            TextDetector detector = new TextDetector(getMinLength());
            try (TikaInputStream tis = TikaInputStream.get(content)) {
                MimeType type = forName(detector.detect(tis, new Metadata(), new ParseContext()).toString());
                return Collections.singletonList(type);
            }
        } catch (Exception e) {
            return rootMimeTypeL;
        }
    }

    private List<MimeType> matchMagics(byte[] data) {
        List<MimeType> result = new ArrayList<>(1);
        int currentPriority = -1;
        for (Magic magic : magics) {
            if (currentPriority > 0 && currentPriority > magic.getPriority()) {
                break;
            }
            if (magic.eval(data)) {
                result.add(magic.getType());
                currentPriority = magic.getPriority();
            }
        }
        return result;
    }

    private static final int UTF8_BOM_LENGTH = 3;

    private static boolean startsWithUtf8Bom(byte[] data) {
        return data.length > UTF8_BOM_LENGTH && data[0] == (byte) 0xEF && data[1] == (byte) 0xBB
                && data[2] == (byte) 0xBF;
    }

    /**
     * Magic of a non-text type matched after the BOM, provided the rest does not read as text,
     * or null.
     */
    private List<MimeType> binaryMagicAfterBom(byte[] data) {
        byte[] rest = Arrays.copyOfRange(data, 3, data.length);
        List<MimeType> result = matchMagics(rest);
        if (result.isEmpty()) {
            return null;
        }
        for (MimeType type : result) {
            if (isTextBased(type)) {
                return null;
            }
        }
        TextStatistics stats = new TextStatistics();
        stats.addData(rest, 0, rest.length);
        if (stats.isMostlyAscii() || stats.looksLikeUTF8()) {
            return null;
        }
        return result;
    }

    private boolean isTextBased(MimeType type) {
        return MediaType.TEXT_PLAIN.equals(type.getType())
                || registry.isSpecializationOf(type.getType(), MediaType.TEXT_PLAIN);
    }

    /**
     * True when the prefix has too many control bytes to be text in any single-byte encoding
     * or UTF-8, and does not decode as UTF-16 or UTF-32 either. Only control bytes count: text in a
     * legacy 8-bit encoding is mostly high bytes and must not be called binary.
     */
    private static boolean looksBinary(byte[] data) {
        data = withoutNulTail(data);
        if (data.length == 0) {
            return false;
        }
        int control = 0;
        for (byte b : data) {
            int c = b & 0xFF;
            if (c < 0x20 && !SAFE_CONTROL[c]) {
                control++;
            }
        }
        if ((long) control * 100 < (long) data.length * BINARY_CONTROL_PERCENT) {
            return false;
        }
        return !decodesAsUtf16(data, false) && !decodesAsUtf16(data, true)
                && !decodesAsUtf32(data, false) && !decodesAsUtf32(data, true);
    }

    /**
     * Drops zero fill after some lines of text (a preallocated or crashed log). A short header
     * padded with zeros is left alone: that is how binary formats look.
     */
    private static byte[] withoutNulTail(byte[] data) {
        int end = data.length;
        while (end > 0 && data[end - 1] == 0) {
            end--;
        }
        if (end == data.length || end < MIN_TEXT_BEFORE_NUL_TAIL) {
            return data;
        }
        for (int i = 0; i < end; i++) {
            if (data[i] == '\n') {
                return Arrays.copyOf(data, end);
            }
        }
        return data;
    }

    // script-agnostic: needs no NULs, only that the code units are plausible characters
    private static boolean decodesAsUtf16(byte[] data, boolean bigEndian) {
        int units = data.length / 2;
        int bad = 0;
        boolean pendingHigh = false;
        for (int i = 0; i < units; i++) {
            int a = data[2 * i] & 0xFF;
            int b = data[2 * i + 1] & 0xFF;
            char c = (char) (bigEndian ? (a << 8) | b : (b << 8) | a);
            if (pendingHigh) {
                pendingHigh = false;
                if (Character.isLowSurrogate(c)) {
                    continue;
                }
                bad++;
            }
            if (Character.isHighSurrogate(c)) {
                pendingHigh = true;
            } else if (Character.isLowSurrogate(c) || c == 0xFFFE || c == 0xFFFF
                    || (c < 0x20 && !SAFE_CONTROL[c]) || (c >= 0x7F && c < 0xA0)) {
                bad++;
            }
        }
        return units > 0 && (long) bad * 100 < (long) units * 2;
    }

    private static boolean decodesAsUtf32(byte[] data, boolean bigEndian) {
        int units = data.length / 4;
        int bad = 0;
        for (int i = 0; i < units; i++) {
            int o = 4 * i;
            int cp = bigEndian
                    ? (data[o] & 0xFF) << 24 | (data[o + 1] & 0xFF) << 16 | (data[o + 2] & 0xFF) << 8 | data[o + 3] & 0xFF
                    : (data[o + 3] & 0xFF) << 24 | (data[o + 2] & 0xFF) << 16 | (data[o + 1] & 0xFF) << 8 | data[o] & 0xFF;
            if (cp < 0 || cp > Character.MAX_CODE_POINT || (cp >= 0xD800 && cp <= 0xDFFF)
                    || (cp & 0xFFFE) == 0xFFFE || (cp < 0x20 && !SAFE_CONTROL[cp]) || (cp >= 0x7F && cp < 0xA0)) {
                bad++;
            }
        }
        return units > 0 && (long) bad * 100 < (long) units * 2;
    }

    /**
     * Reads the first {@link #getMinLength()} bytes from the given stream.
     * If the stream is shorter, then the entire content of the stream is
     * returned.
     * <p>
     * The given stream is never {@link InputStream#close() closed},
     * {@link InputStream#mark(int) marked}, or
     * {@link InputStream#reset() reset} by this method.
     *
     * @param stream stream to be read
     * @return first {@link #getMinLength()} (or fewer) bytes of the stream
     * @throws IOException if the stream can not be read
     */
    byte[] readMagicHeader(InputStream stream) throws IOException {
        return readMagicHeader(stream, getMinLength());
    }

    /**
     * Like {@link #readMagicHeader(InputStream)} but sized by {@code maxBytes} when the
     * caller knows the stream is shorter than {@link #getMinLength()} -- avoids a fresh
     * 64KB allocation per detection for every small (e.g. embedded) document.
     */
    byte[] readMagicHeader(InputStream stream, int maxBytes) throws IOException {
        if (stream == null) {
            throw new IllegalArgumentException("InputStream is missing");
        }
        if (maxBytes == 0) {
            return new byte[0];
        }

        byte[] bytes = new byte[maxBytes];
        int totalRead = 0;

        int lastRead = stream.read(bytes);
        while (lastRead != -1) {
            totalRead += lastRead;
            if (totalRead == bytes.length) {
                return bytes;
            }
            lastRead = stream.read(bytes, totalRead, bytes.length - totalRead);
        }

        byte[] shorter = new byte[totalRead];
        System.arraycopy(bytes, 0, shorter, 0, totalRead);
        return shorter;
    }

    /**
     * Returns the registered media type with the given name (or alias).
     * The named media type is automatically registered (and returned) if
     * it doesn't already exist.
     *
     * @param name media type name (case-insensitive)
     * @return the registered media type with the given name or alias
     * @throws MimeTypeException if the given media type name is invalid
     */
    public MimeType forName(String name) throws MimeTypeException {
        MediaType type = MediaType.parse(name);
        if (type == null) {
            throw new MimeTypeException("Invalid media type name: " + name);
        }
        MediaType normalisedType = registry.normalize(type);
        MimeType mime = types.get(normalisedType);

        if (mime == null) {
            synchronized (this) {
                // Double check it didn't already get added while
                //  we were waiting for the lock
                mime = types.get(normalisedType);
                if (mime == null) {
                    mime = new MimeType(type);
                    add(mime);
                    // add() indexed the raw type; index the normalized key too, or an
                    // aliased parameterized name would miss (and re-lock) on every call
                    types.putIfAbsent(normalisedType, mime);
                }
            }
        }
        return mime;
    }

    /**
     * Returns the registered, normalised media type with the given name (or alias).
     *
     * <p>Unlike {@link #forName(String)}, this function will <em>not</em> create a
     * new MimeType and register it. Instead, <code>null</code> will be returned if
     * there is no definition available for the given name.
     *
     * <p>Also, unlike {@link #forName(String)}, this function may return a
     * mime type that has fewer parameters than were included in the supplied name.
     * If the registered mime type has parameters (e.g.
     * <code>application/dita+xml;format=map</code>), then those will be maintained.
     * However, if the supplied name has paramenters that the <em>registered</em> mime
     * type does not (e.g. <code>application/xml; charset=UTF-8</code> as a name,
     * compared to just <code>application/xml</code> for the type in the registry),
     * then those parameters will not be included in the returned type.
     *
     * @param name media type name (case-insensitive)
     * @return the registered media type with the given name or alias, or null if not found
     * @throws MimeTypeException if the given media type name is invalid
     */
    public MimeType getRegisteredMimeType(String name) throws MimeTypeException {
        MediaType type = MediaType.parse(name);
        if (type != null) {
            MediaType normalisedType = registry.normalize(type);
            MimeType candidate = types.get(normalisedType);
            if (candidate != null) {
                return candidate;
            }
            if (normalisedType.hasParameters()) {
                return types.get(normalisedType.getBaseType());
            }
            return null;
        } else {
            throw new MimeTypeException("Invalid media type name: " + name);
        }
    }

    public synchronized void setSuperType(MimeType type, MediaType parent) {
        registry.addSuperType(type.getType(), parent);
    }

    /**
     * Adds an alias for the given media type. This method should only
     * be called from {@link MimeType#addAlias(String)}.
     *
     * @param type  media type
     * @param alias media type alias (normalized to lower case)
     */
    synchronized void addAlias(MimeType type, MediaType alias) {
        registry.addAlias(type.getType(), alias);
    }

    /**
     * Adds a file name pattern for the given media type. Assumes that the
     * pattern being added is <b>not</b> a JDK standard regular expression.
     *
     * @param type    media type
     * @param pattern file name pattern
     * @throws MimeTypeException if the pattern conflicts with existing ones
     */
    public void addPattern(MimeType type, String pattern) throws MimeTypeException {
        this.addPattern(type, pattern, false);
    }

    /**
     * Adds a file name pattern for the given media type. The caller can specify
     * whether the pattern being added <b>is</b> or <b>is not</b> a JDK standard
     * regular expression via the <code>isRegex</code> parameter. If the value
     * is set to true, then a JDK standard regex is assumed, otherwise the
     * freedesktop glob type is assumed.
     *
     * @param type    media type
     * @param pattern file name pattern
     * @param isRegex set to true if JDK std regexs are desired, otherwise set to
     *                false.
     * @throws MimeTypeException if the pattern conflicts with existing ones.
     */
    public void addPattern(MimeType type, String pattern, boolean isRegex)
            throws MimeTypeException {
        patterns.add(pattern, isRegex, type);
    }

    public MediaTypeRegistry getMediaTypeRegistry() {
        return registry;
    }

    /**
     * Return the minimum length of data to provide to analyzing methods based
     * on the document's content in order to check all the known MimeTypes.
     *
     * @return the minimum length of data to provide.
     * @see #getMimeType(byte[])
     */
    public int getMinLength() {
        // This needs to be reasonably large to be able to correctly detect
        // things like XML root elements after initial comment and DTDs
        return 64 * 1024;
    }

    /**
     * Add the specified mime-type in the repository.
     *
     * @param type is the mime-type to add.
     */
    void add(MimeType type) {
        registry.addType(type.getType());
        types.put(type.getType(), type);

        // Update the magics index...
        if (type.hasMagic()) {
            magics.addAll(type.getMagics());
        }

        // Update the xml (xmlRoot) index...
        if (type.hasRootXML()) {
            xmls.add(type);
        }
    }

    /**
     * Called after all configured types have been loaded.
     * Initializes the magics and xmls sets.
     */
    void init() {
        for (MimeType type : types.values()) {
            magics.addAll(type.getMagics());
            if (type.hasRootXML()) {
                xmls.add(type);
            }
        }
        Collections.sort(magics);
        Collections.sort(xmls);
    }

    /**
     * Automatically detects the MIME type of a document based on magic
     * markers in the stream prefix and any given metadata hints.
     * <p>
     * The given stream is expected to support marks, so that this method
     * can reset the stream to the position it was in before this method
     * was called.
     *
     * @param input    document stream, or <code>null</code>
     * @param metadata metadata hints
     * @return MIME type of the document
     * @throws IOException if the document stream could not be read
     */
    @Override
    public MediaType detect(TikaInputStream tis, Metadata metadata, ParseContext parseContext)
            throws IOException {
        List<MimeType> possibleTypes = null;
        // content with no magic that is not text: a text type from a name or header can't win
        boolean binaryContent = false;
        boolean opensLikeJson = false;
        MediaType jsonHint = null;

        // Get type based on magic prefix
        if (tis != null) {
            int toRead = getMinLength();
            // Only a measured length may shrink the read: a lying declared
            // Content-Length would silently truncate the magic prefix.
            if (tis.hasReliableLength()) {
                long known = tis.getLength() - tis.getPosition();
                if (known >= 0 && known < toRead) {
                    toRead = (int) known;
                }
            }
            tis.mark(getMinLength());
            try {
                byte[] prefix = readMagicHeader(tis, toRead);
                possibleTypes = getMimeType(prefix);
                binaryContent = isRoot(possibleTypes) && looksBinary(prefix);
                opensLikeJson = opensLikeJson(prefix);
            } finally {
                tis.reset();
            }
        }

        // Get type based on resourceName hint (if available)
        String resourceName = metadata.get(TikaCoreProperties.RESOURCE_NAME_KEY);
        if (resourceName != null) {
            String name = null;
            boolean isHttp = false;

            // Deal with a URI or a path name in as the resource  name
            // A space guarantees URISyntaxException; skip the constructor (and its
            // exception fill-in) for that common embedded-resource case.
            if (resourceName.indexOf(' ') >= 0) {
                name = resourceName;
            } else {
                try {
                    URI uri = new URI(resourceName);
                    String scheme = uri.getScheme();
                    isHttp = scheme != null && scheme.startsWith("http"); // http or https
                    String path = uri.getPath();
                    if (path != null) {
                        int slash = path.lastIndexOf('/');
                        if (slash + 1 < path.length()) {
                            name = path.substring(slash + 1);
                        }
                    }
                } catch (URISyntaxException e) {
                    name = resourceName;
                }
            }
            if (name != null) {
                MimeType hint = getMimeType(name);

                // For server-side scripting languages, we cannot rely on the filename to detect
                // the mime type
                if (!(isHttp && hint.isInterpreted()) && !(binaryContent && isTextBased(hint))) {
                    // If we have some types based on mime magic, try to specialise
                    //  and/or select the type based on that
                    // Otherwise, use the type identified from the name
                    possibleTypes = applyHint(possibleTypes, hint);
                    if (isJson(hint.getType())) {
                        jsonHint = hint.getType();
                    }
                }
            }
        }

        // Get type based on metadata hint (if available)
        String typeName = metadata.get(HttpHeaders.CONTENT_TYPE);
        if (typeName != null) {
            try {
                MimeType hint = forName(typeName);
                if (!(binaryContent && isTextBased(hint))) {
                    possibleTypes = applyHint(possibleTypes, hint);
                    if (jsonHint == null && isJson(hint.getType())) {
                        jsonHint = hint.getType();
                    }
                }
            } catch (MimeTypeException e) {
                // Malformed type name, ignore
            }
        }

        if (possibleTypes == null || possibleTypes.isEmpty()) {
            // Report that we don't know what it is
            return MediaType.OCTET_STREAM;
        }
        MediaType detected = possibleTypes.get(0).getType();
        // JSON has no magic, so a JSON document with an html tag inside a string
        // value matches the "<html" magic. A JSON name or Content-Type hint wins
        // over that when the content opens like JSON; real html opens with '<'.
        if (jsonHint != null && opensLikeJson && MediaType.TEXT_HTML.equals(detected)) {
            return jsonHint;
        }
        return detected;
    }

    private boolean isJson(MediaType type) {
        return MediaType.application("json").equals(type)
                || registry.isSpecializationOf(type, MediaType.application("json"));
    }

    /** True if the first token, after an optional UTF-8 BOM and whitespace, opens an object or array. */
    private static boolean opensLikeJson(byte[] prefix) {
        int i = startsWithUtf8Bom(prefix) ? UTF8_BOM_LENGTH : 0;
        while (i < prefix.length && isJsonWhitespace(prefix[i])) {
            i++;
        }
        return i < prefix.length && (prefix[i] == '{' || prefix[i] == '[');
    }

    /** The four whitespace characters JSON allows between tokens (RFC 8259). */
    private static boolean isJsonWhitespace(byte b) {
        return b == ' ' || b == '\t' || b == '\n' || b == '\r';
    }

    /**
     * Use the MimeType hint to try to clarify or specialise the current
     * possible types list.
     * If the hint is a specialised form, use that instead
     * If there are multiple possible types, use the hint to select one
     */
    private boolean isRoot(List<MimeType> possibleTypes) {
        return possibleTypes.size() == 1 && rootMimeType.equals(possibleTypes.get(0));
    }

    private List<MimeType> applyHint(List<MimeType> possibleTypes, MimeType hint) {
        if (possibleTypes == null || possibleTypes.isEmpty()) {
            return Collections.singletonList(hint);
        } else {
            for (final MimeType type : possibleTypes) {
                if (hint.equals(type)) {
                    return Collections.singletonList(hint);
                }
                // a message type's magic is the verdict: prose named .emlx is not mail, though
                // prose named .java is still java source (no magic can tell)
                if (registry.isSpecializationOf(hint.getType(), type.getType())
                        && !(MediaType.TEXT_PLAIN.equals(type.getType())
                        && registry.isSpecializationOf(hint.getType(), TEXT_BASED_MESSAGE))) {
                    return Collections.singletonList(hint);
                }
            }
        }

        // Hint didn't help, sorry
        return possibleTypes;
    }
}
