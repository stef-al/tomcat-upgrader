package io.github.tomcatupgrader.cli;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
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
