package io.github.tomcatupgrader.cli;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;

import io.github.tomcatupgrader.Version;
import io.github.tomcatupgrader.apps.AppConverter;
import io.github.tomcatupgrader.apps.ArtifactTool;
import io.github.tomcatupgrader.container.ContainerMigrator;
import io.github.tomcatupgrader.core.Finding;
import io.github.tomcatupgrader.core.MigrationContext;
import io.github.tomcatupgrader.core.Options;
import io.github.tomcatupgrader.core.Report;
import io.github.tomcatupgrader.core.TomcatVersion;
import io.github.tomcatupgrader.discovery.JavaRuntime;
import io.github.tomcatupgrader.install.InstallUpgrader;
import io.github.tomcatupgrader.jvm.JvmOptionMigrator;
import io.github.tomcatupgrader.report.ReportWriter;
import io.github.tomcatupgrader.rules.Rule;
import io.github.tomcatupgrader.rules.Rules;
import io.github.tomcatupgrader.source.SourceMigrator;
import io.github.tomcatupgrader.springboot.SpringBootJarTool;
import io.github.tomcatupgrader.stock.Distribution;
import io.github.tomcatupgrader.stock.StockConfig;
import io.github.tomcatupgrader.util.FileUtil;
import io.github.tomcatupgrader.util.Log;
import io.github.tomcatupgrader.util.StagedFile;
import io.github.tomcatupgrader.verify.SmokeTester;

/** Command line entry point. Exit codes: 0 ok, 2 finished with open errors, 1 failure, 64 usage error. */
public final class Main {

    private Main() {
    }

    public static void main(String[] args) {
        System.exit(run(args));
    }

    public static int run(String[] args) {
        Options o;
        try {
            o = parse(args);
        } catch (IllegalArgumentException e) {
            Log.error("%s", e.getMessage());
            System.err.println("Run 'tomcat-upgrader help' for usage.");
            return 64;
        }
        Log.configure(o.quiet, o.verbose);
        try {
            switch (o.command) {
                case "help":
                    System.out.println(usage());
                    return 0;
                case "version":
                    System.out.println("tomcat-upgrader " + Version.VERSION + " (rules up to Tomcat "
                            + Version.KNOWN_LATEST_11 + ")");
                    return 0;
                case "rules":
                    System.out.println(rulesMarkdown());
                    return 0;
                case "analyze":
                case "migrate":
                    return install(o);
                case "verify":
                    return verify(o);
                case "scan":
                case "convert":
                    return artifact(o);
                case "source":
                    return source(o);
                case "springboot":
                    return springBoot(o);
                case "container":
                    return container(o);
                case "jvm-options":
                    return jvmOptions(o, args);
                default:
                    Log.error("Unknown command %s", o.command);
                    return 64;
            }
        } catch (IllegalArgumentException e) {
            Log.error("%s", e.getMessage());
            return 64;
        } catch (IOException | RuntimeException e) {
            Log.error("%s", describe(e));
            if (o.verbose) {
                e.printStackTrace();
            }
            return 1;
        }
    }

    /** A failure as the user should read it: the message of an I/O problem, the full exception for anything else. */
    static String describe(Exception e) {
        if (e instanceof java.nio.file.NoSuchFileException) {
            return "No such file or directory: " + e.getMessage();
        }
        if (e instanceof java.nio.file.AccessDeniedException) {
            return "Permission denied: " + e.getMessage();
        }
        if (e instanceof java.nio.file.FileAlreadyExistsException) {
            return "Already exists: " + e.getMessage();
        }
        if (e instanceof IOException && e.getMessage() != null && !e.getMessage().isBlank()) {
            return e.getMessage();
        }
        return e.toString();
    }

    // ------------------------------------------------------------------ commands

