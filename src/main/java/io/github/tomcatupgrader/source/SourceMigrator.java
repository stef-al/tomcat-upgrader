package io.github.tomcatupgrader.source;

import java.io.IOException;
import java.nio.file.FileVisitResult;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.SimpleFileVisitor;
import java.nio.file.attribute.BasicFileAttributes;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;

import io.github.tomcatupgrader.core.Finding.Severity;
import io.github.tomcatupgrader.core.MigrationContext;
import io.github.tomcatupgrader.core.Options;
import io.github.tomcatupgrader.rules.Rules;
import io.github.tomcatupgrader.util.FileUtil;
import io.github.tomcatupgrader.util.Log;
import io.github.tomcatupgrader.util.Proc;

/** The {@code source} command: migrates a Maven or Gradle project (including Spring Boot) to the target Tomcat. */
public final class SourceMigrator {

    private static final Set<String> COPY_SKIP = Set.of("target", "build", ".gradle", "node_modules", "out");

    private final MigrationContext ctx;
    private boolean springBoot;

    public SourceMigrator(MigrationContext ctx) {
        this.ctx = ctx;
    }

    public Path run() throws IOException {
        Options o = ctx.options;
        Path project = o.project.toAbsolutePath().normalize();
        if (!Files.isDirectory(project)) {
            throw new IOException("Project directory not found: " + project);
        }
        project = project.toRealPath();
        if (o.inPlace && o.output != null) {
            throw new IllegalArgumentException("Choose either --in-place or --output for the migrated project");
        }
        if (o.dryRun && (o.runBuild || o.engine == Options.Engine.OPENREWRITE)) {
            throw new IllegalArgumentException("--dry-run previews the built-in engine. Run builds and OpenRewrite "
                    + "on a migrated copy with --output.");
        }
        Path work;
        if (o.inPlace || o.dryRun) {
            work = project;
        } else {
            if (o.output == null) {
                throw new IllegalArgumentException("--output (a copy is migrated) or --in-place is required");
            }
            work = o.output.toAbsolutePath().normalize();
            FileUtil.requireSeparatePaths(project, work);
            if (Files.exists(work) && !FileUtil.list(work).isEmpty() && !o.force) {
                throw new IOException("Output " + work + " is not empty (use --force)");
            }
            copyProject(project, work);
        }
        ctx.report.meta("Project", project);
        if (!o.dryRun) {
            ctx.report.meta("Migrated copy", work);
        }
        List<Path> poms = find(work, "pom.xml");
        List<Path> gradle = new ArrayList<>(find(work, "build.gradle"));
        gradle.addAll(find(work, "build.gradle.kts"));
        gradle.addAll(find(work, "libs.versions.toml"));
        ctx.report.meta("Build", poms.isEmpty() ? gradle.isEmpty() ? "none found" : "Gradle (" + gradle.size()
                + " file(s))" : "Maven (" + poms.size() + " pom.xml)");
        detectSpringBoot(poms, gradle);
        if (o.engine == Options.Engine.OPENREWRITE) {
            openRewrite(work, !poms.isEmpty());
            companions(work, poms, gradle);
        } else {
            builtin(work, poms, gradle);
        }
        if (o.runBuild) {
            build(work, !poms.isEmpty());
        }
        return work;
    }

    private void copyProject(Path from, Path to) throws IOException {
        Files.walkFileTree(from, new SimpleFileVisitor<Path>() {
            @Override
            public FileVisitResult preVisitDirectory(Path dir, BasicFileAttributes attrs) throws IOException {
                if (!dir.equals(from) && COPY_SKIP.contains(FileUtil.fileName(dir))) {
                    return FileVisitResult.SKIP_SUBTREE;
                }
                Files.createDirectories(to.resolve(from.relativize(dir).toString()));
                return FileVisitResult.CONTINUE;
            }

            @Override
            public FileVisitResult visitFile(Path file, BasicFileAttributes attrs) throws IOException {
                FileUtil.copyFile(file, to.resolve(from.relativize(file).toString()));
                return FileVisitResult.CONTINUE;
            }
        });
    }

