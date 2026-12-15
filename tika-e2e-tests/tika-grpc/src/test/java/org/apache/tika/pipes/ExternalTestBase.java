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
package org.apache.tika.pipes;

import java.io.BufferedReader;
import java.io.File;
import java.io.FileInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.net.ServerSocket;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.time.Duration;
import java.time.temporal.ChronoUnit;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.regex.Pattern;
import java.util.stream.Stream;
import java.util.zip.ZipEntry;
import java.util.zip.ZipInputStream;

import com.fasterxml.jackson.databind.ObjectMapper;
import io.grpc.ManagedChannel;
import io.grpc.ManagedChannelBuilder;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.TestInstance;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.testcontainers.containers.DockerComposeContainer;
import org.testcontainers.containers.output.Slf4jLogConsumer;
import org.testcontainers.containers.wait.strategy.Wait;
import org.testcontainers.junit.jupiter.Testcontainers;

import org.apache.tika.pipes.api.PipesResult;
import org.apache.tika.pipes.grpc.proto.FetchAndParseReply;
import org.apache.tika.pipes.grpc.proto.ListFetchersRequest;
import org.apache.tika.pipes.grpc.proto.TikaGrpc;

@TestInstance(TestInstance.Lifecycle.PER_CLASS)
@Testcontainers
@Tag("E2ETest")
public abstract class ExternalTestBase {
    private static final Logger LOG = LoggerFactory.getLogger(ExternalTestBase.class);
    public static final ObjectMapper OBJECT_MAPPER = new ObjectMapper();
    public static final int MAX_STARTUP_TIMEOUT = 120;
    public static final String GOV_DOCS_FOLDER = "/tika/govdocs1";
    public static final File TEST_FOLDER = new File("target", "govdocs1");
    public static final int GOV_DOCS_FROM_IDX = Integer.parseInt(System.getProperty("govdocs1.fromIndex", "1"));
    public static final int GOV_DOCS_TO_IDX = Integer.parseInt(System.getProperty("govdocs1.toIndex", "1"));
    public static final String DIGITAL_CORPORA_ZIP_FILES_URL = "https://corp.digitalcorpora.org/corpora/files/govdocs1/zipfiles";
    private static final boolean USE_LOCAL_SERVER = Boolean.parseBoolean(System.getProperty("tika.e2e.useLocalServer", "true"));
    private static final int GRPC_PORT = Integer.parseInt(System.getProperty("tika.e2e.grpcPort", "50052"));
    
    public static DockerComposeContainer<?> composeContainer;
    private static Process localGrpcProcess;

    @BeforeAll
    static void setup() throws Exception {
        loadGovdocs1();
        
        if (USE_LOCAL_SERVER) {
            startLocalGrpcServer();
        } else {
            startDockerGrpcServer();
        }
    }
    
    /**
     * The checked-in configs name the Docker image's plugins and fixtures dirs; the local server
     * gets a copy pointed at target/plugins and the fixtures folder.
     */
    public static Path localConfig(String name) throws IOException {
        Path pluginsDir = Path.of("target/plugins").toAbsolutePath();
        String json = Files.readString(Path.of("src/test/resources", name));
        String local = json.replace("/var/cache/tika/plugins",
                pluginsDir.toString().replace("\\", "\\\\"))
                .replace(GOV_DOCS_FOLDER,
                        TEST_FOLDER.getAbsolutePath().replace("\\", "\\\\"));
        Path out = Path.of("target", name).toAbsolutePath();
        Files.writeString(out, local);
        return out;
    }

