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
package org.apache.tika.pipes.core.config;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.InvalidPathException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Iterator;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import org.apache.tika.config.EmbeddedLimits;
import org.apache.tika.config.TimeoutLimits;
import org.apache.tika.config.loader.TikaJsonConfig;
import org.apache.tika.config.loader.TikaObjectMapperFactory;
import org.apache.tika.exception.TikaConfigException;
import org.apache.tika.pipes.api.ComponentIds;
import org.apache.tika.plugins.TikaPluginManager;

/**
 * Utility for merging configuration overrides with existing Tika JSON configuration.
 * <p>
 * This class centralizes the config generation logic that was previously duplicated in:
 * <ul>
 *   <li>PipesForkParser.generateJsonConfig()</li>
 *   <li>TikaServerProcess.createDefaultConfig() and ensureServerComponents()</li>
 *   <li>TikaAsyncCLI.PluginsWriter and ensurePluginRoots()</li>
 * </ul>
 * <p>
 * Key design decisions:
 * <ul>
 *   <li>Uses UUID-based names for internal fetchers/emitters to avoid conflicts with
 *       user-configured components</li>
 *   <li>Returns the merged config and generated names so callers can use them</li>
 *   <li>Preserves existing config sections when merging</li>
 *   <li>{@link #merge} stays in memory; {@link #mergeOrCreate} writes a temp file that is
 *       marked for deletion on JVM exit</li>
 * </ul>
 * <p>
 * Example usage:
 * <pre>
 * ConfigOverrides overrides = ConfigOverrides.builder()
 *     .addFetcher("my-fetcher", "file-system-fetcher",
 *         Map.of("basePath", "/tmp/input"))
 *     .setPipesConfig(4, null)
 *     .setEmitStrategy(EmitStrategy.PASSBACK_ALL)
 *     .build();
 *
 * MergedConfig merged = ConfigMerger.merge(existingConfigPath, overrides);
 * TikaJsonConfig tikaJsonConfig = merged.load();
 * PipesParser.load(tikaJsonConfig, PipesConfig.load(tikaJsonConfig));
 * </pre>
 */
public class ConfigMerger {

    private static final Logger LOG = LoggerFactory.getLogger(ConfigMerger.class);

    private ConfigMerger() {
        // Utility class
    }

    /**
     * Merges overrides with an existing config, or creates a new config if none exists.
     * <p>
     * For fetchers and emitters without explicit IDs in the overrides, UUID-based names
     * are generated to avoid conflicts with user-configured components.
     *
     * @param existingConfig path to existing config (may be null)
     * @param overrides the overrides to apply
     * @return MergeResult containing path to merged config and generated fetcher ID
     * @throws IOException if file operations fail
     */
    public static MergeResult mergeOrCreate(Path existingConfig, ConfigOverrides overrides)
            throws IOException {
        MergedConfig merged = merge(existingConfig, overrides);
        Path tempConfig = Files.createTempFile("tika-config-merged-", ".json");
        Files.write(tempConfig, merged.json());
        tempConfig.toFile().deleteOnExit();
        LOG.debug("Created merged config: {}", tempConfig);
        return new MergeResult(tempConfig, merged.fetcherId(), merged.emitterId());
    }

