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
package org.apache.tika.server.core.resource;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Base64;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicLong;
import java.util.regex.Pattern;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import jakarta.ws.rs.BadRequestException;
import jakarta.ws.rs.Consumes;
import jakarta.ws.rs.DELETE;
import jakarta.ws.rs.GET;
import jakarta.ws.rs.POST;
import jakarta.ws.rs.PUT;
import jakarta.ws.rs.Produces;
import jakarta.ws.rs.QueryParam;
import jakarta.ws.rs.WebApplicationException;
import jakarta.ws.rs.core.Context;
import jakarta.ws.rs.core.HttpHeaders;
import jakarta.ws.rs.core.MultivaluedMap;
import jakarta.ws.rs.core.Response;
import jakarta.ws.rs.core.StreamingOutput;
import jakarta.ws.rs.core.UriInfo;
import org.apache.cxf.jaxrs.ext.multipart.Attachment;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import org.apache.tika.config.loader.ChunkBindings;
import org.apache.tika.exception.TikaConfigException;
import org.apache.tika.metadata.Metadata;
import org.apache.tika.metadata.TikaCoreProperties;
import org.apache.tika.metadata.filter.IncludeFieldMetadataFilter;
import org.apache.tika.metadata.filter.MetadataFilter;
import org.apache.tika.mime.MediaType;
import org.apache.tika.parser.ParseContext;
import org.apache.tika.parser.inference.ChunkWindow;
import org.apache.tika.parser.inference.InputKind;
import org.apache.tika.parser.inference.Modality;
import org.apache.tika.renderer.ImageFormat;
import org.apache.tika.renderer.ImageType;
import org.apache.tika.renderer.RenderSettings;
import org.apache.tika.server.core.RequestCompletion;
import org.apache.tika.server.core.TikaServerConfig;

/**
 * The chunks Tika would send to an embedding engine, handed to the caller instead, a window
 * at a time: pieces of markdown or plain text, a PDF's rendered pages, and audio and video segments. The
 * same task that fills an engine's requests builds them; nothing here needs an engine or an
 * {@code "inference"} binding. The request says which the upload is ({@code inputs}); it is
 * not guessed.
 * <p>
 * A request names the largest payload it wants ({@code maxBytes}); the response holds whole
 * chunks of one input up to that, at least one, and {@code next} when there are more. The
 * next request sends {@code next} with either the file again or the {@code key} the server
 * returned for it. What to chunk and how ({@code inputs}, the chunker's words, the segment
 * length, the render) is set on the first request and rides in {@code next}.
 * <p>
 * No document is parsed for its text: markdown is chunked as it was sent, so a caller
 * extracts first ({@code /rmeta}, {@code /unpack}) and sends {@code tk:content}. Text that is
 * not markdown says so ({@code format=text}) and is cut with nothing read as markup. Nothing
 * embedded is read either: unpack a container with {@code /unpack} and send each part.
 */
@jakarta.ws.rs.Path("/chunk")
public class ChunkResource {

    private static final Logger LOG = LoggerFactory.getLogger(ChunkResource.class);
    private static final ObjectMapper MAPPER = new ObjectMapper();
    static final long DEFAULT_MAX_BYTES = 1024L * 1024L;
    private static final List<String> ALL_INPUTS = List.of("text", "pages", "audio", "video");
    private static final Set<String> SETTINGS = Set.of("inputs", "format", "maxChunkWords", "overlapWords",
            "segmentSeconds", "segmentOverlap", "dpi", "imageFormat", "imageType");
    private static final Set<String> PARAMETERS = Set.of("maxBytes", "next", "key", "keep",
            "inputs", "format", "maxChunkWords", "overlapWords", "segmentSeconds", "segmentOverlap",
            "dpi", "imageFormat", "imageType");
    private static final int MAX_WORDS = 100_000;
    // the markdown chunker's own, for a request that sets only the overlap
    private static final int DEFAULT_CHUNK_WORDS = 500;
    private static final int MAX_SEGMENT_SECONDS = 300;
    private static final int MAX_DPI = 1200;
    private static final MediaType PDF = MediaType.application("pdf");
    private static final Set<String> RETURNED = Set.of(
            TikaCoreProperties.TIKA_META_EXCEPTION_WARNING.getName(),
            TikaCoreProperties.CONTAINER_EXCEPTION.getName(),
            org.apache.tika.metadata.HttpHeaders.CONTENT_TYPE.getName());
    // a window and a probe for each input, at most
    private static final int MAX_PARSES = 2 * ALL_INPUTS.size();

