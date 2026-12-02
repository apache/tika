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

import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import javax.xml.parsers.SAXParser;

import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import org.apache.tika.TikaTest;
import org.apache.tika.exception.TikaException;
import org.apache.tika.exception.XMLParserLimitException;
import org.apache.tika.parser.ParseContext;
import org.apache.tika.utils.XMLReaderUtils;

/**
 * A part cut short by an XML parser limit fails the parse; it is not a warning.
 */
public class OOXMLParserLimitTest extends TikaTest {

    @ParameterizedTest
    @ValueSource(strings = {"testWORD.docx", "testEXCEL.xlsx", "testPPT.pptx"})
    public void testLimitFailsTheParse(String file) throws Exception {
        // a parser of our own: a system property would leak into POI's cached factories
        SAXParser saxParser = XMLReaderUtils.getSAXParser();
        saxParser.setProperty("jdk.xml.maxElementDepth", 3);
        ParseContext context = new ParseContext();
        context.set(SAXParser.class, saxParser);
        TikaException e = assertThrows(TikaException.class, () -> getXML(file, context));
        boolean limit = false;
        for (Throwable t = e; t != null; t = t.getCause()) {
            limit |= t instanceof XMLParserLimitException;
        }
        assertTrue(limit, e.toString());
    }
}
