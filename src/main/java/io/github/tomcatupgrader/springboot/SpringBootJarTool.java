package io.github.tomcatupgrader.springboot;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Enumeration;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Properties;
import java.util.Set;
import java.util.jar.Attributes;
import java.util.jar.JarFile;
import java.util.jar.Manifest;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;
import java.util.zip.ZipOutputStream;

import io.github.tomcatupgrader.apps.AppConverter;
import io.github.tomcatupgrader.apps.Libraries;
import io.github.tomcatupgrader.core.Finding.Severity;
import io.github.tomcatupgrader.core.MigrationContext;
import io.github.tomcatupgrader.core.TomcatVersion;
import io.github.tomcatupgrader.rules.Rules;
import io.github.tomcatupgrader.stock.Distribution;
import io.github.tomcatupgrader.util.FileUtil;
import io.github.tomcatupgrader.util.Http;
import io.github.tomcatupgrader.util.Log;
import io.github.tomcatupgrader.util.StagedFile;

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
        private final Map<String, TomcatVersion> versions = new LinkedHashMap<>();
        private final Set<String> indexes = new HashSet<>(List.of("BOOT-INF/classpath.idx", "BOOT-INF/layers.idx",
                "WEB-INF/classpath.idx", "WEB-INF/layers.idx"));
    }

    public Info inspect(Path jar) throws IOException {
        Info info = new Info();
        try (ZipFile z = new ZipFile(jar.toFile())) {
            Enumeration<? extends ZipEntry> en = z.entries();
            while (en.hasMoreElements()) {
                String n = en.nextElement().getName();
                Matcher m = EMBED.matcher(n);
                if (m.matches()) {
                    if (info.versions.putIfAbsent(m.group(2), TomcatVersion.parse(m.group(3))) != null) {
                        throw new IOException("Multiple embedded copies of " + m.group(2) + " in " + jar
                                + ". Rebuild the application with one version of each Tomcat module.");
                    }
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
            if (mf != null) {
                try (InputStream in = z.getInputStream(mf)) {
                    Attributes attributes = new Manifest(in).getMainAttributes();
                    if (info.springBoot == null) {
                        info.springBoot = attributes.getValue("Spring-Boot-Version");
                    }
                    for (String key : List.of("Spring-Boot-Classpath-Index", "Spring-Boot-Layers-Index")) {
                        String path = attributes.getValue(key);
                        if (path != null && !path.isBlank()) {
                            info.indexes.add(path);
                        }
                    }
                }
            }
        }
        return info;
    }

    /** Analyzes and, when possible and requested, patches the embedded Tomcat. */
    public void run(Path jar, Path out) throws IOException {
        try (StagedFile output = new StagedFile(out)) {
            stagePatch(jar, output, List.of());
            output.publish();
        }
    }

    /** Prepare the archive separately so a failure writing the CLI report also leaves the old output in place. */
    public void stagePatch(Path jar, StagedFile output, List<Path> reports) throws IOException {
        Path out = output.output();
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
        ctx.sourceVersion = embedded;
        if (ctx.targetVersion == null) {
            // --target patch (the default): the newest release of the embedded line
            ctx.targetVersion = new Distribution(ctx.options.cacheDir, ctx.options.mirror, ctx.options.offline, true)
                    .resolveVersion(embedded.line());
        }
        TomcatVersion target = ctx.targetVersion;
        ctx.report.meta("Target version", target);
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
        boolean dry = ctx.options.dryRun;
        if (out == null && !dry) {
            ctx.add(Rules.APP_SPRING_BOOT.finding(Severity.INFO).file(label).message("Embedded Tomcat " + embedded
                    + " can be patched to " + target + " (same line). Pass --output to write a patched copy.").build());
            return;
        }
        if (out != null) {
            FileUtil.requireSeparatePaths(jar, out);
            output.check();
        }
        for (Map.Entry<String, TomcatVersion> module : info.versions.entrySet()) {
            TomcatVersion version = module.getValue();
            if (!version.line().equals(target.line()) || version.compareTo(target) > 0) {
                throw new IOException("Cannot patch " + module.getKey() + " " + version + " to " + target
                        + ". Choose a newer version on the same Tomcat line for every embedded module.");
            }
        }
        Map<String, String> renames = new LinkedHashMap<>();
        Map<String, byte[]> replacements = new LinkedHashMap<>();
        List<String> renamed = new ArrayList<>();
        for (Map.Entry<String, String> e : info.embedJars.entrySet()) {
            String name = e.getKey();
            String artifact = e.getValue();
            String file = artifact + "-" + target + ".jar";
            int slash = name.lastIndexOf('/') + 1;
            String newName = name.substring(0, slash) + file;
            renames.put(name, newName);
            renamed.add(name.substring(slash) + " -> " + file);
            // Validate every local input in previews too, before allocating the output or fetching dependencies.
            if (ctx.options.embedJarsDir != null) {
                Path local = ctx.options.embedJarsDir.resolve(file);
                if (!Files.isRegularFile(local)) {
                    throw new IOException(file + " not found in " + ctx.options.embedJarsDir);
                }
                if (out != null) {
                    FileUtil.requireSeparatePaths(local, out);
                }
                for (Path report : reports) {
                    FileUtil.requireSeparatePaths(local, report);
                }
                checkReplacement(local, artifact, target);
            } else if (ctx.options.offline) {
                throw new IOException("Offline: pass --embed-jars-dir with " + file);
            }
        }
        if (!dry) {
            for (Map.Entry<String, String> e : info.embedJars.entrySet()) {
                replacements.put(e.getKey(), embedJar(e.getValue(), target.toString()));
            }
            rewrite(jar, output.stage(), renames, replacements, info.indexes);
        }
        ctx.add(Rules.APP_SPRING_BOOT.finding(Severity.WARNING).file(label).fixed(true).message("Replaced the embedded "
                + "Tomcat " + embedded + " with " + target + (out != null ? " in " + out : "") + "; run the "
                + "application's tests - Spring Boot " + info.springBoot + " was built against " + embedded)
                .detail(String.join("\n", renamed)).build());
    }

    /** Official Tomcat jars identify themselves in their manifests. Repackaged jars may carry Maven metadata. */
    private static void checkReplacement(Path file, String artifact, TomcatVersion target) throws IOException {
        try (JarFile jar = new JarFile(file.toFile())) {
            Manifest manifest = jar.getManifest();
            if (manifest != null) {
                Attributes attributes = manifest.getMainAttributes();
                String module = attributes.getValue("Bundle-Name");
                // Apache publishes tomcat-embed-el under its older Jasper EL bundle name.
                if ("tomcat-embed-jasper-el".equals(module)) {
                    module = "tomcat-embed-el";
                }
                String version = attributes.getValue("Implementation-Version");
                boolean wrongModule = module != null && module.startsWith("tomcat-embed-") && !artifact.equals(module);
                boolean wrongVersion = TomcatVersion.isValid(version) && !target.equals(TomcatVersion.parse(version));
                if (wrongModule || wrongVersion) {
                    throw new IOException("Expected " + artifact + " " + target + " in " + file
                            + " but its manifest identifies " + module + " " + version);
                }
            }
            ZipEntry pom = jar.getEntry("META-INF/maven/org.apache.tomcat.embed/" + artifact + "/pom.properties");
            if (pom != null) {
                Properties metadata = new Properties();
                try (InputStream in = jar.getInputStream(pom)) {
                    metadata.load(in);
                }
                if (!artifact.equals(metadata.getProperty("artifactId", artifact))
                        || !target.toString().equals(metadata.getProperty("version", target.toString()))) {
                    throw new IOException("Expected " + artifact + " " + target + " in " + file
                            + " but its Maven metadata describes a different release");
                }
            }
        } catch (java.util.zip.ZipException e) {
            throw new IOException("Invalid replacement jar " + file + ": " + e.getMessage(), e);
        }
    }

    private byte[] embedJar(String artifact, String version) throws IOException {
        String name = artifact + "-" + version + ".jar";
        if (ctx.options.embedJarsDir != null) {
            return Files.readAllBytes(ctx.options.embedJarsDir.resolve(name));
        }
        String base = "https://repo.maven.apache.org/maven2/org/apache/tomcat/embed/" + artifact + "/" + version + "/";
        byte[] jar;
        try {
            Log.info("Downloading %s", base + name);
            jar = Http.getBytes(base + name, Duration.ofMinutes(5));
        } catch (IOException e) {
            throw new IOException("Could not download " + name + " from Maven Central (" + e.getMessage()
                    + "); if you are " + Http.PROXY_HINT + " (--embed-jars-dir)", e);
        }
        // SHA-512 where Maven Central has it (all current Tomcat releases), SHA-1 for older artifacts
        String[][] sums = {{"sha512", "SHA-512", "128"}, {"sha1", "SHA-1", "40"}};
        for (String[] c : sums) {
            String expected;
            try {
                expected = Http.checksumIn(Http.getString(base + name + "." + c[0], Duration.ofSeconds(60)),
                        Integer.parseInt(c[2]));
            } catch (IOException e) {
                Log.debug("No %s for %s: %s", c[1], name, e.getMessage());
                continue;
            }
            if (!Http.digest(c[1], jar).equalsIgnoreCase(expected)) {
                throw new IOException(c[1] + " checksum mismatch for " + base + name);
            }
            Log.debug("%s verified with %s", name, c[1]);
            return jar;
        }
        throw new IOException("No checksum published for " + base + name + "; pass --embed-jars-dir");
    }

    /** Spring Boot loads nested jars directly from the outer archive. They must be STORED, including unchanged ones. */
    private static void rewrite(Path in, Path out, Map<String, String> renames, Map<String, byte[]> replacements,
            Set<String> indexes) throws IOException {
        try (ZipFile archive = new ZipFile(in.toFile()); OutputStream stream = Files.newOutputStream(out);
                ZipOutputStream result = new ZipOutputStream(stream)) {
            if (archive.getComment() != null) {
                result.setComment(archive.getComment());
            }
            Enumeration<? extends ZipEntry> entries = archive.entries();
            while (entries.hasMoreElements()) {
                ZipEntry entry = entries.nextElement();
                String name = entry.getName();
                byte[] replacement = replacements.get(name);
                if (replacement == null && indexes.contains(name)) {
                    try (InputStream index = archive.getInputStream(entry)) {
                        String text = new String(index.readAllBytes(), StandardCharsets.UTF_8);
                        for (Map.Entry<String, String> rename : renames.entrySet()) {
                            text = text.replace(rename.getKey(), rename.getValue());
                        }
                        replacement = text.getBytes(StandardCharsets.UTF_8);
                    }
                }
                AppConverter.writeEntry(archive, entry, result, renames.getOrDefault(name, name), replacement,
                        entry.getMethod() == ZipEntry.STORED || name.endsWith(".jar"));
            }
        }
    }
}
