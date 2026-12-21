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
package org.apache.tika.server.standard;

import static java.nio.charset.StandardCharsets.UTF_8;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

import java.awt.image.BufferedImage;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.URLEncoder;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Random;
import javax.imageio.ImageIO;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import jakarta.ws.rs.core.Response;
import org.apache.cxf.jaxrs.JAXRSServerFactoryBean;
import org.apache.cxf.jaxrs.client.WebClient;
import org.apache.cxf.jaxrs.lifecycle.SingletonResourceProvider;
import org.apache.pdfbox.pdmodel.PDDocument;
import org.apache.pdfbox.pdmodel.PDPage;
import org.apache.pdfbox.pdmodel.PDPageContentStream;
import org.apache.pdfbox.pdmodel.common.PDRectangle;
import org.apache.pdfbox.pdmodel.font.PDType1Font;
import org.apache.pdfbox.pdmodel.font.Standard14Fonts;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import org.apache.tika.exception.TikaConfigException;
import org.apache.tika.parser.ParseContext;
import org.apache.tika.serialization.config.JsonConfigHelper;
import org.apache.tika.server.core.CXFTestBase;
import org.apache.tika.server.core.TikaServerConfig;
import org.apache.tika.server.core.resource.ChunkResource;
import org.apache.tika.server.core.resource.TikaResource;
import org.apache.tika.utils.ProcessUtils;

/** /chunk on a server with no engines and no inference bindings. */
public class ChunkResourceTest extends CXFTestBase {

    private static final ObjectMapper MAPPER = new ObjectMapper();
    private static final String CHUNK = "/chunk";

    @Override
    protected void setUpResources(JAXRSServerFactoryBean sf) {
        sf.setResourceClasses(ChunkResource.class);
        sf.setResourceProvider(ChunkResource.class, new SingletonResourceProvider(
                new ChunkResource(tikaResource, new TikaServerConfig())));
    }

    @Override
    protected void setUpProviders(JAXRSServerFactoryBean sf) {
        sf.setProviders(new ArrayList<>());
    }

    @Override
    protected Path getUnpackEmitterBasePath() throws IOException {
        return sharedUnpackDir();
    }

    @Override
    protected InputStream getPipesConfigInputStream() throws IOException {
        Map<String, Object> replacements = new HashMap<>();
        replacements.put("UNPACK_EMITTER_BASE_PATH", sharedUnpackDir().toAbsolutePath().toString());
        replacements.put("PLUGINS_PATHS",
                Paths.get("target/plugins").toAbsolutePath().toString().replace("\\", "/"));
        replacements.put("TIMEOUT_MILLIS", 60000L);
        JsonNode config = JsonConfigHelper.loadFromResource("/configs/cxf-unpack-test-template.json",
                CXFTestBase.class, replacements);
        return new ByteArrayInputStream(MAPPER.writeValueAsString(config).getBytes(UTF_8));
    }

    private static JsonNode read(Response response) throws IOException {
        byte[] body = ((InputStream) response.getEntity()).readAllBytes();
        assertEquals(200, response.getStatus(), new String(body, UTF_8));
        return MAPPER.readTree(body);
    }

    private JsonNode put(String query, byte[] body) throws IOException {
        return read(WebClient.create(endPoint + CHUNK + "?" + query).put(body));
    }

    /** Every chunk of the document, a window at a time; the next window by key, or by sending the file again. */
    private List<JsonNode> walk(String query, byte[] body, boolean byKey) throws IOException {
        List<JsonNode> chunks = new ArrayList<>();
        JsonNode page = put(query, body);
        for (int i = 0; i < 10_000; i++) {
            page.get("chunks").forEach(chunks::add);
            if (!page.has("_next")) {
                return chunks;
            }
            assertFalse(page.get("chunks").isEmpty(), "a window before the last holds a chunk");
            String next = "next=" + URLEncoder.encode(page.get("_next").asText(), UTF_8);
            String size = query.replaceAll(".*(maxBytes=\\d+).*", "$1");
            page = byKey
                    ? read(WebClient.create(endPoint + CHUNK + "?" + size + "&" + next + "&key="
                            + page.get("_key").asText()).get())
                    : put(size + "&" + next, body);
        }
        throw new AssertionError("no end to the windows");
    }

    private static byte[] text(long seed, int sentences) {
        Random random = new Random(seed);
        StringBuilder sb = new StringBuilder();
        for (int s = 0; s < sentences; s++) {
            int words = 5 + random.nextInt(20);
            for (int w = 0; w < words; w++) {
                sb.append((char) ('a' + random.nextInt(26))).append("ord").append(random.nextInt(1000))
                        .append(w == words - 1 ? ". " : " ");
            }
            if (s % 7 == 6) {
                sb.append("\n\n");
            }
        }
        return sb.toString().getBytes(UTF_8);
    }

