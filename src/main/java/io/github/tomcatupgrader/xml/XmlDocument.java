package io.github.tomcatupgrader.xml;

import java.io.StringReader;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import javax.xml.parsers.DocumentBuilder;
import javax.xml.parsers.DocumentBuilderFactory;

import org.xml.sax.ErrorHandler;
import org.xml.sax.InputSource;
import org.xml.sax.SAXParseException;

/**
 * A source-preserving XML document. Edits are recorded against the original text and applied by {@link #render()},
 * so everything that is not edited (comments, attribute layout, quoting, entity references, line endings) is kept
 * byte for byte.
 */
public final class XmlDocument {

    private static final String MARK = "tomcat-upgrader";

    private final String text;
    final List<XmlNode> topLevel = new ArrayList<>();
    XmlElement root;
    private final int[] lineStarts;
    private final String lineSep;
    private final List<Repl> repls = new ArrayList<>();
    private final List<int[]> removedRanges = new ArrayList<>();
    private int order;
    private boolean keepRemovedAsComments = true;
    private String indentUnit;

    private static final class Repl {
        final int start;
        final int end;
        final String text;
        final int order;

        Repl(int start, int end, String text, int order) {
            this.start = start;
            this.end = end;
            this.text = text;
            this.order = order;
        }
    }

    private XmlDocument(String text) {
        this.text = text;
        List<Integer> starts = new ArrayList<>();
        starts.add(0);
        for (int i = 0; i < text.length(); i++) {
            if (text.charAt(i) == '\n') {
                starts.add(i + 1);
            }
        }
        lineStarts = starts.stream().mapToInt(Integer::intValue).toArray();
        lineSep = text.contains("\r\n") ? "\r\n" : "\n";
    }

    public static XmlDocument parse(String text) {
        XmlDocument d = new XmlDocument(text);
        new XmlParser(d).parse();
        if (d.root == null) {
            throw new XmlParseException("No root element", 1, 1);
        }
        return d;
    }

    public XmlDocument keepRemovedAsComments(boolean keep) {
        this.keepRemovedAsComments = keep;
        return this;
    }

    public String originalText() {
        return text;
    }

    public XmlElement root() {
        return root;
    }

    public String lineSeparator() {
        return lineSep;
    }

    public int lineOf(int offset) {
        int i = Arrays.binarySearch(lineStarts, offset);
        return i >= 0 ? i + 1 : -i - 1;
    }

    int columnOf(int offset) {
        return offset - lineStarts[lineOf(offset) - 1] + 1;
    }

    /** All elements in document order. */
    public List<XmlElement> allElements() {
        List<XmlElement> out = new ArrayList<>();
        out.add(root);
        out.addAll(root.descendants(null));
        return out;
    }

    public List<XmlNode> topLevelNodes() {
        return topLevel;
    }

    public boolean hasChanges() {
        if (!repls.isEmpty()) {
            return true;
        }
        for (XmlElement e : allElements()) {
            if (e.attrsDirty || !e.expansion.isEmpty()) {
                return true;
            }
        }
        return false;
    }

    // ------------------------------------------------------------------ attribute edits

    /** Sets (adds or changes) an attribute. Returns the previous value or null. */
    public String setAttr(XmlElement e, String name, String value) {
        XmlElement.AttrState s = e.state(name);
        if (s != null) {
            String old = s.value;
            if (!old.equals(value)) {
                s.value = value;
                s.changed = true;
                e.attrsDirty = true;
            }
            return old;
        }
        XmlElement.AttrState n = new XmlElement.AttrState(null, name, value);
        n.changed = true;
        e.attrs.add(n);
        e.attrsDirty = true;
        return null;
    }

    /** Removes an attribute. Returns the removed value or null if absent. */
    public String removeAttr(XmlElement e, String name) {
        XmlElement.AttrState s = e.state(name);
        if (s == null) {
            return null;
        }
        s.removed = true;
        e.attrsDirty = true;
        return s.value;
    }

