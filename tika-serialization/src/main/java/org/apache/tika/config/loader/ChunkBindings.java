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
import java.io.InputStream;
import java.nio.ByteBuffer;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.CodingErrorAction;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Locale;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;

import org.apache.tika.config.JsonConfig;
import org.apache.tika.config.ParseContextConfig;
import org.apache.tika.exception.TikaConfigException;
import org.apache.tika.extractor.DocumentSelector;
import org.apache.tika.extractor.SkipEmbeddedDocumentSelector;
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
import org.apache.tika.parser.pages.PagesConfig;
import org.apache.tika.parser.pages.TextPolicy;

/**
 * The one-binding dispatcher a {@link ChunkWindow} runs on: the {@code embed} task with an
 * {@code "inference"} binding's defaults and no engine. The binding is named for what it
 * yields: {@code text}, {@code pages}, {@code images}, {@code audio} or {@code video}.
 *
 * @since Apache Tika 4.4
 */
public final class ChunkBindings {

    private static final String PDF_PARSER = "pdf-parser";
    /** The most text a TEXT window takes: what a text binding takes by default. */
    public static final long MAX_TEXT_BYTES = InferenceLoader.DEFAULT_MAX_BYTES;

    private static final String PLAIN_TEXT_CHUNKER = "plain-text-chunker";

    private ChunkBindings() {
    }

    public static InferenceDispatcher dispatcher(ChunkWindow window) throws TikaConfigException {
        ObjectMapper mapper = TikaObjectMapperFactory.getMapper();
        ClassLoader loader = ChunkBindings.class.getClassLoader();
        InputKind input = window.getInput();
        Modality modality = window.getModality();
        if (input != InputKind.TEXT && input != InputKind.PAGES && input != InputKind.MEDIA) {
            throw new TikaConfigException("chunk-window takes TEXT, PAGES or MEDIA, not " + input);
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
        if (input == InputKind.TEXT) {
            ObjectNode config = mapper.createObjectNode();
            if (window.getMaxChunkWords() >= 0) {
                config.put("maxChunkWords", window.getMaxChunkWords());
            }
            if (window.getOverlapWords() >= 0) {
                config.put("overlapWords", window.getOverlapWords());
            }
            builder.chunker(ComponentInstantiator.instantiateComponent(
                    window.isPlainText() ? PLAIN_TEXT_CHUNKER : InferenceLoader.DEFAULT_CHUNKER, config,
                    mapper, loader, TextChunker.class, true));
        }
        InferenceTask task = ComponentInstantiator.instantiateComponent("embed",
                mapper.createObjectNode(), mapper, loader, InferenceTask.class, true);
        return new InferenceDispatcher(List.of(
                new InferenceDispatcher.Bound(builder.build(), null, List.of(task))));
    }

    /**
     * A TEXT window's text, as it was sent: markdown in UTF-8, read whole and never parsed.
     */
    public static String text(InputStream in) throws IOException, TikaConfigException {
        byte[] bytes = in.readNBytes((int) MAX_TEXT_BYTES + 1);
        if (bytes.length > MAX_TEXT_BYTES) {
            throw new TikaConfigException("text is over " + MAX_TEXT_BYTES + " bytes");
        }
        try {
            String text = StandardCharsets.UTF_8.newDecoder()
                    .onMalformedInput(CodingErrorAction.REPORT)
                    .onUnmappableCharacter(CodingErrorAction.REPORT)
                    .decode(ByteBuffer.wrap(bytes)).toString();
            return text.startsWith("\uFEFF") ? text.substring(1) : text;
        } catch (CharacterCodingException e) {
            throw new TikaConfigException("text must be UTF-8");
        }
    }

    /**
     * Puts the window's own settings where its parse reads them. No {@code "inference"}
     * selection applies: the window's binding is not one of the configured ones.
     * <p>
     * PAGES: a {@link PagesConfig.LastLayer} for the PDF parser, so a configured {@code pages}
     * at any tier does not undo it and its render is held to what the operator's config
     * resolves to. The page's text is not read and nothing is emitted: only the renders are
     * wanted. MEDIA: the configured {@code media} with the window's segment length and overlap.
     */
    public static void apply(ChunkWindow window, ParseContext context)
            throws TikaConfigException, IOException {
        context.setJsonConfig(InferenceLoader.KEY, (JsonConfig) null);
        context.set(InferenceSelection.class, new InferenceSelection());
        // pages and segments come from the document itself; nothing in it is opened
        context.set(DocumentSelector.class, new SkipEmbeddedDocumentSelector());
        if (window.getInput() == InputKind.PAGES) {
            PagesConfig pages = new PagesConfig();
            pages.setInference(List.of(InputKind.PAGES));
            pages.setText(TextPolicy.NONE);
            pages.emit().setEnabled(false);
            if (window.getRender() != null) {
                pages.setRender(window.getRender());
            }
            // over the operator's own pdf-parser block, which stays as trusted as it was
            context.set(PagesConfig.LastLayer.class, new PagesConfig.LastLayer(PDF_PARSER, pages));
        }
        // checked on every window, so a pair that cannot be cut is refused on the first
        if (window.getSegmentSeconds() >= 0 || window.getSegmentOverlap() >= 0) {
            MediaConfig configured = ParseContextConfig.getConfig(context, "media",
                    MediaConfig.class, new MediaConfig());
            MediaConfig media = new MediaConfig();
            media.setMaxSegments(configured.getMaxSegments());
            media.getSegment().setSeconds(window.getSegmentSeconds() >= 0
                    ? window.getSegmentSeconds() : configured.getSegment().getSeconds());
            media.getSegment().setOverlap(window.getSegmentOverlap() >= 0
                    ? window.getSegmentOverlap() : configured.getSegment().getOverlap());
            media.initialize();
            if (window.getInput() != InputKind.MEDIA) {
                return;
            }
            context.setJsonConfig("media", (JsonConfig) null);
            context.set(MediaConfig.class, media);
        }
    }
}
