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
package org.apache.tika.config.loader;

import java.io.IOException;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;

import org.apache.tika.config.JsonConfig;
import org.apache.tika.config.ParseContextConfig;
import org.apache.tika.exception.TikaConfigException;
import org.apache.tika.mime.MediaType;
import org.apache.tika.parser.ParseContext;
import org.apache.tika.parser.inference.ChunkWindow;
import org.apache.tika.parser.inference.InferenceBinding;
import org.apache.tika.parser.inference.InferenceDispatcher;
import org.apache.tika.parser.inference.InferenceSelection;
import org.apache.tika.parser.inference.InferenceTask;
import org.apache.tika.parser.inference.InputKind;
import org.apache.tika.parser.inference.MediaConfig;
import org.apache.tika.parser.inference.Modality;
import org.apache.tika.parser.inference.TextChunker;
import org.apache.tika.renderer.RenderSettings;

/**
 * The one-binding dispatcher a {@link ChunkWindow} runs on: the {@code embed} task with an
 * {@code "inference"} binding's defaults and no engine. The binding is named for what it
 * yields: {@code text}, {@code pages}, {@code images}, {@code audio} or {@code video}.
 *
 * @since Apache Tika 4.4
 */
public final class ChunkBindings {

    private static final String PDF_PARSER = "pdf-parser";

    private ChunkBindings() {
    }

    public static InferenceDispatcher dispatcher(ChunkWindow window) throws TikaConfigException {
        ObjectMapper mapper = TikaObjectMapperFactory.getMapper();
        ClassLoader loader = ChunkBindings.class.getClassLoader();
        InputKind input = window.getInput();
        Modality modality = window.getModality();
        if (input == null) {
            throw new TikaConfigException("chunk-window needs an input");
        }
        if (input == InputKind.MEDIA && modality != Modality.AUDIO && modality != Modality.VISUAL) {
            throw new TikaConfigException("a MEDIA chunk-window needs modality AUDIO or VISUAL");
        }
        String id = input != InputKind.MEDIA ? input.name().toLowerCase(Locale.ROOT)
                : modality == Modality.AUDIO ? "audio" : "video";
        InferenceBinding.Builder builder = InferenceBinding.builder(id, "none", input)
                .maxBytes(InferenceLoader.DEFAULT_MAX_BYTES)
                .maxChunks(input == InputKind.MEDIA ? InferenceLoader.DEFAULT_MEDIA_MAX_CHUNKS : -1);
        if (input == InputKind.MEDIA) {
            builder.modality(modality);
        }
        if (input == InputKind.IMAGES) {
            Set<MediaType> exclude = new HashSet<>();
            for (String t : InferenceLoader.NON_RASTER) {
                exclude.add(MediaType.parse(t));
            }
            builder.exclude(exclude);
        }
        if (input == InputKind.TEXT) {
            ObjectNode config = mapper.createObjectNode();
            if (window.getMaxChunkWords() >= 0) {
                config.put("maxChunkWords", window.getMaxChunkWords());
            }
            if (window.getOverlapWords() >= 0) {
                config.put("overlapWords", window.getOverlapWords());
            }
            builder.chunker(ComponentInstantiator.instantiateComponent("markdown-chunker", config,
                    mapper, loader, TextChunker.class, true));
        }
        InferenceTask task = ComponentInstantiator.instantiateComponent("embed",
                mapper.createObjectNode(), mapper, loader, InferenceTask.class, true);
        return new InferenceDispatcher(List.of(
                new InferenceDispatcher.Bound(builder.build(), null, List.of(task))));
    }

    /**
     * Puts the window's own settings where its parse reads them. No {@code "inference"}
     * selection applies: the window's binding is not one of the configured ones.
     * <p>
     * PAGES: a request-level {@code pdf-parser.pages}, the last layer the PDF parser resolves,
     * so a configured {@code pages} at any tier does not undo it, and, being request JSON,
     * bounded by the operator's render limits where the parser resolves it. The page's text
     * is not read and nothing is emitted: only the renders are wanted. MEDIA: the configured
     * {@code media} with the window's segment length and overlap.
     */
    public static void apply(ChunkWindow window, ParseContext context)
            throws TikaConfigException, IOException {
        context.setJsonConfig(InferenceLoader.KEY, (JsonConfig) null);
        context.set(InferenceSelection.class, new InferenceSelection());
        if (window.getInput() == InputKind.PAGES) {
            ObjectMapper mapper = TikaObjectMapperFactory.getPlainMapper();
            JsonConfig existing = context.getJsonConfig(PDF_PARSER);
            ObjectNode parser = existing == null ? mapper.createObjectNode()
                    : (ObjectNode) mapper.readTree(existing.json());
            ObjectNode pages = parser.withObject("/pages");
            pages.putArray("inference").add(InputKind.PAGES.name());
            pages.put("text", "NONE");
            pages.withObject("/emit").put("enabled", false);
            RenderSettings render = window.getRender();
            if (render != null) {
                ObjectNode node = pages.withObject("/render");
                if (render.getDpi() != null) {
                    node.put("dpi", render.getDpi());
                }
                if (render.getImageFormat() != null) {
                    node.put("imageFormat", render.getImageFormat().name());
                }
                if (render.getImageType() != null) {
                    node.put("imageType", render.getImageType().name());
                }
            }
            // untrusted, as the request it stands for: the parser clamps its render to the operator's
            context.setJsonConfig(PDF_PARSER, mapper.writeValueAsString(parser), false);
        } else if (window.getInput() == InputKind.MEDIA
                && (window.getSegmentSeconds() >= 0 || window.getSegmentOverlap() >= 0)) {
            MediaConfig configured = ParseContextConfig.getConfig(context, "media",
                    MediaConfig.class, new MediaConfig());
            MediaConfig media = new MediaConfig();
            media.setMaxSegments(configured.getMaxSegments());
            media.getSegment().setSeconds(window.getSegmentSeconds() >= 0
                    ? window.getSegmentSeconds() : configured.getSegment().getSeconds());
            media.getSegment().setOverlap(window.getSegmentOverlap() >= 0
                    ? window.getSegmentOverlap() : configured.getSegment().getOverlap());
            media.initialize();
            context.setJsonConfig("media", (JsonConfig) null);
            context.set(MediaConfig.class, media);
        }
    }
}