    /** Renames an attribute keeping its value and position. Returns false if absent or the new name exists. */
    public boolean renameAttr(XmlElement e, String from, String to) {
        XmlElement.AttrState s = e.state(from);
        if (s == null || e.state(to) != null) {
            return false;
        }
        s.name = to;
        s.changed = true;
        e.attrsDirty = true;
        return true;
    }

    // ------------------------------------------------------------------ structural edits

    /** Removes an element, leaving it behind as an explanatory comment unless comments are disabled. */
    public void remove(XmlElement e, String reason) {
        if (isRemoved(e)) {
            return;
        }
        if (keepRemovedAsComments) {
            String src = sanitizeComment(e.sourceText());
            String c = src.indexOf('\n') >= 0
                    ? "<!-- " + MARK + ": " + sanitizeComment(reason) + lineSep + e.indent() + src + lineSep
                            + e.indent() + "-->"
                    : "<!-- " + MARK + ": " + sanitizeComment(reason) + ": " + src + " -->";
            repls.add(new Repl(e.start, e.end, c, order++));
            removedRanges.add(new int[] {e.start, e.end});
        } else {
            int[] r = wholeLines(e.start, e.end);
            repls.add(new Repl(r[0], r[1], "", order++));
            removedRanges.add(new int[] {r[0], r[1]});
        }
    }

    /** Replaces an element with new markup (indented to the element's position). */
    public void replace(XmlElement e, String xml) {
        if (isRemoved(e)) {
            return;
        }
        repls.add(new Repl(e.start, e.end, indentBlock(xml, e.indent()), order++));
        removedRanges.add(new int[] {e.start, e.end});
    }

    /** Inserts markup as a following sibling of {@code e} on its own line. */
    public void insertAfter(XmlElement e, String xml) {
        String ind = e.indent();
        repls.add(new Repl(e.end, e.end, lineSep + ind + indentBlock(xml, ind), order++));
    }

    /** Inserts markup as a preceding sibling of {@code e} on its own line. */
    public void insertBefore(XmlElement e, String xml) {
        String ind = e.indent();
        if (ind.isEmpty() && e.start > 0 && text.charAt(e.start - 1) != '\n') {
            repls.add(new Repl(e.start, e.start, indentBlock(xml, ind) + lineSep, order++));
        } else {
            repls.add(new Repl(e.start, e.start, indentBlock(xml, ind) + lineSep + ind, order++));
        }
    }

    /** Appends markup as the last child of {@code parent}. */
    public void appendChild(XmlElement parent, String xml) {
        String ci = childIndent(parent);
        if (parent.selfClosing) {
            parent.expansion.add(indentBlock(xml, ci));
            return;
        }
        List<XmlElement> kids = parent.children();
        if (!kids.isEmpty()) {
            XmlElement last = kids.get(kids.size() - 1);
            repls.add(new Repl(last.end, last.end, lineSep + ci + indentBlock(xml, ci), order++));
            return;
        }
        int ets = parent.endTagStart;
        int ls = lineStarts[lineOf(ets) - 1];
        boolean onlyWs = text.substring(ls, ets).trim().isEmpty() && ls > parent.startTagEnd;
        if (onlyWs) {
            repls.add(new Repl(ls, ls, ci + indentBlock(xml, ci) + lineSep, order++));
        } else {
            repls.add(new Repl(ets, ets, lineSep + ci + indentBlock(xml, ci) + lineSep + parent.indent(), order++));
        }
    }

    /** Inserts markup as the first child of {@code parent}. */
    public void prependChild(XmlElement parent, String xml) {
        if (parent.selfClosing || parent.children().isEmpty()) {
            appendChild(parent, xml);
            return;
        }
        String ci = childIndent(parent);
        repls.add(new Repl(parent.startTagEnd, parent.startTagEnd, lineSep + ci + indentBlock(xml, ci), order++));
    }

