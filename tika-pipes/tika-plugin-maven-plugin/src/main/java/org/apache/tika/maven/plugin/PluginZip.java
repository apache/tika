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

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.security.DigestInputStream;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.LocalDateTime;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.jar.JarFile;
import java.util.zip.CRC32;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

/**
 * Writes a plugin zip: {@code plugin.properties}, {@code LICENSE} and {@code NOTICE} from the
 * plugin jar, and {@code lib/} holding the plugin jar and the jars its {@link PluginLib} names.
 * The same inputs give the same bytes: entries are sorted, stored, and stamped with the time
 * of the jar's {@code plugin.properties}.
 */
final class PluginZip {

    static final String DESCRIPTOR = "plugin.properties";

    private static final Map<String, String> COPIED = Map.of(
            DESCRIPTOR, DESCRIPTOR,
            "META-INF/LICENSE", "LICENSE",
            "META-INF/NOTICE", "NOTICE");

    private PluginZip() {
    }

    /** Finds the files for lib entries, in their order. */
    interface Resolver<E extends Exception> {
        List<Path> resolve(List<PluginLib.Entry> entries) throws E;
    }

    /**
     * @return {@code lib/} file name to file for every jar the plugin jar's lib list names,
     * each checked against its checksum
     * @throws IOException if a jar does not match, two entries share a file name, or a
     * released plugin lists a snapshot, whose checksum cannot be checked
     */
    static <E extends Exception> Map<String, Path> libs(Path pluginJar, String pluginVersion,
                                                        Resolver<E> resolver)
            throws IOException, E {
        List<PluginLib.Entry> entries = readLib(pluginJar);
        for (PluginLib.Entry entry : entries) {
            if (entry.isSnapshot() && !pluginVersion.endsWith("-SNAPSHOT")) {
                throw new IOException(pluginJar.getFileName() + " is a release but its lib "
                        + "list names the snapshot " + entry.coordinates());
            }
        }
        // one request for the whole list, so a cold repository is fetched in parallel
        List<Path> files = resolver.resolve(entries);
        Map<String, Path> libs = new TreeMap<>();
        for (int i = 0; i < entries.size(); i++) {
            PluginLib.Entry entry = entries.get(i);
            Path file = files.get(i);
            verify(entry, file);
            if (libs.put(entry.fileName(), file) != null) {
                throw new IOException("two lib entries named " + entry.fileName() + " in "
                        + pluginJar.getFileName());
            }
        }
        return libs;
    }

    static List<PluginLib.Entry> readLib(Path pluginJar) throws IOException {
        try (JarFile jar = new JarFile(pluginJar.toFile())) {
            ZipEntry entry = jar.getEntry(PluginLib.PATH);
            if (entry == null) {
                throw new IOException(pluginJar.getFileName() + " has no " + PluginLib.PATH
                        + "; it was not built as a Tika plugin with a lib list (Tika 4.3.0+)");
            }
            try (InputStream is = jar.getInputStream(entry)) {
                return PluginLib.parse(is);
            }
        }
    }

    /**
     * @param pluginJarName name for the plugin jar under {@code lib/}
     * @param libs          {@code lib/} file name to file, the plugin jar excluded
     */
    static void write(Path pluginJar, String pluginJarName, Map<String, Path> libs,
                             Path zip) throws IOException {
        Map<String, Path> files = new TreeMap<>();
        for (Map.Entry<String, Path> e : libs.entrySet()) {
            files.put("lib/" + e.getKey(), e.getValue());
        }
        if (files.put("lib/" + pluginJarName, pluginJar) != null) {
            throw new IOException("lib list names the plugin's own jar: " + pluginJarName);
        }
        Map<String, byte[]> copied = new TreeMap<>();
        LocalDateTime time;
        try (JarFile jar = new JarFile(pluginJar.toFile())) {
            ZipEntry descriptor = jar.getEntry(DESCRIPTOR);
            if (descriptor == null) {
                throw new IOException(pluginJar.getFileName() + " has no " + DESCRIPTOR);
            }
            time = descriptor.getTimeLocal();
            for (Map.Entry<String, String> e : COPIED.entrySet()) {
                ZipEntry entry = jar.getEntry(e.getKey());
                if (entry != null) {
                    try (InputStream is = jar.getInputStream(entry)) {
                        copied.put(e.getValue(), is.readAllBytes());
                    }
                }
            }
        }
        Files.createDirectories(zip.toAbsolutePath().getParent());
        // not createTempFile: that makes the zip owner-only
        Path tmp = zip.resolveSibling(zip.getFileName() + ".tmp");
        try {
            try (ZipOutputStream zos = new ZipOutputStream(Files.newOutputStream(tmp))) {
                for (Map.Entry<String, byte[]> e : copied.entrySet()) {
                    CRC32 crc = new CRC32();
                    crc.update(e.getValue());
                    zos.putNextEntry(stored(e.getKey(), e.getValue().length, crc, time));
                    zos.write(e.getValue());
                    zos.closeEntry();
                }
                for (Map.Entry<String, Path> e : files.entrySet()) {
                    CRC32 crc = new CRC32();
                    try (InputStream is = Files.newInputStream(e.getValue())) {
                        byte[] buf = new byte[8192];
                        int n;
                        while ((n = is.read(buf)) != -1) {
                            crc.update(buf, 0, n);
                        }
                    }
                    zos.putNextEntry(stored(e.getKey(), Files.size(e.getValue()), crc, time));
                    Files.copy(e.getValue(), zos);
                    zos.closeEntry();
                }
            }
            Files.move(tmp, zip, StandardCopyOption.REPLACE_EXISTING);
        } finally {
            Files.deleteIfExists(tmp);
        }
    }

    /**
     * @throws IOException if {@code file} is not the jar the lib list recorded. A snapshot is
     * not checked: it is rebuilt between the plugin's build and this one.
     */
    static void verify(PluginLib.Entry entry, Path file) throws IOException {
        if (entry.isSnapshot()) {
            return;
        }
        String actual = sha256(file);
        if (!entry.sha256().equals(actual)) {
            throw new IOException(entry.coordinates() + " at " + file + " has sha256 " + actual
                    + ", but the plugin's lib list expects " + entry.sha256()
                    + ". Delete that file and build again; if it still differs, the "
                    + "repository is serving a different jar than the plugin was built with");
        }
    }

    static String sha256(Path file) throws IOException {
        MessageDigest digest;
        try {
            digest = MessageDigest.getInstance("SHA-256");
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
        try (InputStream is = new DigestInputStream(Files.newInputStream(file), digest)) {
            is.transferTo(OutputStream.nullOutputStream());
        }
        return HexFormat.of().formatHex(digest.digest());
    }

    private static ZipEntry stored(String name, long size, CRC32 crc, LocalDateTime time) {
        ZipEntry entry = new ZipEntry(name);
        entry.setMethod(ZipEntry.STORED);
        entry.setSize(size);
        entry.setCompressedSize(size);
        entry.setCrc(crc.getValue());
        entry.setTimeLocal(time);
        return entry;
    }
}
