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
import java.util.Set;
import java.util.stream.Collectors;
import javax.imageio.ImageIO;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import jakarta.ws.rs.core.Response;
import org.apache.cxf.jaxrs.JAXRSServerFactoryBean;
import org.apache.cxf.jaxrs.client.WebClient;
import org.apache.cxf.jaxrs.ext.multipart.Attachment;
import org.apache.cxf.jaxrs.ext.multipart.ContentDisposition;
import org.apache.cxf.jaxrs.ext.multipart.MultipartBody;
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
import org.apache.tika.server.core.resource.RecursiveMetadataResource;
import org.apache.tika.server.core.resource.TikaResource;
import org.apache.tika.server.core.writer.MetadataListMessageBodyWriter;
import org.apache.tika.utils.ProcessUtils;

/** /chunk on a server with no engines and no inference bindings. */
public class ChunkResourceTest extends CXFTestBase {

    private static final ObjectMapper MAPPER = new ObjectMapper();
    private static final String CHUNK = "/chunk";

    @Override
    protected void setUpResources(JAXRSServerFactoryBean sf) {
        sf.setResourceClasses(ChunkResource.class, RecursiveMetadataResource.class);
        try {
            sf.setResourceProvider(ChunkResource.class, new SingletonResourceProvider(
                    new ChunkResource(tikaResource, new TikaServerConfig())));
        } catch (TikaConfigException e) {
            throw new IllegalStateException(e);
        }
        sf.setResourceProvider(RecursiveMetadataResource.class,
                new SingletonResourceProvider(new RecursiveMetadataResource(tikaResource)));
    }

