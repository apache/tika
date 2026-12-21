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

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import jakarta.ws.rs.BadRequestException;
import jakarta.ws.rs.Consumes;
import jakarta.ws.rs.DELETE;
import jakarta.ws.rs.GET;
import jakarta.ws.rs.NotFoundException;
import jakarta.ws.rs.POST;
import jakarta.ws.rs.PUT;
import jakarta.ws.rs.Produces;
import jakarta.ws.rs.QueryParam;
import jakarta.ws.rs.core.Context;
import jakarta.ws.rs.core.HttpHeaders;
import jakarta.ws.rs.core.MultivaluedMap;
import jakarta.ws.rs.core.Response;
import jakarta.ws.rs.core.StreamingOutput;
import jakarta.ws.rs.core.UriInfo;
import org.apache.cxf.jaxrs.ext.multipart.Attachment;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import org.apache.tika.extractor.DocumentSelector;
import org.apache.tika.extractor.InlineOnlyDocumentSelector;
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
import org.apache.tika.server.core.TikaServerConfig;

/**
 * The chunks Tika would send to an embedding engine, handed to the caller instead, a window
 * at a time: text pieces, rendered pages, inline images, and audio and video segments. The
 * same task that fills an engine's requests builds them; nothing here needs an engine or an
 * {@code "inference"} binding.
 * <p>
 * A request names the largest payload it wants ({@code maxBytes}); the response holds whole
 * chunks up to that, at least one, and {@code _next} when there are more. The next request
 * sends {@code next} with either the file again or the {@code _key} the server returned
 * for it. What to chunk and how ({@code inputs}, the chunker's words, the segment length,
 * the render) is set on the first request and rides in {@code _next}.
 * <p>
 * Only the document and its inline images are chunked; a container's attachments are not
 * parsed. Unpack them with {@code /unpack} and send each here.
 */
@jakarta.ws.rs.Path("/chunk")
public class ChunkResource {

    private static final Logger LOG = LoggerFactory.getLogger(ChunkResource.class);
    private static final ObjectMapper MAPPER = new ObjectMapper();
    static final long DEFAULT_MAX_BYTES = 1024L * 1024L;
    private static final List<String> ALL_INPUTS = List.of("text", "pages", "images", "audio", "video");
    private static final Set<String> RETURNED = Set.of(
            TikaCoreProperties.TIKA_META_EXCEPTION_WARNING.getName(),
            TikaCoreProperties.CONTAINER_EXCEPTION.getName(),
            org.apache.tika.metadata.HttpHeaders.CONTENT_TYPE.getName());
    // an input that yields nothing is skipped within the request, this many times at most
    private static final int MAX_PARSES = ALL_INPUTS.size() + 1;

    private final TikaResource tikaResource;
    private final ChunkUploadStore store;
    private final long maxResponseBytes;

    public ChunkResource(TikaResource tikaResource, TikaServerConfig config) {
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
        return upload(is, httpHeaders.getRequestHeaders(), info);
    }

    @POST
    @Consumes("multipart/form-data")
    @Produces("application/json")
    @jakarta.ws.rs.Path("form")
    public Response form(Attachment att, @Context UriInfo info) throws IOException {
        return upload(att.getObject(InputStream.class), att.getHeaders(), info);
    }

    @GET
    @Produces("application/json")
    public Response next(@QueryParam("key") String key, @Context UriInfo info) throws IOException {
        if (key == null) {
            throw new BadRequestException("GET /chunk needs key and next; PUT the file to start");
        }
        ChunkUploadStore.Upload upload = store.get(key);
        if (upload == null) {
            throw new NotFoundException("no upload is kept under that key; send the file again with next");
        }
        return respond(upload, info.getQueryParameters());
    }

    @DELETE
    public Response delete(@QueryParam("key") String key) {
        if (!store.remove(key)) {
            throw new NotFoundException("no upload is kept under that key");
        }
        return Response.noContent().build();
    }

    private Response upload(InputStream is, MultivaluedMap<String, String> headers, UriInfo info)
            throws IOException {
        return respond(store.add(is, TikaResource.detectFilename(headers)), info.getQueryParameters());
    }

