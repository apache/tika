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
package org.apache.tika.sax;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;

import org.commonmark.ext.gfm.strikethrough.Strikethrough;
import org.commonmark.ext.gfm.tables.TableBlock;
import org.commonmark.ext.gfm.tables.TableBody;
import org.commonmark.ext.gfm.tables.TableCell;
import org.commonmark.ext.gfm.tables.TableHead;
import org.commonmark.ext.gfm.tables.TableRow;
import org.commonmark.node.Block;
import org.commonmark.node.Code;
import org.commonmark.node.Emphasis;
import org.commonmark.node.HardLineBreak;
import org.commonmark.node.Heading;
import org.commonmark.node.HtmlInline;
import org.commonmark.node.Link;
import org.commonmark.node.ListBlock;
import org.commonmark.node.ListItem;
import org.commonmark.node.Node;
import org.commonmark.node.Paragraph;
import org.commonmark.node.StrongEmphasis;
import org.commonmark.node.Text;
import org.commonmark.node.ThematicBreak;

/**
 * Rewrites a commonmark tree, just before it is rendered, into one that reads back as the
 * same tree. After this pass:
 * <ul>
 *   <li>inline nodes sit in a paragraph, heading or table cell, never in a list or row;</li>
 *   <li>no delimiter run is empty, doubled or next to whitespace ({@code ****},
 *       {@code ~~~~}), and no two code spans or text nodes are side by side;</li>
 *   <li>no line is blank or holds only an inline tag;</li>
 *   <li>a list whose items hold more than a paragraph is loose, so each block ends at a
 *       blank line.</li>
 * </ul>
 */
final class MarkdownTreeNormalizer {

    private static final int EM = 1;
    private static final int STRONG = 2;
    private static final int STRIKE = 4;
    private static final int LINK = 8;

    // nodes the handler is still filling: never removed, emptied or merged away
    private final Set<Node> open;

    // state of the line walk over one inline container
    private boolean firstLine;
    private boolean lineHasTag;
    private boolean lineHasOther;
    private boolean blockHasOther;
    private boolean noBreaks;
    private Node lineBreak;

    private MarkdownTreeNormalizer(Set<Node> open) {
        this.open = open;
    }

    static void normalize(Node document, Set<Node> open) {
        new MarkdownTreeNormalizer(open).block(document);
    }

    private void block(Node parent) {
        relocateStrays(parent);
        for (Node n = parent.getFirstChild(); n != null; ) {
            Node next = n.getNext();
            if (isInlineContainer(n)) {
                inlineContainer(n);
            } else if (isStructural(n)) {
                block(n);
                if (n.getFirstChild() == null && !open.contains(n)
                        && (n instanceof ListItem || n instanceof ListBlock
                        || n instanceof TableRow)) {
                    n.unlink();
                }
            }
            n = next;
        }
        if (parent instanceof ListBlock) {
            ((ListBlock) parent).setTight(isTight(parent));
        } else if (parent instanceof ListItem && parent.getFirstChild() instanceof ThematicBreak) {
            // a rule first in a list item
            ((ThematicBreak) parent.getFirstChild()).setLiteral("***");
        } else if (parent instanceof TableBlock) {
            if (open.contains(parent)) {
                headFromBody((TableBlock) parent);
            } else {
                oneHeadOneBody((TableBlock) parent);
            }
            if (parent.getParent() != null) {
                padHeader((TableBlock) parent);
            }
        }
    }

    /** Moves children that cannot sit in {@code parent} to the nearest place they can. */
    private void relocateStrays(Node parent) {
        if (isInlineContainer(parent)) {
            return;
        }
        for (Node n = parent.getFirstChild(); n != null; ) {
            Node next = n.getNext();
            if (parent instanceof ListBlock) {
                if (!(n instanceof ListItem)) {
                    n = wrapRun(n, parent, new ListItem());
                    next = n.getNext();
                }
            } else if (parent instanceof TableRow) {
                if (!(n instanceof TableCell)) {
                    n = wrapRun(n, parent, new TableCell());
                    next = n.getNext();
                }
            } else if (parent instanceof TableBlock || parent instanceof TableHead
                    || parent instanceof TableBody) {
                boolean fits = parent instanceof TableBlock
                        ? n instanceof TableHead || n instanceof TableBody
                        : n instanceof TableRow;
                if (!fits) {
                    Node table = parent;
                    while (!(table instanceof TableBlock)) {
                        table = table.getParent();
                    }
                    n.unlink();
                    table.insertBefore(n);
                }
            } else if (!isStructural(n)) {
                n = wrapRun(n, parent, new Paragraph());
                next = n.getNext();
            }
            n = next;
        }
    }

