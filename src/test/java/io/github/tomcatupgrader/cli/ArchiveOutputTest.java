package io.github.tomcatupgrader.cli;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;
import java.util.zip.ZipOutputStream;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledOnOs;
import org.junit.jupiter.api.condition.OS;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

class ArchiveOutputTest {
    private static final String OLD = "tomcat-embed-core-10.1.20.jar";
    private static final String NEW = "tomcat-embed-core-10.1.34.jar";
    private static final String POM = "META-INF/maven/org.apache.tomcat.embed/tomcat-embed-core/pom.properties";

    @TempDir Path temp;

    private Path zip(String name, Map<String, String> entries) throws IOException {
        Path file = temp.resolve(name);
        Files.createDirectories(file.getParent());
        try (ZipOutputStream zip = new ZipOutputStream(Files.newOutputStream(file))) {
            for (Map.Entry<String, String> entry : entries.entrySet()) {
                zip.putNextEntry(new ZipEntry(entry.getKey()));
                zip.write(entry.getValue().getBytes(StandardCharsets.UTF_8));
                zip.closeEntry();
            }
        }
        return file;
    }

    private Path application() throws IOException {
        return zip("orders.war", Map.of("WEB-INF/lib-provided/" + OLD, "previous",
                "WEB-INF/web.xml", "<web-app/>"));
    }

    private Path replacement() throws IOException {
        return zip("embed/" + NEW, Map.of(POM, "artifactId=tomcat-embed-core\nversion=10.1.34\n"));
    }

    private int run(String command, Path in, Path out, boolean dry, Path report) {
        List<String> args = new ArrayList<>(List.of(command, "--offline", "--quiet", "--report-dir", report.toString(),
                "--output", out.toString(), "--target", "10.1.34"));
        if (command.equals("springboot")) {
            args.addAll(List.of("--jar", in.toString(), "--embed-jars-dir", temp.resolve("embed").toString()));
        } else {
            args.addAll(List.of("--in", in.toString()));
        }
        if (dry) {
            args.add("--dry-run");
        }
        return Main.run(args.toArray(new String[0]));
    }

    @ParameterizedTest
    @ValueSource(strings = {"convert", "springboot"})
    void previewAndWriteRejectTheSameConflicts(String command) throws IOException {
        Path in = application();
        replacement();
        byte[] before = Files.readAllBytes(in);
        Path dir = Files.createDirectory(temp.resolve("directory"));
        Path blocked = Files.writeString(temp.resolve("file"), "not a directory");
        for (boolean dry : List.of(true, false)) {
            assertEquals(64, run(command, in, in, dry, temp.resolve("report")));
            assertEquals(1, run(command, in, dir, dry, temp.resolve("report")));
            assertEquals(1, run(command, in, blocked.resolve("orders.war"), dry, temp.resolve("report")));
            assertArrayEquals(before, Files.readAllBytes(in));
        }
    }

    @ParameterizedTest
    @ValueSource(strings = {"convert", "springboot"})
    void aFailedReportNeverPublishesTheArchive(String command) throws IOException {
        Path in = application();
        replacement();
        Path dir = Files.createDirectory(temp.resolve("dest"));
        Path output = dir.resolve("orders.war");
        Path blocked = Files.writeString(temp.resolve("blocked"), "a file");
        assertEquals(1, run(command, in, output, false, blocked));
        assertFalse(Files.exists(output));
        Files.writeString(output, "previous result");
        assertEquals(1, run(command, in, output, false, blocked));
        assertEquals("previous result", Files.readString(output));
        try (java.util.stream.Stream<Path> files = Files.list(dir)) {
            assertEquals(1, files.count(), "temporary output removed");
        }
        assertEquals(0, run(command, in, output, false, temp.resolve("report")));
        try (ZipFile zip = new ZipFile(output.toFile())) {
            assertNotNull(zip.getEntry("WEB-INF/web.xml"));
        }
    }

    @ParameterizedTest
    @ValueSource(strings = {"convert", "springboot"})
    void reportCannotOverwriteAnArchive(String command) throws IOException {
        Path in = application();
        replacement();
        Path report = temp.resolve("report");
        Path conflict = Files.createDirectories(report).resolve("migration-report.json");
        for (boolean dry : List.of(true, false)) {
            assertEquals(64, run(command, in, conflict, dry, report));
            assertFalse(Files.exists(conflict));
            assertEquals(64, run(command, in, conflict, dry, conflict));
            assertFalse(Files.exists(conflict));
            assertEquals(64, run(command, in, conflict.resolve("orders.war"), dry, report));
            assertFalse(Files.exists(conflict));
        }
    }

    @Test
    @EnabledOnOs({OS.LINUX, OS.MAC})
    void reportsCannotWriteThroughAliasesOfTheArchivesOrReplacementLibraries() throws IOException {
        Path in = application();
        Path library = replacement();
        Path out = temp.resolve("patched.war");
        Path report = Files.createDirectory(temp.resolve("reports"));
        Path file = report.resolve("migration-report.json");
        for (Path input : List.of(in, library)) {
            byte[] before = Files.readAllBytes(input);
            Files.createLink(file, input);
            for (boolean dry : List.of(true, false)) {
                assertEquals(64, run("springboot", in, out, dry, report));
                assertArrayEquals(before, Files.readAllBytes(input));
                assertFalse(Files.exists(report.resolve("migration-report.md")));
            }
            Files.delete(file);
        }
        Files.createSymbolicLink(file, out);
        assertEquals(64, run("convert", in, out, true, report));
        assertFalse(Files.exists(out));
    }

