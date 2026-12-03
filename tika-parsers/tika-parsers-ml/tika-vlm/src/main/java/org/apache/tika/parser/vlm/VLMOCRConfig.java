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
package org.apache.tika.parser.vlm;

import java.io.Serializable;

import org.apache.tika.config.OperatorOnly;
import org.apache.tika.exception.TikaConfigException;
import org.apache.tika.extractor.InlineImageText;

/**
 * Configuration for {@link AbstractVLMParser} and its subclasses.
 * <p>
 * The parser expects an OpenAI-compatible chat completions endpoint
 * (e.g. from vLLM, Ollama, or a local FastAPI server). The image is
 * base64-encoded and sent as a {@code image_url} content part.
 * <p>
 * This class is not thread safe and must be synchronized externally.
 */
public class VLMOCRConfig implements Serializable {

    private static final long serialVersionUID = 1L;

    /** Base URL of the OpenAI-compatible API (no trailing slash). */
    private String baseUrl = "http://127.0.0.1:8000";

    /**
     * URL path appended to {@code baseUrl} for chat completions requests.
     * Default is {@code /v1/chat/completions} (standard OpenAI path).
     * Override for non-standard endpoints, e.g. Google Gemini:
     * {@code /chat/completions} with baseUrl
     * {@code https://generativelanguage.googleapis.com/v1beta/openai}.
     */
    private String completionsPath = "/v1/chat/completions";

    /** Model identifier sent in the chat completions request. */
    private String model = "jinaai/jina-vlm";

    /**
     * System prompt instructing the VLM how to OCR the image.
     * Override this to request different output formats (markdown, plain text, etc.).
     */
    private String prompt = "Extract all visible text from this image. "
            + "Return the text in markdown format, preserving the original structure "
            + "(headings, lists, tables, paragraphs). "
            + "Do not describe the image. Only return the extracted text.";

    /** Maximum number of tokens the model may generate. */
    private int maxTokens = 4096;

    /**
     * Sampling temperature sent with each request; {@code null} (the default) sends none, so the
     * service's own default applies. {@code 0} makes repeated requests for the same image
     * return the same text on services that honor it. Claude accepts 0 to 1.
     */
    private Double temperature = null;

    /**
     * OpenAI-compatible parser only: send the limit as {@code max_completion_tokens}
     * instead of {@code max_tokens}. Newer OpenAI models (o-series, GPT-5 and later)
     * reject {@code max_tokens}; many other compatible servers only accept it.
     */
    private boolean useMaxCompletionTokens = false;

    /**
     * HTTP timeout in millis for the chat completions request.
     * VLM inference can be slow; default is generous.
     */
    private long timeoutMillis = 120_000;

    /** Retries of a 429/502/503/504 answer or a dropped connection; 0 fails at once. */
    private int maxRetries = 4;

    /** Optional API key for authenticated endpoints. Empty means no auth. */
    private String apiKey = "";

    /** Where the text of an inline image goes. */
    private InlineImageText inlineImageText = InlineImageText.PARENT;

    /** Whether to skip VLM OCR entirely (runtime kill-switch). */
    private boolean skipOcr = false;
    /**
     * Whether the prompt transcribes the image, so the output is the document's text.
     * Set false for a captioning or tagging prompt: the parser still runs, but a caller
     * such as the PDF parser's AUTO OCR never substitutes its output for text it already
     * has. Per request it changes only when {@code allowRuntimePrompt} lets the prompt change.
     */
    private boolean textRecognizer = true;

    /** Minimum file size (bytes) to submit to VLM OCR. */
    private long minFileSizeToOcr = 0;

    /** Maximum file size (bytes) to submit to VLM OCR. */
    private long maxFileSizeToOcr = 50 * 1024 * 1024; // 50 MB

    /**
     * Maximum total pixels (width &times; height) allowed for an image
     * before it is skipped. Prevents sending enormous base64 payloads
     * to the VLM endpoint.
     * <p>
     * Default is 100,000,000 (100 megapixels). Set to {@code -1} for
     * no limit (not recommended). Does not apply to PDF inputs.
     */
    private long maxImagePixels = 100_000_000L;

    /**
     * If {@code true}, the prompt may be overridden at parse time via
     * runtime configuration (ParseContext JSON config).  Defaults to
     * {@code false} so that the prompt is locked at initialization time.
     * <p>
     * Enable this only if you trust the source of per-request configuration.
     */
    private boolean allowRuntimePrompt = false;