    private static int install(Options o) throws IOException {
        o.dryRun = o.dryRun || o.command.equals("analyze");
        if (o.dryRun && o.verify) {
            Log.warn("--verify is ignored in a dry run: nothing is written that could be started");
        }
        if (o.sourceHome == null && o.sourceBase == null) {
            throw new IllegalArgumentException("--source <tomcat directory> is required");
        }
        Report report = new Report(o.command, o.dryRun);
        InstallUpgrader up = new InstallUpgrader(o, report);
        boolean complete = false;
        try {
            up.run();
            int result = finish(o, report, reportDir(o));
            complete = true;
            return result;
        } finally {
            // a previous result that --force replaces goes only when the new one is complete, report included
            if (complete) {
                up.commit();
            } else {
                up.rollback();
            }
        }
    }

    private static Path reportDir(Options o) {
        if (o.reportDir != null) {
            return o.reportDir;
        }
        if (o.output != null && !o.dryRun) {
            return o.output.resolve("upgrade-report");
        }
        return Paths.get("tomcat-upgrade-report");
    }

    private static int finish(Options o, Report report, Path dir) throws IOException {
        return finish(o, report, dir, null);
    }

    private static int finish(Options o, Report report, Path dir, StagedFile archive) throws IOException {
        List<Path> files = new ReportWriter(report).write(dir, o.formats);
        if (archive != null) {
            archive.publish();
        }
        Log.info("");
        Log.info("Result: %d open error(s), %d item(s) to review, %d automatic change(s) %s",
                report.openErrors(), report.toReview(), report.countFixed(), report.dryRun() ? "planned" : "made");
        for (Finding f : report.findings()) {
            if (f.severity() == Finding.Severity.ERROR && !f.fixed()) {
                Log.info("  ERROR %s: %s%s", f.ruleId(), f.message(), f.file() != null ? " [" + f.file() + "]" : "");
            }
        }
        for (Path p : files) {
            Log.info("Report: %s", p.toAbsolutePath());
        }
        return report.openErrors() > 0 ? 2 : 0;
    }

    private static MigrationContext standaloneContext(Options o, Report report, String defaultTarget) {
        MigrationContext ctx = new MigrationContext(o, report);
        Distribution d = new Distribution(o.cacheDir, o.mirror, true, true);
        ctx.sourceVersion = o.sourceVersion != null ? TomcatVersion.parse(o.sourceVersion)
                : StockConfig.bundled().latest("9.0");
        String wanted = o.targetVersion != null ? o.targetVersion : defaultTarget;
        if (wanted.equalsIgnoreCase("patch") || wanted.equalsIgnoreCase("minor")
                || wanted.equalsIgnoreCase("latest-patch")) {
            wanted = ctx.sourceVersion.line();
        }
        ctx.targetVersion = d.resolveVersion(wanted);
        if (o.javaHome != null) {
            ctx.targetJava = JavaRuntime.at(o.javaHome);
        }
        report.meta("Source version (assumed)", ctx.sourceVersion);
        report.meta("Target version", ctx.targetVersion + " (" + ctx.targetVersion.eeLevel() + ")");
        return ctx;
    }

    private static int verify(Options o) throws IOException {
        if (o.dryRun) {
            throw new IllegalArgumentException("verify starts Tomcat. Use analyze for a read-only installation review.");
        }
        if (o.sourceHome == null) {
            throw new IllegalArgumentException("--home <CATALINA_HOME> is required");
        }
        Path home = o.sourceHome;
        Path base = o.sourceBase != null ? o.sourceBase : home;
        Report report = new Report("verify");
        MigrationContext ctx = new MigrationContext(o, report);
        ctx.targetVersion = Distribution.versionOf(home);
        if (ctx.targetVersion == null) {
            throw new IllegalArgumentException(home + " is not a Tomcat installation");
        }
        ctx.sourceVersion = ctx.targetVersion;
        ctx.targetJava = o.javaHome != null ? JavaRuntime.at(o.javaHome) : JavaRuntime.current();
        report.meta("CATALINA_HOME", home);
        report.meta("CATALINA_BASE", base);
        report.meta("Tomcat", ctx.targetVersion);
        report.meta("Java", ctx.targetJava);
        Log.step("Verifying Tomcat %s at %s", ctx.targetVersion, base);
        new SmokeTester(ctx).run(home, base, base.resolve("conf"));
        return finish(o, report, o.reportDir != null ? o.reportDir : Paths.get("tomcat-verify-report"));
    }

