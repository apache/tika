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

import java.math.BigInteger;
import java.util.HashSet;
import java.util.Set;

import org.apache.poi.xwpf.usermodel.XWPFParagraph;

import org.apache.tika.parser.microsoft.AbstractListManager;
import org.apache.tika.parser.microsoft.ooxml.xwpf.XWPFNumberingShim;


public class XWPFListManager extends AbstractListManager {

    /**
     * Empty singleton to be used when there is no list manager.
     * Always returns empty string.
     */
    public final static XWPFListManager EMPTY_LIST = new EmptyListManager();

    private final XWPFNumberingShim numbering;
    // numId and ilvl of each start override already applied
    private final Set<Long> restarted = new HashSet<>();

    public XWPFListManager(XWPFNumberingShim numbering) {
        this.numbering = numbering;
    }

    /**
     * @param paragraph paragraph
     * @return the formatted number or an empty string if something went wrong
     */
    public String getFormattedNumber(final XWPFParagraph paragraph) {
        return getFormattedNumber(paragraph.getNumID(),
                paragraph.getNumIlvl() == null ? -1 : paragraph.getNumIlvl().intValue());
    }

    public String getFormattedNumber(BigInteger numId, int iLvl) {
        if (numbering == null || iLvl < 0 || numId == null) {
            return "";
        }

        int currNumId = numId.intValue();
        int currAbNumId = numbering.getAbstractNumId(currNumId);
        if (currAbNumId < 0) {
            return "";
        }

        ParagraphLevelCounter lc = listLevelMap.get(currAbNumId);
        LevelTuple[] overrideTuples = overrideTupleMap.get(currNumId);
        if (lc == null) {
            lc = loadLevelTuples(currAbNumId);
            if (lc == null) {
                return "";
            }
        }
        if (overrideTuples == null) {
            overrideTuples = numbering.getOverrideLevels(currNumId, lc.getNumberOfLevels());
        }

        // lists that share an abstractNum share its count; a w:startOverride restarts it
        // where its list begins, not on every paragraph of that list, and is the start
        // again each time a higher level resets the count
        int startAt = numbering.getStartOverride(currNumId, iLvl);
        int restartAt = startAt;
        if (restartAt >= 0 && !restarted.add(((long) currNumId << 32) | iLvl)) {
            restartAt = -1;
        }
        String formattedString = lc.incrementLevel(iLvl, overrideTuples, restartAt, startAt);

        listLevelMap.put(currAbNumId, lc);
        overrideTupleMap.put(currNumId, overrideTuples);

        return formattedString;

    }

    /**
     * @return the level of this list that is linked to this paragraph style, or -1
     */
    public int getStyleLevel(int numId, String styleId) {
        return numbering == null ? -1 : numbering.getStyleLevel(numId, styleId);
    }

    private ParagraphLevelCounter loadLevelTuples(int abstractNumId) {
        LevelTuple[] levels = numbering.getAbstractNumLevels(abstractNumId);
        if (levels == null) {
            return null;
        }
        return new ParagraphLevelCounter(levels);
    }

    private static class EmptyListManager extends XWPFListManager {
        EmptyListManager() {
            super(null);
        }

        @Override
        public String getFormattedNumber(XWPFParagraph paragraph) {
            return "";
        }

        @Override
        public String getFormattedNumber(BigInteger numId, int iLvl) {
            return "";
        }

    }
}