    /** Replaces the content of an element with escaped text, e.g. a param-value. */
    public void setText(XmlElement e, String value) {
        if (isRemoved(e)) {
            return;
        }
        if (e.selfClosing) {
            String tag = text.substring(e.start, e.startTagEnd);
            String open = tag.substring(0, tag.length() - 2).replaceAll("\\s+$", "") + ">";
            repls.add(new Repl(e.start, e.end, open + escapeText(value) + "</" + e.name + ">", order++));
        } else {
            repls.add(new Repl(e.startTagEnd, e.endTagStart, escapeText(value), order++));
        }
        removedRanges.add(new int[] {e.startTagEnd, Math.max(e.startTagEnd, e.endTagStart)});
    }

    /** Adds a comment before an element. */
    public void commentBefore(XmlElement e, String comment) {
        insertBefore(e, "<!-- " + MARK + ": " + sanitizeComment(comment) + " -->");
    }

    /** Whether the element (or an ancestor) has been removed or replaced. */
    public boolean isRemoved(XmlElement e) {
        for (int[] r : removedRanges) {
            if (e.start >= r[0] && e.end <= r[1]) {
                return true;
            }
        }
        return false;
    }

    // ------------------------------------------------------------------ rendering

    public String render() {
        List<Repl> all = new ArrayList<>(repls);
        for (XmlElement e : allElements()) {
            if ((e.attrsDirty || !e.expansion.isEmpty()) && !isRemoved(e)) {
                all.add(new Repl(e.start, e.startTagEnd, renderStartTag(e), -1));
            }
        }
        all.sort(Comparator.<Repl>comparingInt(r -> r.start)
                .thenComparingInt(r -> r.end == r.start ? 0 : 1)
                .thenComparingInt(r -> -(r.end - r.start))
                .thenComparingInt(r -> r.order));
        StringBuilder out = new StringBuilder(text.length() + 256);
        int cursor = 0;
        for (Repl r : all) {
            if (r.start < cursor) {
                continue;
            }
            out.append(text, cursor, r.start).append(r.text);
            cursor = r.end;
        }
        out.append(text.substring(cursor));
        return out.toString();
    }

    /** Renders and parses the result, giving a fresh document for further passes. */
    public XmlDocument reparse() {
        return parse(render()).keepRemovedAsComments(keepRemovedAsComments);
    }

    private String renderStartTag(XmlElement e) {
        StringBuilder sb = new StringBuilder();
        sb.append('<').append(e.name);
        List<XmlElement.AttrState> states = e.attrs;
        String pendingNewlineWs = null;
        String lastWs = " ";
        String lastNewlineWs = null;
        for (XmlElement.AttrState st : states) {
            if (st.original == null) {
                continue;
            }
            String ws = text.substring(st.original.wsStart, st.original.nameStart);
            if (ws.indexOf('\n') >= 0) {
                lastNewlineWs = ws;
            }
            if (st.removed) {
                if (ws.indexOf('\n') >= 0 && pendingNewlineWs == null) {
                    pendingNewlineWs = ws;
                }
                continue;
            }
            if (pendingNewlineWs != null && ws.indexOf('\n') < 0) {
                ws = pendingNewlineWs;
            }
            pendingNewlineWs = null;
            sb.append(ws);
            lastWs = ws;
            if (!st.changed) {
                sb.append(text, st.original.nameStart, st.original.end);
            } else {
                sb.append(st.name).append(st.original.eqRaw).append(st.original.quote)
                        .append(escapeAttr(st.value, st.original.quote)).append(st.original.quote);
            }
        }
        // In a tag that spreads its attributes over several lines, new attributes get lines of their own.
        String newWs = lastWs.indexOf('\n') >= 0 ? lastWs : lastNewlineWs != null ? lastNewlineWs : " ";
        for (XmlElement.AttrState st : states) {
            if (st.original == null && !st.removed) {
                sb.append(newWs).append(st.name).append("=\"").append(escapeAttr(st.value, '"')).append('"');
            }
        }
        String tail = e.startTagTail;
        if (e.selfClosing && e.expansion.isEmpty()) {
            sb.append(tail).append("/>");
        } else if (e.selfClosing) {
            sb.append(tail.indexOf('\n') >= 0 ? tail : "").append('>');
            String ci = childIndent(e);
            for (String x : e.expansion) {
                sb.append(lineSep).append(ci).append(x);
            }
            sb.append(lineSep).append(e.indent()).append("</").append(e.name).append('>');
        } else {
            sb.append(tail).append('>');
        }
        return sb.toString();
    }

