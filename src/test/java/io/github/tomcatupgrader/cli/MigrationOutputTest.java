package io.github.tomcatupgrader.cli;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.stream.Collectors;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

import io.github.tomcatupgrader.apps.ExternalCopies;
import io.github.tomcatupgrader.core.Options;
import io.github.tomcatupgrader.core.Report;
import io.github.tomcatupgrader.install.InstallUpgrader;
import io.github.tomcatupgrader.util.FileUtil;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledOnOs;
import org.junit.jupiter.api.condition.OS;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

class MigrationOutputTest {

    @TempDir Path temp;

    private int run(String... args) {
        List<String> options = new ArrayList<>(List.of(args));
        options.addAll(List.of("--offline", "--no-jvm-probe", "--quiet",
                "--report-dir", temp.resolve("report").toString()));
        return Main.run(options.toArray(new String[0]));
    }

    private Path write(String relative, String text) throws IOException {
        Path file = temp.resolve(relative);
        Files.createDirectories(file.getParent());
        return Files.writeString(file, text);
    }

    private static String[] with(String command, String... options) {
        List<String> args = new ArrayList<>(List.of(command));
        args.addAll(List.of(options));
        return args.toArray(new String[0]);
    }

    private static final Pattern FINDING = Pattern.compile("\\{\"rule\": \"(\\w+)\", \"severity\": \"(\\w+)\", "
            + "\"category\": \"\\w+\", \"fixed\": (\\w+), \"file\": (\"[^\"]*\"|null)");

    /** Rule, severity, fixed flag and file of each finding in the last JSON report, sorted. */
    private List<String> findings() throws IOException {
        List<String> found = new ArrayList<>();
        Matcher m = FINDING.matcher(Files.readString(temp.resolve("report/migration-report.json")));
        while (m.find()) {
            found.add(m.group(1) + " " + m.group(2) + " " + m.group(3) + " " + m.group(4));
        }
        Collections.sort(found);
        return found;
    }

    /** A minimal Tomcat installation that version detection accepts, with two bundled applications. */
    private Path fakeTomcat(String dir, String version) throws IOException {
        write(dir + "/bin/catalina.sh", "");
        write(dir + "/webapps/ROOT/index.html", "stock");
        Path home = write(dir + "/webapps/docs/index.html", "stock").getParent().getParent().getParent();
        Files.createDirectories(home.resolve("lib"));
        try (OutputStream os = Files.newOutputStream(home.resolve("lib/catalina.jar"));
                ZipOutputStream z = new ZipOutputStream(os)) {
            z.putNextEntry(new ZipEntry("org/apache/catalina/util/ServerInfo.properties"));
            z.write(("server.number=" + version + ".0\n").getBytes(StandardCharsets.ISO_8859_1));
            z.closeEntry();
        }
        return home;
    }

    private static final String FAILED_REQUEST_FILTER = "<web-app><filter><filter-name>f</filter-name><filter-class>"
            + "org.apache.catalina.filters.FailedRequestFilter</filter-class></filter></web-app>";

    private static final String SERVER_XML = "<Server><Service name=\"Catalina\"><Engine name=\"Catalina\" "
            + "defaultHost=\"localhost\"><Host name=\"localhost\" appBase=\"webapps\"/></Engine></Service></Server>";

    /** A javax application: a JSP that uses the Servlet API and a context.xml with a processor Tomcat 11 removed. */
    private void javaxApp(String dir) throws IOException {
        write(dir + "/index.jsp", "<% javax.servlet.http.HttpServletRequest r = request; %>ok");
        write(dir + "/META-INF/context.xml", "<Context><CookieProcessor "
                + "className=\"org.apache.tomcat.util.http.LegacyCookieProcessor\"/></Context>");
    }

    /** Relative path and content of every file below {@code dir}, to show that nothing changed. */
    private static List<String> snapshot(Path dir) throws IOException {
        List<String> files = new ArrayList<>();
        try (java.util.stream.Stream<Path> s = Files.walk(dir)) {
            for (Path p : (Iterable<Path>) s.sorted()::iterator) {
                files.add(dir.relativize(p) + (Files.isRegularFile(p)
                        ? " " + java.util.Arrays.hashCode(Files.readAllBytes(p)) : ""));
            }
        }
        return files;
    }

    private static String active(String xml) {
        return xml.replaceAll("(?s)<!--.*?-->", "");
    }

    @Test
    void sourcePreviewLeavesBuildFilesSourcesAndServiceNamesIntact() throws IOException {
        String oldPom = "<project><properties><maven.compiler.release>8</maven.compiler.release></properties></project>";
        Path pom = write("project/pom.xml", oldPom);
        String oldSource = "import javax.servlet.Filter;\n";
        Path source = write("project/src/Filter.java", oldSource);
        Path service = write("project/META-INF/services/javax.servlet.Filter", "example.Filter\n");

        assertEquals(0, run("source", "--project", pom.getParent().toString(), "--target", "11.0.29",
                "--in-place", "--dry-run"));
        assertEquals(oldPom, Files.readString(pom));
        assertEquals(oldSource, Files.readString(source));
        assertTrue(Files.exists(service));
        assertFalse(Files.exists(service.resolveSibling("jakarta.servlet.Filter")));
        assertTrue(Files.readString(temp.resolve("report/migration-report.md")).contains("Planned automatic changes"));
        assertTrue(Files.readString(temp.resolve("report/migration-report.json")).contains("\"dryRun\": true"));
    }

    @Test
    void previewRejectsExternalSourceToolsBeforeCreatingAWorkingCopy() throws IOException {
        Path project = Files.createDirectory(temp.resolve("project"));
        Path copy = temp.resolve("copy");
        assertEquals(64, run("source", "--project", project.toString(), "--dry-run", "--run-build",
                "--output", copy.toString()));
        assertEquals(64, run("source", "--project", project.toString(), "--dry-run", "--engine", "openrewrite",
                "--output", copy.toString()));
        assertFalse(Files.exists(copy));
    }

    @ParameterizedTest
    @ValueSource(strings = {"migrate", "analyze"})
    void installationPreviewLeavesTheProposedOutputAbsent(String command) throws IOException {
        Path home = temp.resolve("tomcat");
        write("tomcat/bin/catalina.sh", "");
        write("tomcat/conf/server.xml", "<Server><Service name=\"Catalina\"/></Server>");
        Path output = temp.resolve("planned");
        assertEquals(0, run(command, "--source", home.toString(), "--source-version", "9.0.85", "--dry-run",
                "--output", output.toString(), "--target", "10.1.34"));
        assertFalse(Files.exists(output));
        assertTrue(Files.isRegularFile(temp.resolve("report/migration-report.md")));
    }

    @Test
    void installationDryRunPlansWhatTheMigrationDoes() throws IOException {
        Path home = write("tomcat9/bin/catalina.sh", "").getParent().getParent();
        write("tomcat9/conf/server.xml", "<Server><Service name=\"Catalina\"><Engine name=\"Catalina\" "
                + "defaultHost=\"localhost\"><Host name=\"localhost\" appBase=\"webapps\"/></Engine></Service></Server>");
        write("tomcat9/webapps/shop/index.html", "shop");
        write("tomcat9/webapps/shop/WEB-INF/web.xml", FAILED_REQUEST_FILTER);
        Path target = fakeTomcat("tomcat11", "11.0.29");
        Path output = temp.resolve("migrated");
        String[] options = {"--source", home.toString(), "--source-version", "9.0.85", "--target-home",
            target.toString(), "--output", output.toString()};
        int planned = run(with("analyze", options));
        List<String> plan = findings();
        assertFalse(Files.exists(output));
        assertTrue(plan.contains("C134 WARNING true \"webapps/shop!/WEB-INF/web.xml\""), plan.toString());
        assertTrue(plan.contains("C141 INFO true \"webapps/docs\""), plan.toString());

        assertEquals(planned, run(with("migrate", options)));
        assertEquals(plan, findings());
        assertFalse(Files.exists(output.resolve("webapps/docs")));
        assertFalse(Files.readString(output.resolve("webapps/shop/WEB-INF/web.xml")).replaceAll("<!--.*?-->", "")
                .contains("FailedRequestFilter"));
    }

    @Test
    void convertDryRunPlansWhatTheConversionDoes() throws IOException {
        Path app = write("app/WEB-INF/web.xml", FAILED_REQUEST_FILTER).getParent().getParent();
        Path output = temp.resolve("converted");
        String[] options = {"--in", app.toString(), "--out", output.toString(), "--target", "11.0.29"};
        assertEquals(0, run(with("convert", with("--dry-run", options))));
        List<String> plan = findings();
        assertFalse(Files.exists(output));
        assertTrue(plan.contains("C134 WARNING true \"converted!/WEB-INF/web.xml\""), plan.toString());
        assertEquals(0, run(with("convert", options)));
        assertEquals(plan, findings());
        assertEquals(FAILED_REQUEST_FILTER, Files.readString(app.resolve("WEB-INF/web.xml")));
    }

    @Test
    void legacyApplicationsOnASharedHomeLeaveItUntouched() throws IOException {
        Path home = write("tomcat9/bin/catalina.sh", "").getParent().getParent();
        Path base = write("base/conf/server.xml", SERVER_XML).getParent().getParent();
        javaxApp("base/webapps/shop");
        Path target = fakeTomcat("tomcat11", "11.0.29");
        List<String> before = snapshot(target);
        Path output = temp.resolve("migrated");
        String[] options = {"--source", home.toString(), "--source-base", base.toString(), "--source-version",
            "9.0.85", "--target-home", target.toString(), "--apps", "legacy", "--output", output.toString()};
        int planned = run(with("analyze", options));
        List<String> plan = findings();
        assertTrue(plan.contains("A401 INFO true \"lib/jakartaee-migration-shaded.jar\""), plan.toString());
        assertTrue(plan.contains("C114 WARNING true \"webapps/shop!/META-INF/context.xml\""), plan.toString());

        assertEquals(planned, run(with("migrate", options)));
        assertEquals(plan, findings());
        assertEquals(before, snapshot(target), "the shared CATALINA_HOME is not written to");
        assertTrue(Files.isRegularFile(output.resolve("lib/jakartaee-migration-shaded.jar")));
        assertFalse(active(Files.readString(output.resolve("webapps-javaee/shop/META-INF/context.xml")))
                .contains("LegacyCookieProcessor"), "Tomcat converts only the namespace at deployment");
    }

    @Test
    void anAbsoluteLegacyAppBaseMovesIntoTheNewBase() throws IOException {
        Path staging = Files.createDirectories(temp.resolve("staging"));
        Path home = write("tomcat9/conf/server.xml", SERVER_XML.replace("appBase=\"webapps\"",
                "appBase=\"webapps\" legacyAppBase=\"" + staging + "\"")).getParent().getParent();
        write("tomcat9/bin/catalina.sh", "");
        javaxApp("tomcat9/webapps/shop");
        Path output = temp.resolve("migrated");
        String[] options = {"--source", home.toString(), "--source-version", "9.0.85", "--target-home",
            fakeTomcat("tomcat11", "11.0.29").toString(), "--apps", "legacy", "--output", output.toString()};
        int planned = run(with("analyze", options));
        List<String> plan = findings();
        assertTrue(plan.contains("A415 WARNING false \"conf/server.xml\""), plan.toString());
        assertEquals(planned, run(with("migrate", options)));
        assertEquals(plan, findings());
        assertEquals(List.of(""), snapshot(staging), "nothing is written outside the output");
        assertTrue(Files.readString(output.resolve("conf/server.xml"))
                .contains("legacyAppBase=\"webapps-javaee-Catalina-localhost\""));
        assertTrue(Files.isRegularFile(output.resolve("webapps-javaee-Catalina-localhost/shop/index.jsp")));
    }

    @Test
    void anAppBaseOutsideTheBaseMovesIntoTheNewBase() throws IOException {
        Path base = write("tomcat9/conf/server.xml", SERVER_XML.replace("appBase=\"webapps\"",
                "appBase=\"../apps\"")).getParent().getParent();
        write("tomcat9/bin/catalina.sh", "");
        write("apps/static/index.html", "static");
        List<String> apps = snapshot(temp.resolve("apps"));
        Path output = temp.resolve("migrated");
        String[] options = {"--source", base.toString(), "--source-version", "9.0.85", "--target-home",
            fakeTomcat("tomcat11", "11.0.29").toString(), "--output", output.toString()};
        int planned = run(with("analyze", options));
        List<String> plan = findings();
        assertEquals(planned, run(with("migrate", options)));
        assertEquals(plan, findings());
        assertEquals(apps, snapshot(temp.resolve("apps")));
        assertTrue(Files.readString(output.resolve("conf/server.xml"))
                .contains("appBase=\"appbase-Catalina-localhost\""));
        assertEquals("static", Files.readString(output.resolve("appbase-Catalina-localhost/static/index.html")));
    }

    @Test
    void applicationsInALegacyAppBaseAreCarriedOver() throws IOException {
        Path home = write("tomcat101/bin/catalina.sh", "").getParent().getParent();
        Path base = write("base/conf/server.xml", SERVER_XML).getParent().getParent();
        javaxApp("base/webapps-javaee/shop");
        Path output = temp.resolve("migrated");
        String[] options = {"--source", home.toString(), "--source-base", base.toString(), "--source-version",
            "10.1.20", "--target-home", fakeTomcat("tomcat11", "11.0.29").toString(), "--output", output.toString()};
        int planned = run(with("analyze", options));
        List<String> plan = findings();
        assertTrue(plan.contains("A401 INFO true \"webapps-javaee/shop\""), plan.toString());
        assertTrue(plan.contains("C114 WARNING true \"webapps-javaee/shop!/META-INF/context.xml\""), plan.toString());
        assertEquals(planned, run(with("migrate", options)));
        assertEquals(plan, findings());
        assertFalse(active(Files.readString(output.resolve("webapps-javaee/shop/META-INF/context.xml")))
                .contains("LegacyCookieProcessor"));
    }

    @Test
    @EnabledOnOs({OS.LINUX, OS.MAC})
    void anUnreadableProjectDirectoryFailsTheSourceMigration() throws IOException {
        Path project = write("shop/pom.xml", "<project/>").getParent();
        Path resources = write("shop/src/main/resources/app.properties", "k=v").getParent();
        Files.setPosixFilePermissions(resources, java.util.Set.of());
        try {
            org.junit.jupiter.api.Assumptions.assumeFalse(Files.isReadable(resources), "needs a user without root rights");
            assertEquals(1, run("source", "--project", project.toString(), "--output", temp.resolve("copy").toString()));
        } finally {
            Files.setPosixFilePermissions(resources, java.nio.file.attribute.PosixFilePermissions.fromString("rwx------"));
        }
    }

    /** Two engines, each with a Host named localhost; {@code extra} goes into both Host elements. */
    private static String twoEngines(String extraA, String extraB) {
        return "<Server>"
                + "<Service name=\"A\"><Engine name=\"A\" defaultHost=\"localhost\"><Host name=\"localhost\" "
                + "appBase=\"webapps-a\" " + extraA + "/></Engine></Service>"
                + "<Service name=\"B\"><Engine name=\"B\" defaultHost=\"localhost\"><Host name=\"localhost\" "
                + "appBase=\"webapps-b\" " + extraB + "/></Engine></Service></Server>";
    }

