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
package org.apache.tika.server.core;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;

import com.fasterxml.jackson.databind.JsonNode;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import org.apache.tika.exception.TikaConfigException;
import org.apache.tika.pipes.core.config.DefaultPluginsDir;
import org.apache.tika.server.core.resource.MetadataResource;

public class TikaServerProcessTest {

    /** 0 is maxRequestSizeBytes x 2 x clients, off when that size is unbounded; explicit values pass through. */
    @Test
    public void testMaxInFlightRequestBytesResolution() {
        TikaServerConfig config = new TikaServerConfig();
        config.setMaxRequestSizeBytes(1000);
        assertEquals(6000, TikaServerProcess.maxInFlightRequestBytes(config, 3));
        config.setMaxRequestSizeBytes(Long.MAX_VALUE / 2);
        assertEquals(Long.MAX_VALUE, TikaServerProcess.maxInFlightRequestBytes(config, 3));
        config.setMaxRequestSizeBytes(-1);
        assertTrue(TikaServerProcess.maxInFlightRequestBytes(config, 3) < 0);
        config.setMaxInFlightRequestBytes(5000);
        assertEquals(5000, TikaServerProcess.maxInFlightRequestBytes(config, 3));
        config.setMaxInFlightRequestBytes(-1);
        assertTrue(TikaServerProcess.maxInFlightRequestBytes(config, 3) < 0);
    }

    @Test
    public void extraPluginRootsReachTheForkConfig(@TempDir Path tmp) throws Exception {
        Path extra = Files.createDirectories(tmp.resolve("extra-plugins"));
        String before = System.getProperty(DefaultPluginsDir.EXTRA_ROOTS_PROPERTY);
        System.setProperty(DefaultPluginsDir.EXTRA_ROOTS_PROPERTY, extra.toString());
        try {
            JsonNode roots = TikaServerProcess.createServerConfig(null, tmp, null, List.of())
                    .getRootNode().get("plugin-roots");
            assertEquals(2, roots.size());
            assertEquals(extra.toAbsolutePath().toString(), roots.get(1).asText());
        } finally {
            if (before == null) {
                System.clearProperty(DefaultPluginsDir.EXTRA_ROOTS_PROPERTY);
            } else {
                System.setProperty(DefaultPluginsDir.EXTRA_ROOTS_PROPERTY, before);
            }
        }
    }

    private static TikaServerConfig config(boolean allowPipes, String... endpoints) {
        TikaServerConfig c = new TikaServerConfig();
        c.setEndpoints(new ArrayList<>(List.of(endpoints)));
        c.setAllowPipes(allowPipes);
        return c;
    }

    @Test
    public void pipesAndAsyncRequireAllowPipes() {
        // The pipes/async endpoints fork processes and read/write via fetchers/emitters; the
        // start-guard must refuse them unless allowPipes is set, even when listed.
        assertThrows(TikaConfigException.class,
                () -> TikaServerProcess.loadCoreProviders(config(false, "pipes"), null, null));
        assertThrows(TikaConfigException.class,
                () -> TikaServerProcess.loadCoreProviders(config(false, "async"), null, null));
    }

    /** /chunk renders, cuts media and keeps uploads: served only when an operator lists it. */
    @Test
    public void chunkIsNotBoundByDefault() {
        assertFalse(TikaServerProcess.DEFAULT_ENDPOINTS.contains("chunk"));
        assertTrue(TikaServerProcess.VALID_ENDPOINTS.contains("chunk"));
    }

    @Test
    public void ordinaryEndpointIsAllowedWithoutAllowPipes() {
        // The guard must not false-fire on a non-forking endpoint.
        assertDoesNotThrow(
                () -> TikaServerProcess.loadCoreProviders(config(false, "meta"), null, null));
    }

    @Test
    public void metaAloneNeedsPipesParsingHelper() {
        // /meta is now pipes-backed too; a config listing only "meta" (no tika/rmeta/
        // unpack/pipes) must still build the shared PipesParser, or every /meta request
        // hits IllegalStateException("Pipes-based parsing is not enabled").
        assertTrue(TikaServerProcess.needsPipesParsingHelper(config(false, "meta")));
        assertFalse(TikaServerProcess.needsPipesParsingHelper(config(false, "status")));
    }

    /** Mirrors XMPMetadataResource: subclass with no class-level @Path of its own. */
    private static class InheritsMetaPath extends MetadataResource {
        InheritsMetaPath() {
            super();
        }
    }

    @jakarta.ws.rs.Path("/my-plugin")
    private static class CustomPathResource {
    }

    private static class NoPathResource {
    }

    @Test
    public void resourcePathRootWalksSuperclasses() {
        assertEquals("meta", TikaServerProcess.resourcePathRoot(MetadataResource.class));
        assertEquals("meta", TikaServerProcess.resourcePathRoot(InheritsMetaPath.class));
        assertEquals("my-plugin", TikaServerProcess.resourcePathRoot(CustomPathResource.class));
        assertNull(TikaServerProcess.resourcePathRoot(NoPathResource.class));
    }

    @Test
    public void spiResourcesHonorEndpointsAllowlist() {
        // An SPI resource on a named endpoint binds only when that endpoint is enabled...
        assertFalse(TikaServerProcess.spiResourceEnabled(InheritsMetaPath.class, Set.of("tika")));
        assertTrue(TikaServerProcess.spiResourceEnabled(InheritsMetaPath.class, Set.of("tika", "meta")));
        // ...while a custom path loads unconditionally: installing the jar is the opt-in.
        assertTrue(TikaServerProcess.spiResourceEnabled(CustomPathResource.class, Set.of("tika")));
        assertTrue(TikaServerProcess.spiResourceEnabled(NoPathResource.class, Set.of()));
    }
}
