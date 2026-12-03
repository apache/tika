#!/usr/bin/env bash
#
# Licensed to the Apache Software Foundation (ASF) under one or more
# contributor license agreements.  See the NOTICE file distributed with
# this work for additional information regarding copyright ownership.
# The ASF licenses this file to You under the Apache License, Version 2.0
# (the "License"); you may not use this file except in compliance with
# the License.  You may obtain a copy of the License at
#
#     http://www.apache.org/licenses/LICENSE-2.0
#
# Unless required by applicable law or agreed to in writing, software
# distributed under the License is distributed on an "AS IS" BASIS,
# WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
# See the License for the specific language governing permissions and
# limitations under the License.
#
# Portable REST UAT for tika-server. Exercises the default-mode endpoint
# surface, the security gating (allowPerRequestConfig / allowPipes), header
# behavior, and error handling against an ALREADY-RUNNING server.
#
# This script does NOT start or stop the server. Point it at a running
# instance:
#
#     release-tools/uat/run-uat.sh [base-url]      # default http://localhost:9998
#
# Exit 0 if every check passes, 1 otherwise. Used by docker-tool.sh test-uat,
# the tika-e2e-tests/tika-server RunUatSmokeTest, and pre-vote release
# verification. See docs .../advanced/integration-testing/run-uat-script.adoc.

set -u

BASE="${1:-http://localhost:9998}"
SCRIPT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
FILES="${TIKA_UAT_TEST_FILES:-$SCRIPT_DIR/test-files}"
PDF="$FILES/testPDF.pdf"
HTML="$FILES/testHTML.html"
DOCX="$FILES/test_recursive_embedded.docx"
OCRPNG="$FILES/testOCR_spacing.png"

# Set TIKA_UAT_REQUIRE_OCR=1 to make the OCR check a hard failure when no OCR text
# comes back (used for the -full Docker image, which ships tesseract). Left unset,
# the OCR check is skipped when OCR is unavailable (minimal image / no tesseract).
REQUIRE_OCR="${TIKA_UAT_REQUIRE_OCR:-}"

# Set TIKA_UAT_INFERENCE=1 when the server was started with uat-inference-config.json
# pointed at a running MockInferenceServer: the inference checks (T40+) then run, and
# the media check is a hard failure when TIKA_UAT_REQUIRE_MEDIA=1 (the -full image ships
# ffmpeg) and a skip otherwise. Left unset, every inference check is skipped.
INFERENCE="${TIKA_UAT_INFERENCE:-}"
REQUIRE_MEDIA="${TIKA_UAT_REQUIRE_MEDIA:-}"
VIDEO="$FILES/testVideo_3s.mp4"
# TIKA_UAT_MOCK_URL: where the mock is reachable from THIS script (its /stats endpoint);
# the server reaches it through the baseUrl in its config, which may differ (docker).
MOCK_URL="${TIKA_UAT_MOCK_URL:-http://localhost:18080}"

PASS=0
FAIL=0
SKIP=0
FAILED_NAMES=()

for f in "$PDF" "$HTML" "$DOCX" "$OCRPNG"; do
  if [[ ! -f "$f" ]]; then
    echo "FATAL: missing test file: $f" >&2
    exit 2
  fi
done
if ! command -v curl >/dev/null 2>&1; then
  echo "FATAL: curl not found" >&2
  exit 2
fi

# pass/fail bookkeeping
ok()   { PASS=$((PASS+1)); printf '  PASS  %s\n' "$1"; }
skip() { SKIP=$((SKIP+1)); printf '  SKIP  %s\n' "$1"; }
bad()  { FAIL=$((FAIL+1)); FAILED_NAMES+=("$1"); printf '  FAIL  %s\n' "$1";
         [[ -n "${2:-}" ]] && printf '        expected: %s\n' "$2";
         [[ -n "${3:-}" ]] && printf '        got: %s\n' "$(printf '%s' "$3" | head -c 200 | tr '\n' ' ')"; }

