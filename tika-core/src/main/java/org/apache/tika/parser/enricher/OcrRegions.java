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
package org.apache.tika.parser.enricher;

import java.util.Locale;

import org.apache.tika.extractor.ParentMetadata;
import org.apache.tika.metadata.Metadata;
import org.apache.tika.metadata.TikaCoreProperties;
import org.apache.tika.parser.ParseContext;

/**
 * Writes {@link TikaCoreProperties#OCR_REGIONS}, an entry per region a text recognizer found
 * words in, and keeps the document's {@link TikaCoreProperties#OCR_WORD_COUNT} and
 * {@link TikaCoreProperties#OCR_MEAN_CONFIDENCE} in step with them. A region with no words
 * has no entry.
 *
 * @since Apache Tika 4.4
 */
public final class OcrRegions {

    private OcrRegions() {
    }

    /**
     * Records a region on the metadata and, for an inline image, on its parent's, whose
     * content receives the image's text.
     *
     * @param page     1-based: the page of the container the image is on, or of the image
     * @param placed   whether the page is the container's
     * @param words    words the recognizer gave a confidence
     * @param mean     its confidence in them, 0 to 1
     * @param lowRatio the share of them it had low confidence in
     */
    public static void add(ParseContext context, Metadata metadata, int page, boolean placed,
                           int words, float mean, float lowRatio) {
        if (words <= 0) {
            return;
        }
        String numbers = String.format(Locale.ROOT,
                "\"words\":%d,\"mean_confidence\":%.3f,\"low_confidence_ratio\":%.3f", words, mean,
                lowRatio);
        String paginated = "\"paginated\":[{\"page\":" + page + "}]";
        append(metadata, "{\"locators\":{" + paginated + "}," + numbers + "}", words, mean);

        ParentMetadata parent = context.get(ParentMetadata.class);
        boolean inline = TikaCoreProperties.EmbeddedResourceType.INLINE.name()
                .equals(metadata.get(TikaCoreProperties.EMBEDDED_RESOURCE_TYPE));
        if (parent == null || parent.getMetadata() == null || !inline) {
            return;
        }
        String idPath = metadata.get(TikaCoreProperties.EMBEDDED_ID_PATH);
        // a page of the image is not a page of the parent
        StringBuilder locators = new StringBuilder(placed ? paginated : "");
        if (idPath != null) {
            locators.append(locators.length() == 0 ? "" : ",").append("\"embedded\":[{\"id_path\":")
                    .append(quote(idPath)).append("}]");
        }
        append(parent.getMetadata(), "{\"locators\":{" + locators + "}," + numbers + "}", words,
                mean);
    }

    /** Moves the regions of a page handed to a recognizer onto the page's document. */
    public static void carry(Metadata from, Metadata to) {
        String regions = from.get(TikaCoreProperties.OCR_REGIONS);
        Integer words = from.getInt(TikaCoreProperties.OCR_WORD_COUNT);
        String mean = from.get(TikaCoreProperties.OCR_MEAN_CONFIDENCE);
        from.remove(TikaCoreProperties.OCR_REGIONS.getName());
        from.remove(TikaCoreProperties.OCR_WORD_COUNT.getName());
        from.remove(TikaCoreProperties.OCR_MEAN_CONFIDENCE.getName());
        if (regions == null || words == null || mean == null || regions.length() < 2) {
            return;
        }
        append(to, regions.substring(1, regions.length() - 1), words, Float.parseFloat(mean));
    }

    private static void append(Metadata metadata, String entries, int words, float mean) {
        String regions = metadata.get(TikaCoreProperties.OCR_REGIONS);
        metadata.set(TikaCoreProperties.OCR_REGIONS, regions == null ? "[" + entries + "]" :
                regions.substring(0, regions.length() - 1) + "," + entries + "]");

        // weighted by the words of each region
        Integer had = metadata.getInt(TikaCoreProperties.OCR_WORD_COUNT);
        String hadMean = metadata.get(TikaCoreProperties.OCR_MEAN_CONFIDENCE);
        int total = words;
        float totalMean = mean;
        if (had != null && hadMean != null) {
            total = had + words;
            totalMean = (Float.parseFloat(hadMean) * had + mean * words) / total;
        }
        metadata.set(TikaCoreProperties.OCR_WORD_COUNT, total);
        metadata.set(TikaCoreProperties.OCR_MEAN_CONFIDENCE,
                String.format(Locale.ROOT, "%.3f", totalMean));
    }

    private static String quote(String s) {
        StringBuilder sb = new StringBuilder("\"");
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            if (c == '"' || c == '\\') {
                sb.append('\\').append(c);
            } else if (c < 0x20) {
                sb.append(String.format(Locale.ROOT, "\\u%04x", (int) c));
            } else {
                sb.append(c);
            }
        }
        return sb.append('"').toString();
    }
}
