package io.github.tomcatupgrader.security;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Locale;

import io.github.tomcatupgrader.core.TomcatVersion;
import io.github.tomcatupgrader.util.FileUtil;

/**
 * Vulnerabilities fixed in Apache Tomcat releases, from the project's security pages (see
 * tools/data/security_index.py). Used to tell what an upgrade fixes and what the target still has.
 */
public final class SecurityAdvisories {

    /** One vulnerability as fixed in one release. */
    public static final class Advisory {
        public final TomcatVersion fixedIn;
        /** Release date (yyyy-mm-dd), or null when the fixing release is not out yet. */
        public final String released;
        public final String severity;
        public final String cves;
        public final String title;
        final List<TomcatVersion[]> affects = new ArrayList<>();

        Advisory(TomcatVersion fixedIn, String released, String severity, String cves, String title) {
            this.fixedIn = fixedIn;
            this.released = released;
            this.severity = severity;
            this.cves = cves;
            this.title = title;
        }

        /** Whether the given version is affected (inside an affected range of its own line). */
        public boolean affects(TomcatVersion v) {
            for (TomcatVersion[] r : affects) {
                if (r[0].line().equals(v.line()) && r[0].compareTo(v) <= 0 && v.compareTo(r[1]) <= 0) {
                    return true;
                }
            }
            return false;
        }

        public boolean isReleased() {
            return released != null;
        }

        public int rank() {
            switch (severity.toLowerCase(Locale.ROOT)) {
                case "critical":
                    return 0;
                case "high":
                case "important":
                    return 1;
                case "moderate":
                    return 2;
                default:
                    return 3;
            }
        }

        @Override
        public String toString() {
            return cves + " (" + severity + ", fixed in " + fixedIn + (released == null ? ", not yet released" : "")
                    + "): " + title;
        }
    }

    private static SecurityAdvisories bundled;

    private final List<Advisory> all = new ArrayList<>();

    public static synchronized SecurityAdvisories bundled() {
        if (bundled == null) {
            bundled = parse(FileUtil.readResource("security/fixes.tsv"));
        }
        return bundled;
    }

    static SecurityAdvisories parse(String tsv) {
        SecurityAdvisories s = new SecurityAdvisories();
        if (tsv == null) {
            return s;
        }
        for (String line : tsv.split("\n")) {
            if (line.startsWith("#") || line.trim().isEmpty()) {
                continue;
            }
            String[] p = line.split("\t", -1);
            if (p.length < 6 || !TomcatVersion.isValid(p[0])) {
                continue;
            }
            Advisory a = new Advisory(TomcatVersion.parse(p[0]), p[1].equals("unreleased") || p[1].isEmpty() ? null
                    : p[1], p[2], p[3], p[4]);
            for (String r : p[5].split(";")) {
                String[] lohi = r.split("\\.\\.");
                if (lohi.length == 2 && TomcatVersion.isValid(lohi[0]) && TomcatVersion.isValid(lohi[1])) {
                    a.affects.add(new TomcatVersion[] {TomcatVersion.parse(lohi[0]), TomcatVersion.parse(lohi[1])});
                }
            }
            if (a.affects.isEmpty()) {
                // no range given: everything of the line before the fix
                a.affects.add(new TomcatVersion[] {TomcatVersion.parse(a.fixedIn.line() + ".0-M1"), previous(a.fixedIn)});
            }
            s.all.add(a);
        }
        return s;
    }

    private static TomcatVersion previous(TomcatVersion v) {
        return v.patch() > 0 ? TomcatVersion.parse(v.line() + "." + (v.patch() - 1)) : v;
    }

    /** Released fixes for vulnerabilities that affect {@code version}, worst first. */
    public List<Advisory> affecting(TomcatVersion version) {
        List<Advisory> l = new ArrayList<>();
        for (Advisory a : all) {
            if (a.affects(version)) {
                l.add(a);
            }
        }
        Collections.sort(l, (x, y) -> x.rank() != y.rank() ? Integer.compare(x.rank(), y.rank())
                : y.fixedIn.compareTo(x.fixedIn));
        return l;
    }

    /** Vulnerabilities of {@code source} that {@code target} no longer has. */
    public List<Advisory> fixedBy(TomcatVersion source, TomcatVersion target) {
        List<Advisory> l = new ArrayList<>();
        for (Advisory a : affecting(source)) {
            if (!target.line().equals(a.fixedIn.line()) || a.fixedIn.compareTo(target) <= 0) {
                // cross-line: the target line carries the fix unless one of its own entries says otherwise
                if (!affectsLine(a, target)) {
                    l.add(a);
                }
            }
        }
        return l;
    }

    private boolean affectsLine(Advisory a, TomcatVersion target) {
        for (Advisory b : all) {
            if (b.cves.equals(a.cves) && b.affects(target)) {
                return true;
            }
        }
        return false;
    }

    /** Newest release of a line that appears in the table, or null. */
    public TomcatVersion latestRelease(String line) {
        TomcatVersion best = null;
        for (Advisory a : all) {
            if (a.isReleased() && a.fixedIn.line().equals(line) && (best == null || a.fixedIn.compareTo(best) > 0)) {
                best = a.fixedIn;
            }
        }
        return best;
    }

    public int size() {
        return all.size();
    }
}
