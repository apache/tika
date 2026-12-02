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
package org.apache.tika.utils;

import java.io.StringReader;

import org.w3c.dom.Document;
import org.xml.sax.helpers.DefaultHandler;

import org.apache.tika.exception.XMLParserLimitException;
import org.apache.tika.parser.ParseContext;

/**
 * Parses each case in {@link JdkXmlLimitFlagsTest} through XMLReaderUtils, in a JVM started with
 * the flags under test, and prints {@code case<TAB>SAX|DOM<TAB>OK|LIMIT|ERROR<TAB>chars}.
 */
public class JdkXmlLimitFlagsProbe {

    public static void main(String[] args) throws Exception {
        for (String name : JdkXmlLimitFlagsTest.CASES.keySet()) {
            String xml = JdkXmlLimitFlagsTest.CASES.get(name);
            long[] chars = new long[1];
            String sax;
            try {
                XMLReaderUtils.parseSAX(new StringReader(xml), new DefaultHandler() {
                    @Override
                    public void characters(char[] ch, int start, int length) {
                        chars[0] += length;
                    }
                }, new ParseContext());
                sax = "OK";
            } catch (XMLParserLimitException e) {
                sax = "LIMIT";
            } catch (Exception e) {
                sax = "ERROR " + e;
            }
            System.out.println(name + "\tSAX\t" + sax + "\t" + chars[0]);
            String dom;
            long domChars = 0;
            try {
                Document doc = XMLReaderUtils.buildDOM(new StringReader(xml), new ParseContext());
                domChars = doc.getDocumentElement().getTextContent().length();
                dom = "OK";
            } catch (XMLParserLimitException e) {
                dom = "LIMIT";
            } catch (Exception e) {
                dom = "ERROR " + e;
            }
            System.out.println(name + "\tDOM\t" + dom + "\t" + domChars);
        }
    }
}
