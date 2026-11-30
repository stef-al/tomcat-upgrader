package io.github.tomcatupgrader.config;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;

import io.github.tomcatupgrader.TestSupport;
import io.github.tomcatupgrader.core.MigrationContext;
import io.github.tomcatupgrader.xml.XmlDocument;

class WebXmlMigratorTest {

    private static final String APP = "<web-app>\n"
            + "  <filter>\n    <filter-name>f</filter-name>\n"
            + "    <filter-class>org.apache.catalina.filters.FailedRequestFilter</filter-class>\n  </filter>\n"
            + "  <filter-mapping>\n    <filter-name>f</filter-name>\n    <url-pattern>/*</url-pattern>\n"
            + "  </filter-mapping>\n"
            + "  <filter>\n    <filter-name>h</filter-name>\n"
            + "    <filter-class>org.apache.catalina.filters.HttpHeaderSecurityFilter</filter-class>\n"
            + "    <init-param>\n      <param-name>xssProtectionEnabled</param-name>\n"
            + "      <param-value>true</param-value>\n    </init-param>\n  </filter>\n"
            + "</web-app>\n";

    private static String active(String xml) {
        return xml.replaceAll("(?s)<!--.*?-->", "");
    }

    @Test
    void removedFiltersAndParametersForTomcat11() {
        MigrationContext ctx = TestSupport.ctx("9.0.85", "11.0.29");
        String out = new WebXmlMigrator(ctx).applyRules(APP, "WEB-INF/web.xml", false);
        XmlDocument.parse(out);
        assertFalse(active(out).contains("FailedRequestFilter"), out);
        assertFalse(active(out).contains("<filter-name>f</filter-name>"), "the mapping goes too: " + out);
        assertFalse(active(out).contains("xssProtectionEnabled"), out);
        assertTrue(active(out).contains("HttpHeaderSecurityFilter"), out);
    }

    @Test
    void nothingToDoForTomcat101() {
        MigrationContext ctx = TestSupport.ctx("9.0.85", "10.1.62");
        String out = new WebXmlMigrator(ctx).applyRules(APP, "WEB-INF/web.xml", false);
        assertTrue(active(out).contains("FailedRequestFilter"), out);
    }

    @Test
    void confWebXmlMergeCarriesCustomizations() {
        MigrationContext ctx = TestSupport.ctx("9.0.85", "10.1.62");
        String base = "<web-app>\n  <servlet>\n    <servlet-name>default</servlet-name>\n"
                + "    <servlet-class>org.apache.catalina.servlets.DefaultServlet</servlet-class>\n"
                + "    <init-param>\n      <param-name>listings</param-name>\n      <param-value>false</param-value>\n"
                + "    </init-param>\n  </servlet>\n"
                + "  <session-config>\n    <session-timeout>30</session-timeout>\n  </session-config>\n</web-app>\n";
        String mine = base.replace("<param-value>false</param-value>", "<param-value>true</param-value>")
                .replace("<session-timeout>30", "<session-timeout>60");
        String theirs = base.replace("</web-app>", "  <mime-mapping>\n    <extension>new</extension>\n"
                + "    <mime-type>x/new</mime-type>\n  </mime-mapping>\n</web-app>");
        String out = new WebXmlMigrator(ctx).mergeConfWebXml(base, mine, theirs, "conf/web.xml");
        assertTrue(out.contains("<param-value>true</param-value>"), out);
        assertTrue(out.contains("<session-timeout>60</session-timeout>"), out);
        assertTrue(out.contains("<extension>new</extension>"), out);
    }
}