# assert_contains <name> <expected-substr> <actual>
assert_contains() {
  if printf '%s' "$3" | grep -qiF -- "$2"; then ok "$1"; else bad "$1" "contains '$2'" "$3"; fi
}
# assert_status <name> <expected-code> <actual-code> [body]
assert_status() {
  if [[ "$3" == "$2" ]]; then ok "$1"; else bad "$1" "HTTP $2" "HTTP $3 ${4:-}"; fi
}

echo "== tika-server REST UAT against $BASE =="

# --- introspection ---
assert_contains "T1 GET /version" "Apache Tika" "$(curl -s "$BASE/version")"
assert_contains "T13 GET /parsers" "org.apache.tika" "$(curl -s -H 'Accept: text/plain' "$BASE/parsers")"
assert_contains "T14 GET /detectors" "org.apache.tika" "$(curl -s -H 'Accept: text/plain' "$BASE/detectors")"
assert_contains "T15 GET /mime-types" "application/pdf" "$(curl -s -H 'Accept: application/json' "$BASE/mime-types")"

# --- detection ---
assert_contains "T2 PUT /detect" "application/pdf" "$(curl -s -X PUT -T "$PDF" "$BASE/detect")"

# --- parse variants (testPDF.pdf contains the literal 'Apache Tika') ---
assert_contains "T3 PUT /tika/text" "Apache Tika" "$(curl -s -X PUT -T "$PDF" "$BASE/tika/text")"
assert_contains "T4 PUT /tika/html" "<body"       "$(curl -s -X PUT -T "$PDF" "$BASE/tika/html")"
assert_contains "T5 PUT /tika/xml"  "<html"       "$(curl -s -X PUT -T "$PDF" "$BASE/tika/xml")"
assert_contains "T6 PUT /tika/json" "Content-Type" "$(curl -s -X PUT -T "$PDF" -H 'Accept: application/json' "$BASE/tika/json")"

# --- metadata ---
assert_contains "T7 PUT /meta" "Content-Type" "$(curl -s -X PUT -H 'Accept: application/json' -T "$PDF" "$BASE/meta")"
assert_contains "T8 PUT /meta/{field}" "application/pdf" "$(curl -s -X PUT -T "$PDF" "$BASE/meta/Content-Type")"

# --- recursive metadata ---
assert_contains "T9 PUT /rmeta" "Content-Type" "$(curl -s -X PUT -T "$DOCX" "$BASE/rmeta")"
assert_contains "T10 PUT /rmeta/text" "Content-Type" "$(curl -s -X PUT -T "$DOCX" "$BASE/rmeta/text")"

# --- language detection ---
# Lenient on WHICH language (short text is unreliable) but strict that we got a language
# code back: the previous version called ok() in both branches, so it could never fail.
LANG_CODE=$(curl -s -X PUT -T "$PDF" "$BASE/language")
if printf '%s' "$LANG_CODE" | grep -qE '^[a-z]{2,3}$'; then
  ok "T11 PUT /language ('$LANG_CODE')"
else
  bad "T11 PUT /language" "an ISO language code" "$LANG_CODE"
fi

# --- handler selection ---
# /tika/text is body-only (3.x BodyContentHandler). testHTML.html's <title> is
# "Title : Test Indexation Html"; the whole-document handler emits it as leading text,
# the body handler does not. This is the 4.x regression that /tika/json/text still serves.
HTML_TEXT=$(curl -s -X PUT -T "$HTML" "$BASE/tika/text")
if printf '%s' "$HTML_TEXT" | grep -qiF "Test Indexation Html" &&
   ! printf '%s' "$HTML_TEXT" | grep -qiF "Title : Test Indexation Html"; then
  ok "T31 PUT /tika/text is body-only (no title)"
else
  bad "T31 PUT /tika/text body-only" "body text without the <title>" "$HTML_TEXT"
fi

# An unnamed handler takes the default, which is markdown -- so /tika/json must agree
# with /tika/json/md, not with /tika/json/text.
J_DEFAULT=$(curl -s -X PUT -T "$HTML" -H 'Accept: application/json' "$BASE/tika/json")
J_MD=$(curl -s -X PUT -T "$HTML" -H 'Accept: application/json' "$BASE/tika/json/md")
if [[ -n "$J_DEFAULT" && "$J_DEFAULT" == "$J_MD" ]]; then
  ok "T32 /tika/json defaults to markdown"
