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
package org.apache.tika.parser.microsoft.rtf;

import java.io.EOFException;
import java.io.IOException;
import java.io.InputStream;
import java.util.concurrent.atomic.AtomicInteger;

import org.apache.commons.io.FilenameUtils;
import org.apache.commons.io.IOUtils;
import org.apache.commons.io.output.UnsynchronizedByteArrayOutputStream;
import org.xml.sax.ContentHandler;
import org.xml.sax.SAXException;

import org.apache.tika.exception.TikaException;
import org.apache.tika.exception.TikaMemoryLimitException;
import org.apache.tika.extractor.EmbeddedDocumentExtractor;
import org.apache.tika.extractor.EmbeddedDocumentUtil;
import org.apache.tika.io.TikaInputStream;
import org.apache.tika.metadata.HttpHeaders;
import org.apache.tika.metadata.Metadata;
import org.apache.tika.metadata.RTFMetadata;
import org.apache.tika.metadata.TikaCoreProperties;
import org.apache.tika.parser.ParseContext;
import org.apache.tika.sax.EmbeddedContentHandler;
import org.apache.tika.sax.XHTMLBalancingHandler;

/**
 * This class buffers data from embedded objects and pictures.
 * <p/>
 * <p/>
 * <p/>
 * When the parser has finished an object or picture and called
 * {@link #handleCompletedObject()}, this will write the object
 * to the {@link #handler}.
 * <p/>
 * <p/>
 * <p/>
 * This (in combination with TextExtractor) expects basically a flat parse.  It will pull out
 * all pict whether they are tied to objdata or are intended
 * to be standalone.
 * <p/>
 * <p/>
 * This tries to pull metadata around a pict that is encoded
 * with {sp {sn} {sv}} types of data.  This information
 * sometimes contains the name and even full file path of the original file.
 */
class RTFEmbObjHandler {

    private static final String EMPTY_STRING = "";
    private final ContentHandler handler;
    private final ParseContext context;
    private final EmbeddedDocumentExtractor embeddedDocumentExtractor;
    private final UnsynchronizedByteArrayOutputStream os;
    private final int memoryLimitInKb;

    private boolean isPictBitmap = false;
    //high hex cached for writing hexpair chars (data)
    private int hi = -1;
    private int thumbCount = 0;
    //don't need atomic, do need mutable
    private AtomicInteger unknownFilenameCount = new AtomicInteger();
    private boolean inObject = false;
    private String sv = EMPTY_STRING;
    private String sn = EMPTY_STRING;
    private StringBuilder sb = new StringBuilder();
    private Metadata metadata;
    private EMB_STATE state = EMB_STATE.NADA;

    protected RTFEmbObjHandler(ContentHandler handler, Metadata metadata, ParseContext context,
                               int memoryLimitInKb) {
        this.handler = handler;
        this.context = context;
        this.embeddedDocumentExtractor = EmbeddedDocumentUtil.getEmbeddedDocumentExtractor(context);
        os = UnsynchronizedByteArrayOutputStream.builder().get();
        this.memoryLimitInKb = memoryLimitInKb;
    }

    protected void startPict() {
        state = EMB_STATE.PICT;
        metadata = Metadata.newInstance(context);
    }

    protected void startObjData() {
        state = EMB_STATE.OBJDATA;
        metadata = Metadata.newInstance(context);
    }

    protected void startSN() {
        sb.setLength(0);
    }

    protected void endSN() {
        sn = sb.toString();
    }

    protected void startSV() {
        sb.setLength(0);
    }

    protected void endSV() {
        sv = sb.toString();
    }

    //end metadata pair
    protected void endSP() {
        //sn is document-controlled (RTF shape-property name); may repeat
        //across multiple {\sp...} pairs in one \pict group
        metadata.add(RTFMetadata.PICT, sn, sv);
    }

    protected boolean getInObject() {
        return inObject;
    }

    protected void setInObject(boolean v) {
        inObject = v;
    }

    protected void writeMetadataChar(char c) {
        sb.append(c);
    }

    protected void setPictBitmap(boolean isPictBitmap) {
        this.isPictBitmap = isPictBitmap;
    }

    protected void writeHexChar(int b) throws IOException, TikaException {
        //if not hexchar, ignore
        //white space is common
        if (TextExtractor.isHexChar(b)) {
            if (hi == -1) {
                hi = 16 * TextExtractor.hexValue(b);
            } else {
                long sum = hi + TextExtractor.hexValue(b);
                if (sum > Integer.MAX_VALUE || sum < 0) {
                    throw new IOException("hex char to byte overflow");
                }

                os.write((int) sum);

                hi = -1;
            }
            return;
        }
        if (b == -1) {
            throw new TikaException("hit end of stream before finishing byte pair");
        }
    }

    protected void writeBytes(InputStream is, int len) throws IOException, TikaException {
        if (len < 0) {
            throw new TikaException("Requesting I read < 0 bytes ?!");
        }
        // len is declared by the document: use it to decline, never to allocate
        long limit = memoryLimitInKb * 1024L;
        // negative means no limit, as in RTFObjDataParser
        if (memoryLimitInKb > -1 && os.size() + (long) len > limit) {
            // consume the payload so it isn't parsed as RTF
            IOUtils.skip(is, len);
            throw new TikaMemoryLimitException(os.size() + (long) len, limit);
        }
        long copied = IOUtils.copyLarge(is, os, 0, len);
        if (copied < len) {
            throw new EOFException("\\bin" + len + " payload truncated after " + copied + " bytes");
        }
    }

