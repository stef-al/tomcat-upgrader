package io.github.tomcatupgrader.props;

import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

/**
 * A formatting-preserving {@code .properties} file. Logical lines (with backslash continuations) are kept as raw
 * text, so untouched entries and comments are written back exactly as read.
 */
public final class PropertiesFile {

    /** One logical entry: a property, a comment or a blank line. */
    public static final class Entry {
        String raw;
        final String key;
        String value;
        final boolean property;

        Entry(String raw, String key, String value, boolean property) {
            this.raw = raw;
            this.key = key;
            this.value = value;
            this.property = property;
        }

        public String key() {
            return key;
        }

        public String value() {
            return value;
        }

        public boolean isProperty() {
            return property;
        }

        public String raw() {
            return raw;
        }
    }

    private final List<Entry> entries = new ArrayList<>();
    private final String lineSep;
    private final boolean endsWithNewline;

    private PropertiesFile(String lineSep, boolean endsWithNewline) {
        this.lineSep = lineSep;
        this.endsWithNewline = endsWithNewline;
    }

    public static PropertiesFile parse(String text) {
        String sep = text.contains("\r\n") ? "\r\n" : "\n";
        PropertiesFile pf = new PropertiesFile(sep, text.isEmpty() || text.endsWith("\n"));
        String[] lines = text.replace("\r\n", "\n").split("\n", -1);
        int n = lines.length;
        if (n > 0 && lines[n - 1].isEmpty()) {
            n--;
        }
        int i = 0;
        while (i < n) {
            String line = lines[i];
            String trimmed = stripLeading(line);
            if (trimmed.isEmpty() || trimmed.charAt(0) == '#' || trimmed.charAt(0) == '!') {
                pf.entries.add(new Entry(line, null, null, false));
                i++;
                continue;
            }
            StringBuilder raw = new StringBuilder(line);
            StringBuilder logical = new StringBuilder(trimmed);
            while (endsWithContinuation(logical) && i + 1 < n) {
                logical.setLength(logical.length() - 1);
                i++;
                raw.append(sep).append(lines[i]);
                logical.append(stripLeading(lines[i]));
            }
            if (endsWithContinuation(logical)) {
                logical.setLength(logical.length() - 1);
            }
            String[] kv = splitKeyValue(logical.toString());
            pf.entries.add(new Entry(raw.toString(), kv[0], kv[1], true));
            i++;
        }
        return pf;
    }

    private static boolean endsWithContinuation(CharSequence s) {
        int count = 0;
        for (int i = s.length() - 1; i >= 0 && s.charAt(i) == '\\'; i--) {
            count++;
        }
        return count % 2 == 1;
    }

    private static String stripLeading(String s) {
        int i = 0;
        while (i < s.length() && (s.charAt(i) == ' ' || s.charAt(i) == '\t' || s.charAt(i) == '\f')) {
            i++;
        }
        return s.substring(i);
    }

    private static String[] splitKeyValue(String line) {
        int i = 0;
        StringBuilder key = new StringBuilder();
        while (i < line.length()) {
            char c = line.charAt(i);
            if (c == '\\' && i + 1 < line.length()) {
                key.append(c).append(line.charAt(i + 1));
                i += 2;
                continue;
            }
            if (c == '=' || c == ':' || c == ' ' || c == '\t' || c == '\f') {
                break;
            }
            key.append(c);
            i++;
        }
        while (i < line.length() && (line.charAt(i) == ' ' || line.charAt(i) == '\t' || line.charAt(i) == '\f')) {
            i++;
        }
        if (i < line.length() && (line.charAt(i) == '=' || line.charAt(i) == ':')) {
            i++;
        }
        while (i < line.length() && (line.charAt(i) == ' ' || line.charAt(i) == '\t' || line.charAt(i) == '\f')) {
            i++;
        }
        return new String[] {unescape(key.toString()), unescape(line.substring(i))};
    }