    private final TikaResource tikaResource;
    private final ChunkUploadStore store;
    private final long maxResponseBytes;
    private final Budget budget;

    public ChunkResource(TikaResource tikaResource, TikaServerConfig config)
            throws TikaConfigException {
        ChunkWindow text = new ChunkWindow();
        text.setInput(InputKind.TEXT);
        try {
            // at startup, not on every request: the task and the chunker come with tika-inference
            ChunkBindings.dispatcher(text);
        } catch (TikaConfigException e) {
            throw new TikaConfigException("the chunk endpoint needs tika-inference on the "
                    + "classpath: " + e.getMessage(), e);
        }
        this.budget = new Budget(config.getMaxInFlightChunkBytes());
        this.tikaResource = tikaResource;
        this.store = new ChunkUploadStore(
                tikaResource.getPipesParsingHelper().getInputTempDirectory(),
                config.getChunkStoreMaxBytes(), config.getChunkStoreTtlMillis());
        this.maxResponseBytes = config.getMaxChunkResponseBytes();
    }

    @PUT
    @Produces("application/json")
    public Response put(InputStream is, @Context HttpHeaders httpHeaders, @Context UriInfo info)
            throws IOException {
        return upload(is, TikaResource.detectFilename(httpHeaders.getRequestHeaders()), info);
    }

    @POST
    @Consumes("multipart/form-data")
    @Produces("application/json")
    @jakarta.ws.rs.Path("form")
    public Response form(List<Attachment> attachments, @Context UriInfo info) throws IOException {
        // one part and no other: a part ignored today could not be given a meaning later
        if (attachments == null || attachments.size() != 1) {
            throw bad("/chunk/form takes one part, named file; settings are query parameters");
        }
        Attachment att = attachments.get(0);
        String name = att.getContentDisposition() == null ? null
                : att.getContentDisposition().getParameter("name");
        if (!"file".equals(name)) {
            throw bad("/chunk/form takes one part, named file, not '" + name + "'");
        }
        String fileName = att.getContentDisposition() == null ? null
                : att.getContentDisposition().getParameter("filename");
        return upload(att.getObject(InputStream.class), fileName, info);
    }

    @GET
    @Produces("application/json")
    public Response next(@QueryParam("key") String key, @Context UriInfo info) throws IOException {
        // the settings are refused before the key is looked at, and never refresh it
        Request request = new Request(info.getQueryParameters(), maxResponseBytes);
        if (key == null) {
            throw bad("GET /chunk needs key; PUT the file to start");
        }
        ChunkUploadStore.Upload upload = store.get(key);
        if (upload == null) {
            throw refusal(Response.Status.NOT_FOUND,
                    "no upload is kept under that key; send the file again, with next if you have one");
        }
        try (upload) {
            return respond(upload, request);
        }
    }

    @DELETE
    public Response delete(@QueryParam("key") String key, @Context UriInfo info) {
        for (String name : info.getQueryParameters().keySet()) {
            if (!"key".equals(name)) {
                throw bad("unknown parameter '" + name + "'; DELETE /chunk takes key");
            }
        }
        if (key == null) {
            throw bad("DELETE /chunk needs key");
        }
        if (!store.remove(key)) {
            throw refusal(Response.Status.NOT_FOUND, "no upload is kept under that key");
        }
        return Response.noContent().build();
    }

    private Response upload(InputStream is, String fileName, UriInfo info) throws IOException {
        // before the body is read: a request that will be refused does not get to spool
        Request request = new Request(info.getQueryParameters(), maxResponseBytes);
        if (request.params.getFirst("key") != null) {
            throw bad("key goes with GET; a PUT sends the file");
        }
        try (ChunkUploadStore.Upload upload = store.spool(is, fileName)) {
            return respond(upload, request);
        }
    }

    /** A 400 that carries its message whatever exception mappers are installed. */
    private static BadRequestException bad(String message) {
        return new BadRequestException(Response.status(Response.Status.BAD_REQUEST).entity(message)
                .type(jakarta.ws.rs.core.MediaType.TEXT_PLAIN).build());
    }

