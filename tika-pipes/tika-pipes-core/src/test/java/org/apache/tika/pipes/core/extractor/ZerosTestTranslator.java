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
package org.apache.tika.pipes.core.extractor;

import java.io.IOException;
import java.io.OutputStream;

import org.apache.tika.extractor.EmbeddedStreamTranslator;
import org.apache.tika.io.TikaInputStream;
import org.apache.tika.metadata.Metadata;
import org.apache.tika.metadata.Property;

/**
 * Service-registered for tests only. Translates when the metadata carries {@link #LENGTH},
 * to that many zero bytes.
 */
public class ZerosTestTranslator implements EmbeddedStreamTranslator {

    public static final Property LENGTH = Property.internalText("test:translated-length");

    static long written;

    @Override
    public boolean shouldTranslate(TikaInputStream inputStream, Metadata metadata) {
        return metadata.get(LENGTH) != null;
    }

    @Override
    public void translate(TikaInputStream inputStream, Metadata metadata, OutputStream os)
            throws IOException {
        inputStream.readAllBytes();
        long length = Long.parseLong(metadata.get(LENGTH));
        byte[] chunk = new byte[1024];
        for (written = 0; written < length; written += chunk.length) {
            os.write(chunk, 0, (int) Math.min(chunk.length, length - written));
        }
    }
}
