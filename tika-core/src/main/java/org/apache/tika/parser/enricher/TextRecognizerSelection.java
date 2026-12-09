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

import java.io.Serializable;
import java.util.ArrayList;
import java.util.List;

import org.apache.tika.annotation.TikaComponent;

/**
 * The per-request choice for the {@code "text-recognizers"} list:
 * {@code {"parse-context": {"text-recognizers": {"enabled": false}}}} runs no recognizer or
 * annotator from the list for this parse, in every container. {@code engines} names the
 * entries that run, by the engine each names; every enabled entry when absent; a named entry
 * runs even if it is configured with {@code enabled: false}. Names only, so it is wire-safe; a
 * name no entry carries fails the request.
 *
 * @since Apache Tika 4.1
 */
@TikaComponent(name = "text-recognizers", spi = false)
public class TextRecognizerSelection implements Serializable {

    private static final long serialVersionUID = 1L;

    private boolean enabled = true;
    private List<String> engines = new ArrayList<>();

    public boolean isEnabled() {
        return enabled;
    }

    public void setEnabled(boolean enabled) {
        this.enabled = enabled;
    }

    public List<String> getEngines() {
        return engines;
    }

    public void setEngines(List<String> engines) {
        this.engines = engines == null ? new ArrayList<>() : new ArrayList<>(engines);
    }
}