    @Test
    public void testTextWindowsAreTheWholeListInOrder() throws Exception {
        byte[] body = text(42, 400);
        String settings = "inputs=text&maxChunkWords=60&overlapWords=10";
        List<JsonNode> whole = walk(settings + "&maxBytes=10000000", body, false);
        assertTrue(whole.size() > 20, "chunks: " + whole.size());
        for (JsonNode chunk : whole) {
            assertEquals("text", chunk.get("producer").asText());
            assertEquals("text", chunk.get("modality").asText());
            assertTrue(chunk.get("text").asText().length() > 0);
            assertNotNull(chunk.get("locators").get("text"));
        }
        for (int maxBytes : new int[]{1, 700, 5000}) {
            assertEquals(whole, walk(settings + "&maxBytes=" + maxBytes, body, false),
                    "resending the file, maxBytes=" + maxBytes);
            assertEquals(whole, walk(settings + "&maxBytes=" + maxBytes, body, true),
                    "by key, maxBytes=" + maxBytes);
        }
    }

    @Test
    public void testWindowHoldsWholeChunksUnderTheLimit() throws Exception {
        JsonNode page = put("inputs=text&maxChunkWords=60&maxBytes=2000", text(7, 400));
        long bytes = 0;
        for (JsonNode chunk : page.get("chunks")) {
            bytes += chunk.get("text").asText().getBytes(UTF_8).length;
        }
        assertTrue(page.get("chunks").size() > 1);
        assertTrue(bytes <= 2000, "payload " + bytes);
        assertFalse(page.get("oversized").asBoolean());
        assertNotNull(page.get("_next"));
        assertNotNull(page.get("_key"));

        JsonNode one = put("inputs=text&maxChunkWords=60&maxBytes=1", text(7, 400));
        assertEquals(1, one.get("chunks").size());
        assertTrue(one.get("oversized").asBoolean());
    }

    @Test
    public void testPdfPages() throws Exception {
        byte[] pdf = pdf(3);
        List<JsonNode> pages = walk("inputs=pages&dpi=20&maxBytes=1", pdf, true);
        assertEquals(3, pages.size());
        for (int i = 0; i < 3; i++) {
            JsonNode chunk = pages.get(i);
            assertEquals("pages", chunk.get("producer").asText());
            assertEquals("image/png", chunk.get("mime_type").asText());
            assertEquals(i + 1, chunk.get("locators").get("paginated").get(0).get("page").asInt());
            byte[] png = chunk.get("bytes").binaryValue();
            assertEquals(chunk.get("size").asLong(), png.length);
            BufferedImage image = ImageIO.read(new ByteArrayInputStream(png));
            // letter at 20 dpi
            assertEquals(170, image.getWidth());
        }
        assertEquals(pages, walk("inputs=pages&dpi=20&maxBytes=100000000", pdf, false));
    }

    @Test
    public void testDefaultInputsOfAPdfAreItsTextThenItsPages() throws Exception {
        List<JsonNode> chunks = walk("dpi=20&maxBytes=100000000", pdf(2), false);
        List<String> producers = new ArrayList<>();
        chunks.forEach(c -> producers.add(c.get("producer").asText()));
        assertEquals(List.of("text", "text", "pages", "pages"), producers, "a text chunk per page, then the renders");
    }

    @Test
    public void testInlineImagesButNotAttachments() throws Exception {
        byte[] docx;
        try (InputStream is = getClass().getResourceAsStream("/test-documents/2pic.docx")) {
            docx = is.readAllBytes();
        }
        List<JsonNode> images = walk("inputs=images&maxBytes=1", docx, true);
        assertEquals(2, images.size());
        for (JsonNode chunk : images) {
            assertTrue(chunk.get("mime_type").asText().startsWith("image/"));
            assertNotNull(chunk.get("locators").get("embedded"));
            assertNotNull(ImageIO.read(new ByteArrayInputStream(chunk.get("bytes").binaryValue())));
        }

        byte[] container;
        try (InputStream is = getClass().getResourceAsStream("/test-documents/test_recursive_embedded.docx")) {
            container = is.readAllBytes();
        }
        for (JsonNode chunk : walk("inputs=text&maxBytes=100000000", container, false)) {
            assertNull(chunk.get("locators").get("embedded"), "an attachment's text: " + chunk);
        }
    }