    private static int artifact(Options o) throws IOException {
        if (o.jar == null) {
            throw new IllegalArgumentException("--in <war|jar|directory> is required");
        }
        o.dryRun = o.dryRun || o.command.equals("scan");
        Report report = new Report(o.command, o.dryRun);
        MigrationContext ctx = standaloneContext(o, report, "11.0");
        ArtifactTool tool = new ArtifactTool(ctx);
        Path dir = archiveReportDir(o);
        checkArchiveReports(o, dir);
        if (o.command.equals("scan")) {
            tool.scanAndPlan(o.jar);
            return finish(o, report, dir);
        }
        if (o.output == null && !o.dryRun) {
            throw new IllegalArgumentException("--out is required for convert");
        }
        try (StagedFile output = new StagedFile(o.output)) {
            tool.stageConversion(o.jar, output);
            return finish(o, report, dir, output);
        }
    }

    private static Path archiveReportDir(Options o) {
        return o.reportDir != null ? o.reportDir : Paths.get("tomcat-upgrade-report");
    }

    /** A report path may share an archive's directory, but must never overwrite an input or the requested output. */
    private static List<Path> checkArchiveReports(Options o, Path dir) throws IOException {
        if (Files.isDirectory(o.jar)) {
            return List.of();
        }
        List<Path> reports = new ArrayList<>();
        Path output = o.output == null || o.command.equals("scan") ? null : FileUtil.real(o.output);
        for (String format : o.formats) {
            Path report = ReportWriter.path(dir, format);
            if (report == null) {
                continue;
            }
            FileUtil.requireSeparatePaths(o.jar, report);
            if (Files.isSymbolicLink(report) && !Files.exists(report)) {
                throw new IllegalArgumentException("Report " + report + " is a dangling symbolic link");
            }
            Path resolved = FileUtil.real(report);
            if (output != null && (resolved.startsWith(output) || output.startsWith(resolved)
                    || Files.exists(report) && Files.exists(output) && Files.isSameFile(report, output))) {
                throw new IllegalArgumentException("Report " + report + " overlaps the archive output " + o.output);
            }
            reports.add(report);
        }
        return reports;
    }

    private static int source(Options o) throws IOException {
        if (o.project == null) {
            throw new IllegalArgumentException("--project <dir> is required");
        }
        Report report = new Report("source", o.dryRun);
        if (!o.profileSet) {
            // Source code moves to Jakarta EE as a whole (validation, persistence, mail ... together with the
            // dependency upgrades), not only the packages Tomcat provides.
            o.profile = "EE";
        }
        MigrationContext ctx = standaloneContext(o, report, "11.0");
        new SourceMigrator(ctx).run();
        // keep the report out of the project tree: next to the output, or in the working directory for --in-place
        Path dir = o.reportDir != null ? o.reportDir : o.output != null && !o.inPlace && !o.dryRun
                ? o.output.resolveSibling(o.output.getFileName() + "-upgrade-report") : Paths.get("tomcat-upgrade-report");
        return finish(o, report, dir);
    }

    private static int springBoot(Options o) throws IOException {
        if (o.jar == null) {
            throw new IllegalArgumentException("--jar <executable jar/war> is required");
        }
        Report report = new Report("springboot", o.dryRun);
        MigrationContext ctx = new MigrationContext(o, report);
        // only releases of the embedded line can be swapped in: by default the newest one (resolved by the tool)
        String wanted = o.targetVersion == null ? "patch" : o.targetVersion.trim().toLowerCase(Locale.ROOT);
        if (!wanted.equals("patch") && !wanted.equals("minor") && !wanted.equals("latest-patch")) {
            ctx.targetVersion = new Distribution(o.cacheDir, o.mirror, o.offline, true).resolveVersion(wanted);
        }
        if (o.javaHome != null) {
            ctx.targetJava = JavaRuntime.at(o.javaHome);
        }
        Path dir = archiveReportDir(o);
        List<Path> reports = checkArchiveReports(o, dir);
        try (StagedFile output = new StagedFile(o.output)) {
            new SpringBootJarTool(ctx).stagePatch(o.jar, output, reports);
            return finish(o, report, dir, output);
        }
    }

