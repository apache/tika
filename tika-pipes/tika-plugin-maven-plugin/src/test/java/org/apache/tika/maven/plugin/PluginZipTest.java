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
package org.apache.tika.maven.plugin;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;
import java.util.zip.ZipOutputStream;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

public class PluginZipTest {

    private static final String SHA = "a".repeat(64);
    private static final LocalDateTime BUILD_TIME = LocalDateTime.of(2026, 10, 25, 19, 27, 36);

    @TempDir
    Path tmp;

    @Test
    public void libListRoundTrips() throws IOException {
        List<PluginLib.Entry> entries = List.of(
                new PluginLib.Entry("io.netty", "netty-tcnative", "jar", "linux-x86_64",
                        "2.0.85.Final", SHA),
                new PluginLib.Entry("com.google.guava", "guava", "jar", "", "33.8.0-jre", SHA));
        String text = PluginLib.format(entries);
        List<PluginLib.Entry> parsed = PluginLib.parse(
                new ByteArrayInputStream(text.getBytes(StandardCharsets.UTF_8)));
        assertEquals(List.of(entries.get(1), entries.get(0)), parsed);
        assertEquals("netty-tcnative-2.0.85.Final-linux-x86_64.jar", parsed.get(1).fileName());
        assertEquals(text, PluginLib.format(parsed));
    }

    // released jars carry this text: a change here breaks every assembler already published
    @Test
    public void libListFormatIsPinned() throws IOException {
        String text = "# tika-plugin-lib 1\n"
                + "# groupId:artifactId:extension[:classifier]:version sha256\n"
                + "g:dep:jar:2.0 " + SHA + "\n"
                + "g:dep:jar:tests:2.0 " + SHA + "\n";
        List<PluginLib.Entry> entries = List.of(
                new PluginLib.Entry("g", "dep", "jar", "tests", "2.0", SHA),
                new PluginLib.Entry("g", "dep", "jar", "", "2.0", SHA));
        assertEquals(text, PluginLib.format(entries));
        assertEquals(List.of(entries.get(1), entries.get(0)), PluginLib.parse(
                new ByteArrayInputStream(text.getBytes(StandardCharsets.UTF_8))));
    }

    @Test
    public void newerLibListFormatIsRejectedByName() {
        byte[] bytes = ("# tika-plugin-lib 2\ng:dep:jar:2.0 " + SHA + " extra\n")
                .getBytes(StandardCharsets.UTF_8);
        IOException e = assertThrows(IOException.class,
                () -> PluginLib.parse(new ByteArrayInputStream(bytes)));
        assertTrue(e.getMessage().contains("newer"), e.getMessage());
    }

    @ParameterizedTest
    @ValueSource(strings = {
            "# tika-plugin-lib one",
            "g:../../evil:jar:1.0 SHA",
            "g:a:jar:1.0/../x SHA",
            "g:a\\b:jar:1.0 SHA",
            "g:a:jar:1.0",
            "g:a:1.0 SHA",
            "g:a:jar:c:1.0:extra SHA",
            "g:a:jar:1.0 abc123"})
    public void badLibLinesAreRejected(String line) {
        byte[] bytes = line.replace("SHA", SHA).getBytes(StandardCharsets.UTF_8);
        assertThrows(IOException.class, () -> PluginLib.parse(new ByteArrayInputStream(bytes)));
    }

    @Test
    public void jarThatDoesNotMatchItsChecksumIsRejected() throws IOException {
        Path jar = Files.write(tmp.resolve("dep.jar"), new byte[]{1, 2, 3});
        String actual = PluginZip.sha256(jar);
        PluginZip.verify(new PluginLib.Entry("g", "dep", "jar", "", "2.0", actual), jar);

        IOException e = assertThrows(IOException.class, () -> PluginZip.verify(
                new PluginLib.Entry("g", "dep", "jar", "", "2.0", SHA), jar));
        assertTrue(e.getMessage().contains("g:dep:jar:2.0") && e.getMessage().contains(actual)
                && e.getMessage().contains(SHA), e.getMessage());

        PluginZip.verify(new PluginLib.Entry("g", "dep", "jar", "", "2.0-SNAPSHOT", SHA), jar);
    }

    @Test
    public void libsAreCheckedAgainstTheList() throws IOException {
        Path dep = Files.write(tmp.resolve("dep.jar"), new byte[]{1, 2, 3});
        String sha = PluginZip.sha256(dep);

        Path good = pluginJar("good.jar", "g:dep:jar:2.0 " + sha + "\n");
        assertEquals(Map.of("dep-2.0.jar", dep), PluginZip.libs(good, "1.0", all(dep)));

        Path tampered = pluginJar("tampered.jar", "g:dep:jar:2.0 " + SHA + "\n");
        assertThrows(IOException.class, () -> PluginZip.libs(tampered, "1.0", all(dep)));

        // same file name from two groups
        Path twice = pluginJar("twice.jar",
                "g:dep:jar:2.0 " + sha + "\nh:dep:jar:2.0 " + sha + "\n");
        IOException e = assertThrows(IOException.class,
                () -> PluginZip.libs(twice, "1.0", all(dep)));
        assertTrue(e.getMessage().contains("dep-2.0.jar"), e.getMessage());

        // a snapshot is not checked, so a release may not list one
        Path snapshot = pluginJar("snapshot.jar", "g:dep:jar:2.0-SNAPSHOT " + SHA + "\n");
        assertThrows(IOException.class, () -> PluginZip.libs(snapshot, "1.0", all(dep)));
        assertEquals(Map.of("dep-2.0-SNAPSHOT.jar", dep),
                PluginZip.libs(snapshot, "1.0-SNAPSHOT", all(dep)));
    }