    /** An mp4 with sound: its audio cells, then its video cells, cut by ffmpeg only as asked for. */
    @Test
    public void testAudioThenVideoSegments(@TempDir Path tmp) throws Exception {
        Path mp4 = tmp.resolve("clip.mp4");
        int exit;
        try {
            exit = ProcessUtils.execute(new ProcessBuilder("ffmpeg", "-loglevel", "error", "-y",
                    "-f", "lavfi", "-i", "testsrc=duration=12:size=160x120:rate=10",
                    "-f", "lavfi", "-i", "sine=frequency=440:duration=12",
                    "-c:v", "libx264", "-pix_fmt", "yuv420p", "-c:a", "aac", "-shortest",
                    mp4.toString()), 60_000, 10_000, 10_000).getExitValue();
        } catch (IOException e) {
            exit = -1;
        }
        assumeTrue(exit == 0, "ffmpeg not on the PATH, or without libx264/aac");
        byte[] body = Files.readAllBytes(mp4);

        String settings = "inputs=audio,video&segmentSeconds=5&segmentOverlap=1";
        List<JsonNode> cells = walk(settings + "&maxBytes=1", body, true);
        List<String> seen = new ArrayList<>();
        for (JsonNode chunk : cells) {
            seen.add(chunk.get("producer").asText() + " " + chunk.get("correlator").asText() + " "
                    + chunk.get("mime_type").asText());
            assertEquals(chunk.get("size").asLong(), chunk.get("bytes").binaryValue().length);
            assertTrue(chunk.get("size").asLong() > 100, "a real segment: " + chunk.get("size"));
        }
        assertEquals(List.of(
                "audio t:0-5000 audio/ogg", "audio t:4000-9000 audio/ogg", "audio t:8000-12000 audio/ogg",
                "video t:0-5000 video/mp4", "video t:4000-9000 video/mp4", "video t:8000-12000 video/mp4"),
                seen);

        List<String> resent = new ArrayList<>();
        for (JsonNode chunk : walk(settings + "&maxBytes=100000000", body, false)) {
            resent.add(chunk.get("producer").asText() + " " + chunk.get("correlator").asText() + " "
                    + chunk.get("mime_type").asText());
        }
        assertEquals(seen, resent);

        // nothing but audio and video in a clip's default inputs, and no error from the rest
        JsonNode all = put("maxBytes=100000000", body);
        assertEquals("audio", all.get("chunks").get(0).get("producer").asText(), all.toString().substring(0, 300));
    }

    /** No request may set the window itself: it would redirect a parse's output. */
    @Test
    public void testWindowIsNotAParseContextEntry() {
        assertThrows(TikaConfigException.class, () -> TikaResource.mergeParseContextFromConfig(
                "{\"parse-context\": {\"chunk-window\": {\"input\": \"TEXT\"}}}", new ParseContext()));
    }

    @Test
    public void testRefusals() throws Exception {
        byte[] body = text(3, 200);
        JsonNode page = put("inputs=text&maxChunkWords=60&maxBytes=500", body);
        String next = "next=" + URLEncoder.encode(page.get("_next").asText(), UTF_8);

        assertEquals(400, WebClient.create(endPoint + CHUNK + "?" + next).put(text(4, 10)).getStatus(),
                "another file");
        assertEquals(400, WebClient.create(endPoint + CHUNK + "?next=bm9wZQ").put(body).getStatus());
        assertEquals(400, WebClient.create(endPoint + CHUNK + "?inputs=words").put(body).getStatus());
        assertEquals(400, WebClient.create(endPoint + CHUNK + "?maxBytes=0").put(body).getStatus());
        assertEquals(404, WebClient.create(endPoint + CHUNK + "?" + next + "&key=nope").get().getStatus());

        String key = page.get("_key").asText();
        assertEquals(204, WebClient.create(endPoint + CHUNK + "?key=" + key).delete().getStatus());
        assertEquals(404, WebClient.create(endPoint + CHUNK + "?" + next + "&key=" + key).get().getStatus());
    }

    private static byte[] pdf(int pages) throws IOException {
        ByteArrayOutputStream bos = new ByteArrayOutputStream();
        try (PDDocument doc = new PDDocument()) {
            for (int i = 1; i <= pages; i++) {
                PDPage page = new PDPage(PDRectangle.LETTER);
                doc.addPage(page);
                try (PDPageContentStream cs = new PDPageContentStream(doc, page)) {
                    cs.beginText();
                    cs.setFont(new PDType1Font(Standard14Fonts.FontName.HELVETICA), 24);
                    cs.newLineAtOffset(72, 700);
                    cs.showText("page " + i + " of the chunked document");
                    cs.endText();
                }
            }
            doc.save(bos);
        }
        return bos.toByteArray();
    }
}
