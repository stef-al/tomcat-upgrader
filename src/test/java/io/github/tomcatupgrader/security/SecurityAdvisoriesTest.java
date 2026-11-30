package io.github.tomcatupgrader.security;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;

import org.junit.jupiter.api.Test;

import io.github.tomcatupgrader.core.TomcatVersion;

class SecurityAdvisoriesTest {

    private static final String TSV = "# header\n"
            + "9.0.125\tunreleased\tcritical\tCVE-2026-3\tNot fixed yet\t9.0.124..9.0.124\n"
            + "9.0.124\t2026-11-13\tlow\tCVE-2026-2\tFixed in 124\t9.0.0.M1..9.0.123\n"
            + "10.1.62\t2026-11-13\tlow\tCVE-2026-2\tFixed in 124\t10.1.0-M1..10.1.61\n"
            + "9.0.100\t2025-02-17\timportant\tCVE-2025-1\tOld one\t9.0.0.M1..9.0.99\n";

    private static TomcatVersion v(String s) {
        return TomcatVersion.parse(s);
    }

    @Test
    void fixedByAMinorUpgrade() {
        SecurityAdvisories s = SecurityAdvisories.parse(TSV);
        List<SecurityAdvisories.Advisory> fixed = s.fixedBy(v("9.0.95"), v("9.0.124"));
        assertEquals(2, fixed.size());
        assertEquals("important", fixed.get(0).severity, "worst first");
        assertTrue(s.fixedBy(v("9.0.95"), v("9.0.110")).stream().noneMatch(a -> a.cves.equals("CVE-2026-2")));
    }

    @Test
    void fixedByAMajorUpgradeUnlessTheTargetIsAffected() {
        SecurityAdvisories s = SecurityAdvisories.parse(TSV);
        assertEquals(2, s.fixedBy(v("9.0.95"), v("10.1.62")).size());
        assertEquals(1, s.fixedBy(v("9.0.95"), v("10.1.40")).size(), "10.1.40 still has CVE-2026-2");
    }

    @Test
    void openIssuesOfTheTarget() {
        SecurityAdvisories s = SecurityAdvisories.parse(TSV);
        List<SecurityAdvisories.Advisory> open = s.affecting(v("9.0.124"));
        assertEquals(1, open.size());
        assertFalse(open.get(0).isReleased());
        assertEquals(v("9.0.124"), s.latestRelease("9.0"));
    }

    @Test
    void bundledTableIsLoaded() {
        assertTrue(SecurityAdvisories.bundled().size() > 300);
    }
}