    private static WebApplicationException refusal(Response.Status status, String message) {
        return new WebApplicationException(Response.status(status).entity(message)
                .type(jakarta.ws.rs.core.MediaType.TEXT_PLAIN).build());
    }

    private Response respond(ChunkUploadStore.Upload upload, Request request) throws IOException {
        Cursor cursor = request.cursor;
        if (cursor.length < 0) {
            cursor.length = upload.size();
        } else if (cursor.length != upload.size()) {
            throw bad("next belongs to a file of " + cursor.length
                    + " bytes; this one has " + upload.size());
        }
        if ("text".equals(cursor.inputs.get(0)) && upload.size() > ChunkBindings.MAX_TEXT_BYTES) {
            throw bad("inputs=text takes at most " + ChunkBindings.MAX_TEXT_BYTES + " bytes; this is "
                    + upload.size());
        }
        Held held = null;
        List<String> warnings = new ArrayList<>();
        try {
            int parses = 0;
            // the first input that has anything from the cursor on
            while (held == null && !cursor.inputs.isEmpty() && parses++ < MAX_PARSES) {
                Parsed parsed = parse(upload, cursor, request.maxBytes, false);
                PipesParsingHelper.ChunkWindowResult result = parsed.result();
                warnings.addAll(parsed.warnings());
                if (result.count() > 0) {
                    held = hold(result);
                    cursor.advance(result.next());
                    continue;
                }
                discard(result);
                if (result.failed() != null && !parsed.broken()) {
                    throw PipesParsingHelper.parseExceptionResponse(scrub(result.failed(), upload));
                }
                if (result.failed() == null && result.next() >= 0) {
                    // it closed on chunks that were never written: the parse did not finish
                    warnings.add(cursor.inputs.get(0) + ": the parse ended early; "
                            + "nothing more of it is returned");
                }
                // an input that gave nothing will give nothing again
                cursor.advance(-1);
            }
            // and no pointer to an input that has nothing: the walk does not end on an empty window
            while (cursor.index == 0 && !cursor.inputs.isEmpty() && parses++ < MAX_PARSES) {
                Parsed probe = parse(upload, cursor, request.maxBytes, true);
                discard(probe.result());
                if (probe.result().failed() != null) {
                    // for the request that asks for this input to report
                    break;
                }
                if (probe.result().candidates() > 0 && !probe.broken()) {
                    break;
                }
                // dropped here, so what it said goes with this response
                warnings.addAll(probe.warnings());
                cursor.advance(-1);
            }
        } catch (IOException | RuntimeException e) {
            if (held != null) {
                held.release();
            }
            throw e;
        }
        boolean more = !cursor.inputs.isEmpty();
        String key = upload.key();
        if (more) {
            if (key == null && request.keep && store.keep(upload)) {
                key = upload.key();
            }
            upload.touch();
        } else if (key != null) {
            // nothing left to ask for
            store.remove(key);
            key = null;
        }
        return Response.ok(body(held, warnings, key, more ? cursor.encode() : null)).build();
    }

    /** What one parse gave: its window, what it warned of, and whether the document failed. */
    private record Parsed(PipesParsingHelper.ChunkWindowResult result, List<String> warnings,
                          boolean broken) {
    }

