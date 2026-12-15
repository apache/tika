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

import java.io.EOFException;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Calendar;
import java.util.GregorianCalendar;
import java.util.List;
import java.util.Locale;
import java.util.TimeZone;

import org.apache.commons.io.IOUtils;

import org.apache.tika.exception.TikaException;
import org.apache.tika.io.EndianUtils;

class DBFFileHeader {

    private DBFReader.Version version;
    private Calendar lastModified;
    private int numRecords = -1;
    private short numBytesInHeader;
    private short numBytesInRecord;
    private DBFColumnHeader[] cols;

    public static DBFFileHeader parse(InputStream is) throws IOException, TikaException {
        DBFFileHeader header = new DBFFileHeader();

        int firstByte = is.read();
        header.version = DBFReader.getVersion(firstByte);
        if (header.version == null) {
            throw new TikaException("Unrecognized first byte in DBFFile: " + firstByte);
        }
        int lastModYear = is.read();
        int lastModMonth = is.read();
        int lastModDay = is.read();
        Calendar now = GregorianCalendar.getInstance(TimeZone.getTimeZone("UTC"), Locale.ROOT);

        //if this was last modified after the current year, assume
        //the file was created in 1900
        if (lastModYear + 2000 > now.get(Calendar.YEAR)) {
            lastModYear += 1900;
        } else {
            lastModYear += 2000;
        }
        Calendar lastModified = new GregorianCalendar(TimeZone.getTimeZone("UTC"), Locale.ROOT);
        lastModified.set(lastModYear, lastModMonth - 1, lastModDay, 0, 0, 0);
        header.lastModified = lastModified;

        header.numRecords = EndianUtils.readIntLE(is);
        header.numBytesInHeader = EndianUtils.readShortLE(is);
        header.numBytesInRecord = EndianUtils.readShortLE(is);
        IOUtils.skipFully(is, 20);//TODO: can get useful info out of here

        //the field descriptors go up to the 0x0D that ends the header
        int maxCols = header.numBytesInHeader / 32;
        List<DBFColumnHeader> headers = new ArrayList<>();
        int nextByte = is.read();
        while (nextByte != 13) {
            if (nextByte < 0) {
                throw new EOFException("File truncated in header");
            } else if (headers.size() >= maxCols) {
                throw new TikaException("Expected new line at end of header");
            }
            headers.add(readCol(nextByte, is));
            nextByte = is.read();
        }
        setFieldLengths(headers, header.numBytesInRecord - 1);

        int numCols = headers.size();
        header.cols = headers.toArray(new DBFColumnHeader[0]);

        long totalReadSoFar = 32 + (numCols * 32) + 1;
        //there can be extra bytes in the header
        long extraHeaderBytes = header.numBytesInHeader - totalReadSoFar;
        IOUtils.skipFully(is, extraHeaderBytes);
        return header;
    }

    /**
     * Sets the lengths of the columns, which must add up to the length of the record.
     * <p>
     * The length of a column is in byte 16 of its field descriptor. FoxPro and Clipper
     * store the length of a character column longer than 255 bytes in two bytes, 16 and 17:
     * a character column has no decimal count, which is what byte 17 holds for the other
     * types. The two bytes are used only if the one byte lengths do not fill the record,
     * so that a file with a stray value in byte 17 is read with its one byte lengths.
     *
     * @param cols         columns with the lengths taken from byte 16
     * @param recordLength length of the record without the byte of the deletion mark
     */
    private static void setFieldLengths(List<DBFColumnHeader> cols, int recordLength)
            throws TikaException {
        int total = 0;
        int longTotal = 0;
        int totalBeforeLastCol = 0;
        for (DBFColumnHeader col : cols) {
            totalBeforeLastCol = total;
            total += col.fieldLength;
            longTotal += getLongFieldLength(col);
        }
        if (total >= recordLength) {
            if (cols.size() > 1 && totalBeforeLastCol >= recordLength) {
                throw new TikaException(
                        "Field lengths (" + total + ") are greater than the record length (" +
                                recordLength + ")");
            }
            return;
        }
        if (longTotal != recordLength) {
            throw new TikaException(
                    "Field lengths (" + total + ") do not match the record length (" +
                            recordLength + ")");
        }
        for (DBFColumnHeader col : cols) {
            int longFieldLength = getLongFieldLength(col);
            if (longFieldLength != col.fieldLength) {
                //at most 65535, under DBFReader.MAX_FIELD_LENGTH
                col.fieldLength = longFieldLength;
                col.decimalCount = 0;
            }
        }
    }

    private static int getLongFieldLength(DBFColumnHeader col) {
        if (col.getColType() == DBFColumnHeader.ColType.C) {
            return col.fieldLength | (col.decimalCount << 8);
        }
        return col.fieldLength;
    }

    /**
     * @param firstByte first byte of the field descriptor, already read
     */
    private static DBFColumnHeader readCol(int firstByte, InputStream is)
            throws IOException, TikaException {
        byte[] fieldRecord = new byte[32];
        fieldRecord[0] = (byte) firstByte;
        IOUtils.readFully(is, fieldRecord, 1, fieldRecord.length - 1);

        DBFColumnHeader col = new DBFColumnHeader();
        col.name = new byte[11];
        System.arraycopy(fieldRecord, 0, col.name, 0, 10);

        int colType = fieldRecord[11] & 0xFF;
        if (colType < 0) {
            throw new IOException("File truncated before coltype in header");
        }
        col.setType(colType);
        col.fieldLength = fieldRecord[16] & 0xFF;
        if (col.fieldLength < 0) {
            throw new TikaException(
                    "Field length for column " + col.getName(StandardCharsets.US_ASCII) +
                            " is < 0");
        } else if (col.fieldLength > DBFReader.MAX_FIELD_LENGTH) {
            throw new TikaException("Field length (" + col.fieldLength +
                    ") is greater than DBReader.MAX_FIELD_LENGTH (" + DBFReader.MAX_FIELD_LENGTH +
                    ")");
        }
        col.decimalCount = fieldRecord[17] & 0xFF;
        return col;
    }

    DBFColumnHeader[] getCols() {
        return cols;
    }

    int getNumRecords() {
        return numRecords;
    }

    Calendar getLastModified() {
        return lastModified;
    }

    DBFReader.Version getVersion() {
        return version;
    }

    @Override
    public String toString() {
        return "DBFFileHeader{" + "lastModified=" + lastModified + ", numRecords=" + numRecords +
                ", numBytesInHeader=" + numBytesInHeader + ", numBytesInRecord=" +
                numBytesInRecord + ", cols=" + Arrays.toString(cols) + '}';
    }
}
