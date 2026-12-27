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
package org.apache.tika.parser.audio;

import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import org.apache.tika.metadata.Audio;
import org.apache.tika.metadata.Metadata;
import org.apache.tika.metadata.Property;

/**
 * Maps the music tags that taggers store under free names (Vorbis comments, ID3v2 TXXX
 * descriptions, MP4 freeform atom names) to one key per tag, see TIKA-5149. The names
 * differ between the formats only in case, spaces and underscores, e.g.
 * {@code MUSICBRAINZ_ALBUMID} and {@code MusicBrainz Album Id}.
 */
public final class MusicTags {

    private static final Map<String, Property> TAGS = Map.ofEntries(
            Map.entry("musicbrainztrackid", Audio.MUSICBRAINZ_RECORDING_ID),
            Map.entry("musicbrainzreleasetrackid", Audio.MUSICBRAINZ_TRACK_ID),
            Map.entry("musicbrainzalbumid", Audio.MUSICBRAINZ_ALBUM_ID),
            Map.entry("musicbrainzreleasegroupid", Audio.MUSICBRAINZ_RELEASE_GROUP_ID),
            Map.entry("musicbrainzartistid", Audio.MUSICBRAINZ_ARTIST_ID),
            Map.entry("musicbrainzalbumartistid", Audio.MUSICBRAINZ_ALBUM_ARTIST_ID),
            Map.entry("musicbrainzworkid", Audio.MUSICBRAINZ_WORK_ID),
            Map.entry("musicbrainzcomposerid", Audio.MUSICBRAINZ_COMPOSER_ID),
            Map.entry("musicbrainzdiscid", Audio.MUSICBRAINZ_DISC_ID),
            Map.entry("musicbrainzoriginalalbumid", Audio.MUSICBRAINZ_ORIGINAL_ALBUM_ID),
            Map.entry("musicbrainzoriginalartistid", Audio.MUSICBRAINZ_ORIGINAL_ARTIST_ID),
            Map.entry("replaygaintrackgain", Audio.REPLAYGAIN_TRACK_GAIN),
            Map.entry("replaygaintrackpeak", Audio.REPLAYGAIN_TRACK_PEAK),
            Map.entry("replaygaintrackrange", Audio.REPLAYGAIN_TRACK_RANGE),
            Map.entry("replaygainalbumgain", Audio.REPLAYGAIN_ALBUM_GAIN),
            Map.entry("replaygainalbumpeak", Audio.REPLAYGAIN_ALBUM_PEAK),
            Map.entry("replaygainalbumrange", Audio.REPLAYGAIN_ALBUM_RANGE),
            Map.entry("replaygainreferenceloudness", Audio.REPLAYGAIN_REFERENCE_LOUDNESS),
            Map.entry("acoustidid", Audio.ACOUSTID_ID),
            Map.entry("acoustidfingerprint", Audio.ACOUSTID_FINGERPRINT));

    private static final Set<Property> NUMBERS = Set.of(
            Audio.REPLAYGAIN_TRACK_GAIN, Audio.REPLAYGAIN_TRACK_PEAK,
            Audio.REPLAYGAIN_TRACK_RANGE, Audio.REPLAYGAIN_ALBUM_GAIN,
            Audio.REPLAYGAIN_ALBUM_PEAK, Audio.REPLAYGAIN_ALBUM_RANGE);

    private static final Pattern NUMBER =
            Pattern.compile("([+-]?\\d+(?:\\.\\d+)?)\\s*(?:dB|LU)?", Pattern.CASE_INSENSITIVE);

    private MusicTags() {
    }

    /**
     * Adds the value to the metadata if the name is one of the known tags.
     *
     * @param name  the name of the tag in the file
     * @param value the value in the file; one that holds several, separated by a null
     *              (ID3v2.4) or, for MusicBrainz ids, by a slash (ID3v2.3), is split
     */
    public static void add(Metadata metadata, String name, String value) {
        if (name == null || value == null) {
            return;
        }
        Property property = TAGS.get(
                name.toLowerCase(Locale.ROOT).replace(" ", "").replace("_", ""));
        if (property == null) {
            return;
        }
        boolean multiple = property.isMultiValuePermitted();
        for (String part : value.split(multiple ? "[\u0000/]" : "\u0000")) {
            part = part.replace("\uFEFF", "").trim();
            if (part.isEmpty()) {
                continue;
            }
            if (multiple) {
                metadata.add(property, part);
            } else if (metadata.get(property) == null) {
                if (NUMBERS.contains(property)) {
                    Matcher number = NUMBER.matcher(part);
                    if (number.matches()) {
                        metadata.set(property, Double.parseDouble(number.group(1)));
                    }
                } else {
                    metadata.set(property, part);
                }
            }
        }
    }
}
