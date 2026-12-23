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

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.apache.commons.cli.CommandLine;
import org.apache.commons.cli.CommandLineParser;
import org.apache.commons.cli.DefaultParser;
import org.apache.commons.cli.Option;
import org.apache.commons.cli.Options;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

import org.apache.tika.TikaTest;
import org.apache.tika.exception.TikaConfigException;
import org.apache.tika.utils.ProcessUtils;

public class TikaServerConfigTest extends TikaTest {

    @Test
    public void testBasic() throws Exception {
        Set<String> settings = new HashSet<>();
        CommandLineParser parser = new DefaultParser();
        CommandLine emptyCommandLine = parser.parse(new Options(), new String[]{});
        Path path = getConfigPath(getClass(), "tika-config-server.json");
        TikaServerConfig config = TikaServerConfig.load(path, emptyCommandLine, settings);
        assertTrue(config.isAllowPipes());
        assertTrue(config.isAllowPerRequestConfig());
    }

    @Test
    public void testTrustedRequestsRefuseToLoad() throws Exception {
        CommandLine emptyCommandLine = new DefaultParser().parse(new Options(), new String[]{});
        Path path = getConfigPath(getClass(), "tika-config-server-trusted-requests.json");
        TikaConfigException ex = assertThrows(TikaConfigException.class,
                () -> TikaServerConfig.load(path, emptyCommandLine, new HashSet<>()));
        assertContains("trustedRequests", ex.getMessage());
    }

    @Test
    public void testSupportedFetchersEmitters() throws Exception {
        Set<String> settings = new HashSet<>();
        CommandLineParser parser = new DefaultParser();
        CommandLine emptyCommandLine = parser.parse(new Options(), new String[]{});
        Path path = getConfigPath(getClass(), "tika-config-server-fetchers-emitters.json");
        TikaServerConfig config = TikaServerConfig.load(path, emptyCommandLine, settings);
        assertTrue(config.isAllowPipes());
        assertTrue(config.isAllowPerRequestConfig());
    }

    /** Documented defaults: 1 GiB request cap, 5 min transfer deadlines, 2 min idle, derived in-flight budget, 60s /async queue pause. */
    @Test
    public void testNoServerBlockMeansDefaults(@TempDir Path dir) throws Exception {
        Path path = dir.resolve("tika-config.json");
        Files.writeString(path, "{ \"parsers\": [ { \"default-parser\": {} } ] }");
        Options options = new Options();
        options.addOption("c", true, "");
        options.addOption("p", true, "");
        CommandLine line = new DefaultParser().parse(options,
                new String[]{"-c", path.toString(), "-p", "9876"});
        TikaServerConfig config = TikaServerConfig.load(line, null);
        TikaServerConfig defaults = new TikaServerConfig();
        assertEquals(9876, config.getPort());
        assertEquals(defaults.getHost(), config.getHost());
        assertEquals(defaults.getMaxRequestSizeBytes(), config.getMaxRequestSizeBytes());
        assertFalse(config.isAllowPipes());
        assertEquals(path.toAbsolutePath(), config.getConfigPath());
    }

    @Test
    public void testDocumentedDefaults() {
        TikaServerConfig config = new TikaServerConfig();
        assertEquals(1024L * 1024 * 1024, config.getMaxRequestSizeBytes());
        assertEquals(5L * 60 * 1000, config.getMaxRequestReadMillis());
        assertEquals(5L * 60 * 1000, config.getMaxResponseWriteMillis());
        assertEquals(120_000, config.getIdleTimeoutMillis());
        assertEquals(0, config.getMaxInFlightRequestBytes());
        assertEquals(TikaServerConfig.DEFAULT_MAX_QUEUE_PAUSE_MILLIS, config.getMaxQueuePauseMillis());
        assertEquals(60000L, TikaServerConfig.DEFAULT_MAX_QUEUE_PAUSE_MILLIS);
    }

    /** Jetty reads a non-positive idle timeout as "use my default", not "never". */
    @Test
    public void testIdleTimeoutMustBePositive() {
        TikaServerConfig config = new TikaServerConfig();
        assertThrows(TikaConfigException.class, () -> config.setIdleTimeoutMillis(0));
        assertThrows(TikaConfigException.class, () -> config.setIdleTimeoutMillis(-1));
    }

