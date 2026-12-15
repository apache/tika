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
package org.apache.tika.parser.ocr;

import static java.nio.charset.StandardCharsets.US_ASCII;
import static java.nio.charset.StandardCharsets.UTF_8;
import static org.apache.tika.sax.XHTMLContentHandler.XHTML;

import java.awt.Image;
import java.awt.image.BufferedImage;
import java.io.BufferedReader;
import java.io.File;
import java.io.FileInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.io.Reader;
import java.nio.charset.CharacterCodingException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.concurrent.TimeUnit;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import javax.imageio.ImageIO;

import org.apache.commons.io.IOUtils;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.xml.sax.Attributes;
import org.xml.sax.ContentHandler;
import org.xml.sax.SAXException;
import org.xml.sax.helpers.AttributesImpl;
import org.xml.sax.helpers.DefaultHandler;

import org.apache.tika.annotation.TikaComponent;
import org.apache.tika.config.ConfigDeserializer;
import org.apache.tika.config.Initializable;
import org.apache.tika.config.JsonConfig;
import org.apache.tika.config.ParseContextConfig;
import org.apache.tika.config.ParseTimeout;
import org.apache.tika.config.RequestConfigurable;
import org.apache.tika.config.TempLimits;
import org.apache.tika.exception.TikaConfigException;
import org.apache.tika.exception.TikaException;
import org.apache.tika.exception.TikaTimeoutException;
import org.apache.tika.io.IsolatedInput;
import org.apache.tika.io.TemporaryResources;
import org.apache.tika.io.TikaInputStream;
import org.apache.tika.layout.ConfidenceRollup;
import org.apache.tika.layout.PositionedBlock;
import org.apache.tika.layout.PositionedLine;
import org.apache.tika.layout.PositionedParagraph;
import org.apache.tika.layout.PositionedTextEmitter;
import org.apache.tika.layout.PositionedWord;
import org.apache.tika.metadata.Metadata;
import org.apache.tika.metadata.Property;
import org.apache.tika.metadata.TikaPagedText;
import org.apache.tika.mime.MediaType;
import org.apache.tika.parser.AbstractExternalProcessParser;
import org.apache.tika.parser.ParseContext;
import org.apache.tika.parser.enricher.OcrRegions;
import org.apache.tika.parser.enricher.OcrWarnings;
import org.apache.tika.parser.enricher.TextRecognizer;
import org.apache.tika.sax.XHTMLContentHandler;
import org.apache.tika.utils.ProcessUtils;
import org.apache.tika.utils.StringUtils;
import org.apache.tika.utils.XMLReaderUtils;

/**
 * TesseractOCRParser powered by tesseract-ocr engine. To enable this parser,
 * create a {@link TesseractOCRConfig} object and pass it through a
 * ParseContext. Tesseract-ocr must be installed and on system path or the path
 * to its root folder must be provided:
 * <p>
 * TesseractOCRConfig config = new TesseractOCRConfig();<br>
 * //Needed if tesseract is not on system path<br>
 * config.setTesseractPath(tesseractFolder);<br>
 * parseContext.set(TesseractOCRConfig.class, config);<br>
 * </p>
 */
