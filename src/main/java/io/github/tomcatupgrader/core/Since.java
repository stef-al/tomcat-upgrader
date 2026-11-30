package io.github.tomcatupgrader.core;

import java.util.LinkedHashMap;
import java.util.Map;

/**
 * Describes from which version of each Tomcat release line a change is in effect.
 *
 * <p>Entries are given per release line, e.g. {@code Since.of("9.0.74", "10.1.8", "11.0.0-M5")} for a change that was
 * back-ported to several lines. A line can be marked as never receiving the change with {@code "10.0:never"}.
 * For a line without an entry the change is in effect if an older line has an entry (changes made in a major
 * version persist in later ones), otherwise it is not.</p>
 */
public final class Since {

    private final Map<String, TomcatVersion> firstVersionPerLine = new LinkedHashMap<>();
    private final Map<String, Boolean> neverLines = new LinkedHashMap<>();
    private final String display;

    private Since(String[] specs) {
        StringBuilder sb = new StringBuilder();
        for (String spec : specs) {
            if (spec.endsWith(":never")) {
                neverLines.put(spec.substring(0, spec.indexOf(':')), Boolean.TRUE);
                continue;
            }
            TomcatVersion v = TomcatVersion.parse(spec);
            firstVersionPerLine.put(v.line(), v);
            if (sb.length() > 0) {
                sb.append(", ");
            }
            sb.append(spec);
        }
        display = sb.toString();
    }

    public static Since of(String... specs) {
        return new Since(specs);
    }

    /** A change present in every version considered by this tool (e.g. Java version checks). */
    public static Since always() {
        return new Since(new String[] {"9.0.0-M1"});
    }

    /** Whether the change is present in the given version. */
    public boolean in(TomcatVersion v) {
        String line = v.line();
        if (neverLines.containsKey(line)) {
            return false;
        }
        TomcatVersion first = firstVersionPerLine.get(line);
        if (first != null) {
            return v.compareTo(first) >= 0;
        }
        for (TomcatVersion f : firstVersionPerLine.values()) {
            if (v.compareLine(f.line()) > 0) {
                return true;
            }
        }
        return false;
    }

    /** The release that brought the change into the line of {@code v} (or the newest older line), for messages. */
    public String versionFor(TomcatVersion v) {
        TomcatVersion first = firstVersionPerLine.get(v.line());
        if (first != null) {
            return first.toString();
        }
        TomcatVersion best = null;
        for (TomcatVersion f : firstVersionPerLine.values()) {
            if (v.compareLine(f.line()) > 0 && (best == null || f.compareTo(best) > 0)) {
                best = f;
            }
        }
        return best == null ? display : best.toString();
    }

    /** Whether upgrading from {@code source} to {@code target} crosses this change. */
    public boolean crossed(TomcatVersion source, TomcatVersion target) {
        return !in(source) && in(target);
    }

    @Override
    public String toString() {
        return display;
    }
}