    /** Zero would fail every transfer rather than disable the deadline. */
    @Test
    public void testZeroDeadlinesRejected() throws Exception {
        TikaServerConfig config = new TikaServerConfig();
        assertThrows(TikaConfigException.class, () -> config.setMaxRequestReadMillis(0));
        assertThrows(TikaConfigException.class, () -> config.setMaxResponseWriteMillis(0));
        config.setMaxRequestReadMillis(-1);
        config.setMaxResponseWriteMillis(-1);
    }

    /** A budget below one maximum-size request would refuse that request forever. */
    @Test
    public void testInFlightBudgetBelowRequestSizeRejected(@TempDir Path dir) throws Exception {
        Path path = Files.writeString(dir.resolve("budget.json"),
                "{\"server\": {\"maxRequestSizeBytes\": 1000, \"maxInFlightRequestBytes\": 999}}");
        Options options = new Options().addOption(Option.builder("c").longOpt("config").hasArg().get());
        String[] args = {"-c", ProcessUtils.escapeCommandLine(path.toAbsolutePath().toString())};
        TikaConfigException ex = assertThrows(TikaConfigException.class,
                () -> TikaServerConfig.load(new DefaultParser().parse(options, args), null));
        assertContains("maxInFlightRequestBytes", ex.getMessage());
    }

    /** The /chunk settings load from the file, and each is held to what it can mean. */
    @Test
    public void testChunkSettings(@TempDir Path dir) throws Exception {
        Options options = new Options().addOption(Option.builder("c").longOpt("config").hasArg().get());
        Path path = Files.writeString(dir.resolve("chunk.json"), "{\"server\": {"
                + "\"chunkStoreMaxBytes\": 0, \"chunkStoreTtlMillis\": 5000, "
                + "\"maxChunkResponseBytes\": 2000, \"maxInFlightChunkBytes\": 4000}}");
        TikaServerConfig config = TikaServerConfig.load(new DefaultParser().parse(options,
                new String[]{"-c", ProcessUtils.escapeCommandLine(path.toAbsolutePath().toString())}), null);
        assertEquals(0, config.getChunkStoreMaxBytes());
        assertEquals(5000, config.getChunkStoreTtlMillis());
        assertEquals(2000, config.getMaxChunkResponseBytes());
        assertEquals(4000, config.getMaxInFlightChunkBytes());

        for (String bad : new String[]{"\"chunkStoreMaxBytes\": -1", "\"chunkStoreTtlMillis\": 0",
            "\"maxChunkResponseBytes\": 0",
            "\"maxChunkResponseBytes\": 2000, \"maxInFlightChunkBytes\": 1999"}) {
            Path refused = Files.writeString(dir.resolve("bad.json"), "{\"server\": {" + bad + "}}");
            String[] args = {"-c", ProcessUtils.escapeCommandLine(refused.toAbsolutePath().toString())};
            assertThrows(TikaConfigException.class,
                    () -> TikaServerConfig.load(new DefaultParser().parse(options, args), null), bad);
        }
    }

    @Test
    public void testPresetsFromCommandLineAndEnvironment() throws Exception {
        Options options = new Options().addOption(Option.builder().longOpt("preset").hasArg().get());
        CommandLine commandLine = new DefaultParser().parse(options,
                new String[]{"--preset", "thumbnail", "--preset", "render-thumbnail"});

        TikaServerConfig config = TikaServerConfig.load(commandLine, " render-thumbnail, ,no-ocr ");
        assertEquals(List.of("thumbnail", "render-thumbnail", "no-ocr"), config.getPresets());

        config = TikaServerConfig.load(commandLine, null);
        assertEquals(List.of("thumbnail", "render-thumbnail"), config.getPresets());

        config = TikaServerConfig.load(new DefaultParser().parse(options, new String[]{}), null);
        assertTrue(config.getPresets().isEmpty());
    }