    /** Wraps {@code first} and the misplaced siblings after it; returns the wrapper. */
    private Node wrapRun(Node first, Node parent, Node wrapper) {
        first.insertBefore(wrapper);
        Node n = first;
        while (n != null && !fitsDirectly(n, parent)) {
            Node next = n.getNext();
            if (open.contains(n)) {
                // still being filled, and so is what holds it
                open.add(wrapper);
            }
            wrapper.appendChild(n);
            n = next;
        }
        return wrapper;
    }

    private static boolean fitsDirectly(Node n, Node parent) {
        if (parent instanceof ListBlock) {
            return n instanceof ListItem;
        }
        if (parent instanceof TableRow) {
            return n instanceof TableCell;
        }
        return isStructural(n);
    }

    private static boolean isStructural(Node n) {
        return n instanceof Block || n instanceof TableHead || n instanceof TableBody
                || n instanceof TableRow || n instanceof TableCell;
    }

    private static boolean isInlineContainer(Node n) {
        return n instanceof Paragraph || n instanceof Heading || n instanceof TableCell;
    }

    private static boolean isTight(Node list) {
        for (Node item = list.getFirstChild(); item != null; item = item.getNext()) {
            Node first = item.getFirstChild();
            if (!(first instanceof Paragraph)) {
                return false;
            }
            Node second = first.getNext();
            if (second == null) {
                continue;
            }
            // a nested list interrupts the paragraph only if its first item has text
            if (second.getNext() != null || !(second instanceof ListBlock)
                    || second.getFirstChild() == null
                    || !(second.getFirstChild().getFirstChild() instanceof Paragraph)) {
                return false;
            }
        }
        return true;
    }

    /**
     * Leaves a finished table one header row and its other rows in one body, whatever
     * sections they arrived in. A table with no rows is removed.
     */
    private static void oneHeadOneBody(TableBlock table) {
        List<Node> rows = new ArrayList<>();
        int sections = 0;
        for (Node section = table.getFirstChild(); section != null; section = section.getNext()) {
            sections++;
            for (Node row = section.getFirstChild(); row != null; row = row.getNext()) {
                rows.add(row);
            }
        }
        if (rows.isEmpty()) {
            table.unlink();
            return;
        }
        Node first = table.getFirstChild();
        if (first instanceof TableHead && first.getFirstChild() == first.getLastChild()
                && first.getFirstChild() != null
                && (sections == 1 || sections == 2 && first.getNext() instanceof TableBody)) {
            return;
        }
        while (table.getFirstChild() != null) {
            table.getFirstChild().unlink();
        }
        TableHead head = new TableHead();
        table.appendChild(head);
        TableBody body = null;
        for (Node row : rows) {
            if (row == rows.get(0)) {
                head.appendChild(row);
            } else {
                if (body == null) {
                    body = new TableBody();
                    table.appendChild(body);
                }
                body.appendChild(row);
            }
            for (Node cell = row.getFirstChild(); cell != null; cell = cell.getNext()) {
                if (cell instanceof TableCell) {
                    ((TableCell) cell).setHeader(row == rows.get(0));
                }
            }
        }
    }

    /** A table still being filled: promotes its first body row to the header it lacks. */
    private static void headFromBody(TableBlock table) {
        Node head = null;
        Node body = null;
        for (Node n = table.getFirstChild(); n != null; n = n.getNext()) {
            if (n instanceof TableHead && head == null) {
                head = n;
            } else if (n instanceof TableBody && body == null) {
                body = n;
            }
        }
        if (head == null || head.getFirstChild() != null) {
            return;
        }
        Node row = body == null ? null : body.getFirstChild();
        if (row == null) {
            return;
        }
        head.appendChild(row);
        for (Node cell = row.getFirstChild(); cell != null; cell = cell.getNext()) {
            if (cell instanceof TableCell) {
                ((TableCell) cell).setHeader(true);
            }
        }
    }

