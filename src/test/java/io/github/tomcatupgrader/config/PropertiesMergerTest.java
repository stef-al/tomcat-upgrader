package io.github.tomcatupgrader.config;

import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;

import io.github.tomcatupgrader.TestSupport;

class PropertiesMergerTest {

    @Test
    void threeWayMergeOfCatalinaProperties() {
        String base = "common.loader=a,b\ntomcat.util.scan.StandardJarScanFilter.jarsToSkip=\\\nx.jar,\\\ny.jar\nremoved.by.user=1\nchanged=1\n";
        String mine = "common.loader=a,b\ntomcat.util.scan.StandardJarScanFilter.jarsToSkip=\\\nx.jar,\\\ny.jar,\\\nmine.jar\nchanged=2\n\n# mine\nmy.key=v\n";
        String theirs = "common.loader=a,b,c\ntomcat.util.scan.StandardJarScanFilter.jarsToSkip=\\\nx.jar,\\\ny.jar,\\\nnew.jar\nremoved.by.user=1\n"
                + "changed=1\n";
        String out = new PropertiesMerger(TestSupport.ctx("9.0.85", "9.0.124")).merge(base, mine, theirs,
                "conf/catalina.properties");
        assertTrue(out.contains("common.loader=a,b,c"), out);
        assertTrue(out.contains("new.jar") && out.contains("mine.jar"), out);
        assertTrue(out.contains("changed=2"), out);
        assertTrue(out.contains("#removed.by.user=1"), out);
        assertTrue(out.contains("# mine\nmy.key=v"), out);
    }
}
