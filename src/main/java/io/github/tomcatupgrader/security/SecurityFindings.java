package io.github.tomcatupgrader.security;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import io.github.tomcatupgrader.core.Finding.Severity;
import io.github.tomcatupgrader.core.MigrationContext;
import io.github.tomcatupgrader.core.TomcatVersion;
import io.github.tomcatupgrader.rules.Rules;
import io.github.tomcatupgrader.security.SecurityAdvisories.Advisory;

/** Adds the security part of a report: what an upgrade fixes and what the target still has. */
public final class SecurityFindings {

    private SecurityFindings() {
    }

    public static void report(MigrationContext ctx, TomcatVersion source, TomcatVersion target, String file) {
        SecurityAdvisories s = SecurityAdvisories.bundled();
        if (s.size() == 0 || source == null || target == null) {
            return;
        }
        List<Advisory> fixed = s.fixedBy(source, target);
        if (!fixed.isEmpty()) {
            ctx.add(Rules.SECURITY_FIXED.finding(Severity.INFO).file(file).fixed(true).message("Upgrading from "
                    + source + " to " + target + " fixes " + fixed.size() + " published "
                    + (fixed.size() == 1 ? "vulnerability" : "vulnerabilities") + " (" + bySeverity(fixed) + ")")
                    .detail(lines(fixed)).build());
        }
        List<Advisory> open = s.affecting(target);
        List<Advisory> released = new java.util.ArrayList<>();
        List<Advisory> unreleased = new java.util.ArrayList<>();
        TomcatVersion fixRelease = null;
        for (Advisory a : open) {
            if (a.isReleased()) {
                released.add(a);
                if (fixRelease == null || a.fixedIn.compareTo(fixRelease) > 0) {
                    fixRelease = a.fixedIn;
                }
            } else {
                unreleased.add(a);
            }
        }
        if (!released.isEmpty()) {
            ctx.add(Rules.SECURITY_OPEN.finding(Severity.WARNING).file(file).message("Tomcat " + target + " is "
                    + "affected by " + released.size() + " published " + (released.size() == 1 ? "vulnerability"
                            : "vulnerabilities") + " (" + bySeverity(released) + ") fixed in later releases; "
                    + "consider " + fixRelease + " or newer as the target").detail(lines(released)).build());
        }
        if (!unreleased.isEmpty()) {
            ctx.add(Rules.SECURITY_OPEN.finding(Severity.WARNING).file(file).message("Tomcat " + target + " is "
                    + "affected by " + unreleased.size() + " announced " + (unreleased.size() == 1 ? "vulnerability"
                            : "vulnerabilities") + " without a released fix yet (" + bySeverity(unreleased)
                    + "); check the Tomcat security page for mitigations").detail(lines(unreleased)).build());
        }
    }

    private static String bySeverity(List<Advisory> l) {
        Map<String, Integer> m = new LinkedHashMap<>();
        for (String sev : new String[] {"critical", "high", "important", "moderate", "low"}) {
            for (Advisory a : l) {
                if (a.severity.equals(sev)) {
                    m.merge(sev, 1, Integer::sum);
                }
            }
        }
        StringBuilder sb = new StringBuilder();
        for (Map.Entry<String, Integer> e : m.entrySet()) {
            sb.append(sb.length() > 0 ? ", " : "").append(e.getValue()).append(' ').append(e.getKey());
        }
        return sb.toString();
    }

    private static String lines(List<Advisory> l) {
        StringBuilder sb = new StringBuilder();
        for (Advisory a : l) {
            sb.append(a).append('\n');
        }
        return sb.toString().trim();
    }
}