    /** Readers drop the cells a body row has beyond the header's. */
    private static void padHeader(TableBlock table) {
        Node headRow = null;
        int widest = 0;
        for (Node section = table.getFirstChild(); section != null; section = section.getNext()) {
            for (Node row = section.getFirstChild(); row != null; row = row.getNext()) {
                if (section instanceof TableHead && headRow == null) {
                    headRow = row;
                }
                int cells = 0;
                for (Node c = row.getFirstChild(); c != null; c = c.getNext()) {
                    cells++;
                }
                widest = Math.max(widest, cells);
            }
        }
        if (headRow == null) {
            return;
        }
        int have = 0;
        for (Node c = headRow.getFirstChild(); c != null; c = c.getNext()) {
            have++;
        }
        for (; have < widest; have++) {
            TableCell cell = new TableCell();
            cell.setHeader(true);
            headRow.appendChild(cell);
        }
    }

    private void inlineContainer(Node container) {
        inlineChildren(container, 0);
        // moving punctuation or dropping a wrapper changes what its neighbours sit next to
        for (int pass = 0; pass < 4 && fixFlanking(container); pass++) {
            mergeAll(container);
        }
        firstLine = true;
        lineHasTag = false;
        lineHasOther = false;
        blockHasOther = false;
        noBreaks = !(container instanceof Paragraph);
        lineBreak = null;
        finishParagraph(walkLines(container, true));
        if (container instanceof TableCell) {
            codeToHtmlInCell(container);
        }
        if (container instanceof TableCell && container.getLastChild() instanceof Text) {
            Text last = (Text) container.getLastChild();
            if (last.getLiteral().endsWith("\\")) {
                // keep a trailing backslash off the cell's closing pipe
                last.setLiteral(last.getLiteral() + " ");
            }
        }
    }

    private void finishParagraph(Node paragraph) {
        if (!(paragraph instanceof Paragraph) || open.contains(paragraph)) {
            return;
        }
        if (!blockHasOther) {
            // no text content
            paragraph.unlink();
            return;
        }
        Node first = paragraph.getFirstChild();
        if (first instanceof Link && !open.contains(first) && hasCodeWith(first, "]:")) {
            // would read as a link reference definition
            unwrap(first);
            mergeSiblings(paragraph);
        }
    }

    /**
     * Writes a code span that holds {@code \|} in a table cell as {@code <code>} around
     * escaped text.
     */
    private static void codeToHtmlInCell(Node parent) {
        for (Node n = parent.getFirstChild(); n != null; ) {
            Node next = n.getNext();
            if (n instanceof Code && ((Code) n).getLiteral().contains("\\|") && isMath(n)) {
                // TeX has a pipe-free spelling, and math must stay a code span to render
                ((Code) n).setLiteral(texWithoutEscapedPipes(((Code) n).getLiteral()));
            } else if (n instanceof Code && ((Code) n).getLiteral().contains("\\|")) {
                HtmlInline start = new HtmlInline();
                start.setLiteral("<code>");
                HtmlInline end = new HtmlInline();
                end.setLiteral("</code>");
                n.insertBefore(start);
                n.insertBefore(new Text(((Code) n).getLiteral()));
                n.insertBefore(end);
                n.unlink();
            } else {
                codeToHtmlInCell(n);
            }
            n = next;
        }
    }

    // the handler writes math as $`...`$
    private static boolean isMath(Node code) {
        Node before = code.getPrevious();
        Node after = code.getNext();
        return before instanceof Text && ((Text) before).getLiteral().endsWith("$")
                && after instanceof Text && ((Text) after).getLiteral().startsWith("$");
    }

    /** {@code \|} is {@code \Vert}; a pipe after {@code \\} is a bare {@code \vert}. */
    private static String texWithoutEscapedPipes(String tex) {
        StringBuilder sb = new StringBuilder(tex.length() + 16);
        int backslashes = 0;
        for (int i = 0; i < tex.length(); i++) {
            char c = tex.charAt(i);
            if (c == '|' && backslashes > 0) {
                if (backslashes % 2 == 1) {
                    sb.setLength(sb.length() - 1);
                    sb.append("\\Vert ");
                } else {
                    sb.append("\\vert ");
                }
            } else {
                sb.append(c);
            }
            backslashes = c == '\\' ? backslashes + 1 : 0;
        }
        return sb.toString();
    }