    @Test
    void enginesWithTheSameHostNameKeepTheirLegacyApplicationsApart() throws IOException {
        Path stagingA = Files.createDirectories(temp.resolve("staging-a"));
        Path stagingB = Files.createDirectories(temp.resolve("staging-b"));
        Path home = write("tomcat101/bin/catalina.sh", "").getParent().getParent();
        Path base = write("base/conf/server.xml", twoEngines("legacyAppBase=\"" + stagingA + "\"",
                "legacyAppBase=\"" + stagingB + "\"")).getParent().getParent();
        write("staging-a/shop/index.jsp", "<% javax.servlet.http.HttpServletRequest r = request; %>A");
        write("staging-b/shop/index.jsp", "<% javax.servlet.http.HttpServletRequest r = request; %>B");
        Path output = temp.resolve("migrated");
        String[] options = {"--source", home.toString(), "--source-base", base.toString(), "--source-version",
            "10.1.20", "--target-home", fakeTomcat("tomcat11", "11.0.29").toString(), "--output", output.toString()};
        int planned = run(with("analyze", options));
        List<String> plan = findings();
        assertEquals(planned, run(with("migrate", options)));
        assertEquals(plan, findings());
        assertTrue(Files.readString(output.resolve("webapps-javaee-A-localhost/shop/index.jsp")).endsWith("A"));
        assertTrue(Files.readString(output.resolve("webapps-javaee-B-localhost/shop/index.jsp")).endsWith("B"));
        String serverXml = Files.readString(output.resolve("conf/server.xml"));
        assertTrue(serverXml.matches("(?s).*<Engine name=\"A\".*legacyAppBase=\"webapps-javaee-A-localhost\".*"
                + "<Engine name=\"B\".*legacyAppBase=\"webapps-javaee-B-localhost\".*"), serverXml);
    }

    @Test
    void hostsSharingTheDefaultLegacyAppBaseGetTheirOwn() throws IOException {
        Path base = write("tomcat9/conf/server.xml", twoEngines("", "")).getParent().getParent();
        write("tomcat9/bin/catalina.sh", "");
        write("tomcat9/webapps-a/shop/index.jsp", "<% javax.servlet.http.HttpServletRequest r = request; %>A");
        write("tomcat9/webapps-b/shop/index.jsp", "<% javax.servlet.http.HttpServletRequest r = request; %>B");
        Path output = temp.resolve("migrated");
        String[] options = {"--source", base.toString(), "--source-version", "9.0.85", "--target-home",
            fakeTomcat("tomcat11", "11.0.29").toString(), "--apps", "legacy", "--output", output.toString()};
        int planned = run(with("analyze", options));
        List<String> plan = findings();
        assertEquals(planned, run(with("migrate", options)));
        assertEquals(plan, findings());
        assertTrue(Files.readString(output.resolve("webapps-javaee-A-localhost/shop/index.jsp")).endsWith("A"));
        assertTrue(Files.readString(output.resolve("webapps-javaee-B-localhost/shop/index.jsp")).endsWith("B"));
        assertFalse(Files.exists(output.resolve("webapps-javaee")));
        String serverXml = Files.readString(output.resolve("conf/server.xml"));
        assertTrue(serverXml.contains("legacyAppBase=\"webapps-javaee-A-localhost\"")
                && serverXml.contains("legacyAppBase=\"webapps-javaee-B-localhost\""), serverXml);
        assertEquals(2, plan.stream().filter("A418 INFO true \"conf/server.xml\""::equals).count(), plan.toString());
    }

    @Test
    void twoApplicationsForOneDestinationAreAnError() throws IOException {
        Path base = write("tomcat9/conf/server.xml", twoEngines("legacyAppBase=\"shared\"",
                "legacyAppBase=\"shared\"")).getParent().getParent();
        write("tomcat9/bin/catalina.sh", "");
        write("tomcat9/webapps-a/shop/index.jsp", "<% javax.servlet.http.HttpServletRequest r = request; %>A");
        write("tomcat9/webapps-b/shop/index.jsp", "<% javax.servlet.http.HttpServletRequest r = request; %>B");
        Path output = temp.resolve("migrated");
        String[] options = {"--source", base.toString(), "--source-version", "9.0.85", "--target-home",
            fakeTomcat("tomcat11", "11.0.29").toString(), "--apps", "legacy", "--output", output.toString()};
        assertEquals(2, run(with("analyze", options)));
        List<String> plan = findings();
        assertTrue(plan.contains("A418 ERROR false \"webapps-b/shop\""), plan.toString());
        assertEquals(2, run(with("migrate", options)));
        assertEquals(plan, findings());
        assertTrue(Files.readString(output.resolve("shared/shop/index.jsp")).endsWith("A"), "the first one stays");
    }

    @Test
    void vendorPolicyAppliesToTheLegacyAppBase() throws IOException {
        Path home = write("tomcat101/bin/catalina.sh", "").getParent().getParent();
        Path base = write("base/conf/server.xml", SERVER_XML).getParent().getParent();
        javaxApp("base/webapps/otdsws");
        javaxApp("base/webapps-javaee/otdsws");
        Path output = temp.resolve("migrated");
        String[] options = {"--source", home.toString(), "--source-base", base.toString(), "--source-version",
            "10.1.20", "--target-home", fakeTomcat("tomcat11", "11.0.29").toString(), "--vendor-apps", "skip",
            "--output", output.toString()};
        int planned = run(with("analyze", options));
        List<String> plan = findings();
        assertEquals(planned, run(with("migrate", options)));
        assertEquals(plan, findings());
        assertFalse(Files.exists(output.resolve("webapps-javaee/otdsws")), "skipped like the one in webapps");
        assertFalse(Files.exists(output.resolve("webapps/otdsws")));
        assertTrue(Files.readString(temp.resolve("report/migration-report.json"))
                .contains("\"action\": \"skipped (--vendor-apps skip)\""));
    }

    @Test
    void aSkippedStagedApplicationsDescriptorIsDisabled() throws IOException {
        Path home = write("tomcat101/bin/catalina.sh", "").getParent().getParent();
        Path base = write("base/conf/server.xml", SERVER_XML).getParent().getParent();
        javaxApp("base/webapps-javaee/otdsws");
        write("base/conf/Catalina/localhost/otdsws.xml", "<Context reloadable=\"true\"/>");
        Path output = temp.resolve("migrated");
        String[] options = {"--source", home.toString(), "--source-base", base.toString(), "--source-version",
            "10.1.20", "--target-home", fakeTomcat("tomcat11", "11.0.29").toString(), "--vendor-apps", "skip",
            "--output", output.toString()};
        int planned = run(with("analyze", options));
        List<String> plan = findings();
        assertEquals(planned, run(with("migrate", options)));
        assertEquals(plan, findings());
        assertFalse(Files.exists(output.resolve("webapps-javaee/otdsws")));
        assertFalse(Files.exists(output.resolve("conf/Catalina/localhost/otdsws.xml")), "would deploy nothing");
        assertTrue(Files.isRegularFile(output.resolve("conf/Catalina/localhost/otdsws.xml.disabled")));
    }

    private static final String JAVAX_JSP = "<% javax.servlet.http.HttpServletRequest r = request; %>";

    /** Two engines and hosts given by name, each Host with {@code extra} attributes. */
    private static String engines(String engineA, String hostA, String extraA, String engineB, String hostB,
            String extraB) {
        return "<Server><Service name=\"" + engineA + "\"><Engine name=\"" + engineA + "\" defaultHost=\"" + hostA
                + "\"><Host name=\"" + hostA + "\" appBase=\"webapps-a\" " + extraA + "/></Engine></Service>"
                + "<Service name=\"" + engineB + "\"><Engine name=\"" + engineB + "\" defaultHost=\"" + hostB
                + "\"><Host name=\"" + hostB + "\" appBase=\"webapps-b\" " + extraB + "/></Engine></Service></Server>";
    }

    /** The attributes of the Host element of engine {@code engine} in {@code serverXml}. */
    private static String host(String serverXml, String engine) {
        Matcher m = Pattern.compile("<Engine name=\"" + Pattern.quote(engine) + "\"[^>]*>\\s*(<Host[^>]*>)")
                .matcher(serverXml);
        assertTrue(m.find(), serverXml);
        return m.group(1);
    }

    @Test
    void engineAndHostNamesThatJoinAlikeKeepSeparateDirectories() throws IOException {
        Path stagingA = Files.createDirectories(temp.resolve("staging-a"));
        Path stagingB = Files.createDirectories(temp.resolve("staging-b"));
        Path home = write("tomcat101/bin/catalina.sh", "").getParent().getParent();
        Path base = write("base/conf/server.xml", engines("public", "eu-shop.example.com", "legacyAppBase=\""
                + stagingA + "\"", "public-eu", "shop.example.com", "legacyAppBase=\"" + stagingB + "\""))
                .getParent().getParent();
        write("staging-a/shop/index.jsp", JAVAX_JSP + "A");
        write("staging-b/shop/index.jsp", JAVAX_JSP + "B");
        Path output = temp.resolve("migrated");
        String[] options = {"--source", home.toString(), "--source-base", base.toString(), "--source-version",
            "10.1.20", "--target-home", fakeTomcat("tomcat11", "11.0.29").toString(), "--output", output.toString()};
        int planned = run(with("analyze", options));
        List<String> plan = findings();
        assertEquals(planned, run(with("migrate", options)));
        assertEquals(plan, findings());
        String serverXml = Files.readString(output.resolve("conf/server.xml"));
        String a = host(serverXml, "public").replaceAll(".*legacyAppBase=\"([^\"]*)\".*", "$1");
        String b = host(serverXml, "public-eu").replaceAll(".*legacyAppBase=\"([^\"]*)\".*", "$1");
        assertFalse(a.equals(b), serverXml);
        assertTrue(Files.readString(output.resolve(a).resolve("shop/index.jsp")).endsWith("A"));
        assertTrue(Files.readString(output.resolve(b).resolve("shop/index.jsp")).endsWith("B"));
    }

    @Test
    void aGeneratedDirectoryAvoidsOneThatAHostConfigured() throws IOException {
        Path elsewhere = temp.resolve("elsewhere");
        write("elsewhere/shop/index.jsp", JAVAX_JSP + "A");
        Path base = write("tomcat9/conf/server.xml", "<Server><Service name=\"A\"><Engine name=\"A\" "
                + "defaultHost=\"localhost\"><Host name=\"localhost\" appBase=\"" + elsewhere + "\"/></Engine>"
                + "</Service><Service name=\"B\"><Engine name=\"B\" defaultHost=\"localhost\"><Host name=\"localhost\" "
                + "appBase=\"appbase-A-localhost\"/></Engine></Service></Server>").getParent().getParent();
        write("tomcat9/bin/catalina.sh", "");
        write("tomcat9/appbase-A-localhost/cart/index.jsp", JAVAX_JSP + "B");
        Path output = temp.resolve("migrated");
        String[] options = {"--source", base.toString(), "--source-version", "9.0.85", "--target-home",
            fakeTomcat("tomcat11", "11.0.29").toString(), "--output", output.toString()};
        int planned = run(with("analyze", options));
        List<String> plan = findings();
        assertEquals(planned, run(with("migrate", options)));
        assertEquals(plan, findings());
        String serverXml = Files.readString(output.resolve("conf/server.xml"));
        assertTrue(host(serverXml, "A").contains("appBase=\"appbase-A-localhost-2\""), serverXml);
        assertTrue(host(serverXml, "B").contains("appBase=\"appbase-A-localhost\""), serverXml);
        assertTrue(Files.isDirectory(output.resolve("appbase-A-localhost-2/shop")));
        assertFalse(Files.exists(output.resolve("appbase-A-localhost/shop")), "not deployed by the other Host");
        assertTrue(Files.isDirectory(output.resolve("appbase-A-localhost/cart")));
    }

    @Test
    void anEmptyHostDoesNotShareAConfiguredLegacyAppBase() throws IOException {
        Path base = write("tomcat9/conf/server.xml", twoEngines("legacyAppBase=\"webapps-javaee\"", ""))
                .getParent().getParent();
        write("tomcat9/bin/catalina.sh", "");
        write("tomcat9/webapps-a/shop/index.jsp", JAVAX_JSP + "A");
        Path output = temp.resolve("migrated");
        String[] options = {"--source", base.toString(), "--source-version", "9.0.85", "--target-home",
            fakeTomcat("tomcat11", "11.0.29").toString(), "--apps", "legacy", "--output", output.toString()};
        int planned = run(with("analyze", options));
        List<String> plan = findings();
        assertEquals(planned, run(with("migrate", options)));
        assertEquals(plan, findings());
        String serverXml = Files.readString(output.resolve("conf/server.xml"));
        assertTrue(host(serverXml, "A").contains("legacyAppBase=\"webapps-javaee\""), serverXml);
        assertTrue(host(serverXml, "B").contains("legacyAppBase=\"webapps-javaee-B-localhost\""), serverXml);
        assertTrue(Files.isRegularFile(output.resolve("webapps-javaee/shop/index.jsp")));
        assertTrue(plan.contains("A418 INFO true \"conf/server.xml\""), "reported: " + plan);
    }

    @Test
    void aWarAndADirectoryOfTheSameNameCollideButVersionsDoNot() throws IOException {
        Path base = write("tomcat9/conf/server.xml", twoEngines("legacyAppBase=\"shared\"",
                "legacyAppBase=\"shared\"")).getParent().getParent();
        write("tomcat9/bin/catalina.sh", "");
        Path war = Files.createDirectories(temp.resolve("tomcat9/webapps-a")).resolve("shop.war");
        try (OutputStream os = Files.newOutputStream(war); ZipOutputStream z = new ZipOutputStream(os)) {
            z.putNextEntry(new ZipEntry("index.jsp"));
            z.write((JAVAX_JSP + "A").getBytes(StandardCharsets.UTF_8));
            z.closeEntry();
        }
        write("tomcat9/webapps-b/shop/index.jsp", JAVAX_JSP + "B");
        write("tomcat9/webapps-a/shop##1/index.jsp", JAVAX_JSP + "A1");
        write("tomcat9/webapps-b/shop##2/index.jsp", JAVAX_JSP + "B2");
        Path output = temp.resolve("migrated");
        String[] options = {"--source", base.toString(), "--source-version", "9.0.85", "--target-home",
            fakeTomcat("tomcat11", "11.0.29").toString(), "--apps", "legacy", "--output", output.toString()};
        assertEquals(2, run(with("analyze", options)));
        List<String> plan = findings();
        assertTrue(plan.contains("A418 ERROR false \"webapps-b/shop\""), plan.toString());
        assertEquals(1, plan.stream().filter(f -> f.startsWith("A418")).count(), plan.toString());
        assertEquals(2, run(with("migrate", options)));
        assertEquals(plan, findings());
        assertTrue(Files.isRegularFile(output.resolve("shared/shop.war")));
        assertFalse(Files.exists(output.resolve("shared/shop")));
        assertTrue(Files.isDirectory(output.resolve("shared/shop##1")));
        assertTrue(Files.isDirectory(output.resolve("shared/shop##2")));
    }

