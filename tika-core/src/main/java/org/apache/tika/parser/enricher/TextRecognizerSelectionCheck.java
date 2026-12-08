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
package org.apache.tika.parser.enricher;

import java.util.Set;

import org.apache.tika.exception.TikaException;
import org.apache.tika.metadata.Metadata;
import org.apache.tika.parser.ParseContext;
import org.apache.tika.parser.hook.ParseHook;

/**
 * Checks a request's {@link TextRecognizerSelection} at the top of the parse, so an engine
 * name no {@code "text-recognizers"} entry carries fails the request rather than running no
 * recognizer, or the wrong one, without a word.
 *
 * @since Apache Tika 4.4
 */
public class TextRecognizerSelectionCheck implements ParseHook {

    private final Set<String> known;

    /** @param enrichers the configured list; null when the config has none */
    public TextRecognizerSelectionCheck(CompositeContentEnricher enrichers) {
        this.known = enrichers == null ? Set.of() : enrichers.getEngineNames();
    }

    @Override
    public void start(Metadata root, ParseContext context) throws TikaException {
        Set<String> selected = ContentEnrichers.selectedEngines(context);
        if (selected == null || ContentEnrichers.isDisabled(context)) {
            return;
        }
        for (String name : selected) {
            if (!known.contains(name)) {
                throw new TikaException("\"text-recognizers\" in parse-context names engine \""
                        + name + "\", which no \"text-recognizers\" entry in the config names "
                        + "as {\"engine\": \"" + name + "\"}; named: " + known);
            }
        }
    }
}
