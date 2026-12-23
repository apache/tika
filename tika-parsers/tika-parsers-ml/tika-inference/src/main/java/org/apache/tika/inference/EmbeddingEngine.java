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
package org.apache.tika.inference;

import java.io.IOException;
import java.util.List;

import org.apache.tika.exception.TikaException;
import org.apache.tika.parser.ParseContext;
import org.apache.tika.parser.inference.Engine;

/**
 * An engine that turns images, texts or media into vectors, many per request.
 * <p>
 * How a request fails decides what {@link EmbedTask} does next:
 * <ul>
 *   <li>a {@link TikaException} is the engine refusing this request: its items are resent
 *       one at a time, so one bad item costs only itself;</li>
 *   <li>a busy {@link org.apache.tika.http.HttpStatusException} (429 or 503, which
 *       {@code TikaHttpClient} throws once its retries are spent), an {@link IOException} or
 *       a {@link org.apache.tika.exception.TikaTimeoutException} stops the binding for the
 *       document: nothing is resent, and the vectors already received are kept.</li>
 * </ul>
 * An engine that does not use {@code TikaHttpClient} reports a service that is not taking
 * requests with an {@link IOException}.
 */
public interface EmbeddingEngine extends Engine {

    /** One request; the vectors come back in the order of the images. */
    List<float[]> embedImages(List<byte[]> images, List<String> mimeTypes, ParseContext context)
            throws IOException, TikaException;

    /** One request; the vectors come back in the order of the texts. */
    List<float[]> embedTexts(List<String> texts, ParseContext context)
            throws IOException, TikaException;

    int getMaxBatchSize();

    /** Requests one document may have in flight at once; above 1 the engine is called from several threads. */
    default int getMaxConcurrentRequests() {
        return 1;
    }

    /** Whether {@link #embedMedia} is implemented; a MEDIA binding on an engine without it fails at load. */
    default boolean supportsMedia() {
        return false;
    }

    /** One request; the vectors come back in the order of the inputs. */
    default List<float[]> embedMedia(List<MediaInput> inputs, ParseContext context)
            throws IOException, TikaException {
        throw new TikaException("this engine does not embed audio or video");
    }
}
