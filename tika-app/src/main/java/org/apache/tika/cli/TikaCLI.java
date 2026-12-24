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
package org.apache.tika.cli;

import static java.nio.charset.StandardCharsets.UTF_8;

import java.io.BufferedReader;
import java.io.File;
import java.io.FileInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.io.OutputStreamWriter;
import java.io.PrintStream;
import java.io.PrintWriter;
import java.io.Serializable;
import java.io.UnsupportedEncodingException;
import java.io.Writer;
import java.lang.reflect.Field;
import java.net.URL;
import java.nio.file.Files;
import java.nio.file.InvalidPathException;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Map.Entry;
import java.util.Set;
import java.util.TreeSet;
import javax.xml.transform.OutputKeys;
import javax.xml.transform.TransformerConfigurationException;
import javax.xml.transform.sax.SAXTransformerFactory;
import javax.xml.transform.sax.TransformerHandler;
import javax.xml.transform.stream.StreamResult;

import org.apache.commons.io.input.CloseShieldInputStream;
import org.apache.commons.io.output.CloseShieldOutputStream;
import org.apache.logging.log4j.Level;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.xml.sax.ContentHandler;
import org.xml.sax.SAXException;
import org.xml.sax.helpers.DefaultHandler;

import org.apache.tika.Tika;
import org.apache.tika.async.cli.TikaAsyncCLI;
import org.apache.tika.config.EmbeddedLimits;
import org.apache.tika.config.TikaExtras;
import org.apache.tika.config.TimeoutLimits;
import org.apache.tika.config.loader.ComponentRegistry;
import org.apache.tika.config.loader.TikaLoader;
import org.apache.tika.detect.CompositeDetector;
import org.apache.tika.detect.Detector;
import org.apache.tika.digest.DigestDef;
import org.apache.tika.digest.DigesterFactory;
import org.apache.tika.exception.TikaException;
import org.apache.tika.gui.TikaGUI;
import org.apache.tika.io.TikaInputStream;
import org.apache.tika.language.detect.LanguageHandler;
import org.apache.tika.metadata.AccessPermissions;
import org.apache.tika.metadata.Audio;
import org.apache.tika.metadata.ClimateForecast;
import org.apache.tika.metadata.DWG;
import org.apache.tika.metadata.Database;
import org.apache.tika.metadata.DublinCore;
import org.apache.tika.metadata.Epub;
import org.apache.tika.metadata.ExternalProcess;
import org.apache.tika.metadata.FileSystem;
import org.apache.tika.metadata.Font;
import org.apache.tika.metadata.Geographic;
import org.apache.tika.metadata.Google;
import org.apache.tika.metadata.HTML;
import org.apache.tika.metadata.HttpHeaders;
import org.apache.tika.metadata.IDML;
import org.apache.tika.metadata.IPTC;
import org.apache.tika.metadata.ISO19115;
import org.apache.tika.metadata.MAPI;
import org.apache.tika.metadata.MIF;
import org.apache.tika.metadata.MachineMetadata;
import org.apache.tika.metadata.Message;
import org.apache.tika.metadata.Metadata;
import org.apache.tika.metadata.Office;
import org.apache.tika.metadata.OfficeOpenXMLCore;
import org.apache.tika.metadata.OfficeOpenXMLExtended;
import org.apache.tika.metadata.OneNote;
import org.apache.tika.metadata.PDF;
import org.apache.tika.metadata.PST;
import org.apache.tika.metadata.PagedText;
import org.apache.tika.metadata.Photoshop;
import org.apache.tika.metadata.QuattroPro;
import org.apache.tika.metadata.QuickTime;
import org.apache.tika.metadata.RTFMetadata;
import org.apache.tika.metadata.Rendering;
import org.apache.tika.metadata.TIFF;
import org.apache.tika.metadata.TikaCoreProperties;
import org.apache.tika.metadata.Video;
import org.apache.tika.metadata.WARC;
import org.apache.tika.metadata.WordPerfect;
import org.apache.tika.metadata.XMP;
import org.apache.tika.metadata.XMPDC;
import org.apache.tika.metadata.XMPDM;
import org.apache.tika.metadata.XMPIdq;
import org.apache.tika.metadata.XMPMM;
import org.apache.tika.metadata.XMPPDF;
import org.apache.tika.metadata.XMPRights;
import org.apache.tika.metadata.XMPTIFF;
import org.apache.tika.metadata.Zip;
import org.apache.tika.mime.MediaType;
import org.apache.tika.mime.MediaTypeRegistry;
import org.apache.tika.mime.MimeType;
import org.apache.tika.mime.MimeTypeException;
import org.apache.tika.mime.MimeTypes;
import org.apache.tika.parser.AutoDetectParser;
import org.apache.tika.parser.CompositeParser;
import org.apache.tika.parser.ParseContext;
import org.apache.tika.parser.Parser;
import org.apache.tika.parser.ParserDecorator;
import org.apache.tika.parser.PasswordProvider;
import org.apache.tika.parser.RecursiveParserWrapper;
import org.apache.tika.parser.digestutils.CommonsDigesterFactory;
import org.apache.tika.parser.html.JsoupFilter;
import org.apache.tika.parser.html.ReadabilityJsoupFilter;
import org.apache.tika.parser.inference.InferenceDispatcher;
import org.apache.tika.pipes.api.ParseMode;
import org.apache.tika.pipes.fork.PipesForkParser;
import org.apache.tika.pipes.fork.PipesForkParserConfig;
import org.apache.tika.pipes.fork.PipesForkResult;
import org.apache.tika.sax.BasicContentHandlerFactory;
import org.apache.tika.sax.BodyContentHandler;
import org.apache.tika.sax.ContentHandlerFactory;
import org.apache.tika.sax.ExpandedTitleContentHandler;
import org.apache.tika.sax.RecursiveParserWrapperHandler;
import org.apache.tika.sax.ToMarkdownContentHandler;
import org.apache.tika.sax.WriteOutContentHandler;
import org.apache.tika.serialization.JsonMetadata;
import org.apache.tika.serialization.JsonMetadataList;
import org.apache.tika.utils.StringUtils;
import org.apache.tika.utils.XMLReaderUtils;
import org.apache.tika.xmp.XMPMetadata;

/**
 * Simple command line interface for Apache Tika.
 */
public class TikaCLI {
    private static final Logger LOG = LoggerFactory.getLogger(TikaCLI.class);

    // Tika-internal classes are intentionally excluded
    private static final Class<?>[] METADATA_CLASSES = {
        AccessPermissions.class,
        Audio.class,
        ClimateForecast.class,
        Database.class,
        DublinCore.class,
        DWG.class,
        Epub.class,
        ExternalProcess.class,
        FileSystem.class,
        Font.class,
        Geographic.class,
        Google.class,
        HTML.class,
        HttpHeaders.class,
        IDML.class,
        IPTC.class,
        ISO19115.class,
        MachineMetadata.class,
        MAPI.class,
        Message.class,
        MIF.class,
        Office.class,
        OfficeOpenXMLCore.class,
        OfficeOpenXMLExtended.class,
        OneNote.class,
        PagedText.class,
        PDF.class,
        Photoshop.class,
        PST.class,
        QuattroPro.class,
        QuickTime.class,
        Rendering.class,
        RTFMetadata.class,
        TIFF.class,
        Video.class,
        WARC.class,
        WordPerfect.class,
        XMP.class,
        XMPDC.class,
        XMPDM.class,
        XMPIdq.class,
        XMPMM.class,
        XMPPDF.class,
        XMPRights.class,
        XMPTIFF.class,
        Zip.class
    };

    private final int MAX_MARK = 20 * 1024 * 1024;//20MB