    private static void startLocalGrpcServer() throws Exception {
        LOG.info("Starting local tika-grpc server using Maven exec");
        assertPortFree(GRPC_PORT);

        Path tikaGrpcDir = findTikaGrpcDirectory();
        Path configFile = localConfig("tika-config.json");
        
        if (!Files.exists(configFile)) {
            throw new IllegalStateException("Config file not found: " + configFile);
        }
        
        LOG.info("Using tika-grpc from: {}", tikaGrpcDir);
        LOG.info("Using config file: {}", configFile);
        
        String javaHome = System.getProperty("java.home");
        boolean isWindows = System.getProperty("os.name").toLowerCase(Locale.ROOT).contains("win");
        String javaCmd = javaHome + (isWindows ? "\\bin\\java.exe" : "/bin/java");
        String mvnCmd = tikaGrpcDir.getParent().resolve(isWindows ? "mvnw.cmd" : "mvnw").toString();
        
        ProcessBuilder pb = new ProcessBuilder(
            mvnCmd,
            "exec:exec",
            "-Dexec.executable=" + javaCmd,
            "-Dexec.args=" +
                "--add-opens=java.base/java.lang=ALL-UNNAMED " +
                "--add-opens=java.base/java.nio=ALL-UNNAMED " +
                "--add-opens=java.base/java.util=ALL-UNNAMED " +
                "--add-opens=java.base/java.util.concurrent=ALL-UNNAMED " +
                "-classpath %classpath " +
                "org.apache.tika.pipes.grpc.TikaGrpcServer " +
                "-c \"" + configFile + "\" " +
                "-p " + GRPC_PORT
        );
        
        pb.directory(tikaGrpcDir.toFile());
        pb.redirectErrorStream(true);
        pb.redirectOutput(ProcessBuilder.Redirect.PIPE);
        
        localGrpcProcess = pb.start();
        
        Thread logThread = new Thread(() -> {
            try (BufferedReader reader = new BufferedReader(
                    new InputStreamReader(localGrpcProcess.getInputStream(), StandardCharsets.UTF_8))) {
                String line;
                while ((line = reader.readLine()) != null) {
                    LOG.info("tika-grpc: {}", line);
                }
            } catch (IOException e) {
                LOG.error("Error reading server output", e);
            }
        });
        logThread.setDaemon(true);
        logThread.start();
        
        waitForServerReady();
        
        LOG.info("Local tika-grpc server started successfully on port {}", GRPC_PORT);
    }
    
    private static Path findTikaGrpcDirectory() {
        Path currentDir = Path.of("").toAbsolutePath();
        Path tikaRootDir = currentDir;
        
        while (tikaRootDir != null && 
               !(Files.exists(tikaRootDir.resolve("tika-grpc")) && 
                 Files.exists(tikaRootDir.resolve("tika-e2e-tests")))) {
            tikaRootDir = tikaRootDir.getParent();
        }
        
        if (tikaRootDir == null) {
            throw new IllegalStateException("Cannot find tika root directory. " +
                "Current dir: " + currentDir);
        }
        
        return tikaRootDir.resolve("tika-grpc");
    }
    
    private static void waitForServerReady() throws Exception {
        int maxAttempts = 60;
        for (int i = 0; i < maxAttempts; i++) {
            ManagedChannel testChannel = ManagedChannelBuilder
                    .forAddress("localhost", GRPC_PORT)
                    .usePlaintext()
                    .build();
            try {
                TikaGrpc.TikaBlockingStub stub = TikaGrpc.newBlockingStub(testChannel);
                stub.listFetchers(ListFetchersRequest.newBuilder().build());
                LOG.info("gRPC server is ready");
                return;
            } catch (Exception e) {
                LOG.trace("gRPC server not ready yet (attempt {}/{}): {}", i + 1, maxAttempts, e.getMessage());
            } finally {
                testChannel.shutdown();
                testChannel.awaitTermination(1, TimeUnit.SECONDS);
            }
            TimeUnit.SECONDS.sleep(1);
        }

        if (localGrpcProcess != null && localGrpcProcess.isAlive()) {
            localGrpcProcess.destroyForcibly();
        }
        throw new RuntimeException("Local gRPC server failed to start within timeout");
    }
    
