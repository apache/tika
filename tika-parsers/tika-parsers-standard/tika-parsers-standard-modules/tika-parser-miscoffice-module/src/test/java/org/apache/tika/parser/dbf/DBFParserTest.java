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
package org.apache.tika.parser.dbf;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.fail;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;

import org.apache.commons.io.IOUtils;
import org.junit.jupiter.api.Test;

import org.apache.tika.TikaTest;
import org.apache.tika.detect.EncodingDetector;
import org.apache.tika.detect.OverrideEncodingDetector;
import org.apache.tika.exception.TikaException;
import org.apache.tika.io.TikaInputStream;
import org.apache.tika.metadata.HttpHeaders;
import org.apache.tika.metadata.Metadata;
import org.apache.tika.metadata.TikaCoreProperties;
import org.apache.tika.parser.ParseContext;
import org.apache.tika.parser.Parser;

public class DBFParserTest extends TikaTest {

    @Test
    public void testBasic() throws Exception {
        XMLResult r = getXML("testDBF.dbf");
        assertEquals(DBFReader.Version.FOXBASE_PLUS.getFullMimeString(),
                r.metadata.get(HttpHeaders.CONTENT_TYPE));
        assertEquals("2016-05-24T00:00:00Z", r.metadata.get(TikaCoreProperties.MODIFIED));
        assertEquals("UTF-8", r.metadata.get(HttpHeaders.CONTENT_ENCODING));

        String xml = r.xml.replaceAll("[\\t\\r\\n]", " ");
        //header
        assertContains(
                "<thead> <th>TEXT_FIELD</th> <th>NUMERIC_FI</th> <th>DATE_FIELD</th></thead>", xml);
        //look for contents
        assertContains("普林斯顿大学", xml);
        assertContains("\u0627\u0645\u0639\u0629", xml);
        assertContains("05/26/2016", xml);
        assertContains("<td>4.0</td>", xml);
        //make sure there is no problem around row 10
        //where we're buffering
        assertContains("<td>8.0</td>", xml);
        assertContains("<td>9.0</td>", xml);
        assertContains("<td>10.0</td>", xml);
        assertContains("<td>11.0</td>", xml);
        assertContains("<td>licour</td>", xml);
    }

    @Test
    public void testConfiguredEncodingDetector() throws Exception {
        Parser p = new DBFParser(new OverrideEncodingDetector(StandardCharsets.ISO_8859_1));
        XMLResult r = getXML("testDBF.dbf", p, new Metadata());
        assertEquals("ISO-8859-1", r.metadata.get(HttpHeaders.CONTENT_ENCODING));

        ParseContext context = new ParseContext();
        context.set(EncodingDetector.class,
                new OverrideEncodingDetector(StandardCharsets.UTF_16LE));
        r = getXML("testDBF.dbf", p, new Metadata(), context);
        assertEquals("UTF-16LE", r.metadata.get(HttpHeaders.CONTENT_ENCODING));
    }

    @Test
    public void testLongCharacterColumn() throws Exception {
        //TIKA-5118: the length of the second column, 300 bytes, takes two bytes
        String xml = getXML("testDBF_longCharColumn.dbf").xml;
        assertContains("<th>NAME</th>", xml);
        assertContains("<th>NOTE</th>", xml);
        assertContains("<td>first</td>", xml);
        assertContains("<td>note in a 300 byte column</td>", xml);
        assertContains("<td>second</td>", xml);
        assertContains("<td>another note</td>", xml);
    }

    @Test
    public void testZeroAsRecordMark() throws Exception {
        //TIKA-5118: the records start with a zero byte, not with a space
        String xml = getXML("testDBF_zeroRecordMark.dbf").xml;
        assertContains("<td>first</td>", xml);
        assertContains("<td>short note</td>", xml);
        assertContains("<td>second</td>", xml);
        assertContains("<td>another note</td>", xml);
    }

    @Test
    public void testStrayDecimalCountInCharacterColumn() throws Exception {
        //TIKA-5118: the first column, of 10 bytes, has a 1 in the byte of the decimal count,
        //which would make it a column of 266 bytes in a record of 310
        String xml = getXML("testDBF_strayDecimalCount.dbf").xml.replaceAll("[\\t\\r\\n]", " ");
        assertContains("<thead> <th>NAME</th> <th>NOTE</th> <th>CITY</th></thead>", xml);
        assertContains("<td>first</td> <td>note in a 200 byte column</td> <td>city one</td>", xml);
        assertContains("<td>second</td> <td>another note</td> <td>city two</td>", xml);
    }