    private final OutputType NO_OUTPUT = new OutputType() {
        @Override
        protected ContentHandler getContentHandler(OutputStream output, Metadata metadata) {
            return new DefaultHandler();
        }
    };
    private ParseContext context;
    private Detector detector;
    private Parser parser;
    private TikaLoader tikaLoader;
    private String configFilePath;
    private boolean recursiveJSON = false;
    /**
     * Output character encoding, or <code>null</code> for platform default
     */
    private String encoding = null;
    private final OutputType TEXT = new OutputType() {
        @Override
        protected ContentHandler getContentHandler(OutputStream output, Metadata metadata) throws Exception {
            return new BodyContentHandler(getOutputWriter(output, encoding));
        }
    };
    private final OutputType TEXT_MAIN = new OutputType() {
        @Override
        protected ContentHandler getContentHandler(OutputStream output, Metadata metadata) throws Exception {
            return new BodyContentHandler(getOutputWriter(output, encoding));
        }
    };
    private final OutputType TEXT_ALL = new OutputType() {
        @Override
        protected ContentHandler getContentHandler(OutputStream output, Metadata metadata) throws Exception {
            return new WriteOutContentHandler(getOutputWriter(output, encoding));
        }
    };
    private final OutputType METADATA = new OutputType() {
        @Override
        protected ContentHandler getContentHandler(OutputStream output, Metadata metadata) throws Exception {
            final PrintWriter writer = new PrintWriter(getOutputWriter(output, encoding));
            return new NoDocumentMetHandler(metadata, writer);
        }
    };
    private final OutputType JSON = new OutputType() {
        @Override
        protected ContentHandler getContentHandler(OutputStream output, Metadata metadata) throws Exception {
            final PrintWriter writer = new PrintWriter(getOutputWriter(output, encoding));
            return new NoDocumentJSONMetHandler(metadata, writer);
        }
    };
    private final OutputType XMP = new OutputType() {
        @Override
        protected ContentHandler getContentHandler(OutputStream output, final Metadata metadata) throws Exception {
            final PrintWriter writer = new PrintWriter(getOutputWriter(output, encoding));
            return new NoDocumentXMPMetaHandler(metadata, writer);
        }
    };
    private final OutputType LANGUAGE = new OutputType() {
        @Override
        protected ContentHandler getContentHandler(OutputStream output, Metadata metadata) throws Exception {
            final PrintWriter writer = new PrintWriter(getOutputWriter(output, encoding));
            return new LanguageHandler() {
                public void endDocument() {
                    writer.println(getLanguage().getLanguage());
                    writer.flush();
                }
            };
        }
    };
    private final OutputType DETECT = new OutputType() {
        @Override
        public void process(TikaInputStream tis, OutputStream output, Metadata metadata) throws Exception {
            PrintWriter writer = new PrintWriter(getOutputWriter(output, encoding));
            writer.println(detector
                    .detect(tis, metadata, context)
                    .toString());
            writer.flush();
        }
    };
    /**
     * Password for opening encrypted documents, or <code>null</code>.
     */
    private String password = System.getenv("TIKA_PASSWORD");
    private DigesterFactory digesterFactory = null;
    /**
     * Maximum depth for embedded document extraction, or -1 for unlimited.
     */
    private int maxEmbeddedDepth = EmbeddedLimits.UNLIMITED;
    /**
     * Maximum count of embedded documents to extract, or -1 for unlimited.
     */
    private int maxEmbeddedCount = EmbeddedLimits.UNLIMITED;
    private boolean pipeMode = true;
    private boolean prettyPrint;
    /**
     * Fork mode: run parsing in a forked JVM process for isolation.
     */
    private boolean forkMode = false;
    /**
     * Fork mode total task timeout in milliseconds. Null means unset -- falls back to
     * {@link TimeoutLimits#DEFAULT_TOTAL_TASK_TIMEOUT_MILLIS}, the same default used
     * everywhere else in Tika (pipes, library usage), so a CLI user moving to pipes for
     * production doesn't see different truncation behavior on the same file.
     */
    private Long taskTimeoutMillis = null;
    /**
     * Fork mode progress (stall-detector) timeout in milliseconds. Null means unset --
     * falls back to {@link TimeoutLimits#DEFAULT_PROGRESS_TIMEOUT_MILLIS}.
     */
    private Long progressTimeoutMillis = null;
    /**
     * Fork mode JVM arguments.
     */
    private List<String> forkJvmArgs = null;
    /**
     * Fork mode plugins directory.
     */
    private String forkPluginsDir = null;
    private final OutputType MARKDOWN = new OutputType() {
        @Override
        public void process(TikaInputStream tis, OutputStream output, Metadata metadata) throws Exception {
            // The markdown handler buffers the whole document and only writes on endDocument.
            // Drive the parse here so we can flush partial content if it aborts mid-document,
            // matching the streaming text/HTML/XML handlers (otherwise -o leaves an empty file).
            ToMarkdownContentHandler markdown =
                    new ToMarkdownContentHandler(getOutputWriter(output, encoding));
            try {
                parser.parse(tis, new BodyContentHandler(markdown), metadata, context);
            } catch (Throwable t) {
                // Best-effort: flush whatever was parsed before the abort, but never let a
                // secondary flush failure mask the real parse error.
                try {
                    markdown.writePartialContentIfUnfinished();
                } catch (IOException suppressed) {
                    t.addSuppressed(suppressed);
                }
                throw t;
            }
            // Success: endDocument normally wrote the content; this is a no-op unless the
            // parser produced no document at all (then it emits the empty/partial result).
            markdown.writePartialContentIfUnfinished();
        }

        @Override
        protected ContentHandler getContentHandler(OutputStream output, Metadata metadata) throws Exception {
            return new BodyContentHandler(new ToMarkdownContentHandler(getOutputWriter(output, encoding)));
        }
    };
    private final OutputType XML = new OutputType() {
        @Override
        protected ContentHandler getContentHandler(OutputStream output, Metadata metadata) throws Exception {
            return getTransformerHandler(output, "xml", encoding, prettyPrint);
        }
    };
    private OutputType type = MARKDOWN;
    private final OutputType HTML = new OutputType() {
        @Override
        protected ContentHandler getContentHandler(OutputStream output, Metadata metadata) throws Exception {
            return new ExpandedTitleContentHandler(getTransformerHandler(output, "html", encoding, prettyPrint));
        }
    };

    public TikaCLI() {
        context = new ParseContext();
    }

    public static void main(String[] args) throws Exception {
        TikaExtras.install();
        TikaCLI cli = new TikaCLI();

        if (cli.testForHelp(args)) {
            cli.usage();
            return;
        } else if (cli.testForAsync(args)) {
            async(args);
            return;
        }

        if (args.length > 0) {
            for (String arg : args) {
                cli.process(arg);
            }
            if (cli.pipeMode) {
                cli.process("-");
            }
        } else {
            // Started with no arguments. Wait for up to 0.1s to see if
            // we have something waiting in standard input and use the
            // pipe mode if we have. If no input is seen, start the GUI.
            if (System.in.available() == 0) {
                Thread.sleep(100);
            }
            if (System.in.available() > 0) {
                cli.process("-");
            } else {
                cli.process("--gui");
            }
        }
    }

    private static void async(String[] args) throws Exception {
        System.err.println("tika-app: running in Tika Pipes mode "
                + "(async dispatch via -a/--async); use --help for options.");
        args = AsyncHelper.translateArgs(args);
        String tikaConfigPath = "";
        //TODO - runpack is a smelly. fix this.
        boolean runpack = false;
        for (int i = 0; i < args.length - 1; i++) {
            if (args[i].equals("-c")) {
                tikaConfigPath = args[i + 1];
            } else if ("-Z".equals(args[i]) || "-z".equals(args[i]) || "--extract".equals(args[i])) {
                runpack = true;
            }
        }

        if (runpack && StringUtils.isBlank(tikaConfigPath) && TikaAsyncCLI.isSingleFileInput(args)) {
            // unpacking one file gets the single-file extras; a directory is batch
            Path tempConfig = Files.createTempFile("tika-config-", ".json");
            try {
                try (InputStream is = TikaCLI.class.getResourceAsStream("/tika-config-default-single-file.json")) {
                    Files.copy(is, tempConfig, StandardCopyOption.REPLACE_EXISTING);
                }
                String[] withConfig = new String[args.length + 2];
                withConfig[0] = "-c";
                withConfig[1] = tempConfig.toAbsolutePath().toString();
                System.arraycopy(args, 0, withConfig, 2, args.length);
                invokeAsyncCLI(withConfig);
            } finally {
                Files.deleteIfExists(tempConfig);
            }
            return;
        }
        if (runpack || ! StringUtils.isBlank(tikaConfigPath)) {
            invokeAsyncCLI(args);
            return;
        }
        if (args.length == 1 &&  args[0].endsWith(".json")) {
            invokeAsyncCLI(args);
            return;
        }
        // For Pipes mode (two directories), pass directly to TikaAsyncCLI.
        // It will create its own config with PluginsWriter that includes
        // plugin-roots, fetcher, emitter, and pipes-iterator configuration.
        invokeAsyncCLI(args);
    }