    // ---- getters / setters ------------------------------------------------

    public String getBaseUrl() {
        return baseUrl;
    }

    @OperatorOnly
    public void setBaseUrl(String baseUrl) throws TikaConfigException {
        this.baseUrl = baseUrl;
    }

    public String getCompletionsPath() {
        return completionsPath;
    }

    @OperatorOnly
    public void setCompletionsPath(String completionsPath) {
        this.completionsPath = completionsPath;
    }

    public String getModel() {
        return model;
    }

    @OperatorOnly
    public void setModel(String model) {
        this.model = model;
    }

    public String getPrompt() {
        return prompt;
    }

    public void setPrompt(String prompt) {
        this.prompt = prompt;
    }

    public int getMaxTokens() {
        return maxTokens;
    }

    public void setMaxTokens(int maxTokens) {
        this.maxTokens = maxTokens;
    }

    public Double getTemperature() {
        return temperature;
    }

    @OperatorOnly
    public void setTemperature(Double temperature) {
        if (temperature != null && (temperature < 0 || temperature > 2)) {
            throw new IllegalArgumentException(
                    "temperature must be between 0 and 2, got: " + temperature);
        }
        this.temperature = temperature;
    }

    public boolean isUseMaxCompletionTokens() {
        return useMaxCompletionTokens;
    }

    @OperatorOnly
    public void setUseMaxCompletionTokens(boolean useMaxCompletionTokens) {
        this.useMaxCompletionTokens = useMaxCompletionTokens;
    }

    public long getTimeoutMillis() {
        return timeoutMillis;
    }

    public void setTimeoutMillis(long timeoutMillis) {
        this.timeoutMillis = timeoutMillis;
    }

    public int getMaxRetries() {
        return maxRetries;
    }

    @OperatorOnly
    public void setMaxRetries(int maxRetries) {
        this.maxRetries = maxRetries;
    }

    public String getApiKey() {
        return apiKey;
    }

    @OperatorOnly
    public void setApiKey(String apiKey) throws TikaConfigException {
        this.apiKey = apiKey;
    }

    public InlineImageText getInlineImageText() {
        return inlineImageText;
    }

    public void setInlineImageText(InlineImageText inlineImageText) {
        this.inlineImageText = inlineImageText == null ? InlineImageText.PARENT : inlineImageText;
    }

    /**
     * @deprecated since 4.3.0; use {@link #setInlineImageText(InlineImageText)}.
     * {@code true} is {@link InlineImageText#BOTH}, {@code false} is
     * {@link InlineImageText#IMAGE}.
     */
    @Deprecated
    public void setInlineContent(boolean inlineContent) {
        this.inlineImageText = inlineContent ? InlineImageText.BOTH : InlineImageText.IMAGE;
    }

    public boolean isSkipOcr() {
        return skipOcr;
    }

    public void setSkipOcr(boolean skipOcr) {
        this.skipOcr = skipOcr;
    }

    public boolean isTextRecognizer() {
        return textRecognizer;
    }

    public void setTextRecognizer(boolean textRecognizer) {
        this.textRecognizer = textRecognizer;
    }

    public long getMinFileSizeToOcr() {
        return minFileSizeToOcr;
    }

    public void setMinFileSizeToOcr(long minFileSizeToOcr) {
        this.minFileSizeToOcr = minFileSizeToOcr;
    }

    public long getMaxFileSizeToOcr() {
        return maxFileSizeToOcr;
    }

    public void setMaxFileSizeToOcr(long maxFileSizeToOcr) {
        this.maxFileSizeToOcr = maxFileSizeToOcr;
    }

    public long getMaxImagePixels() {
        return maxImagePixels;
    }

    /**
     * Set the maximum total pixels (width &times; height) for an image.
     * Default is 100,000,000. Set to {@code -1} for no limit (not recommended).
     */
    @OperatorOnly
    public void setMaxImagePixels(long maxImagePixels) {
        if (maxImagePixels < 1 && maxImagePixels != -1) {
            throw new IllegalArgumentException(
                    "maxImagePixels must be -1 (no limit) or at least 1, got: "
                            + maxImagePixels);
        }
        this.maxImagePixels = maxImagePixels;
    }

    public boolean isAllowRuntimePrompt() {
        return allowRuntimePrompt;
    }

    @OperatorOnly
    public void setAllowRuntimePrompt(boolean allowRuntimePrompt) {
        this.allowRuntimePrompt = allowRuntimePrompt;
    }
}