    /** One parse: a window of the cursor's input, or a count of what it has. */
    private Parsed parse(ChunkUploadStore.Upload upload, Cursor cursor, long maxBytes,
                         boolean probe) throws IOException {
        Metadata metadata = tikaResource.newRequestMetadata();
        if (upload.fileName() != null) {
            metadata.set(TikaCoreProperties.RESOURCE_NAME_KEY, upload.fileName());
        }
        TikaResource.logRequest(LOG, "/chunk", metadata);
        PipesParsingHelper.ChunkWindowResult result = tikaResource.parseChunkWindow(
                upload.relativeName(), metadata, context(cursor, maxBytes, probe));
        boolean handled = false;
        try {
            if (result.refused() != null) {
                throw bad(result.refused());
            }
            List<String> warnings = new ArrayList<>();
            boolean broken = false;
            for (int i = 0; i < result.metadataList().size(); i++) {
                Metadata document = result.metadataList().get(i);
                // as the worker formatted it: exception-reporting decides how much is said
                String stack = i == 0 ? document.get(TikaCoreProperties.CONTAINER_EXCEPTION) : null;
                if (stack != null) {
                    broken = true;
                    warnings.add("parse exception: " + scrub(stack, upload));
                }
                for (String w : document.getValues(TikaCoreProperties.TIKA_META_EXCEPTION_WARNING)) {
                    warnings.add(scrub(w, upload));
                }
            }
            if (!broken && result.candidates() == 0 && !result.metadataList().isEmpty()) {
                // nothing came of it: say so when it is not the kind of file that was announced
                MediaType type = MediaType.parse(result.metadataList().get(0)
                        .get(org.apache.tika.metadata.HttpHeaders.CONTENT_TYPE));
                String input = cursor.inputs.get(0);
                if ("pages".equals(input) && (type == null || !PDF.equals(type.getBaseType()))) {
                    throw bad("inputs=pages takes a PDF; this is " + type);
                }
                if (("audio".equals(input) || "video".equals(input))
                        && (type == null || InputKind.of(type) != InputKind.MEDIA)) {
                    throw bad("inputs=" + input + " takes an audio or video file; this is " + type);
                }
            }
            handled = true;
            return new Parsed(result, warnings, broken);
        } finally {
            if (!handled) {
                discard(result);
            }
        }
    }

    /** The spool file is the server's business: its path and name do not go back to a caller. */
    private static String scrub(String message, ChunkUploadStore.Upload upload) {
        return message.replaceAll("\\S*" + Pattern.quote(upload.relativeName()), "the upload");
    }

    /** A window on disk until its caller has read it, counted against the server's budget. */
    private final class Held {
        private final PipesParsingHelper.ChunkWindowResult result;
        private final long bytes;
        private final AtomicBoolean released = new AtomicBoolean();

        private Held(PipesParsingHelper.ChunkWindowResult result, long bytes) {
            this.result = result;
            this.bytes = bytes;
        }

        void release() {
            if (released.compareAndSet(false, true)) {
                discard(result);
                budget.release(bytes);
            }
        }
    }

    /** Bytes of windows parsed and not yet read by their callers, against a cap. */
    static final class Budget {
        private final long maxBytes;
        private final AtomicLong pending = new AtomicLong();

        Budget(long maxBytes) {
            this.maxBytes = maxBytes;
        }

        /** One window always passes when nothing else waits, as one chunk is always returned. */
        boolean charge(long bytes) {
            while (true) {
                long current = pending.get();
                if (current > 0 && bytes > maxBytes - current) {
                    return false;
                }
                if (pending.compareAndSet(current, current + bytes)) {
                    return true;
                }
            }
        }

        void release(long bytes) {
            pending.addAndGet(-bytes);
        }

        long pending() {
            return pending.get();
        }
    }

    private Held hold(PipesParsingHelper.ChunkWindowResult result) throws IOException {
        long bytes = result.chunksFile() == null ? 0 : Files.size(result.chunksFile());
        if (!budget.charge(bytes)) {
            discard(result);
            throw new WebApplicationException(Response.status(Response.Status.TOO_MANY_REQUESTS)
                    .header(HttpHeaders.RETRY_AFTER, 1)
                    .entity("too many /chunk responses are waiting to be read; try again")
                    .type(jakarta.ws.rs.core.MediaType.TEXT_PLAIN).build());
        }
        Held held = new Held(result, bytes);
        // whatever becomes of the response; the body's own finally is for a server with no Jetty
        RequestCompletion.run(held::release);
        return held;
    }

    private static void discard(PipesParsingHelper.ChunkWindowResult result) {
        if (result != null && result.chunksFile() != null) {
            try {
                Files.deleteIfExists(result.chunksFile());
            } catch (IOException e) {
                LOG.warn("could not delete a chunk window: {}", result.chunksFile().getFileName(), e);
            }
        }
    }