    @Override
    protected void setUpProviders(JAXRSServerFactoryBean sf) {
        sf.setProviders(List.of(new MetadataListMessageBodyWriter()));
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
            // no window is empty, the last included, unless the document has nothing at all
            assertTrue(!page.get("chunks").isEmpty() || (i == 0 && !page.has("next")), "window " + i);
            if (!page.has("next")) {
                assertFalse(page.has("key"), "nothing is kept once there is nothing to fetch");
                assertNumbered(chunks);
                return chunks;
            }
            String next = "next=" + URLEncoder.encode(page.get("next").asText(), UTF_8);
            String size = query.replaceAll(".*(maxBytes=\\d+).*", "$1");
            page = byKey
                    ? read(WebClient.create(endPoint + CHUNK + "?" + size + "&" + next + "&key="
                            + page.get("key").asText()).get())
                    : put(size + "&" + next, body);
        }
        throw new AssertionError("no end to the windows");
    }

    /** Each input's chunks are numbered from 0 with none missing or repeated. */
    private static void assertNumbered(List<JsonNode> chunks) {
        Map<String, Integer> expected = new HashMap<>();
        for (JsonNode chunk : chunks) {
            String producer = chunk.get("producer").asText();
            assertEquals(expected.getOrDefault(producer, 0), chunk.get("index").asInt(), producer);
            expected.merge(producer, 1, (a, b) -> a + 1);
        }
    }

    private byte[] resource(String name) throws IOException {
        try (InputStream is = getClass().getResourceAsStream("/test-documents/" + name)) {
            return is.readAllBytes();
        }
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
        assertNotNull(page.get("next"));
        assertNotNull(page.get("key"));

        JsonNode one = put("inputs=text&maxChunkWords=60&maxBytes=1", text(7, 400));
        assertEquals(1, one.get("chunks").size(), "a chunk over the limit comes alone");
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

    /**
     * No document is parsed for its text: the caller extracts, and sends the markdown, which is
     * chunked as it was sent. From this server's own tk:content that is a chunk per page, with
     * the page said, and every chunk is a span of what was sent.
     */
    @Test
    public void testMarkdownIsChunkedAsSent() throws Exception {
        Response rmeta = WebClient.create(endPoint + "/rmeta").accept("application/json").put(pdf(3));
        String markdown = MAPPER.readTree(((InputStream) rmeta.getEntity()).readAllBytes())
                .get(0).get("tk:content").asText();
        assertTrue(markdown.contains("<!-- page 2 -->"), markdown);

        List<JsonNode> chunks = walk("inputs=text&maxBytes=1", markdown.getBytes(UTF_8), true);
        assertEquals(3, chunks.size());
        for (int i = 0; i < 3; i++) {
            JsonNode chunk = chunks.get(i);
            assertEquals(i + 1, chunk.get("locators").get("paginated").get(0).get("page").asInt());
            JsonNode span = chunk.get("locators").get("text").get(0);
            // the span takes in the page's marker; the chunk's text does not repeat it
            assertTrue(markdown.substring(span.get("start_offset").asInt(), span.get("end_offset").asInt())
                    .contains(chunk.get("text").asText().strip()), chunk.toString());
            assertTrue(chunk.get("text").asText().contains("page " + (i + 1) + " of the chunked"));
        }

        String marked = "# One & only\n\nA *starred* line with <b>a tag</b> and a \\ backslash.\n";
        String text = put("inputs=text", marked.getBytes(UTF_8)).get("chunks").get(0).get("text").asText();
        assertEquals(marked.strip(), text.strip(), "not escaped, not rewritten");
    }

    /** format=text: what Markdown would cut at, keep whole or read as a page is only text. */
    @Test
    public void testPlainTextIsNotReadAsMarkdown() throws Exception {
        String text = "# not a heading\n\nalpha\n\n<!-- page 2 -->\n\n# nor this\n\nbeta";
        JsonNode plain = put("inputs=text&format=text", text.getBytes(UTF_8));
        assertEquals(1, plain.get("chunks").size(), plain.toString());
        JsonNode chunk = plain.get("chunks").get(0);
        assertEquals(text, chunk.get("text").asText(), "the marker is text, and sent");
        assertFalse(chunk.get("locators").has("paginated"), chunk.toString());
        assertEquals(2, put("inputs=text", text.getBytes(UTF_8)).get("chunks").size(),
                "as Markdown, the default: a chunk a heading");

        // the format rides in next
        StringBuilder log = new StringBuilder();
        for (int i = 0; i < 40; i++) {
            log.append("# line ").append(i).append(" | ").append("word ".repeat(20)).append("```\n\n");
        }
        List<JsonNode> chunks = walk("inputs=text&format=text&maxChunkWords=60&overlapWords=0&maxBytes=1",
                log.toString().getBytes(UTF_8), true);
        assertTrue(chunks.size() >= 12 && chunks.size() <= 22, String.valueOf(chunks.size()));
        for (JsonNode c : chunks) {
            JsonNode span = c.get("locators").get("text").get(0);
            assertEquals(log.substring(span.get("start_offset").asInt(), span.get("end_offset").asInt()),
                    c.get("text").asText(), "no fence added, nothing left out");
        }
        assertEquals(400, WebClient.create(endPoint + "/chunk?inputs=text&format=html")
                .put("x".getBytes(UTF_8)).getStatus());
    }

    /** The request says what the upload is; an upload that is something else is refused, not guessed at. */
    @Test
    public void testUploadIsWhatInputsSays() throws Exception {
        byte[] markdown = text(3, 20);
        for (String[] wrong : new String[][]{{"", "inputs"}, {"maxBytes=1000", "inputs"},
            {"inputs=pages", "PDF"}, {"inputs=audio", "audio or video"},
            {"inputs=audio,video", "audio or video"}}) {
            Response response = WebClient.create(endPoint + CHUNK + "?" + wrong[0]).put(markdown);
            String message = new String(((InputStream) response.getEntity()).readAllBytes(), UTF_8);
            assertEquals(400, response.getStatus(), wrong[0] + " " + message);
            assertTrue(message.contains(wrong[1]), message);
        }
        for (byte[] notMarkdown : new byte[][]{pdf(1), resource("2pic.docx"), {(byte) 0xC3, (byte) 0x28}}) {
            Response response = WebClient.create(endPoint + CHUNK + "?inputs=text").put(notMarkdown);
            String message = new String(((InputStream) response.getEntity()).readAllBytes(), UTF_8);
            assertEquals(400, response.getStatus(), message);
            assertTrue(message.contains("UTF-8"), message);
        }
        Response docx = WebClient.create(endPoint + CHUNK + "?inputs=pages").put(resource("2pic.docx"));
        assertEquals(400, docx.getStatus());
        ((InputStream) docx.getEntity()).readAllBytes();
        // and nothing inside a document is opened: a PDF is its pages, whatever it carries
        assertEquals(0, put("inputs=text", new byte[0]).get("chunks").size());
    }

    /**
     * A document that does not parse is answered as /rmeta answers it: 200, with the exception
     * said, and nothing more to fetch.
     */
    @Test
    public void testDocumentThatDoesNotParseSaysSoIn200() throws Exception {
        byte[] encrypted = resource("testPassword4Spaces.pdf");
        Response rmeta = WebClient.create(endPoint + "/rmeta").accept("application/json").put(encrypted);
        assertEquals(200, rmeta.getStatus());
        ((InputStream) rmeta.getEntity()).readAllBytes();
        for (String query : new String[]{"inputs=pages", "inputs=pages&maxBytes=1000"}) {
            JsonNode page = put(query, encrypted);
            assertTrue(page.get("chunks").isEmpty(), query);
            assertFalse(page.has("next"), query + ": a pointer into a document that gave nothing");
            assertFalse(page.has("key"), query);
            String warnings = page.get("warnings").toString();
            assertTrue(warnings.contains("parse exception") && warnings.contains("EncryptedDocumentException"),
                    warnings);
            assertFalse(warnings.contains("tika-chunk-"), "the spool file's name: " + warnings);
        }
    }

    /**
     * Settings a first request's checks cannot judge alone are refused by the worker, which
     * answers and lives: the next request is served by the same fork.
     */
    @Test
    public void testSettingsTheWorkerRefusesAre400() throws Exception {
        Set<Long> before = forks();
        // against the configured media overlap of 5 s
        for (String query : new String[]{"inputs=audio&segmentSeconds=5", "inputs=video&segmentSeconds=1",
            "inputs=audio&segmentOverlap=30"}) {
            Response response = WebClient.create(endPoint + CHUNK + "?" + query).put(text(2, 5));
            String body = new String(((InputStream) response.getEntity()).readAllBytes(), UTF_8);
            assertEquals(400, response.getStatus(), query + " " + body);
            assertTrue(body.contains("overlap"), body);
            assertFalse(body.contains("\tat "), "a stack trace: " + body);
        }
        assertEquals(1, put("inputs=text", text(2, 5)).get("chunks").size());
        assertTrue(forks().containsAll(before), "a worker was restarted");
    }

    /** The forks alive after a request has made sure there is one. */
    private Set<Long> forks() throws IOException {
        Response response = WebClient.create(endPoint + "/rmeta").accept("application/json")
                .put("fork probe".getBytes(UTF_8));
        ((InputStream) response.getEntity()).readAllBytes();
        return ProcessHandle.current().descendants().filter(ProcessHandle::isAlive)
                .map(ProcessHandle::pid).collect(Collectors.toSet());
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
        String next = "next=" + URLEncoder.encode(page.get("next").asText(), UTF_8);

        for (String query : new String[]{
            next + "&x=1",                                  // another file is tried below
            "next=bm9wZQ", "inputs=words", "maxBytes=0", "input=text",
            "maxChunkWords=10&overlapWords=10", "overlapWords=500",
            "segmentSeconds=5&segmentOverlap=5", next + "&maxChunkWords=10", "key=abc"}) {
            Response response = WebClient.create(endPoint + CHUNK + "?" + query).put(body);
            String message = new String(((InputStream) response.getEntity()).readAllBytes(), UTF_8);
            assertEquals(400, response.getStatus(), query + " " + message);
            assertFalse(message.isBlank(), query);
        }
        assertEquals(400, WebClient.create(endPoint + CHUNK + "?" + next).put(text(4, 10)).getStatus(),
                "another file");

        Response unknown = WebClient.create(endPoint + CHUNK + "?" + next + "&key=nope").get();
        assertEquals(404, unknown.getStatus());
        assertTrue(new String(((InputStream) unknown.getEntity()).readAllBytes(), UTF_8)
                .contains("send the file again"), "a 404 that says what to do");

        String key = page.get("key").asText();
        assertEquals(400, WebClient.create(endPoint + CHUNK + "?key=" + key + "&x=1").delete().getStatus());
        assertEquals(400, WebClient.create(endPoint + CHUNK).delete().getStatus());
        assertEquals(204, WebClient.create(endPoint + CHUNK + "?key=" + key).delete().getStatus());
        assertEquals(404, WebClient.create(endPoint + CHUNK + "?" + next + "&key=" + key).get().getStatus());

        // keep=false: the upload goes with the request, so there is no key to come back with
        JsonNode unkept = put("inputs=text&maxChunkWords=60&maxBytes=500&keep=false", body);
        assertNotNull(unkept.get("next"));
        assertFalse(unkept.has("key"));
    }

    /** The form endpoint is the PUT with the file in a part, and takes no other part. */
    @Test
    public void testForm() throws Exception {
        byte[] body = text(5, 40);
        JsonNode form = read(WebClient.create(endPoint + CHUNK + "/form?inputs=text&keep=false")
                .type("multipart/form-data").post(new MultipartBody(List.of(file(body)))));
        assertEquals(put("inputs=text&keep=false", body).get("chunks"), form.get("chunks"));

        Attachment config = new Attachment("config", "application/json",
                new ByteArrayInputStream("{}".getBytes(UTF_8)));
        Attachment other = new Attachment("upload", new ByteArrayInputStream(body),
                new ContentDisposition("form-data; name=\"upload\"; filename=\"a.txt\""));
        for (List<Attachment> parts : List.of(List.of(file(body), config), List.of(other))) {
            Response refused = WebClient.create(endPoint + CHUNK + "/form?inputs=text&keep=false")
                    .type("multipart/form-data").post(new MultipartBody(parts));
            String message = new String(((InputStream) refused.getEntity()).readAllBytes(), UTF_8);
            assertEquals(400, refused.getStatus(), message);
            assertTrue(message.contains("named file"), message);
        }
    }

    private static Attachment file(byte[] body) {
        return new Attachment("file", new ByteArrayInputStream(body),
                new ContentDisposition("form-data; name=\"file\"; filename=\"a.txt\""));
    }

    /** The caller's file name is a detection hint; it is not written into what goes back. */
    @Test
    public void testFileNameIsNotEchoed() throws Exception {
        for (String name : new String[]{"$0", "a$1.pdf", "odd\\"}) {
            Response response = WebClient.create(endPoint + CHUNK + "?inputs=pages")
                    .header("Content-Disposition", "attachment; filename=\"" + name + "\"")
                    .put(resource("testPassword4Spaces.pdf"));
            String body = new String(((InputStream) response.getEntity()).readAllBytes(), UTF_8);
            assertEquals(200, response.getStatus(), name + " " + body);
            assertFalse(body.contains("tika-chunk-"), body);
        }
    }

    /** Requests that are refused, or that end a walk, leave no upload behind. */
    @Test
    public void testNothingIsLeftBehind() throws Exception {
        Path uploads = tikaResource.getPipesParsingHelper().getInputTempDirectory();
        long uploaded = chunkFiles(uploads);
        long emitted = chunkFiles(sharedUnpackDir());
        byte[] body = text(5, 200);
        WebClient.create(endPoint + CHUNK + "?inputs=text&maxBytes=0").put(body).close();
        WebClient.create(endPoint + CHUNK + "?inputs=text&overlapWords=500").put(body).close();
        WebClient.create(endPoint + CHUNK + "?inputs=audio&segmentSeconds=5").put(body).close();
        WebClient.create(endPoint + CHUNK + "?inputs=audio").put(body).close();
        WebClient.create(endPoint + CHUNK + "?inputs=text").put(pdf(1)).close();
        WebClient.create(endPoint + CHUNK + "?inputs=pages").put(resource("testPassword4Spaces.pdf")).close();
        walk("inputs=text&maxChunkWords=60&maxBytes=700", body, true);
        // a caller that will send the file each time says so on the first request
        walk("inputs=text&maxChunkWords=60&maxBytes=700&keep=false", body, false);
        walk("inputs=pages&dpi=20&maxBytes=1", pdf(2), true);
        assertEquals(emitted, chunkFiles(sharedUnpackDir()), "window files");
        assertEquals(uploaded, chunkFiles(uploads), "uploads");
    }

    private static long chunkFiles(Path dir) throws IOException {
        try (java.util.stream.Stream<Path> files = Files.list(dir)) {
            return files.filter(f -> f.getFileName().toString().contains("chunk")).count();
        }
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
