package io.github.tomcatupgrader.vendor;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.file.Paths;
import java.util.List;

import io.github.tomcatupgrader.TestSupport;
import io.github.tomcatupgrader.bytecode.ArchiveScanner;
import io.github.tomcatupgrader.core.Finding.Severity;
import io.github.tomcatupgrader.core.MigrationContext;
import io.github.tomcatupgrader.core.TomcatVersion;
import org.junit.jupiter.api.Test;

class OpenTextTest {

    private static ArchiveScanner.Result scan(String... classes) {
        ArchiveScanner.Result r = new ArchiveScanner.Result();
        for (String c : classes) {
            r.definedClasses.add(c);
        }
        return r;
    }

    private static ArchiveScanner.JarInfo jar(String path, String group, String artifact, String version) {
        ArchiveScanner.JarInfo j = new ArchiveScanner.JarInfo();
        j.path = path;
        j.groupId = group;
        j.artifactId = artifact;
        j.version = version;
        return j;
    }

    @Test
    void recognizesOtdsFromItsContextsAndInstallationDirectory() {
        ArchiveScanner.Result r = scan("com/opentext/otds/ws/AuthServlet");
        r.jars.add(jar("WEB-INF/lib/otds-core-21.2.0.jar", null, null, null));
        OpenText.Detection d = OpenText.detectApp("otdsws", Paths.get("/opt/opentext/otds/otdsws"), r);
        assertEquals(OpenText.Product.OTDS, d.product);
        assertEquals("21.2.0", d.version);
        assertTrue(d.evidence.contains("docBase in the OTDS installation"), d.evidence);
    }

    @Test
    void recognizesContentWebServicesAndKeepsItsSettings() {
        ArchiveScanner.Result r = scan("com/opentext/livelink/service/core/Foo");
        r.webXml = "<web-app><context-param>\n  <param-name>LivelinkServer</param-name>\n"
                + "  <param-value>cs.example.com</param-value>\n</context-param><context-param><param-name>"
                + "LivelinkServerPort</param-name><param-value>2099</param-value></context-param></web-app>";
        r.jars.add(jar("WEB-INF/lib/cws-core.jar", "com.opentext.cws", "cws-core", "22.1.0"));
        OpenText.Detection d = OpenText.detectApp("cws", Paths.get("webapps/cws"), r);
        assertEquals(OpenText.Product.CONTENT_WEB_SERVICES, d.product);
        assertEquals("22.1.0", d.version);
        assertEquals("cs.example.com", d.settings.get("LivelinkServer"));
        assertEquals("2099", d.settings.get("LivelinkServerPort"));
    }

    @Test
    void recognizesOtherProductsByNameOrPackage() {
        assertEquals(OpenText.Product.BRAVA, OpenText.detectApp("BravaServer", null, scan()).product);
        assertEquals(OpenText.Product.EXTENDED_ECM_WEB_SERVICES, OpenText.detectApp("ot-elib", null, scan()).product);
        assertEquals(OpenText.Product.ARCHIVE_CENTER,
                OpenText.detectApp("archive", null, scan("com/opentext/ecm/asm/util/Util")).product);
        assertEquals(OpenText.Product.IMAGING_WEB_VIEWER,
                OpenText.detectApp("WebViewer", null, scan("com/opentext/imaging/Viewer")).product);
        assertEquals(OpenText.Product.DOCUMENTUM,
                OpenText.detectApp("dctm-rest", null, scan("com/emc/documentum/rest/Main")).product);
        OpenText.Detection client = OpenText.detectApp("portal", null, scan("com/opentext/otds/client/Rest"));
        assertEquals(OpenText.Product.OTHER, client.product);
        assertEquals("uses the OTDS client classes", client.evidence);
        assertNull(OpenText.detectApp("shop", null, scan("com/example/Shop")));
        // a viewer of another vendor is not OpenText's
        assertNull(OpenText.detectApp("web-viewer", null, scan("com/ca/viewer/Main")));
    }

    @Test
    void convertedJavaxApplicationsAreForTestsOnly() {
        OpenText.Detection otds = OpenText.detectApp("otdsws", null, scan("com/opentext/otds/X"));
        OpenText.Advice a = OpenText.advise(otds, true, TomcatVersion.parse("9.0.118"), TomcatVersion.parse("10.1.62"),
                false);
        assertEquals(Severity.WARNING, a.severity);
        assertFalse(a.supported, "OpenText does not support it");
        assertTrue(a.message.contains("23.1 or later"), a.message);
        assertTrue(a.message.contains("for tests only"), a.message);

        OpenText.Detection ac = OpenText.detectApp("archive", null, scan("com/opentext/ecm/asm/A"));
        OpenText.Advice b = OpenText.advise(ac, true, TomcatVersion.parse("9.0.118"), TomcatVersion.parse("11.0.29"),
                false);
        assertTrue(b.message.contains("--target patch"), b.message);
    }