    private static StreamingOutput body(Held held, List<String> warnings, String key,
                                        String next) {
        ObjectNode tail = MAPPER.createObjectNode();
        if (!warnings.isEmpty()) {
            ArrayNode array = tail.putArray("warnings");
            new LinkedHashSet<>(warnings).forEach(array::add);
        }
        if (key != null) {
            tail.put("key", key);
        }
        if (next != null) {
            tail.put("next", next);
        }
        Path chunks = held == null ? null : held.result.chunksFile();
        return out -> {
            try {
                out.write("{\"chunks\":".getBytes(StandardCharsets.UTF_8));
                if (chunks == null) {
                    out.write("[]".getBytes(StandardCharsets.UTF_8));
                } else {
                    Files.copy(chunks, out);
                }
                String rest = MAPPER.writeValueAsString(tail);
                // the tail object's fields after the array, or just its closing brace
                out.write((tail.isEmpty() ? "}" : "," + rest.substring(1))
                        .getBytes(StandardCharsets.UTF_8));
            } finally {
                if (held != null) {
                    held.release();
                }
            }
        };
    }

    private ParseContext context(Cursor cursor, long maxBytes, boolean probe) {
        ParseContext context = tikaResource.createRequestContext();
        String input = cursor.inputs.get(0);
        ChunkWindow window = new ChunkWindow();
        window.setIndex(cursor.index);
        window.setMaxBytes(maxBytes);
        window.setProbe(probe);
        // on every window: a pair the worker cannot cut is refused at once, not mid-walk
        window.setSegmentSeconds(cursor.segmentSeconds);
        window.setSegmentOverlap(cursor.segmentOverlap);
        switch (input) {
            case "text" -> {
                window.setInput(InputKind.TEXT);
                window.setMaxChunkWords(cursor.maxChunkWords);
                window.setOverlapWords(cursor.overlapWords);
                window.setPlainText(cursor.plainText);
            }
            case "pages" -> {
                window.setInput(InputKind.PAGES);
                if (cursor.dpi >= 0 || cursor.imageFormat != null || cursor.imageType != null) {
                    RenderSettings render = new RenderSettings();
                    render.setDpi(cursor.dpi >= 0 ? cursor.dpi : null);
                    render.setImageFormat(cursor.imageFormat == null ? null
                            : ImageFormat.valueOf(cursor.imageFormat));
                    render.setImageType(cursor.imageType == null ? null
                            : ImageType.valueOf(cursor.imageType));
                    window.setRender(render);
                }
            }
            default -> {
                window.setInput(InputKind.MEDIA);
                window.setModality("audio".equals(input) ? Modality.AUDIO : Modality.VISUAL);
            }
        }
        context.set(ChunkWindow.class, window);
        // after the TEXT stage: only what the response reads comes back from the worker
        context.set(MetadataFilter.class, new IncludeFieldMetadataFilter(RETURNED));
        return context;
    }

    /** A request's query, checked whole before any of it is acted on. */
    static final class Request {
        final MultivaluedMap<String, String> params;
        final long maxBytes;
        final boolean keep;
        final Cursor cursor;

        Request(MultivaluedMap<String, String> params, long maxResponseBytes) {
            this.params = params;
            for (String name : params.keySet()) {
                if (!PARAMETERS.contains(name)) {
                    throw bad("unknown parameter '" + name + "'; /chunk takes "
                            + new java.util.TreeSet<>(PARAMETERS));
                }
            }
            maxBytes = number(params, "maxBytes", Math.min(DEFAULT_MAX_BYTES, maxResponseBytes),
                    1, maxResponseBytes);
            String keepValue = params.getFirst("keep");
            if (keepValue != null && !"true".equals(keepValue) && !"false".equals(keepValue)) {
                throw bad("keep must be true or false, not '" + keepValue + "'");
            }
            String next = params.getFirst("next");
            // a caller that sends the file again with next is not walking by key: keep only if asked
            keep = keepValue == null ? next == null : "true".equals(keepValue);
            if (next == null) {
                cursor = Cursor.start(params);
            } else {
                for (String name : params.keySet()) {
                    if (SETTINGS.contains(name)) {
                        throw bad("'" + name + "' was set by the first request "
                                + "and rides in next; with next send only maxBytes, key and keep");
                    }
                }
                cursor = Cursor.decode(next);
            }
        }
    }

