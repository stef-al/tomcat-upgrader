package io.github.tomcatupgrader.xml;

import java.util.ArrayDeque;
import java.util.Deque;

/**
 * A small, lenient XML parser that records exact source offsets of every node and attribute. It is not validating
 * and does not expand entities; it exists so that configuration files can be edited without disturbing comments,
 * attribute order, quoting, indentation or line endings.
 */
final class XmlParser {

    private final XmlDocument doc;
    private final String s;
    private int pos;

    XmlParser(XmlDocument doc) {
        this.doc = doc;
        this.s = doc.originalText();
    }

    void parse() {
        Deque<XmlElement> stack = new ArrayDeque<>();
        int len = s.length();
        if (len > 0 && s.charAt(0) == '﻿') {
            pos = 1;
        }
        while (pos < len) {
            char c = s.charAt(pos);
            if (c != '<') {
                int start = pos;
                int next = s.indexOf('<', pos);
                pos = next < 0 ? len : next;
                add(stack, new XmlNode(doc, XmlNode.Kind.TEXT, start, pos));
                continue;
            }
            if (s.startsWith("<!--", pos)) {
                int endIdx = s.indexOf("-->", pos + 4);
                if (endIdx < 0) {
                    throw error("Unterminated comment", pos);
                }
                int start = pos;
                pos = endIdx + 3;
                add(stack, new XmlNode(doc, XmlNode.Kind.COMMENT, start, pos));
            } else if (s.startsWith("<![CDATA[", pos)) {
                int endIdx = s.indexOf("]]>", pos + 9);
                if (endIdx < 0) {
                    throw error("Unterminated CDATA section", pos);
                }
                int start = pos;
                pos = endIdx + 3;
                add(stack, new XmlNode(doc, XmlNode.Kind.CDATA, start, pos));
            } else if (s.startsWith("<!DOCTYPE", pos) || s.startsWith("<!doctype", pos)) {
                int start = pos;
                pos = skipDoctype(pos);
                add(stack, new XmlNode(doc, XmlNode.Kind.DOCTYPE, start, pos));
            } else if (s.startsWith("<?", pos)) {
                int endIdx = s.indexOf("?>", pos + 2);
                if (endIdx < 0) {
                    throw error("Unterminated processing instruction", pos);
                }
                int start = pos;
                pos = endIdx + 2;
                add(stack, new XmlNode(doc, XmlNode.Kind.PI, start, pos));
            } else if (s.startsWith("</", pos)) {
                int start = pos;
                pos += 2;
                String name = readName();
                skipWs();
                if (pos >= len || s.charAt(pos) != '>') {
                    throw error("Malformed end tag </" + name, start);
                }
                pos++;
                if (stack.isEmpty()) {
                    throw error("Unexpected end tag </" + name + ">", start);
                }
                XmlElement open = stack.pop();
                if (!open.name.equals(name)) {
                    throw error("End tag </" + name + "> does not match <" + open.name + "> opened on line "
                            + open.line(), start);
                }
                open.endTagStart = start;
                open.end = pos;
            } else {
                parseStartTag(stack);
            }
        }
        if (!stack.isEmpty()) {
            XmlElement open = stack.peek();
            throw error("Element <" + open.name + "> is never closed", open.start);
        }
    }

    private void parseStartTag(Deque<XmlElement> stack) {
        int start = pos;
        pos++;
        String name = readName();
        if (name.isEmpty()) {
            throw error("Malformed start tag", start);
        }
        XmlElement e = new XmlElement(doc, name, start);
        int len = s.length();
        while (true) {
            int wsStart = pos;
            skipWs();
            if (pos >= len) {
                throw error("Unterminated start tag <" + name, start);
            }
            char c = s.charAt(pos);
            if (c == '>') {
                e.startTagTail = s.substring(wsStart, pos);
                pos++;
                break;
            }
            if (c == '/' && pos + 1 < len && s.charAt(pos + 1) == '>') {
                e.startTagTail = s.substring(wsStart, pos);
                e.selfClosing = true;
                pos += 2;
                break;
            }
            if (wsStart == pos) {
                throw error("Expected whitespace before attribute in <" + name, pos);
            }
            int nameStart = pos;
            String an = readName();
            if (an.isEmpty()) {
                throw error("Malformed attribute in <" + name, pos);
            }
            int eqStart = pos;
            skipWs();
            if (pos >= len || s.charAt(pos) != '=') {
                throw error("Attribute " + an + " in <" + name + "> has no value", nameStart);
            }
            pos++;
            skipWs();
            String eqRaw = s.substring(eqStart, pos);
            if (pos >= len) {
                throw error("Unterminated attribute " + an, nameStart);
            }
            char q = s.charAt(pos);
            if (q != '"' && q != '\'') {
                throw error("Attribute value of " + an + " must be quoted", pos);
            }
            int vStart = pos + 1;
            int vEnd = s.indexOf(q, vStart);
            if (vEnd < 0) {
                throw error("Unterminated value of attribute " + an, pos);
            }
            pos = vEnd + 1;
            XmlAttr a = new XmlAttr(wsStart, nameStart, an, eqRaw, q, s.substring(vStart, vEnd), pos);
            e.sourceAttrs.add(a);
            boolean dup = false;
            for (XmlElement.AttrState st : e.attrs) {
                if (st.name.equals(an)) {
                    dup = true;
                }
            }
            if (!dup) {
                e.attrs.add(new XmlElement.AttrState(a, an, XmlDocument.decode(a.rawValue)));
            }
        }
        e.startTagEnd = pos;
        add(stack, e);
        if (e.selfClosing) {
            e.end = pos;
        } else {
            stack.push(e);
        }
    }

    private void add(Deque<XmlElement> stack, XmlNode n) {
        if (stack.isEmpty()) {
            doc.topLevel.add(n);
            if (n instanceof XmlElement && doc.root == null) {
                doc.root = (XmlElement) n;
            }
        } else {
            XmlElement p = stack.peek();
            n.parent = p;
            p.children.add(n);
        }
    }

    private String readName() {
        int start = pos;
        int len = s.length();
        while (pos < len) {
            char c = s.charAt(pos);
            if (Character.isWhitespace(c) || c == '/' || c == '>' || c == '=' || c == '<' || c == '"' || c == '\'') {
                break;
            }
            pos++;
        }
        return s.substring(start, pos);
    }

    private void skipWs() {
        while (pos < s.length() && Character.isWhitespace(s.charAt(pos))) {
            pos++;
        }
    }

    private int skipDoctype(int from) {
        int i = from + 9;
        int depth = 0;
        char quote = 0;
        int len = s.length();
        while (i < len) {
            char c = s.charAt(i);
            if (quote != 0) {
                if (c == quote) {
                    quote = 0;
                }
            } else if (s.startsWith("<!--", i)) {
                int e = s.indexOf("-->", i + 4);
                if (e < 0) {
                    break;
                }
                i = e + 2;
            } else if (c == '"' || c == '\'') {
                quote = c;
            } else if (c == '[') {
                depth++;
            } else if (c == ']') {
                depth--;
            } else if (c == '>' && depth <= 0) {
                return i + 1;
            }
            i++;
        }
        throw error("Unterminated DOCTYPE", from);
    }

    private XmlParseException error(String msg, int at) {
        return new XmlParseException(msg, doc.lineOf(at), doc.columnOf(at));
    }
}