    private static void startDockerGrpcServer() {
        LOG.info("Starting Docker Compose tika-grpc server");
        
        String composeFilePath = System.getProperty("tika.docker.compose.file");
        if (composeFilePath == null || composeFilePath.isBlank()) {
            throw new IllegalStateException(
                    "Docker Compose mode requires system property 'tika.docker.compose.file' " +
                    "pointing to a valid docker-compose.yml file.");
        }
        File composeFile = new File(composeFilePath);
        if (!composeFile.isFile()) {
            throw new IllegalStateException("Docker Compose file not found: " + composeFile.getAbsolutePath());
        }
        composeContainer = new DockerComposeContainer<>(composeFile)
                .withEnv("HOST_GOVDOCS1_DIR", TEST_FOLDER.getAbsolutePath())
                .withStartupTimeout(Duration.of(MAX_STARTUP_TIMEOUT, ChronoUnit.SECONDS))
                .withExposedService("tika-grpc", 50052, 
                    Wait.forLogMessage(".*Server started.*\\n", 1))
                .withLogConsumer("tika-grpc", new Slf4jLogConsumer(LOG));
        
        composeContainer.start();
        
        LOG.info("Docker Compose containers started successfully");
    }

    private static void loadGovdocs1() throws IOException, InterruptedException {
        if (Boolean.parseBoolean(System.getProperty("tika.e2e.useGovdocs", "false"))) {
            // Opt-in: download the actual GovDocs1 corpus when explicitly requested via -Dtika.e2e.useGovdocs=true.
            // Default CI runs use committed test fixtures to avoid any network dependency.
            int retries = 3;
            int attempt = 0;
            while (true) {
                try {
                    downloadAndUnzipGovdocs1(GOV_DOCS_FROM_IDX, GOV_DOCS_TO_IDX);
                    break;
                } catch (IOException e) {
                    attempt++;
                    if (attempt >= retries) {
                        throw e;
                    }
                    LOG.warn("Download attempt {} failed, retrying in 10 seconds...", attempt, e);
                    TimeUnit.SECONDS.sleep(10);
                }
            }
        } else {
            copyTestFixtures();
        }
    }

    public static void copyTestFixtures() throws IOException {
        Path targetDir = TEST_FOLDER.toPath();
        Files.createDirectories(targetDir);
        String[] fixtures = {"sample.txt", "sample.html", "sample.csv", "sample.xml"};
        for (String fixture : fixtures) {
            URL resource = ExternalTestBase.class.getClassLoader()
                    .getResource("test-fixtures/" + fixture);
            if (resource == null) {
                throw new IllegalStateException("Test fixture not found: test-fixtures/" + fixture);
            }
            try (InputStream in = resource.openStream()) {
                Files.copy(in, targetDir.resolve(fixture), StandardCopyOption.REPLACE_EXISTING);
            }
        }
        LOG.info("Copied {} test fixtures to {}", fixtures.length, targetDir);
    }

    @AfterAll
    void close() {
        if (USE_LOCAL_SERVER && localGrpcProcess != null) {
            LOG.info("Stopping local gRPC server");
            // mvn exec's java child outlives mvn and keeps the port; snapshot before it reparents
            List<ProcessHandle> children = localGrpcProcess.descendants().toList();
            localGrpcProcess.destroy();
            children.forEach(ProcessHandle::destroy);
            try {
                if (!localGrpcProcess.waitFor(10, TimeUnit.SECONDS)) {
                    localGrpcProcess.destroyForcibly();
                }
                for (ProcessHandle child : children) {
                    try {
                        child.onExit().get(10, TimeUnit.SECONDS);
                    } catch (ExecutionException | TimeoutException e) {
                        child.destroyForcibly();
                    }
                }
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                localGrpcProcess.destroyForcibly();
                children.forEach(ProcessHandle::destroyForcibly);
            }
        } else if (composeContainer != null) {
            composeContainer.close();
        }
    }