    // ------------------------------------------------------------------ helpers

    private String childIndent(XmlElement parent) {
        List<XmlElement> kids = parent.children();
        for (XmlElement k : kids) {
            String ind = k.indent();
            if (!ind.isEmpty() || kids.size() == 1) {
                return ind;
            }
        }
        return parent.indent() + indentUnit();
    }

    private String indentUnit() {
        if (indentUnit != null) {
            return indentUnit;
        }
        Map<String, Integer> counts = new HashMap<>();
        for (XmlElement e : allElements()) {
            if (e.parent == null) {
                continue;
            }
            String ci = e.indent();
            String pi = e.parent.indent();
            if (!ci.isEmpty() && ci.startsWith(pi) && ci.length() > pi.length()) {
                counts.merge(ci.substring(pi.length()), 1, Integer::sum);
            }
        }
        indentUnit = counts.entrySet().stream().max(Map.Entry.comparingByValue()).map(Map.Entry::getKey).orElse("  ");
        return indentUnit;
    }

    private String indentBlock(String xml, String indent) {
        String normalized = xml.replace("\r\n", "\n");
        String[] lines = normalized.split("\n", -1);
        StringBuilder sb = new StringBuilder(lines[0]);
        for (int i = 1; i < lines.length; i++) {
            sb.append(lineSep);
            String line = lines[i];
            if (!line.isEmpty()) {
                sb.append(indent);
                // Generated markup marks each nesting level with a tab; use the document's own indentation unit.
                int tabs = 0;
                while (tabs < line.length() && line.charAt(tabs) == '\t') {
                    tabs++;
                }
                if (tabs > 0) {
                    String unit = indentUnit();
                    for (int t = 0; t < tabs; t++) {
                        sb.append(unit);
                    }
                    line = line.substring(tabs);
                }
            }
            sb.append(line);
        }
        return sb.toString();
    }

    private int[] wholeLines(int start, int end) {
        int ls = lineStarts[lineOf(start) - 1];
        boolean leadingWs = text.substring(ls, start).trim().isEmpty();
        int le = end;
        while (le < text.length() && (text.charAt(le) == ' ' || text.charAt(le) == '\t')) {
            le++;
        }
        boolean trailingEol = le >= text.length() || text.charAt(le) == '\n' || text.charAt(le) == '\r';
        if (leadingWs && trailingEol) {
            if (le < text.length() && text.charAt(le) == '\r') {
                le++;
            }
            if (le < text.length() && text.charAt(le) == '\n') {
                le++;
            }
            return new int[] {ls, le};
        }
        return new int[] {start, end};
    }

    /** Source text of an element with its own indentation removed from continuation lines. */
    public static String dedentedSource(XmlElement e) {
        String src = e.sourceText().replace("\r\n", "\n");
        String ind = e.indent();
        if (ind.isEmpty()) {
            return src;
        }
        String[] lines = src.split("\n", -1);
        StringBuilder sb = new StringBuilder(lines[0]);
        for (int i = 1; i < lines.length; i++) {
            sb.append('\n').append(lines[i].startsWith(ind) ? lines[i].substring(ind.length()) : lines[i]);
        }
        return sb.toString();
    }

    public static String sanitizeComment(String s) {
        String r = s;
        while (r.contains("--")) {
            r = r.replace("--", "- -");
        }
        if (r.endsWith("-")) {
            r = r + " ";
        }
        return r;
    }