    @Test
    void replacementLibrariesAreInputsToo() throws IOException {
        Path in = application();
        Path library = replacement();
        byte[] before = Files.readAllBytes(library);
        for (boolean dry : List.of(true, false)) {
            assertEquals(64, run("springboot", in, library, dry, temp.resolve("report")));
            assertArrayEquals(before, Files.readAllBytes(library));
        }
    }

    @Test
    void unusableReplacementsAndDuplicateModulesAreRejectedBeforeWriting() throws IOException {
        Path in = application();
        Path library = replacement();
        Path output = Files.writeString(temp.resolve("output.war"), "previous result");
        for (boolean dry : List.of(true, false)) {
            Files.writeString(library, "incomplete download");
            assertEquals(1, run("springboot", in, output, dry, temp.resolve("report")));
            zip("embed/" + NEW, Map.of(POM, "version=10.1.21\n"));
            assertEquals(1, run("springboot", in, output, dry, temp.resolve("report")));
            zip("embed/" + NEW, Map.of("META-INF/MANIFEST.MF", "Manifest-Version: 1.0\n"
                    + "Bundle-Name: tomcat-embed-core\nImplementation-Version: 10.1.20\n\n"));
            assertEquals(1, run("springboot", in, output, dry, temp.resolve("report")));
            replacement();
            Path duplicate = zip("duplicate.jar", Map.of("BOOT-INF/lib/" + OLD, "first",
                    "BOOT-INF/lib/tomcat-embed-core-10.1.21.jar", "second"));
            assertEquals(1, run("springboot", duplicate, output, dry, temp.resolve("report")));
            Path newer = zip("mixed.jar", Map.of("BOOT-INF/lib/" + OLD, "core",
                    "BOOT-INF/lib/tomcat-embed-el-10.1.50.jar", "newer"));
            zip("embed/tomcat-embed-el-10.1.34.jar", Map.of("sample", "older"));
            assertEquals(1, run("springboot", newer, output, dry, temp.resolve("report")));
            assertEquals("previous result", Files.readString(output));
        }
    }

    @Test
    void recognizesThePublishedElBundleNameButRejectsTheWrongModule() throws IOException {
        String base = "BOOT-INF/lib/";
        Path in = zip("web.jar", Map.of(base + OLD, "core", base + "tomcat-embed-el-10.1.20.jar", "el"));
        replacement();
        Path out = temp.resolve("web-patched.jar");
        String file = "embed/tomcat-embed-el-10.1.34.jar";
        String manifest = "Manifest-Version: 1.0\nImplementation-Version: 10.1.34\nBundle-Name: ";
        for (boolean dry : List.of(true, false)) {
            zip(file, Map.of("META-INF/MANIFEST.MF", manifest + "tomcat-embed-jasper\n\n"));
            assertEquals(1, run("springboot", in, out, dry, temp.resolve("report")));
            zip(file, Map.of("META-INF/MANIFEST.MF", manifest + "tomcat-embed-jasper-el\n\n"));
            assertEquals(0, run("springboot", in, out, dry, temp.resolve("report")));
            assertEquals(!dry, Files.isRegularFile(out));
        }
    }

    @Test
    void warUsesManifestIndexesAndStoresNestedJars() throws IOException {
        String lib = "WEB-INF/lib-provided/";
        String index = "custom/classpath.idx";
        String layer = "custom/layers.idx";
        String other = "WEB-INF/lib/other.jar";
        String manifest = "Manifest-Version: 1.0\r\nSpring-Boot-Classpath-Index: custom/class\r\n path.idx\r\n"
                + "Spring-Boot-Layers-Index: " + layer + "\r\n\r\n";
        Path in = zip("orders.war", Map.of("META-INF/MANIFEST.MF", manifest, lib + OLD, "old",
                index, lib + OLD, layer, lib + OLD, other, "unchanged"));
        Path replacement = replacement();
        Path out = temp.resolve("patched.war");
        assertEquals(0, run("springboot", in, out, false, temp.resolve("report")));
        try (ZipFile zip = new ZipFile(out.toFile())) {
            for (String name : List.of(index, layer)) {
                assertEquals(lib + NEW, new String(zip.getInputStream(zip.getEntry(name)).readAllBytes(),
                        StandardCharsets.UTF_8));
            }
            assertEquals(ZipEntry.STORED, zip.getEntry(lib + NEW).getMethod());
            assertEquals(ZipEntry.STORED, zip.getEntry(other).getMethod());
            assertArrayEquals(Files.readAllBytes(replacement), zip.getInputStream(zip.getEntry(lib + NEW)).readAllBytes());
            assertArrayEquals("unchanged".getBytes(StandardCharsets.UTF_8),
                    zip.getInputStream(zip.getEntry(other)).readAllBytes());
        }
    }
}