    /**
     * Like {@link #mergeOrCreate} but in memory: nothing is written to disk.
     *
     * @param existingConfig path to existing config (may be null)
     * @param overrides the overrides to apply
     * @return the merged config JSON, env references unresolved, and the generated ids
     * @throws IOException if the existing config can't be read
     */
    public static MergedConfig merge(Path existingConfig, ConfigOverrides overrides)
            throws IOException {
        // The shared config mapper: same comment and strictness rules as the main loader.
        ObjectMapper mapper = TikaObjectMapperFactory.getMapper();

        ObjectNode root;
        if (existingConfig != null && Files.exists(existingConfig)) {
            JsonNode parsed = mapper.readTree(existingConfig.toFile());
            if (parsed instanceof ObjectNode) {
                root = (ObjectNode) parsed;
            } else {
                root = mapper.createObjectNode();
            }
            LOG.debug("Merging with existing config: {}", existingConfig);
        } else {
            root = mapper.createObjectNode();
            LOG.debug("Creating new config (no existing config provided)");
        }

        // Refuse user-authored __ ids before any override is folded in. This is the only point
        // where the user's config and the host's overrides are still distinguishable -- afterwards
        // they are one JSON tree, and getOrCreateObject would silently merge a user entry named
        // __tika-server into the host's rather than failing.
        rejectSystemIdsInUserConfig(root, existingConfig);

        // Generate UUID for internal components
        String uuid = UUID.randomUUID().toString();

        // Track generated fetcher/emitter IDs
        List<String> generatedFetcherIds = new ArrayList<>();
        List<String> generatedEmitterIds = new ArrayList<>();

        // Apply fetcher overrides
        if (overrides.getFetchers() != null && !overrides.getFetchers().isEmpty()) {
            ObjectNode fetchersNode = getOrCreateObject(mapper, root, "fetchers");
            for (ConfigOverrides.FetcherOverride fetcher : overrides.getFetchers()) {
                String fetcherId = fetcher.getId();
                if (fetcherId == null || fetcherId.isEmpty()) {
                    fetcherId = GENERATED_FETCHER_PREFIX + uuid;
                }
                generatedFetcherIds.add(fetcherId);

                ObjectNode fetcherNode = getOrCreateObject(mapper, fetchersNode, fetcherId);
                ObjectNode typeNode = getOrCreateObject(mapper, fetcherNode, fetcher.getType());
                applyConfigMap(typeNode, fetcher.getConfig());

                LOG.debug("Added/updated fetcher: {} (type: {})", fetcherId, fetcher.getType());
            }
        }

        // Apply emitter overrides
        if (overrides.getEmitters() != null && !overrides.getEmitters().isEmpty()) {
            ObjectNode emittersNode = getOrCreateObject(mapper, root, "emitters");
            for (ConfigOverrides.EmitterOverride emitter : overrides.getEmitters()) {
                String emitterId = emitter.getId();
                if (emitterId == null || emitterId.isEmpty()) {
                    emitterId = GENERATED_EMITTER_PREFIX + uuid;
                }
                generatedEmitterIds.add(emitterId);

                ObjectNode emitterNode = getOrCreateObject(mapper, emittersNode, emitterId);
                ObjectNode typeNode = getOrCreateObject(mapper, emitterNode, emitter.getType());
                applyConfigMap(typeNode, emitter.getConfig());

                LOG.debug("Added/updated emitter: {} (type: {})", emitterId, emitter.getType());
            }
        }

        // Apply pipes config overrides
        if (overrides.getPipesConfig() != null) {
            ObjectNode pipesNode = getOrCreateObject(mapper, root, "pipes");
            ConfigOverrides.PipesConfigOverride pc = overrides.getPipesConfig();

            if (pc.getNumClients() > 0) {
                pipesNode.put("numClients", pc.getNumClients());
            }
            if (pc.getMaxFilesProcessedPerProcess() > 0) {
                pipesNode.put("maxFilesProcessedPerProcess", pc.getMaxFilesProcessedPerProcess());
            }

            if (pc.getSocketTimeoutMillis() > 0) {
                pipesNode.put("socketTimeoutMillis", pc.getSocketTimeoutMillis());
            }
            if (pc.getJavaPath() != null) {
                pipesNode.put("javaPath", pc.getJavaPath());
            }

            // Apply forked JVM args
            List<String> jvmArgs = pc.getForkedJvmArgs();
            if (jvmArgs != null && !jvmArgs.isEmpty()) {
                ArrayNode argsArray = mapper.createArrayNode();
                for (String arg : jvmArgs) {
                    argsArray.add(arg);
                }
                pipesNode.set("forkedJvmArgs", argsArray);
            }

            LOG.debug("Applied pipes config: numClients={}", pc.getNumClients());
        }

        // Appended, not set: the user config's forkedJvmArgs must survive the opt-in
        if (overrides.isClasspathPlugins()) {
            ObjectNode pipesNode = getOrCreateObject(mapper, root, "pipes");
            ArrayNode argsArray = pipesNode.withArray("forkedJvmArgs");
            String arg = "-D" + TikaPluginManager.CLASSPATH_PLUGINS_PROPERTY + "=true";
            boolean present = false;
            for (JsonNode existing : argsArray) {
                present |= arg.equals(existing.asText());
            }
            if (!present) {
                argsArray.add(arg);
            }
        }

        if (overrides.isTrustedRequests()) {
            getOrCreateObject(mapper, root, "pipes").put("trustedRequests", true);
        }

        if (!overrides.getPresets().isEmpty()) {
            if (root.has("presets") && !root.get("presets").isObject()) {
                throw new IOException("'presets' must be an object of preset definitions"
                        + (existingConfig == null ? "" : " in " + existingConfig));
            }
            ObjectNode presetsNode = getOrCreateObject(mapper, root, "presets");
            for (String preset : overrides.getPresets()) {
                presetsNode.put(preset, true);
            }
        }

        // Apply emit strategy
        if (overrides.getEmitStrategy() != null) {
            ObjectNode pipesNode = getOrCreateObject(mapper, root, "pipes");
            ObjectNode emitStrategyNode = getOrCreateObject(mapper, pipesNode, "emitStrategy");
            emitStrategyNode.put("type", overrides.getEmitStrategy().name());
            LOG.debug("Applied emit strategy: {}", overrides.getEmitStrategy());
        }

        // Apply plugin roots if not already set
        Set<String> defaultRoots = new LinkedHashSet<>();
        if (overrides.getPluginRoots() != null) {
            defaultRoots.add(overrides.getPluginRoots());
        }
        defaultRoots.addAll(overrides.getExtraPluginRoots());
        if (!defaultRoots.isEmpty()) {
            if (!DefaultPluginsDir.needsDefault(root.get("plugin-roots"))) {
                List<String> unused = unusedExtraRoots(root.get("plugin-roots"),
                        overrides.getExtraPluginRoots());
                if (!unused.isEmpty()) {
                    LOG.warn("the config sets plugin-roots {}, which replaces the defaults: "
                                    + "plugins in {} load only if plugin-roots names them",
                            root.get("plugin-roots"), unused);
                }
            } else if (defaultRoots.size() == 1) {
                root.put("plugin-roots", defaultRoots.iterator().next());
            } else {
                ArrayNode roots = root.putArray("plugin-roots");
                defaultRoots.forEach(roots::add);
            }
            LOG.debug("plugin-roots: {}", root.get("plugin-roots"));
        }

        // Apply timeout limits to parse-context section
        if (overrides.getTimeoutLimits() != null) {
            TimeoutLimits tl = overrides.getTimeoutLimits();
            ObjectNode parseContextNode = getOrCreateObject(mapper, root, "parse-context");
            ObjectNode timeoutNode = getOrCreateObject(mapper, parseContextNode, "timeout-limits");
            timeoutNode.put("totalTaskTimeoutMillis", tl.getTotalTaskTimeoutMillis());
            timeoutNode.put("progressTimeoutMillis", tl.getProgressTimeoutMillis());
            LOG.debug("Applied timeout limits: totalTaskTimeoutMillis={}, " +
                    "progressTimeoutMillis={}", tl.getTotalTaskTimeoutMillis(),
                    tl.getProgressTimeoutMillis());
        }

        if (overrides.getEmbeddedLimits() != null) {
            EmbeddedLimits el = overrides.getEmbeddedLimits();
            ObjectNode parseContextNode = getOrCreateObject(mapper, root, "parse-context");
            ObjectNode node = getOrCreateObject(mapper, parseContextNode, "embedded-limits");
            node.put("maxDepth", el.getMaxDepth());
            node.put("throwOnMaxDepth", el.isThrowOnMaxDepth());
            node.put("maxCount", el.getMaxCount());
            node.put("throwOnMaxCount", el.isThrowOnMaxCount());
            LOG.debug("Applied embedded limits: {}", el);
        }

        if (overrides.getWriteLimit() != null) {
            ObjectNode parseContextNode = getOrCreateObject(mapper, root, "parse-context");
            getOrCreateObject(mapper, parseContextNode, "output-limits")
                    .put("writeLimit", overrides.getWriteLimit());
            LOG.debug("Applied writeLimit: {}", overrides.getWriteLimit());
        }

        byte[] json = mapper.writerWithDefaultPrettyPrinter().writeValueAsBytes(root);

        // Return the first generated fetcher/emitter ID (or null if none)
        String primaryFetcherId = generatedFetcherIds.isEmpty() ? null : generatedFetcherIds.get(0);
        String primaryEmitterId = generatedEmitterIds.isEmpty() ? null : generatedEmitterIds.get(0);

        return new MergedConfig(json, primaryFetcherId, primaryEmitterId);
    }