    private static long number(MultivaluedMap<String, String> params, String name, long dflt,
                               long min, long max) {
        String value = params.getFirst(name);
        if (value == null) {
            return dflt;
        }
        long n;
        try {
            n = Long.parseLong(value.trim());
        } catch (NumberFormatException e) {
            throw bad(name + " must be a number, not '" + value + "'");
        }
        if (n < min || n > max) {
            throw bad(name + " must be between " + min + " and " + max
                    + ", not " + n);
        }
        return n;
    }

    /**
     * Where a document's chunking stands, and how it was asked for: the inputs still to go,
     * first one current, and the next chunk of that one. Travels as {@code next}; it names
     * nothing on the server, so it is checked as a first request's settings are and no further.
     */
    static final class Cursor {
        final List<String> inputs = new ArrayList<>();
        int index;
        long length = -1;
        int maxChunkWords = -1;
        int overlapWords = -1;
        // format=text; markdown is what text is unless said
        boolean plainText;
        boolean formatGiven;
        int segmentSeconds = -1;
        int segmentOverlap = -1;
        int dpi = -1;
        String imageFormat;
        String imageType;

        static Cursor start(MultivaluedMap<String, String> params) {
            Cursor c = new Cursor();
            String inputs = params.getFirst("inputs");
            if (inputs == null) {
                // said, not guessed from the upload
                throw bad("inputs is needed: text (markdown, or plain text with format=text), pages (a PDF), or audio and/or "
                        + "video (a media file)");
            }
            for (String input : inputs.split(",", -1)) {
                String name = input.trim().toLowerCase(Locale.ROOT);
                if (!ALL_INPUTS.contains(name)) {
                    throw bad("inputs may hold " + ALL_INPUTS + ", not '"
                            + input.trim() + "'");
                }
                if (!c.inputs.contains(name)) {
                    c.inputs.add(name);
                }
            }
            String format = params.getFirst("format");
            if (format != null) {
                String name = format.trim().toLowerCase(Locale.ROOT);
                if (!name.equals("markdown") && !name.equals("text")) {
                    throw bad("format may be markdown or text, not '" + format.trim() + "'");
                }
                c.formatGiven = true;
                c.plainText = name.equals("text");
            }
            c.maxChunkWords = (int) number(params, "maxChunkWords", -1, 1, MAX_WORDS);
            c.overlapWords = (int) number(params, "overlapWords", -1, 0, MAX_WORDS);
            c.segmentSeconds = (int) number(params, "segmentSeconds", -1, 1, MAX_SEGMENT_SECONDS);
            c.segmentOverlap = (int) number(params, "segmentOverlap", -1, 0, MAX_SEGMENT_SECONDS);
            c.dpi = (int) number(params, "dpi", -1, 1, MAX_DPI);
            c.imageFormat = name(params.getFirst("imageFormat"), "imageFormat", ImageFormat.class);
            c.imageType = name(params.getFirst("imageType"), "imageType", ImageType.class);
            String problem = c.problem();
            if (problem != null) {
                throw bad(problem);
            }
            return c;
        }

        private static <E extends Enum<E>> String name(String value, String param, Class<E> type) {
            if (value == null) {
                return null;
            }
            try {
                return Enum.valueOf(type, value.trim().toUpperCase(Locale.ROOT)).name();
            } catch (IllegalArgumentException e) {
                throw bad(param + " may not be '" + value + "'");
            }
        }

        /**
         * What is wrong with the settings as a set, or null. A chunk must be at least twice
         * its overlap: closer than that and a document becomes nearly a chunk per word.
         * An overlap given alone is held to the size it will meet in the worker, which
         * refuses the rest (a segment against the configured overlap).
         */
        private String problem() {
            if (inputs.isEmpty()) {
                return "inputs is empty";
            }
            boolean text = inputs.contains("text");
            boolean pages = inputs.contains("pages");
            if ((text || pages) && inputs.size() > 1) {
                return "inputs=" + (text ? "text" : "pages") + " stands alone: each is another "
                        + "kind of upload";
            }
            // a setting says how one input is made; beside another it would be ignored
            if (!text && (maxChunkWords >= 0 || overlapWords >= 0)) {
                return "maxChunkWords and overlapWords go with inputs=text";
            }
            if (!text && (formatGiven || plainText)) {
                return "format goes with inputs=text";
            }
            if (!pages && (dpi >= 0 || imageFormat != null || imageType != null)) {
                return "dpi, imageFormat and imageType go with inputs=pages";
            }
            if ((text || pages) && (segmentSeconds >= 0 || segmentOverlap >= 0)) {
                return "segmentSeconds and segmentOverlap go with inputs=audio or video";
            }
            int words = maxChunkWords < 0 ? DEFAULT_CHUNK_WORDS : maxChunkWords;
            if (overlapWords >= 0 && overlapWords * 2L > words) {
                return "overlapWords may be at most half of maxChunkWords (" + words + "), not "
                        + overlapWords;
            }
            if (segmentSeconds >= 0 && segmentOverlap >= segmentSeconds) {
                return "segmentOverlap must be less than segmentSeconds (" + segmentSeconds
                        + "), not " + segmentOverlap;
            }
            return null;
        }

