package io.github.tomcatupgrader.xml;

/** A node of a source-preserving XML tree. Offsets refer to the original document text. */
public class XmlNode {

    public enum Kind {
        ELEMENT, TEXT, COMMENT, CDATA, PI, DOCTYPE
    }

    final Kind kind;
    final int start;
    int end;
    XmlElement parent;
    final XmlDocument doc;

    XmlNode(XmlDocument doc, Kind kind, int start, int end) {
        this.doc = doc;
        this.kind = kind;
        this.start = start;
        this.end = end;
    }

    public Kind kind() {
        return kind;
    }

    public int start() {
        return start;
    }

    public int end() {
        return end;
    }

    public XmlElement parent() {
        return parent;
    }

    public XmlDocument document() {
        return doc;
    }

    /** The exact original source text of this node. */
    public String sourceText() {
        return doc.originalText().substring(start, end);
    }

    /** 1-based line number of the node start. */
    public int line() {
        return doc.lineOf(start);
    }
}
