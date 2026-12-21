package io.github.tomcatupgrader.apps;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import io.github.tomcatupgrader.TestSupport;
import io.github.tomcatupgrader.core.MigrationContext;

class AppConverterTest {

    private static final String WEB_XML = "<web-app>\n"
            + "  <filter>\n    <filter-name>f</filter-name>\n"
            + "    <filter-class>org.apache.catalina.filters.FailedRequestFilter</filter-class>\n  </filter>\n"
            + "  <filter-mapping>\n    <filter-name>f</filter-name>\n    <url-pattern>/*</url-pattern>\n"
            + "  </filter-mapping>\n"
            + "  <resource-env-ref>\n    <resource-env-ref-name>jsp</resource-env-ref-name>\n"
            + "    <resource-env-ref-type>javax.servlet.jsp.JspFactory</resource-env-ref-type>\n"
            + "  </resource-env-ref>\n"
            + "</web-app>\n";

    private static final String CONTEXT_XML = "<Context>\n  <CookieProcessor "
            + "className=\"org.apache.tomcat.util.http.LegacyCookieProcessor\"/>\n</Context>\n";

    @TempDir Path temp;

    private Path app() throws IOException {
        Path app = temp.resolve("shop");
        Files.createDirectories(app.resolve("WEB-INF"));
        Files.createDirectories(app.resolve("META-INF"));
        Files.writeString(app.resolve("WEB-INF/web.xml"), WEB_XML);
        Files.writeString(app.resolve("META-INF/context.xml"), CONTEXT_XML);
        return app;
    }

    private Path war(String name) throws IOException {
        Path war = temp.resolve(name);
        try (OutputStream os = Files.newOutputStream(war); ZipOutputStream z = new ZipOutputStream(os)) {
            for (String[] e : new String[][] {{"META-INF/context.xml", CONTEXT_XML}, {"WEB-INF/web.xml", WEB_XML},
                {"index.html", "shop"}}) {
                z.putNextEntry(new ZipEntry(e[0]));
                z.write(e[1].getBytes(StandardCharsets.UTF_8));
                z.closeEntry();
            }
        }
        return war;
    }

    @Test
    void planningReportsTheDescriptorEditsAndWritesNothing() throws IOException {
        Path app = app();
        MigrationContext ctx = TestSupport.ctx("9.0.85", "11.0.29");
        assertEquals(2, new AppConverter(ctx).planDescriptors(app, "webapps/shop", false));
        assertTrue(TestSupport.hasFinding(ctx, "C134", "FailedRequestFilter"), TestSupport.rules(ctx));
        assertTrue(TestSupport.hasFinding(ctx, "C133", "javax.servlet.jsp.JspFactory"), TestSupport.rules(ctx));
        assertEquals(WEB_XML, Files.readString(app.resolve("WEB-INF/web.xml")));
        assertEquals(CONTEXT_XML, Files.readString(app.resolve("META-INF/context.xml")));
    }

    @Test
    void planningForAConvertedApplicationSeesTheJakartaNames() throws IOException {
        MigrationContext ctx = TestSupport.ctx("9.0.85", "11.0.29");
        new AppConverter(ctx).planDescriptors(app(), "webapps/shop", true);
        assertTrue(TestSupport.hasFinding(ctx, "C134", "FailedRequestFilter"), TestSupport.rules(ctx));
        assertFalse(TestSupport.hasFinding(ctx, "C133", null), "the conversion renames javax types itself: "
                + TestSupport.rules(ctx));
    }

    @Test
    void planningAnArchiveMatchesMigratingACopy() throws IOException {
        Path war = war("shop.war");
        byte[] before = Files.readAllBytes(war);
        MigrationContext planned = TestSupport.ctx("9.0.85", "11.0.29");
        assertEquals(2, new AppConverter(planned).planDescriptors(war, "shop.war", false));
        assertArrayEquals(before, Files.readAllBytes(war));

        Path copy = Files.copy(war, temp.resolve("copy.war"));
        Path sibling = Files.writeString(temp.resolve("copy.war.tmp"), "unrelated");
        MigrationContext migrated = TestSupport.ctx("9.0.85", "11.0.29");
        assertEquals(2, new AppConverter(migrated).migrateDescriptors(copy, "shop.war"));
        assertEquals("unrelated", Files.readString(sibling));
        assertEquals(TestSupport.rules(migrated), TestSupport.rules(planned));
        assertFalse(java.util.Arrays.equals(before, Files.readAllBytes(copy)), "the migration rewrites the copy");
    }
}
