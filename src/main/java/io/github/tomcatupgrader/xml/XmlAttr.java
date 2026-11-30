package io.github.tomcatupgrader.xml;

/** An attribute as it appears in the source, with offsets for formatting-preserving edits. */
final class XmlAttr {
    /** Start of the whitespace preceding the attribute name. */
    final int wsStart;
    final int nameStart;
    final String name;
    /** Raw text between the name and the opening quote, e.g. {@code "="} or {@code " = "}. */
    final String eqRaw;
    final char quote;
    final String rawValue;
    final int end;

    XmlAttr(int wsStart, int nameStart, String name, String eqRaw, char quote, String rawValue, int end) {
        this.wsStart = wsStart;
        this.nameStart = nameStart;
        this.name = name;
        this.eqRaw = eqRaw;
        this.quote = quote;
        this.rawValue = rawValue;
        this.end = end;
    }
}