    @Test
    void jakartaApplicationsAreKeptWithWhatOpenTextPublished() {
        ArchiveScanner.Result r = scan("com/emc/documentum/rest/Main");
        r.jars.add(jar("WEB-INF/lib/dfc.jar", "com.emc.documentum", "dfc", "23.4.0"));
        OpenText.Detection dctm = OpenText.detectApp("dctm-rest", null, r);
        OpenText.Advice a = OpenText.advise(dctm, false, TomcatVersion.parse("10.1.40"),
                TomcatVersion.parse("11.0.29"), false);
        assertEquals(Severity.WARNING, a.severity);
        assertTrue(a.supported);
        assertTrue(a.message.contains("from release 25.4"), a.message);

        OpenText.Detection otds = OpenText.detectApp("otdsws", null, scan("com/opentext/otds/X"));
        OpenText.Advice b = OpenText.advise(otds, false, TomcatVersion.parse("10.1.40"), TomcatVersion.parse("11.0.29"),
                false);
        assertEquals(Severity.WARNING, b.severity);
        assertTrue(b.message.contains("Confirm that your release supports Tomcat 11.0"), b.message);

        OpenText.Advice c = OpenText.advise(otds, false, TomcatVersion.parse("10.1.40"), TomcatVersion.parse("10.1.62"),
                true);
        assertEquals(Severity.INFO, c.severity);
    }

    @Test
    void comparesProductVersions() {
        assertTrue(OpenText.compare("16.6.3", "23.1") < 0);
        assertTrue(OpenText.compare("24.4.1", "24.4") > 0);
        assertEquals(0, OpenText.compare("23.1", "23.1.0"));
    }

    @Test
    void archiveCenterLibraryPathsMustSurvive() {
        MigrationContext ctx = TestSupport.ctx("9.0.118", "9.0.124");
        ctx.vendorApps.add(OpenText.detectApp("archive", null, scan("com/opentext/ecm/asm/A")));
        String before = "export LD_LIBRARY_PATH=/opt/opentext/otac/software/lib:$LD_LIBRARY_PATH\n";
        new OpenTextChecks(ctx).run(List.of(new OpenTextChecks.Text("bin/setenv.sh", before, before)), null, null,
                null);
        assertTrue(TestSupport.hasFinding(ctx, "O903", "/opt/opentext/otac/software/lib kept"), TestSupport.rules(ctx));
        assertTrue(OpenTextChecks.libraryDirs(List.of(new OpenTextChecks.Text("setenv", "-Djava.library.path="
                + "/opt/opentext/brava/license", null)), "(?!.*brava).*(otac|archive|opentext|ixos).*").isEmpty());

        MigrationContext ctx2 = TestSupport.ctx("9.0.118", "9.0.124");
        ctx2.vendorApps.add(OpenText.detectApp("archive", null, scan("com/opentext/ecm/asm/A")));
        new OpenTextChecks(ctx2).run(List.of(new OpenTextChecks.Text("bin/setenv.sh", "export JAVA_OPTS=-Xmx2g\n",
                "export JAVA_OPTS=-Xmx2g\n")), null, null, null);
        assertTrue(TestSupport.hasFinding(ctx2, "O903", "UnsatisfiedLinkError"), TestSupport.rules(ctx2));
    }

    @Test
    void splitsWindowsAndUnixPathLists() {
        assertEquals(List.of("C:\\Program Files\\Brava! Enterprise\\Brava! License", "D:\\x"),
                OpenTextChecks.splitPathList("C:\\Program Files\\Brava! Enterprise\\Brava! License;D:\\x"));
        assertEquals(List.of("/opt/otac/lib", "/usr/lib"), OpenTextChecks.splitPathList("/opt/otac/lib:/usr/lib"));
        java.util.Map<String, String> dirs = OpenTextChecks.libraryDirs(List.of(new OpenTextChecks.Text("service",
                "-Xmx1g\n-Djava.library.path=C:\\Program Files\\Brava! Enterprise\\Brava! License\n-Dx=1", null)),
                ".*brava.*");
        assertEquals(List.of("C:\\Program Files\\Brava! Enterprise\\Brava! License"), List.copyOf(dirs.keySet()));
    }

    @Test
    void tomcatSettingsOpenTextDocuments() {
        MigrationContext ctx = TestSupport.ctx("9.0.118", "10.1.62");
        ctx.vendorApps.add(OpenText.detectApp("WebViewer", null, scan("com/opentext/imaging/V")));
        ctx.vendorApps.add(OpenText.detectApp("otdsws", null, scan("com/opentext/otds/X")));
        ctx.vendorApps.add(OpenText.detectApp("ssc", null, scan("com/fortify/manager/X")));
        new OpenTextChecks(ctx).run(List.of(), "<Connector port=\"8443\"><UpgradeProtocol className=\""
                + "org.apache.coyote.http2.Http2Protocol\"/></Connector>", "Tomcat9", "Tomcat10");
        assertTrue(TestSupport.hasFinding(ctx, "O904", "unresponsive in Firefox"), TestSupport.rules(ctx));
        assertTrue(TestSupport.hasFinding(ctx, "O904", "maxPartCount=\"-1\""), TestSupport.rules(ctx));
        assertTrue(TestSupport.hasFinding(ctx, "O904", "The new service is Tomcat10"), TestSupport.rules(ctx));
    }
}
