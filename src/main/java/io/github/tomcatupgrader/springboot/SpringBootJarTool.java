package io.github.tomcatupgrader.springboot;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Enumeration;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.zip.CRC32;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;
import java.util.zip.ZipOutputStream;

import io.github.tomcatupgrader.apps.Libraries;
import io.github.tomcatupgrader.core.Finding.Severity;
import io.github.tomcatupgrader.core.MigrationContext;
import io.github.tomcatupgrader.core.TomcatVersion;
import io.github.tomcatupgrader.rules.Rules;
import io.github.tomcatupgrader.util.FileUtil;
import io.github.tomcatupgrader.util.Log;

/**
 * The {@code springboot} command for executable Spring Boot jars/wars. It reports which Tomcat the application embeds
 * and what upgrading needs. Within the same Tomcat line (for example a Spring Boot 3 app on 10.1.20 that needs 10.1.62
 * for a security fix) it can replace the embedded Tomcat jars without rebuilding.
 */
public final class SpringBootJarTool {

    private static final Pattern EMBED = Pattern.compile("^(BOOT-INF/lib/|WEB-INF/lib-provided/|WEB-INF/lib/)"
            + "(tomcat-embed-[a-z]+)-(\\d+\\.\\d+\\.\\d+(?:-M\\d+)?)\\.jar$");
    private static final Pattern SB = Pattern.compile("^(?:BOOT-INF/lib/|WEB-INF/lib(?:-provided)?/)spring-boot-"
            + "(\\d+\\.\\d+\\.\\d+[\\w.-]*)\\.jar$");

    private final MigrationContext ctx;

    public SpringBootJarTool(MigrationContext ctx) {
        this.ctx = ctx;
    }

    /** Facts about an executable archive. */
    public static final class Info {
        public String springBoot;
        public String embeddedTomcat;
        public final Map<String, String> embedJars = new LinkedHashMap<>();
    }

    public Info inspect(Path jar) throws IOException {
        Info info = new Info();
        try (ZipFile z = new ZipFile(jar.toFile())) {
            Enumeration<? extends ZipEntry> en = z.entries();
            while (en.hasMoreElements()) {
                String n = en.nextElement().getName();
                Matcher m = EMBED.matcher(n);
                if (m.matches()) {
                    info.embedJars.put(n, m.group(2));
                    if (m.group(2).equals("tomcat-embed-core")) {
                        info.embeddedTomcat = m.group(3);
                    }
                }
                Matcher s = SB.matcher(n);
                if (s.matches()) {
                    info.springBoot = s.group(1);
                }
            }
            ZipEntry mf = z.getEntry("META-INF/MANIFEST.MF");
            if (info.springBoot == null && mf != null) {
                try (InputStream in = z.getInputStream(mf)) {
                    Matcher m = Pattern.compile("Spring-Boot-Version: (\\S+)").matcher(new String(in.readAllBytes(),
                            StandardCharsets.UTF_8));
                    if (m.find()) {
                        info.springBoot = m.group(1);
                    }
                }
            }
        }
        return info;
    }

    /** Analyzes and, when possible and requested, patches the embedded Tomcat. */
    public void run(Path jar, Path out) throws IOException {
        Info info = inspect(jar);
        String label = FileUtil.fileName(jar);
        ctx.report.meta("Spring Boot", info.springBoot == null ? "not detected" : info.springBoot);
        ctx.report.meta("Embedded Tomcat", info.embeddedTomcat == null ? "none" : info.embeddedTomcat);
        if (info.embeddedTomcat == null) {
            ctx.add(Rules.APP_SPRING_BOOT.finding(Severity.WARNING).file(label).message("No embedded Tomcat found; if "
                    + "this is a WAR for an external Tomcat use the scan/convert commands").build());
            return;
        }
        TomcatVersion embedded = TomcatVersion.parse(info.embeddedTomcat);
        TomcatVersion target = ctx.targetVersion;
        if (embedded.line().equals(target.line()) && embedded.compareTo(target) < 0) {
            io.github.tomcatupgrader.security.SecurityFindings.report(ctx, embedded, target, label);
        } else if (embedded.compareTo(target) >= 0) {
            io.github.tomcatupgrader.security.SecurityFindings.report(ctx, embedded, embedded, label);
        }
        String sbLine = Libraries.tomcatLineForSpringBoot(info.springBoot);
        if (!embedded.line().equals(target.line())) {
            ctx.add(Rules.APP_SPRING_BOOT.finding(Severity.ERROR).file(label).message("Embedded Tomcat " + embedded
                    + " (Spring Boot " + info.springBoot + ") cannot be swapped for Tomcat " + target.line()
                    + " in the binary: Spring Boot " + Libraries.springBootForTomcat(target.line()) + " is needed. "
                    + "Upgrade the project with: tomcat-upgrader source --project <dir> --target " + target.line()
                    + " --engine openrewrite").build());
            return;
        }
        if (embedded.compareTo(target) >= 0) {
            ctx.add(Rules.APP_SPRING_BOOT.finding(Severity.INFO).file(label).message("Embedded Tomcat " + embedded
                    + " is already at or above " + target).build());
            return;
        }
        if (sbLine != null && !sbLine.equals(target.line())) {
            ctx.add(Rules.APP_SPRING_BOOT.finding(Severity.WARNING).file(label).message("Spring Boot " + info.springBoot
                    + " normally embeds Tomcat " + sbLine).build());
        }
        if (out == null || ctx.options.dryRun) {
            ctx.add(Rules.APP_SPRING_BOOT.finding(Severity.INFO).file(label).message("Embedded Tomcat " + embedded
                    + " can be patched to " + target + " (same line); pass --output to write a patched copy").build());
            return;
        }
        Map<String, byte[]> replacements = new LinkedHashMap<>();
        List<String> renamed = new ArrayList<>();
        for (Map.Entry<String, String> e : info.embedJars.entrySet()) {
            byte[] data = embedJar(e.getValue(), target.toString());
            String newName = e.getKey().replaceAll("-\\d+\\.\\d+\\.\\d+(?:-M\\d+)?\\.jar$", "-" + target + ".jar");
            replacements.put(e.getKey() + "\u0000" + newName, data);
            renamed.add(FileUtil.fileName(java.nio.file.Paths.get(e.getKey())) + " -> " + FileUtil.fileName(
                    java.nio.file.Paths.get(newName)));
        }
        rewrite(jar, out, replacements, embedded.toString(), target.toString());
        ctx.add(Rules.APP_SPRING_BOOT.finding(Severity.WARNING).file(label).fixed(true).message("Replaced the embedded "
                + "Tomcat " + embedded + " with " + target + " in " + out + "; run the application's tests - Spring "
                + "Boot " + info.springBoot + " was built against " + embedded).detail(String.join("\n", renamed))
                .build());
    }