    /**
     * Gets or creates an ObjectNode child of the parent.
     */
    /**
     * Ids for host components the caller did not name (PipesForkParser's fetcher, for one). They
     * live in the reserved namespace like every other host-wired component: the UUID makes them
     * unguessable, but that is not the same as being unnameable.
     */
    public static final String GENERATED_FETCHER_PREFIX =
            ComponentIds.SYSTEM_PREFIX + "tika-internal-fetcher-";

    public static final String GENERATED_EMITTER_PREFIX =
            ComponentIds.SYSTEM_PREFIX + "tika-internal-emitter-";

    /** Component sections whose keys are instance ids. */
    private static final String[] ID_KEYED_SECTIONS = {"fetchers", "emitters", "pipes-iterators"};

    private static void rejectSystemIdsInUserConfig(ObjectNode root, Path source)
            throws IOException {
        for (String section : ID_KEYED_SECTIONS) {
            JsonNode node = root.get(section);
            if (node == null || !node.isObject()) {
                continue;
            }
            for (Iterator<String> it = node.fieldNames(); it.hasNext(); ) {
                String id = it.next();
                if (ComponentIds.isSystem(id)) {
                    throw new IOException("'" + id.trim() + "' in '" + section + "'"
                            + (source == null ? "" : " of " + source)
                            + " is reserved: ids beginning with '" + ComponentIds.SYSTEM_PREFIX
                            + "' name components the host wires up for itself and may not be"
                            + " defined in a config file.");
                }
            }
        }
    }