    @Test
    public void testServerSettingsFromCommandLineAndEnvironment() throws Exception {
        Options options = new Options()
                .addOption(Option.builder().longOpt(TikaServerConfig.SETTING_OPTION).hasArg().get());
        CommandLine commandLine = new DefaultParser().parse(options, new String[]{
                "--" + TikaServerConfig.SETTING_OPTION, "maxRequestSizeBytes=4294967296",
                "--" + TikaServerConfig.SETTING_OPTION, "allowHttp2=true"});
        Map<String, String> env = Map.of(
                TikaServerConfig.SETTINGS_ENV_PREFIX + "MAX_REQUEST_SIZE_BYTES", "1",
                TikaServerConfig.SETTINGS_ENV_PREFIX + "MAX_REQUEST_READ_MILLIS", " 7000 ",
                TikaServerConfig.SETTINGS_ENV_PREFIX + "REQUEST_LOG_LEVEL", "debug",
                "TIKA_SERVER", "ignored",
                "TIKA_VERSION", "ignored",
                // what Kubernetes gives every pod for a Service named tika-server
                "TIKA_SERVER_PORT", "tcp://10.0.0.1:9998",
                "TIKA_SERVER_SERVICE_HOST", "10.0.0.1",
                "TIKA_SERVER_PORT_9998_TCP_ADDR", "10.0.0.1");

        TikaServerConfig config = TikaServerConfig.load(commandLine, null, env);
        assertEquals(4294967296L, config.getMaxRequestSizeBytes(), "the option wins over the variable");
        assertTrue(config.isAllowHttp2());
        assertEquals(7000L, config.getMaxRequestReadMillis());
        assertEquals(TikaServerConfig.DEFAULT_PORT, config.getPort(), "Kubernetes variables are not settings");
        assertEquals("debug", config.getRequestLogLevel());

        config = TikaServerConfig.load(new DefaultParser().parse(options, new String[]{}), null, env);
        assertEquals(1L, config.getMaxRequestSizeBytes());
    }

    @Test
    public void testServerSettingsOverrideTheFile(@TempDir Path dir) throws Exception {
        Path path = Files.writeString(dir.resolve("limits.json"),
                "{\"server\": {\"maxRequestSizeBytes\": 1000, \"maxRequestReadMillis\": 2000}}");
        Options options = new Options().addOption(Option.builder("c").longOpt("config").hasArg().get());
        CommandLine commandLine = new DefaultParser().parse(options,
                new String[]{"-c", ProcessUtils.escapeCommandLine(path.toAbsolutePath().toString())});

        TikaServerConfig config = TikaServerConfig.load(commandLine, null,
                Map.of(TikaServerConfig.SETTINGS_ENV_PREFIX + "MAX_REQUEST_SIZE_BYTES", "3000"));
        assertEquals(3000L, config.getMaxRequestSizeBytes());
        assertEquals(2000L, config.getMaxRequestReadMillis(), "the file keeps what nothing overrides");
    }

    @Test
    public void testServerSettingsAreChecked() throws Exception {
        CommandLine empty = new DefaultParser().parse(new Options(), new String[]{});

        TikaConfigException ex = assertThrows(TikaConfigException.class, () -> TikaServerConfig.load(
                empty, null, Map.of(TikaServerConfig.SETTINGS_ENV_PREFIX + "MAX_REQUEST_BYTES", "1")));
        assertContains("TIKA_SERVER_SETTING_MAX_REQUEST_BYTES", ex.getMessage());
        assertContains("no field 'maxRequestBytes'", ex.getMessage());
        assertContains("maxRequestSizeBytes", ex.getMessage());

        ex = assertThrows(TikaConfigException.class, () -> TikaServerConfig.load(
                empty, null, Map.of(TikaServerConfig.SETTINGS_ENV_PREFIX + "MAX_REQUEST_SIZE_BYTES", "4g")));
        assertContains("TIKA_SERVER_SETTING_MAX_REQUEST_SIZE_BYTES", ex.getMessage());
        assertContains("'4g' for maxRequestSizeBytes", ex.getMessage());

        ex = assertThrows(TikaConfigException.class, () -> TikaServerConfig.load(
                empty, null, Map.of(TikaServerConfig.SETTINGS_ENV_PREFIX + "REQUEST_LOG_LEVEL", "loud")));
        assertContains("requestLogLevel must be one of", ex.getMessage());

        ex = assertThrows(TikaConfigException.class, () -> TikaServerConfig.load(
                empty, null, Map.of(TikaServerConfig.SETTINGS_ENV_PREFIX + "CONFIG_PATH", "/x.json")));
        assertContains("-c option", ex.getMessage());

        Options options = new Options()
                .addOption(Option.builder().longOpt(TikaServerConfig.SETTING_OPTION).hasArg().get());
        ex = assertThrows(TikaConfigException.class, () -> TikaServerConfig.load(
                new DefaultParser().parse(options,
                        new String[]{"--" + TikaServerConfig.SETTING_OPTION, "maxRequestSizeBytes"}),
                null, Map.of()));
        assertContains("<field>=<value>", ex.getMessage());
    }

