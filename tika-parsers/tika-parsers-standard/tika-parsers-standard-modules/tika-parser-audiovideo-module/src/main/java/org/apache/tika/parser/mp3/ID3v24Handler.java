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
package org.apache.tika.parser.mp3;

import java.io.IOException;
import java.util.ArrayList;
import java.util.List;

import org.xml.sax.SAXException;

import org.apache.tika.exception.TikaException;
import org.apache.tika.parser.mp3.ID3v2Frame.RawTag;
import org.apache.tika.parser.mp3.ID3v2Frame.RawTagIterator;

/**
 * This is used to parse ID3 Version 2.4 Tag information from an MP3 file,
 * if available.
 *
 * @see <a href="http://www.id3.org/id3v2.4.0-structure">MP3 ID3 Version 2.4 specification</a>
 * @see <a href="http://www.id3.org/id3v2.4.0-frames">MP3 ID3 Version 2.4 frames/tags</a>
 */
public class ID3v24Handler implements ID3Tags {
    private String title;
    private String artist;
    private String album;
    private String year;
    private String composer;
    private String copyright;
    private String genre;
    private String trackNumber;
    private String albumArtist;
    private String disc;
    private String compilation;
    private List<ID3Comment> comments = new ArrayList<>();
    private List<ID3Picture> pictures = new ArrayList<>();
    private List<ID3Comment> userTexts = new ArrayList<>();

    public ID3v24Handler(ID3v2Frame frame) throws IOException, SAXException, TikaException {
        RawTagIterator tags = new RawV24TagIterator(frame);
        while (tags.hasNext()) {
            RawTag tag = tags.next();
            switch (tag.name) {
                case "TIT2":
                    title = getTagString(tag.data, 0, tag.data.length);
                    break;
                case "TPE1":
                    artist = getTagString(tag.data, 0, tag.data.length);
                    break;
                case "TPE2":
                    albumArtist = getTagString(tag.data, 0, tag.data.length);
                    break;
                case "TALB":
                    album = getTagString(tag.data, 0, tag.data.length);
                    break;
                case "TYER":
                    year = getTagString(tag.data, 0, tag.data.length);
                    break;
                case "TDRC":
                    if (year == null) {
                        year = getTagString(tag.data, 0, tag.data.length);
                    }
                    break;
                case "TCOM":
                    composer = getTagString(tag.data, 0, tag.data.length);
                    break;
                case "TCOP":
                    copyright = getTagString(tag.data, 0, tag.data.length);
                    break;
                case "COMM": {
                    ID3Comment comment = getComment(tag.data, 0, tag.data.length);
                    if (comment != null) {
                        comments.add(comment);
                    }
                    break;
                }
                case "APIC": {
                    ID3Picture picture = ID3v2Frame.getPicture(tag.data, 0, tag.data.length);
                    if (picture != null) {
                        pictures.add(picture);
                    }
                    break;
                }
                case "TRCK":
                    trackNumber = getTagString(tag.data, 0, tag.data.length);
                    break;
                case "TPOS":
                    disc = getTagString(tag.data, 0, tag.data.length);
                    break;
                case "TCMP":
                    compilation = getTagString(tag.data, 0, tag.data.length);
                    break;
                case "TXXX": {
                    ID3Comment userText = ID3v2Frame.getUserText(tag.data, 0, tag.data.length);
                    if (userText != null) {
                        userTexts.add(userText);
                    }
                    break;
                }
                case "UFID": {
                    ID3Comment recordingId =
                            ID3v2Frame.getMusicBrainzRecordingId(tag.data, 0, tag.data.length);
                    if (recordingId != null) {
                        userTexts.add(recordingId);
                    }
                    break;
                }
                case "TCON":
                    genre = ID3v22Handler.extractGenre(getTagString(tag.data, 0, tag.data.length));
                    break;
            }
        }
    }

    private String getTagString(byte[] data, int offset, int length) {
        return ID3v2Frame.getTagString(data, offset, length);
    }

    private ID3Comment getComment(byte[] data, int offset, int length) {
        return ID3v2Frame.getComment(data, offset, length);
    }

    public boolean getTagsPresent() {
        return true;
    }

    public String getTitle() {
        return title;
    }

    public String getArtist() {
        return artist;
    }

    public String getAlbum() {
        return album;
    }

    public String getYear() {
        return year;
    }

    public String getComposer() {
        return composer;
    }

    public String getCopyright() {
        return copyright;
    }

    public List<ID3Comment> getComments() {
        return comments;
    }

    public List<ID3Picture> getPictures() {
        return pictures;
    }

    @Override
    public List<ID3Comment> getUserTexts() {
        return userTexts;
    }

    public String getGenre() {
        return genre;
    }

    public String getTrackNumber() {
        return trackNumber;
    }

    public String getAlbumArtist() {
        return albumArtist;
    }

    public String getDisc() {
        return disc;
    }

    public String getCompilation() {
        return compilation;
    }

    private class RawV24TagIterator extends RawTagIterator {
        private RawV24TagIterator(ID3v2Frame frame) {
            //v2.4 frame sizes are synchsafe integers
            frame.super(4, 4, 1, 2, true);
        }
    }
}