    private static int container(Options o) throws IOException {
        if (o.dockerfile == null && o.kubernetesPaths.isEmpty()) {
            throw new IllegalArgumentException("--dockerfile and/or --k8s is required");
        }
        if (o.output == null && !o.dryRun) {
            throw new IllegalArgumentException("--output is required (or --dry-run)");
        }
        Report report = new Report("container", o.dryRun);
        MigrationContext ctx = standaloneContext(o, report, "11.0");
        ContainerMigrator cm = new ContainerMigrator(ctx);
        if (o.output != null) {
            // read-only checks, in a dry run too, so that it fails where the migration would
            FileUtil.requireDirectory(o.output, "Output");
            for (Path input : o.kubernetesPaths) {
                FileUtil.requireSeparatePaths(input, o.output.resolve("k8s"));
                if (o.dockerfile != null) {
                    FileUtil.requireSeparatePaths(input, o.output.resolve("docker"));
                }
            }
            // --force may reuse an output: what the command writes there must not lead into its inputs
            List<Path> inputs = new ArrayList<>(o.kubernetesPaths);
            if (o.dockerfile != null) {
                inputs.add(o.dockerfile);
                inputs.add(o.dockerContext != null ? o.dockerContext : o.dockerfile.toAbsolutePath().getParent());
            }
            for (Path written : List.of(o.output.resolve("docker"), o.output.resolve("k8s"),
                    o.output.resolve("upgrade-report"))) {
                for (Path input : inputs) {
                    FileUtil.requireSeparatePaths(input, written);
                }
                FileUtil.requireNoLinksInto(written, inputs);
            }
        }
        if (o.dockerfile != null) {
            Log.step("Migrating %s", o.dockerfile);
            cm.dockerfile(o.dockerfile, o.dockerContext, o.output != null ? o.output.resolve("docker") : null);
        }
        Path context = o.dockerfile == null ? null
                : (o.dockerContext != null ? o.dockerContext : o.dockerfile.toAbsolutePath().getParent());
        for (Path k : o.kubernetesPaths) {
            List<Path> files = Files.isDirectory(k) ? FileUtil.walkFiles(k) : List.of(k);
            for (Path f : files) {
                if (ContainerMigrator.isManifest(f)) {
                    Log.step("Migrating %s", f);
                    Path out = null;
                    if (o.output != null) {
                        Path abs = f.toAbsolutePath().normalize();
                        if (context != null && abs.startsWith(context.toAbsolutePath().normalize())) {
                            // inside the Docker build context: replace the plain copy made with the context
                            out = o.output.resolve("docker").resolve(FileUtil.rel(context.toAbsolutePath().normalize(),
                                    abs));
                        } else {
                            out = o.output.resolve("k8s").resolve(Files.isDirectory(k)
                                    ? FileUtil.fileName(k) + "/" + FileUtil.rel(k, f) : FileUtil.fileName(f));
                        }
                    }
                    cm.manifest(f, out);
                }
            }
        }
        return finish(o, report, reportDir(o));
    }

    private static int jvmOptions(Options o, String[] args) {
        Report report = new Report("jvm-options");
        MigrationContext ctx = standaloneContext(o, report, "11.0");
        List<String> opts = new ArrayList<>(o.probePaths);
        List<String> out = new JvmOptionMigrator(ctx).migrate(opts, "options", 0);
        System.out.println(String.join(" ", out));
        for (Finding f : report.findings()) {
            System.err.println("  " + (f.fixed() ? "fixed" : f.severity().name().toLowerCase()) + ": " + f.message());
        }
        return 0;
    }

    // ------------------------------------------------------------------ parsing

    static Options parse(String[] args) {
        try {
            return parseArgs(args);
        } catch (ArrayIndexOutOfBoundsException e) {
            throw new IllegalArgumentException("Option " + args[args.length - 1] + " needs a value");
        }
    }

