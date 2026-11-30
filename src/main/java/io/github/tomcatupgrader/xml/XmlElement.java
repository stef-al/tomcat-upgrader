package io.github.tomcatupgrader.xml;

import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * An element with a live view of its attributes: attribute edits made through {@link XmlDocument} are visible here
 * immediately, while the original source text stays untouched until the document is rendered.
 */
public final class XmlElement extends XmlNode {

    /** Current state of one attribute. */
    static final class AttrState {
        final XmlAttr original;
        String name;
        String value;
        boolean removed;
        boolean changed;

        AttrState(XmlAttr original, String name, String value) {
            this.original = original;
            this.name = name;
            this.value = value;
        }
    }

    final String name;
    final List<XmlAttr> sourceAttrs = new ArrayList<>();
    final List<AttrState> attrs = new ArrayList<>();
    final List<XmlNode> children = new ArrayList<>();
    boolean selfClosing;
    /** Offset just after the closing {@code >} of the start tag. */
    int startTagEnd;
    /** Offset of {@code </} of the end tag, or -1 for empty-element tags. */
    int endTagStart = -1;
    /** Raw whitespace between the last attribute and {@code >} or {@code />}. */
    String startTagTail = "";
    boolean attrsDirty;
    final List<String> expansion = new ArrayList<>();

    XmlElement(XmlDocument doc, String name, int start) {
        super(doc, Kind.ELEMENT, start, start);
        this.name = name;
    }

    /** Qualified name as written. */
    public String name() {
        return name;
    }

    /** Name without namespace prefix. */
    public String localName() {
        int i = name.indexOf(':');
        return i < 0 ? name : name.substring(i + 1);
    }

    public boolean is(String localName) {
        return localName().equals(localName);
    }

    // ---------------------------------------------------------------- attributes

    AttrState state(String attrName) {
        for (AttrState s : attrs) {
            if (!s.removed && s.name.equals(attrName)) {
                return s;
            }
        }
        return null;
    }

    public String attr(String attrName) {
        AttrState s = state(attrName);
        return s == null ? null : s.value;
    }

    public String attr(String attrName, String defaultValue) {
        String v = attr(attrName);
        return v == null ? defaultValue : v;
    }

    public boolean hasAttr(String attrName) {
        return state(attrName) != null;
    }

    /** Current attributes in document order. */
    public Map<String, String> attributes() {
        Map<String, String> m = new LinkedHashMap<>();
        for (AttrState s : attrs) {
            if (!s.removed) {
                m.put(s.name, s.value);
            }
        }
        return m;
    }

    public List<String> attributeNames() {
        return new ArrayList<>(attributes().keySet());
    }

    // ---------------------------------------------------------------- children

    public List<XmlNode> childNodes() {
        return Collections.unmodifiableList(children);
    }

    public List<XmlElement> children() {
        List<XmlElement> out = new ArrayList<>();
        for (XmlNode n : children) {
            if (n instanceof XmlElement) {
                out.add((XmlElement) n);
            }
        }
        return out;
    }

    public List<XmlElement> children(String localName) {
        List<XmlElement> out = new ArrayList<>();
        for (XmlElement e : children()) {
            if (e.is(localName)) {
                out.add(e);
            }
        }
        return out;
    }

    public XmlElement child(String localName) {
        for (XmlElement e : children()) {
            if (e.is(localName)) {
                return e;
            }
        }
        return null;
    }

    /** All descendant elements (depth first) with the given local name. */
    public List<XmlElement> descendants(String localName) {
        List<XmlElement> out = new ArrayList<>();
        collect(this, localName, out);
        return out;
    }

    private static void collect(XmlElement e, String localName, List<XmlElement> out) {
        for (XmlElement c : e.children()) {
            if (localName == null || c.is(localName)) {
                out.add(c);
            }
            collect(c, localName, out);
        }
    }

    /** Elements reached by a slash separated path of local names relative to this element. */
    public List<XmlElement> find(String path) {
        List<XmlElement> current = new ArrayList<>();
        current.add(this);
        for (String step : path.split("/")) {
            if (step.isEmpty()) {
                continue;
            }
            List<XmlElement> next = new ArrayList<>();
            for (XmlElement e : current) {
                next.addAll(step.equals("*") ? e.children() : e.children(step));
            }
            current = next;
        }
        return current;
    }

    /** Text content of this element (character data and CDATA of direct and nested children), entities decoded. */
    public String text() {
        StringBuilder sb = new StringBuilder();
        appendText(this, sb);
        return sb.toString();
    }

    private static void appendText(XmlElement e, StringBuilder sb) {
        for (XmlNode n : e.children) {
            if (n.kind == Kind.TEXT) {
                sb.append(XmlDocument.decode(n.sourceText()));
            } else if (n.kind == Kind.CDATA) {
                String s = n.sourceText();
                sb.append(s, 9, s.length() - 3);
            } else if (n instanceof XmlElement) {
                appendText((XmlElement) n, sb);
            }
        }
    }

    /** Trimmed text of the first child element with the given name, or null. */
    public String childText(String localName) {
        XmlElement c = child(localName);
        return c == null ? null : c.text().trim();
    }

    /** Path from the root such as {@code Server/Service[Catalina]/Connector[8080]} for messages. */
    public String path() {
        StringBuilder sb = new StringBuilder();
        for (XmlElement e = this; e != null; e = e.parent) {
            String id = e.attr("name");
            if (id == null && e.is("Connector")) {
                id = e.attr("port");
            }
            if (id == null && (e.is("Valve") || e.is("Realm") || e.is("Listener") || e.is("Manager"))) {
                String cn = e.attr("className");
                if (cn != null) {
                    id = cn.substring(cn.lastIndexOf('.') + 1);
                }
            }
            if (id == null && e.is("Context")) {
                id = e.attr("path");
            }
            String seg = e.name + (id != null ? "[" + id + "]" : "");
            sb.insert(0, sb.length() == 0 ? seg : seg + "/");
        }
        return sb.toString();
    }

    /** Leading whitespace on the line where this element starts, if the element starts the line. */
    public String indent() {
        String text = doc.originalText();
        int i = start - 1;
        while (i >= 0 && (text.charAt(i) == ' ' || text.charAt(i) == '\t')) {
            i--;
        }
        if (i < 0 || text.charAt(i) == '\n' || text.charAt(i) == '\r') {
            return text.substring(i + 1, start);
        }
        return "";
    }

    @Override
    public String toString() {
        return "<" + name + " " + attributes() + ">";
    }
}
