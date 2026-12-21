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

import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;

import org.apache.tika.exception.TikaConfigException;
import org.apache.tika.mime.MediaType;
import org.apache.tika.parser.inference.ChunkWindow;
import org.apache.tika.parser.inference.InferenceBinding;
import org.apache.tika.parser.inference.InferenceDispatcher;
import org.apache.tika.parser.inference.InferenceTask;
import org.apache.tika.parser.inference.InputKind;
import org.apache.tika.parser.inference.Modality;
import org.apache.tika.parser.inference.TextChunker;

/**
 * The one-binding dispatcher a {@link ChunkWindow} runs on: the {@code embed} task with an
 * {@code "inference"} binding's defaults and no engine. The binding is named for what it
 * yields: {@code text}, {@code pages}, {@code images}, {@code audio} or {@code video}.
 *
 * @since Apache Tika 4.4
 */
public final class ChunkBindings {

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
}