    /**
     * Call this when the objdata/pict has completed
     *
     * @throws IOException
     * @throws SAXException
     * @throws TikaException
     */
    protected void handleCompletedObject() throws IOException, SAXException, TikaException {

        byte[] bytes = os.toByteArray();
        if (state == EMB_STATE.OBJDATA) {
            RTFObjDataParser objParser = new RTFObjDataParser(memoryLimitInKb);
            try {
                byte[] objBytes = objParser.parse(bytes, metadata, context, unknownFilenameCount);
                extractObj(objBytes, handler, metadata);
            } catch (IOException e) {
                EmbeddedDocumentUtil.recordException(e, metadata, context);
            }
        } else if (state == EMB_STATE.PICT) {
            String filePath = metadata.get(RTFMetadata.RTF_PICT_META_PREFIX + "wzDescription");
            if (filePath != null && filePath.length() > 0) {
                metadata.set(TikaCoreProperties.EMBEDDED_RELATIONSHIP_ID, filePath);
                metadata.set(TikaCoreProperties.RESOURCE_NAME_KEY, FilenameUtils.getName(filePath));
                metadata.set(TikaCoreProperties.ORIGINAL_RESOURCE_NAME, filePath);
            }
            metadata.set(RTFMetadata.THUMBNAIL, Boolean.toString(inObject));
            metadata.set(TikaCoreProperties.EMBEDDED_RESOURCE_TYPE,
                    TikaCoreProperties.EmbeddedResourceType.INLINE.name());
            if (isPictBitmap) {
                metadata.set(
                        TikaCoreProperties.CONTENT_TYPE_PARSER_OVERRIDE, "image/x-rtf-raw-bitmap");
            }
            extractObj(bytes, handler, metadata);

        } else if (state == EMB_STATE.NADA) {
            //swallow...no start for pict or embed?!
        }
        reset();
    }

    private void extractObj(byte[] bytes, ContentHandler handler, Metadata metadata)
            throws SAXException, IOException, TikaException {

        if (bytes == null) {
            return;
        }

        metadata.set(HttpHeaders.CONTENT_LENGTH, Integer.toString(bytes.length));

        if (embeddedDocumentExtractor.shouldParseEmbedded(metadata, context)) {
            try (TikaInputStream tis = TikaInputStream.get(bytes)) {
                if (metadata.get(TikaCoreProperties.RESOURCE_NAME_KEY) == null) {
                    String extension = EmbeddedDocumentUtil.getExtension(tis, metadata, context);
                    if (inObject && state == EMB_STATE.PICT) {
                        metadata.set(TikaCoreProperties.RESOURCE_NAME_KEY,
                                EmbeddedDocumentUtil.EmbeddedResourcePrefix.THUMBNAIL.getPrefix()
                                        + "-" + thumbCount++ + extension);
                        metadata.set(RTFMetadata.THUMBNAIL, "true");
                    } else {
                        metadata.set(TikaCoreProperties.RESOURCE_NAME_KEY,
                                EmbeddedDocumentUtil.EmbeddedResourcePrefix.EMBEDDED.getPrefix()
                                        + "-" + unknownFilenameCount.getAndIncrement()
                                        + extension);
                    }
                    metadata.set(TikaCoreProperties.RESOURCE_NAME_EXTENSION_INFERRED, true);
                }
                // Wrap the outer handler in a balancing handler so that if
                // the embedded parser aborts mid-element (leaving <p>/<b>/etc
                // open on the wire), we can drain those before propagating.
                // Without this, the outer RTF parser's subsequent
                // </b>/</p>/</body> sequence trips StrictXHTMLValidator on
                // unbalanced nesting and surfaces as a misleading error at
                // endDocument. Same shape as the SXWPF / Epub catch arms.
                XHTMLBalancingHandler balancer = new XHTMLBalancingHandler(handler);
                try {
                    embeddedDocumentExtractor
                            .parseEmbedded(tis, new EmbeddedContentHandler(balancer), metadata,
                                    context, true);
                } catch (IOException e) {
                    balancer.drainOpenElements();
                    EmbeddedDocumentUtil.recordEmbeddedStreamException(e, metadata, context);
                } catch (SAXException e) {
                    balancer.drainOpenElements();
                    EmbeddedDocumentUtil.recordException(e, metadata, context);
                }
            }
        }
    }

    /**
     * reset state after each object.
     * Do not reset unknown file number.
     */
    protected void reset() {
        state = EMB_STATE.NADA;
        os.reset();
        metadata = Metadata.newInstance(context);
        hi = -1;
        sv = EMPTY_STRING;
        sn = EMPTY_STRING;
        sb.setLength(0);
        isPictBitmap = false;
    }

    private enum EMB_STATE {
        PICT, //recording pict data
        OBJDATA, //recording objdata
        NADA
    }
}
