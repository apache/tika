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

import java.awt.image.BufferedImage;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.Map;
import javax.imageio.ImageIO;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import jakarta.ws.rs.core.Response;
import org.apache.cxf.jaxrs.JAXRSServerFactoryBean;
import org.apache.cxf.jaxrs.client.WebClient;
import org.apache.cxf.jaxrs.lifecycle.SingletonResourceProvider;
import org.apache.pdfbox.pdmodel.PDDocument;
import org.apache.pdfbox.pdmodel.PDPage;
import org.apache.pdfbox.pdmodel.common.PDRectangle;
import org.junit.jupiter.api.Test;

import org.apache.tika.exception.TikaConfigException;
import org.apache.tika.serialization.config.JsonConfigHelper;
import org.apache.tika.server.core.CXFTestBase;
import org.apache.tika.server.core.TikaServerConfig;
import org.apache.tika.server.core.resource.ChunkResource;

/**
 * /chunk on a server whose own config sets what a window sets: the PDF parser's pages, a
 * render limit, and an inference selection. The window still gets its pages, and no more
 * resolution than the operator allows.
 */
public class ChunkResourceOperatorConfigTest extends CXFTestBase {

    private static final ObjectMapper MAPPER = new ObjectMapper();

    @Override
    protected void setUpResources(JAXRSServerFactoryBean sf) {
        sf.setResourceClasses(ChunkResource.class);
        try {
            sf.setResourceProvider(ChunkResource.class, new SingletonResourceProvider(
                    new ChunkResource(tikaResource, new TikaServerConfig())));
        } catch (TikaConfigException e) {
            throw new IllegalStateException(e);
        }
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
        // the worker's config is this one: the operator's settings go here
        ObjectNode root = (ObjectNode) config;
        root.set("parsers", MAPPER.readTree("""
                [ { "default-parser": {} },
                  { "pdf-parser": { "pages": { "inference": ["TEXT"], "text": "EXTRACT",
                                               "render": { "dpi": 50 } } } } ]
                """));
        ((ObjectNode) root.get("parse-context")).set("inference",
                MAPPER.readTree("{ \"enabled\": false }"));
        // a default for every request, with a setting only an operator may give
        ((ObjectNode) root.get("parse-context")).set("pdf-parser", MAPPER.readTree(
                "{ \"maxMainMemoryBytes\": 100000000, \"pages\": { \"render\": { \"dpi\": 40 } } }"));
        return new ByteArrayInputStream(MAPPER.writeValueAsString(config).getBytes(UTF_8));
    }

    private int pageWidth(String query) throws IOException {
        ByteArrayOutputStream pdf = new ByteArrayOutputStream();
        try (PDDocument doc = new PDDocument()) {
            doc.addPage(new PDPage(PDRectangle.LETTER));
            doc.save(pdf);
        }
        Response response = WebClient.create(endPoint + "/chunk?inputs=pages" + query).put(pdf.toByteArray());
        byte[] body = ((InputStream) response.getEntity()).readAllBytes();
        assertEquals(200, response.getStatus(), new String(body, UTF_8));
        JsonNode chunks = MAPPER.readTree(body).get("chunks");
        assertEquals(1, chunks.size(), "the operator's pages.inference and inference selection "
                + "do not undo a pages window: " + new String(body, UTF_8));
        BufferedImage image = ImageIO.read(new ByteArrayInputStream(chunks.get(0).get("bytes").binaryValue()));
        return image.getWidth();
    }

    @Test
    public void testWindowGetsItsPagesWithinTheOperatorsRender() throws Exception {
        // letter is 612 pt wide: 612 * 40 / 72; the parse-context default goes over the parser's 50
        assertEquals(340, pageWidth(""), "the operator's 40 dpi");
        assertEquals(170, pageWidth("&dpi=20"), "a request may ask for less");
        assertEquals(340, pageWidth("&dpi=100"), "and not for more");
    }
}