    /**
     * Invokes the Tika Pipes async processor ({@code tika-async-cli}). The async
     * processor and the parsers it forks live in the {@code lib/} directory of
     * the tika-app distribution rather than inside the bare {@code tika-app.jar}.
     * If tika-app is run as a standalone jar (without the surrounding unzipped
     * distribution), the supporting classes are missing from the classpath and
     * the JVM throws {@link NoClassDefFoundError}. Translate that into an
     * actionable message rather than letting the raw error escape.
     *
     * @see <a href="https://issues.apache.org/jira/browse/TIKA-4733">TIKA-4733</a>
     */
    private static void invokeAsyncCLI(String[] args) throws Exception {
        try {
            TikaAsyncCLI.main(args);
        } catch (NoClassDefFoundError e) {
            System.err.println("Error: could not load the Tika Pipes processor (" +
                    e.getMessage() + ").");
            System.err.println("Tika Pipes mode requires the full tika-app distribution, not the "
                    + "standalone jar.");
            System.err.println("Download tika-app-<version>.zip, unzip it, and run "
                    + "tika-app-<version>.jar from inside the unzipped directory so that the "
                    + "adjacent 'lib/' and 'plugins/' directories are present alongside the jar.");
            System.exit(1);
        }
    }

    /**
     * Returns a output writer with the given encoding.
     *
     * @param output   output stream
     * @param encoding output encoding,
     *                 or <code>null</code> for the platform default
     * @return output writer
     * @throws UnsupportedEncodingException if the given encoding is not supported
     * @see <a href="https://issues.apache.org/jira/browse/TIKA-277">TIKA-277</a>
     */
    private static Writer getOutputWriter(OutputStream output, String encoding) throws UnsupportedEncodingException {
        if (encoding != null) {
            return new OutputStreamWriter(output, encoding);
        } else {
            return new OutputStreamWriter(output, UTF_8);
        }
    }

    /**
     * Returns a transformer handler that serializes incoming SAX events
     * to XHTML or HTML (depending the given method) using the given output
     * encoding.
     *
     * @param output   output stream
     * @param method   "xml" or "html"
     * @param encoding output encoding,
     *                 or <code>null</code> for the platform default
     * @return {@link System#out} transformer handler
     * @throws TransformerConfigurationException if the transformer can not be created
     * @see <a href="https://issues.apache.org/jira/browse/TIKA-277">TIKA-277</a>
     */
    private static TransformerHandler getTransformerHandler(OutputStream output, String method, String encoding, boolean prettyPrint)
            throws TransformerConfigurationException, TikaException {
        SAXTransformerFactory factory = XMLReaderUtils.getSAXTransformerFactory();
        TransformerHandler handler = factory.newTransformerHandler();

        handler
                .getTransformer()
                .setOutputProperty(OutputKeys.METHOD, method);
        handler
                .getTransformer()
                .setOutputProperty(OutputKeys.INDENT, prettyPrint ? "yes" : "no");
        if (encoding != null) {
            handler
                    .getTransformer()
                    .setOutputProperty(OutputKeys.ENCODING, encoding);
        }
        handler.setResult(new StreamResult(output));
        return handler;
    }

    private boolean testForAsync(String[] args) {

        // Standalone utility flags are handled directly by process(), never via async mode.
        // (Without this guard, --convert-config-xml-to-json=in.xml would be misread as a
        // ".json"/batch arg and routed to async, failing with a TikaConfigException - TIKA-4734.)
        for (String arg : args) {
            if (arg.startsWith("--convert-config-xml-to-json=")) {
                return false;
            }
        }

        // Single .json file is a config file for async mode.
        // Reject option-style args like `--config=foo.json` so they fall through to process().
        if (args.length == 1 && !args[0].startsWith("-") && args[0].endsWith(".json")) {
            return true;
        }

        if (args.length == 2) {
            try {
                if (Files.isDirectory(Paths.get(args[0]))) {
                    return true;
                }
            } catch (InvalidPathException e) {
                // Not a valid path (e.g. a URL passed as a raw single-dash
                // arg on Windows) -- fall through to the other checks.
            }
        }

        // Check if last two args are directories (Pipes mode with options)
        if (args.length >= 2) {
            String lastArg = args[args.length - 1];
            String secondLastArg = args[args.length - 2];
            // Make sure neither looks like an option value
            if (!lastArg.startsWith("-") && !secondLastArg.startsWith("-")) {
                try {
                    if (Files.isDirectory(Paths.get(secondLastArg)) &&
                        (Files.isDirectory(Paths.get(lastArg)) || !Files.exists(Paths.get(lastArg)))) {
                        return true;
                    }
                } catch (Exception e) {
                    // Invalid path, not Pipes mode
                }
            }
        }

        for (String arg : args) {
            if (arg.equals("-a") || arg.equals("--async")) {
                return true;
            }
            if (arg.equals("-i") || arg.startsWith("--input")) {
                return true;
            }
            if (arg.equals("-o") || arg.startsWith("--output")) {
                return true;
            }
            if (arg.equals("-Z") || arg.equals("-z") || arg.equals("--extract") || arg.startsWith("--extract-dir")) {
                return true;
            }
            if (arg.equals("--fileList")) {
                return true;
            }
        }
        return false;
    }