@RequestConfigurable
// name pinned: the documented "text-recognizers" selector for this engine
@TikaComponent(name = "tesseract-ocr-parser")
public class TesseractOCRParser extends AbstractExternalProcessParser
        implements Initializable, TextRecognizer {

    public static final String TESS_META = "tess:";
    public static final Property IMAGE_ROTATION = Property.externalRealSeq(TESS_META + "rotation");
    public static final Property IMAGE_MAGICK =
            Property.externalBooleanSeq(TESS_META + "image-magick-processed");
    private static final String TESSDATA_PREFIX = "TESSDATA_PREFIX";
    private static final String FORM_FEED = "\f";
    private static final char[] NEW_LINE = {'\n'};
    /** The {@code ocr-system} of tesseract's hOCR: its name and version. */
    public static final Property OCR_SYSTEM = Property.externalText(TESS_META + "ocr-system");
    private static final String LAYOUT_UNREADABLE = "layout-unreadable";
    private static final String LAYOUT_INCOMPLETE = "layout-incomplete";
    // provisional: to be set from a corpus run
    private static final float LOW_CONFIDENCE = 0.5f;
    private static final String NOT_ACCEPTED = "TesseractOCRParser input is not an image tesseract accepts";
    private static final String NOT_READ_AS_IMAGE = "TesseractOCRParser input was not read as an image";
    // what tesseract reports for each file it opens from a list of image names
    private static final Pattern LIST_PAGE = Pattern.compile("(?m)^Page \\d+ : (.*)$");
    private static final String STDIN = "-";

    public static final Property
            PSM0_PAGE_NUMBER = Property.externalInteger(TESS_META + "page-number");
    public static final Property
            PSM0_ORIENTATION = Property.externalInteger(TESS_META + "orientation");
    public static final Property PSM0_ROTATE = Property.externalInteger(TESS_META + "rotate");
    public static final Property PSM0_ORIENTATION_CONFIDENCE = Property.externalReal(TESS_META +
            "orientation-confidence");
    public static final Property PSM0_SCRIPT = Property.externalText(TESS_META + "script");
    public static final Property PSM0_SCRIPT_CONFIDENCE = Property.externalReal(TESS_META +
            "script-confidence");

    private static final Logger LOG = LoggerFactory.getLogger(TesseractOCRParser.class);
    private static final Object[] LOCK = new Object[0];
    private static final long STREAM_JOIN_MILLIS = 10000;
    private static final long serialVersionUID = -8167538283213097265L;
    private static final Set<MediaType> SUPPORTED_TYPES = Collections.unmodifiableSet(new HashSet<>(
            Arrays.asList(MediaType.image("png"), MediaType.image("jpeg"),
                    MediaType.image("tiff"), MediaType.image("bmp"), MediaType.image("gif"),
                    MediaType.image("jp2"), MediaType.image("jpx"),
                    MediaType.image("x-portable-pixmap"))));

    private static volatile boolean HAS_WARNED = false;


    private volatile boolean hasCheckedForImageMagick = false;

    //if a user specifies a custom tess path or tessdata path
    //load the available languages at initialization time
    private final Set<String> langs = new HashSet<>();
    private TesseractOCRConfig defaultConfig = new TesseractOCRConfig();
    private boolean hasTesseract;
    private boolean hasImageMagick;
    private ImagePreprocessor imagePreprocessor;

    public TesseractOCRParser() throws TikaConfigException {
        initialize();
    }

    public TesseractOCRParser(TesseractOCRConfig tesseractOCRConfig) throws TikaConfigException {
        this.defaultConfig = tesseractOCRConfig;
        initialize();
    }

    /**
     * Constructor for JSON configuration.
     * Requires Jackson on the classpath.
     *
     * @param jsonConfig JSON configuration
     */
    public TesseractOCRParser(JsonConfig jsonConfig) throws TikaConfigException {
        this(ConfigDeserializer.buildConfig(jsonConfig, TesseractOCRConfig.class));
    }

    public static String getImageMagickProg() {
        return System.getProperty("os.name").startsWith("Windows") ? "magick" : "convert";
    }

    public static String getTesseractProg() {
        return System.getProperty("os.name").startsWith("Windows") ? "tesseract.exe" : "tesseract";
    }

    @Override
    public Set<MediaType> getSupportedTypes(ParseContext context) {
        // If Tesseract is installed, offer our supported image types
        TesseractOCRConfig config = context.get(TesseractOCRConfig.class);
        if (hasTesseract) {
            if (config == null || !config.isSkipOcr()) {
                return SUPPORTED_TYPES;
            }
        }
        // Otherwise don't advertise anything, so the other image parsers
        //  can be selected instead
        return Collections.emptySet();
    }

    private void setEnv(ProcessBuilder pb) {
        Map<String, String> env = pb.environment();

        if (!StringUtils.isBlank(defaultConfig.getTessdataPath())) {
            env.put(TESSDATA_PREFIX, absoluteDir(defaultConfig.getTessdataPath()));
        } else if (!StringUtils.isBlank(defaultConfig.getTesseractPath())) {
            //adding tessdata is required for at least >= 4.x
            env.put(TESSDATA_PREFIX, absoluteDir(defaultConfig.getTesseractPath()) + "tessdata");
        }
    }

    public boolean hasTesseract() throws TikaConfigException {
        // Fetch where the config says to find Tesseract
        String tesseract = defaultConfig.getTesseractPath() + getTesseractProg();
        String tesseractPath = defaultConfig.getTesseractPath();

        if (!StringUtils.isBlank(tesseractPath) && !Files.isDirectory(Paths.get(tesseractPath))) {
            throw new TikaConfigException("tesseractPath (" + tesseractPath + ") " +
                    "doesn't point to an existing directory");
        }

        // Try running Tesseract from there, and see if it exists + works
        String[] checkCmd = {tesseract};
        boolean hasTesseract = ProcessUtils.checkCommand(checkCmd);
        LOG.debug("hasTesseract (path: " + Arrays.toString(checkCmd) + "): " + hasTesseract);
        return hasTesseract;
    }

    synchronized boolean hasImageMagick() throws TikaConfigException {
        if (hasCheckedForImageMagick) {
            return hasImageMagick;
        }
        // Fetch where the config says to find ImageMagick Program
        String imageMagickPath = defaultConfig.getImageMagickPath();
        String fullImageMagickPath = imageMagickPath + getImageMagickProg();

        //check that directory exists
        if (!StringUtils.isBlank(imageMagickPath) &&
                !Files.isDirectory(Paths.get(imageMagickPath))) {
            throw new TikaConfigException("imageMagickPath (" + imageMagickPath + ") " +
                    "doesn't point to an existing directory");
        }

        // Try running ImageMagick program from there, and see if it exists + works
        String[] checkCmd = {fullImageMagickPath};
        this.hasImageMagick = ProcessUtils.checkCommand(checkCmd);
        if (!this.hasImageMagick) {
            LOG.debug("ImageMagick does not appear to be installed " + "(commandline: " +
                    fullImageMagickPath + ")");
        }
        hasCheckedForImageMagick = true;
        return hasImageMagick;

    }

    public void parse(Image image, ContentHandler handler, Metadata metadata, ParseContext context)
            throws IOException, SAXException, TikaException {
        try (TemporaryResources tmp = new TemporaryResources()) {
            TempLimits.apply(tmp, context);
            int w = image.getWidth(null);
            int h = image.getHeight(null);
            BufferedImage bImage = new BufferedImage(w, h, BufferedImage.TYPE_INT_RGB);
            File file = tmp.createTemporaryFile();
            try (OutputStream fos = tmp.newOutputStream(file.toPath())) {
                ImageIO.write(bImage, "png", fos);
            }
            try (TikaInputStream tis = TikaInputStream.get(file.toPath())) {
                parse(tis, handler, metadata, context);
            }
        }
    }

    @Override
    public void parse(TikaInputStream tis, ContentHandler handler, Metadata metadata,
                      ParseContext parseContext) throws IOException, SAXException, TikaException {
        TesseractOCRConfig config = getConfig(parseContext);

        // If Tesseract is not on the path with the current config, do not try to run OCR
        // getSupportedTypes shouldn't have listed us as handling it, so this should only
        //  occur if someone directly calls this parser, not via DefaultParser or similar
        if (!hasTesseract || config.isSkipOcr()) {
            return;
        }

        //if you haven't checked yet, and a per file config requests imagemagick
        //and if the default is not to use image processing
        if (!hasCheckedForImageMagick && (config.isEnableImagePreprocessing() || config.isApplyRotation())) {
            hasImageMagick = hasImageMagick();
        }

        if (hasImageMagick && imagePreprocessor == null) {
            imagePreprocessor = new ImagePreprocessor(defaultConfig.getImageMagickPath() + getImageMagickProg());
        }

        try (TemporaryResources tmp = new TemporaryResources()) {
            TikaInputStream tikaStream = TikaInputStream.get(tis, tmp, metadata);
            // callers hand over streams no extractor has seen
            TempLimits.apply(tikaStream, parseContext);

            //trigger the spooling to a tmp file if the stream wasn't
            //already a TikaInputStream that contained a file
            tikaStream.getPath();
            //this is the text output file name specified on the tesseract
            //commandline.  The actual output file name will have a suffix added.
            File tmpOCROutputFile = tmp.createTemporaryFile();
            ContentHandler baseHandler = config.getInlineImageText().route(handler, metadata, parseContext);
            XHTMLContentHandler xhtml = new XHTMLContentHandler(baseHandler, metadata, parseContext);
            xhtml.startDocument();
            parse(tikaStream, tmpOCROutputFile, xhtml, metadata, parseContext, config);
            xhtml.endDocument();
        }
    }

    @Override
    public boolean recognizesText(ParseContext context) {
        if (!hasTesseract) {
            return false;
        }
        try {
            return !getConfig(context).isSkipOcr();
        } catch (TikaConfigException | IOException e) {
            // parse() surfaces the broken config; for the question asked, nothing is recognized
            return false;
        }
    }

    TesseractOCRConfig getConfig(ParseContext parseContext) throws TikaConfigException, IOException {
        if (parseContext.hasJsonConfig("tesseract-ocr-parser")) {
            // per-request JSON may not set the @OperatorOnly paths or otherTesseractConfig
            return ParseContextConfig.getConfig(
                    parseContext,
                    "tesseract-ocr-parser",
                    TesseractOCRConfig.class,
                    defaultConfig);
        }

        // Fall back to old-style ParseContext config for backward compatibility
        TesseractOCRConfig userConfig = parseContext.get(TesseractOCRConfig.class);
        if (userConfig != null) {
            return userConfig;
        }
        return defaultConfig;
    }

    private void parse(TikaInputStream tikaInputStream, File tmpOCROutputFile,
                       ContentHandler xhtml,
                       Metadata metadata, ParseContext parseContext, TesseractOCRConfig config)
            throws IOException, SAXException, TikaException {
        warnOnFirstParse();
        validateLangString(config.getLanguage());

        boolean psm0 = config.getPageSegMode().equals("0");
        // tesseract appends the output type to the output file name
        File tmpTxtOutput = new File(tmpOCROutputFile.getAbsolutePath() + (psm0 ? ".osd" : ".txt"));
        File tmpHocrOutput = new File(tmpOCROutputFile.getAbsolutePath() + ".hocr");
        try {
            Path input = tikaInputStream.getPath();
            long size = tikaInputStream.getLength();

            if (size >= config.getMinFileSizeToOcr() && size <= config.getMaxFileSizeToOcr()) {
                requireAccepted(input);

                // Process image
                if (config.isEnableImagePreprocessing() || config.isApplyRotation()) {
                    if (!hasImageMagick) {
                        LOG.warn(
                                "User has selected to preprocess images, " +
                                        "but I can't find ImageMagick." +
                                        "Backing off to original file.");
                        doOCR(input.toFile(), tmpOCROutputFile, config, parseContext);
                    } else {
                        // copy the contents of the original input file into a temporary file
                        // which will be preprocessed for OCR

                        try (TemporaryResources tmp = new TemporaryResources()) {
                            TempLimits.apply(tmp, parseContext);
                            Path tmpFile = tmp.createTempFile();
                            try (OutputStream os = tmp.newOutputStream(tmpFile)) {
                                Files.copy(input, os);
                            }
                            imagePreprocessor.process(tmpFile, tmpFile, metadata, config);
                            doOCR(tmpFile.toFile(), tmpOCROutputFile, config, parseContext);
                        }
                    }
                } else {
                    doOCR(input.toFile(), tmpOCROutputFile, config, parseContext);
                }

                if (psm0) {
                    if (tmpTxtOutput.exists()) {
                        try (InputStream is = new FileInputStream(tmpTxtOutput)) {
                            extractOSD(is, metadata);
                        }
                    }
                } else {
                    extract(tmpTxtOutput, tmpHocrOutput, xhtml, metadata, parseContext, config);
                }
            }
        } finally {
            tmpTxtOutput.delete();
            tmpHocrOutput.delete();
        }
    }

    void extract(File txt, File hocr, ContentHandler xhtml, Metadata metadata,
                         ParseContext parseContext, TesseractOCRConfig config)
            throws IOException, SAXException, TikaException {
        boolean detail = config.getOutputType().equals(TesseractOCRConfig.OUTPUT_TYPE.HOCR);
        // only the text output keeps the spacing
        boolean fromText = !detail && config.isPreserveInterwordSpacing();
        Layout layout = hocr.exists() ?
                readLayout(hocr, txt, config.getPageSeparator(), metadata, parseContext) : null;
        // word boxes are asked for by name; otherwise no word of the text is given up for layout
        if (layout == null || fromText || !detail && !layout.complete) {
            if (txt.exists()) {
                // a single page gets no page div: it is the image, or a page its container marks
                boolean markPages = config.getPageSeparator().isEmpty() && hasSecondPage(txt);
                try (InputStream is = new FileInputStream(txt)) {
                    extractOutput(is, xhtml, config.getPageSeparator(), markPages);
                }
            }
            return;
        }
        if (detail) {
            try (InputStream is = new FileInputStream(hocr)) {
                extractHOCROutput(is, xhtml, layout.pages > 1);
            }
            return;
        }
        boolean markPages = layout.pages > 1 && config.getPageSeparator().isEmpty();
        PositionedTextEmitter emitter =
                new PositionedTextEmitter(xhtml, markPages, config.getPageSeparator());
        AttributesImpl attrs = new AttributesImpl();
        attrs.addAttribute("", "class", "class", "CDATA", "ocr");
        xhtml.startElement(XHTML, "div", "div", attrs);
        // readLayout read it to the end; what is thrown now comes from the handler
        try (Reader reader = Files.newBufferedReader(hocr.toPath(), UTF_8)) {
            HOCRReader.read(reader, emitter::page);
        }
        xhtml.endElement(XHTML, "div", "div");
    }

    // tesseract's own hOCR, without its header
    void extractHOCROutput(InputStream is, ContentHandler xhtml, boolean markPages)
            throws TikaException, IOException, SAXException {
        AttributesImpl attrs = new AttributesImpl();
        attrs.addAttribute("", "class", "class", "CDATA", "ocr");
        xhtml.startElement(XHTML, "div", "div", attrs);
        // its own context: the doctype of tesseract's output is not a reference in the image
        XMLReaderUtils.parseSAX(new HOCRReader.XmlCharFilter(new InputStreamReader(is, UTF_8)),
                new HOCRPassThroughHandler(xhtml, markPages), new ParseContext());
        xhtml.endElement(XHTML, "div", "div");
    }

    private static final class HOCRPassThroughHandler extends DefaultHandler {
        private static final Set<String> IGNORE = Set.of("html", "head", "title", "meta", "body");
        private final ContentHandler xhtml;
        private final boolean markPages;
        private int depth;
        private int pageDepth = -1;

        HOCRPassThroughHandler(ContentHandler xhtml, boolean markPages) {
            this.xhtml = xhtml;
            this.markPages = markPages;
        }

        @Override
        public void startElement(String uri, String local, String name, Attributes attributes)
                throws SAXException {
            if (!IGNORE.contains(name)) {
                if (markPages && pageDepth < 0 && "ocr_page".equals(attributes.getValue("class"))) {
                    startPage(xhtml);
                    pageDepth = depth;
                }
                depth++;
                xhtml.startElement(uri, local, name, attributes);
            }
        }

        @Override
        public void endElement(String uri, String local, String name) throws SAXException {
            if (!IGNORE.contains(name)) {
                xhtml.endElement(uri, local, name);
                if (--depth == pageDepth) {
                    xhtml.endElement(XHTML, "div", "div");
                    pageDepth = -1;
                }
            }
        }

        @Override
        public void characters(char[] ch, int start, int length) throws SAXException {
            // outside the page is the header and its indentation
            if (depth > 0) {
                xhtml.characters(ch, start, length);
            }
        }
    }

    /**
     * @param complete the layout has every word of the text output, in its order
     */
    private record Layout(int pages, boolean complete) {
    }

    /**
     * Reads the hOCR through once and records what it says of each page's words.
     *
     * @return null if the hOCR cannot be read
     */
    private Layout readLayout(File hocr, File txt, String pageSeparator, Metadata metadata,
                              ParseContext parseContext) throws IOException, TikaException {
        List<ConfidenceRollup> rollups = new ArrayList<>();
        // count and hash of the words in order
        long[] words = new long[2];
        String ocrSystem;
        try (Reader reader = Files.newBufferedReader(hocr.toPath(), UTF_8)) {
            ocrSystem = HOCRReader.read(reader, page -> {
                rollups.add(ConfidenceRollup.of(page, LOW_CONFIDENCE));
                for (PositionedBlock block : page.blocks()) {
                    for (PositionedParagraph paragraph : block.paragraphs()) {
                        for (PositionedLine line : paragraph.lines()) {
                            for (PositionedWord word : line.words()) {
                                fold(words, word.text(), 0, word.text().length());
                            }
                        }
                    }
                }
            });
        } catch (TikaTimeoutException e) {
            throw e;
        } catch (SAXException | TikaException | CharacterCodingException e) {
            LOG.warn("could not read tesseract's hOCR; using its text", e);
            OcrWarnings.add(parseContext, metadata, LAYOUT_UNREADABLE);
            return null;
        }
        // on a page its layout pass calls empty, tesseract can still write words to the text
        boolean complete = !txt.exists() || Arrays.equals(words, wordsOf(txt, pageSeparator));
        if (!complete) {
            OcrWarnings.add(parseContext, metadata, LAYOUT_INCOMPLETE);
        }
        if (ocrSystem != null) {
            metadata.set(OCR_SYSTEM, ocrSystem);
        }
        // one page is the image itself, which its container may have placed on a page
        Integer page = rollups.size() == 1 ? metadata.getInt(TikaPagedText.PAGE_NUMBER) : null;
        for (int i = 0; i < rollups.size(); i++) {
            ConfidenceRollup rollup = rollups.get(i);
            OcrRegions.add(parseContext, metadata, page == null ? i + 1 : page,
                    page != null, rollup.wordCount(), rollup.mean(), rollup.lowRatio());
        }
        return new Layout(rollups.size(), complete);
    }

    private static void fold(long[] words, String s, int start, int end) {
        words[0]++;
        long hash = 0;
        for (int i = start; i < end; i++) {
            hash = 31 * hash + s.charAt(i);
        }
        words[1] = 31 * words[1] + hash;
    }

    // as fold() has them: the text output split at white space, without its page separators
    private static long[] wordsOf(File txt, String pageSeparator) throws IOException {
        long[] words = new long[2];
        String text = new String(Files.readAllBytes(txt.toPath()), UTF_8);
        if (!pageSeparator.isEmpty()) {
            text = text.replace(pageSeparator, " ");
        }
        int start = -1;
        for (int i = 0; i <= text.length(); i++) {
            if (i == text.length() || Character.isWhitespace(text.charAt(i))) {
                if (start >= 0) {
                    fold(words, text, start, i);
                    start = -1;
                }
            } else if (start < 0) {
                start = i;
            }
        }
        return words;
    }

    // anything after a form feed, which tesseract writes between pages or, in older
    // versions, after each page
    private static boolean hasSecondPage(File output) throws IOException {
        boolean found = false;
        try (Reader reader = new BufferedReader(
                new InputStreamReader(new FileInputStream(output), UTF_8))) {
            for (int c = reader.read(); c != -1; c = reader.read()) {
                if (found) {
                    return true;
                }
                found = c == '\f';
            }
        }
        return false;
    }

    private void extractOSD(InputStream is, Metadata metadata) throws IOException {
        Matcher matcher = Pattern.compile("^([^:]+):\\s*(.*)").matcher("");
        try (BufferedReader reader = new BufferedReader(new InputStreamReader(is, UTF_8))) {
            String line = reader.readLine();
            while (line != null) {
                if (matcher.reset(line).find()) {
                    String k = matcher.group(1);
                    String v = matcher.group(2).trim();

                    switch (k) {
                        case "Page number":
                            metadata.set(PSM0_PAGE_NUMBER, Integer.parseInt(v));
                            break;
                        case "Orientation in degrees":
                        case "Rotate": // Handle Tesseract 5.x+
                            int rotationValue = Integer.parseInt(v);
                            metadata.set(PSM0_ORIENTATION, rotationValue);
                            metadata.set(PSM0_ROTATE, rotationValue);
                            metadata.add(IMAGE_ROTATION, String.valueOf((double) rotationValue));
                            break;
                        case "Orientation confidence":
                            metadata.set(PSM0_ORIENTATION_CONFIDENCE, Double.parseDouble(v));
                            break;
                        case "Script":
                            metadata.set(PSM0_SCRIPT, v);
                            break;
                        case "Script confidence":
                            metadata.set(PSM0_SCRIPT_CONFIDENCE, Double.parseDouble(v));
                            break;
                    }
                }
                line = reader.readLine();
            }
        }
    }

    private void warnOnFirstParse() {
        if (!hasWarned()) {
            warn();
        }
    }

    /**
     * Run external tesseract-ocr process.
     *
     * @param input  File to be ocred
     * @param output File to collect ocr result
     * @param config Configuration of tesseract-ocr engine
     * @throws TikaException if the extraction timed out
     * @throws IOException   if an input error occurred
     */
    private void doOCR(File input, File output, TesseractOCRConfig config, ParseContext parseContext)
            throws IOException, TikaException {
        // rechecked here: with preprocessing this is ImageMagick's output
        String format = TesseractInput.format(input.toPath());
        if (format == null) {
            throw new TikaException(NOT_ACCEPTED);
        }
        // Tesseract reads an input Leptonica cannot identify as a list of image names, paths
        // or URLs, and OCRs each (CVE-2026-149058). Named on stdin, the document's bytes reach
        // only the image reader. A tiff named that way yields only its first page, so it is
        // given directly; see TesseractInput for why that holds.
        boolean nameOnStdin = defaultConfig.isInputNameOnStdin() && !TesseractInput.TIFF.equals(format);
        try (IsolatedInput isolated = IsolatedInput.of(input.toPath(), parseContext)) {
            runTesseract(isolated.getPath(), nameOnStdin, output, config, parseContext);
        }
    }

    private static void requireAccepted(Path input) throws IOException, TikaException {
        if (!TesseractInput.isAccepted(input)) {
            throw new TikaException(NOT_ACCEPTED);
        }
    }

    /**
     * @param image       the image, alone in its directory
     * @param nameOnStdin whether tesseract reads the image's name from stdin, or as an argument
     */
    void runTesseract(Path image, boolean nameOnStdin, File output, TesseractOCRConfig config,
                              ParseContext parseContext)
            throws IOException, TikaException {
        // relative to the working directory
        String name = image.getFileName().toString();
        byte[] stdin = nameOnStdin ? (name + "\n").getBytes(US_ASCII) : null;

        List<String> cmd = command(nameOnStdin ? STDIN : name, nameOnStdin, output, config);
        LOG.debug("Tesseract command: " + String.join(" ", cmd));

        ProcessBuilder pb = new ProcessBuilder(cmd);
        setEnv(pb);
        // runs in the image's directory, which holds nothing else: a relative name read
        // from a list resolves to nothing
        pb.directory(image.getParent().toFile());

        Process process = null;
        String id = null;
        long requestedMillis = config.getTimeoutMillis();
        long timeoutMillis = ParseTimeout.getOrCreate(parseContext).budgetFor(requestedMillis);
        try {
            process = pb.start();
            id = register(process);
            String err = runOCRProcess(process, stdin, nameOnStdin ? name : null, parseContext,
                    requestedMillis, timeoutMillis);
            // with a page number, tesseract exits 0 on a tiff it could not open
            if (!nameOnStdin && err.contains("Error in ") && isEmpty(output)) {
                throw new TikaException("TesseractOCRParser could not read the image: " + err);
            }
            ParseTimeout.checkpoint(parseContext);
        } finally {
            if (process != null) {
                process.destroyForcibly();
            }
            if (id != null) {
                release(id);
            }
        }
    }

    // tesseract adds the output type to the name; its hOCR has a header whatever it read
    private static boolean isEmpty(File output) {
        File[] written = output.getParentFile().listFiles(
                (dir, n) -> n.startsWith(output.getName() + ".") && !n.endsWith(".hocr"));
        if (written == null) {
            return true;
        }
        for (File f : written) {
            if (f.length() > 0) {
                return false;
            }
        }
        return true;
    }

    List<String> command(String input, boolean nameOnStdin, File output,
                         TesseractOCRConfig config) {
        List<String> cmd = new ArrayList<>(
                Arrays.asList(tesseractCommand(), input,
                        output.getAbsolutePath(), "--psm", config.getPageSegMode()));
        // stream_filelist: stdin is a list of names. The page number is an index into that
        // list, so an operator's value would skip the one entry; -1 reads them all.
        List<String> stdinOptions = nameOnStdin ?
                Arrays.asList("-c", "stream_filelist=1", "-c", "tessedit_page_number=-1") :
                Collections.emptyList();
        //if --psm == 0, don't add anything else to the command line
        if ("0".equals(config.getPageSegMode())) {
            cmd.addAll(stdinOptions);
            return cmd;
        }
        if (!StringUtils.isBlank(config.getLanguage())) {
            cmd.add("-l");
            cmd.add(config.getLanguage());
        }
        for (Map.Entry<String, String> entry : config.getOtherTesseractConfig().entrySet()) {
            cmd.add("-c");
            cmd.add(entry.getKey() + "=" + entry.getValue());
        }
        // after the user's settings: tesseract uses the last value given
        cmd.addAll(stdinOptions);
        // the config file name (e.g. "txt") must come last: tesseract reads every argument
        // after it as another config file
        // with no separator configured, a form feed separates pages; extractOutput consumes it
        String pageSeparator = config.getPageSeparator().isEmpty() ? FORM_FEED : config.getPageSeparator();
        cmd.addAll(Arrays.asList("-c", "page_separator=" + pageSeparator, "-c",
                (config.isPreserveInterwordSpacing()) ? "preserve_interword_spaces=1" :
                        "preserve_interword_spaces=0",
                "txt"));
        if (config.isLayout() || config.getOutputType() == TesseractOCRConfig.OUTPUT_TYPE.HOCR) {
            cmd.add("hocr");
        }
        return cmd;
    }

    // absolute: the process does not run in this JVM's working directory
    private String tesseractCommand() {
        String dir = defaultConfig.getTesseractPath();
        if (StringUtils.isBlank(dir)) {
            return getTesseractProg();
        }
        return Paths.get(dir, getTesseractProg()).toAbsolutePath().toString();
    }

    private static String absoluteDir(String dir) {
        return Paths.get(dir).toAbsolutePath() + File.separator;
    }

    /**
     * @param listName the one name tesseract may report opening from a list, or null if it
     *                 was given no list
     * @return what the process wrote to stderr
     */
    private String runOCRProcess(Process process, byte[] stdin, String listName,
                                 ParseContext parseContext, long requestedMillis, long timeoutMillis)
            throws IOException, TikaException {
        try (OutputStream os = process.getOutputStream()) {
            if (stdin != null) {
                os.write(stdin);
            }
        }
        InputStream out = process.getInputStream();
        InputStream err = process.getErrorStream();
        StringBuilder outBuilder = new StringBuilder();
        StringBuilder errBuilder = new StringBuilder();
        Thread outThread = logStream(out, outBuilder);
        Thread errThread = logStream(err, errBuilder);
        outThread.start();
        errThread.start();

        int exitValue = Integer.MIN_VALUE;
        try {
            boolean finished = ProcessUtils.waitForWithHeartbeat(process, parseContext, timeoutMillis);
            if (!finished) {
                throw new TikaTimeoutException("TesseractOCRParser timeout", requestedMillis, timeoutMillis);
            }
            exitValue = process.exitValue();
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new TikaException("TesseractOCRParser interrupted", e);
        } catch (IllegalThreadStateException e) {
            //this _should_ never be thrown
            throw new TikaException("TesseractOCRParser timeout");
        }
        try {
            outThread.join(STREAM_JOIN_MILLIS);
            errThread.join(STREAM_JOIN_MILLIS);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new TikaException("TesseractOCRParser interrupted", e);
        }
        if (outThread.isAlive() || errThread.isAlive()) {
            throw new TikaException("TesseractOCRParser could not read the process output");
        }
        // before the exit value: whatever it opened, none of its output is handed back
        Matcher listed = LIST_PAGE.matcher(errBuilder);
        while (listed.find()) {
            if (!listed.group(1).equals(listName)) {
                throw new TikaException(NOT_READ_AS_IMAGE);
            }
        }
        if (exitValue > 0) {
            throw new TikaException(
                    "TesseractOCRParser bad exit value " + exitValue + " err msg: " +
                            errBuilder.toString());
        }
        return errBuilder.toString();
    }

    /**
     * Reads the contents of the given stream and write it to the given XHTML
     * content handler. The stream is closed once fully processed.
     *
     * @param tis Stream where is the result of ocr
     * @param xhtml  XHTML content handler
     * @param formFeeds whether form feeds separate the pages
     * @param markPages whether to wrap each page in a page div
     * @throws SAXException if the XHTML SAX events could not be handled
     * @throws IOException  if an input error occurred
     */
    private void extractOutput(InputStream tis, ContentHandler xhtml, String pageSeparator,
                               boolean markPages)
            throws SAXException, IOException {
        //        <div class="ocr"
        AttributesImpl attrs = new AttributesImpl();
        attrs.addAttribute("", "class", "class", "CDATA", "ocr");
        xhtml.startElement(XHTML, "div", "div", attrs);
        String text = new String(tis.readAllBytes(), UTF_8);
        // with no separator configured, tesseract was given a form feed
        char[] chars = text.toCharArray();
        String separator = pageSeparator.isEmpty() ? FORM_FEED : pageSeparator;
        int start = 0;
        while (start <= text.length()) {
            int end = text.indexOf(separator, start);
            boolean last = end < 0;
            if (last) {
                end = text.length();
                // older versions write the separator after the last page as well
                if (start > 0 && text.substring(start).isBlank()) {
                    break;
                }
            }
            if (start > 0 && !pageSeparator.isEmpty()) {
                xhtml.characters(pageSeparator.toCharArray(), 0, pageSeparator.length());
            }
            if (markPages) {
                startPage(xhtml);
            }
            paragraphs(text, chars, start, end, xhtml);
            if (markPages) {
                xhtml.endElement(XHTML, "div", "div");
            }
            if (last) {
                break;
            }
            start = end + separator.length();
        }
        xhtml.endElement(XHTML, "div", "div");
    }

    // tesseract's text has an empty line between paragraphs
    private static void paragraphs(String text, char[] chars, int start, int end,
                                   ContentHandler xhtml) throws SAXException {
        boolean inParagraph = false;
        boolean any = false;
        int line = start;
        while (line < end) {
            int eol = text.indexOf('\n', line);
            if (eol < 0 || eol > end) {
                eol = end;
            }
            if (text.substring(line, eol).isBlank()) {
                if (inParagraph) {
                    xhtml.endElement(XHTML, "p", "p");
                    inParagraph = false;
                }
            } else {
                if (inParagraph) {
                    xhtml.characters(NEW_LINE, 0, 1);
                } else {
                    // as plain text, the empty line is kept
                    if (any) {
                        xhtml.characters(NEW_LINE, 0, 1);
                    }
                    xhtml.startElement(XHTML, "p", "p", new AttributesImpl());
                    inParagraph = true;
                    any = true;
                }
                xhtml.characters(chars, line, eol - line);
            }
            line = eol + 1;
        }
        if (inParagraph) {
            xhtml.endElement(XHTML, "p", "p");
        }
    }

    private static void startPage(ContentHandler xhtml) throws SAXException {
        AttributesImpl attrs = new AttributesImpl();
        attrs.addAttribute("", "class", "class", "CDATA", "page");
        xhtml.startElement(XHTML, "div", "div", attrs);
    }

    /**
     * Starts a thread that reads the contents of the standard output or error
     * stream of the given process to not block the process. The stream is closed
     * once fully processed.
     */
    private Thread logStream(final InputStream tis, final StringBuilder out) {
        return new Thread(() -> {
            Reader reader = new InputStreamReader(tis, UTF_8);
            char[] buffer = new char[1024];
            try {
                for (int n = reader.read(buffer); n != -1; n = reader.read(buffer)) {
                    out.append(buffer, 0, n);
                }
            } catch (IOException e) {
                //swallow
            } finally {
                IOUtils.closeQuietly(tis);
            }

            LOG.debug("{}", out);
        });
    }

    @Override
    public void initialize() throws TikaConfigException {
        hasTesseract = hasTesseract();
        if (defaultConfig.isEnableImagePreprocessing()) {
            hasImageMagick = hasImageMagick();
        } else {
            hasImageMagick = false;
        }
        if (defaultConfig.isPreloadLangs()) {
            preloadLangs();
            if (!StringUtils.isBlank(defaultConfig.getLanguage())) {
                validateLangString(defaultConfig.getLanguage());
            }
        }
        imagePreprocessor = new ImagePreprocessor(defaultConfig.getImageMagickPath() + getImageMagickProg());
    }

    private void validateLangString(String language) throws TikaConfigException {
        Set<String> invalidlangs = new HashSet<>();
        Set<String> validLangs = new HashSet<>();
        TesseractOCRConfig.getLangs(language, validLangs, invalidlangs);
        if (invalidlangs.size() > 0) {
            throw new TikaConfigException("Invalid language code(s): " + invalidlangs);
        }
        if (langs.size() > 0) {
            for (String lang : validLangs) {
                if (!langs.contains(lang)) {
                    throw new TikaConfigException(
                            "tesseract does not have " + lang + " available. I see only: " + langs);
                }
            }
        }
    }

    public void checkInitialization()
            throws TikaConfigException {

        if (langs.size() > 0 && !StringUtils.isBlank(defaultConfig.getLanguage())) {
            if (!langs.contains(defaultConfig.getLanguage())) {
                throw new TikaConfigException("It doesn't look like tesseract has lang data for " +
                        defaultConfig.getLanguage() + ". " + "I see only: " + langs);
            }
        }
    }

    public Set<String> getLangs() {
        return langs;
    }

    protected boolean hasWarned() {
        if (HAS_WARNED) {
            return true;
        }
        synchronized (LOCK) {
            if (HAS_WARNED) {
                return true;
            }
            return false;
        }
    }

    protected void warn() {
        LOG.info("Tesseract is installed and is being invoked. " +
                "This can add greatly to processing time.  If you do not want tesseract " +
                "to be applied to your files see: " +
                "https://cwiki.apache.org/confluence/display/TIKA/TikaOCR#TikaOCR-disable-ocr");
        HAS_WARNED = true;
    }

    public void setOtherTesseractSettings(List<String> settings) throws TikaConfigException {
        for (String s : settings) {
            String[] bits = s.trim().split("\\s+");
            if (bits.length != 2) {
                throw new TikaConfigException(
                        "Expected space delimited key value pair." + " However, I found " +
                                bits.length + " bits.");
            }
            defaultConfig.addOtherTesseractConfig(bits[0], bits[1]);
        }
    }

    public List<String> getOtherTesseractSettings() {
        List<String> settings = new ArrayList<>();
        Map<String, String> sorted = new TreeMap<>(defaultConfig.getOtherTesseractConfig());
        for (Map.Entry<String, String> e :sorted.entrySet()) {
            settings.add(e.getKey() + " " + e.getValue());
        }
        return settings;
    }

    public TesseractOCRConfig getDefaultConfig() {
        return defaultConfig;
    }

    private void preloadLangs() {
        String[] args = new String[]{defaultConfig.getTesseractPath() + getTesseractProg(), "--list-langs"};

        ProcessBuilder pb = new ProcessBuilder(args);

        setEnv(pb);

        Process process = null;
        try {
            process = pb.start();
            getLangs(process, defaultConfig.getTimeoutMillis());
        } catch (TikaException | IOException e) {
            LOG.warn("Problem preloading langs", e);
        } finally {
            if (process != null) {
                process.destroyForcibly();
            }
        }
    }

    private void getLangs(Process process, long timeoutMillis) throws IOException, TikaException {
        process.getOutputStream().close();
        InputStream out = process.getInputStream();
        InputStream err = process.getErrorStream();
        StringBuilder outBuilder = new StringBuilder();
        StringBuilder errBuilder = new StringBuilder();
        Thread outThread = logStream(out, outBuilder);
        Thread errThread = logStream(err, errBuilder);
        outThread.start();
        errThread.start();

        int exitValue = Integer.MIN_VALUE;
        try {
            boolean finished = process.waitFor(timeoutMillis, TimeUnit.MILLISECONDS);
            if (!finished) {
                throw new TikaException("TesseractOCRParser timeout");
            }
            exitValue = process.exitValue();
            outThread.join(1000);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new TikaException("TesseractOCRParser interrupted", e);
        } catch (IllegalThreadStateException e) {
            //this _should_ never be thrown
            throw new TikaException("TesseractOCRParser timeout");
        }
        if (exitValue > 0) {
            throw new TikaException(
                    "TesseractOCRParser bad exit value " + exitValue + " err msg: " +
                            errBuilder.toString());
        }
        for (String line : outBuilder.toString().split("[\r\n]+")) {
            if (line.startsWith("List of available")) {
                continue;
            }
            langs.add(line.trim());
        }
    }
}