    @Test
    public void testServerSettingsAreText() throws Exception {
        CommandLine empty = new DefaultParser().parse(new Options(), new String[]{});
        TikaServerConfig config = TikaServerConfig.load(empty, null, Map.of(
                TikaServerConfig.SETTINGS_ENV_PREFIX + "ID", "007",
                TikaServerConfig.SETTINGS_ENV_PREFIX + "ALLOW_HTTP2", "TRUE"));
        assertEquals("007", config.getId(), "a text field keeps its leading zeros");
        assertTrue(config.isAllowHttp2());
    }

    @Test
    public void testServerSettingConflicts() throws Exception {
        Options options = new Options()
                .addOption(Option.builder("h").hasArg().get())
                .addOption(Option.builder().longOpt(TikaServerConfig.SETTING_OPTION).hasArg().get());
        CommandLine host = new DefaultParser().parse(options, new String[]{"-h", "0.0.0.0"});
        TikaConfigException ex = assertThrows(TikaConfigException.class, () -> TikaServerConfig.load(
                host, null, Map.of(TikaServerConfig.SETTINGS_ENV_PREFIX + "HOST", "127.0.0.1")));
        assertContains("TIKA_SERVER_SETTING_HOST and -h both set host", ex.getMessage());

        CommandLine empty = new DefaultParser().parse(options, new String[]{});
        ex = assertThrows(TikaConfigException.class, () -> TikaServerConfig.load(empty, null, Map.of(
                TikaServerConfig.SETTINGS_ENV_PREFIX + "ALLOW_PIPES", "true",
                TikaServerConfig.SETTINGS_ENV_PREFIX + "ALLOW__PIPES", "false")));
        assertContains("both set allowPipes", ex.getMessage());

        CommandLine twice = new DefaultParser().parse(options, new String[]{
                "--" + TikaServerConfig.SETTING_OPTION, "allowPipes=true",
                "--" + TikaServerConfig.SETTING_OPTION, "allowPipes=false"});
        ex = assertThrows(TikaConfigException.class,
                () -> TikaServerConfig.load(twice, null, Map.of()));
        assertContains("sets allowPipes twice", ex.getMessage());

        ex = assertThrows(TikaConfigException.class, () -> TikaServerConfig.load(empty, null,
                Map.of(TikaServerConfig.SETTINGS_ENV_PREFIX + "PRESETS", "thumbnail")));
        assertContains("TIKA_PRESETS", ex.getMessage());

        ex = assertThrows(TikaConfigException.class, () -> TikaServerConfig.load(empty, null,
                Map.of(TikaServerConfig.SETTINGS_ENV_PREFIX + "TLS_CONFIG", "x")));
        assertContains("config file", ex.getMessage());
    }

    @Test
    public void testFieldName() {
        assertEquals("maxRequestSizeBytes", TikaServerConfig.fieldName("MAX_REQUEST_SIZE_BYTES"));
        assertEquals("port", TikaServerConfig.fieldName("PORT"));
        assertEquals("allowHttp2", TikaServerConfig.fieldName("ALLOW_HTTP2"));
    }

    @Test
    public void testConfigPathWithPresets() throws Exception {
        Path path = getConfigPath(getClass(), "tika-config-server.json");
        Options options = new Options()
                .addOption(Option.builder().longOpt("preset").hasArg().get())
                .addOption(Option.builder("c").longOpt("config").hasArg().get());
        String[] args = {"-c", ProcessUtils.escapeCommandLine(path.toAbsolutePath().toString())};

        TikaServerConfig config = TikaServerConfig.load(new DefaultParser().parse(options, args), null);
        assertEquals(path.toAbsolutePath(), config.getConfigPathWithDefaults());

        config = TikaServerConfig.load(new DefaultParser().parse(options, args), "thumbnail");
        Path merged = config.getConfigPathWithDefaults();
        assertNotEquals(path.toAbsolutePath(), merged);
        JsonNode root = new ObjectMapper().readTree(merged.toFile());
        assertTrue(root.get("presets").get("thumbnail").asBoolean());
        assertTrue(root.has("server"));
    }