    /** Returns {@code value} if it is one of {@code allowed} (ignoring case), else reports a usage error. */
    private static String choice(String option, String value, String... allowed) {
        for (String c : allowed) {
            if (c.equalsIgnoreCase(value)) {
                return c;
            }
        }
        throw new IllegalArgumentException("Unknown value '" + value + "' for " + option + " (expected "
                + String.join(", ", allowed) + ")");
    }

    private static Options parseArgs(String[] args) {
        Options o = new Options();
        if (args.length == 0) {
            o.command = "help";
            return o;
        }
        o.command = args[0].toLowerCase(Locale.ROOT);
        if (o.command.equals("upgrade")) {
            o.command = "migrate";
        }
        if (o.command.equals("-h") || o.command.equals("--help")) {
            o.command = "help";
        }
        if (o.command.equals("--version")) {
            o.command = "version";
        }
        boolean rest = false;
        for (int i = 1; i < args.length; i++) {
            String a = args[i];
            if (o.command.equals("jvm-options") && (rest || a.equals("--"))) {
                if (rest) {
                    o.probePaths.add(a);
                }
                rest = true;
                continue;
            }
            String v = null;
            int eq = a.indexOf('=');
            if (a.startsWith("--") && eq > 0) {
                v = a.substring(eq + 1);
                a = a.substring(0, eq);
            }
            if (o.command.equals("jvm-options") && !a.startsWith("--")) {
                o.probePaths.add(args[i]);
                continue;
            }
            switch (a) {
                case "--source":
                case "--home":
                    o.sourceHome = path(v != null ? v : args[++i]);
                    break;
                case "--source-home":
                    o.sourceHome = path(v != null ? v : args[++i]);
                    break;
                case "--source-base":
                case "--base":
                    o.sourceBase = path(v != null ? v : args[++i]);
                    break;
                case "--source-version":
                    o.sourceVersion = v != null ? v : args[++i];
                    break;
                case "--target":
                case "--target-version":
                    o.targetVersion = v != null ? v : args[++i];
                    break;
                case "--target-home":
                    o.targetHome = path(v != null ? v : args[++i]);
                    break;
                case "--target-dist":
                    o.targetDist = path(v != null ? v : args[++i]);
                    break;
                case "--output":
                case "--out":
                    o.output = path(v != null ? v : args[++i]);
                    break;
                case "--in":
                case "--jar":
                case "--war":
                    o.jar = path(v != null ? v : args[++i]);
                    break;
                case "--report-dir":
                    o.reportDir = path(v != null ? v : args[++i]);
                    break;
                case "--java-home":
                    o.javaHome = path(v != null ? v : args[++i]);
                    break;
                case "--layout":
                    o.layout = choice(a, v != null ? v : args[++i], "auto", "tarball", "debian", "rpm", "windows",
                            "docker").toLowerCase(Locale.ROOT);
                    break;
                case "--apps":
                    o.appsMode = Options.AppsMode.valueOf(choice(a, v != null ? v : args[++i], "convert", "legacy",
                            "copy", "skip").toUpperCase(Locale.ROOT));
                    o.appsModeSet = true;
                    break;
                case "--vendor-apps":
                    o.vendorApps = Options.VendorMode.valueOf(choice(a, v != null ? v : args[++i], "auto", "convert",
                            "legacy", "copy", "skip").toUpperCase(Locale.ROOT));
                    o.vendorAppsSet = true;
                    break;
                case "--no-vendor-checks":
                    o.vendorChecks = false;
                    break;
                case "--profile":
                    // the profiles of the bundled Apache Tomcat migration tool for Jakarta EE
                    o.profile = choice(a, v != null ? v : args[++i], AppConverter.profiles()).toUpperCase(Locale.ROOT);
                    o.profileSet = true;
                    break;
                case "--preserve-behavior":
                case "--preserve-behaviour":
                    o.preserveBehavior = true;
                    break;
                case "--dry-run":
                    o.dryRun = true;
                    break;
                case "--force":
                    o.force = true;
                    break;
                case "--no-jvm-probe":
                    o.probeJvm = false;
                    break;
                case "--no-comments":
                    o.keepRemovedAsComments = false;
                    break;
                case "--include-stock-apps":
                    o.includeStockApps = true;
                    break;
                case "--external-apps-dir":
                    o.externalAppsDir = path(v != null ? v : args[++i]);
                    break;
                case "--offline":
                    o.offline = true;
                    break;
                case "--cache-dir":
                    o.cacheDir = path(v != null ? v : args[++i]);
                    break;
                case "--mirror":
                    o.mirror = v != null ? v : args[++i];
                    break;
                case "--allow-unverified":
                    o.allowUnverified = true;
                    break;
                case "--verify":
                    o.verify = true;
                    break;
                case "--port-offset":
                    o.portOffset = Integer.parseInt(v != null ? v : args[++i]);
                    break;
                case "--verify-timeout":
                case "--timeout":
                    o.verifyTimeoutSeconds = Integer.parseInt(v != null ? v : args[++i]);
                    break;
                case "--probe":
                    o.probePaths.add(v != null ? v : args[++i]);
                    break;
                case "--windows-service-export":
                    o.windowsServiceExport = path(v != null ? v : args[++i]);
                    break;
                case "--service-name":
                    o.serviceName = v != null ? v : args[++i];
                    break;
                case "--systemd-unit":
                    o.systemdUnit = path(v != null ? v : args[++i]);
                    break;
                case "--project":
                    o.project = path(v != null ? v : args[++i]);
                    break;
                case "--in-place":
                    o.inPlace = true;
                    break;
                case "--engine":
                    o.engine = Options.Engine.valueOf(choice(a, v != null ? v : args[++i], "builtin", "openrewrite")
                            .toUpperCase(Locale.ROOT));
                    break;
                case "--run-build":
                    o.runBuild = true;
                    break;
                case "--update-taglib-uris":
                    o.updateTaglibUris = true;
                    break;
                case "--spring-boot-version":
                    o.springBootVersion = v != null ? v : args[++i];
                    break;
                case "--openrewrite-maven-plugin":
                    o.openRewritePluginVersion = v != null ? v : args[++i];
                    break;
                case "--openrewrite-gradle-plugin":
                    o.openRewriteGradlePluginVersion = v != null ? v : args[++i];
                    break;
                case "--rewrite-migrate-java":
                    o.rewriteMigrateJavaVersion = v != null ? v : args[++i];
                    break;
                case "--rewrite-spring":
                    o.rewriteSpringVersion = v != null ? v : args[++i];
                    break;
                case "--dockerfile":
                    o.dockerfile = path(v != null ? v : args[++i]);
                    break;
                case "--context":
                    o.dockerContext = path(v != null ? v : args[++i]);
                    break;
                case "--k8s":
                case "--manifests":
                    o.kubernetesPaths.add(path(v != null ? v : args[++i]));
                    break;
                case "--docker-java":
                    o.dockerJava = Integer.parseInt(v != null ? v : args[++i]);
                    break;
                case "--embed-jars-dir":
                    o.embedJarsDir = path(v != null ? v : args[++i]);
                    break;
                case "--format":
                    o.formats.clear();
                    o.formats.addAll(Arrays.asList((v != null ? v : args[++i]).split(",")));
                    break;
                case "--quiet":
                case "-q":
                    o.quiet = true;
                    break;
                case "--verbose":
                case "-v":
                    o.verbose = true;
                    break;
                default:
                    throw new IllegalArgumentException("Unknown option " + a);
            }
        }
        if (o.vendorAppsSet && !o.vendorChecks) {
            throw new IllegalArgumentException("--vendor-apps needs the OpenText checks that --no-vendor-checks turns "
                    + "off; give one of them");
        }
        return o;
    }