    private void inlineChildren(Node parent, int within) {
        for (Node n = parent.getFirstChild(); n != null; ) {
            Node next = n.getNext();
            int type = wrapperType(n);
            if (type != 0) {
                inlineChildren(n, within | type);
                if (!open.contains(n)) {
                    if ((within & type) != 0) {
                        // the same wrapper nested in itself: keep the outer
                        unwrap(n);
                    } else if (type != LINK) {
                        hoistEdges(n);
                        if (n.getFirstChild() == null) {
                            n.unlink();
                        }
                    }
                }
            }
            n = next;
        }
        balanceRawTags(parent);
        mergeSiblings(parent);
    }

    private void mergeAll(Node parent) {
        mergeSiblings(parent);
        for (Node n = parent.getFirstChild(); n != null; n = n.getNext()) {
            if (wrapperType(n) != 0) {
                mergeAll(n);
            }
        }
    }

    /** Closes a raw sup/sub the document left open, where it was opened. */
    private void balanceRawTags(Node parent) {
        ArrayDeque<HtmlInline> unclosed = new ArrayDeque<>();
        for (Node n = parent.getFirstChild(); n != null; ) {
            Node next = n.getNext();
            if (n instanceof HtmlInline) {
                String lit = ((HtmlInline) n).getLiteral();
                if (lit.startsWith("</")) {
                    if (!unclosed.isEmpty()
                            && unclosed.peek().getLiteral().equals("<" + lit.substring(2))) {
                        unclosed.pop();
                    } else {
                        n.unlink();
                    }
                } else if (!"<br>".equals(lit)) {
                    unclosed.push((HtmlInline) n);
                }
            }
            n = next;
        }
        for (HtmlInline tag : unclosed) {
            if (!open.contains(tag)) {
                HtmlInline close = new HtmlInline();
                close.setLiteral("</" + tag.getLiteral().substring(1));
                parent.appendChild(close);
            }
        }
    }

    /**
     * A delimiter run opens only if what follows it is not punctuation or what precedes it
     * is not a letter, and closes by the mirror rule: {@code a**"b"**c} stays literal.
     * Moves edge punctuation outside the delimiters, or drops them where that cannot help.
     *
     * @return whether anything changed
     */
    private boolean fixFlanking(Node parent) {
        boolean changed = false;
        for (Node n = parent.getFirstChild(); n != null; ) {
            Node next = n.getNext();
            int type = wrapperType(n);
            if (type != 0) {
                changed |= fixFlanking(n);
                if (type != LINK && !open.contains(n)) {
                    changed |= fixFlankingOf(n);
                }
            }
            n = next;
        }
        return changed;
    }

    private boolean fixFlankingOf(Node w) {
        boolean changed = false;
        while (w.getFirstChild() != null) {
            Node first = w.getFirstChild();
            int inside = first instanceof Text ? ((Text) first).getLiteral().codePointAt(0) : '*';
            int outside = codePointBefore(w);
            if (!isPunctuation(inside) || isMarkdownSpace(outside) || isPunctuation(outside)) {
                break;
            }
            changed = true;
            if (!(first instanceof Text)) {
                unwrap(w);
                return true;
            }
            Text t = (Text) first;
            int len = Character.charCount(inside);
            w.insertBefore(new Text(t.getLiteral().substring(0, len)));
            if (len == t.getLiteral().length()) {
                t.unlink();
            } else {
                t.setLiteral(t.getLiteral().substring(len));
            }
            hoistEdges(w);
        }
        while (w.getLastChild() != null) {
            Node last = w.getLastChild();
            int inside = last instanceof Text
                    ? ((Text) last).getLiteral().codePointBefore(((Text) last).getLiteral().length())
                    : '*';
            int outside = codePointAfter(w);
            if (!isPunctuation(inside) || isMarkdownSpace(outside) || isPunctuation(outside)) {
                break;
            }
            changed = true;
            if (!(last instanceof Text)) {
                unwrap(w);
                return true;
            }
            Text t = (Text) last;
            int cut = t.getLiteral().length() - Character.charCount(inside);
            w.insertAfter(new Text(t.getLiteral().substring(cut)));
            if (cut == 0) {
                t.unlink();
            } else {
                t.setLiteral(t.getLiteral().substring(0, cut));
            }
            hoistEdges(w);
        }
        if (w.getFirstChild() == null) {
            w.unlink();
            return true;
        }
        return changed;
    }

