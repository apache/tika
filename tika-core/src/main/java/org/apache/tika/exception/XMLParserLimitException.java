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
package org.apache.tika.exception;

import java.util.regex.Pattern;

import org.xml.sax.SAXException;
import org.xml.sax.SAXParseException;

/**
 * The XML parser stopped at one of its processing limits (entity size, element depth, ...):
 * the document was not read to its end. Tika sets none of these limits; they come from the
 * JDK (the {@code jdk.xml.*} properties) or the XML library. Recognized for the JDK's parser
 * by the {@code JAXP000100nn} code that starts its message in every locale.
 *
 * @since Apache Tika 4.3.0
 */
public class XMLParserLimitException extends SAXException {

    private static final long serialVersionUID = 1L;

    private static final Pattern JDK_LIMIT_CODE = Pattern.compile("^JAXP000100\\d\\d\\b");

    private static final int MAX_DEPTH = 100;

    public XMLParserLimitException(SAXParseException cause) {
        super(cause.getMessage(), cause);
    }

    /**
     * @return an XMLParserLimitException if the parser stopped at a limit, else the argument
     */
    public static SAXException wrapIfLimit(SAXException e) {
        if (e instanceof SAXParseException && e.getMessage() != null &&
                JDK_LIMIT_CODE.matcher(e.getMessage()).find()) {
            return new XMLParserLimitException((SAXParseException) e);
        }
        return e;
    }

    /**
     * Rethrows the exception or one of its causes if it is an XMLParserLimitException.
     */
    public static void throwIfLimitReached(Throwable t) throws XMLParserLimitException {
        for (int depth = 0; t != null && depth < MAX_DEPTH; depth++, t = t.getCause()) {
            if (t instanceof XMLParserLimitException) {
                throw (XMLParserLimitException) t;
            }
        }
    }
}
