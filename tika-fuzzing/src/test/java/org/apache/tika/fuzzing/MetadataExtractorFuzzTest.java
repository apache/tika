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
package org.apache.tika.fuzzing;

import java.io.ByteArrayInputStream;
import java.io.IOException;

import com.code_intelligence.jazzer.junit.FuzzTest;
import com.drew.imaging.ImageMetadataReader;
import com.drew.imaging.ImageProcessingException;

/**
 * metadata-extractor on its own, without Tika's mapping, as OSS-Fuzz runs it. Runtime
 * exceptions count only with {@code tika.fuzz.strict}, as for the Tika targets.
 */
class MetadataExtractorFuzzTest {

    @FuzzTest
    void imageMetadataReader(byte[] data) throws Exception {
        FuzzHarness.runWarm(MetadataExtractorFuzzTest.class, () -> {
            try {
                ImageMetadataReader.readMetadata(new ByteArrayInputStream(data), data.length);
            } catch (ImageProcessingException | IOException e) {
                // expected on malformed input
            } catch (RuntimeException e) {
                if (FuzzHarness.STRICT) {
                    throw e;
                }
            }
        }, FuzzHarness.TIMEOUT_SECONDS, FuzzHarness.MAX_ALLOC_BYTES);
    }
}
