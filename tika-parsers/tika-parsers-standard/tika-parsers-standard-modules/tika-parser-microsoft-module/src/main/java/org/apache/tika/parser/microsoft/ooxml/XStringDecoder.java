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
package org.apache.tika.parser.microsoft.ooxml;

/**
 * Decodes the {@code _xHHHH_} escapes of SpreadsheetML strings (ST_Xstring), as POI's
 * {@code XSSFRichTextString.utfDecode} does: {@code _x000D_} is a carriage return, and
 * {@code _x005F_} is the underscore of a literal {@code _xHHHH_}.
 */
final class XStringDecoder {

    private static final int ESCAPE_LENGTH = 7;

    private XStringDecoder() {
    }

    static String decode(String s) {
        if (s == null || !s.contains("_x")) {
            return s;
        }
        StringBuilder sb = new StringBuilder(s);
        decode(sb, 0);
        return sb.toString();
    }

    /**
     * Decodes in place, from {@code from} to the end.
     */
    static void decode(StringBuilder sb, int from) {
        int i = sb.indexOf("_x", from);
        while (i >= 0 && i + ESCAPE_LENGTH <= sb.length()) {
            int c = sb.charAt(i + ESCAPE_LENGTH - 1) == '_' ? hex(sb, i + 2) : -1;
            if (c >= 0) {
                sb.replace(i, i + ESCAPE_LENGTH, String.valueOf((char) c));
                i = sb.indexOf("_x", i + 1);
            } else {
                i = sb.indexOf("_x", i + 2);
            }
        }
    }

    private static int hex(StringBuilder sb, int start) {
        int result = 0;
        for (int i = start; i < start + 4; i++) {
            int digit = Character.digit(sb.charAt(i), 16);
            // Character.digit also takes non-ASCII digits
            if (digit < 0 || sb.charAt(i) > 'f') {
                return -1;
            }
            result = result << 4 | digit;
        }
        return result;
    }
}