else
  bad "T32 /tika/json defaults to markdown" "same body as /tika/json/md" "$J_DEFAULT"
fi

# An unrecognized handler name is a caller typo: 400, not the default handler's output.
BADH=$(curl -s -o /dev/null -w '%{http_code}' -X PUT -T "$PDF" "$BASE/tika/json/txet")
assert_status "T33 unknown handler name -> 400" "400" "$BADH"

# --- XMP: content negotiation on /meta, not a path. This shipped broken in 4.0.0
# alpha-1 and beta-1 (the resource failed to load), so it is worth a smoke check. ---
XMP=$(curl -s -X PUT -T "$PDF" -H 'Accept: application/rdf+xml' "$BASE/meta")
assert_contains "T34 PUT /meta as rdf+xml" "rdf:RDF" "$XMP"

# --- exception reporting (TIKA-4848), default FULL policy ---
# Truncate the PDF, not the docx: a truncated zip gets rescued by zip salvage,
# a truncated PDF reliably fails the parse.
CORRUPT=$(mktemp); head -c 400 "$PDF" > "$CORRUPT"

# put_corrupt <path> -- PUTs the corrupt file and sets CODE/BODY
put_corrupt() {
  local resp
  resp=$(curl -s -w '\n%{http_code}' -X PUT -T "$CORRUPT" "$BASE/$1")
  CODE=$(printf '%s' "$resp" | tail -1)
  BODY=$(printf '%s' "$resp" | sed '$d')
}

put_corrupt rmeta
if [[ "$CODE" == "200" ]] && printf '%s' "$BODY" | grep -qF 'tk:exception:container-exception'; then
  ok "T36 corrupt PUT /rmeta -> 200 + container-exception"
else
  bad "T36 corrupt PUT /rmeta" "200 with tk:exception:container-exception" "HTTP $CODE $BODY"
fi

put_corrupt tika/text
if [[ "$CODE" == "422" ]] && ! printf '%s' "$BODY" | grep -qiF 'exception'; then
  ok "T37 corrupt PUT /tika/text -> 422, content-only body"
else
  bad "T37 corrupt PUT /tika/text" "422 with no exception text in body" "HTTP $CODE $BODY"
fi

put_corrupt unpack/all
if [[ "$CODE" == "422" ]] && printf '%s' "$BODY" | grep -qF 'Exception' \
    && ! printf '%s' "$BODY" | grep -qF 'PipesParsingHelper'; then
  ok "T38 corrupt PUT /unpack/all -> 422, container exception only"
else
  bad "T38 corrupt PUT /unpack/all" "422 with exception, no PipesParsingHelper frames" "HTTP $CODE $BODY"
fi

put_corrupt meta/Content-Type
if [[ "$CODE" == "422" ]] && printf '%s' "$BODY" | grep -qF 'Exception' \
    && ! printf '%s' "$BODY" | grep -qF 'MetadataResource'; then
  ok "T39 corrupt PUT /meta/{field} -> 422, container exception only"
else
  bad "T39 corrupt PUT /meta/{field}" "422 with exception, no MetadataResource frames" "HTTP $CODE $BODY"
fi
rm -f "$CORRUPT"