    // what is written just before n: a space at a line start, '*' for any markup
    private static int codePointBefore(Node n) {
        Node p = n.getPrevious();
        while (p instanceof Text && ((Text) p).getLiteral().isEmpty()) {
            p = p.getPrevious();
        }
        if (p == null) {
            return wrapperType(n.getParent()) != 0 ? '*' : ' ';
        }
        if (p instanceof Text) {
            String lit = ((Text) p).getLiteral();
            return lit.codePointBefore(lit.length());
        }
        return p instanceof HardLineBreak ? ' ' : '*';
    }

    private static int codePointAfter(Node n) {
        Node p = n.getNext();
        while (p instanceof Text && ((Text) p).getLiteral().isEmpty()) {
            p = p.getNext();
        }
        if (p == null) {
            return wrapperType(n.getParent()) != 0 ? '*' : ' ';
        }
        if (p instanceof Text) {
            return ((Text) p).getLiteral().codePointAt(0);
        }
        return p instanceof HardLineBreak ? ' ' : '*';
    }

    // CommonMark: Unicode categories P and S
    private static boolean isPunctuation(int cp) {
        switch (Character.getType(cp)) {
            case Character.CONNECTOR_PUNCTUATION:
            case Character.DASH_PUNCTUATION:
            case Character.START_PUNCTUATION:
            case Character.END_PUNCTUATION:
            case Character.INITIAL_QUOTE_PUNCTUATION:
            case Character.FINAL_QUOTE_PUNCTUATION:
            case Character.OTHER_PUNCTUATION:
            case Character.MATH_SYMBOL:
            case Character.CURRENCY_SYMBOL:
            case Character.MODIFIER_SYMBOL:
            case Character.OTHER_SYMBOL:
                return true;
            default:
                return false;
        }
    }

    private static int wrapperType(Node n) {
        if (n instanceof Emphasis) {
            return EM;
        }
        if (n instanceof StrongEmphasis) {
            return STRONG;
        }
        if (n instanceof Strikethrough) {
            return STRIKE;
        }
        if (n instanceof Link) {
            return LINK;
        }
        return 0;
    }

    private static void unwrap(Node wrapper) {
        for (Node n = wrapper.getFirstChild(); n != null; ) {
            Node next = n.getNext();
            wrapper.insertBefore(n);
            n = next;
        }
        wrapper.unlink();
    }

    /** Delimiters cannot sit next to whitespace or a line break inside them. */
    private static void hoistEdges(Node wrapper) {
        while (true) {
            Node first = wrapper.getFirstChild();
            if (isBreak(first)) {
                wrapper.insertBefore(first);
            } else if (first instanceof Text) {
                Text t = (Text) first;
                String lit = t.getLiteral();
                int i = 0;
                while (i < lit.length() && isSpace(lit.charAt(i))) {
                    i++;
                }
                if (i == 0) {
                    break;
                }
                wrapper.insertBefore(new Text(lit.substring(0, i)));
                if (i == lit.length()) {
                    t.unlink();
                } else {
                    t.setLiteral(lit.substring(i));
                    break;
                }
            } else {
                break;
            }
        }
        while (true) {
            Node last = wrapper.getLastChild();
            if (isBreak(last)) {
                wrapper.insertAfter(last);
            } else if (last instanceof Text) {
                Text t = (Text) last;
                String lit = t.getLiteral();
                int i = lit.length();
                while (i > 0 && isSpace(lit.charAt(i - 1))) {
                    i--;
                }
                if (i == lit.length()) {
                    break;
                }
                wrapper.insertAfter(new Text(lit.substring(i)));
                if (i == 0) {
                    t.unlink();
                } else {
                    t.setLiteral(lit.substring(0, i));
                    break;
                }
            } else {
                break;
            }
        }
    }