    private Response respond(ChunkUploadStore.Upload upload, MultivaluedMap<String, String> params)
            throws IOException {
        PipesParsingHelper.ChunkWindowResult result = null;
        Cursor cursor;
        List<String> warnings = new ArrayList<>();
        try (upload) {
            long maxBytes = number(params, "maxBytes", DEFAULT_MAX_BYTES, 1, maxResponseBytes);
            String next = params.getFirst("next");
            cursor = next == null ? Cursor.start(params, upload.size()) : Cursor.decode(next);
            if (cursor.length != upload.size()) {
                throw new BadRequestException("next belongs to a file of " + cursor.length
                        + " bytes; this one has " + upload.size());
            }
            for (int parses = 0; parses < MAX_PARSES && !cursor.inputs.isEmpty(); parses++) {
                Metadata metadata = tikaResource.newRequestMetadata();
                if (upload.fileName() != null) {
                    metadata.set(TikaCoreProperties.RESOURCE_NAME_KEY, upload.fileName());
                }
                TikaResource.logRequest(LOG, "/chunk", metadata);
                result = tikaResource.parseChunkWindow(upload.relativeName(), metadata,
                        context(cursor, maxBytes));
                Metadata root = result.metadataList().isEmpty() ? null : result.metadataList().get(0);
                if (root != null) {
                    cursor.prune(MediaType.parse(root.get(org.apache.tika.metadata.HttpHeaders.CONTENT_TYPE)));
                    for (String w : root.getValues(TikaCoreProperties.TIKA_META_EXCEPTION_WARNING)) {
                        warnings.add(w);
                    }
                    String stack = root.get(TikaCoreProperties.CONTAINER_EXCEPTION);
                    if (stack != null) {
                        warnings.add("parse exception: " + stack.lines().findFirst().orElse(""));
                    }
                }
                cursor.advance(result.next());
                if (result.count() > 0) {
                    break;
                }
                discard(result);
                result = null;
            }
        } catch (IOException | RuntimeException e) {
            discard(result);
            throw e;
        }
        return Response.ok(body(result, warnings, upload.key(), cursor)).build();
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

    private static StreamingOutput body(PipesParsingHelper.ChunkWindowResult result,
                                        List<String> warnings, String key, Cursor cursor) {
        ObjectNode tail = MAPPER.createObjectNode();
        tail.put("oversized", result != null && result.oversized());
        if (!warnings.isEmpty()) {
            ArrayNode array = tail.putArray("warnings");
            new LinkedHashSet<>(warnings).forEach(array::add);
        }
        if (key != null) {
            tail.put("_key", key);
        }
        if (!cursor.inputs.isEmpty()) {
            tail.put("_next", cursor.encode());
        }
        Path chunks = result == null ? null : result.chunksFile();
        return out -> {
            try {
                out.write("{\"chunks\":".getBytes(StandardCharsets.UTF_8));
                if (chunks == null) {
                    out.write("[]".getBytes(StandardCharsets.UTF_8));
                } else {
                    Files.copy(chunks, out);
                }
                out.write(',');
                // the tail object without its opening brace
                out.write(MAPPER.writeValueAsString(tail).substring(1).getBytes(StandardCharsets.UTF_8));
            } finally {
                discard(result);
            }
        };
    }

    private ParseContext context(Cursor cursor, long maxBytes) {
        ParseContext context = tikaResource.createRequestContext();
        String input = cursor.inputs.get(0);
        ChunkWindow window = new ChunkWindow();
        window.setIndex(cursor.index);
        window.setMaxBytes(maxBytes);
        switch (input) {
            case "text" -> {
                window.setInput(InputKind.TEXT);
                window.setMaxChunkWords(cursor.maxChunkWords);
                window.setOverlapWords(cursor.overlapWords);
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
            case "images" -> window.setInput(InputKind.IMAGES);
            default -> {
                window.setInput(InputKind.MEDIA);
                window.setModality("audio".equals(input) ? Modality.AUDIO : Modality.VISUAL);
                window.setSegmentSeconds(cursor.segmentSeconds);
                window.setSegmentOverlap(cursor.segmentOverlap);
            }
        }
        context.set(ChunkWindow.class, window);
        // attachments are the caller's to unpack and send
        context.set(DocumentSelector.class, new InlineOnlyDocumentSelector());
        // the text the TEXT stage chunks is the content this server's /rmeta returns
        tikaResource.setupContentHandlerFactoryIfNeeded(context, null);
        // after the TEXT stage: only what the response reads comes back from the worker
        context.set(MetadataFilter.class, new IncludeFieldMetadataFilter(RETURNED));
        return context;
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
            throw new BadRequestException(name + " must be a number, not '" + value + "'");
        }
        if (n < min || n > max) {
            throw new BadRequestException(name + " must be between " + min + " and " + max
                    + ", not " + n);
        }
        return n;
    }

    /**
     * Where a document's chunking stands, and how it was asked for: the inputs still to go,
     * first one current, and the next chunk of that one. Travels as {@code _next}; it names
     * nothing on the server, so it is only bounds-checked.
     */
    static final class Cursor {
        private List<String> inputs = new ArrayList<>();
        private int index;
        private long length;
        private boolean pruned;
        private int maxChunkWords = -1;
        private int overlapWords = -1;
        private int segmentSeconds = -1;
        private int segmentOverlap = -1;
        private int dpi = -1;
        private String imageFormat;
        private String imageType;

        static Cursor start(MultivaluedMap<String, String> params, long length) {
            Cursor c = new Cursor();
            c.length = length;
            String inputs = params.getFirst("inputs");
            if (inputs == null || inputs.isBlank()) {
                c.inputs.addAll(ALL_INPUTS);
            } else {
                for (String input : inputs.split(",")) {
                    String name = input.trim().toLowerCase(Locale.ROOT);
                    if (!ALL_INPUTS.contains(name)) {
                        throw new BadRequestException("inputs may hold " + ALL_INPUTS + ", not '"
                                + input.trim() + "'");
                    }
                    if (!c.inputs.contains(name)) {
                        c.inputs.add(name);
                    }
                }
            }
            c.maxChunkWords = (int) number(params, "maxChunkWords", -1, 1, 100_000);
            c.overlapWords = (int) number(params, "overlapWords", -1, 0, 100_000);
            c.segmentSeconds = (int) number(params, "segmentSeconds", -1, 1, 3600);
            c.segmentOverlap = (int) number(params, "segmentOverlap", -1, 0, 3600);
            c.dpi = (int) number(params, "dpi", -1, 1, 1200);
            c.imageFormat = name(params, "imageFormat", ImageFormat.class);
            c.imageType = name(params, "imageType", ImageType.class);
            return c;
        }

        private static <E extends Enum<E>> String name(MultivaluedMap<String, String> params,
                                                       String param, Class<E> type) {
            String value = params.getFirst(param);
            if (value == null) {
                return null;
            }
            try {
                return Enum.valueOf(type, value.trim().toUpperCase(Locale.ROOT)).name();
            } catch (IllegalArgumentException e) {
                throw new BadRequestException(param + " may not be '" + value + "'");
            }
        }

        /** Drops the inputs a document of this type cannot yield, once its type is known. */
        void prune(MediaType type) {
            if (pruned || type == null) {
                return;
            }
            pruned = true;
            boolean media = InputKind.of(type) == InputKind.MEDIA;
            String current = inputs.get(0);
            inputs.removeIf(input -> !input.equals(current) && switch (input) {
                case "audio", "video" -> !media;
                // only the PDF parser renders pages for inference
                case "pages" -> !"application/pdf".equals(type.getBaseType().toString());
                default -> false;
            });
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
            node.put("p", pruned);
            node.put("w", maxChunkWords);
            node.put("o", overlapWords);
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
                c.index = bounded(node, "i", 0, Integer.MAX_VALUE);
                c.length = node.path("len").asLong(-1);
                c.pruned = node.path("p").asBoolean();
                c.maxChunkWords = bounded(node, "w", -1, 100_000);
                c.overlapWords = bounded(node, "o", -1, 100_000);
                c.segmentSeconds = bounded(node, "s", -1, 3600);
                c.segmentOverlap = bounded(node, "so", -1, 3600);
                c.dpi = bounded(node, "dpi", -1, 1200);
                c.imageFormat = node.hasNonNull("fmt")
                        ? ImageFormat.valueOf(node.get("fmt").asText()).name() : null;
                c.imageType = node.hasNonNull("type")
                        ? ImageType.valueOf(node.get("type").asText()).name() : null;
                return c;
            } catch (IOException | RuntimeException e) {
                throw new BadRequestException("next is not a pointer this server returned");
            }
        }

        private static int bounded(JsonNode node, String field, int min, int max) {
            int n = node.path(field).asInt(min - 1);
            if (n < min || n > max) {
                throw new IllegalArgumentException();
            }
            return n;
        }
    }
}