# --- XML limits (TIKA-5092): the docker images restore the Java 17-23 XML parser limits for
# the forked workers too; documents over the Java 24 limits must come back in full. A server
# started without those flags on Java 24+ stops at the limit, so these skip unless required. ---
# check_xml_read <id> <label> <file>
check_xml_read() {
  local text
  text=$(curl -s -X PUT -T "$3" -H 'Content-Type: application/xml' "$BASE/tika/text")
  if printf '%s' "$text" | grep -qF 'END_OF_XML'; then
    ok "$1 PUT /tika/text, $2, read to the end"
  elif [[ -n "${TIKA_UAT_REQUIRE_XML_LIMITS:-}" ]]; then
    bad "$1 PUT /tika/text, $2" "text ending in END_OF_XML" "$(printf '%s' "$text" | tail -c 200)"
  else
    skip "$1 $2: stopped by the JVM's XML limits (Java 24+ without -Djdk.xml flags)"
  fi
}
BIGXML=$(mktemp)
{ printf '<?xml version="1.0" encoding="UTF-8"?><r>'; head -c 150000 /dev/zero | tr '\0' 'x' | sed 's/x/a\&lt;/g'; printf 'END_OF_XML</r>'; } > "$BIGXML"
check_xml_read T19 "150,000 escaped characters" "$BIGXML"
{ printf '<?xml version="1.0" encoding="UTF-8"?>'; for i in $(seq 1 150); do printf '<d>'; done
  printf 'END_OF_XML'; for i in $(seq 1 150); do printf '</d>'; done; } > "$BIGXML"
check_xml_read T23 "elements nested 150 deep" "$BIGXML"
rm -f "$BIGXML"

# --- XML attacks: with the limits above restored, entity expansion must still be stopped and
# external entities never read, in the forked worker that parses. ---
XMLDECL='<?xml version="1.0" encoding="UTF-8"?>'
# put_xml <file> -- PUTs to /tika/text; sets CODE, SIZE (body bytes) and BODY (first 64 KB).
# A file not detected as XML would go to the text parser and prove nothing: CODE is then "notxml".
put_xml() {
  local out
  if [[ "$(curl -s -X PUT -T "$1" "$BASE/detect")" != "application/xml" ]]; then
    CODE=notxml; SIZE=0; BODY=""; return
  fi
  out=$(mktemp)
  CODE=$(curl -s --max-time 120 -o "$out" -w '%{http_code}' -X PUT -T "$1" "$BASE/tika/text")
  SIZE=$(wc -c < "$out" | tr -d ' ')
  BODY=$(head -c 65536 "$out")
  rm -f "$out"
}
ATTACK=$(mktemp)

{ printf '%s<!DOCTYPE r [<!ENTITY l0 "lol">' "$XMLDECL"
  for i in 1 2 3 4 5 6 7 8 9; do
    printf '<!ENTITY l%d "' "$i"; for j in 1 2 3 4 5 6 7 8 9 10; do printf '&l%d;' $((i-1)); done; printf '">'
  done
  printf ']><r>&l9;</r>'; } > "$ATTACK"
put_xml "$ATTACK"
if [[ "$CODE" != "000" && "$CODE" != "notxml" && "$SIZE" -lt 1000000 ]]; then
  ok "T20 billion laughs stopped (HTTP $CODE, $SIZE bytes)"
else
  bad "T20 billion laughs" "a response under 1 MB" "HTTP $CODE, $SIZE bytes"
fi

# 30,000 characters keeps the root element inside the detection window
{ printf '%s<!DOCTYPE r [<!ENTITY e "' "$XMLDECL"; head -c 30000 /dev/zero | tr '\0' 'x'
  printf '">]><r>'; for i in $(seq 1 10000); do printf '&e;'; done; printf '</r>'; } > "$ATTACK"
put_xml "$ATTACK"
if [[ "$CODE" != "000" && "$CODE" != "notxml" && "$SIZE" -le 60000000 ]]; then
  ok "T21 one large entity referenced 10,000 times stopped (HTTP $CODE, $SIZE bytes)"
else
  bad "T21 repeated large entity" "a response of at most 60,000,000 bytes" "HTTP $CODE, $SIZE bytes"
fi

for xxe in \
    '<!DOCTYPE r [<!ENTITY x SYSTEM "file:///etc/passwd">]><r>&x;</r>' \
    '<!DOCTYPE r SYSTEM "file:///etc/passwd"><r>a</r>' \
    '<!DOCTYPE r [<!ENTITY % p SYSTEM "file:///etc/passwd"> %p;]><r>a</r>'; do
  printf '%s%s' "$XMLDECL" "$xxe" > "$ATTACK"
  put_xml "$ATTACK"
  if [[ "$CODE" != "000" && "$CODE" != "notxml" ]] && ! printf '%s' "$BODY" | grep -qE 'root:|nologin'; then
    ok "T22 external entity not read: ${xxe:0:40}..."
  else
    bad "T22 external entity read: ${xxe:0:40}..." "no /etc/passwd content" "HTTP $CODE $BODY"
  fi
