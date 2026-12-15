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
package org.apache.tika.inference;

import java.util.ArrayList;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * The markers markdown output starts each page, slide and sheet with: an HTML
 * comment on its own line, {@code <!-- page 3 -->}.
 */
final class UnitMarkers {

    static final String UNIT = "<!-- (?:page|slide|sheet) (\\d{1,9}) -->";

    private static final Pattern MARKER = Pattern.compile("(?m)^" + UNIT + "[ \\t]*$");

    private final String text;
    private final List<int[]> markers = new ArrayList<>(); // start, end, number

    UnitMarkers(String text) {
        this.text = text;
        if (text.contains("<!-- ")) {
            Matcher m = MARKER.matcher(text);
            while (m.find()) {
                markers.add(new int[]{m.start(), m.end(), Integer.parseInt(m.group(1))});
            }
        }
    }

    /** The text of {@code [from, to)} without its markers. */
    String strip(int from, int to) {
        StringBuilder sb = null;
        int pos = from;
        for (int[] marker : markers) {
            if (marker[0] < from || marker[1] > to) {
                continue;
            }
            if (sb == null) {
                sb = new StringBuilder(to - from);
            }
            sb.append(text, pos, marker[0]);
            pos = marker[1];
            // the blank line after a marker goes with it
            while (pos < to && (text.charAt(pos) == '\n' || text.charAt(pos) == '\r')) {
                pos++;
            }
        }
        if (sb == null) {
            return text.substring(from, to);
        }
        return sb.append(text, pos, to).toString().stripTrailing();
    }

    /** The numbers of the units {@code [from, to)} has text of, in order. */
    List<Integer> units(int from, int to) {
        List<Integer> units = new ArrayList<>();
        int unit = -1;
        int pos = from;
        for (int[] marker : markers) {
            if (marker[0] < from) {
                unit = marker[2];
                pos = Math.max(pos, Math.min(marker[1], to));
            } else if (marker[1] <= to) {
                add(units, unit, pos, marker[0]);
                unit = marker[2];
                pos = marker[1];
            }
        }
        add(units, unit, pos, to);
        return units;
    }

    private void add(List<Integer> units, int unit, int from, int to) {
        if (unit >= 0 && !units.contains(unit) && !text.substring(from, to).isBlank()) {
            units.add(unit);
        }
    }
}