    // /async loads its config from this path, so it must carry the default plugin-roots
    @Test
    public void testConfigPathGetsDefaultPluginRoots(@TempDir Path tmp) throws Exception {
        Path path = Files.writeString(tmp.resolve("no-roots.json"), "{ \"server\": {} }");
        Options options = new Options()
                .addOption(Option.builder("c").longOpt("config").hasArg().get());
        String[] args = {"-c", ProcessUtils.escapeCommandLine(path.toAbsolutePath().toString())};
        TikaServerConfig config = TikaServerConfig.load(new DefaultParser().parse(options, args), null);

        Path merged = config.getConfigPathWithDefaults();
        assertNotEquals(path.toAbsolutePath(), merged);
        JsonNode root = new ObjectMapper().readTree(merged.toFile());
        assertTrue(root.get("plugin-roots").asText().endsWith("plugins"), root.toString());
    }

    @Test
    public void testPorts() throws Exception {
        CommandLineParser parser = new DefaultParser();
        Path path = getConfigPath(getClass(), "tika-config-server.json");
        CommandLine commandLine = parser.parse(new Options()
                .addOption(Option
                        .builder("p")
                        .longOpt("port")
                        .hasArg()
                        .get())
                .addOption(Option
                        .builder("c")
                        .longOpt("config")
                        .hasArg()
                        .get()), new String[]{"-p", "9994", "-c", ProcessUtils.escapeCommandLine(path
                .toAbsolutePath()
                .toString())});
        TikaServerConfig config = TikaServerConfig.load(commandLine);
    }

    @Test
    public void testPipesEndpointRequiresAllowPipes() throws Exception {
        // Selecting /pipes (or /async) without allowPipes must fail at config load,
        // forcing an explicit opt-in.
        CommandLineParser parser = new DefaultParser();
        Path path = getConfigPath(getClass(), "tika-config-server-pipes-no-flags.json");
        CommandLine commandLine = parser.parse(new Options()
                .addOption(Option
                        .builder("c")
                        .longOpt("config")
                        .hasArg()
                        .get()), new String[]{"-c", ProcessUtils.escapeCommandLine(path
                .toAbsolutePath()
                .toString())});
        TikaConfigException ex = assertThrows(TikaConfigException.class,
                () -> TikaServerConfig.load(commandLine));
        assertContains("allowPipes", ex.getMessage());
        assertContains("pipes", ex.getMessage());
    }

    @Test
    public void testEndpointsWithCapabilitiesLoad() throws Exception {
        // tika-config-server-basic.json selects rmeta/status/tika together with
        // allowPipes + allowPerRequestConfig, so it must load without error.
        CommandLineParser parser = new DefaultParser();
        Path path = getConfigPath(getClass(), "tika-config-server-basic.json");
        CommandLine commandLine = parser.parse(new Options()
                .addOption(Option
                        .builder("c")
                        .longOpt("config")
                        .hasArg()
                        .get()), new String[]{"-c", ProcessUtils.escapeCommandLine(path
                .toAbsolutePath()
                .toString())});
        TikaServerConfig config = TikaServerConfig.load(commandLine);
        assertTrue(config.isAllowPipes());
        assertTrue(config.isAllowPerRequestConfig());
    }

    @Test
    public void testStatusEndpointDoesNotRequireAllowPipes() throws Exception {
        // status is a plain opt-in endpoint: selecting it (without allowPipes) must
        // load without error, unlike the pipes/async endpoints.
        CommandLineParser parser = new DefaultParser();
        Path path = getConfigPath(getClass(), "tika-config-server-status-no-flags.json");
        CommandLine commandLine = parser.parse(new Options()
                .addOption(Option
                        .builder("c")
                        .longOpt("config")
                        .hasArg()
                        .get()), new String[]{"-c", ProcessUtils.escapeCommandLine(path
                .toAbsolutePath()
                .toString())});
        TikaServerConfig config = TikaServerConfig.load(commandLine);
        assertFalse(config.isAllowPipes());
        assertFalse(config.isAllowPerRequestConfig());
    }

    @Test
    public void testTlsConfig() throws Exception {
        Set<String> settings = new HashSet<>();
        CommandLineParser parser = new DefaultParser();
        CommandLine emptyCommandLine = parser.parse(new Options(), new String[]{});
        Path path = getConfigPath(getClass(), "tika-config-server-tls.json");

        TikaServerConfig config = TikaServerConfig.load(path, emptyCommandLine, settings);
        assertTrue(config.tlsEnabled());
        TlsConfig tlsConfig = config.getTlsConfig();
        assertFalse(tlsConfig.isClientAuthenticationRequired());
        assertEquals("myType", tlsConfig.getKeyStoreType());
        assertEquals("pass", tlsConfig.getKeyStorePassword());
        assertEquals("/something/or/other", tlsConfig.getKeyStoreFile());
        assertEquals("myType2", tlsConfig.getTrustStoreType());
        assertEquals("pass2", tlsConfig.getTrustStorePassword());
        assertEquals("/something/or/other2", tlsConfig.getTrustStoreFile());
    }