    /**
     * Merges adjacent text nodes, adjacent code spans and adjacent delimited runs of the
     * same type.
     */
    private void mergeSiblings(Node parent) {
        Node n = parent.getFirstChild();
        while (n != null) {
            Node next = n.getNext();
            if (next == null || open.contains(next)) {
                n = next;
            } else if (n instanceof Text && next instanceof Text) {
                // one copy for the whole run: a paragraph can arrive in a great many pieces
                StringBuilder sb = new StringBuilder(((Text) n).getLiteral());
                while (next instanceof Text && !open.contains(next)) {
                    Node after = next.getNext();
                    sb.append(((Text) next).getLiteral());
                    next.unlink();
                    next = after;
                }
                ((Text) n).setLiteral(sb.toString());
            } else if (n instanceof Code && next instanceof Code) {
                StringBuilder sb = new StringBuilder(((Code) n).getLiteral());
                while (next instanceof Code && !open.contains(next)) {
                    Node after = next.getNext();
                    sb.append(((Code) next).getLiteral());
                    next.unlink();
                    next = after;
                }
                ((Code) n).setLiteral(sb.toString());
            } else if (wrapperType(n) != 0 && wrapperType(n) != LINK
                    && wrapperType(n) == wrapperType(next) && !open.contains(n)) {
                while (next != null && wrapperType(n) == wrapperType(next)
                        && !open.contains(next)) {
                    Node after = next.getNext();
                    for (Node c = next.getFirstChild(); c != null; ) {
                        Node following = c.getNext();
                        n.appendChild(c);
                        c = following;
                    }
                    next.unlink();
                    next = after;
                }
                mergeSiblings(n);
            } else {
                n = next;
            }
        }
    }

    /**
     * @param top whether {@code parent} is the inline container itself, which two breaks in
     *            a row split: what follows them moves, node by node, to a new paragraph
     * @return the paragraph that the last of {@code parent}'s nodes is in
     */
    private Node walkLines(Node parent, boolean top) {
        Node paragraph = parent;
        for (Node n = parent.getFirstChild(); n != null; ) {
            Node next = n.getNext();
            if (paragraph != parent) {
                paragraph.appendChild(n);
            }
            if (n instanceof HardLineBreak) {
                if (!lineHasTag && !lineHasOther && firstLine) {
                    // no leading break
                    n.unlink();
                } else if (top && !noBreaks && !lineHasTag && !lineHasOther
                        && lineBreak != null && lineBreak.getParent() == paragraph
                        && !open.contains(parent)) {
                    // two breaks in a row: a paragraph break, written as one
                    Paragraph rest = new Paragraph();
                    paragraph.insertAfter(rest);
                    for (Node m = lineBreak; m != null; ) {
                        Node after = m == n ? null : m.getNext();
                        m.unlink();
                        m = after;
                    }
                    finishParagraph(paragraph);
                    paragraph = rest;
                    firstLine = true;
                    lineHasTag = false;
                    lineHasOther = false;
                    blockHasOther = false;
                    lineBreak = null;
                } else if (noBreaks || !lineHasOther) {
                    // a blank line, or an inline tag alone on a line
                    replace(n, br());
                    lineHasTag = true;
                } else {
                    firstLine = false;
                    lineHasTag = false;
                    lineHasOther = false;
                    lineBreak = n;
                }
            } else if (n instanceof HtmlInline) {
                lineHasTag = true;
            } else if (n instanceof Text) {
                if (!isBlank(((Text) n).getLiteral())) {
                    lineHasOther = true;
                    blockHasOther = true;
                }
            } else if (wrapperType(n) != 0 && n.getFirstChild() != null) {
                walkLines(n, false);
            } else {
                lineHasOther = true;
                blockHasOther = true;
            }
            n = next;
        }
        return paragraph;
    }

    private static void replace(Node old, Node with) {
        old.insertAfter(with);
        old.unlink();
    }

    private static HtmlInline br() {
        HtmlInline br = new HtmlInline();
        br.setLiteral("<br>");
        return br;
    }

    private static boolean isBreak(Node n) {
        return n instanceof HardLineBreak
                || (n instanceof HtmlInline && "<br>".equals(((HtmlInline) n).getLiteral()));
    }

    private static boolean hasCodeWith(Node parent, String s) {
        for (Node n = parent.getFirstChild(); n != null; n = n.getNext()) {
            if (n instanceof Code ? ((Code) n).getLiteral().contains(s) : hasCodeWith(n, s)) {
                return true;
            }
        }
        return false;
    }

    // a no-break space and a control count as whitespace
    private static boolean isSpace(int c) {
        return Character.isWhitespace(c) || Character.isSpaceChar(c) || Character.isISOControl(c);
    }

    // what CommonMark counts as whitespace beside a delimiter run
    private static boolean isMarkdownSpace(int c) {
        return c == '\t' || c == '\n' || c == '\f' || c == '\r'
                || Character.getType(c) == Character.SPACE_SEPARATOR;
    }

    private static boolean isBlank(String s) {
        for (int i = 0; i < s.length(); i++) {
            if (!isSpace(s.charAt(i))) {
                return false;
            }
        }
        return true;
    }
}
