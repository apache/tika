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
package org.apache.tika.utils;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.BufferedReader;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.TimeUnit;

import org.junit.jupiter.api.Test;

/**
 * The JVM flags the docs recommend for Java 24+ (TIKA-5092) must let ordinary large documents
 * through and still stop entity expansion attacks. Each flag set runs in its own JVM, as a user
 * would start it, on whatever Java runs the build.
 */
public class JdkXmlLimitFlagsTest {

    // keep in step with docs/modules/ROOT/pages/configuration/xml-parser-limits.adoc
    // the Java 17-23 values of every limit Java 24 changed
    static final List<String> RECOMMENDED_FLAGS = List.of(
            "-Djdk.xml.entityExpansionLimit=64000",
            "-Djdk.xml.elementAttributeLimit=10000",
            "-Djdk.xml.maxGeneralEntitySizeLimit=0",
            "-Djdk.xml.totalEntitySizeLimit=50000000",
            "-Djdk.xml.maxElementDepth=0",
            "-Djdk.xml.entityReplacementLimit=3000000",
            "-Djdk.xml.maxParameterEntitySizeLimit=1000000");

    static final Map<String, String> CASES = new LinkedHashMap<>();

    static {
        // a large spreadsheet: many escaped characters, no DTD
        CASES.put("builtins", "<r a=\"" + "x&quot;".repeat(150_000) + "\">" +
                "y&lt;".repeat(150_000) + "</r>");
        CASES.put("deepNesting", "<r>".repeat(150) + "z" + "</r>".repeat(150));
        StringBuilder attrs = new StringBuilder("<r");
        for (int i = 0; i < 300; i++) {
            attrs.append(" a").append(i).append("=\"v\"");
        }
        CASES.put("manyAttributes", attrs + "/>");
        CASES.put("smallEntityOften", "<!DOCTYPE r [<!ENTITY n \"&#160;\">]><r>" +
                "w&n;".repeat(3_000) + "</r>");
        StringBuilder laughs = new StringBuilder("<!DOCTYPE r [<!ENTITY l0 \"lol\">");
        for (int i = 1; i <= 9; i++) {
            laughs.append("<!ENTITY l").append(i).append(" \"")
                    .append(("&l" + (i - 1) + ";").repeat(10)).append("\">");
        }
        laughs.append("]>");
        CASES.put("billionLaughs", laughs + "<r>&l9;</r>");
        // expanded while normalizing an attribute value, not as content
        CASES.put("billionLaughsInAttribute", laughs + "<r a=\"&l9;\"/>");
        // one large entity, referenced often: no nesting, so no exponent
        CASES.put("repeatedLargeEntity", "<!DOCTYPE r [<!ENTITY e \"" + "x".repeat(200_000) +
                "\">]><r>" + "&e;".repeat(5_000) + "</r>");
    }

    // each hits a Java 24+ default limit
    static final String[] ORDINARY = {"builtins", "deepNesting", "manyAttributes", "smallEntityOften"};

    static final String[] ATTACKS = {"billionLaughs", "billionLaughsInAttribute", "repeatedLargeEntity"};

    // what a document can produce before the parser stops it
    private static final long ATTACK_OUTPUT_CAP = 60_000_000L;

    @Test
    public void testRecommendedFlags() throws Exception {
        Map<String, String[]> results = probe(RECOMMENDED_FLAGS);
        for (String api : new String[]{"SAX", "DOM"}) {
            for (String doc : ORDINARY) {
                assertEquals("OK", results.get(doc + "\t" + api)[0], doc + " " + api);
            }
            for (String attack : ATTACKS) {
                assertAttackStopped(results, attack, api);
            }
        }
    }

    @Test
    public void testJavaDefaults() throws Exception {
        Map<String, String[]> results = probe(List.of());
        boolean java24OrLater = Runtime.version().feature() >= 24;
        for (String api : new String[]{"SAX", "DOM"}) {
            for (String doc : ORDINARY) {
                // DOM leaves entity references unexpanded, so expansions are not counted
                boolean limited = java24OrLater &&
                        !(api.equals("DOM") && doc.equals("smallEntityOften"));
                assertEquals(limited ? "LIMIT" : "OK", results.get(doc + "\t" + api)[0],
                        doc + " " + api);
            }
            for (String attack : ATTACKS) {
                assertAttackStopped(results, attack, api);
            }
        }
    }

    // SAX expands entities and must hit a limit; DOM keeps references unexpanded (see
    // XMLReaderUtils.getDocumentBuilderFactory), so it may finish, but small
    private static void assertAttackStopped(Map<String, String[]> results, String attack, String api) {
        String[] r = results.get(attack + "\t" + api);
        String what = attack + " " + api + " " + r[0] + " " + r[1];
        if (api.equals("SAX")) {
            assertEquals("LIMIT", r[0], what);
        } else {
            assertTrue(r[0].equals("LIMIT") || r[0].equals("OK"), what);
        }
        assertTrue(Long.parseLong(r[1]) <= ATTACK_OUTPUT_CAP, what);
    }

    private static Map<String, String[]> probe(List<String> flags) throws Exception {
        List<String> cmd = new ArrayList<>();
        cmd.add(Path.of(System.getProperty("java.home"), "bin", "java").toString());
        cmd.addAll(flags);
        cmd.add("-cp");
        cmd.add(System.getProperty("surefire.test.class.path", System.getProperty("java.class.path")));
        cmd.add(JdkXmlLimitFlagsProbe.class.getName());
        Process p = new ProcessBuilder(cmd).redirectErrorStream(true).start();
        Map<String, String[]> results = new HashMap<>();
        StringBuilder all = new StringBuilder();
        try (BufferedReader r = new BufferedReader(
                new InputStreamReader(p.getInputStream(), StandardCharsets.UTF_8))) {
            String line;
            while ((line = r.readLine()) != null) {
                all.append(line).append('\n');
                String[] f = line.split("\t");
                if (f.length == 4) {
                    results.put(f[0] + "\t" + f[1], new String[]{f[2], f[3]});
                }
            }
        }
        assertTrue(p.waitFor(2, TimeUnit.MINUTES), "probe timed out");
        assertEquals(0, p.exitValue(), all.toString());
        assertEquals(CASES.size() * 2, results.size(), all.toString());
        return results;
    }
}