    // The four cases below exercise TLS config validation through the CommandLine-based
    // TikaServerConfig.load() overload, rather than the Path-based overload testTlsConfig()
    // above uses.

    @Test
    public void testClientAuthRequiredWithoutTrustStoreRefusesToLoad() throws Exception {
        CommandLineParser parser = new DefaultParser();
        Path path = getConfigPath(getClass(), "tika-config-server-tls-client-auth-no-truststore.json");
        CommandLine commandLine = parser.parse(new Options()
                .addOption(Option
                        .builder("c")
                        .longOpt("config")
                        .hasArg()
                        .get()), new String[]{"-c", ProcessUtils.escapeCommandLine(path
                .toAbsolutePath()
                .toString())});
        TikaConfigException ex = assertThrows(TikaConfigException.class,
                () -> TikaServerConfig.load(commandLine));
        assertContains("client authentication", ex.getMessage());
        assertContains("no trust store", ex.getMessage());
    }

    /** A tlsConfig block is TLS; it does not need the deprecated "active" flag. */
    @Test
    public void testTlsBlockWithoutActiveIsTls() throws Exception {
        Set<String> settings = new HashSet<>();
        CommandLine emptyCommandLine = new DefaultParser().parse(new Options(), new String[]{});
        Path path = getConfigPath(getClass(), "tika-config-server-tls-active-omitted.json");
        TikaServerConfig config = TikaServerConfig.load(path, emptyCommandLine, settings);
        assertTrue(config.tlsEnabled());
        assertFalse(new TikaServerConfig().tlsEnabled());
    }

    /** A configured block that claims to be off is the footgun this replaces: refuse it. */
    @Test
    public void testTlsActiveFalseRefusesToLoad() throws Exception {
        CommandLineParser parser = new DefaultParser();
        Path path = getConfigPath(getClass(), "tika-config-server-tls-active-false.json");
        CommandLine commandLine = parser.parse(new Options()
                .addOption(Option
                        .builder("c")
                        .longOpt("config")
                        .hasArg()
                        .get()), new String[]{"-c", ProcessUtils.escapeCommandLine(path
                .toAbsolutePath()
                .toString())});
        TikaConfigException ex = assertThrows(TikaConfigException.class,
                () -> TikaServerConfig.load(commandLine));
        assertContains("remove the block", ex.getMessage());
    }

    /** tls.adoc tells users to write keystore passwords as ${env:NAME}; PATH is set everywhere. */
    @Test
    public void testTlsPasswordFromEnvironment() throws Exception {
        CommandLine emptyCommandLine = new DefaultParser().parse(new Options(), new String[]{});
        Path path = getConfigPath(getClass(), "tika-config-server-tls-env.json");
        TikaServerConfig config = TikaServerConfig.load(path, emptyCommandLine, new HashSet<>());
        assertEquals(System.getenv("PATH"), config.getTlsConfig().getKeyStorePassword());
    }

    /** A 4.1 config with the removed protocol/cipher lists is refused, naming the JVM property to use. */
    @Test
    public void testRemovedTlsListsRefuseToLoad() throws Exception {
        CommandLineParser parser = new DefaultParser();
        Path path = getConfigPath(getClass(), "tika-config-server-tls-removed-keys.json");
        CommandLine commandLine = parser.parse(new Options()
                .addOption(Option
                        .builder("c")
                        .longOpt("config")
                        .hasArg()
                        .get()), new String[]{"-c", ProcessUtils.escapeCommandLine(path
                .toAbsolutePath()
                .toString())});
        TikaConfigException ex = assertThrows(TikaConfigException.class,
                () -> TikaServerConfig.load(commandLine));
        assertContains("tlsConfig.includedProtocols -> -Djdk.tls.server.protocols", ex.getMessage());
        assertContains("tlsConfig.excludedCipherSuites", ex.getMessage());
    }