    private static List<Path> find(Path root, String name) throws IOException {
        List<Path> out = new ArrayList<>();
        Files.walkFileTree(root, new SimpleFileVisitor<Path>() {
            @Override
            public FileVisitResult preVisitDirectory(Path dir, BasicFileAttributes attrs) {
                String n = FileUtil.fileName(dir);
                return !dir.equals(root) && (n.startsWith(".") || COPY_SKIP.contains(n)) ? FileVisitResult.SKIP_SUBTREE
                        : FileVisitResult.CONTINUE;
            }

            @Override
            public FileVisitResult visitFile(Path file, BasicFileAttributes attrs) {
                if (FileUtil.fileName(file).equals(name)) {
                    out.add(file);
                }
                return FileVisitResult.CONTINUE;
            }
        });
        return out;
    }

    private void detectSpringBoot(List<Path> poms, List<Path> gradle) throws IOException {
        for (Path p : poms) {
            String t = FileUtil.read(p);
            if (t.contains("<groupId>org.springframework.boot</groupId>")) {
                springBoot = true;
            }
        }
        for (Path g : gradle) {
            if (FileUtil.read(g).contains("org.springframework.boot")) {
                springBoot = true;
            }
        }
        ctx.report.meta("Spring Boot", springBoot ? "yes" : "no");
    }

    private void builtin(Path work, List<Path> poms, List<Path> gradle) throws IOException {
        Log.step("Updating build files");
        for (Path p : poms) {
            FileUtil.Text t = FileUtil.readText(p);
            PomMigrator pm = new PomMigrator(ctx);
            String out = pm.migrate(t.content, FileUtil.rel(work, p));
            if (!ctx.options.dryRun && !out.equals(t.content)) {
                FileUtil.write(p, t, out);
                ctx.report.fileWritten(p.toString());
            }
        }
        for (Path g : gradle) {
            FileUtil.Text t = FileUtil.readText(g);
            String out = new GradleMigrator(ctx).migrate(t.content, FileUtil.rel(work, g));
            if (!ctx.options.dryRun && !out.equals(t.content)) {
                FileUtil.write(g, t, out);
                ctx.report.fileWritten(g.toString());
            }
        }
        Log.step("Converting sources and resources");
        new SourceTextMigrator(ctx).migrate(work);
        if (springBoot && !ctx.minor()) {
            ctx.add(Rules.SRC_OPENREWRITE.finding(Severity.WARNING).message("Spring Boot projects need more than a "
                    + "namespace change (Spring Framework 6/7 API changes, configuration properties); re-run with "
                    + "--engine openrewrite to apply " + OpenRewrite.springBootRecipe(ctx.targetVersion)).build());
        }
    }

    private void openRewrite(Path work, boolean maven) throws IOException {
        OpenRewrite.Versions v = OpenRewrite.resolve(ctx.options);
        Log.step("Running OpenRewrite (%s, rewrite-migrate-java %s%s)", maven ? "Maven plugin " + v.mavenPlugin
                : "Gradle plugin " + v.gradlePlugin, v.migrateJava, springBoot ? ", rewrite-spring " + v.spring : "");
        ctx.report.meta("OpenRewrite", (maven ? "rewrite-maven-plugin " + v.mavenPlugin : "Gradle plugin "
                + v.gradlePlugin) + ", rewrite-migrate-java " + v.migrateJava + (springBoot ? ", rewrite-spring "
                + v.spring : ""));
        if (maven) {
            String mvn = Files.isRegularFile(work.resolve(FileUtil.isWindows() ? "mvnw.cmd" : "mvnw"))
                    ? work.resolve(FileUtil.isWindows() ? "mvnw.cmd" : "mvnw").toString() : "mvn";
            List<String> cmd = OpenRewrite.mavenCommand(v, mvn, ctx.targetVersion, springBoot);
            Path script = work.resolve("tomcat-upgrader-openrewrite.sh");
            FileUtil.write(script, "#!/bin/sh\n# Generated by tomcat-upgrader\ncd \"$(dirname \"$0\")\"\n"
                    + String.join(" ", cmd) + "\n");
            FileUtil.makeExecutable(script);
            execute(cmd, work, "OpenRewrite (Maven)", script);
        } else {
            Path init = work.resolve("tomcat-upgrader-rewrite.init.gradle");
            FileUtil.write(init, OpenRewrite.gradleInitScript(v, ctx.targetVersion, springBoot));
            String gradle = Files.isRegularFile(work.resolve("gradlew")) ? work.resolve("gradlew").toString()
                    : "gradle";
            List<String> cmd = List.of(gradle, "rewriteRun", "--init-script", init.toString());
            execute(cmd, work, "OpenRewrite (Gradle)", init);
        }
        // the generic scan still reports removed APIs that recipes do not cover
        new SourceTextMigrator(ctx).migrate(work);
    }

