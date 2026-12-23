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

import java.util.ArrayList;
import java.util.List;

import org.xml.sax.Attributes;
import org.xml.sax.SAXException;
import org.xml.sax.helpers.DefaultHandler;

import org.apache.tika.sax.XHTMLContentHandler;

/**
 * Reads a PowerPoint 365 threaded comments part, {@code ppt/comments/modernComment_*.xml}:
 * each {@code cm} holds its text in a {@code txBody} and its replies in a {@code replyLst}.
 */
class XSLFModernCommentsHandler extends DefaultHandler {

    private final XHTMLContentHandler xhtml;
    private final CommentAuthors commentAuthors;

    private final StringBuilder commentText = new StringBuilder();
    private final StringBuilder replyText = new StringBuilder();
    // the replies come before the comment's own text
    private final List<String[]> replies = new ArrayList<>();
    private String commentAuthorId;
    private String replyAuthorId;
    private boolean inReply;
    private boolean inTxBody;
    private boolean inT;

    XSLFModernCommentsHandler(XHTMLContentHandler xhtml, CommentAuthors commentAuthors) {
        this.xhtml = xhtml;
        this.commentAuthors = commentAuthors;
    }

    @Override
    public void startElement(String uri, String localName, String qName, Attributes atts)
            throws SAXException {
        switch (localName) {
            case "cm":
                commentAuthorId = atts.getValue("", "authorId");
                break;
            case "reply":
                inReply = true;
                replyAuthorId = atts.getValue("", "authorId");
                break;
            case "txBody":
                inTxBody = true;
                break;
            case "p":
                StringBuilder text = text();
                if (inTxBody && text.length() > 0) {
                    text.append('\n');
                }
                break;
            case "br":
                if (inTxBody) {
                    text().append('\n');
                }
                break;
            case "t":
                inT = inTxBody;
                break;
            default:
                break;
        }
    }

    @Override
    public void characters(char[] ch, int start, int length) throws SAXException {
        if (inT) {
            text().append(ch, start, length);
        }
    }

    @Override
    public void endElement(String uri, String localName, String qName) throws SAXException {
        switch (localName) {
            case "cm":
                XSLFCommentsHandler.writeComment(xhtml, "slide-comment", commentAuthors,
                        commentAuthorId, commentText.toString());
                for (String[] reply : replies) {
                    XSLFCommentsHandler.writeComment(xhtml, "slide-comment-reply",
                            commentAuthors, reply[0], reply[1]);
                }
                commentText.setLength(0);
                replies.clear();
                commentAuthorId = null;
                break;
            case "reply":
                replies.add(new String[]{replyAuthorId, replyText.toString()});
                replyText.setLength(0);
                replyAuthorId = null;
                inReply = false;
                break;
            case "txBody":
                inTxBody = false;
                break;
            case "t":
                inT = false;
                break;
            default:
                break;
        }
    }

    private StringBuilder text() {
        return inReply ? replyText : commentText;
    }
}