    public void process(String arg) throws Exception {
        if (arg.equals("-?") || arg.equals("--help")) {
            pipeMode = false;
            usage();
        } else if (arg.equals("-V") || arg.equals("--version")) {
            pipeMode = false;
            version();
        } else if (arg.equals("-v") || arg.equals("--verbose")) {
            org.apache.logging.log4j.core.config.Configurator.setRootLevel(Level.DEBUG);
        } else if (arg.equals("-g") || arg.equals("--gui")) {
            pipeMode = false;
            if (configFilePath != null) {
                TikaGUI.main(new String[]{configFilePath});
            } else {
                TikaGUI.main(new String[0]);
            }
        } else if (arg.equals("--list-parser") || arg.equals("--list-parsers")) {
            pipeMode = false;
            displayParsers(false, false);
        } else if (arg.equals("--list-parser-names")) {
            pipeMode = false;
            displayParserNames();
        } else if (arg.equals("--list-detector") || arg.equals("--list-detectors")) {
            pipeMode = false;
            displayDetectors();
        } else if (arg.equals("--list-detector-names")) {
            pipeMode = false;
            displayDetectorNames();
        } else if (arg.equals("--list-parser-detail") || arg.equals("--list-parser-details")) {
            pipeMode = false;
            displayParsers(true, false);
        } else if (arg.equals("--list-parser-detail-apt") || arg.equals("--list-parser-details-apt")) {
            pipeMode = false;
            displayParsers(true, true);
        } else if (arg.equals("--list-parser-detail-adoc") || arg.equals("--list-parser-details-adoc")) {
            pipeMode = false;
            configure();
            System.out.print(SupportedFormatsAdoc.render(parser));
        } else if (arg.equals("--list-met-models")) {
            pipeMode = false;
            displayMetModels();
        } else if (arg.equals("--list-supported-types")) {
            pipeMode = false;
            displaySupportedTypes();
        } else if (arg.startsWith("--compare-file-magic=")) {
            pipeMode = false;
            compareFileMagic(arg.substring("--compare-file-magic=".length()));
        //TODO -- rework with json serialization
        /*} else if (arg.equals("--dump-minimal-config")) {
            pipeMode = false;
            dumpConfig(TikaConfigSerializer.Mode.MINIMAL);
        } else if (arg.equals("--dump-current-config")) {
            pipeMode = false;
            dumpConfig(TikaConfigSerializer.Mode.CURRENT);
        } else if (arg.equals("--dump-static-config")) {
            pipeMode = false;
            dumpConfig(TikaConfigSerializer.Mode.STATIC);
        } else if (arg.equals("--dump-static-full-config")) {
            pipeMode = false;
            dumpConfig(TikaConfigSerializer.Mode.STATIC_FULL);*/
        } else if (arg.startsWith("--convert-config-xml-to-json=")) {
            pipeMode = false;
            convertConfigXmlToJson(arg.substring("--convert-config-xml-to-json=".length()));
        } else if (arg.equals("--container-aware") || arg.equals("--container-aware-detector")) {
            // ignore, as container-aware detectors are now always used
        } else if (arg.startsWith("--config=")) {
            configFilePath = arg.substring("--config=".length());
        } else if (arg.startsWith("--digest=")) {
            String algorithmName = arg.substring("--digest=".length()).toUpperCase(Locale.ROOT);
            DigestDef.Algorithm algorithm = DigestDef.Algorithm.valueOf(algorithmName);
            CommonsDigesterFactory factory = new CommonsDigesterFactory();
            factory.setDigests(Collections.singletonList(new DigestDef(algorithm)));
            digesterFactory = factory;
        } else if (arg.startsWith("--encoding=")) {
            encoding = arg.substring("--encoding=".length());
        } else if (arg.startsWith("--password=")) {
            password = arg.substring("--password=".length());
        } else if (arg.equals("-j") || arg.equals("--json")) {
            type = JSON;
        } else if (arg.equals("-J") || arg.equals("--jsonRecursive")) {
            recursiveJSON = true;
        } else if (arg.equals("-y") || arg.equals("--xmp")) {
            type = XMP;
        } else if (arg.equals("-x") || arg.equals("--xml")) {
            type = XML;
        } else if (arg.equals("-h") || arg.equals("--html")) {
            type = HTML;
        } else if (arg.equals("--md")) {
            type = MARKDOWN;
        } else if (arg.equals("-t") || arg.equals("--text")) {
            type = TEXT;
        } else if (arg.equals("-T") || arg.equals("--text-main")) {
            type = TEXT_MAIN;
        } else if (arg.equals("-A") || arg.equals("--text-all")) {
            type = TEXT_ALL;
        } else if (arg.equals("-m") || arg.equals("--metadata")) {
            type = METADATA;
        } else if (arg.equals("-l") || arg.equals("--language")) {
            type = LANGUAGE;
        } else if (arg.equals("-d") || arg.equals("--detect")) {
            type = DETECT;
        } else if (arg.equals("-f") || arg.equals("--fork")) {
            forkMode = true;
        } else if (arg.startsWith("--fork-timeout=")) {
            throw new IllegalArgumentException("--fork-timeout was removed in 4.0 because its "
                    + "meaning was ambiguous (total budget vs. stall detector). Use "
                    + "--task-timeout=<ms> for the total per-file budget and/or "
                    + "--progress-timeout=<ms> for the stall detector instead.");
        } else if (arg.startsWith("--task-timeout=")) {
            taskTimeoutMillis = Long.parseLong(arg.substring("--task-timeout=".length()));
        } else if (arg.startsWith("--progress-timeout=")) {
            progressTimeoutMillis = Long.parseLong(arg.substring("--progress-timeout=".length()));
        } else if (arg.startsWith("--fork-jvm-args=")) {
            forkJvmArgs = Arrays.asList(arg.substring("--fork-jvm-args=".length()).split(","));
        } else if (arg.startsWith("--fork-plugins-dir=")) {
            forkPluginsDir = arg.substring("--fork-plugins-dir=".length());
        } else if (arg.startsWith("--maxEmbeddedDepth=")) {
            maxEmbeddedDepth = Integer.parseInt(arg.substring("--maxEmbeddedDepth=".length()));
        } else if (arg.startsWith("--maxEmbeddedCount=")) {
            maxEmbeddedCount = Integer.parseInt(arg.substring("--maxEmbeddedCount=".length()));
        } else if (arg.equals("-r") || arg.equals("--pretty-print")) {
            prettyPrint = true;
        } else {
            // Any arg that reaches here is either "-" (stdin), an existing
            // file, a URL, or an unknown/typo'd flag. The default fallthrough
            // lets typos like "-input /path" hit new URL("-input") and
            // surface as a confusing MalformedURLException. Catch dash-prefixed
            // args that aren't the stdin marker or an existing file and emit
            // an actionable error before that happens.
            if (arg.startsWith("-") && !arg.equals("-") && !fileExists(arg)) {
                String hint = " Run with --help for the full option list.";
                // Heuristic: single-dash + multi-letter (e.g. "-input") is
                // usually a long-form-with-one-dash typo. Single-dash + one
                // letter (e.g. "-s") or "--<unknown>" is just an unknown flag.
                if (arg.length() > 2 && !arg.startsWith("--")) {
                    hint = " Long-form flags require two dashes (try '-"
                            + arg + "' instead of '" + arg + "')." + hint;
                }
                throw new IllegalArgumentException("Unknown option '" + arg + "'." + hint);
            }
            pipeMode = false;
            configure();

            if (arg.equals("-")) {
                try (TikaInputStream tis = TikaInputStream.get(CloseShieldInputStream.wrap(System.in))) {
                    if (forkMode) {
                        processWithFork(tis, Metadata.newInstance(context), System.out);
                    } else {
                        type.process(tis, System.out, Metadata.newInstance(context));
                    }
                }
            } else {
                URL url;
                if (isRegularFile(arg)) {
                    url = new File(arg)
                            .toURI()
                            .toURL();
                } else {
                    url = new URL(arg);
                }
                if (forkMode) {
                    Metadata metadata = Metadata.newInstance(context);
                    try (TikaInputStream tis = TikaInputStream.get(url, metadata)) {
                        processWithFork(tis, metadata, System.out);
                    }
                } else if (recursiveJSON) {
                    handleRecursiveJson(url, System.out);
                } else {
                    Metadata metadata = Metadata.newInstance(context);
                    try (TikaInputStream tis = TikaInputStream.get(url, metadata)) {
                        type.process(tis, System.out, metadata);
                    } finally {
                        System.out.flush();
                    }
                }
            }
        }
    }

    /**
     * Windows rejects a colon outside the drive-letter slot (e.g. a URL passed
     * as a raw CLI arg) by throwing InvalidPathException from File I/O instead
     * of just reporting "not found"; normalize that to "doesn't exist".
     */
    private static boolean fileExists(String arg) {
        try {
            return new File(arg).exists();
        } catch (InvalidPathException e) {
            return false;
        }
    }

    private static boolean isRegularFile(String arg) {
        try {
            return new File(arg).isFile();
        } catch (InvalidPathException e) {
            return false;
        }
    }

    //TODO -- rework with json serialization
    /*private void dumpConfig(TikaConfigSerializer.Mode mode) throws Exception {
        configure();
        TikaLoader localConfig = (tikaLoader == null) ? TikaLoader.loadDefault() : tikaLoader;
        //TODO -- implement mode
        System.out.println(localConfig.getConfig().toString());
    }*/

