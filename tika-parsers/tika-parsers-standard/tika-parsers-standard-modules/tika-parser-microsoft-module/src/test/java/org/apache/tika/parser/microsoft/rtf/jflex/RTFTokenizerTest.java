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
package org.apache.tika.parser.microsoft.rtf.jflex;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.StringReader;
import java.util.ArrayList;
import java.util.List;
import java.util.Random;

import org.junit.jupiter.api.Test;

public class RTFTokenizerTest {

    private List<RTFToken> tokenize(String input) throws Exception {
        RTFTokenizer tokenizer = new RTFTokenizer(new StringReader(input));
        List<RTFToken> tokens = new ArrayList<>();
        RTFToken tok;
        while ((tok = tokenizer.yylex()) != null) {
            if (tok.getType() == RTFTokenType.EOF) {
                break;
            }
            // copy token since it's reused
            RTFToken copy = new RTFToken();
            if (tok.getType() == RTFTokenType.TEXT || tok.getType() == RTFTokenType.CONTROL_SYMBOL
                    || tok.getType() == RTFTokenType.BIN_DATA) {
                copy.setChar(tok.getType(), tok.getChar());
            } else {
                copy.set(tok.getType(), tok.getName(), tok.getParameter(), tok.hasParameter());
            }
            tokens.add(copy);
        }
        return tokens;
    }

    @Test
    public void testGroupOpenClose() throws Exception {
        List<RTFToken> tokens = tokenize("{}");
        assertEquals(2, tokens.size());
        assertEquals(RTFTokenType.GROUP_OPEN, tokens.get(0).getType());
        assertEquals(RTFTokenType.GROUP_CLOSE, tokens.get(1).getType());
    }

    @Test
    public void testControlWord() throws Exception {
        List<RTFToken> tokens = tokenize("\\rtf1");
        assertEquals(1, tokens.size());
        assertEquals(RTFTokenType.CONTROL_WORD, tokens.get(0).getType());
        assertEquals("rtf", tokens.get(0).getName());
        assertEquals(1, tokens.get(0).getParameter());
        assertTrue(tokens.get(0).hasParameter());
    }

    @Test
    public void testControlWordNoParam() throws Exception {
        List<RTFToken> tokens = tokenize("\\ansi");
        assertEquals(1, tokens.size());
        assertEquals(RTFTokenType.CONTROL_WORD, tokens.get(0).getType());
        assertEquals("ansi", tokens.get(0).getName());
        assertFalse(tokens.get(0).hasParameter());
    }

    @Test
    public void testControlWordNegativeParam() throws Exception {
        List<RTFToken> tokens = tokenize("\\u-4321");
        assertEquals(1, tokens.size());
        assertEquals(RTFTokenType.UNICODE_ESCAPE, tokens.get(0).getType());
        // -4321 → 65536 - 4321 = 61215
        assertEquals(61215, tokens.get(0).getParameter());
    }

    @Test
    public void testHexEscape() throws Exception {
        List<RTFToken> tokens = tokenize("\\'e9");
        assertEquals(1, tokens.size());
        assertEquals(RTFTokenType.HEX_ESCAPE, tokens.get(0).getType());
        assertEquals(0xe9, tokens.get(0).getHexValue());
    }

    @Test
    public void testUnicodeEscape() throws Exception {
        List<RTFToken> tokens = tokenize("\\u8212");
        assertEquals(1, tokens.size());
        assertEquals(RTFTokenType.UNICODE_ESCAPE, tokens.get(0).getType());
        assertEquals(8212, tokens.get(0).getParameter());
    }

    @Test
    public void testBinControl() throws Exception {
        List<RTFToken> tokens = tokenize("\\bin1024");
        assertEquals(1, tokens.size());
        assertEquals(RTFTokenType.BIN, tokens.get(0).getType());
        assertEquals(1024, tokens.get(0).getParameter());
    }