done
rm -f "$ATTACK"

# --- removed endpoints must be gone, not silently doing something ---
TR404=$(curl -s -o /dev/null -w '%{http_code}' -X PUT -T "$PDF" "$BASE/translate/all/foo/en/es")
assert_status "T35 /translate removed -> 404" "404" "$TR404"

# --- embedded extraction: response must be a valid zip (PK magic) ---
ZIP=$(mktemp); curl -s -X PUT -T "$DOCX" "$BASE/unpack/all" -o "$ZIP"
if [[ -s "$ZIP" ]] && unzip -l "$ZIP" >/dev/null 2>&1; then ok "T12 PUT /unpack/all (valid zip)"; else bad "T12 PUT /unpack/all" "valid zip" "$(head -c 80 "$ZIP")"; fi
rm -f "$ZIP"

# --- multipart variants ---
assert_contains "T16 POST /meta/form"  "Content-Type" "$(curl -s -X POST -F "upload=@$PDF" -H 'Accept: application/json' "$BASE/meta/form")"
assert_contains "T17 POST /rmeta/form" "Content-Type" "$(curl -s -X POST -F "upload=@$DOCX" "$BASE/rmeta/form")"

# --- SECURITY GATING (gate 1: path-based ConfigEndpointSecurityFilter) ---
# Per-request /config endpoints must be 403 in default mode (allowPerRequestConfig=false).
# Note: the unpack config-variant is /unpack/all/config; /unpack/config does not exist
# (the {id} template requires a leading slash, so it 404s) -- the old docs were wrong.
# uat-inference-config.json turns allowPerRequestConfig on (T44/T45 need it), so under
# TIKA_UAT_INFERENCE the gate checks are skipped: they are covered by the default-mode run.
if [[ -n "$INFERENCE" ]]; then
  skip "T18/T18b per-request config gating -- allowPerRequestConfig is on in the inference config"
fi
for ep in meta/config rmeta/config tika/config unpack/all/config; do
  [[ -n "$INFERENCE" ]] && break
  RESP=$(curl -s -w '\n%{http_code}' -X POST -F "file=@$PDF" "$BASE/$ep")
  CODE=$(printf '%s' "$RESP" | tail -n1)
  BODY=$(printf '%s' "$RESP" | sed '$d')
  if [[ "$CODE" == "403" ]] && printf '%s' "$BODY" | grep -qiF "disabled"; then
    ok "T18 POST /$ep blocked (403 + 'disabled')"
  else
    bad "T18 POST /$ep" "403 + 'disabled'" "HTTP $CODE $BODY"
  fi
done

# --- SECURITY GATING (gate 2: content-based multipart 'config' part) ---
# A 'config' part on an endpoint that accepts one must be 403 even when the path
# has no /config (TikaResource.setupMultipartConfig). Exercises the second enforcement point.
if [[ -z "$INFERENCE" ]]; then
  RESP=$(curl -s -w '\n%{http_code}' -X POST -F "file=@$PDF" -F 'config={"parsers":[{"pdf-parser":{}}]}' "$BASE/unpack")
  CODE=$(printf '%s' "$RESP" | tail -n1)
  BODY=$(printf '%s' "$RESP" | sed '$d')
  if [[ "$CODE" == "403" ]] && printf '%s' "$BODY" | grep -qiF "disabled"; then
    ok "T18b POST /unpack with config part blocked (403 + 'disabled')"
  else
    bad "T18b POST /unpack with config part" "403 + 'disabled'" "HTTP $CODE $BODY"
  fi
fi

# --- SECURITY GATING: /status is NOT registered by default (must be 404, not 200) ---
SCODE=$(curl -s -o /dev/null -w '%{http_code}' "$BASE/status")
assert_status "T18s GET /status not enabled by default" "404" "$SCODE"