    private void convertConfigXmlToJson(String inputPath) throws Exception {
        if (inputPath == null || inputPath.trim().isEmpty()) {
            System.err.println("Error: --convert-config-xml-to-json requires an input XML path");
            System.err.println("Usage: --convert-config-xml-to-json=<input.xml> > <output.json>");
            return;
        }

        Path xmlPath = Paths.get(inputPath.trim());

        if (!Files.isRegularFile(xmlPath)) {
            System.err.println("Error: Input XML path is not a regular file: " + xmlPath);
            return;
        }
        if (!Files.isReadable(xmlPath)) {
            System.err.println("Error: Input XML file is not readable: " + xmlPath);
            return;
        }

        // Write JSON to stdout so the user can redirect it (e.g. > tika-config.json).
        // Informational/diagnostic output from the converter goes to the logger (stderr),
        // keeping stdout clean for the JSON payload. The converter closes the stream it
        // is handed, so shield System.out from being closed out from under us.
        try (InputStream in = Files.newInputStream(xmlPath)) {
            XmlToJsonConfigConverter.convert(in, CloseShieldOutputStream.wrap(System.out));
            System.out.flush();
        } catch (Exception e) {
            System.err.println("Error converting config: " + e.getMessage());
            throw e;
        }
    }

    private void handleRecursiveJson(URL url, OutputStream output) throws IOException, SAXException, TikaException {
        Metadata metadata = Metadata.newInstance(context);
        RecursiveParserWrapper wrapper = new RecursiveParserWrapper(parser);
        RecursiveParserWrapperHandler handler = new RecursiveParserWrapperHandler(getContentHandlerFactory(type));
        try (TikaInputStream tis = TikaInputStream.get(url, metadata)) {
            wrapper.parse(tis, handler, metadata, context);
        } finally {
            // a container exception is already on the first record: write what was parsed, as /rmeta does
            if (!handler.getMetadataList().isEmpty()) {
                writeRecursiveJson(handler, output);
            }
        }
    }

    private void writeRecursiveJson(RecursiveParserWrapperHandler handler, OutputStream output)
            throws IOException, TikaException {
        JsonMetadataList.setPrettyPrinting(prettyPrint);
        try (Writer writer = getOutputWriter(output, encoding)) {
            List<Metadata> metadataList = handler.getMetadataList();
            InferenceDispatcher inference = tikaLoader.get(InferenceDispatcher.class);
            if (inference != null) {
                inference.text(metadataList, context);
            }
            tikaLoader.loadMetadataFilters().filter(metadataList);
            JsonMetadataList.toJson(metadataList, writer);
        }
    }

    /**
     * Process a file using forked JVM process for isolation.
     * This provides protection against parser crashes, OOM, and other issues.
     */
    private void processWithFork(TikaInputStream tis, Metadata metadata, OutputStream output) throws Exception {
        PipesForkParserConfig config = new PipesForkParserConfig();

        // Set handler type based on output type
        config.setContentHandlerFactory(getContentHandlerFactory(type));

        // Set parse mode based on recursiveJSON flag
        if (recursiveJSON) {
            config.setParseMode(ParseMode.RMETA);
        } else {
            config.setParseMode(ParseMode.CONCATENATE);
        }

        // Unset flags fall back to the same TimeoutLimits defaults used everywhere else
        // in Tika (pipes, library usage) rather than CLI-specific numbers.
        long effectiveTaskTimeoutMillis = taskTimeoutMillis != null
                ? taskTimeoutMillis : TimeoutLimits.DEFAULT_TOTAL_TASK_TIMEOUT_MILLIS;
        long effectiveProgressTimeoutMillis = progressTimeoutMillis != null
                ? progressTimeoutMillis : TimeoutLimits.DEFAULT_PROGRESS_TIMEOUT_MILLIS;
        config.setTimeoutLimits(new TimeoutLimits(
                effectiveTaskTimeoutMillis, effectiveProgressTimeoutMillis));

        // Set JVM args if provided
        if (forkJvmArgs != null && !forkJvmArgs.isEmpty()) {
            config.setJvmArgs(forkJvmArgs);
        }

        // Set plugins directory if provided
        if (forkPluginsDir != null) {
            config.setPluginsDir(Paths.get(forkPluginsDir));
        }

        // Set embedded limits if configured
        if (maxEmbeddedDepth != EmbeddedLimits.UNLIMITED || maxEmbeddedCount != EmbeddedLimits.UNLIMITED) {
            EmbeddedLimits limits = new EmbeddedLimits();
            if (maxEmbeddedDepth != EmbeddedLimits.UNLIMITED) {
                limits.setMaxDepth(maxEmbeddedDepth);
            }
            if (maxEmbeddedCount != EmbeddedLimits.UNLIMITED) {
                limits.setMaxCount(maxEmbeddedCount);
            }
            config.setEmbeddedLimits(limits);
        }

        try (PipesForkParser parser = new PipesForkParser(config)) {
            ParseContext forkContext = new ParseContext();
            if (type == TEXT_MAIN) {
                forkContext.setJsonConfig("readability-jsoup-filter", "{}");
            }
            PipesForkResult result = parser.parse(tis, metadata, forkContext);

            if (result.isProcessCrash()) {
                LOG.error("Fork process crashed: {}", result.getStatus());
                System.err.println("Fork process crashed: " + result.getStatus());
                return;
            }

            List<Metadata> metadataList = result.getMetadataList();

            // Output based on type
            if (recursiveJSON) {
                // Output as JSON metadata list
                JsonMetadataList.setPrettyPrinting(prettyPrint);
                try (Writer writer = getOutputWriter(output, encoding)) {
                    JsonMetadataList.toJson(metadataList, writer);
                }
            } else if (type == JSON || type == METADATA) {
                // Output metadata (first item only for single-file mode)
                if (!metadataList.isEmpty()) {
                    Metadata m = metadataList.get(0);
                    if (type == JSON) {
                        JsonMetadata.setPrettyPrinting(prettyPrint);
                        try (Writer writer = getOutputWriter(output, encoding)) {
                            JsonMetadata.toJson(m, writer);
                        }
                    } else {
                        try (PrintWriter writer = new PrintWriter(getOutputWriter(output, encoding))) {
                            String[] names = m.names();
                            Arrays.sort(names);
                            for (String name : names) {
                                for (String value : m.getValues(name)) {
                                    writer.println(name + ": " + value);
                                }
                            }
                            writer.flush();
                        }
                    }
                }
            } else {
                // Output content (text, xml, html)
                if (!metadataList.isEmpty()) {
                    String content = metadataList.get(0).get(TikaCoreProperties.TIKA_CONTENT);
                    if (content != null) {
                        try (Writer writer = getOutputWriter(output, encoding)) {
                            writer.write(content);
                            writer.flush();
                        }
                    }
                }
            }
        }
    }

    private ContentHandlerFactory getContentHandlerFactory(OutputType type) {
        BasicContentHandlerFactory.HANDLER_TYPE handlerType = BasicContentHandlerFactory.HANDLER_TYPE.IGNORE;
        if (type.equals(HTML)) {
            handlerType = BasicContentHandlerFactory.HANDLER_TYPE.HTML;
        } else if (type.equals(XML)) {
            handlerType = BasicContentHandlerFactory.HANDLER_TYPE.XML;
        } else if (type.equals(TEXT)) {
            handlerType = BasicContentHandlerFactory.HANDLER_TYPE.TEXT;
        } else if (type.equals(TEXT_MAIN)) {
            handlerType = BasicContentHandlerFactory.HANDLER_TYPE.BODY;
        } else if (type.equals(MARKDOWN)) {
            handlerType = BasicContentHandlerFactory.HANDLER_TYPE.MARKDOWN;
        } else if (type.equals(METADATA)) {
            handlerType = BasicContentHandlerFactory.HANDLER_TYPE.IGNORE;
        }
        return new BasicContentHandlerFactory(handlerType, -1);
    }