    public static String escapeAttr(String v, char quote) {
        StringBuilder sb = new StringBuilder(v.length() + 8);
        for (int i = 0; i < v.length(); i++) {
            char c = v.charAt(i);
            switch (c) {
                case '&':
                    // keep existing entity/char references intact
                    int semi = v.indexOf(';', i);
                    if (semi > i && semi - i < 10 && v.substring(i + 1, semi).matches("#?[A-Za-z0-9]+")) {
                        sb.append(c);
                    } else {
                        sb.append("&amp;");
                    }
                    break;
                case '<':
                    sb.append("&lt;");
                    break;
                case '"':
                    sb.append(quote == '"' ? "&quot;" : "\"");
                    break;
                case '\'':
                    sb.append(quote == '\'' ? "&apos;" : "'");
                    break;
                default:
                    sb.append(c);
            }
        }
        return sb.toString();
    }

    public static String escapeText(String v) {
        return v.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;");
    }

    /** Decodes the predefined entities and character references; leaves unknown entities as they are. */
    public static String decode(String raw) {
        if (raw.indexOf('&') < 0) {
            return raw;
        }
        StringBuilder sb = new StringBuilder(raw.length());
        int i = 0;
        while (i < raw.length()) {
            char c = raw.charAt(i);
            if (c == '&') {
                int semi = raw.indexOf(';', i);
                if (semi > i) {
                    String ent = raw.substring(i + 1, semi);
                    String rep = null;
                    switch (ent) {
                        case "lt":
                            rep = "<";
                            break;
                        case "gt":
                            rep = ">";
                            break;
                        case "amp":
                            rep = "&";
                            break;
                        case "quot":
                            rep = "\"";
                            break;
                        case "apos":
                            rep = "'";
                            break;
                        default:
                            try {
                                if (ent.startsWith("#x") || ent.startsWith("#X")) {
                                    rep = new String(Character.toChars(Integer.parseInt(ent.substring(2), 16)));
                                } else if (ent.startsWith("#")) {
                                    rep = new String(Character.toChars(Integer.parseInt(ent.substring(1))));
                                }
                            } catch (IllegalArgumentException ex) {
                                rep = null;
                            }
                    }
                    if (rep != null) {
                        sb.append(rep);
                        i = semi + 1;
                        continue;
                    }
                }
            }
            sb.append(c);
            i++;
        }
        return sb.toString();
    }

    /**
     * Checks that text is well-formed XML using the JDK parser with external entities and DTD loading disabled.
     * Returns null when well-formed, otherwise the error message.
     */
    public static String checkWellFormed(String xml) {
        try {
            DocumentBuilderFactory f = DocumentBuilderFactory.newInstance();
            f.setNamespaceAware(false);
            f.setValidating(false);
            f.setExpandEntityReferences(false);
            trySetFeature(f, "http://xml.org/sax/features/external-general-entities", false);
            trySetFeature(f, "http://xml.org/sax/features/external-parameter-entities", false);
            trySetFeature(f, "http://apache.org/xml/features/nonvalidating/load-external-dtd", false);
            DocumentBuilder b = f.newDocumentBuilder();
            b.setEntityResolver((publicId, systemId) -> new InputSource(new StringReader("")));
            b.setErrorHandler(new ErrorHandler() {
                @Override
                public void warning(SAXParseException e) {
                    // ignore
                }

                @Override
                public void error(SAXParseException e) {
                    // non-fatal (validity) errors are not relevant
                }

                @Override
                public void fatalError(SAXParseException e) throws SAXParseException {
                    throw e;
                }
            });
            b.parse(new InputSource(new StringReader(xml)));
            return null;
        } catch (SAXParseException e) {
            return e.getMessage() + " (line " + e.getLineNumber() + ")";
        } catch (Exception e) {
            return e.toString();
        }
    }

    private static void trySetFeature(DocumentBuilderFactory f, String feature, boolean value) {
        try {
            f.setFeature(feature, value);
        } catch (Exception e) {
            // feature not supported by this parser
        }
    }
}
