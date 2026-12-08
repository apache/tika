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
package org.apache.tika.config.loader;

import java.io.IOException;
import java.io.InputStream;
import java.nio.ByteBuffer;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.InvalidPathException;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.Iterator;
import java.util.Map;
import java.util.function.Function;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.fasterxml.jackson.databind.node.TextNode;

import org.apache.tika.exception.TikaConfigException;

/**
 * Resolves {@code ${env:NAME}} inside the string values of a startup config to the
 * environment variable's value, and {@code ${file:/absolute/path}} to the file's content
 * (UTF-8, trailing line breaks removed), in place. Only those exact forms are touched:
 * {@code ${NAME}}, {@code $NAME} and everything else stay literal. A reference to an unset
 * variable, or to a file that is not absolute, is over {@value #MAX_FILE_BYTES} bytes or
 * cannot be read as UTF-8, fails the load, naming the variable or file and the JSON path but
 * never a value. Applied by {@link TikaJsonConfig#load} only, never to JSON a request supplies.
 *
 * @since Apache Tika 4.1
 */
final class EnvInterpolator {

    static final Pattern REFERENCE =
            Pattern.compile("\\$\\{(?:env:([A-Za-z_][A-Za-z0-9_]*)|file:([^}]+))}");

    /** A secret, not a document. */
    static final int MAX_FILE_BYTES = 1024 * 1024;

    private EnvInterpolator() {
    }

    static void resolve(JsonNode root, Function<String, String> env) throws TikaConfigException {
        resolve(root, env, "");
    }

    private static void resolve(JsonNode node, Function<String, String> env, String path)
            throws TikaConfigException {
        if (node instanceof ObjectNode) {
            ObjectNode object = (ObjectNode) node;
            Iterator<Map.Entry<String, JsonNode>> fields = object.fields();
            while (fields.hasNext()) {
                Map.Entry<String, JsonNode> field = fields.next();
                String childPath = path + "/" + field.getKey();
                if (field.getValue().isTextual()) {
                    field.setValue(resolveText(field.getValue().textValue(), env, childPath));
                } else {
                    resolve(field.getValue(), env, childPath);
                }
            }
        } else if (node instanceof ArrayNode) {
            ArrayNode array = (ArrayNode) node;
            for (int i = 0; i < array.size(); i++) {
                String childPath = path + "/" + i;
                if (array.get(i).isTextual()) {
                    array.set(i, resolveText(array.get(i).textValue(), env, childPath));
                } else {
                    resolve(array.get(i), env, childPath);
                }
            }
        }
    }

    private static TextNode resolveText(String text, Function<String, String> env, String path)
            throws TikaConfigException {
        Matcher m = REFERENCE.matcher(text);
        if (!m.find()) {
            return TextNode.valueOf(text);
        }
        StringBuilder sb = new StringBuilder();
        do {
            String value;
            if (m.group(1) != null) {
                value = env.apply(m.group(1));
                if (value == null) {
                    throw new TikaConfigException("environment variable " + m.group(1)
                            + " is not set; referenced at " + path);
                }
            } else {
                value = readFile(m.group(2), path);
            }
            m.appendReplacement(sb, Matcher.quoteReplacement(value));
        } while (m.find());
        m.appendTail(sb);
        return TextNode.valueOf(sb.toString());
    }

    private static String readFile(String name, String path) throws TikaConfigException {
        Path file;
        try {
            file = Paths.get(name);
        } catch (InvalidPathException e) {
            throw new TikaConfigException("file " + name + " is not a valid path; referenced at "
                    + path);
        }
        if (!file.isAbsolute()) {
            throw new TikaConfigException("file " + name + " must be an absolute path; "
                    + "referenced at " + path);
        }
        byte[] bytes;
        try (InputStream is = Files.newInputStream(file)) {
            bytes = is.readNBytes(MAX_FILE_BYTES + 1);
        } catch (IOException e) {
            // the exception names the file, never its content
            throw new TikaConfigException("file " + name + " could not be read; referenced at "
                    + path, e);
        }
        if (bytes.length > MAX_FILE_BYTES) {
            throw new TikaConfigException("file " + name + " is over " + MAX_FILE_BYTES
                    + " bytes; referenced at " + path);
        }
        String value;
        try {
            value = StandardCharsets.UTF_8.newDecoder()
                    .decode(ByteBuffer.wrap(bytes)).toString();
        } catch (CharacterCodingException e) {
            throw new TikaConfigException("file " + name + " is not UTF-8; referenced at " + path);
        }
        int end = value.length();
        while (end > 0 && (value.charAt(end - 1) == '\n' || value.charAt(end - 1) == '\r')) {
            end--;
        }
        return value.substring(0, end);
    }
}
