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

import org.apache.poi.openxml4j.exceptions.InvalidFormatException;
import org.apache.poi.openxml4j.opc.OPCPackage;
import org.apache.poi.openxml4j.opc.PackagePart;
import org.apache.poi.openxml4j.opc.PackageRelationshipCollection;
import org.xml.sax.Attributes;

/**
 * The namespaces and relationship types of Strict OOXML (ISO/IEC 29500 Strict), which
 * differ from the Transitional ones that most files use.
 */
final class StrictOOXML {

    private static final String SPREADSHEETML_NS =
            "http://schemas.openxmlformats.org/spreadsheetml/2006/main";
    private static final String STRICT_SPREADSHEETML_NS =
            "http://purl.oclc.org/ooxml/spreadsheetml/main";
    private static final String RELATIONSHIPS =
            "http://schemas.openxmlformats.org/officeDocument/2006/relationships";
    private static final String STRICT_RELATIONSHIPS =
            "http://purl.oclc.org/ooxml/officeDocument/relationships";

    private StrictOOXML() {
    }

    static boolean isSpreadsheetML(String uri) {
        return SPREADSHEETML_NS.equals(uri) || STRICT_SPREADSHEETML_NS.equals(uri);
    }

    /**
     * @return the {@code r:id} of an element, in either namespace
     */
    static String relationshipId(Attributes atts) {
        String id = atts.getValue(RELATIONSHIPS, "id");
        return id != null ? id : atts.getValue(STRICT_RELATIONSHIPS, "id");
    }

    /**
     * @return the part's relationships of the Transitional type or, if it has none, of
     * the matching Strict type
     */
    static PackageRelationshipCollection relationships(PackagePart part, String type)
            throws InvalidFormatException {
        PackageRelationshipCollection rels = part.getRelationshipsByType(type);
        String strict = strictType(type);
        if (strict == null || (rels != null && !rels.isEmpty())) {
            return rels;
        }
        return part.getRelationshipsByType(strict);
    }

    static PackageRelationshipCollection relationships(OPCPackage pkg, String type) {
        PackageRelationshipCollection rels = pkg.getRelationshipsByType(type);
        String strict = strictType(type);
        if (strict == null || (rels != null && !rels.isEmpty())) {
            return rels;
        }
        return pkg.getRelationshipsByType(strict);
    }

    private static String strictType(String type) {
        if (!type.startsWith(RELATIONSHIPS + "/")) {
            return null;
        }
        return STRICT_RELATIONSHIPS + type.substring(RELATIONSHIPS.length());
    }
}