    private void usage() {
        PrintStream out = System.out;
        out.println("usage: java -jar tika-app.jar [option...] [file...]");
        out.println();
        out.println("Options:");
        out.println("    -?  or --help          Print this usage message");
        out.println("    -v  or --verbose       Print debug level messages");
        out.println("    -V  or --version       Print the Apache Tika version number");
        out.println();
        out.println("    -g  or --gui           Start the Apache Tika GUI");
        out.println();
        out.println("    --config=<tika-config.json>");
        out.println("        TikaConfig file (JSON as of Tika 4.x). Must be specified before -g or -f !");
        // TODO: TIKA-XXXX - Re-enable config dump options once JSON serialization is complete
        // These options are not yet implemented in 4.x due to the migration from XML to JSON config
        // out.println("    --dump-minimal-config  Print minimal TikaConfig");
        // out.println("    --dump-current-config  Print current TikaConfig");
        // out.println("    --dump-static-config   Print static config");
        // out.println("    --dump-static-full-config  Print static explicit config");
        out.println("    --convert-config-xml-to-json=<input.xml>");
        out.println("        Convert a legacy 3.x XML config to 4.x JSON format (parsers section only),");
        out.println("        writing the JSON to stdout. Redirect to save, e.g.:");
        out.println("        --convert-config-xml-to-json=tika-config.xml > tika-config.json");
        out.println("");
        out.println("    -x  or --xml           Output XHTML content");
        out.println("    -h  or --html          Output HTML content");
        out.println("    -t  or --text          Output plain text content (body)");
        out.println("    --md                   Output Markdown content (body) (default)");
        out.println("    -T  or --text-main     Output plain text content (HTML: main content only, via Readability)");
        out.println("    -A  or --text-all      Output all text content");
        out.println("    -m  or --metadata      Output only metadata");
        out.println("    -j  or --json          Output metadata in JSON");
        out.println("    -y  or --xmp           Output metadata in XMP");
        out.println("    -J  or --jsonRecursive Output metadata and content from all");
        out.println("                           embedded files (choose content type");
        out.println("                           with -x, -h, -t or -m; default is --md)");
        out.println("    -a  or --async         Run Tika in async mode: -a -c <tika-config.json> [-p <pluginsDir>]");
        out.println("    -l  or --language      Output only language");
        out.println("    -d  or --detect        Detect document type");
        out.println("           --digest=X      Include digest X (md2, md5, sha1,");
        out.println("                               sha256, sha384, sha512)");
        out.println("    --encoding=X           Use output encoding X");
        out.println("    --password=X           Use document password X");
        out.println("    -z  or --extract       Extract attachments (a single file: into <input>-unpacked/)");
        out.println("    --extract-dir=<dir>    Specify target directory for -z");
        out.println("    --maxEmbeddedDepth=X   Maximum depth for embedded document extraction");
        out.println("    --maxEmbeddedCount=X   Maximum number of embedded documents to extract");
        out.println("    -r  or --pretty-print  For JSON, XML and XHTML outputs, adds newlines and");
        out.println("                           whitespace, for better readability");
        out.println();
        out.println("Fork Mode (process isolation):");
        out.println("    -f  or --fork          Run parsing in a forked JVM process for isolation");
        out.println("                           Protects against parser crashes, OOM, and timeouts");
        out.println("    --task-timeout=<ms>    Total per-file budget in milliseconds");
        out.println("                           (default: " + TimeoutLimits.DEFAULT_TOTAL_TASK_TIMEOUT_MILLIS + ")");
        out.println("    --progress-timeout=<ms> Stall detector: max time with no progress");
        out.println("                           (default: " + TimeoutLimits.DEFAULT_PROGRESS_TIMEOUT_MILLIS + ")");
        out.println("    --fork-jvm-args=<args> JVM args for forked process (comma-separated)");
        out.println("                           e.g., --fork-jvm-args=-Xmx512m,-Dsome.prop=value");
        out.println("    --fork-plugins-dir=<dir> Directory containing plugin zips");
        out.println();
        out.println("    --list-parsers");
        out.println("         List the available document parsers");
        out.println("    --list-parser-names");
        out.println("         List parsers as tab-separated class-name<TAB>friendly-name");
        out.println("         (friendly names are the kebab-case keys used in JSON config)");
        out.println("    --list-parser-details");
        out.println("         List the available document parsers and their supported mime types");
        out.println("    --list-parser-details-apt");
        out.println("         List the available document parsers and their supported mime types in apt format.");
        out.println("    --list-parser-details-adoc");
        out.println("         Same, in AsciiDoc; regenerates docs/modules/ROOT/partials/supported-formats.adoc");
        out.println("    --list-detectors");
        out.println("         List the available document detectors");
        out.println("    --list-detector-names");
        out.println("         List detectors as tab-separated class-name<TAB>friendly-name");
        out.println("    --list-met-models");
        out.println("         List the available metadata models, and their supported keys");
        out.println("    --list-supported-types");
        out.println("         List all known media types and related information");
        out.println();
        out.println();
        out.println("    --compare-file-magic=<dir>");
        out.println("         Compares Tika's known media types to the File(1) tool's magic directory");
        out.println("Description:");
        out.println("    Apache Tika will parse the file(s) specified on the");
        out.println("    command line and output the extracted text content");
        out.println("    or metadata to standard output.");
        out.println();
        out.println("    Instead of a file name you can also specify the URL");
        out.println("    of a document to be parsed.");
        out.println();
        out.println("    If no file name or URL is specified (or the special");
        out.println("    name \"-\" is used), then the standard input stream");
        out.println("    is parsed. If no arguments were given and no input");
        out.println("    data is available, the GUI is started instead.");
        out.println();
        out.println("- GUI mode");
        out.println();
        out.println("    Use the \"--gui\" (or \"-g\") option to start the");
        out.println("    Apache Tika GUI. You can drag and drop files from");
        out.println("    a normal file explorer to the GUI window to extract");
        out.println("    text content and metadata from the files.");
        out.println();
        out.println("- Tika Pipes mode");
        out.println();
        out.println("    For processing many documents from a directory, S3, GCS, Azure, JDBC, etc.");
        out.println("    Simplest invocation is two directories as args with no other args:");
        out.println("         java -jar tika-app.jar <inputDirectory> <outputDirectory>");
        out.println();
        out.println("Tika Pipes Options:");
        out.println("    -i, --inputDir=<dir>       Input directory");
        out.println("    -o, --outputDir=<dir>      Output directory");
        out.println("    -n, --numClients           Number of forked processes");
        out.println("    --Xmx=<size>               -Xmx for the forked processes, e.g. --Xmx=1g");
        out.println("    -T, --timeoutMillis        Total time budget for each file in milliseconds");
        out.println("    -c, --config=<file>        Tika config file (--config=<file> also accepted)");
        out.println("    -p, --pluginsDir           Plugins directory");
        out.println("    --fileList                 File list (one path per line, relative to --inputDir or absolute)");
        out.println("    --handler                  Handler type: t=text, h=html, x=xml, m=markdown, b=body, i=ignore (default: m)");
        out.println("    --concatenate              Concatenate content from all embedded documents");
        out.println("    --content-only             Output only extracted content (no JSON wrapper); implies --concatenate");
        out.println("    --on-exists                Behavior when an output file exists: exception (default), replace, skip");
        out.println("    -Z                         Recursively unpack all the attachments, too");
        out.println("    --unpack-format=<format>   Output format: FRICTIONLESS (default) or REGULAR");
        out.println("    --unpack-mode=<mode>       Output mode: DIRECTORY (default: loose files) or ZIPPED");
        out.println("    --unpack-include-metadata  Metadata for every extracted file. A Frictionless package");
        out.println("                               carries rmeta.json by default; this adds per-file");
        out.println("                               sidecars to REGULAR zip output");
        out.println();
        out.println();
    }

    private void version() {
        System.out.println(Tika.getString());
    }

    private boolean testForHelp(String[] args) {
        for (String s : args) {
            if (s.equals("-?") || s.equals("--help")) {
                return true;
            }
        }
        return false;
    }

