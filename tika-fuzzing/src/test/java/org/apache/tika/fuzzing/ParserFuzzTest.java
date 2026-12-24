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

import com.code_intelligence.jazzer.junit.FuzzTest;

import org.apache.tika.io.TikaInputStream;
import org.apache.tika.parser.Parser;
import org.apache.tika.parser.image.Cr3Parser;
import org.apache.tika.parser.image.HeifParser;
import org.apache.tika.parser.image.JpegParser;
import org.apache.tika.parser.image.TiffParser;
import org.apache.tika.parser.image.WebPParser;
import org.apache.tika.parser.mp4.MP4Parser;

/**
 * One parser per target, skipping detection, so the fuzzer spends its executions inside the
 * format. Embedded documents are parsed too; see {@link FuzzHarness}.
 */
class ParserFuzzTest {

    @FuzzTest
    void cr3(byte[] data) throws Exception {
        parse(new Cr3Parser(), data);
    }

    @FuzzTest
    void heif(byte[] data) throws Exception {
        parse(new HeifParser(), data);
    }

    @FuzzTest
    void mp4(byte[] data) throws Exception {
        parse(new MP4Parser(), data);
    }

    @FuzzTest
    void jpeg(byte[] data) throws Exception {
        parse(new JpegParser(), data);
    }

    @FuzzTest
    void tiff(byte[] data) throws Exception {
        parse(new TiffParser(), data);
    }

    @FuzzTest
    void webp(byte[] data) throws Exception {
        parse(new WebPParser(), data);
    }

    private static void parse(Parser parser, byte[] data) throws Exception {
        try (TikaInputStream tis = TikaInputStream.get(data)) {
            FuzzHarness.parse(parser, tis);
        }
    }
}