    static String unescape(String s) {
        if (s.indexOf('\\') < 0) {
            return s;
        }
        StringBuilder sb = new StringBuilder(s.length());
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            if (c != '\\' || i + 1 >= s.length()) {
                sb.append(c);
                continue;
            }
            char n = s.charAt(++i);
            switch (n) {
                case 't':
                    sb.append('\t');
                    break;
                case 'n':
                    sb.append('\n');
                    break;
                case 'r':
                    sb.append('\r');
                    break;
                case 'f':
                    sb.append('\f');
                    break;
                case 'u':
                    if (i + 4 < s.length()) {
                        try {
                            sb.append((char) Integer.parseInt(s.substring(i + 1, i + 5), 16));
                            i += 4;
                            break;
                        } catch (NumberFormatException e) {
                            // fall through
                        }
                    }
                    sb.append(n);
                    break;
                default:
                    sb.append(n);
            }
        }
        return sb.toString();
    }

    static String escapeKey(String k) {
        StringBuilder sb = new StringBuilder();
        for (char c : k.toCharArray()) {
            if (c == ' ' || c == '=' || c == ':' || c == '#' || c == '!' || c == '\\') {
                sb.append('\\');
            }
            sb.append(c);
        }
        return sb.toString();
    }

    static String escapeValue(String v) {
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < v.length(); i++) {
            char c = v.charAt(i);
            if (c == '\\') {
                sb.append("\\\\");
            } else if (c == '\n') {
                sb.append("\\n");
            } else if (c == '\r') {
                sb.append("\\r");
            } else if (c == '\t') {
                sb.append("\\t");
            } else if (i == 0 && c == ' ') {
                sb.append("\\ ");
            } else {
                sb.append(c);
            }
        }
        return sb.toString();
    }

    // ------------------------------------------------------------------ queries

    public List<Entry> entries() {
        return entries;
    }

    public boolean has(String key) {
        return find(key) != null;
    }

    public String get(String key) {
        Entry e = find(key);
        return e == null ? null : e.value;
    }

    public Set<String> keys() {
        Set<String> s = new LinkedHashSet<>();
        for (Entry e : entries) {
            if (e.property) {
                s.add(e.key);
            }
        }
        return s;
    }

    private Entry find(String key) {
        Entry found = null;
        for (Entry e : entries) {
            if (e.property && e.key.equals(key)) {
                found = e;
            }
        }
        return found;
    }

    // ------------------------------------------------------------------ edits

    /** Sets a value, keeping the entry's position. Multi-line list values keep the {@code ,\} layout. */
    public void set(String key, String value) {
        Entry e = find(key);
        if (e != null) {
            if (value.equals(e.value)) {
                return;
            }
            boolean multiline = e.raw.contains("\\" + lineSep) || e.raw.contains("\\\n");
            e.raw = format(key, value, multiline);
            e.value = value;
            return;
        }
        entries.add(new Entry(format(key, value, false), key, value, true));
    }

    /** Appends a new property (with an optional comment line above it). */
    public void add(String key, String value, String comment) {
        if (comment != null) {
            entries.add(new Entry("# " + comment, null, null, false));
        }
        set(key, value);
    }

    public void remove(String key) {
        entries.removeIf(e -> e.property && e.key.equals(key));
    }

    /** Comments out a property instead of deleting it. */
    public void commentOut(String key, String reason) {
        for (int i = 0; i < entries.size(); i++) {
            Entry e = entries.get(i);
            if (e.property && e.key.equals(key)) {
                StringBuilder sb = new StringBuilder();
                sb.append("# tomcat-upgrader: ").append(reason).append(lineSep);
                String[] lines = e.raw.split("\r?\n", -1);
                for (int j = 0; j < lines.length; j++) {
                    if (j > 0) {
                        sb.append(lineSep);
                    }
                    sb.append("#").append(lines[j]);
                }
                entries.set(i, new Entry(sb.toString(), null, null, false));
            }
        }
    }

    private String format(String key, String value, boolean multiline) {
        if (multiline && value.contains(",")) {
            String[] items = value.split(",");
            StringBuilder sb = new StringBuilder(escapeKey(key)).append("=\\").append(lineSep);
            for (int i = 0; i < items.length; i++) {
                sb.append(escapeValue(items[i].trim()));
                if (i < items.length - 1) {
                    sb.append(",\\").append(lineSep);
                }
            }
            return sb.toString();
        }
        return escapeKey(key) + "=" + escapeValue(value);
    }

    public String render() {
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < entries.size(); i++) {
            sb.append(entries.get(i).raw.replace("\r\n", "\n").replace("\n", lineSep));
            if (i < entries.size() - 1 || endsWithNewline) {
                sb.append(lineSep);
            }
        }
        return sb.toString();
    }

    public String lineSeparator() {
        return lineSep;
    }

    /** Splits a comma separated list value into trimmed, non-empty items. */
    public static List<String> listItems(String value) {
        List<String> out = new ArrayList<>();
        if (value == null) {
            return out;
        }
        for (String s : value.split(",")) {
            String t = s.trim();
            if (!t.isEmpty()) {
                out.add(t);
            }
        }
        return out;
    }
}
