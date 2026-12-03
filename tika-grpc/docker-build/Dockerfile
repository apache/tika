# Licensed under the Apache License, Version 2.0 (the "License"); you may not
# use this file except in compliance with the License. You may obtain a copy of
# the License at
#
#   http://www.apache.org/licenses/LICENSE-2.0
#
# Unless required by applicable law or agreed to in writing, software
# distributed under the License is distributed on an "AS IS" BASIS, WITHOUT
# WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied. See the
# License for the specific language governing permissions and limitations under
# the License.

# "random" uid/gid hopefully not used anywhere else
# This needs to be set globally and then referenced in
# the subsequent stages -- see TIKA-3912
ARG UID_GID="35002:35002"

FROM ubuntu:resolute@sha256:6a06111c3b0a8600feadb270aec771dc239bf407b25625f93f44ab00e11f4d3c

ARG UID_GID
COPY libs/ /tika/libs/
COPY plugins/ /tika/plugins/
COPY config/ /tika/config/
COPY bin/ /tika/bin
ARG JRE='openjdk-21-jre-headless'
ARG VERSION
ARG TIKA_GRPC_MAX_INBOUND_MESSAGE_SIZE=104857600
ARG TIKA_GRPC_MAX_OUTBOUND_MESSAGE_SIZE=104857600
ARG TIKA_GRPC_NUM_THREADS=4
RUN set -eux \
    && apt-get update \
    && apt-get install --yes --no-install-recommends gnupg2 software-properties-common \
    && DEBIAN_FRONTEND=noninteractive apt-get install --yes --no-install-recommends $JRE \
        gdal-bin \
        tesseract-ocr \
        tesseract-ocr-eng \
        tesseract-ocr-ita \
        tesseract-ocr-fra \
        tesseract-ocr-spa \
        tesseract-ocr-deu \
    && DEBIAN_FRONTEND=noninteractive apt-get install --yes --no-install-recommends \
        xfonts-utils \
        fonts-freefont-ttf \
        fonts-liberation \
        fonts-noto-cjk \
        # TrueType CJK fallbacks: PDFBox 3.0.x can't use CFF-based Noto CJK for non-embedded fonts
        fonts-ipafont-gothic \
        fonts-ipafont-mincho \
        fonts-wqy-zenhei \
        wget \
    && apt-get clean -y \
    && rm -rf /var/lib/apt/lists/* /tmp/* /var/tmp/*

RUN chmod +x "/tika/bin/start-tika-grpc.sh" \
    && chown -R ${UID_GID} /tika

USER $UID_GID

EXPOSE 9090
ENV TIKA_VERSION=$VERSION
# tesseract links libgomp; one thread per OCR process - parallelism comes from the forked parse workers
ENV OMP_THREAD_LIMIT=1
# Java 24 tightened seven XML parser limits, which large spreadsheets and deeply nested
# documents hit. Restore the Java 17-23 values; entity expansion attacks are still stopped
# (JdkXmlLimitFlagsTest). The forked parse JVMs inherit this; if you set JAVA_TOOL_OPTIONS
# yourself, include these flags.
ENV JAVA_TOOL_OPTIONS="-Djdk.xml.entityExpansionLimit=64000 -Djdk.xml.elementAttributeLimit=10000 -Djdk.xml.maxGeneralEntitySizeLimit=0 -Djdk.xml.totalEntitySizeLimit=50000000 -Djdk.xml.maxElementDepth=0 -Djdk.xml.entityReplacementLimit=3000000 -Djdk.xml.maxParameterEntitySizeLimit=1000000"
ENV TIKA_GRPC_MAX_INBOUND_MESSAGE_SIZE=$TIKA_GRPC_MAX_INBOUND_MESSAGE_SIZE
ENV TIKA_GRPC_MAX_OUTBOUND_MESSAGE_SIZE=$TIKA_GRPC_MAX_OUTBOUND_MESSAGE_SIZE
ENV TIKA_GRPC_NUM_THREADS=$TIKA_GRPC_NUM_THREADS
ENTRYPOINT ["/tika/bin/start-tika-grpc.sh"]

ARG REVISION
ARG CREATED
LABEL maintainer="Apache Tika Developers dev@tika.apache.org" \
      org.opencontainers.image.title="Apache Tika gRPC Server" \
      org.opencontainers.image.description="Apache Tika content detection and analysis server with gRPC interface" \
      org.opencontainers.image.url="https://hub.docker.com/r/apache/tika-grpc" \
      org.opencontainers.image.source="https://github.com/apache/tika" \
      org.opencontainers.image.documentation="https://tika.apache.org/" \
      org.opencontainers.image.vendor="Apache Software Foundation" \
      org.opencontainers.image.licenses="Apache-2.0" \
      org.opencontainers.image.version="${VERSION}" \
      org.opencontainers.image.revision="${REVISION}" \
      org.opencontainers.image.created="${CREATED}"