        /** Moves to chunk {@code next} of the current input, or to the next input after its last. */
        void advance(int next) {
            if (next >= 0) {
                index = next;
            } else {
                inputs.remove(0);
                index = 0;
            }
        }

        String encode() {
            ObjectNode node = MAPPER.createObjectNode();
            node.put("v", 1);
            ArrayNode in = node.putArray("in");
            inputs.forEach(in::add);
            node.put("i", index);
            node.put("len", length);
            node.put("w", maxChunkWords);
            node.put("o", overlapWords);
            if (plainText) {
                node.put("f", "text");
            }
            node.put("s", segmentSeconds);
            node.put("so", segmentOverlap);
            node.put("dpi", dpi);
            if (imageFormat != null) {
                node.put("fmt", imageFormat);
            }
            if (imageType != null) {
                node.put("type", imageType);
            }
            return Base64.getUrlEncoder().withoutPadding()
                    .encodeToString(node.toString().getBytes(StandardCharsets.UTF_8));
        }

        static Cursor decode(String token) {
            try {
                JsonNode node = MAPPER.readTree(Base64.getUrlDecoder().decode(token));
                if (node.path("v").asInt() != 1 || !node.path("in").isArray()
                        || node.path("in").isEmpty() || node.path("in").size() > ALL_INPUTS.size()) {
                    throw new IllegalArgumentException();
                }
                Cursor c = new Cursor();
                for (JsonNode input : node.path("in")) {
                    if (!ALL_INPUTS.contains(input.asText()) || c.inputs.contains(input.asText())) {
                        throw new IllegalArgumentException();
                    }
                    c.inputs.add(input.asText());
                }
                c.index = setting(node, "i", 0, Integer.MAX_VALUE, false);
                c.length = node.path("len").asLong(-1);
                c.maxChunkWords = setting(node, "w", 1, MAX_WORDS, true);
                c.overlapWords = setting(node, "o", 0, MAX_WORDS, true);
                if (node.has("f")) {
                    if (!"text".equals(node.get("f").asText())) {
                        throw new IllegalArgumentException();
                    }
                    c.plainText = true;
                }
                c.segmentSeconds = setting(node, "s", 1, MAX_SEGMENT_SECONDS, true);
                c.segmentOverlap = setting(node, "so", 0, MAX_SEGMENT_SECONDS, true);
                c.dpi = setting(node, "dpi", 1, MAX_DPI, true);
                c.imageFormat = node.hasNonNull("fmt")
                        ? ImageFormat.valueOf(node.get("fmt").asText()).name() : null;
                c.imageType = node.hasNonNull("type")
                        ? ImageType.valueOf(node.get("type").asText()).name() : null;
                if (c.length < 0 || c.problem() != null) {
                    throw new IllegalArgumentException();
                }
                return c;
            } catch (IOException | RuntimeException e) {
                throw bad("next is not a pointer this server returned");
            }
        }

        /** An integer in the range a first request allows, or -1 where unset is allowed. */
        private static int setting(JsonNode node, String field, int min, int max, boolean unset) {
            JsonNode value = node.get(field);
            if (value == null || !value.isIntegralNumber() || !value.canConvertToInt()) {
                throw new IllegalArgumentException();
            }
            int n = value.intValue();
            if ((n < min || n > max) && !(unset && n == -1)) {
                throw new IllegalArgumentException();
            }
            return n;
        }
    }
}