    /**
     * @return the {@code extraRoots} that the configured {@code plugin-roots} does not name
     */
    static List<String> unusedExtraRoots(JsonNode pluginRoots, List<String> extraRoots) {
        Set<Path> configured = new LinkedHashSet<>();
        for (JsonNode node : pluginRoots.isArray() ? pluginRoots : List.of(pluginRoots)) {
            if (node.isTextual()) {
                try {
                    configured.add(Path.of(node.asText()).toAbsolutePath().normalize());
                } catch (InvalidPathException e) {
                    // not a path here, so not one of the extras
                }
            }
        }
        List<String> unused = new ArrayList<>();
        for (String extra : extraRoots) {
            if (!configured.contains(Path.of(extra).toAbsolutePath().normalize())) {
                unused.add(extra);
            }
        }
        return unused;
    }

    private static ObjectNode getOrCreateObject(ObjectMapper mapper, ObjectNode parent, String key) {
        if (parent.has(key) && parent.get(key).isObject()) {
            return (ObjectNode) parent.get(key);
        }
        ObjectNode child = mapper.createObjectNode();
        parent.set(key, child);
        return child;
    }

    /**
     * Applies a configuration map to an ObjectNode.
     */
    private static void applyConfigMap(ObjectNode node, Map<String, Object> config) {
        if (config == null) {
            return;
        }
        for (Map.Entry<String, Object> entry : config.entrySet()) {
            Object value = entry.getValue();
            if (value instanceof String) {
                node.put(entry.getKey(), (String) value);
            } else if (value instanceof Boolean) {
                node.put(entry.getKey(), (Boolean) value);
            } else if (value instanceof Integer) {
                node.put(entry.getKey(), (Integer) value);
            } else if (value instanceof Long) {
                node.put(entry.getKey(), (Long) value);
            } else if (value instanceof Double) {
                node.put(entry.getKey(), (Double) value);
            } else if (value != null) {
                node.put(entry.getKey(), value.toString());
            }
        }
    }

    /**
     * Result of a config merge operation.
     *
     * @param configPath path to the merged configuration file
     * @param fetcherId the primary generated fetcher ID (may be null if no fetchers were added)
     * @param emitterId the primary generated emitter ID (may be null if no emitters were added)
     */
    public record MergeResult(Path configPath, String fetcherId, String emitterId) {
    }

    /**
     * Result of an in-memory config merge.
     *
     * @param json the merged configuration; load it with
     *             {@link TikaJsonConfig#load(java.io.InputStream)} so env references resolve
     * @param fetcherId the primary generated fetcher ID (may be null if no fetchers were added)
     * @param emitterId the primary generated emitter ID (may be null if no emitters were added)
     */
    public record MergedConfig(byte[] json, String fetcherId, String emitterId) {

        public TikaJsonConfig load() throws TikaConfigException {
            return TikaJsonConfig.load(new ByteArrayInputStream(json));
        }
    }
}