    @Test
    void externalApplicationsOfTheSameNameGetTheirOwnCopies() throws IOException {
        Path base = write("tomcat9/conf/server.xml", twoEngines("", "")).getParent().getParent();
        write("tomcat9/bin/catalina.sh", "");
        Path appA = write("ext-a/shop/index.jsp", JAVAX_JSP + "A").getParent();
        Path appB = write("ext-b/shop/index.jsp", JAVAX_JSP + "B").getParent();
        write("tomcat9/conf/A/localhost/shop.xml", "<Context docBase=\"" + appA + "\"/>");
        write("tomcat9/conf/B/localhost/shop.xml", "<Context docBase=\"" + appB + "\"/>");
        Path output = temp.resolve("migrated");
        String[] options = {"--source", base.toString(), "--source-version", "9.0.85", "--target-home",
            fakeTomcat("tomcat11", "11.0.29").toString(), "--output", output.toString()};
        int planned = run(with("analyze", options));
        List<String> plan = findings();
        assertEquals(planned, run(with("migrate", options)));
        assertEquals(plan, findings());
        assertTrue(plan.stream().noneMatch(f -> f.startsWith("A418")), plan.toString());
        for (String engine : new String[] {"A", "B"}) {
            String docBase = Files.readString(output.resolve("conf/" + engine + "/localhost/shop.xml"))
                    .replaceAll("(?s).*docBase=\"([^\"]*)\".*", "$1");
            assertTrue(docBase.startsWith(output.resolve("external-apps").toString()), docBase);
            assertTrue(Files.readString(Paths.get(docBase, "index.jsp")).endsWith(engine), docBase);
        }
    }

    @Test
    void aRejectedApplicationsDescriptorIsDisabled() throws IOException {
        Path base = write("tomcat9/conf/server.xml", twoEngines("legacyAppBase=\"shared\"",
                "legacyAppBase=\"shared\"")).getParent().getParent();
        write("tomcat9/bin/catalina.sh", "");
        write("tomcat9/webapps-a/shop/index.jsp", JAVAX_JSP + "A");
        write("tomcat9/webapps-b/shop/index.jsp", JAVAX_JSP + "B");
        write("tomcat9/conf/A/localhost/shop.xml", "<Context reloadable=\"true\"/>");
        write("tomcat9/conf/B/localhost/shop.xml", "<Context reloadable=\"true\"/>");
        Path output = temp.resolve("migrated");
        String[] options = {"--source", base.toString(), "--source-version", "9.0.85", "--target-home",
            fakeTomcat("tomcat11", "11.0.29").toString(), "--apps", "legacy", "--output", output.toString()};
        assertEquals(2, run(with("analyze", options)));
        List<String> plan = findings();
        assertEquals(2, run(with("migrate", options)));
        assertEquals(plan, findings());
        assertTrue(plan.contains("A418 ERROR false \"webapps-b/shop\""), plan.toString());
        assertTrue(plan.contains("A418 INFO true \"B/localhost/shop.xml\""), plan.toString());
        assertTrue(Files.isRegularFile(output.resolve("conf/A/localhost/shop.xml")));
        assertFalse(Files.exists(output.resolve("conf/B/localhost/shop.xml")), "not left to deploy without its app");
        assertTrue(Files.isRegularFile(output.resolve("conf/B/localhost/shop.xml.disabled")));
    }

    @Test
    void stagedApplicationsAreConvertedAheadOfTimeWhenAsked() throws IOException {
        Path home = write("tomcat101/bin/catalina.sh", "").getParent().getParent();
        Path base = write("base/conf/server.xml", SERVER_XML).getParent().getParent();
        javaxApp("base/webapps-javaee/otdsws");
        javaxApp("base/webapps-javaee/shop");
        Path output = temp.resolve("migrated");
        String[] options = {"--source", home.toString(), "--source-base", base.toString(), "--source-version",
            "10.1.20", "--target-home", fakeTomcat("tomcat11", "11.0.29").toString(), "--vendor-apps", "convert",
            "--output", output.toString()};
        int planned = run(with("analyze", options));
        List<String> plan = findings();
        assertEquals(planned, run(with("migrate", options)));
        assertEquals(plan, findings());
        assertTrue(Files.readString(output.resolve("webapps/otdsws/index.jsp")).contains("jakarta.servlet"));
        assertFalse(Files.exists(output.resolve("webapps-javaee/otdsws")), "converted, not staged");
        assertTrue(Files.isDirectory(output.resolve("webapps-javaee/shop")), "without --apps convert it stays staged");

        Path explicit = temp.resolve("explicit");
        assertEquals(planned, run(with("migrate", "--source", home.toString(), "--source-base", base.toString(),
                "--source-version", "10.1.20", "--target-home", temp.resolve("tomcat11").toString(), "--apps",
                "convert", "--output", explicit.toString())));
        assertTrue(Files.readString(explicit.resolve("webapps/shop/index.jsp")).contains("jakarta.servlet"));
        assertFalse(Files.exists(explicit.resolve("webapps-javaee/shop")));

        Path unchecked = temp.resolve("unchecked");
        run(with("migrate", "--source", home.toString(), "--source-base", base.toString(), "--source-version",
                "10.1.20", "--target-home", temp.resolve("tomcat11").toString(), "--no-vendor-checks", "--output",
                unchecked.toString()));
        assertTrue(findings().stream().noneMatch(f -> f.startsWith("O9")), findings().toString());
        assertTrue(Files.isDirectory(unchecked.resolve("webapps-javaee/otdsws")), "staged like the others");
    }

    @Test
    void aStagedOriginalThatTomcatWouldNotConvertAgainStaysBehind() throws IOException {
        Path home = write("tomcat101/bin/catalina.sh", "").getParent().getParent();
        Path base = write("base/conf/server.xml", SERVER_XML).getParent().getParent();
        // shop: Tomcat converted the original into webapps; a newer jakarta build replaced the result since
        javaxApp("base/webapps-javaee/shop");
        write("base/webapps/shop/index.jsp", "<% jakarta.servlet.http.HttpServletRequest r = request; %>new build");
        // cart: the original was updated after Tomcat's last conversion
        write("base/webapps/cart/index.jsp", "<% jakarta.servlet.http.HttpServletRequest r = request; %>old");
        javaxApp("base/webapps-javaee/cart");
        java.nio.file.attribute.FileTime old = java.nio.file.attribute.FileTime.fromMillis(1_000_000_000_000L);
        java.nio.file.attribute.FileTime newer = java.nio.file.attribute.FileTime.fromMillis(1_100_000_000_000L);
        Files.setLastModifiedTime(base.resolve("webapps-javaee/shop"), old);
        Files.setLastModifiedTime(base.resolve("webapps/shop"), newer);
        Files.setLastModifiedTime(base.resolve("webapps/cart"), old);
        Files.setLastModifiedTime(base.resolve("webapps-javaee/cart"), newer);
        Path output = temp.resolve("migrated");
        String[] options = {"--source", home.toString(), "--source-base", base.toString(), "--source-version",
            "10.1.20", "--target-home", fakeTomcat("tomcat11", "11.0.29").toString(), "--output", output.toString()};
        int planned = run(with("analyze", options));
        List<String> plan = findings();
        assertEquals(planned, run(with("migrate", options)));
        assertEquals(plan, findings());
        assertTrue(Files.readString(output.resolve("webapps/shop/index.jsp")).endsWith("new build"));
        assertFalse(Files.exists(output.resolve("webapps-javaee/shop")), "superseded by the newer build");
        assertTrue(Files.isDirectory(output.resolve("webapps-javaee/cart")), "Tomcat converts it again");
        assertFalse(Files.exists(output.resolve("webapps/cart")), "its old conversion is not kept");
        String report = Files.readString(temp.resolve("report/migration-report.json"));
        assertTrue(report.contains("\"action\": \"not migrated: Tomcat deploys webapps/shop instead\""), report);
        assertTrue(report.contains("\"action\": \"not migrated: Tomcat replaces it with the conversion of "
                + "webapps-javaee/cart\""), report);
    }

    @Test
    void openTextApplicationsAreMigratedWithAWarning() throws IOException {
        Path home = write("tomcat9/conf/server.xml", SERVER_XML).getParent().getParent();
        write("tomcat9/bin/catalina.sh", "");
        javaxApp("tomcat9/webapps/cws");
        write("tomcat9/bin/setenv.sh", "export LD_LIBRARY_PATH=/opt/opentext/otac/software/lib:$LD_LIBRARY_PATH\n");
        Path lib = Files.createDirectories(temp.resolve("tomcat9/lib")).resolve("otag-tomcat-listener-16.3.0.jar");
        try (OutputStream os = Files.newOutputStream(lib); ZipOutputStream z = new ZipOutputStream(os)) {
            z.putNextEntry(new ZipEntry("com/opentext/otag/tomcat/Listener.class"));
            z.write(classFile("com/opentext/otag/tomcat/Listener"));
            z.closeEntry();
        }
        Path target = fakeTomcat("tomcat11", "11.0.29");
        Path output = temp.resolve("migrated");
        assertEquals(0, run("migrate", "--source", home.toString(), "--source-version", "9.0.85", "--target-home",
                target.toString(), "--output", output.toString()));
        List<String> checked = findings();
        assertTrue(checked.contains("O901 WARNING false \"webapps/cws\""), checked.toString());
        assertTrue(checked.stream().anyMatch(f -> f.startsWith("O901 ") && f.contains("otag-tomcat-listener")),
                checked.toString());
        assertTrue(checked.stream().anyMatch(f -> f.startsWith("O903 ")), checked.toString());
        assertTrue(Files.readString(output.resolve("webapps/cws/index.jsp")).contains("jakarta.servlet"));

        Path off = temp.resolve("off");
        assertEquals(0, run("migrate", "--source", home.toString(), "--source-version", "9.0.85", "--target-home",
                target.toString(), "--no-vendor-checks", "--output", off.toString()));
        assertTrue(findings().stream().noneMatch(f -> f.startsWith("O9")), findings().toString());
        assertTrue(Files.readString(off.resolve("webapps/cws/index.jsp")).contains("jakarta.servlet"));

        assertEquals(64, run("analyze", "--source", home.toString(), "--source-version", "9.0.85",
                "--no-vendor-checks", "--vendor-apps", "skip"));
    }

    /** A minimal class file that defines {@code name} (internal form), enough for the scanner to see the class. */
    private static byte[] classFile(String name) throws IOException {
        return classFile(name, "java/lang/Object");
    }

    private static byte[] classFile(String name, String parent) throws IOException {
        java.io.ByteArrayOutputStream bytes = new java.io.ByteArrayOutputStream();
        java.io.DataOutputStream d = new java.io.DataOutputStream(bytes);
        d.writeInt(0xCAFEBABE);
        d.writeShort(0);
        d.writeShort(52);
        d.writeShort(5);
        d.writeByte(1);
        d.writeUTF(name);
        d.writeByte(7);
        d.writeShort(1);
        d.writeByte(1);
        d.writeUTF(parent);
        d.writeByte(7);
        d.writeShort(3);
        d.writeShort(0x21);
        d.writeShort(2);
        d.writeShort(4);
        for (int i = 0; i < 4; i++) {
            d.writeShort(0);
        }
        return bytes.toByteArray();
    }

    @Test
    void vendorAppsSkipLeavesOutOnlyOpenTextApplications() throws IOException {
        Path home = write("tomcat9/conf/server.xml", SERVER_XML).getParent().getParent();
        write("tomcat9/bin/catalina.sh", "");
        javaxApp("tomcat9/webapps/cws");
        javaxApp("tomcat9/webapps/portal");
        Path cls = temp.resolve("tomcat9/webapps/portal/WEB-INF/classes/com/opentext/otds/client/OtdsClient.class");
        Files.createDirectories(cls.getParent());
        Files.write(cls, classFile("com/opentext/otds/client/OtdsClient"));
        Path output = temp.resolve("migrated");
        String[] options = {"--source", home.toString(), "--source-version", "9.0.85", "--target-home",
            fakeTomcat("tomcat11", "11.0.29").toString(), "--vendor-apps", "skip", "--output", output.toString()};
        int planned = run(with("analyze", options));
        List<String> plan = findings();
        assertEquals(planned, run(with("migrate", options)));
        assertEquals(plan, findings());
        String report = Files.readString(temp.resolve("report/migration-report.json"));
        assertTrue(plan.contains("O901 WARNING false \"webapps/cws\""), plan.toString());
        assertTrue(report.contains("is left out (--vendor-apps skip)"), report);
        assertFalse(Files.exists(output.resolve("webapps/cws")));
        assertTrue(report.contains("uses the OTDS client classes"), report);
        assertTrue(Files.readString(output.resolve("webapps/portal/index.jsp")).contains("jakarta.servlet"),
                "your own application is converted like the others");
    }

    @Test
    void forceReplacesAPreviousResultInsteadOfWritingOverIt() throws IOException {
        Path home = write("tomcat9/conf/server.xml", SERVER_XML).getParent().getParent();
        write("tomcat9/bin/catalina.sh", "");
        javaxApp("tomcat9/webapps/cws");
        Path target = fakeTomcat("tomcat11", "11.0.29");
        Path output = temp.resolve("migrated");
        String[] first = {"--source", home.toString(), "--source-version", "9.0.85", "--target-home",
            target.toString(), "--output", output.toString()};
        assertEquals(0, run(with("migrate", first)));
        assertTrue(Files.isDirectory(output.resolve("webapps/cws")));
        assertTrue(Files.isRegularFile(output.resolve(".tomcat-upgrader")));
        write("migrated/.git/HEAD", "ref: refs/heads/main\n");
        write("migrated/lib/stale.jar", "from an earlier run");

        assertEquals(1, run(with("migrate", first)), "not empty without --force");
        String[] skip = {"--source", home.toString(), "--source-version", "9.0.85", "--target-home",
            target.toString(), "--vendor-apps", "skip", "--output", output.toString(), "--force"};
        int planned = run(with("analyze", skip));
        List<String> plan = findings();
        assertEquals(planned, run(with("migrate", skip)));
        assertEquals(plan, findings());
        assertFalse(Files.exists(output.resolve("webapps/cws")), "the skipped application is gone");
        assertFalse(Files.exists(output.resolve("lib/stale.jar")));
        assertTrue(Files.isRegularFile(output.resolve(".git/HEAD")), "entries starting with a dot stay");
        assertTrue(Files.isRegularFile(output.resolve(".tomcat-upgrader")));
        assertTrue(Files.isRegularFile(output.resolve("conf/server.xml")));
        assertFalse(Files.exists(output.resolve(".tomcat-upgrader-previous")), "removed once the new one is complete");

        Path other = temp.resolve("other");
        write("other/notes.txt", "mine");
        assertEquals(1, run("migrate", "--source", home.toString(), "--source-version", "9.0.85", "--target-home",
                target.toString(), "--output", other.toString(), "--force"));
        assertEquals("mine", Files.readString(other.resolve("notes.txt")), "not a previous result: left alone");
        assertEquals(List.of(other.resolve("notes.txt")), Files.list(other).collect(Collectors.toList()));

        Path versioned = Files.createDirectories(temp.resolve("versioned/.git"));
        assertEquals(0, run("migrate", "--source", home.toString(), "--source-version", "9.0.85", "--target-home",
                target.toString(), "--output", versioned.getParent().toString()));
        assertTrue(Files.isDirectory(versioned), "a directory with only dot entries counts as empty");

        // the marker names the directory migrate created: a copy of that output is not one
        Path copy = temp.resolve("copy");
        FileUtil.copyTree(output, copy);
        List<String> copied = snapshot(copy);
        assertEquals(1, run("migrate", "--source", home.toString(), "--source-version", "9.0.85", "--target-home",
                target.toString(), "--output", copy.toString(), "--force"));
        assertEquals(copied, snapshot(copy));
    }