    @Test
    public void testFieldLengthsThatDoNotMatchRecordLength() throws Exception {
        //TIKA-5118: a stray decimal count in the first column and a second column of
        //300 bytes: neither the one byte lengths nor the two byte lengths fill the record
        TikaException e = assertThrows(TikaException.class,
                () -> getXML("testDBF_strayDecimalCountAndLongColumn.dbf"));
        assertContains("do not match the record length", e.getMessage());
    }

    @Test
    public void testZeroAfterLastRecord() throws Exception {
        //TIKA-5118: the zeros after the two records of the header are not more records
        String xml = getXML("testDBF_zeroPadding.dbf").xml;
        assertContains("<td>first</td>", xml);
        assertContains("<td>short note</td>", xml);
        assertContains("<td>second</td>", xml);
        assertContains("<td>another note</td>", xml);
        assertEquals(2, xml.split("<tr>", -1).length - 1);
    }

    @Test
    public void testGB18030Encoded() throws Exception {
        XMLResult r = getXML("testDBF_gb18030.dbf");
        assertEquals(DBFReader.Version.FOXBASE_PLUS.getFullMimeString(),
                r.metadata.get(HttpHeaders.CONTENT_TYPE));
        assertContains("虽然该", r.xml);
    }

    @Test
    public void testTruncated() throws Exception {
        Parser p = new DBFParser();
        //should throw exception for truncation in header
        for (int i = 1; i < 129; i++) {
            try {
                XMLResult r = getXML(truncate("testDBF.dbf", i), p, new Metadata());
                fail("Should have thrown exception for truncation in header: " + i);
            } catch (IOException | TikaException e) {
                //ok -- expected
            } catch (Throwable e) {
                fail("Should only throw IOExceptions or TikaExceptions");
            }
        }
        //default don't throw exception for truncation while reading body
        for (int i = 129; i < 204; i++) {
            try {
                XMLResult r = getXML(truncate("testDBF.dbf", i), p, new Metadata());
            } catch (IOException | TikaException e) {
                fail("Shouldn't have thrown exception for truncation while reading cells: " + i);
                e.printStackTrace();
            }
        }
        try {
            DBFReader.STRICT = true;
            //if strict is true throw exception for truncation in body
            for (int i = 129; i < 204; i++) {
                try {
                    XMLResult r = getXML(truncate("testDBF.dbf", i), p, new Metadata());
                    fail("Should have thrown exception for truncation while reading cells: " + i);
                } catch (IOException | TikaException e) {
                    //swallow
                }
            }
        } finally {
            //reset for other tests
            DBFReader.STRICT = false;
        }
    }

    @Test
    public void testSpecificTruncated() throws Exception {
        XMLResult r = getXML(truncate("testDBF.dbf", 781), AUTO_DETECT_PARSER, new Metadata());
        String xml = r.xml.replaceAll("[\\t\\r\\n]", " ");

        //if you don't keep track of bytes read, you could get content from prev row
        assertNotContained("holt red hath in every", xml);
        assertNotContained("<td>holt</td> <td>18.0</td>", xml);
        //check that the last row ends with holt but is correctly formatted
        assertContains("<td>holt</td> <td /> <td /></tr>", xml);
    }

    @Test
    public void testVariants() throws Exception {
        ByteArrayOutputStream bos = new ByteArrayOutputStream();
        try (TikaInputStream tis = getResourceAsStream("/test-documents/testDBF.dbf")) {
            IOUtils.copy(tis, bos);
        }
        byte[] bytes = bos.toByteArray();

        for (DBFReader.Version version : DBFReader.Version.values()) {
            //this cast happens to work because of the range of possible values
            bytes[0] = (byte) version.getId();
            XMLResult r = getXML(TikaInputStream.get(bytes), AUTO_DETECT_PARSER, new Metadata());
            assertEquals(version.getFullMimeString(), r.metadata.get(HttpHeaders.CONTENT_TYPE));
        }
    }

/*
commented out until we get permission to add the test file
    @Test
    public void testEncodingInHeaderAndDateTime() throws Exception {
        XMLResult r = getXML("prem2007_2.dbf");
        String xml = r.xml.replaceAll("[\\r\\n\\t]", " ");
        assertEquals("application/x-dbf; dbf_version=Visual_FoxPro",
        r.metadata.get(HttpHeaders.CONTENT_TYPE));
        assertContains("<th>莉こ晤鎢</th>", xml);//header
        assertContains("<td>齠褕</td>", xml);//content
        assertContains("<td>2010-04-20T00:00:00Z</td>", xml);
    }
*/

}