    @Test
    public void testControlSymbol() throws Exception {
        List<RTFToken> tokens = tokenize("\\~");
        assertEquals(1, tokens.size());
        assertEquals(RTFTokenType.CONTROL_SYMBOL, tokens.get(0).getType());
        assertEquals('~', tokens.get(0).getChar());
    }

    @Test
    public void testEscapedBraces() throws Exception {
        List<RTFToken> tokens = tokenize("\\{\\}\\\\");
        assertEquals(3, tokens.size());
        assertEquals(RTFTokenType.CONTROL_SYMBOL, tokens.get(0).getType());
        assertEquals('{', tokens.get(0).getChar());
        assertEquals(RTFTokenType.CONTROL_SYMBOL, tokens.get(1).getType());
        assertEquals('}', tokens.get(1).getChar());
        assertEquals(RTFTokenType.CONTROL_SYMBOL, tokens.get(2).getType());
        assertEquals('\\', tokens.get(2).getChar());
    }

    @Test
    public void testText() throws Exception {
        List<RTFToken> tokens = tokenize("Hello");
        assertEquals(5, tokens.size()); // one char at a time
        for (RTFToken t : tokens) {
            assertEquals(RTFTokenType.TEXT, t.getType());
        }
        StringBuilder sb = new StringBuilder();
        for (RTFToken t : tokens) {
            sb.append(t.getChar());
        }
        assertEquals("Hello", sb.toString());
    }

    @Test
    public void testCrLf() throws Exception {
        List<RTFToken> tokens = tokenize("a\r\nb");
        assertEquals(3, tokens.size());
        assertEquals(RTFTokenType.TEXT, tokens.get(0).getType());
        assertEquals(RTFTokenType.CRLF, tokens.get(1).getType());
        assertEquals(RTFTokenType.TEXT, tokens.get(2).getType());
    }

    @Test
    public void testIgnorableDestination() throws Exception {
        // {  \*  \htmltag84_  <  p  >  }
        // The space after \htmltag84 is consumed as the control word delimiter
        List<RTFToken> tokens = tokenize("{\\*\\htmltag84 <p>}");
        assertEquals(RTFTokenType.GROUP_OPEN, tokens.get(0).getType());
        assertEquals(RTFTokenType.CONTROL_SYMBOL, tokens.get(1).getType());
        assertEquals('*', tokens.get(1).getChar());
        assertEquals(RTFTokenType.CONTROL_WORD, tokens.get(2).getType());
        assertEquals("htmltag", tokens.get(2).getName());
        assertEquals(84, tokens.get(2).getParameter());
        // remaining tokens are < p > }
        assertEquals(RTFTokenType.TEXT, tokens.get(3).getType());
        assertEquals('<', tokens.get(3).getChar());
        assertEquals(RTFTokenType.TEXT, tokens.get(4).getType());
        assertEquals('p', tokens.get(4).getChar());
        assertEquals(RTFTokenType.TEXT, tokens.get(5).getType());
        assertEquals('>', tokens.get(5).getChar());
        assertEquals(RTFTokenType.GROUP_CLOSE, tokens.get(6).getType());
        assertEquals(7, tokens.size());
    }

    @Test
    public void testMixedRtf() throws Exception {
        String rtf = "{\\rtf1\\ansi\\ansicpg1252 Hello}";
        List<RTFToken> tokens = tokenize(rtf);
        // { \rtf1 \ansi \ansicpg1252 SPACE H e l l o }
        assertEquals(RTFTokenType.GROUP_OPEN, tokens.get(0).getType());
        assertEquals(RTFTokenType.CONTROL_WORD, tokens.get(1).getType());
        assertEquals("rtf", tokens.get(1).getName());
        assertEquals(1, tokens.get(1).getParameter());
        assertEquals(RTFTokenType.CONTROL_WORD, tokens.get(2).getType());
        assertEquals("ansi", tokens.get(2).getName());
        assertEquals(RTFTokenType.CONTROL_WORD, tokens.get(3).getType());
        assertEquals("ansicpg", tokens.get(3).getName());
        assertEquals(1252, tokens.get(3).getParameter());
    }