    private static String[] plus(String[] options, String... more) {
        List<String> all = new ArrayList<>(List.of(options));
        all.addAll(List.of(more));
        return all.toArray(new String[0]);
    }

    /** Runs migrate with the report written to {@code reportDir} (where a failure to write it can be arranged). */
    private static int migrateReportingTo(Path reportDir, String... options) {
        return Main.run(plus(plus(new String[] {"migrate"}, options), "--offline", "--no-jvm-probe", "--quiet",
                "--report-dir", reportDir.toString()));
    }

    @Test
    void externalCopiesElsewhereAreReplacedLikeTheOutput() throws IOException {
        Path home = write("tomcat9/conf/server.xml", SERVER_XML).getParent().getParent();
        write("tomcat9/bin/catalina.sh", "");
        Path app = write("ext/shop/index.jsp", JAVAX_JSP + "release 1").getParent();
        write("ext/shop/old.txt", "only in release 1");
        write("tomcat9/conf/Catalina/localhost/shop.xml", "<Context docBase=\"" + app + "\"/>");
        Path external = temp.resolve("external");
        Path output = temp.resolve("migrated");
        String[] options = {"--source", home.toString(), "--source-version", "9.0.85", "--target-home",
            fakeTomcat("tomcat11", "11.0.29").toString(), "--external-apps-dir", external.toString(), "--output",
            output.toString()};
        assertEquals(0, run(with("migrate", options)));
        assertTrue(Files.readString(external.resolve("shop/index.jsp")).endsWith("release 1"));

        // release 2, with a file less
        write("ext/shop/index.jsp", JAVAX_JSP + "release 2");
        Files.delete(app.resolve("old.txt"));
        List<String> outputBefore = snapshot(output);
        List<String> externalBefore = snapshot(external);
        Path blocked = write("blocked", "a file where the report directory would go");
        assertEquals(1, migrateReportingTo(blocked.resolve("report"), plus(options, "--force")));
        assertEquals(outputBefore, snapshot(output), "the failed run put the output back");
        assertEquals(externalBefore, snapshot(external), "and the copy of the application");

        assertEquals(0, run(with("migrate", plus(options, "--force"))));
        assertTrue(Files.readString(external.resolve("shop/index.jsp")).endsWith("release 2"));
        assertFalse(Files.exists(external.resolve("shop/old.txt")), "nothing of the earlier copy stays");
        assertFalse(Files.exists(external.resolve(".tomcat-upgrader-previous")));

        // another migration that shares the directory leaves this copy alone
        Path second = temp.resolve("second");
        String[] other = {"--source", home.toString(), "--source-version", "9.0.85", "--target-home",
            temp.resolve("tomcat11").toString(), "--external-apps-dir", external.toString(), "--output",
            second.toString()};
        int planned = run(with("analyze", other));
        List<String> plan = findings();
        assertEquals(planned, run(with("migrate", other)));
        assertEquals(plan, findings());
        assertTrue(Files.readString(external.resolve("shop/index.jsp")).endsWith("release 2"));
        assertTrue(Files.readString(second.resolve("conf/Catalina/localhost/shop.xml"))
                .contains(external.resolve("Catalina-localhost/shop").toString()));

        // without --force, a copy of an earlier migration is not replaced, also when its output is gone
        FileUtil.deleteTree(output);
        assertEquals(1, run(with("analyze", options)));
        assertEquals(1, run(with("migrate", options)));
        assertTrue(Files.readString(external.resolve("shop/index.jsp")).endsWith("release 2"));

        // an application that the installation no longer has: its copy goes with the rest of the earlier result
        Files.delete(home.resolve("conf/Catalina/localhost/shop.xml"));
        assertEquals(0, run(with("migrate", plus(options, "--force"))));
        assertFalse(Files.exists(external.resolve("shop")));
        assertFalse(Files.readString(external.resolve(".tomcat-upgrader-copies")).contains("copy: shop "));
        assertTrue(Files.isDirectory(external.resolve("Catalina-localhost/shop")), "the other migration's copy stays");
    }

    @Test
    void whatTheNewConfigurationUsesIsNeverRemoved() throws IOException {
        Path home = write("tomcat9/conf/server.xml", SERVER_XML).getParent().getParent();
        write("tomcat9/bin/catalina.sh", "");
        Path app = write("ext/invoice/index.jsp", JAVAX_JSP).getParent();
        Path descriptor = write("tomcat9/conf/Catalina/localhost/invoice.xml", "<Context docBase=\"" + app + "\"/>");
        Path external = temp.resolve("external");
        Path output = temp.resolve("migrated");
        String[] options = {"--source", home.toString(), "--source-version", "9.0.85", "--target-home",
            fakeTomcat("tomcat11", "11.0.29").toString(), "--external-apps-dir", external.toString(), "--output",
            output.toString(), "--force"};
        assertEquals(0, run(with("migrate", options)));
        Path copy = external.resolve("invoice");
        assertTrue(Files.readString(copy.resolve("index.jsp")).contains("jakarta.servlet"));

        // the installation now uses the jakarta copy itself: kept in place, so it stays; another application of the
        // same name, which needs converting, does not go where it is
        Files.writeString(descriptor, "<Context docBase=\"" + copy + "\"/>");
        Path billing = write("ext2/invoice/index.jsp", JAVAX_JSP + "billing").getParent();
        write("tomcat9/conf/Catalina/localhost/billing.xml", "<Context docBase=\"" + billing + "\"/>");
        String used = Files.readString(copy.resolve("index.jsp"));
        int planned = run(with("analyze", options));
        List<String> plan = findings();
        assertEquals(planned, run(with("migrate", options)));
        assertEquals(plan, findings());
        assertTrue(Files.readString(output.resolve("conf/Catalina/localhost/invoice.xml")).contains(copy.toString()));
        assertEquals(used, Files.readString(copy.resolve("index.jsp")), "still there, unchanged");
        assertTrue(Files.readString(external.resolve(".tomcat-upgrader-copies")).contains("copy: invoice "));
        assertTrue(Files.readString(external.resolve("Catalina-localhost/invoice/index.jsp")).endsWith("billing"));
        Files.delete(home.resolve("conf/Catalina/localhost/billing.xml"));

        // an application inside the output, which --force replaces, is refused before anything changes
        Path other = temp.resolve("other");
        String[] inside = {"--source", home.toString(), "--source-version", "9.0.85", "--target-home",
            temp.resolve("tomcat11").toString(), "--output", other.toString(), "--force"};
        Files.writeString(descriptor, "<Context docBase=\"" + app + "\"/>");
        assertEquals(0, run(with("migrate", inside)));
        Files.writeString(descriptor, "<Context docBase=\"" + other.resolve("external-apps/invoice") + "\"/>");
        List<String> before = snapshot(other);
        assertEquals(64, run(with("analyze", inside)));
        assertEquals(64, run(with("migrate", inside)));
        assertEquals(before, snapshot(other));
    }

    @Test
    void directoriesOfCopiesAndOutputsAreNotTakenForEachOther() throws IOException {
        Path home = write("tomcat9/conf/server.xml", SERVER_XML).getParent().getParent();
        write("tomcat9/bin/catalina.sh", "");
        Path app = write("ext/shop/index.jsp", JAVAX_JSP).getParent();
        write("tomcat9/conf/Catalina/localhost/shop.xml", "<Context docBase=\"" + app + "\"/>");
        Path target = fakeTomcat("tomcat11", "11.0.29");
        Path external = temp.resolve("external");
        Path output = temp.resolve("migrated");
        assertEquals(0, run("migrate", "--source", home.toString(), "--source-version", "9.0.85", "--target-home",
                target.toString(), "--external-apps-dir", external.toString(), "--output", output.toString()));
        write("external/other-installation/app.txt", "not ours");
        List<String> copies = snapshot(external);
        List<String> migrated = snapshot(output);
        for (String command : new String[] {"analyze", "migrate"}) {
            // the directory of copies as an output
            assertEquals(1, run(command, "--source", home.toString(), "--source-version", "9.0.85", "--target-home",
                    target.toString(), "--output", external.toString(), "--force"), command);
            // an output as the directory of copies, and the output as its own
            assertEquals(1, run(command, "--source", home.toString(), "--source-version", "9.0.85", "--target-home",
                    target.toString(), "--external-apps-dir", output.toString(), "--output",
                    temp.resolve("third").toString()), command);
            assertEquals(64, run(command, "--source", home.toString(), "--source-version", "9.0.85", "--target-home",
                    target.toString(), "--external-apps-dir", output.toString(), "--output", output.toString(),
                    "--force"), command);
            assertEquals(copies, snapshot(external), command);
            assertEquals(migrated, snapshot(output), command);
        }
        // the manifest that an earlier build wrote under the name of the output marker is no output marker either
        Path old = temp.resolve("old-copies");
        write("old-copies/shop/index.jsp", "a copy");
        write("old-copies/.tomcat-upgrader", ExternalCopies.HEADER + "\ndirectory: " + old.toRealPath() + "\n");
        assertEquals(1, run("migrate", "--source", home.toString(), "--source-version", "9.0.85", "--target-home",
                target.toString(), "--output", old.toString(), "--force"));
        assertTrue(Files.isRegularFile(old.resolve("shop/index.jsp")));
        // nor a directory of copies that holds nothing but its manifest
        Path bare = Files.createDirectories(temp.resolve("bare-copies"));
        write("bare-copies/.tomcat-upgrader-copies", ExternalCopies.HEADER + "\ndirectory: " + bare.toRealPath() + "\n");
        assertEquals(1, run("migrate", "--source", home.toString(), "--source-version", "9.0.85", "--target-home",
                target.toString(), "--output", bare.toString()));
        assertFalse(Files.exists(bare.resolve("conf")));
    }

    @Test
    void migrationsSharingADirectoryOfCopiesTakeTurns() throws IOException {
        Path home = write("tomcat9/conf/server.xml", SERVER_XML).getParent().getParent();
        write("tomcat9/bin/catalina.sh", "");
        Path app = write("ext/shop/index.jsp", JAVAX_JSP).getParent();
        write("tomcat9/conf/Catalina/localhost/shop.xml", "<Context docBase=\"" + app + "\"/>");
        Path target = fakeTomcat("tomcat11", "11.0.29");
        Path external = temp.resolve("external");
        String[] first = {"--source", home.toString(), "--source-version", "9.0.85", "--target-home",
            target.toString(), "--external-apps-dir", external.toString(), "--output", temp.resolve("a").toString()};
        // a failed run leaves no directory of copies behind that it created
        Path blocked = write("blocked", "a file where the report directory would go");
        assertEquals(1, migrateReportingTo(blocked.resolve("report"), first));
        assertFalse(Files.exists(external));
        Files.createDirectories(external);
        String[] second = {"--source", home.toString(), "--source-version", "9.0.85", "--target-home",
            target.toString(), "--external-apps-dir", external.toString(), "--output", temp.resolve("b").toString()};
        // while another migration holds the directory, a second one does not start
        try (java.nio.channels.FileChannel channel = java.nio.channels.FileChannel.open(
                external.resolve(".tomcat-upgrader-copies.lock"), java.nio.file.StandardOpenOption.CREATE,
                java.nio.file.StandardOpenOption.WRITE); java.nio.channels.FileLock lock = channel.lock()) {
            assertEquals(1, run(with("migrate", first)));
            assertFalse(Files.exists(external.resolve("shop")));
            assertFalse(Files.exists(temp.resolve("a")), "a failed run leaves no new output behind");
        }
        assertEquals(0, run(with("migrate", first)));
        String manifest = Files.readString(external.resolve(".tomcat-upgrader-copies"));
        // the rollback of the second one undoes its own record only
        assertEquals(1, migrateReportingTo(blocked.resolve("report"), second));
        assertEquals(manifest, Files.readString(external.resolve(".tomcat-upgrader-copies")));
        assertFalse(Files.exists(temp.resolve("b")));
        assertEquals(0, run(with("migrate", plus(first, "--force"))));
        assertFalse(Files.exists(external.resolve("Catalina-localhost")), "the first one finds its own copy again");
    }

    @Test
    void aDirectoryForCopiesIsCheckedWithoutOutputToo() throws IOException {
        Path home = write("tomcat9/conf/server.xml", SERVER_XML).getParent().getParent();
        write("tomcat9/bin/catalina.sh", "");
        Path file = write("copies.txt", "a file");
        String[] options = {"--source", home.toString(), "--source-version", "9.0.85", "--target-home",
            fakeTomcat("tomcat11", "11.0.29").toString(), "--external-apps-dir", file.toString()};
        assertEquals(1, run(with("analyze", options)));
        assertEquals(1, run(with("migrate", plus(options, "--dry-run"))));
        assertEquals("a file", Files.readString(file));
    }

    /** Holds the lock {@code name} of {@code dir} the way another migration does, until closed. */
    private static java.nio.channels.FileLock holdLock(Path dir, String name) throws IOException {
        java.nio.channels.FileChannel channel = java.nio.channels.FileChannel.open(dir.resolve(name),
                java.nio.file.StandardOpenOption.CREATE, java.nio.file.StandardOpenOption.WRITE);
        return channel.lock();
    }