# --- headers ---
HCODE=$(curl -s -o /dev/null -w '%{http_code}' -X PUT -H 'X-Tika-OCRskipOcr: true' -T "$PDF" "$BASE/tika/text")
assert_status "T26 X-Tika-OCRskipOcr header" "200" "$HCODE"

# --- error handling ---
N404=$(curl -s -o /dev/null -w '%{http_code}' "$BASE/nonexistent")
assert_status "T28 unknown endpoint -> 404" "404" "$N404"
M405=$(curl -s -o /dev/null -w '%{http_code}' -X DELETE "$BASE/tika/text")
assert_status "T29 invalid method -> 405" "405" "$M405"

# --- OCR (conditional: requires tesseract on the server) ---
# A PNG carries no text layer, so any extracted text proves OCR ran. Standalone images
# are OCR'd by default (no per-request config needed). Skipped when OCR is unavailable
# (minimal image / no tesseract); hard failure only when TIKA_UAT_REQUIRE_OCR is set
# (the -full Docker image, which ships tesseract).
OCR_OUT=$(curl -s -X PUT -T "$OCRPNG" "$BASE/tika/text")
if printf '%s' "$OCR_OUT" | grep -qiF "The quick"; then
  ok "T30 OCR PUT /tika/text (image -> 'The quick brown fox')"
elif [[ -n "$REQUIRE_OCR" ]]; then
  bad "T30 OCR PUT /tika/text" "OCR text 'The quick' (tesseract required)" "$OCR_OUT"
else
  skip "T30 OCR PUT /tika/text -- no OCR text (tesseract not available on server)"
fi