    private void configure() throws TikaException, IOException, SAXException {
        if (configFilePath != null) {
            tikaLoader = TikaLoader.load(Paths.get(configFilePath));
        } else {
            String warn = "As a convenience, TikaCLI has turned on several non-default features\n" +
                    "as specified in tika-app/src/main/resources/tika-config-default-single-file.json.\n" +
                    "See: TIKA-2374, TIKA-4017, TIKA-4354 and TIKA-4472).\n" +
                    "This is not the default behavior in Tika generally, in tika-server, or in " +
                    "tika-app batch mode (-i/-o).";
            LOG.info(warn);
            Path tempConfig = Files.createTempFile("tika-config-", ".json");
            try {
                try (InputStream is = getClass().getResourceAsStream("/tika-config-default-single-file.json")) {
                    Files.copy(is, tempConfig, StandardCopyOption.REPLACE_EXISTING);
                }
                tikaLoader = TikaLoader.load(tempConfig);
            } finally {
                Files.deleteIfExists(tempConfig);
            }
        }
        parser = tikaLoader.loadAutoDetectParser();

        // Load configs from tika-config.json and merge into existing context
        // (preserves EmbeddedDocumentExtractor and other items set before configure())
        ParseContext loadedContext = tikaLoader.loadParseContext();
        context.copyFrom(loadedContext);

        // Override DigesterFactory in ParseContext if configured via --digest= command line
        if (digesterFactory != null) {
            context.set(DigesterFactory.class, digesterFactory);
        }
        // Set EmbeddedLimits if any limits were specified via command line
        if (maxEmbeddedDepth != EmbeddedLimits.UNLIMITED || maxEmbeddedCount != EmbeddedLimits.UNLIMITED) {
            EmbeddedLimits limits = new EmbeddedLimits();
            if (maxEmbeddedDepth != EmbeddedLimits.UNLIMITED) {
                limits.setMaxDepth(maxEmbeddedDepth);
            }
            if (maxEmbeddedCount != EmbeddedLimits.UNLIMITED) {
                limits.setMaxCount(maxEmbeddedCount);
            }
            context.set(EmbeddedLimits.class, limits);
        }
        // a configured jsoup filter wins over -T's default
        if (type == TEXT_MAIN && context.get(JsoupFilter.class) == null) {
            context.set(JsoupFilter.class, new ReadabilityJsoupFilter());
        }
        detector = tikaLoader.loadDetectors();
        context.set(Parser.class, parser);
        context.set(PasswordProvider.class, new SimplePasswordProvider(password));
    }

    private void displayMetModels() {
        Class<?>[] sorted = Arrays.copyOf(METADATA_CLASSES, METADATA_CLASSES.length);
        Arrays.sort(sorted, Comparator.comparing(Class::getSimpleName));

        for (Class<?> modelClass : sorted) {
            System.out.println(modelClass.getSimpleName());
            Field[] keyFields = modelClass.getFields();
            Arrays.sort(keyFields, Comparator.comparing(Field::getName));
            for (Field keyField : keyFields) {
                System.out.println(" " + keyField.getName());
            }
        }
    }

    /*
     * Displays loaded parsers and their mime types
     * If a parser is a composite parser, it will list the
     * sub parsers and their mime-types.
     */
    private void displayParsers(boolean includeMimeTypes, boolean aptListFormat) throws TikaException, IOException, SAXException {
        configure();
        displayParser(parser, includeMimeTypes, aptListFormat, 3);
    }

    private void displayParser(Parser p, boolean includeMimeTypes, boolean apt, int i) {
        String decorated = null;
        if (p instanceof ParserDecorator) {
            ParserDecorator pd = (ParserDecorator) p;
            decorated = " (Wrapped by " + pd.getDecorationName() + ")";
            p = pd.getWrappedParser();
        }

        boolean isComposite = (p instanceof CompositeParser);
        String name = p
                .getClass()
                .getName();

        if (apt) {
            name = name.substring(0, name.lastIndexOf(".") + 1) + "{{{./api/" + name.replace(".", "/") + "}" + name.substring(name.lastIndexOf(".") + 1) + "}}";
        } else if (decorated != null) {
            name += decorated;
        }
        if ((apt && !isComposite) || !apt) {    // Don't display Composite parsers in the apt output.
            System.out.println(indent(i) + ((apt) ? "* " : "") + name + (isComposite ? " (Composite Parser):" : ""));
            if (apt) {
                System.out.println();
            }
            if (includeMimeTypes && !isComposite) {
                for (MediaType mt : p.getSupportedTypes(context)) {
                    System.out.println(indent(i + 3) + ((apt) ? "* " : "") + mt);
                    if (apt) {
                        System.out.println();
                    }
                }
            }
        }

        if (isComposite) {
            Parser[] subParsers = sortParsers(invertMediaTypeMap(((CompositeParser) p).getParsers()));
            for (Parser sp : subParsers) {
                displayParser(sp, includeMimeTypes, apt, i + ((apt) ? 0 : 3));  // Don't indent for Composites in apt.
            }
        }
    }

    /*
     * Displays loaded detectors and their mime types
     * If a detector is a composite detector, it will list the
     *  sub detectors.
     */
    private void displayDetectors() throws TikaException, IOException, SAXException {
        configure();
        displayDetector(detector, 0);
    }

    private void displayDetector(Detector d, int i) {
        boolean isComposite = (d instanceof CompositeDetector);
        String name = d
                .getClass()
                .getName();
        System.out.println(indent(i) + name + (isComposite ? " (Composite Detector):" : ""));
        if (isComposite) {
            List<Detector> subDetectors = ((CompositeDetector) d).getDetectors();
            for (Detector sd : subDetectors) {
                displayDetector(sd, i + 2);
            }
        }
    }

    private void displayParserNames() throws TikaException, IOException, SAXException {
        configure();
        Set<Class<?>> seen = new LinkedHashSet<>();
        collectParserClasses(parser, seen);
        printNames(seen, "parsers");
    }

    private void displayDetectorNames() throws TikaException, IOException, SAXException {
        configure();
        Set<Class<?>> seen = new LinkedHashSet<>();
        collectDetectorClasses(detector, seen);
        printNames(seen, "detectors");
    }

    private void collectParserClasses(Parser p, Set<Class<?>> out) {
        if (p instanceof ParserDecorator) {
            p = ((ParserDecorator) p).getWrappedParser();
        }
        if (p instanceof CompositeParser) {
            for (Parser sub : ((CompositeParser) p).getParsers().values()) {
                collectParserClasses(sub, out);
            }
        } else {
            out.add(p.getClass());
        }
    }

    private void collectDetectorClasses(Detector d, Set<Class<?>> out) {
        if (d instanceof CompositeDetector) {
            for (Detector sub : ((CompositeDetector) d).getDetectors()) {
                collectDetectorClasses(sub, out);
            }
        } else {
            out.add(d.getClass());
        }
    }

    private void printNames(Set<Class<?>> classes, String indexFileName) throws TikaException {
        // Look up friendly names via ComponentRegistry, which reads them from
        // the META-INF/tika/<indexFileName>.idx files generated at compile
        // time by the @TikaComponent annotation processor. (The annotation
        // itself has CLASS retention, so reflection on the class can't see it
        // at runtime — the .idx file is the authoritative source.)
        ComponentRegistry registry = new ComponentRegistry(indexFileName, Thread.currentThread().getContextClassLoader());
        // Sort by class name for stable output; tab-separated so downstream
        // scripts can `cut -f2` to get the JSON-config names.
        List<Class<?>> sorted = new ArrayList<>(classes);
        sorted.sort(Comparator.comparing(Class::getName));
        for (Class<?> cls : sorted) {
            String fname = registry.getFriendlyName(cls);
            System.out.println(cls.getName() + "\t" + (fname != null ? fname : "(not registered)"));
        }
    }

    private String indent(int indent) {
        return "                     ".substring(0, indent);
    }

    private Parser[] sortParsers(Map<Parser, Set<MediaType>> parsers) {
        // Get a nicely sorted list of the parsers
        Parser[] sortedParsers = parsers
                .keySet()
                .toArray(new Parser[0]);
        Arrays.sort(sortedParsers, (p1, p2) -> {
            String name1 = p1
                    .getClass()
                    .getName();
            String name2 = p2
                    .getClass()
                    .getName();
            return name1.compareTo(name2);
        });
        return sortedParsers;
    }

