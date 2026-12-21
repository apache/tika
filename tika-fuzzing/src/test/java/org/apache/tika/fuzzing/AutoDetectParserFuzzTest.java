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
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;

import com.code_intelligence.jazzer.junit.FuzzTest;

import org.apache.tika.config.loader.TikaLoader;
import org.apache.tika.exception.TikaException;
import org.apache.tika.io.TikaInputStream;
import org.apache.tika.parser.AutoDetectParser;
import org.apache.tika.parser.Parser;

/**
 * AutoDetectParser over the three ways a caller hands Tika bytes; see {@link FuzzHarness}.
 * {@code -Dtika.fuzz.config} names a Tika JSON config to build the parser from.
 */
class AutoDetectParserFuzzTest {

    private static final Parser PARSER = autoDetectParser();

    /** @return the AutoDetectParser from {@code -Dtika.fuzz.config}, or the default one */
    private static Parser autoDetectParser() {
        String config = System.getProperty("tika.fuzz.config");
        if (config == null || config.isBlank()) {
            return new AutoDetectParser();
        }
        try {
            return TikaLoader.load(Paths.get(config)).loadAutoDetectParser();
        } catch (TikaException | IOException e) {
            throw new IllegalStateException("cannot load tika.fuzz.config " + config, e);
        }
    }

    @FuzzTest
    void bytes(byte[] data) throws Exception {
        try (TikaInputStream tis = TikaInputStream.get(data)) {
            parse(tis);
        }
    }

    @FuzzTest
    void stream(byte[] data) throws Exception {
        try (TikaInputStream tis = TikaInputStream.get(new ByteArrayInputStream(data))) {
            parse(tis);
        }
    }

    @FuzzTest
    void path(byte[] data) throws Exception {
        Path tmp = Files.createTempFile("tika-fuzz-", ".bin");
        try {
            Files.write(tmp, data);
            try (TikaInputStream tis = TikaInputStream.get(tmp)) {
                parse(tis);
            }
        } finally {
            Files.deleteIfExists(tmp);
        }
    }

    static void parse(TikaInputStream tis) throws Exception {
        FuzzHarness.parse(PARSER, tis);
    }
}