    @Test
    public void testBinPayloadIsNotTokenized() throws Exception {
        // \1 is the 2-char payload, not a control sequence
        List<RTFToken> tokens = tokenize("{\\rtf1\\bin2 \\1}");
        assertEquals(6, tokens.size());
        assertEquals(RTFTokenType.BIN, tokens.get(2).getType());
        assertEquals(2, tokens.get(2).getParameter());
        assertEquals(RTFTokenType.BIN_DATA, tokens.get(3).getType());
        assertEquals('\\', tokens.get(3).getChar());
        assertEquals(RTFTokenType.BIN_DATA, tokens.get(4).getType());
        assertEquals('1', tokens.get(4).getChar());
        assertEquals(RTFTokenType.GROUP_CLOSE, tokens.get(5).getType());
    }

    @Test
    public void testBinPayloadHidesBraces() throws Exception {
        List<RTFToken> tokens = tokenize("{\\bin3 }{\n}");
        assertEquals(6, tokens.size());
        for (int i = 2; i < 5; i++) {
            assertEquals(RTFTokenType.BIN_DATA, tokens.get(i).getType());
        }
        assertEquals('\n', tokens.get(4).getChar());
        assertEquals(RTFTokenType.GROUP_CLOSE, tokens.get(5).getType());
    }

    @Test
    public void testBinZeroAndTruncated() throws Exception {
        List<RTFToken> tokens = tokenize("\\bin0 a");
        assertEquals(RTFTokenType.TEXT, tokens.get(1).getType());
        // payload shorter than declared
        tokens = tokenize("\\bin100 ab");
        assertEquals(3, tokens.size());
    }

    @Test
    public void testBackslashBeforeNonLetter() throws Exception {
        // none of these matched a rule before; JFlex throws an Error on no match
        List<RTFToken> tokens = tokenize("\\1\\\r\\\n\\");
        assertEquals(3, tokens.size());
        assertEquals('1', tokens.get(0).getChar());
        assertEquals('\r', tokens.get(1).getChar());
        assertEquals('\n', tokens.get(2).getChar());
        for (RTFToken t : tokens) {
            assertEquals(RTFTokenType.CONTROL_SYMBOL, t.getType());
        }
    }

    @Test
    public void testBinCountSaturatesAndTruncationIsReported() throws Exception {
        // the count overflows int; it must not wrap to a small or negative number
        RTFTokenizer tokenizer = new RTFTokenizer(new StringReader("\\bin99999999999 ab"));
        RTFToken tok = tokenizer.yylex();
        assertEquals(RTFTokenType.BIN, tok.getType());
        assertEquals(Integer.MAX_VALUE, tok.getParameter());
        assertEquals(RTFTokenType.BIN_DATA, tokenizer.yylex().getType());
        assertEquals(RTFTokenType.BIN_DATA, tokenizer.yylex().getType());
        assertEquals(RTFTokenType.EOF, tokenizer.yylex().getType());
        assertTrue(tokenizer.isBinTruncated());

        tokenizer = new RTFTokenizer(new StringReader("\\bin2 ab}"));
        while (tokenizer.yylex().getType() != RTFTokenType.EOF) {
            // drain
        }
        assertFalse(tokenizer.isBinTruncated());
    }

    @Test
    public void testRandomInputNeverThrowsError() throws Exception {
        // RTF-heavy alphabet so backslash/brace/digit combinations are common
        String alphabet = "\\\\\\{}'0123456789binuab-* \r\n\u0000\u00ff";
        long seed = 5084;
        Random random = new Random(seed);
        for (int i = 0; i < 2000; i++) {
            StringBuilder sb = new StringBuilder();
            int len = random.nextInt(64);
            for (int j = 0; j < len; j++) {
                sb.append(alphabet.charAt(random.nextInt(alphabet.length())));
            }
            try {
                tokenize(sb.toString());
            } catch (Throwable t) {
                throw new AssertionError("seed=" + seed + " input=" + sb, t);
            }
        }
    }
}