    @Test
    void anOutputThatAnotherMigrationIsWritingIsLeftAlone() throws IOException {
        Path home = write("tomcat9/conf/server.xml", SERVER_XML).getParent().getParent();
        write("tomcat9/bin/catalina.sh", "");
        javaxApp("tomcat9/webapps/shop");
        Path target = fakeTomcat("tomcat11", "11.0.29");
        Path output = temp.resolve("migrated");
        String[] options = {"--source", home.toString(), "--source-version", "9.0.85", "--target-home",
            target.toString(), "--output", output.toString(), "--force"};
        assertEquals(0, run(with("migrate", options)));
        assertFalse(Files.exists(output.resolve(".tomcat-upgrader.lock")), "the lock goes with the run");
        List<String> before = snapshot(output);
        // while another migration holds the output, a second one neither replaces nor previews it, and none reads
        // it as its source
        java.nio.channels.FileLock lock = holdLock(output, ".tomcat-upgrader.lock");
        try {
            assertEquals(1, run(with("migrate", options)));
            assertEquals(1, run(with("analyze", options)));
            assertEquals(1, run("analyze", "--source", output.toString(), "--target-home", target.toString(),
                    "--force"));
        } finally {
            lock.channel().close();
        }
        Files.delete(output.resolve(".tomcat-upgrader.lock"));
        assertEquals(before, snapshot(output));
        // a new output that a failed run created goes again, lock and all
        Path fresh = temp.resolve("nested/fresh");
        Path blocked = write("blocked", "a file where the report directory would go");
        assertEquals(1, migrateReportingTo(blocked.resolve("report"), "--source", home.toString(), "--source-version",
                "9.0.85", "--target-home", target.toString(), "--output", fresh.toString()));
        assertFalse(Files.exists(temp.resolve("nested")), "nothing that the failed run created stays");
        // the lock file of a run that was killed holds nothing
        Files.writeString(output.resolve(".tomcat-upgrader.lock"), "");
        assertEquals(0, run(with("migrate", options)));
        assertFalse(Files.exists(output.resolve(".tomcat-upgrader.lock")));
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void aCopyThatAnotherInstallationDeploysStaysUntilNoneDoes(boolean inline) throws IOException {
        Path target = fakeTomcat("tomcat11", "11.0.29");
        Path app = write("ext/invoice/index.jsp", JAVAX_JSP + "release 1").getParent();
        // installation A converts its external application into a directory of copies
        Path homeA = write("a9/conf/server.xml", SERVER_XML).getParent().getParent();
        write("a9/bin/catalina.sh", "");
        Path descriptorA = write("a9/conf/Catalina/localhost/invoice.xml", "<Context docBase=\"" + app + "\"/>");
        Path external = temp.resolve("external");
        Path outA = temp.resolve("a11");
        String[] a = {"--source", homeA.toString(), "--source-version", "9.0.85", "--target-home", target.toString(),
            "--external-apps-dir", external.toString(), "--output", outA.toString(), "--force"};
        assertEquals(0, run(with("migrate", a)));
        Path copy = external.resolve("invoice");
        assertTrue(Files.readString(copy.resolve("index.jsp")).contains("jakarta.servlet"));
        // installation B deploys that copy where it is: B is recorded as one that uses it
        Path homeB = write("b9/conf/server.xml", SERVER_XML).getParent().getParent();
        write("b9/bin/catalina.sh", "");
        String context = "<Context path=\"/invoice\" docBase=\"" + copy + "\"/>";
        Path configB = inline ? write("b9/conf/server.xml", SERVER_XML.replace("appBase=\"webapps\"/>",
                "appBase=\"webapps\">" + context + "</Host>"))
                : write("b9/conf/Catalina/localhost/invoice.xml", context);
        Path outB = temp.resolve("b11");
        String[] b = {"--source", homeB.toString(), "--source-version", "9.0.85", "--target-home", target.toString(),
            "--output", outB.toString(), "--force"};
        assertEquals(0, run(with("migrate", b)));
        assertTrue(Files.readString(outB.resolve(homeB.relativize(configB))).contains(copy.toString()));
        assertTrue(Files.readString(outB.resolve(".tomcat-upgrader")).contains("uses: " + copy.toRealPath()));
        assertTrue(Files.readString(external.resolve(".tomcat-upgrader-copies"))
                .contains("copy: invoice  for: " + outB.toRealPath()));
        List<String> deployed = snapshot(copy);

        // A no longer deploys the application: the copy stays for B
        Files.delete(descriptorA);
        int planned = run(with("analyze", a));
        List<String> plan = findings();
        assertEquals(planned, run(with("migrate", a)));
        assertEquals(plan, findings());
        assertEquals(deployed, snapshot(copy));
        String manifest = Files.readString(external.resolve(".tomcat-upgrader-copies"));
        assertFalse(manifest.contains("copy: invoice  for: " + outA.toRealPath()), manifest);
        assertTrue(manifest.contains("copy: invoice  for: " + outB.toRealPath()), manifest);

        // A deploys that copy in place as well, and then a new release of the application: the new release goes to a
        // copy of its own, the one B deploys stays as it is
        Files.writeString(descriptorA, "<Context docBase=\"" + copy + "\"/>");
        assertEquals(0, run(with("migrate", a)));
        assertTrue(Files.readString(external.resolve(".tomcat-upgrader-copies"))
                .contains("copy: invoice  for: " + outA.toRealPath()));
        write("ext/invoice/index.jsp", JAVAX_JSP + "release 2");
        Files.writeString(descriptorA, "<Context docBase=\"" + app + "\"/>");
        planned = run(with("analyze", a));
        plan = findings();
        assertEquals(planned, run(with("migrate", a)));
        assertEquals(plan, findings());
        assertEquals(deployed, snapshot(copy));
        Path own = external.resolve("Catalina-localhost/invoice");
        assertTrue(Files.readString(own.resolve("index.jsp")).endsWith("release 2"));
        assertTrue(Files.readString(outA.resolve("conf/Catalina/localhost/invoice.xml")).contains(own.toString()));

        // B no longer deploys it either: B was the last one, its forced run removes the copy (after a failed one that
        // leaves everything as it was)
        if (inline) {
            Files.writeString(configB, SERVER_XML);
        } else {
            Files.delete(configB);
        }
        List<String> copies = snapshot(external);
        Path blocked = write("blocked", "a file where the report directory would go");
        assertEquals(1, migrateReportingTo(blocked.resolve("report"), b));
        assertEquals(copies, snapshot(external));
        planned = run(with("analyze", b));
        plan = findings();
        assertEquals(planned, run(with("migrate", b)));
        assertEquals(plan, findings());
        assertFalse(Files.exists(copy));
        assertFalse(Files.readString(outB.resolve(".tomcat-upgrader")).contains("uses: "));
        manifest = Files.readString(external.resolve(".tomcat-upgrader-copies"));
        assertFalse(manifest.contains("copy: invoice "), manifest);
        assertTrue(Files.isDirectory(own), "A's copy stays");
    }

    @Test
    void aRecordOfAnInstallationThatNoLongerUsesACopyDoesNotKeepIt() throws IOException {
        Path target = fakeTomcat("tomcat11", "11.0.29");
        Path app = write("ext/invoice/index.jsp", JAVAX_JSP).getParent();
        Path homeA = write("a9/conf/server.xml", SERVER_XML).getParent().getParent();
        write("a9/bin/catalina.sh", "");
        write("a9/conf/Catalina/localhost/invoice.xml", "<Context docBase=\"" + app + "\"/>");
        Path external = temp.resolve("external");
        Path outA = temp.resolve("a11");
        assertEquals(0, run("migrate", "--source", homeA.toString(), "--source-version", "9.0.85", "--target-home",
                target.toString(), "--external-apps-dir", external.toString(), "--output", outA.toString()));
        Path copy = external.resolve("invoice");
        Path homeB = write("b9/conf/server.xml", SERVER_XML).getParent().getParent();
        write("b9/bin/catalina.sh", "");
        Path descriptorB = write("b9/conf/Catalina/localhost/invoice.xml", "<Context docBase=\"" + copy + "\"/>");
        String[] b = {"--source", homeB.toString(), "--source-version", "9.0.85", "--target-home", target.toString(),
            "--output", temp.resolve("b11").toString(), "--force"};
        assertEquals(0, run(with("migrate", b)));
        // A's output is made anew where it was, without that copy: its record in the directory of copies is stale,
        // its marker says so
        FileUtil.deleteTree(outA);
        assertEquals(0, run("migrate", "--source", homeA.toString(), "--source-version", "9.0.85", "--target-home",
                target.toString(), "--output", outA.toString()));
        assertTrue(Files.readString(external.resolve(".tomcat-upgrader-copies"))
                .contains("copy: invoice  for: " + outA.toRealPath()));
        // so when B gives it up, nothing keeps it
        Files.delete(descriptorB);
        int planned = run(with("analyze", b));
        List<String> plan = findings();
        assertEquals(planned, run(with("migrate", b)));
        assertEquals(plan, findings());
        assertFalse(Files.exists(copy));
        assertFalse(Files.exists(external.resolve(".tomcat-upgrader-copies")), "no copies left to record");
    }

    @Test
    void aCopyThatOnlyTheOldInstallationDeploysStays() throws IOException {
        Path home = write("tomcat9/conf/server.xml", SERVER_XML).getParent().getParent();
        write("tomcat9/bin/catalina.sh", "");
        Path app = write("ext/invoice/index.jsp", JAVAX_JSP).getParent();
        Path descriptor = write("tomcat9/conf/Catalina/localhost/invoice.xml", "<Context docBase=\"" + app + "\"/>");
        Path external = temp.resolve("external");
        String[] options = {"--source", home.toString(), "--source-version", "9.0.85", "--target-home",
            fakeTomcat("tomcat11", "11.0.29").toString(), "--external-apps-dir", external.toString(), "--output",
            temp.resolve("migrated").toString(), "--force"};
        assertEquals(0, run(with("migrate", options)));
        Path copy = external.resolve("invoice");
        // the old installation deploys the copy; the new one leaves the application out
        Files.writeString(descriptor, "<Context docBase=\"" + copy + "\"/>");
        List<String> before = snapshot(copy);
        int planned = run(with("analyze", plus(options, "--apps", "skip")));
        List<String> plan = findings();
        assertEquals(planned, run(with("migrate", plus(options, "--apps", "skip"))));
        assertEquals(plan, findings());
        assertEquals(before, snapshot(copy), "the old installation still deploys it");
        assertFalse(Files.exists(external.resolve(".tomcat-upgrader-copies")), "the new one no longer uses it");
    }

    @Test
    @EnabledOnOs({OS.LINUX, OS.MAC})
    void aCopyInADirectoryThisUserCannotWriteIsDeployedWithAWarning() throws IOException {
        Path target = fakeTomcat("tomcat11", "11.0.29");
        Path app = write("ext/invoice/index.jsp", JAVAX_JSP).getParent();
        Path homeA = write("a9/conf/server.xml", SERVER_XML).getParent().getParent();
        write("a9/bin/catalina.sh", "");
        write("a9/conf/Catalina/localhost/invoice.xml", "<Context docBase=\"" + app + "\"/>");
        Path external = temp.resolve("external");
        assertEquals(0, run("migrate", "--source", homeA.toString(), "--source-version", "9.0.85", "--target-home",
                target.toString(), "--external-apps-dir", external.toString(), "--output",
                temp.resolve("a11").toString()));
        Path copy = external.resolve("invoice");
        Path homeB = write("b9/conf/server.xml", SERVER_XML).getParent().getParent();
        write("b9/bin/catalina.sh", "");
        write("b9/conf/Catalina/localhost/invoice.xml", "<Context docBase=\"" + copy + "\"/>");
        String[] b = {"--source", homeB.toString(), "--source-version", "9.0.85", "--target-home", target.toString(),
            "--output", temp.resolve("b11").toString()};
        String manifest = Files.readString(external.resolve(".tomcat-upgrader-copies"));
        external.toFile().setWritable(false);
        try {
            org.junit.jupiter.api.Assumptions.assumeFalse(Files.isWritable(external), "needs a user without root rights");
            int planned = run(with("analyze", b));
            List<String> plan = findings();
            assertEquals(planned, run(with("migrate", b)), "deployed where it is, with a warning");
            assertEquals(plan, findings());
            assertTrue(findings().stream().anyMatch(f -> f.startsWith("A415 WARNING")
                    && f.contains(copy.toString())), findings().toString());
            assertEquals(manifest, Files.readString(external.resolve(".tomcat-upgrader-copies")));
            assertTrue(Files.readString(temp.resolve("b11/conf/Catalina/localhost/invoice.xml"))
                    .contains(copy.toString()));
        } finally {
            external.toFile().setWritable(true);
        }
    }

    @Test
    void directoriesOfCopiesAndOutputsDoNotNest() throws IOException {
        Path home = write("tomcat9/conf/server.xml", SERVER_XML).getParent().getParent();
        write("tomcat9/bin/catalina.sh", "");
        Path app = write("ext/shop/index.jsp", JAVAX_JSP).getParent();
        write("tomcat9/conf/Catalina/localhost/shop.xml", "<Context docBase=\"" + app + "\"/>");
        Path target = fakeTomcat("tomcat11", "11.0.29");
        Path outA = temp.resolve("a");
        String[] a = {"--source", home.toString(), "--source-version", "9.0.85", "--target-home", target.toString(),
            "--output", outA.toString(), "--force"};
        assertEquals(0, run(with("migrate", a)));
        List<String> before = snapshot(outA);
        for (String command : new String[] {"analyze", "migrate"}) {
            // copies inside the output, which --force replaces as a whole
            assertEquals(64, run(with(command, plus(a, "--external-apps-dir", outA.resolve("external-apps")
                    .toString()))), command);
            // copies of another migration inside that output
            assertEquals(1, run(command, "--source", home.toString(), "--source-version", "9.0.85", "--target-home",
                    target.toString(), "--external-apps-dir", outA.resolve("external-apps").toString(), "--output",
                    temp.resolve("b").toString()), command);
            // an output inside another one
            assertEquals(1, run(command, "--source", home.toString(), "--source-version", "9.0.85", "--target-home",
                    target.toString(), "--output", outA.resolve("b").toString()), command);
            // an output inside the directory of copies, and copies around the output
            assertEquals(64, run(command, "--source", home.toString(), "--source-version", "9.0.85",
                    "--target-home", target.toString(), "--external-apps-dir", temp.resolve("outputs").toString(),
                    "--output", temp.resolve("outputs/c").toString()), command);
            assertEquals(before, snapshot(outA), command);
            assertFalse(Files.exists(temp.resolve("b")), command);
            assertFalse(Files.exists(temp.resolve("outputs")), command);
        }
        Path external = temp.resolve("external");
        assertEquals(0, run("migrate", "--source", home.toString(), "--source-version", "9.0.85", "--target-home",
                target.toString(), "--external-apps-dir", external.toString(), "--output",
                temp.resolve("d").toString()));
        assertEquals(1, run("migrate", "--source", home.toString(), "--source-version", "9.0.85", "--target-home",
                target.toString(), "--output", external.resolve("e").toString()));
        assertFalse(Files.exists(external.resolve("e")));

        // an earlier build let a directory of copies, which other migrations use, live in the output: --force does
        // not replace that output
        Path shared = Files.createDirectories(outA.resolve("external-apps"));
        write("a/external-apps/other/index.html", "another installation's application");
        Files.writeString(shared.resolve(".tomcat-upgrader-copies"), ExternalCopies.HEADER + "\ndirectory: "
                + shared.toRealPath() + "\ncopy: other  for: " + temp.resolve("other-installation") + "\n");
        before = snapshot(outA);
        assertEquals(1, run(with("analyze", a)));
        assertEquals(1, run(with("migrate", a)));
        assertEquals(before, snapshot(outA));
    }

    @Test
    void aStoreCannotBeCreatedAroundAnotherInstallationsOutput() throws IOException {
        Path home = write("tomcat9/conf/server.xml", SERVER_XML).getParent().getParent();
        write("tomcat9/bin/catalina.sh", "");
        Path target = fakeTomcat("tomcat11", "11.0.29");
        Path managed = temp.resolve("stores/team/result");
        String[] source = {"--source", home.toString(), "--source-version", "9.0.85", "--target-home",
            target.toString()};
        assertEquals(0, run(plus(with("migrate", source), "--output", managed.toString())));
        Path legacyStore = Files.createDirectories(managed.resolve("external-apps"));
        Files.createFile(legacyStore.resolve(ExternalCopies.LOCK));
        List<String> before = snapshot(temp.resolve("stores"));
        Path output = temp.resolve("another");
        for (String command : List.of("analyze", "migrate")) {
            assertEquals(1, run(plus(with(command, source), "--output", output.toString(), "--external-apps-dir",
                    temp.resolve("stores").toString())));
            assertEquals(1, run(plus(with(command, source), "--output", output.toString(), "--external-apps-dir",
                    legacyStore.toString())));
            assertFalse(Files.exists(output));
            assertEquals(before, snapshot(temp.resolve("stores")));
        }
    }

    @Test
    void aStoreAndAnOutputCannotClaimTheSameTreeBeforeEitherHasAMarker() throws IOException {
        Path home = write("tomcat9/conf/server.xml", SERVER_XML).getParent().getParent();
        write("tomcat9/bin/catalina.sh", "");
        Path target = fakeTomcat("tomcat11", "11.0.29");
        Path store = temp.resolve("copies");
        Path nested = Files.createDirectories(store.resolve("in-progress"));
        String[] source = {"--source", home.toString(), "--source-version", "9.0.85", "--target-home", target.toString()};
        io.github.tomcatupgrader.util.DirectoryLock writer = io.github.tomcatupgrader.util.DirectoryLock.take(
                nested, InstallUpgrader.LOCK, "busy", List.of());
        try {
            for (Path candidate : List.of(store, nested, nested.resolve("child"))) {
                Path other = temp.resolve("other");
                assertEquals(1, run(plus(with("migrate", source), "--external-apps-dir", candidate.toString(),
                        "--output", other.toString())));
                assertFalse(Files.exists(other));
            }
            assertFalse(Files.exists(nested.resolve("child")));
        } finally {
            writer.release();
        }
    }

    @ParameterizedTest
    @ValueSource(strings = {"setenv", "file-url", "file-jar", "file-localhost", "inline", "loader-parent"})
    void configuredInputsAreProtectedBeforeReplacement(String kind) throws IOException {
        Path home = write("tomcat9/conf/server.xml", SERVER_XML).getParent().getParent();
        write("tomcat9/bin/catalina.sh", "");
        Path target = fakeTomcat("tomcat11", "11.0.29");
        Path output = temp.resolve(kind.startsWith("file-") ? "space in result" : "result");
        String[] options = {"--source", home.toString(), "--source-version", "9.0.85", "--target-home",
            target.toString(), "--output", output.toString(), "--force"};
        assertEquals(0, run(with("migrate", options)));
        if (kind.equals("setenv")) {
            write("tomcat9/bin/setenv.sh", "CATALINA_OPTS=\"$CATALINA_OPTS -Ddeploy.dir=" + output
                    + "/webapps\"\n");
            write("tomcat9/conf/server.xml", SERVER_XML.replace("appBase=\"webapps\"", "appBase=\"${deploy.dir}\""));
        } else if (kind.equals("inline")) {
            write("tomcat9/conf/server.xml", SERVER_XML.replace("appBase=\"webapps\"/>",
                    "appBase=\"webapps\"><Context path=\"/shop\" docBase=\"" + output.resolve("webapps/ROOT")
                            + "\"/></Host>"));
        } else {
            String entry = output.resolve("lib").toUri().toASCIIString().replaceFirst("/$", "") + "/*.jar";
            if (kind.equals("file-jar")) {
                entry = output.resolve("lib/catalina.jar").toUri().toASCIIString();
            } else if (kind.equals("file-localhost")) {
                entry = entry.replaceFirst("^file:/+", "file://localhost/");
            } else if (kind.equals("loader-parent")) {
                entry = "${catalina.base}/../result/lib/*.jar";
            }
            write("tomcat9/conf/catalina.properties", "shared.loader=\"" + entry + "\"\n");
        }
        List<String> before = snapshot(output);
        for (String command : List.of("analyze", "migrate")) {
            assertEquals(64, run(with(command, options)));
            assertEquals(before, snapshot(output));
        }
    }

    @Test
    void localFileLoaderUrlsAreScannedForJavaxClasses() throws IOException {
        Path home = write("tomcat9/conf/server.xml", SERVER_XML).getParent().getParent();
        write("tomcat9/bin/catalina.sh", "");
        Path target = fakeTomcat("tomcat11", "11.0.29");
        Path jar = Files.createDirectories(temp.resolve("shared jars")).resolve("legacy.jar");
        try (ZipOutputStream zip = new ZipOutputStream(Files.newOutputStream(jar))) {
            zip.putNextEntry(new ZipEntry("sample/LegacyServlet.class"));
            zip.write(classFile("sample/LegacyServlet", "javax/servlet/http/HttpServlet"));
            zip.closeEntry();
        }
        write("tomcat9/conf/catalina.properties", "server.loader=" + jar.toUri().toASCIIString() + "\n");
        assertEquals(2, run("analyze", "--source", home.toString(), "--source-version", "9.0.85",
                "--target-home", target.toString()));
        assertTrue(findings().stream().anyMatch(f -> f.startsWith("L304 ERROR")), findings().toString());
        assertTrue(Files.readString(temp.resolve("report/migration-report.md")).contains("javax-based jars [legacy.jar]"));
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void managedInputsStayPinnedUntilTheLastReaderFinishes(boolean loader) throws Exception {
        Path home = write("tomcat9/conf/server.xml", SERVER_XML).getParent().getParent();
        write("tomcat9/bin/catalina.sh", "");
        Path target = fakeTomcat("tomcat10", "10.1.34");
        Path managed = temp.resolve("managed");
        String[] writer = {"--source", home.toString(), "--source-version", "9.0.85", "--target-home",
            target.toString(), "--output", managed.toString(), "--force", "--offline", "--no-jvm-probe"};
        assertEquals(0, run(with("migrate", writer)));
        List<String> before = snapshot(managed);
        Options asSource = Main.parse(new String[] {"migrate", "--source", managed.resolve("conf").toString(),
            "--target-home", fakeTomcat("tomcat11", "11.0.29").toString(), "--output", temp.resolve("next").toString(),
            "--offline", "--no-jvm-probe"});
        Path other = write("other9/conf/server.xml", SERVER_XML).getParent().getParent();
        write("other9/bin/catalina.sh", "");
        if (loader) {
            write("other9/conf/catalina.properties", "server.loader=" + managed.resolve("lib/catalina.jar").toUri());
        }
        Options preview = Main.parse(new String[] {"analyze", "--source", other.toString(), "--source-version",
            "9.0.85", "--target-home", (loader ? target : managed).toString(), "--offline", "--no-jvm-probe"});
        preview.dryRun = true;
        InstallUpgrader first = new InstallUpgrader(asSource, new Report("migrate"));
        InstallUpgrader second = new InstallUpgrader(preview, new Report("analyze", true));
        try {
            first.run();
            second.run();
            assertEquals(1, run(with("analyze", writer)));
            first.rollback();
            // The other reader still holds its OS lock even after this JVM reopens the marker to check ownership.
            assertTrue(InstallUpgrader.createdByMigrate(managed));
            Path log = temp.resolve("writer.log");
            Path classes = Paths.get(Main.class.getProtectionDomain().getCodeSource().getLocation().toURI());
            Path dependency = Paths.get(org.apache.tomcat.jakartaee.Migration.class.getProtectionDomain()
                    .getCodeSource().getLocation().toURI());
            String[] launch = {Paths.get(System.getProperty("java.home"), "bin", "java").toString(), "-cp",
                classes + java.io.File.pathSeparator + dependency, Main.class.getName(), "migrate"};
            Process process = new ProcessBuilder(plus(plus(launch, writer), "--report-dir", temp.resolve("other-report")
                    .toString())).redirectErrorStream(true).redirectOutput(log.toFile()).start();
            try {
                assertTrue(process.waitFor(30, java.util.concurrent.TimeUnit.SECONDS));
                assertEquals(1, process.exitValue(), Files.readString(log));
                assertTrue(Files.readString(log).contains("Another migration is reading"), Files.readString(log));
            } finally {
                process.destroyForcibly();
            }
        } finally {
            first.rollback();
            second.commit();
        }
        assertEquals(before, snapshot(managed));
        assertEquals(0, run(with("migrate", writer)));
    }

    @Test
    void whatTheMigrationReadsMustNotLieInTheOutput() throws IOException {
        Path home = write("tomcat9/bin/catalina.sh", "").getParent().getParent();
        Path target = fakeTomcat("tomcat11", "11.0.29");
        Path output = temp.resolve("migrated");
        write("tomcat9/conf/server.xml", SERVER_XML);
        javaxApp("tomcat9/webapps/shop");
        String[] options = {"--source", home.toString(), "--source-version", "9.0.85", "--target-home",
            target.toString(), "--output", output.toString(), "--force"};
        assertEquals(0, run(with("migrate", options)));
        List<String> before = snapshot(output);
        String host = "<Server><Service name=\"Catalina\"><Engine name=\"Catalina\" defaultHost=\"localhost\">"
                + "<Host name=\"localhost\" %s/></Engine></Service></Server>";
        for (String attributes : new String[] {"appBase=\"" + output.resolve("webapps") + "\"",
            "appBase=\"webapps\" legacyAppBase=\"" + output.resolve("webapps-javaee") + "\"",
            "appBase=\"webapps\" xmlBase=\"" + output.resolve("conf/Catalina/localhost") + "\"",
            "appBase=\"../migrated/webapps\""}) {
            write("tomcat9/conf/server.xml", String.format(host, attributes));
            assertEquals(64, run(with("analyze", options)), attributes);
            assertEquals(64, run(with("migrate", options)), attributes);
            assertEquals(before, snapshot(output), attributes);
        }
        // nor do the class loaders, nor is the output where applications are read from
        write("tomcat9/conf/server.xml", SERVER_XML);
        Path properties = write("tomcat9/conf/catalina.properties", "common.loader=\"${catalina.base}/lib\","
                + "\"" + output.resolve("lib") + "/*.jar\"\n");
        assertEquals(64, run(with("analyze", options)));
        assertEquals(64, run(with("migrate", options)));
        Files.delete(properties);
        Path apps = write("apps/shop/index.jsp", JAVAX_JSP).getParent().getParent();
        write("tomcat9/conf/server.xml", String.format(host, "appBase=\"" + apps + "\""));
        String[] inside = {"--source", home.toString(), "--source-version", "9.0.85", "--target-home",
            target.toString(), "--output", apps.resolve("new").toString()};
        assertEquals(64, run(with("analyze", inside)));
        assertEquals(64, run(with("migrate", inside)));
        assertFalse(Files.exists(apps.resolve("new")));
        assertEquals(before, snapshot(output));
    }

    @Test
    @org.junit.jupiter.api.Timeout(120)
    void aDirectoryOfCopiesInsideWhatTheMigrationReadsIsRefused() throws IOException {
        Path home = write("tomcat9/conf/server.xml", SERVER_XML).getParent().getParent();
        write("tomcat9/bin/catalina.sh", "");
        Path app = write("ext/shop/index.jsp", JAVAX_JSP).getParent();
        write("tomcat9/conf/Catalina/localhost/shop.xml", "<Context docBase=\"" + app + "\"/>");
        Path target = fakeTomcat("tomcat11", "11.0.29");
        Path apps = write("apps/billing/index.jsp", JAVAX_JSP).getParent().getParent();
        for (Path external : new Path[] {app.resolve("copies"), app, apps}) {
            if (external.equals(apps)) {
                write("tomcat9/conf/server.xml", SERVER_XML.replace("appBase=\"webapps\"", "appBase=\""
                        + apps.resolve("webapps") + "\""));
                external = apps;
            }
            String[] options = {"--source", home.toString(), "--source-version", "9.0.85", "--target-home",
                target.toString(), "--external-apps-dir", external.toString(), "--output",
                temp.resolve("migrated").toString()};
            assertEquals(64, run(with("analyze", options)), external.toString());
            assertEquals(64, run(with("migrate", options)), external.toString());
            assertFalse(Files.exists(temp.resolve("migrated")), external.toString());
        }
        assertFalse(Files.exists(app.resolve("copies")));
    }

    @Test
    void outputsAndCopiesOfEarlierBuildsAreReplacedInPlace() throws IOException {
        Path home = write("tomcat9/conf/server.xml", SERVER_XML).getParent().getParent();
        write("tomcat9/bin/catalina.sh", "");
        Path app = write("ext/shop/index.jsp", JAVAX_JSP + "release 1").getParent();
        write("tomcat9/conf/Catalina/localhost/shop.xml", "<Context docBase=\"" + app + "\"/>");
        Path external = temp.resolve("external");
        Path output = temp.resolve("migrated");
        String[] options = {"--source", home.toString(), "--source-version", "9.0.85", "--target-home",
            fakeTomcat("tomcat11", "11.0.29").toString(), "--external-apps-dir", external.toString(), "--output",
            output.toString(), "--force"};
        assertEquals(0, run(with("migrate", options)));
        // as the build before the manifest had a name of its own left them: the manifest under the name of the
        // output marker, and that marker without the copies it uses
        Path manifest = external.resolve(".tomcat-upgrader-copies");
        Path legacy = external.resolve(".tomcat-upgrader");
        Files.writeString(legacy, Files.readString(manifest).replace(" for: ", " for: "));
        Files.delete(manifest);
        Path marker = output.resolve(".tomcat-upgrader");
        Files.writeString(marker, Files.readString(marker).replaceAll("(?s)\nThe configuration here uses.*", "\n"));
        write("ext/shop/index.jsp", JAVAX_JSP + "release 2");
        List<String> copies = snapshot(external);
        Path blocked = write("blocked", "a file where the report directory would go");
        assertEquals(1, migrateReportingTo(blocked.resolve("report"), options));
        assertEquals(copies, snapshot(external), "a failed run puts the earlier manifest back");

        int planned = run(with("analyze", options));
        List<String> plan = findings();
        assertEquals(planned, run(with("migrate", options)));
        assertEquals(plan, findings());
        assertTrue(Files.readString(external.resolve("shop/index.jsp")).endsWith("release 2"), "replaced in place");
        assertFalse(Files.exists(external.resolve("Catalina-localhost")), "no second copy");
        assertFalse(Files.exists(legacy));
        assertTrue(Files.readString(manifest).contains("copy: shop  for: " + output.toRealPath()));

        // the earliest markers named the version of the tool
        Files.writeString(marker, Files.readString(marker).replace("tomcat-upgrader created", "tomcat-upgrader 1.0.0 "
                + "created"));
        assertEquals(0, run(with("migrate", options)));
    }

    @Test
    void dotEntriesOfTheOutputStayAndMarkersAreNotCopied() throws IOException {
        Path home = write("tomcat9/conf/server.xml", SERVER_XML).getParent().getParent();
        write("tomcat9/bin/catalina.sh", "");
        javaxApp("tomcat9/webapps/shop");
        // a Tomcat that an earlier migration made, used as --target-home
        Path target = fakeTomcat("tomcat11", "11.0.29");
        write("tomcat11/.deployment-settings", "template");
        write("tomcat11/.tomcat-upgrader", "directory: " + target.toRealPath() + "\n");
        write("tomcat11/.tomcat-upgrader-previous/webapps/old/index.html", "left by an interrupted run");
        Path output = temp.resolve("migrated");
        String[] options = {"--source", home.toString(), "--source-version", "9.0.85", "--target-home",
            target.toString(), "--output", output.toString()};
        assertEquals(0, run(with("migrate", options)));
        assertEquals("template", Files.readString(output.resolve(".deployment-settings")), "the output had none");
        assertTrue(Files.readString(output.resolve(".tomcat-upgrader")).contains("directory: " + output.toRealPath()));
        assertFalse(Files.exists(output.resolve(".tomcat-upgrader-previous")), "not the target's leftovers");

        write("migrated/.deployment-settings", "mine");
        List<String> before = snapshot(output);
        Path blocked = write("blocked", "a file where the report directory would go");
        assertEquals(1, migrateReportingTo(blocked.resolve("report"), plus(options, "--force")));
        assertEquals(before, snapshot(output));
        assertEquals(0, run(with("migrate", plus(options, "--force"))));
        assertEquals("mine", Files.readString(output.resolve(".deployment-settings")));
        assertEquals(0, run(with("migrate", plus(options, "--force"))), "still an output of migrate");

        Files.delete(output.resolve(".deployment-settings"));
        before = snapshot(output);
        assertEquals(1, migrateReportingTo(blocked.resolve("report"), plus(options, "--force")));
        assertEquals(before, snapshot(output), "what the failed run added went again");
    }

    @Test
    void outputsThatAreNotDirectoriesFailInDryRunsToo() throws IOException {
        Path home = write("tomcat9/conf/server.xml", SERVER_XML).getParent().getParent();
        write("tomcat9/bin/catalina.sh", "");
        Path target = fakeTomcat("tomcat11", "11.0.29");
        Path file = write("output.txt", "a file");
        for (Path output : new Path[] {file, file.resolve("below")}) {
            String[] options = {"--source", home.toString(), "--source-version", "9.0.85", "--target-home",
                target.toString(), "--output", output.toString()};
            assertEquals(1, run(with("migrate", options)), output.toString());
            assertEquals(1, run(with("migrate", plus(options, "--dry-run"))), output.toString());
            assertEquals(1, run(with("analyze", options)), output.toString());
            String[] external = {"--source", home.toString(), "--source-version", "9.0.85", "--target-home",
                target.toString(), "--external-apps-dir", output.toString(), "--output",
                temp.resolve("out").toString()};
            assertEquals(1, run(with("migrate", plus(external, "--dry-run"))), output.toString());
            assertEquals(1, run(with("migrate", external)), output.toString());
        }
        Path project = write("project/src/main/java/a/A.java", "class A {}").getParent().getParent().getParent()
                .getParent().getParent();
        assertEquals(1, run("source", "--project", project.toString(), "--output", file.toString()));
        assertEquals(1, run("source", "--project", project.toString(), "--output", file.toString(), "--dry-run"));
        Path dockerfile = write("context/Dockerfile", "FROM tomcat:9.0.85\n");
        assertEquals(1, run("container", "--dockerfile", dockerfile.toString(), "--output", file.toString(),
                "--target", "11.0.29"));
        assertEquals(1, run("container", "--dockerfile", dockerfile.toString(), "--output", file.toString(),
                "--target", "11.0.29", "--dry-run"));
        assertEquals("a file", Files.readString(file));
    }

    @Test
    void forceTakesNothingThatMigrateDidNotCreate() throws IOException {
        Path home = write("tomcat9/conf/server.xml", SERVER_XML).getParent().getParent();
        write("tomcat9/bin/catalina.sh", "");
        Path target = fakeTomcat("tomcat11", "11.0.29");
        // a directory that only holds the report of a real migration
        Path reports = temp.resolve("reports");
        assertEquals(0, Main.run(new String[] {"migrate", "--source", home.toString(), "--source-version", "9.0.85",
            "--target-home", target.toString(), "--output", temp.resolve("first").toString(), "--offline",
            "--no-jvm-probe", "--quiet", "--report-dir", reports.resolve("upgrade-report").toString()}));
        List<String> before = snapshot(reports);
        for (String command : new String[] {"analyze", "migrate"}) {
            assertEquals(1, run(command, "--source", home.toString(), "--source-version", "9.0.85", "--target-home",
                    target.toString(), "--output", reports.toString(), "--force"), command);
            assertEquals(before, snapshot(reports), command);
        }

        // a shared CATALINA_HOME that an earlier migration used, where the next one would put its own
        Path splitHome = write("tomcat101/bin/catalina.sh", "").getParent().getParent();
        Path base = write("base/conf/server.xml", SERVER_XML).getParent().getParent();
        Path output = temp.resolve("migrated");
        Path shared = output.resolveSibling("migrated-home");
        FileUtil.copyTree(target, shared);
        // with its report in the output, where it names the shared home as the new CATALINA_HOME
        assertEquals(0, Main.run(new String[] {"migrate", "--source", splitHome.toString(), "--source-base",
            base.toString(), "--source-version", "10.1.20", "--target-home", shared.toString(), "--output",
            output.toString(), "--offline", "--no-jvm-probe", "--quiet"}));
        assertTrue(Files.readString(output.resolve("upgrade-report/migration-report.json")).contains(shared.toString()));
        Path dist = temp.resolve("apache-tomcat-11.0.29.zip");
        try (OutputStream os = Files.newOutputStream(dist); ZipOutputStream z = new ZipOutputStream(os)) {
            z.putNextEntry(new ZipEntry("apache-tomcat-11.0.29/lib/catalina.jar"));
            z.write(Files.readAllBytes(target.resolve("lib/catalina.jar")));
            z.closeEntry();
        }
        List<String> sharedBefore = snapshot(shared);
        List<String> outputBefore = snapshot(output);
        for (String command : new String[] {"analyze", "migrate"}) {
            assertEquals(1, run(command, "--source", splitHome.toString(), "--source-base", base.toString(),
                    "--source-version", "10.1.20", "--target-dist", dist.toString(), "--output", output.toString(),
                    "--force"), command);
            assertEquals(sharedBefore, snapshot(shared), command);
            assertEquals(outputBefore, snapshot(output), command);
        }
    }

    @Test
    void aFailedReplacementLeavesThePreviousResultInPlace() throws IOException {
        Path home = write("tomcat9/conf/server.xml", SERVER_XML).getParent().getParent();
        write("tomcat9/bin/catalina.sh", "");
        javaxApp("tomcat9/webapps/cws");
        Path output = temp.resolve("migrated");
        assertEquals(0, run("migrate", "--source", home.toString(), "--source-version", "9.0.85", "--target-home",
                fakeTomcat("tomcat11", "11.0.29").toString(), "--output", output.toString()));
        write("migrated/.git/HEAD", "ref: refs/heads/main\n");
        List<String> before = snapshot(output);

        Path broken = write("apache-tomcat-11.0.29.tar.gz", "not an archive");
        assertEquals(1, run("migrate", "--source", home.toString(), "--source-version", "9.0.85", "--target-dist",
                broken.toString(), "--output", output.toString(), "--force"));
        assertEquals(before, snapshot(output), "the working result is back, unchanged");
        assertFalse(Files.exists(output.resolve(".tomcat-upgrader-previous")));

        assertEquals(64, run("migrate", "--source", home.toString(), "--source-version", "9.0.85", "--target-dist",
                temp.resolve("missing-11.0.29.tar.gz").toString(), "--output", output.toString(), "--force"));
        assertEquals(before, snapshot(output));

        // what an interrupted replacement set aside is neither overwritten nor left behind unnoticed
        Path interrupted = Files.createDirectories(temp.resolve("interrupted/.tomcat-upgrader-previous/webapps/cws"));
        assertEquals(1, run("migrate", "--source", home.toString(), "--source-version", "9.0.85", "--target-home",
                temp.resolve("tomcat11").toString(), "--output", temp.resolve("interrupted").toString()));
        assertTrue(Files.isDirectory(interrupted));
        assertFalse(Files.exists(temp.resolve("interrupted/conf")));
    }

    @Test
    void dryRunsCheckTheOutputLikeTheCommands() throws IOException {
        Path home = write("tomcat9/conf/server.xml", SERVER_XML).getParent().getParent();
        write("tomcat9/bin/catalina.sh", "");
        Path target = fakeTomcat("tomcat11", "11.0.29");
        Path unowned = temp.resolve("unowned");
        write("unowned/notes.txt", "mine");
        for (String force : new String[] {"--quiet", "--force"}) {
            String[] options = {"--source", home.toString(), "--source-version", "9.0.85", "--target-home",
                target.toString(), "--output", unowned.toString(), force};
            assertEquals(1, run(with("migrate", options)), force);
            assertEquals(1, run(with("migrate", with("--dry-run", options))), force);
            assertEquals(1, run(with("analyze", options)), force);
        }
        Path project = write("project/src/main/java/a/A.java", "class A {}").getParent().getParent().getParent()
                .getParent().getParent();
        String[] source = {"--project", project.toString(), "--output", unowned.toString()};
        assertEquals(1, run(with("source", source)));
        assertEquals(1, run(with("source", with("--dry-run", source))));
        assertEquals(List.of(unowned.resolve("notes.txt")), Files.list(unowned).collect(Collectors.toList()));
    }

    @Test
    void anXmlBaseOutsideTheBaseIsCopiedBeforeItsDescriptorsChange() throws IOException {
        Path descriptors = temp.resolve("shared-descriptors");
        Path otds = write("opentext/otds/otdsws/index.jsp", JAVAX_JSP).getParent();
        String original = "<Context docBase=\"" + otds + "\"/>";
        write("shared-descriptors/otdsws.xml", original);
        Path home = write("tomcat9/conf/server.xml", "<Server><Service name=\"Catalina\"><Engine name=\"Catalina\" "
                + "defaultHost=\"localhost\"><Host name=\"localhost\" appBase=\"webapps\" xmlBase=\"" + descriptors
                + "\"/></Engine></Service></Server>").getParent().getParent();
        write("tomcat9/bin/catalina.sh", "");
        Path target = fakeTomcat("tomcat11", "11.0.29");
        List<String> before = snapshot(descriptors);
        for (String mode : new String[] {"auto", "skip"}) {
            Path output = temp.resolve("migrated-" + mode);
            String[] options = {"--source", home.toString(), "--source-version", "9.0.85", "--target-home",
                target.toString(), "--vendor-apps", mode, "--output", output.toString()};
            int planned = run(with("analyze", options));
            List<String> plan = findings();
            assertEquals(planned, run(with("migrate", options)), mode);
            assertEquals(plan, findings(), mode);
            assertEquals(before, snapshot(descriptors), "the old descriptors are not touched");
            String serverXml = Files.readString(output.resolve("conf/server.xml"));
            assertTrue(serverXml.contains("xmlBase=\"conf/xmlbase-Catalina-localhost\""), serverXml);
            Path copy = output.resolve("conf/xmlbase-Catalina-localhost/otdsws.xml");
            if (mode.equals("auto")) {
                assertTrue(Files.readString(copy).contains(output.resolve("external-apps/otdsws").toString()),
                        "the copy points to the converted application");
            } else {
                assertFalse(Files.exists(copy), "nothing deploys the old application");
                assertTrue(Files.isRegularFile(copy.resolveSibling("otdsws.xml.disabled")));
            }
        }
    }

    @Test
    void aRelativeXmlBaseOutsideConfIsCarriedOver() throws IOException {
        Path ext = write("ext/shop/index.jsp", JAVAX_JSP).getParent();
        Path home = write("tomcat9/conf/server.xml", "<Server><Service name=\"Catalina\"><Engine name=\"Catalina\" "
                + "defaultHost=\"localhost\"><Host name=\"localhost\" appBase=\"webapps\" xmlBase=\"descriptors\"/>"
                + "</Engine></Service></Server>").getParent().getParent();
        write("tomcat9/bin/catalina.sh", "");
        write("tomcat9/descriptors/shop.xml", "<Context docBase=\"" + ext + "\"/>");
        Path output = temp.resolve("migrated");
        String[] options = {"--source", home.toString(), "--source-version", "9.0.85", "--target-home",
            fakeTomcat("tomcat11", "11.0.29").toString(), "--output", output.toString()};
        int planned = run(with("analyze", options));
        List<String> plan = findings();
        assertEquals(planned, run(with("migrate", options)));
        assertEquals(plan, findings());
        assertTrue(Files.readString(output.resolve("conf/server.xml")).contains("xmlBase=\"descriptors\""));
        assertTrue(Files.readString(output.resolve("descriptors/shop.xml"))
                .contains(output.resolve("external-apps/shop").toString()));
    }

    @Test
    void appsSkipLeavesNoDescriptorActive() throws IOException {
        Path otds = write("opentext/otds/otdsws/index.jsp", JAVAX_JSP).getParent();
        Path home = write("tomcat9/conf/server.xml", SERVER_XML).getParent().getParent();
        write("tomcat9/bin/catalina.sh", "");
        write("tomcat9/conf/Catalina/localhost/otdsws.xml", "<Context docBase=\"" + otds + "\"/>");
        javaxApp("tomcat9/webapps/shop");
        write("tomcat9/conf/Catalina/localhost/shop.xml", "<Context reloadable=\"true\"/>");
        Path output = temp.resolve("migrated");
        String[] options = {"--source", home.toString(), "--source-version", "9.0.85", "--target-home",
            fakeTomcat("tomcat11", "11.0.29").toString(), "--no-vendor-checks", "--apps", "skip", "--output",
            output.toString()};
        int planned = run(with("analyze", options));
        List<String> plan = findings();
        assertEquals(planned, run(with("migrate", options)));
        assertEquals(plan, findings());
        for (String name : new String[] {"otdsws", "shop"}) {
            assertFalse(Files.exists(output.resolve("conf/Catalina/localhost/" + name + ".xml")), name);
            assertTrue(Files.isRegularFile(output.resolve("conf/Catalina/localhost/" + name + ".xml.disabled")));
        }
        assertFalse(Files.exists(output.resolve("webapps/shop")));
        assertFalse(Files.exists(output.resolve("external-apps")));

        // staged in the legacy app base of a Tomcat 10.1
        Path home101 = write("tomcat101/bin/catalina.sh", "").getParent().getParent();
        Path base = write("base/conf/server.xml", SERVER_XML).getParent().getParent();
        javaxApp("base/webapps-javaee/staged");
        write("base/conf/Catalina/localhost/staged.xml", "<Context reloadable=\"true\"/>");
        Path out101 = temp.resolve("migrated101");
        String[] staged = {"--source", home101.toString(), "--source-base", base.toString(), "--source-version",
            "10.1.20", "--target-home", temp.resolve("tomcat11").toString(), "--apps", "skip", "--output",
            out101.toString()};
        planned = run(with("analyze", staged));
        plan = findings();
        assertEquals(planned, run(with("migrate", staged)));
        assertEquals(plan, findings());
        assertFalse(Files.exists(out101.resolve("webapps-javaee/staged")));
        assertFalse(Files.exists(out101.resolve("conf/Catalina/localhost/staged.xml")));
        assertTrue(Files.isRegularFile(out101.resolve("conf/Catalina/localhost/staged.xml.disabled")));
    }

    @Test
    void javaxReferencesOnlyInConfigurationAreConverted() throws IOException {
        // in the app base of a Tomcat 9
        Path home9 = write("tomcat9/conf/server.xml", SERVER_XML).getParent().getParent();
        write("tomcat9/bin/catalina.sh", "");
        write("tomcat9/webapps/shop/WEB-INF/classes/app.properties", "filter=javax.servlet.Filter\n");
        Path target = fakeTomcat("tomcat11", "11.0.29");
        Path out9 = temp.resolve("from9");
        assertEquals(0, run("migrate", "--source", home9.toString(), "--source-version", "9.0.85", "--target-home",
                target.toString(), "--output", out9.toString()));
        assertEquals("filter=jakarta.servlet.Filter\n",
                Files.readString(out9.resolve("webapps/shop/WEB-INF/classes/app.properties")));
        // staged in the legacy app base of a Tomcat 10.1, with explicit conversion
        Path home = write("tomcat101/bin/catalina.sh", "").getParent().getParent();
        Path base = write("base/conf/server.xml", SERVER_XML).getParent().getParent();
        write("base/webapps-javaee/shop/WEB-INF/classes/app.properties", "filter=javax.servlet.Filter\n");
        write("base/webapps-javaee/cws/WEB-INF/classes/app.properties", "filter=javax.servlet.Filter\n");
        write("base/webapps-javaee/plain/index.html", "nothing to convert");
        for (String option : new String[] {"--apps", "--vendor-apps"}) {
            Path output = temp.resolve("from101" + option);
            String[] options = {"--source", home.toString(), "--source-base", base.toString(), "--source-version",
                "10.1.20", "--target-home", target.toString(), option, "convert", "--output", output.toString()};
            int planned = run(with("analyze", options));
            List<String> plan = findings();
            assertEquals(planned, run(with("migrate", options)), option);
            assertEquals(plan, findings(), option);
            assertEquals("filter=jakarta.servlet.Filter\n",
                    Files.readString(output.resolve("webapps/cws/WEB-INF/classes/app.properties")), option);
            assertFalse(Files.exists(output.resolve("webapps-javaee/cws")), option);
            if (option.equals("--apps")) {
                assertEquals("filter=jakarta.servlet.Filter\n",
                        Files.readString(output.resolve("webapps/shop/WEB-INF/classes/app.properties")));
                assertTrue(Files.isRegularFile(output.resolve("webapps/plain/index.html")), "placed as well");
                assertFalse(Files.exists(output.resolve("webapps-javaee")), "nothing left for Tomcat to convert");
            } else {
                // --vendor-apps applies to OpenText applications only: these stay staged
                assertTrue(Files.isDirectory(output.resolve("webapps-javaee/shop")));
            }
        }
    }

    @Test
    void homeScriptsOfASharedHomeGoToTheNewBase() throws IOException {
        Path home = write("tomcat9/bin/setenv.sh", "CATALINA_OPTS=\"-Xmx512m\"\n").getParent().getParent();
        write("tomcat9/bin/catalina.sh", "");
        Path base = write("base/conf/server.xml", SERVER_XML).getParent().getParent();
        Path target = fakeTomcat("tomcat11", "11.0.29");
        List<String> before = snapshot(target);
        Path output = temp.resolve("migrated");
        assertEquals(0, run("migrate", "--source", home.toString(), "--source-base", base.toString(),
                "--source-version", "9.0.85", "--target-home", target.toString(), "--output", output.toString()));
        assertEquals(before, snapshot(target));
        assertTrue(Files.readString(output.resolve("bin/setenv.sh")).contains("-Xmx512m"));
    }

    @Test
    void dryRunReadsBundledApplicationsFromALocalDistribution() throws IOException {
        Path home = write("tomcat9/bin/catalina.sh", "").getParent().getParent();
        write("tomcat9/conf/server.xml", SERVER_XML);
        write("tomcat9/webapps/shop/index.html", "shop");
        Path dist = temp.resolve("apache-tomcat-11.0.29.zip");
        try (OutputStream os = Files.newOutputStream(dist); ZipOutputStream z = new ZipOutputStream(os)) {
            z.putNextEntry(new ZipEntry("apache-tomcat-11.0.29/bin/catalina.sh"));
            z.closeEntry();
            z.putNextEntry(new ZipEntry("apache-tomcat-11.0.29/webapps/ROOT/index.html"));
            z.write("stock".getBytes(StandardCharsets.UTF_8));
            z.closeEntry();
            z.putNextEntry(new ZipEntry("apache-tomcat-11.0.29/webapps/docs/"));
            z.closeEntry();
            z.putNextEntry(new ZipEntry("apache-tomcat-11.0.29/lib/catalina.jar"));
            z.write(Files.readAllBytes(fakeTomcat("tomcat11", "11.0.29").resolve("lib/catalina.jar")));
            z.closeEntry();
        }
        Path output = temp.resolve("migrated");
        String[] options = {"--source", home.toString(), "--source-version", "9.0.85", "--target-dist",
            dist.toString(), "--output", output.toString()};
        int planned = run(with("analyze", options));
        List<String> plan = findings();
        assertTrue(plan.contains("C141 INFO true \"webapps/ROOT\""), plan.toString());
        assertTrue(plan.contains("C141 INFO true \"webapps/docs\""), "an empty directory counts: " + plan);
        assertFalse(plan.toString().contains("webapps/examples"), "the trimmed distribution has none: " + plan);
        assertEquals(planned, run(with("migrate", options)));
        assertEquals(plan, findings());
    }

    @Test
    void containerDryRunAnalyzesTheCopiedFiles() throws IOException {
        write("context/server.xml", "<Server><Service name=\"Catalina\"><Connector port=\"8080\" "
                + "protocol=\"org.apache.coyote.http11.Http11AprProtocol\"/></Service></Server>");
        write("context/shop/WEB-INF/web.xml", FAILED_REQUEST_FILTER);
        javaxApp("context/shop");
        Path dockerfile = write("context/Dockerfile", "FROM tomcat:9.0.85\n"
                + "COPY server.xml /usr/local/tomcat/conf/server.xml\n"
                + "COPY shop /usr/local/tomcat/webapps/shop\n");
        Path output = temp.resolve("output");
        String[] options = {"--dockerfile", dockerfile.toString(), "--output", output.toString(), "--target",
            "11.0.29"};
        int planned = run(with("container", with("--dry-run", options)));
        List<String> plan = findings();
        assertFalse(Files.exists(output));
        assertTrue(plan.contains("C101 WARNING true \"Dockerfile (server.xml)\""), plan.toString());
        assertTrue(plan.contains("C134 WARNING true \"shop!/WEB-INF/web.xml\""), plan.toString());
        assertTrue(plan.contains("A401 INFO true \"shop\""), plan.toString());
        assertEquals(planned, run(with("container", options)));
        assertEquals(plan, findings());
    }

    @Test
    void convertDryRunAsksTheMigrationToolAboutTextFiles() throws IOException {
        Path app = write("app/WEB-INF/classes/app.properties", "filter=javax.servlet.Filter\n").getParent()
                .getParent().getParent();
        Path output = temp.resolve("converted");
        String[] options = {"--in", app.toString(), "--out", output.toString(), "--target", "11.0.29"};
        assertEquals(0, run(with("convert", with("--dry-run", options))));
        assertTrue(Files.readString(temp.resolve("report/migration-report.json"))
                .contains("\"action\": \"would be converted to jakarta\""));
        assertFalse(Files.exists(output));
        assertEquals(0, run(with("convert", options)));
        assertTrue(Files.readString(temp.resolve("report/migration-report.json"))
                .contains("\"action\": \"converted to jakarta\""));
        assertEquals("filter=jakarta.servlet.Filter\n", Files.readString(output.resolve("WEB-INF/classes/app.properties")));
    }

    @Test
    void springBootDryRunPlansTheReplacementTheMigrationMakes() throws IOException {
        Path jar = temp.resolve("orders.jar");
        try (OutputStream os = Files.newOutputStream(jar); ZipOutputStream z = new ZipOutputStream(os)) {
            for (String n : new String[] {"BOOT-INF/lib/tomcat-embed-core-10.1.20.jar",
                "BOOT-INF/lib/spring-boot-3.2.4.jar", "BOOT-INF/classpath.idx"}) {
                z.putNextEntry(new ZipEntry(n));
                z.write(n.endsWith(".idx") ? "- \"BOOT-INF/lib/tomcat-embed-core-10.1.20.jar\"\n"
                        .getBytes(StandardCharsets.UTF_8) : new byte[] {1});
                z.closeEntry();
            }
        }
        Path embed = Files.createDirectories(temp.resolve("embed"));
        try (ZipOutputStream zip = new ZipOutputStream(Files.newOutputStream(
                embed.resolve("tomcat-embed-core-10.1.34.jar")))) {
            zip.putNextEntry(new ZipEntry("META-INF/MANIFEST.MF"));
            zip.write("Manifest-Version: 1.0\n\n".getBytes(StandardCharsets.UTF_8));
            zip.closeEntry();
        }
        Path output = temp.resolve("patched.jar");
        String[] options = {"--jar", jar.toString(), "--target", "10.1.34", "--embed-jars-dir", embed.toString(),
            "--output", output.toString()};
        assertEquals(0, run(with("springboot", with("--dry-run", options))));
        List<String> plan = findings();
        assertFalse(Files.exists(output));
        assertTrue(plan.contains("A413 WARNING true \"orders.jar\""), plan.toString());
        assertEquals(0, run(with("springboot", options)));
        assertEquals(plan, findings());

        Files.delete(embed.resolve("tomcat-embed-core-10.1.34.jar"));
        assertEquals(1, run(with("springboot", with("--dry-run", options))), "fails where the migration would");
    }

    @Test
    @EnabledOnOs({OS.LINUX, OS.MAC})
    void forcedProjectCopiesRefuseLinksIntoTheProject() throws IOException {
        Path project = write("shop/pom.xml", "<project/>").getParent();
        Path source = write("shop/src/Filter.java", "import javax.servlet.Filter;\n");
        Path elsewhere = Files.createDirectories(project.resolve("elsewhere"));
        Path copy = Files.createDirectories(temp.resolve("copy"));
        Files.createSymbolicLink(copy.resolve("src"), elsewhere);
        List<String> before = snapshot(project);
        assertEquals(64, run("source", "--project", project.toString(), "--output", copy.toString(), "--force"));
        assertEquals(before, snapshot(project));
        Files.delete(copy.resolve("src"));
        Files.createLink(copy.resolve("pom.xml"), project.resolve("pom.xml"));
        assertEquals(64, run("source", "--project", project.toString(), "--output", copy.toString(), "--force"));
        assertEquals(before, snapshot(project));
        assertEquals("import javax.servlet.Filter;\n", Files.readString(source));
    }

    @Test
    void convertPreviewScansWithoutCreatingAnOutput() throws IOException {
        Path app = write("app/index.html", "hello").getParent();
        Path output = temp.resolve("converted");
        assertEquals(0, run("convert", "--in", app.toString(), "--out", output.toString(), "--dry-run"));
        assertFalse(Files.exists(output));
        assertTrue(Files.readString(temp.resolve("report/migration-report.json")).contains("\"dryRun\": true"));
    }

    @Test
    void forcedProjectCopiesRejectOverlappingTreesAndAllowSiblings() throws IOException {
        String original = "import javax.servlet.Filter;\n";
        Path source = write("projects/shop/Filter.java", original);
        Path project = source.getParent();
        for (Path output : List.of(project, project.getParent(), project.resolve("new/copy"))) {
            assertEquals(64, run("source", "--project", project.toString(), "--output", output.toString(), "--force"));
        }
        assertFalse(Files.exists(project.resolve("new")));
        Path copy = project.resolveSibling("shop-new");
        assertEquals(0, run("source", "--project", project.toString(), "--output", copy.toString()));
        assertEquals("import jakarta.servlet.Filter;\n", Files.readString(copy.resolve("Filter.java")));
        assertEquals(original, Files.readString(source));
    }

    @Test
    @EnabledOnOs({OS.LINUX, OS.MAC})
    void resolvesSymlinksInParentsOfNewOutputs() throws IOException {
        Path project = Files.createDirectory(temp.resolve("project"));
        Path alias = Files.createSymbolicLink(temp.resolve("linked-project"), project);
        assertEquals(64, run("source", "--project", project.toString(), "--output",
                alias.resolve("new/copy").toString()));
        assertFalse(Files.exists(project.resolve("new")));
    }

    @Test
    @EnabledOnOs({OS.LINUX, OS.MAC})
    void archiveCommandsRejectHardLinksToTheInput() throws IOException {
        Path jar = temp.resolve("app.jar");
        Path library = temp.resolve("tomcat-embed-core-10.1.20.jar");
        try (ZipOutputStream zip = new ZipOutputStream(Files.newOutputStream(library))) {
            zip.putNextEntry(new ZipEntry("META-INF/"));
            zip.closeEntry();
        }
        try (ZipOutputStream zip = new ZipOutputStream(Files.newOutputStream(jar))) {
            zip.putNextEntry(new ZipEntry("BOOT-INF/lib/" + library.getFileName()));
            Files.copy(library, zip);
            zip.closeEntry();
        }
        byte[] before = Files.readAllBytes(jar);
        Path alias = Files.createLink(temp.resolve("output.jar"), jar);
        assertEquals(64, run("springboot", "--jar", jar.toString(), "--output", alias.toString(),
                "--target", "10.1.34"));
        assertEquals(64, run("convert", "--in", jar.toString(), "--out", alias.toString()));
        assertArrayEquals(before, Files.readAllBytes(jar));
    }

    @Test
    void generatedSplitHomeCannotOverwriteTheSourceHome() throws IOException {
        Path home = write("next-home/bin/catalina.sh", "").getParent().getParent();
        Path base = write("base/conf/server.xml", "<Server/>").getParent().getParent();
        assertEquals(64, run("migrate", "--source", home.toString(), "--source-base", base.toString(), "--target",
                "10.1.34", "--source-version", "9.0.85", "--output", temp.resolve("next").toString(), "--force"));
        assertFalse(Files.exists(temp.resolve("next")));
    }

    @Test
    void dockerMigratesOnlyLocalCopiesIncludingExplodedApplications() throws IOException {
        String server = "<Server><Service name=\"Catalina\"><Connector port=\"8080\" "
                + "protocol=\"org.apache.coyote.http11.Http11AprProtocol\"/></Service></Server>";
        write("context/staged.xml", server);
        Path local = write("context/local.xml", server);
        write("context/shop/index.html", "hello");
        Path dockerfile = write("context/Dockerfile", "FROM scratch AS build\nFROM tomcat:9.0.85\n"
                + "COPY --from=build staged.xml /usr/local/tomcat/conf/server.xml\n"
                + "COPY /local.xml /usr/local/tomcat/conf/server.xml\n"
                + "COPY shop /usr/local/tomcat/webapps/shop\n");
        Path output = temp.resolve("output");
        assertEquals(0, run("container", "--dockerfile", dockerfile.toString(), "--output", output.toString()));
        assertEquals(server, Files.readString(output.resolve("docker/staged.xml")));
        assertFalse(Files.readString(output.resolve("docker/local.xml")).contains("Http11AprProtocol"));
        assertEquals(server, Files.readString(local));
        assertEquals("hello", Files.readString(output.resolve("docker/shop/index.html")));
    }
}