    private static Path path(String s) {
        return Paths.get(s).toAbsolutePath().normalize();
    }

    static String usage() {
        return String.join("\n",
                "tomcat-upgrader " + Version.VERSION + " - upgrade Tomcat 9.0/10.1/11.0: to a newer line (major) or",
                "                         to a newer patch release of the same line (minor)",
                "",
                "Targets: --target 11.0 (newest 11.0.x), 11.0.29 (exact), 10.1, or patch (newest release of the",
                "         installation's own line, e.g. 9.0.85 -> 9.0.124)",
                "",
                "Installation:",
                "  analyze  --source DIR [--target 11.0] [--java-home JDK]        write a report only",
                "  migrate  --source DIR --output DIR [--target 11.0.29] [--java-home JDK] [--verify]",
                "           [--target-home DIR | --target-dist FILE] [--source-base DIR] [--layout auto|tarball|",
                "           debian|rpm|windows|docker] [--apps convert|legacy|copy|skip] [--profile tomcat|ee|servlet]",
                "           [--vendor-apps auto|convert|legacy|copy|skip]   OpenText applications (auto: like the",
                "           others, with a warning where OpenText does not support the result) [--no-vendor-checks]",
                "           [--preserve-behavior] [--windows-service-export FILE.reg] [--systemd-unit FILE]",
                "           [--external-apps-dir DIR] [--force: replace a previous result of migrate]",
                "  verify   --home CATALINA_HOME [--base CATALINA_BASE] [--java-home JDK] [--probe /path]",
                "",
                "Single artifacts:",
                "  scan     --in app.war|lib.jar|dir [--target 11.0]",
                "  convert  --in app.war --out app-jakarta.war [--target 11.0]",
                "",
                "Source code and frameworks:",
                "  source     --project DIR (--output DIR | --in-place | --dry-run) [--target 11.0]",
                "             [--engine builtin|openrewrite]",
                "             [--run-build] [--spring-boot-version X] [--update-taglib-uris]",
                "  springboot --jar app.jar [--target patch|10.1.62] [--output patched.jar] [--embed-jars-dir DIR]",
                "",
                "Containers:",
                "  container  [--dockerfile Dockerfile [--context DIR]] [--k8s FILE|DIR ...] --output DIR",
                "             [--target 11.0] [--docker-java 21]",
                "",
                "Other:",
                "  jvm-options [--target 11.0] [--java-home JDK] -- OPTIONS...   migrate a JVM option list",
                "  rules | version | help",
                "",
                "Common options: --report-dir DIR --format md,json,html --offline --cache-dir DIR --mirror URL",
                "                --allow-unverified --force --no-comments --no-jvm-probe --quiet --verbose",
                "  --dry-run previews migration and writes only the report (source uses the built-in engine).",
                "",
                "Exit codes: 0 done, 2 done with open errors (see report), 1 failure, 64 usage error.");
    }

