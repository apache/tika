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
package org.apache.tika.ml.chardetect;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.lang.module.ModuleFinder;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.List;
import java.util.concurrent.TimeUnit;
import java.util.stream.Collectors;

import org.junit.jupiter.api.Test;

/** Without jdk.charsets the model cannot load, and the error says which module to add (TIKA-5109). */
public class NoExtendedCharsetsTest {

    @Test
    public void loadFailureNamesTheModule() throws Exception {
        String modules = ModuleFinder.ofSystem().findAll().stream()
                .map(m -> m.descriptor().name())
                .filter(n -> !n.equals("jdk.charsets"))
                .collect(Collectors.joining(","));
        List<String> cmd = List.of(
                Path.of(System.getProperty("java.home"), "bin", "java").toString(),
                "--limit-modules", modules,
                "-cp",
                System.getProperty("surefire.test.class.path",
                        System.getProperty("java.class.path")),
                NoExtendedCharsetsProbe.class.getName());
        Process p = new ProcessBuilder(cmd).redirectErrorStream(true).start();
        String out = new String(p.getInputStream().readAllBytes(), StandardCharsets.UTF_8);
        assertTrue(p.waitFor(1, TimeUnit.MINUTES), "probe timed out");
        assertEquals(0, p.exitValue(), out);
        assertTrue(out.contains("failed\t") && out.contains("jdk.charsets"), out);
    }
}