    @ParameterizedTest
    @ValueSource(strings = {"", " ", "g:", ":a", "g::1.0", "g:a:1.0:x", "../a", "a/b", "g:a:1 0"})
    public void badPluginSpecsAreRejected(String spec) {
        assertThrows(IllegalArgumentException.class, () -> AssembleMojo.parseSpec(spec, "9"));
    }

    @Test
    public void pluginSpecDefaultsGroupAndVersion() {
        assertArrayEquals(new String[]{"org.apache.tika", "tika-pipes-s3", "9"},
                AssembleMojo.parseSpec(" tika-pipes-s3 ", "9"));
        assertArrayEquals(new String[]{"g", "a", "9"}, AssembleMojo.parseSpec("g:a", "9"));
        assertArrayEquals(new String[]{"g", "a", "1.0"}, AssembleMojo.parseSpec("g:a:1.0", "9"));
    }

    @Test
    public void failedWriteLeavesNoZip() throws IOException {
        Path jar = pluginJar("p.jar", true);
        Path zip = tmp.resolve("x.zip");
        assertThrows(IOException.class, () -> PluginZip.write(jar, "p-1.0.jar",
                Map.of("dep-2.0.jar", tmp.resolve("missing.jar")), zip));
        assertTrue(Files.notExists(zip));
        assertTrue(Files.notExists(tmp.resolve("x.zip.tmp")));
    }

    @Test
    public void zipHoldsDescriptorNoticesAndLib() throws IOException {
        Path jar = pluginJar("p.jar", true);
        Path dep = Files.write(tmp.resolve("dep"), new byte[]{1, 2, 3});
        Path zip = tmp.resolve("out/p-1.0.zip");
        PluginZip.write(jar, "p-1.0.jar", Map.of("dep-2.0.jar", dep), zip);

        List<String> names = new ArrayList<>();
        try (ZipFile zf = new ZipFile(zip.toFile())) {
            zf.stream().forEach(e -> {
                names.add(e.getName());
                assertEquals(ZipEntry.STORED, e.getMethod());
                assertEquals(BUILD_TIME, e.getTimeLocal());
            });
            assertArrayEquals(new byte[]{1, 2, 3},
                    zf.getInputStream(zf.getEntry("lib/dep-2.0.jar")).readAllBytes());
            assertArrayEquals(Files.readAllBytes(jar),
                    zf.getInputStream(zf.getEntry("lib/p-1.0.jar")).readAllBytes());
            assertEquals("plugin.id=p\n", new String(
                    zf.getInputStream(zf.getEntry("plugin.properties")).readAllBytes(),
                    StandardCharsets.UTF_8));
        }
        assertEquals(List.of("LICENSE", "NOTICE", "plugin.properties", "lib/dep-2.0.jar",
                "lib/p-1.0.jar"), names);
    }

    @Test
    public void sameInputsGiveSameBytes() throws IOException {
        Path jar = pluginJar("p.jar", true);
        Path a = Files.write(tmp.resolve("a"), new byte[]{1});
        Path b = Files.write(tmp.resolve("b"), new byte[]{2});
        Map<String, Path> forward = new LinkedHashMap<>();
        forward.put("a.jar", a);
        forward.put("b.jar", b);
        Map<String, Path> reverse = new LinkedHashMap<>();
        reverse.put("b.jar", b);
        reverse.put("a.jar", a);
        Path zip1 = tmp.resolve("1.zip");
        Path zip2 = tmp.resolve("2.zip");
        PluginZip.write(jar, "p-1.0.jar", forward, zip1);
        PluginZip.write(jar, "p-1.0.jar", reverse, zip2);
        assertArrayEquals(Files.readAllBytes(zip1), Files.readAllBytes(zip2));
    }

    @Test
    public void jarWithoutDescriptorOrLibListIsRejected() throws IOException {
        Path jar = pluginJar("bare.jar", false);
        IOException e = assertThrows(IOException.class, () -> PluginZip.readLib(jar));
        assertTrue(e.getMessage().contains(PluginLib.PATH), e.getMessage());
        assertThrows(IOException.class,
                () -> PluginZip.write(jar, "p-1.0.jar", Map.of(), tmp.resolve("x.zip")));
    }

    @Test
    public void libListNamingThePluginJarIsRejected() throws IOException {
        Path jar = pluginJar("p.jar", true);
        assertThrows(IOException.class, () -> PluginZip.write(jar, "p-1.0.jar",
                Map.of("p-1.0.jar", jar), tmp.resolve("x.zip")));
    }

    private static PluginZip.Resolver<IOException> all(Path file) {
        return entries -> entries.stream().map(e -> file).toList();
    }

    private Path pluginJar(String name, boolean plugin) throws IOException {
        return pluginJar(name, plugin ? "g:dep:jar:2.0 " + SHA + "\n" : null);
    }

    private Path pluginJar(String name, String libList) throws IOException {
        Path jar = tmp.resolve(name);
        Map<String, String> entries = new LinkedHashMap<>();
        entries.put("META-INF/LICENSE", "license");
        entries.put("META-INF/NOTICE", "notice");
        if (libList != null) {
            entries.put("plugin.properties", "plugin.id=p\n");
            entries.put(PluginLib.PATH, libList);
        }
        try (OutputStream os = Files.newOutputStream(jar);
                ZipOutputStream zos = new ZipOutputStream(os)) {
            for (Map.Entry<String, String> e : entries.entrySet()) {
                ZipEntry entry = new ZipEntry(e.getKey());
                entry.setTimeLocal(BUILD_TIME);
                zos.putNextEntry(entry);
                zos.write(e.getValue().getBytes(StandardCharsets.UTF_8));
                zos.closeEntry();
            }
        }
        return jar;
    }
}