    private Map<Parser, Set<MediaType>> invertMediaTypeMap(Map<MediaType, Parser> supported) {
        Map<Parser, Set<MediaType>> parsers = new HashMap<>();
        for (Entry<MediaType, Parser> e : supported.entrySet()) {
            if (!parsers.containsKey(e.getValue())) {
                parsers.put(e.getValue(), new HashSet<>());
            }
            parsers
                    .get(e.getValue())
                    .add(e.getKey());
        }
        return parsers;
    }

    /**
     * Prints all the known media types, aliases and matching parser classes.
     */
    private void displaySupportedTypes() {
        AutoDetectParser parser = new AutoDetectParser();
        MediaTypeRegistry registry = parser.getMediaTypeRegistry();
        Map<MediaType, Parser> parsers = parser.getParsers();

        for (MediaType type : registry.getTypes()) {
            System.out.println(type);
            for (MediaType alias : registry.getAliases(type)) {
                System.out.println("  alias:     " + alias);
            }
            MediaType supertype = registry.getSupertype(type);
            if (supertype != null) {
                System.out.println("  supertype: " + supertype);
            }
            Parser p = parsers.get(type);
            if (p != null) {
                if (p instanceof CompositeParser) {
                    p = ((CompositeParser) p)
                            .getParsers()
                            .get(type);
                }
                System.out.println("  parser:    " + p
                        .getClass()
                        .getName());
            }
        }
    }

    /**
     * Compares our mime types registry with the File(1) tool's
     * directory of (uncompiled) Magic entries.
     * (Well, those with mimetypes anyway)
     *
     * @param magicDir Path to the magic directory
     */
    private void compareFileMagic(String magicDir) throws Exception {
        Set<String> tikaLacking = new TreeSet<>();
        Set<String> tikaNoMagic = new TreeSet<>();

        // Plausibility check
        File dir = new File(magicDir);
        if ((new File(dir, "elf")).exists() && (new File(dir, "mime")).exists() && (new File(dir, "vorbis")).exists()) {
            // Looks plausible
        } else {
            throw new IllegalArgumentException(magicDir + " doesn't seem to hold uncompressed file magic entries");
        }

        // Find all the mimetypes in the directory
        Set<String> fileMimes = new HashSet<>();
        for (File mf : dir.listFiles()) {
            if (mf.isFile()) {
                try (BufferedReader r = new BufferedReader(new InputStreamReader(new FileInputStream(mf), UTF_8))) {
                    String line;
                    while ((line = r.readLine()) != null) {
                        if (line.startsWith("!:mime") || line.startsWith("#!:mime")) {
                            String mime = line
                                    .substring(7)
                                    .trim();
                            fileMimes.add(mime);
                        }
                    }
                }
            }
        }

        // See how those compare to the Tika ones
        TikaLoader loader = TikaLoader.loadDefault();
        MimeTypes mimeTypes = TikaLoader.getMimeTypes();
        MediaTypeRegistry registry = loader.getMediaTypeRegistry();
        for (String mime : fileMimes) {
            try {
                final MimeType type = mimeTypes.getRegisteredMimeType(mime);

                if (type == null) {
                    // Tika doesn't know about this one
                    tikaLacking.add(mime);
                } else {
                    // Tika knows about this one!

                    // Does Tika have magic for it?
                    boolean hasMagic = type.hasMagic();

                    // How about the children?
                    if (!hasMagic) {
                        for (MediaType child : registry.getChildTypes(type.getType())) {
                            MimeType childType = mimeTypes.getRegisteredMimeType(child.toString());
                            if (childType != null && childType.hasMagic()) {
                                hasMagic = true;
                            }
                        }
                    }

                    // How about the parents?
                    MimeType parentType = type;
                    while (parentType != null && !hasMagic) {
                        if (parentType.hasMagic()) {
                            // Has magic, fine
                            hasMagic = true;
                        } else {
                            // Check the parent next
                            MediaType parent = registry.getSupertype(type.getType());
                            if (parent == MediaType.APPLICATION_XML || parent == MediaType.TEXT_PLAIN || parent == MediaType.OCTET_STREAM) {
                                // Stop checking parents if we hit a top level type
                                parent = null;
                            }
                            if (parent != null) {
                                parentType = mimeTypes.getRegisteredMimeType(parent.toString());
                            } else {
                                parentType = null;
                            }
                        }
                    }
                    if (!hasMagic) {
                        tikaNoMagic.add(mime);
                    }
                }
            } catch (MimeTypeException e) {
                // Broken entry in the file magic directory
                // Silently skip
            }
        }

        // Check how many tika knows about
        int tikaTypes = 0;
        int tikaAliases = 0;
        for (MediaType type : registry.getTypes()) {
            tikaTypes++;
            tikaAliases += registry
                    .getAliases(type)
                    .size();
        }

        // Report
        System.out.println("Tika knows about " + tikaTypes + " unique mime types");
        System.out.println("Tika knows about " + (tikaTypes + tikaAliases) + " mime types including aliases");
        System.out.println("The File Magic directory knows about " + fileMimes.size() + " unique mime types");
        System.out.println();
        System.out.println("The following mime types are known to File but not Tika:");
        for (String mime : tikaLacking) {
            System.out.println("  " + mime);
        }
        System.out.println();
        System.out.println("The following mime types from File have no Tika magic (but their children might):");
        for (String mime : tikaNoMagic) {
            System.out.println("  " + mime);
        }
    }

    /** Swallows the document; {@link #output()} writes the metadata after the parse. */
    private static class NoDocumentMetHandler extends DefaultHandler {

        protected final Metadata metadata;

        protected PrintWriter writer;

        public NoDocumentMetHandler(Metadata metadata, PrintWriter writer) {
            this.metadata = metadata;
            this.writer = writer;
        }

        public void output() throws IOException {
            String[] names = metadata.names();
            Arrays.sort(names);
            for (String name : names) {
                for (String value : metadata.getValues(name)) {
                    writer.println(name + ": " + value);
                }
            }
            writer.flush();
        }
    }

    /**
     * Outputs the Tika metadata as XMP using the Tika XMP module
     */
    private static class NoDocumentXMPMetaHandler extends DefaultHandler {
        protected final Metadata metadata;

        protected PrintWriter writer;

        public NoDocumentXMPMetaHandler(Metadata metadata, PrintWriter writer) {
            this.metadata = metadata;
            this.writer = writer;
        }

        @Override
        public void endDocument() throws SAXException {
            try {
                XMPMetadata xmp = new XMPMetadata(metadata);
                String result;
                result = xmp.toString();
                writer.write(result);
                writer.flush();
            } catch (TikaException e) {
                throw new SAXException(e);
            }
        }
    }

    private static class SimplePasswordProvider implements PasswordProvider, Serializable {
        private final String password;

        public SimplePasswordProvider(String password) {
            this.password = password;
        }

        @Override
        public String getPassword(Metadata metadata) {
            return password;
        }
    }

    private class OutputType {
        public void process(TikaInputStream tis, OutputStream output, Metadata metadata) throws Exception {
            ContentHandler handler = getContentHandler(output, metadata);
            try {
                parser.parse(tis, handler, metadata, context);
            } finally {
                // Metadata is written once parse() returns, never at endDocument: parsers
                // set keys after their SAX document ends (the PDF totals in a finally block,
                // tk:parsed-by-full-set), some never start a document (TIKA-596), and a
                // failed parse still has metadata worth showing before the error.
                if (handler instanceof NoDocumentMetHandler metHandler) {
                    metHandler.output();
                }
            }
        }

        protected ContentHandler getContentHandler(OutputStream output, Metadata metadata) throws Exception {
            throw new UnsupportedOperationException();
        }

    }


    private class NoDocumentJSONMetHandler extends NoDocumentMetHandler {

        public NoDocumentJSONMetHandler(Metadata metadata, PrintWriter writer) {
            super(metadata, writer);
        }

        @Override
        public void output() throws IOException {
            JsonMetadata.setPrettyPrinting(prettyPrint);
            JsonMetadata.toJson(metadata, writer);
            writer.flush();
        }
    }
}
