package io.github.tomcatupgrader.core;

import java.util.Objects;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * An Apache Tomcat version such as {@code 9.0.124} or {@code 11.0.0-M5}.
 * Milestone releases sort before the corresponding final release.
 */
public final class TomcatVersion implements Comparable<TomcatVersion> {

    private static final Pattern PATTERN =
            Pattern.compile("^(\\d+)\\.(\\d+)(?:\\.(\\d+))?(?:\\.\\d+)?(?:[.-]M(\\d+))?$");

    private final int major;
    private final int minor;
    private final int patch;
    /** 0 for a final release, otherwise the milestone number. */
    private final int milestone;

    private TomcatVersion(int major, int minor, int patch, int milestone) {
        this.major = major;
        this.minor = minor;
        this.patch = patch;
        this.milestone = milestone;
    }

    public static TomcatVersion parse(String text) {
        if (text == null) {
            throw new IllegalArgumentException("version is null");
        }
        String t = text.trim();
        if (t.startsWith("v")) {
            t = t.substring(1);
        }
        Matcher m = PATTERN.matcher(t);
        if (!m.matches()) {
            throw new IllegalArgumentException("Not a Tomcat version: " + text);
        }
        int patch = m.group(3) == null ? 0 : Integer.parseInt(m.group(3));
        int ms = m.group(4) == null ? 0 : Integer.parseInt(m.group(4));
        return new TomcatVersion(Integer.parseInt(m.group(1)), Integer.parseInt(m.group(2)), patch, ms);
    }

    public static boolean isValid(String text) {
        try {
            parse(text);
            return true;
        } catch (IllegalArgumentException e) {
            return false;
        }
    }

    public int major() {
        return major;
    }

    public int minor() {
        return minor;
    }

    public int patch() {
        return patch;
    }

    public boolean isMilestone() {
        return milestone > 0;
    }

    /** The release line, e.g. {@code 9.0}, {@code 10.1}, {@code 11.0}. */
    public String line() {
        return major + "." + minor;
    }

    public boolean isLine(String line) {
        return line().equals(line);
    }

    /** Whether this version uses the jakarta.* namespace (Tomcat 10.0 onwards). */
    public boolean isJakarta() {
        return major >= 10;
    }

    /** Minimum Java feature version required to run this Tomcat line. */
    public int minimumJava() {
        if (major <= 9 || (major == 10 && minor == 0)) {
            return 8;
        }
        if (major == 10) {
            return 11;
        }
        if (major == 11) {
            return 17;
        }
        return 21;
    }

    /** Servlet specification version of this line. */
    public String servletSpec() {
        if (major <= 9) {
            return "4.0";
        }
        if (major == 10 && minor == 0) {
            return "5.0";
        }
        if (major == 10) {
            return "6.0";
        }
        if (major == 11) {
            return "6.1";
        }
        return "6.2";
    }

    /** Jakarta EE (or Java EE) platform level aligned with this line. */
    public String eeLevel() {
        if (major <= 9) {
            return "Java EE 8";
        }
        if (major == 10 && minor == 0) {
            return "Jakarta EE 9";
        }
        if (major == 10) {
            return "Jakarta EE 10";
        }
        if (major == 11) {
            return "Jakarta EE 11";
        }
        return "Jakarta EE 12";
    }

    public boolean isAtLeast(String other) {
        return compareTo(parse(other)) >= 0;
    }

    public boolean isBefore(String other) {
        return compareTo(parse(other)) < 0;
    }

    @Override
    public int compareTo(TomcatVersion o) {
        int c = Integer.compare(major, o.major);
        if (c != 0) {
            return c;
        }
        c = Integer.compare(minor, o.minor);
        if (c != 0) {
            return c;
        }
        c = Integer.compare(patch, o.patch);
        if (c != 0) {
            return c;
        }
        int a = milestone == 0 ? Integer.MAX_VALUE : milestone;
        int b = o.milestone == 0 ? Integer.MAX_VALUE : o.milestone;
        return Integer.compare(a, b);
    }

    /** Compares release lines only: negative if this line is older than {@code otherLine}. */
    public int compareLine(String otherLine) {
        TomcatVersion o = parse(otherLine + ".0");
        int c = Integer.compare(major, o.major);
        return c != 0 ? c : Integer.compare(minor, o.minor);
    }

    @Override
    public boolean equals(Object o) {
        if (!(o instanceof TomcatVersion)) {
            return false;
        }
        TomcatVersion v = (TomcatVersion) o;
        return major == v.major && minor == v.minor && patch == v.patch && milestone == v.milestone;
    }

    @Override
    public int hashCode() {
        return Objects.hash(major, minor, patch, milestone);
    }

    @Override
    public String toString() {
        return major + "." + minor + "." + patch + (milestone > 0 ? "-M" + milestone : "");
    }
}