    /**
     * After OpenRewrite: artifacts its recipes do not add (the WebSocket client API since WebSocket 2.1) and the
     * embedded Tomcat release of Spring Boot projects.
     */
    private void companions(Path work, List<Path> poms, List<Path> gradle) throws IOException {
        if (!ctx.toJakarta() && !springBoot) {
            return;
        }
        for (Path p : poms) {
            FileUtil.Text t = FileUtil.readText(p);
            String out = new PomMigrator(ctx).addCompanions(t.content, FileUtil.rel(work, p));
            if (springBoot) {
                out = new PomMigrator(ctx).pinEmbeddedTomcat(out, FileUtil.rel(work, p));
            }
            if (!out.equals(t.content)) {
                FileUtil.write(p, t, out);
                ctx.report.fileWritten(p.toString());
            }
        }
        for (Path g : gradle) {
            FileUtil.Text t = FileUtil.readText(g);
            String out = new GradleMigrator(ctx).addCompanions(t.content, FileUtil.rel(work, g));
            if (!out.equals(t.content)) {
                FileUtil.write(g, t, out);
                ctx.report.fileWritten(g.toString());
            }
        }
    }

    private void execute(List<String> cmd, Path dir, String what, Path script) {
        try {
            Proc.Result r = Proc.run(cmd, dir, null, 3600);
            if (r.ok()) {
                ctx.add(Rules.SRC_OPENREWRITE.finding(Severity.INFO).fixed(true).message(what + " finished: "
                        + String.join(" ", cmd)).build());
            } else {
                String tail = r.output.length() > 3000 ? r.output.substring(r.output.length() - 3000) : r.output;
                ctx.add(Rules.SRC_OPENREWRITE.finding(Severity.ERROR).message(what + " failed (exit " + r.exitCode
                        + "); rerun " + script + " where Maven Central is reachable").detail(tail).build());
            }
        } catch (IOException e) {
            ctx.add(Rules.SRC_OPENREWRITE.finding(Severity.ERROR).message(what + " could not be started (" + e.getMessage()
                    + "); run " + script + " on a machine with the build tool installed").build());
        }
    }

    private void build(Path work, boolean maven) {
        List<String> cmd = maven
                ? List.of(Files.isRegularFile(work.resolve("mvnw")) ? "./mvnw" : "mvn", "-B", "-q", "-DskipTests",
                        "package")
                : List.of(Files.isRegularFile(work.resolve("gradlew")) ? "./gradlew" : "gradle", "build", "-x", "test");
        Log.step("Building: %s", String.join(" ", cmd));
        try {
            Proc.Result r = Proc.run(cmd, work, null, 3600);
            String tail = r.output.length() > 4000 ? r.output.substring(r.output.length() - 4000) : r.output;
            ctx.add(Rules.SRC_OPENREWRITE.finding(r.ok() ? Severity.INFO : Severity.ERROR).fixed(r.ok())
                    .message(r.ok() ? "Build succeeded" : "Build failed (exit " + r.exitCode + ")")
                    .detail(r.ok() ? null : tail).build());
        } catch (IOException e) {
            ctx.add(Rules.SRC_OPENREWRITE.finding(Severity.WARNING).message("Could not run the build: "
                    + e.getMessage()).build());
        }
    }
}