    @Test
    public void testPartialTrustStoreConfigRefusesToLoad() throws Exception {
        CommandLineParser parser = new DefaultParser();
        Path path = getConfigPath(getClass(), "tika-config-server-tls-partial-truststore.json");
        CommandLine commandLine = parser.parse(new Options()
                .addOption(Option
                        .builder("c")
                        .longOpt("config")
                        .hasArg()
                        .get()), new String[]{"-c", ProcessUtils.escapeCommandLine(path
                .toAbsolutePath()
                .toString())});
        TikaConfigException ex = assertThrows(TikaConfigException.class,
                () -> TikaServerConfig.load(commandLine));
        assertContains("Partial truststore configuration", ex.getMessage());
    }

    @Test
    public void testMissingKeyStoreFileRefusesToLoad() throws Exception {
        CommandLineParser parser = new DefaultParser();
        Path path = getConfigPath(getClass(), "tika-config-server-tls-missing-keystore.json");
        CommandLine commandLine = parser.parse(new Options()
                .addOption(Option
                        .builder("c")
                        .longOpt("config")
                        .hasArg()
                        .get()), new String[]{"-c", ProcessUtils.escapeCommandLine(path
                .toAbsolutePath()
                .toString())});
        TikaConfigException ex = assertThrows(TikaConfigException.class,
                () -> TikaServerConfig.load(commandLine));
        assertContains("keyStoreFile does not exist", ex.getMessage());
    }

    @Test
    public void testClientAuthRequiredWithValidTrustStoreLoadsSuccessfully() throws Exception {
        CommandLineParser parser = new DefaultParser();
        Path path = getConfigPath(getClass(), "tika-config-server-tls-client-auth-valid.json");
        CommandLine commandLine = parser.parse(new Options()
                .addOption(Option
                        .builder("c")
                        .longOpt("config")
                        .hasArg()
                        .get()), new String[]{"-c", ProcessUtils.escapeCommandLine(path
                .toAbsolutePath()
                .toString())});
        TikaServerConfig config = TikaServerConfig.load(commandLine);
        assertTrue(config.getTlsConfig().isClientAuthenticationRequired());
    }
    private static Options metricsOptions() {
        return new Options()
                .addOption(Option.builder("c").longOpt("config").hasArg().get())
                .addOption(Option.builder("p").longOpt("port").hasArg().get())
                .addOption(Option.builder().longOpt("metricsPort").hasArg().get());
    }

    @Test
    public void testMetricsOffByDefault() throws Exception {
        TikaServerConfig config = TikaServerConfig.load(
                new DefaultParser().parse(metricsOptions(), new String[]{}));
        assertNull(config.getMetricsPort());
    }

    @Test
    public void testMetricsFromJson() throws Exception {
        Path path = getConfigPath(getClass(), "tika-config-server-metrics.json");
        TikaServerConfig config = TikaServerConfig.load(new DefaultParser().parse(metricsOptions(),
                new String[]{"-c", ProcessUtils.escapeCommandLine(path.toAbsolutePath().toString())}));
        assertEquals(9404, config.getMetricsPort());
    }

    @Test
    public void testMetricsPortFromCommandLine() throws Exception {
        TikaServerConfig config = TikaServerConfig.load(new DefaultParser().parse(metricsOptions(),
                new String[]{"-p", "9998", "--metricsPort", "9500"}));
        assertEquals(9500, config.getMetricsPort());
    }

    @ParameterizedTest
    @CsvSource({"abc, --metricsPort", "65536, 0-65535", "-1, 0-65535"})
    public void testMetricsPortRejected(String value, String expectedMessage) throws Exception {
        CommandLine commandLine = new DefaultParser().parse(metricsOptions(),
                new String[]{"--metricsPort", value});
        TikaConfigException ex = assertThrows(TikaConfigException.class,
                () -> TikaServerConfig.load(commandLine));
        assertContains(expectedMessage, ex.getMessage());
    }

    @Test
    public void testMetricsPortZeroIsEphemeral() throws Exception {
        assertEquals(0, TikaServerConfig.load(new DefaultParser().parse(metricsOptions(),
                new String[]{"--metricsPort", "0"})).getMetricsPort());
    }

    @Test
    public void testMetricsPortMustDifferFromServerPort() throws Exception {
        CommandLine commandLine = new DefaultParser().parse(metricsOptions(),
                new String[]{"-p", "9998", "--metricsPort", "9998"});
        TikaConfigException ex = assertThrows(TikaConfigException.class,
                () -> TikaServerConfig.load(commandLine));
        assertContains("metricsPort", ex.getMessage());
    }
}