# --- INFERENCE (conditional: server started with uat-inference-config.json + mock engine) ---
# The mock engine (MockInferenceServer.java) stands in for a hosted OCR model and an
# embedding model. These checks prove the wiring between tika-server, its forked worker
# and an engine: config load, the text-recognizers list, the four binding kinds, the
# per-request switches, and ffmpeg where the image ships it.
if [[ -n "$INFERENCE" ]]; then
  # T40: the mock OCR model is the text recognizer for a standalone image; its markdown
  # comes back as text, and the HTML table it emits is parsed, not escaped.
  OCR_OUT=$(curl -s -X PUT -T "$OCRPNG" "$BASE/tika/text")
  assert_contains "T40 mock OCR PUT /tika/text (image -> mock text)" "The quick brown fox" "$OCR_OUT"
  OCR_XML=$(curl -s -X PUT -T "$OCRPNG" "$BASE/tika/xml")
  assert_contains "T41 mock OCR HTML table parsed" "<table>" "$OCR_XML"
  if printf '%s' "$OCR_XML" | grep -qF '&lt;table'; then
    bad "T41b mock OCR table not escaped" "no &lt;table" "escaped tags in output"
  else
    ok "T41b mock OCR table not escaped"
  fi

  # T42: the IMAGES binding puts a vector on the image; the TEXT binding one on its text.
  IMG_META=$(curl -s -X PUT -T "$OCRPNG" -H 'Accept: application/json' "$BASE/rmeta")
  assert_contains "T42 IMAGES binding: tk:chunks on /rmeta" '"tk:chunks"' "$IMG_META"
  # tk:chunks is a JSON string inside the metadata JSON, so its quotes are escaped on the wire
  assert_contains "T42b IMAGES binding: producer pictures" '\"producer\":\"pictures\"' "$IMG_META"
  TXT_META=$(curl -s -X PUT -T "$HTML" -H 'Accept: application/json' "$BASE/rmeta")
  assert_contains "T43 TEXT binding: producer text on an html doc" '\"producer\":\"text\"' "$TXT_META"

  # T44: per-request switches (allowPerRequestConfig is on in the UAT config): the
  # recognizer off removes the OCR text; a bindings subset runs only that binding.
  OFF=$(curl -s -o /tmp/uat-t44.out -w '%{http_code}' -X POST -F "file=@$OCRPNG" \
        -F 'config={"parse-context":{"text-recognizers":{"enabled":false}}}' "$BASE/tika/config/text")
  if [[ "$OFF" != "200" ]]; then
    bad "T44 text-recognizers.enabled=false per request" "HTTP 200" "HTTP $OFF"
  elif grep -qF "The quick brown fox" /tmp/uat-t44.out; then
    bad "T44 text-recognizers.enabled=false per request" "no OCR text" "OCR text present"
  else
    ok "T44 text-recognizers.enabled=false per request"
  fi
  SUBSET_CODE=$(curl -s -o /tmp/uat-t45.out -w '%{http_code}' -X POST -F "file=@$OCRPNG" \
        -F 'config={"parse-context":{"inference":{"bindings":["text"]}}}' \
        -H 'Accept: application/json' "$BASE/rmeta/config")
  if [[ "$SUBSET_CODE" != "200" ]]; then
    bad "T45 inference.bindings subset per request" "HTTP 200" "HTTP $SUBSET_CODE"
  elif ! grep -qF '\"producer\":\"text\"' /tmp/uat-t45.out; then
    bad "T45 inference.bindings subset per request" "text chunk present" "no text chunk"
  elif grep -qF '\"producer\":\"pictures\"' /tmp/uat-t45.out; then
    bad "T45 inference.bindings subset per request" "no pictures chunk" "pictures binding ran"
  else
    ok "T45 inference.bindings subset per request"
  fi

  # T46: MEDIA bindings need ffmpeg on the server. A 3 s clip with sound gives one
  # segment per channel sharing a correlator. Hard failure only with TIKA_UAT_REQUIRE_MEDIA.
  if [[ -f "$VIDEO" ]]; then
    VID_META=$(curl -s -X PUT -T "$VIDEO" -H 'Accept: application/json' "$BASE/rmeta")
    if printf '%s' "$VID_META" | grep -qF '\"producer\":\"video\"' \
       && printf '%s' "$VID_META" | grep -qF '\"producer\":\"audio\"' \
       && printf '%s' "$VID_META" | grep -qF '\"correlator\":\"t:0-3000\"'; then
      ok "T46 MEDIA bindings: video + audio segment vectors (ffmpeg)"
    elif [[ -n "$REQUIRE_MEDIA" ]]; then
      bad "T46 MEDIA bindings" "video and audio chunks with correlator t:0-3000 (ffmpeg required)" "$(printf '%s' "$VID_META" | head -c 400)"
    else
      skip "T46 MEDIA bindings -- no segment vectors (ffmpeg not available on server)"
    fi
  elif [[ "${TIKA_UAT_REQUIRE_MEDIA:-}" == "1" ]]; then
    bad "T46 MEDIA bindings" "$VIDEO present (TIKA_UAT_REQUIRE_MEDIA=1)" "missing"
  else
    skip "T46 MEDIA bindings -- $VIDEO missing"
  fi

  # T47: the mock started with --flaky refuses every other POST with 429 first, as a
  # concurrency-capped engine does; the checks above passed only if the client retried.
  # The mock's /stats says whether refusals happened at all.
  STATS=$(curl -s --max-time 5 "$MOCK_URL/stats" || true)
  REFUSED=$(printf '%s' "$STATS" | sed -n 's/.*"refused":\([0-9]*\).*/\1/p')
  if [[ -z "$REFUSED" ]]; then
    skip "T47 engine 429 retried -- mock /stats unreachable at $MOCK_URL"
  elif [[ "$REFUSED" == "0" ]]; then
    skip "T47 engine 429 retried -- mock not started with --flaky (no refusals)"
  else
    ok "T47 engine 429 retried ($REFUSED refusals absorbed by the client's retries)"
  fi
else
  skip "T40-T47 inference checks -- TIKA_UAT_INFERENCE not set"
fi

echo "== UAT done: $PASS passed, $FAIL failed, $SKIP skipped =="
if [[ $FAIL -gt 0 ]]; then
  printf 'FAILED: %s\n' "${FAILED_NAMES[*]}"
  exit 1
fi
exit 0
