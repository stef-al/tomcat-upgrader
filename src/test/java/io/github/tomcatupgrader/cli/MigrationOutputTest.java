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
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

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
