package io.github.tomcatupgrader.config;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;

import io.github.tomcatupgrader.TestSupport;
import io.github.tomcatupgrader.core.MigrationContext;
import io.github.tomcatupgrader.xml.XmlDocument;

class ServerXmlMigratorTest {

    private static String server(String connectors, String engineContent) {
        return "<Server port=\"8005\" shutdown=\"SHUTDOWN\">\n"
                + "  <Listener className=\"org.apache.catalina.core.AprLifecycleListener\" useAprConnector=\"false\" />\n"
                + "  <GlobalNamingResources>\n  </GlobalNamingResources>\n"
                + "  <Service name=\"Catalina\">\n" + connectors
                + "    <Engine name=\"Catalina\" defaultHost=\"localhost\">\n" + engineContent
                + "      <Host name=\"localhost\" appBase=\"webapps\" />\n"
                + "    </Engine>\n  </Service>\n</Server>\n";
    }

    private static String migrate(MigrationContext ctx, String xml) {
        String out = new ServerXmlMigrator(ctx).migrate(xml, "conf/server.xml", ServerXmlMigrator.Kind.SERVER);
        XmlDocument.parse(out); // well-formed
        return out;
    }

    @Test
    void aprTlsConnectorBecomesNioWithSslHostConfig() {
        MigrationContext ctx = TestSupport.ctx("9.0.85", "10.1.62");
        String out = migrate(ctx, server("    <Connector port=\"8443\" protocol=\"org.apache.coyote.http11.Http11AprProtocol\""
                + " SSLEnabled=\"true\" SSLCertificateFile=\"conf/cert.pem\" SSLCertificateKeyFile=\"conf/key.pem\""
                + " SSLProtocol=\"TLSv1.2\" />\n", ""));
        assertTrue(out.contains("Http11NioProtocol"), out);
        assertTrue(out.contains("<SSLHostConfig protocols=\"TLSv1.2\">"), out);
        assertTrue(out.contains("certificateFile=\"conf/cert.pem\""), out);
        assertFalse(out.contains("SSLCertificateFile"), out);
        assertFalse(out.contains("useAprConnector"), out);
    }

    @Test
    void ajpSecretAndJdbcRealm() {
        MigrationContext ctx = TestSupport.ctx("9.0.85", "11.0.29");
        String out = migrate(ctx, server("    <Connector protocol=\"AJP/1.3\" port=\"8009\" requiredSecret=\"s\" />\n",
                "      <Realm className=\"org.apache.catalina.realm.JDBCRealm\" driverName=\"org.h2.Driver\""
                        + " connectionURL=\"jdbc:h2:mem:x\" userTable=\"u\" userNameCol=\"n\" userCredCol=\"p\""
                        + " userRoleTable=\"r\" roleNameCol=\"role\" />\n"));
        assertTrue(out.contains("secret=\"s\""), out);
        assertFalse(out.contains("requiredSecret"), out);
        assertTrue(out.contains("org.apache.catalina.realm.DataSourceRealm"), out);
        assertTrue(out.contains("dataSourceName=\"jdbc/TomcatRealm\""), out);
        assertTrue(out.contains("<Resource name=\"jdbc/TomcatRealm\""), out);
    }

    @Test
    void contextDefaultsCookieProcessorDbcpAndMail() {
        MigrationContext ctx = TestSupport.ctx("9.0.85", "10.1.62");
        String out = new ServerXmlMigrator(ctx).migrate("<Context>\n"
                + "  <CookieProcessor className=\"org.apache.tomcat.util.http.LegacyCookieProcessor\" />\n"
                + "  <Resource name=\"jdbc/x\" type=\"javax.sql.DataSource\" maxActive=\"20\" maxWait=\"5000\" />\n"
                + "  <Resource name=\"mail/s\" type=\"javax.mail.Session\" />\n"
                + "  <Loader reloadable=\"true\" />\n"
                + "</Context>\n", "conf/context.xml", ServerXmlMigrator.Kind.GLOBAL_CONTEXT);
        assertTrue(out.contains("Rfc6265CookieProcessor"), out);
        assertTrue(out.contains("maxTotal=\"20\"") && out.contains("maxWaitMillis=\"5000\""), out);
        assertTrue(out.contains("type=\"jakarta.mail.Session\""), out);
        assertFalse(out.contains("reloadable"), "Loader reloadable is dropped, not moved: " + out);
    }

    @Test
    void preserveBehaviourKeepsIgnoredPoolSettingsAndPinsDefaults() {
        MigrationContext ctx = TestSupport.ctx("9.0.85", "11.0.29");
        ctx.options.preserveBehavior = true;
        String out = migrate(ctx, server("    <Connector port=\"8080\" protocol=\"HTTP/1.1\" />\n", ""));
        assertTrue(out.contains("maxParameterCount=\"10000\""), out);
    }

    @Test
    void patchReleaseRulesForMinorUpgrades() {
        MigrationContext ctx = TestSupport.ctx("9.0.85", "9.0.124");
        String out = migrate(ctx, server("    <Connector port=\"8443\" protocol=\"HTTP/1.1\" SSLEnabled=\"true\">\n"
                + "      <SSLHostConfig hostName=\"a\" ciphers=\"HIGH:!aNULL:!EXPORT:!SSLv3\" />\n"
                + "      <SSLHostConfig hostName=\"b\" />\n    </Connector>\n", ""));
        assertTrue(out.contains("ciphers=\"HIGH:!aNULL\""), out);
        assertTrue(TestSupport.hasFinding(ctx, "C149", "50 parts"), TestSupport.rules(ctx));
        assertTrue(TestSupport.hasFinding(ctx, "C150", null), TestSupport.rules(ctx));
        assertTrue(out.contains("protocol=\"HTTP/1.1\""), "nothing structural changes within the 9.0 line: " + out);
        assertTrue(out.contains("useAprConnector"), "useAprConnector still exists in 9.0: " + out);
    }

    @Test
    void obsoleteCipherAliasesAreRemoved() {
        assertEquals("HIGH:!aNULL:!MD5", ServerXmlMigrator.withoutObsoleteCipherAliases("HIGH:!aNULL:!EXPORT:!MD5:-KRB5"));
        assertEquals("TLS_AES_128_GCM_SHA256,TLS_AES_256_GCM_SHA384",
                ServerXmlMigrator.withoutObsoleteCipherAliases("TLS_AES_128_GCM_SHA256,TLS_AES_256_GCM_SHA384"));
    }
}