    private byte[] embedJar(String artifact, String version) throws IOException {
        String name = artifact + "-" + version + ".jar";
        if (ctx.options.embedJarsDir != null) {
            Path p = ctx.options.embedJarsDir.resolve(name);
            if (Files.isRegularFile(p)) {
                return Files.readAllBytes(p);
            }
            throw new IOException(name + " not found in " + ctx.options.embedJarsDir);
        }
        if (ctx.options.offline) {
            throw new IOException("Offline: pass --embed-jars-dir with " + name);
        }
        String base = "https://repo.maven.apache.org/maven2/org/apache/tomcat/embed/" + artifact + "/" + version + "/";
        HttpClient http = HttpClient.newBuilder().followRedirects(HttpClient.Redirect.NORMAL)
                .connectTimeout(Duration.ofSeconds(20)).build();
        try {
            Log.info("Downloading %s", base + name);
            HttpResponse<byte[]> jar = http.send(HttpRequest.newBuilder(URI.create(base + name)).build(),
                    HttpResponse.BodyHandlers.ofByteArray());
            HttpResponse<String> sha = http.send(HttpRequest.newBuilder(URI.create(base + name + ".sha1")).build(),
                    HttpResponse.BodyHandlers.ofString());
            if (jar.statusCode() != 200 || sha.statusCode() != 200) {
                throw new IOException("Download of " + name + " failed (HTTP " + jar.statusCode() + ")");
            }
            String expected = sha.body().trim().split("\\s+")[0];
            MessageDigest md = MessageDigest.getInstance("SHA-1");
            StringBuilder hex = new StringBuilder();
            for (byte b : md.digest(jar.body())) {
                hex.append(String.format("%02x", b));
            }
            if (!hex.toString().equalsIgnoreCase(expected)) {
                throw new IOException("Checksum mismatch for " + name);
            }
            return jar.body();
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IOException(e);
        } catch (java.security.NoSuchAlgorithmException e) {
            throw new IOException(e);
        }
    }

    /**
     * Copies the archive replacing nested jars. Keys of {@code replacements} are "oldName\0newName". Nested jars are
     * written STORED as Spring Boot's loader requires; classpath.idx and layers.idx are updated.
     */
    static void rewrite(Path in, Path out, Map<String, byte[]> replacements, String oldVersion, String newVersion)
            throws IOException {
        Map<String, String> renames = new LinkedHashMap<>();
        Map<String, byte[]> data = new LinkedHashMap<>();
        for (Map.Entry<String, byte[]> e : replacements.entrySet()) {
            String[] k = e.getKey().split("\u0000");
            renames.put(k[0], k[1]);
            data.put(k[0], e.getValue());
        }
        Files.createDirectories(out.toAbsolutePath().getParent());
        try (ZipFile z = new ZipFile(in.toFile()); OutputStream os = Files.newOutputStream(out);
                ZipOutputStream zo = new ZipOutputStream(os)) {
            Enumeration<? extends ZipEntry> en = z.entries();
            while (en.hasMoreElements()) {
                ZipEntry e = en.nextElement();
                String name = e.getName();
                byte[] bytes;
                if (data.containsKey(name)) {
                    bytes = data.get(name);
                    name = renames.get(name);
                } else {
                    try (InputStream is = z.getInputStream(e)) {
                        bytes = is.readAllBytes();
                    }
                    if (name.equals("BOOT-INF/classpath.idx") || name.equals("BOOT-INF/layers.idx")
                            || name.equals("WEB-INF/classpath.idx") || name.equals("WEB-INF/layers.idx")) {
                        String s = new String(bytes, StandardCharsets.UTF_8);
                        for (Map.Entry<String, String> r : renames.entrySet()) {
                            s = s.replace(r.getKey(), r.getValue());
                        }
                        bytes = s.getBytes(StandardCharsets.UTF_8);
                    }
                }
                ZipEntry n = new ZipEntry(name);
                n.setTime(e.getTime());
                if (e.getMethod() == ZipEntry.STORED || name.endsWith(".jar")) {
                    n.setMethod(ZipEntry.STORED);
                    CRC32 crc = new CRC32();
                    crc.update(bytes);
                    n.setCrc(crc.getValue());
                    n.setSize(bytes.length);
                    n.setCompressedSize(bytes.length);
                }
                zo.putNextEntry(n);
                zo.write(bytes);
                zo.closeEntry();
            }
        }
    }
}
