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

import java.util.HashMap;
import java.util.Map;

import org.xml.sax.Attributes;
import org.xml.sax.ContentHandler;
import org.xml.sax.SAXException;
import org.xml.sax.helpers.AttributesImpl;

import org.apache.tika.sax.ContentHandlerDecorator;

/**
 * Reports the Strict OOXML namespaces of elements and attributes as their
 * Transitional equivalents, so that a handler need only know the Transitional ones.
 */
class StrictNamespaceHandler extends ContentHandlerDecorator {

    private final Map<String, String> mapped = new HashMap<>();
    // no Strict namespace declared so far: events pass through untouched
    private boolean strict;

    StrictNamespaceHandler(ContentHandler handler) {
        super(handler);
    }

    @Override
    public void startPrefixMapping(String prefix, String uri) throws SAXException {
        if (StrictOOXML.isStrictNamespace(uri)) {
            strict = true;
        }
        super.startPrefixMapping(prefix, map(uri));
    }

    @Override
    public void startElement(String uri, String localName, String name, Attributes atts)
            throws SAXException {
        if (!strict) {
            super.startElement(uri, localName, name, atts);
            return;
        }
        super.startElement(map(uri), localName, name, map(atts));
    }

    @Override
    public void endElement(String uri, String localName, String name) throws SAXException {
        super.endElement(strict ? map(uri) : uri, localName, name);
    }

    private String map(String uri) {
        if (!strict || !StrictOOXML.isStrictNamespace(uri)) {
            return uri;
        }
        return mapped.computeIfAbsent(uri, StrictOOXML::transitionalNamespace);
    }

    private Attributes map(Attributes atts) {
        int first = -1;
        for (int i = 0; i < atts.getLength(); i++) {
            if (StrictOOXML.isStrictNamespace(atts.getURI(i))) {
                first = i;
                break;
            }
        }
        if (first < 0) {
            return atts;
        }
        AttributesImpl copy = new AttributesImpl(atts);
        for (int i = first; i < copy.getLength(); i++) {
            copy.setURI(i, map(copy.getURI(i)));
        }
        return copy;
    }
}