    static String rulesMarkdown() {
        StringBuilder sb = new StringBuilder("# Rule catalog\n\n")
                .append("Every finding in a report names one of these rules. \"In effect from\" lists the first release of "
                        + "each line that has the change (a later line inherits it); rules marked \"always\" apply to "
                        + "any upgrade. Generated by `tomcat-upgrader rules`.\n\n")
                .append("| ID | Rule | In effect from | Area | Details |\n|---|---|---|---|---|\n");
        List<Rule> rules = new ArrayList<>(Rules.all());
        rules.sort((a, b) -> a.id().compareTo(b.id()));
        for (Rule r : rules) {
            String since = r.since() == null ? "depends" : r.since().toString().equals("9.0.0-M1") ? "always"
                    : r.since().toString();
            StringBuilder refs = new StringBuilder();
            int n = 1;
            for (String u : r.references()) {
                refs.append(" [").append(n++).append("](").append(u).append(")");
            }
            sb.append("| ").append(r.id()).append(" | ").append(r.title().replace("|", "\\|")).append(" | ")
                    .append(since).append(" | ").append(r.category().name().toLowerCase(Locale.ROOT).replace('_', ' '))
                    .append(" | ").append(r.description() == null ? "" : r.description().replace("|", "\\|"))
                    .append(refs).append(" |\n");
        }
        return sb.toString();
    }
}