    public static void downloadAndUnzipGovdocs1(int fromIndex, int toIndex) throws IOException {
        Path targetDir = TEST_FOLDER.toPath();
        Files.createDirectories(targetDir);

        for (int i = fromIndex; i <= toIndex; i++) {
            String zipName = String.format(java.util.Locale.ROOT, "%03d.zip", i);
            String url = DIGITAL_CORPORA_ZIP_FILES_URL + "/" + zipName;
            Path zipPath = targetDir.resolve(zipName);

            if (Files.exists(zipPath)) {
                LOG.info("{} already exists, skipping download", zipName);
            } else {
                LOG.info("Downloading {} from {}...", zipName, url);
                try (InputStream in = new URL(url).openStream()) {
                    Files.copy(in, zipPath, StandardCopyOption.REPLACE_EXISTING);
                }
            }
            LOG.info("Unzipping {}...", zipName);
            try (ZipInputStream zis = new ZipInputStream(new FileInputStream(zipPath.toFile()))) {
                ZipEntry entry;
                while ((entry = zis.getNextEntry()) != null) {
                    Path outPath = targetDir.resolve(entry.getName());
                    if (entry.isDirectory()) {
                        Files.createDirectories(outPath);
                    } else {
                        Files.createDirectories(outPath.getParent());
                        try (OutputStream out = Files.newOutputStream(outPath)) {
                            zis.transferTo(out);
                        }
                    }
                    zis.closeEntry();
                }
            }
        }
        
        LOG.info("Finished downloading and extracting govdocs1 files");
    }

    /**
     * The readiness probe accepts any server on the port, so a leftover one would silently
     * answer this test's requests.
     */
    public static void assertPortFree(int port) {
        try (ServerSocket ignored = new ServerSocket(port)) {
            // free
        } catch (IOException e) {
            throw new IllegalStateException("Port " + port + " is already in use, likely a "
                    + "leftover tika-grpc server from an earlier run; stop it and rerun", e);
        }
    }

    public static boolean isSuccess(FetchAndParseReply reply) {
        return PipesResult.RESULT_STATUS.valueOf(reply.getStatus()).isSuccess();
    }

    public static void assertAllFilesFetched(Path baseDir, List<FetchAndParseReply> successes, 
                                            List<FetchAndParseReply> errors) {
        Set<String> allFetchKeys = new HashSet<>();
        for (FetchAndParseReply reply : successes) {
            allFetchKeys.add(reply.getFetchKey());
        }
        for (FetchAndParseReply reply : errors) {
            allFetchKeys.add(reply.getFetchKey());
        }
        
        Set<String> keysFromGovdocs1 = new HashSet<>();
        try (Stream<Path> paths = Files.walk(baseDir)) {
            paths.filter(Files::isRegularFile)
                    .forEach(file -> {
                        String relPath = baseDir.relativize(file).toString();
                        if (Pattern.compile("\\d{3}\\.zip").matcher(relPath).find()) {
                            return;
                        }
                        keysFromGovdocs1.add(relPath);
                    });
        } catch (IOException e) {
            throw new RuntimeException(e);
        }
        
        Assertions.assertNotEquals(0, successes.size(), "Should have some successful fetches");
        LOG.info("Processed {} files: {} successes, {} errors", allFetchKeys.size(), successes.size(), errors.size());
        Assertions.assertEquals(keysFromGovdocs1, allFetchKeys, () -> {
            Set<String> missing = new HashSet<>(keysFromGovdocs1);
            missing.removeAll(allFetchKeys);
            return "Missing fetch keys: " + missing;
        });
    }

    public static ManagedChannel getManagedChannel() {
        if (USE_LOCAL_SERVER) {
            return ManagedChannelBuilder
                    .forAddress("localhost", GRPC_PORT)
                    .usePlaintext()
                    .maxInboundMessageSize(160 * 1024 * 1024)
                    .build();
        } else {
            return ManagedChannelBuilder
                    .forAddress(composeContainer.getServiceHost("tika-grpc", 50052),
                               composeContainer.getServicePort("tika-grpc", 50052))
                    .usePlaintext()
                    .maxInboundMessageSize(160 * 1024 * 1024)
                    .build();
        }
    }
}
