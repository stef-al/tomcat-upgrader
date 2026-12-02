package io.github.tomcatupgrader.install;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Set;
import java.util.HashSet;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import io.github.tomcatupgrader.apps.ExternalCopies;
import io.github.tomcatupgrader.apps.LibMigrator;
import io.github.tomcatupgrader.apps.WebappMigrator;
import io.github.tomcatupgrader.config.ConfMigrator;
import io.github.tomcatupgrader.core.Finding;
import io.github.tomcatupgrader.core.Finding.Severity;
import io.github.tomcatupgrader.core.MigrationContext;
import io.github.tomcatupgrader.core.Options;
import io.github.tomcatupgrader.core.Report;
import io.github.tomcatupgrader.core.Since;
import io.github.tomcatupgrader.core.TomcatVersion;
import io.github.tomcatupgrader.discovery.InstallationDetector;
import io.github.tomcatupgrader.discovery.JavaRuntime;
import io.github.tomcatupgrader.discovery.TomcatInstallation;
import io.github.tomcatupgrader.discovery.TomcatInstallation.Layout;
import io.github.tomcatupgrader.jvm.JvmOptionMigrator;
import io.github.tomcatupgrader.rules.Rules;
import io.github.tomcatupgrader.scripts.EnvScriptMigrator;
import io.github.tomcatupgrader.scripts.ServiceMigrator;
import io.github.tomcatupgrader.stock.Distribution;
import io.github.tomcatupgrader.stock.TargetContents;
import io.github.tomcatupgrader.util.DirectoryLock;
import io.github.tomcatupgrader.util.FileUtil;
import io.github.tomcatupgrader.util.Log;
import io.github.tomcatupgrader.util.MarkerLock;
import io.github.tomcatupgrader.util.Replacements;
import io.github.tomcatupgrader.verify.SmokeTester;

/** Upgrades an installed Tomcat instance: the {@code analyze} and {@code migrate} commands. */
public final class InstallUpgrader {

    private final Options o;
    private final Report report;
    private final MigrationContext ctx;

    /** Where things go and where they will finally live. */
    private Path outRoot;
    private Path outConf;
    private Path stockHome;
    private Path finalHome;
    private Path finalBase;
    private String newPackage;
    private final Map<String, String> pathMap = new LinkedHashMap<>();
    /**
     * Marks an output directory that migrate created (or found empty) with the path of that very directory, so that
     * --force may replace what it holds later, and nothing else.
     */
    public static final String MARKER = FileUtil.UPGRADER_METADATA;
    /** Where --force keeps the previous result while the new one is built: put back if the run fails. */
    public static final String PREVIOUS = MARKER + "-previous";
    /** The output directories this run fills, and those of them that hold a previous result to replace. */
    private final List<Path> owned = new ArrayList<>();
    private final List<Path> replaced = new ArrayList<>();
    private final Set<Path> checkedInputs = new HashSet<>();

    public InstallUpgrader(Options o, Report report) {
        this.o = o;
        this.report = report;
        this.ctx = new MigrationContext(o, report);
    }

    public MigrationContext context() {
        return ctx;
    }

    /** Whether this run created the new CATALINA_HOME (and may therefore write into it). */
    private boolean ownsHome;

    private static boolean hasUserJars(Path lib) throws IOException {
        if (!Files.isDirectory(lib)) {
            return false;
        }
        for (Path p : FileUtil.list(lib)) {
            String n = FileUtil.fileName(p);
            if (n.endsWith(".jar") && !io.github.tomcatupgrader.apps.Libraries.isStockLib(n)) {
                return true;
            }
        }
        return false;
    }

    /** A packaged installation's conf, home and base may all live below one managed output. */
    private void protectInput(Path path, String option) throws IOException {
        if (path == null) {
            return;
        }
        Path requested = path.toAbsolutePath().normalize();
        Path real = FileUtil.real(requested);
        protectAncestors(real, option);
        if (!requested.equals(real)) {
            // A replaceable output may hold the link itself, even when its target is elsewhere.
            protectAncestors(requested, option);
        }
    }

    private void protectAncestors(Path path, String option) throws IOException {
        for (Path dir = path; dir != null && checkedInputs.add(dir); dir = dir.getParent()) {
            String busy = "Another migration is changing " + dir + " (" + option + "): run them one after the other";
            DirectoryLock.probe(dir, LOCK, busy);
            Path marker = dir.resolve(MARKER);
            if (Files.isRegularFile(marker, java.nio.file.LinkOption.NOFOLLOW_LINKS)) {
                Replacements.Step release = MarkerLock.share(marker, busy);
                try {
                    // A writer may have taken its directory lock just before we pinned the marker.
                    DirectoryLock.probe(dir, LOCK, busy);
                    if (createdByMigrate(dir)) {
                        ctx.replacements.onFinish(release);
                        release = null;
                    }
                } finally {
                    if (release != null) {
                        release.run();
                    }
                }
            }
        }
    }

    public void run() throws IOException {
        protectInput(o.sourceHome, "--source");
        protectInput(o.sourceBase, "--source-base");
        protectInput(o.targetHome, "--target-home");
        TomcatInstallation src = InstallationDetector.detect(o.sourceHome, o.sourceBase, o.sourceVersion, o.layout);
        ctx.source = src;
        for (Path input : inputs()) {
            protectInput(input, "migration input");
        }
        ctx.sourceVersion = src.version;
        Log.step("Source: Tomcat %s (%s layout), CATALINA_HOME=%s%s", src.version, src.layout, src.home,
                src.separateBase() ? ", CATALINA_BASE=" + src.base : "");
        report.meta("Source version", src.version + " (from " + src.versionSource + ")");
        report.meta("Source layout", src.layout);
        report.meta("Source CATALINA_HOME", src.home);
        report.meta("Source CATALINA_BASE", src.base);

        Distribution dist = new Distribution(o.cacheDir, o.mirror, o.offline, o.allowUnverified);
        resolveTarget(dist);
        resolveJava();
        // Resolve Host and loader paths the same way during overlap checks and migration.
        ConfMigrator.loadProperties(ctx, src.conf);
        collectSystemProperties();
        planOutput();
        report.meta("Target version", ctx.targetVersion + " (" + ctx.targetVersion.eeLevel() + ", Servlet "
                + ctx.targetVersion.servletSpec() + ")");
        report.meta("Output", o.dryRun ? "(analysis only, nothing written)" : replaced.isEmpty() ? outRoot
                : outRoot + " (replaces the previous result there)");
        generalFindings();

        if (!o.dryRun) {
            prepareTargetHome(dist);
        } else {
            // plan the libraries the way the migration places them
            ownsHome = src.layout != Layout.DEBIAN && src.layout != Layout.RPM && !sharedTargetHome();
            if (o.targetHome != null) {
                stockHome = o.targetHome;
            }
            if (ownsHome) {
                ctx.plannedHome = TargetContents.of(o.targetHome, o.targetDist, ctx.targetVersion);
            }
        }
        ctx.homeWritable = ownsHome;
        if (stockHome != null) {
            ctx.targetHome = stockHome;
        }

        Log.step("Migrating scripts and JVM options");
        scripts();
        Log.step("Migrating configuration (%s)", src.conf);
        new ConfMigrator(ctx, pathMap).migrate(src.conf, stockHome == null ? null : stockHome.resolve("conf"),
                outConf);
        report.step(o.dryRun ? "Analyzed configuration in " + src.conf : "Configuration migrated to " + outConf);

        Log.step("Migrating libraries");
        LibMigrator libs = new LibMigrator(ctx);
        libs.migrate(src.lib(), ctx.outBase.resolve("lib"), "lib");
        if (src.separateBase()) {
            if (ownsHome) {
                libs.migrate(src.homeLib(), ctx.outHome.resolve("lib"), "CATALINA_HOME/lib");
            } else {
                // A shared or package-managed CATALINA_HOME is not written to: user jars go to the new base.
                int before = report.findings().size();
                libs.migrate(src.homeLib(), ctx.outBase.resolve("lib"), "CATALINA_HOME/lib");
                if (report.findings().size() > before || hasUserJars(src.homeLib())) {
                    ctx.add(Rules.LIB_EXTERNAL.finding(Severity.INFO).file("CATALINA_HOME/lib").message("Jars you "
                            + "added to the old CATALINA_HOME/lib were placed in the new CATALINA_BASE/lib, because "
                            + ctx.outHome + " is not written to").build());
                }
            }
        }
        Path cp = src.conf.resolve("catalina.properties");
        if (Files.isRegularFile(cp)) {
            libs.migrateLoaderPaths(FileUtil.read(cp), src.base, src.home, ctx.outBase, ctx.outHome, ownsHome);
        }

        Log.step("Migrating web applications");
        new WebappMigrator(ctx, src.base, src.conf, ctx.outBase, outConf, pathMap).migrateAll(
                FileUtil.read(src.conf.resolve("server.xml")), stockHome);
        Path migratedServerXml = outConf.resolve("server.xml");
        if (o.vendorChecks) {
            new io.github.tomcatupgrader.vendor.OpenTextChecks(ctx).run(migratedEnv, FileUtil.read(!o.dryRun
                    && Files.isRegularFile(migratedServerXml) ? migratedServerXml : src.conf.resolve("server.xml")),
                    oldServiceName, newServiceName);
        }
        if (!o.dryRun) {
            // the copies in directories of copies that the new configuration uses: other migrations keep them
            Path marker = outRoot.resolve(MARKER);
            ctx.replacements.writing(marker);
            FileUtil.write(marker, marker(outRoot, ctx.copiesInUse));
        }

        if (!o.dryRun) {
            for (String d : new String[] {"logs", "temp", "work"}) {
                if (src.layout == Layout.TARBALL || src.layout == Layout.WINDOWS || src.layout == Layout.DOCKER) {
                    Files.createDirectories(ctx.outBase.resolve(d));
                }
            }
            if (src.layout == Layout.DEBIAN || src.layout == Layout.RPM) {
                writeApplyScript();
            }
        }
        if (o.verify && !o.dryRun) {
            Log.step("Verifying the migrated instance");
            // Distro layouts stage only configuration; run it with the target distribution's binaries.
            Path verifyHome = InstallationDetector.isHome(ctx.outHome) ? ctx.outHome : stockHome;
            new SmokeTester(ctx).run(verifyHome, ctx.outBase, outConf);
        }
        nextSteps();
    }

    // ------------------------------------------------------------------ target and Java

    private void resolveTarget(Distribution dist) {
        TomcatVersion tv = null;
        if (o.targetHome != null) {
            tv = Distribution.versionOf(o.targetHome);
            if (tv == null) {
                throw new IllegalArgumentException("--target-home " + o.targetHome + " is not a Tomcat installation");
            }
        } else if (o.targetDist != null) {
            if (!Files.isRegularFile(o.targetDist)) {
                throw new IllegalArgumentException("--target-dist " + o.targetDist + " is not a file");
            }
            Matcher m = Pattern.compile("(\\d+\\.\\d+\\.\\d+(?:-M\\d+)?)").matcher(o.targetDist.getFileName().toString());
            if (m.find()) {
                tv = TomcatVersion.parse(m.group(1));
            }
        }
        if (o.targetVersion != null) {
            String wanted = o.targetVersion.trim().toLowerCase(java.util.Locale.ROOT);
            // "--target patch": newest release of the line already installed (a minor upgrade)
            boolean patch = wanted.equals("patch") || wanted.equals("minor") || wanted.equals("latest-patch");
            if (tv != null) {
                // a distribution was provided: the request only has to agree with it
                String line = patch ? ctx.sourceVersion.line() : Distribution.lineOf(wanted);
                if (line != null ? !tv.line().equals(line) : !tv.equals(TomcatVersion.parse(o.targetVersion.trim()))) {
                    throw new IllegalArgumentException("--target " + o.targetVersion + " does not match the provided "
                            + "distribution (" + tv + ")");
                }
            } else {
                tv = dist.resolveVersion(patch ? ctx.sourceVersion.line() : o.targetVersion);
            }
        }
        if (tv == null) {
            tv = dist.resolveVersion("11.0");
        }
        if (tv.compareTo(ctx.sourceVersion) < 0) {
            throw new IllegalArgumentException("Downgrades are not supported (" + ctx.sourceVersion + " -> " + tv + ")");
        }
        if (tv.equals(ctx.sourceVersion) && !o.force) {
            throw new IllegalArgumentException("The installation already runs Tomcat " + tv + " (use --force to "
                    + "rebuild it anyway)");
        }
        if (tv.line().equals("10.0")) {
            throw new IllegalArgumentException("Tomcat 10.0 reached end of life in 2022; use 10.1 or 11.0");
        }
        if (tv.major() > 11) {
            Log.warn("Tomcat %s is newer than the versions this tool was built for (up to 11.0); rules for %s are "
                    + "not included", tv, tv.line());
        }
        ctx.targetVersion = tv;
        boolean minor = ctx.sourceVersion.line().equals(tv.line());
        Log.step("Target: Tomcat %s (%s upgrade)", tv, minor ? "minor" : "major");
        report.meta("Upgrade type", minor ? "minor (patch releases of the " + tv.line() + " line)"
                : "major (" + ctx.sourceVersion.line() + " to " + tv.line() + ")");
    }

    private void resolveJava() {
        int min = ctx.targetVersion.minimumJava();
        JavaRuntime jr = null;
        if (o.javaHome != null) {
            jr = JavaRuntime.at(o.javaHome);
            if (jr == null) {
                throw new IllegalArgumentException("--java-home " + o.javaHome + " is not a Java installation");
            }
        } else if (ctx.minor()) {
            // A patch release runs on the Java the installation already uses: check against that one, or leave the
            // JVM options alone when it is not known here.
            Path j = ctx.source.javaHome;
            jr = j != null && java.nio.file.Files.isDirectory(j) ? JavaRuntime.at(j) : null;
            if (jr == null) {
                ctx.keepJvmOptions = true;
                ctx.add(Rules.JAVA_VERSION.finding(Severity.INFO).message("JVM options were left as they are: the "
                        + "Java runtime of the installation is not known here (pass --java-home to check them "
                        + "against a specific Java)").build());
                report.meta("Target Java", "unchanged (not checked)");
                return;
            }
        } else {
            JavaRuntime cur = JavaRuntime.current();
            if (cur.feature() >= min) {
                jr = cur;
            }
        }
        ctx.targetJava = jr;
        if (jr == null) {
            ctx.add(Rules.JAVA_VERSION.finding(Severity.WARNING).message("No Java " + min + "+ runtime given; pass "
                    + "--java-home so JVM options can be checked against the real runtime. Tomcat "
                    + ctx.targetVersion.line() + " needs Java " + min + " or newer").build());
            report.meta("Target Java", "unknown (needs " + min + "+)");
        } else if (jr.feature() < min) {
            ctx.add(Rules.JAVA_VERSION.finding(Severity.ERROR).message(jr + " is too old: Tomcat "
                    + ctx.targetVersion.line() + " needs Java " + min + "+").build());
            report.meta("Target Java", jr);
        } else {
            report.meta("Target Java", jr);
        }
    }

    // ------------------------------------------------------------------ output layout

    private void planOutput() throws IOException {
        TomcatInstallation src = ctx.source;
        if (o.output == null && !o.dryRun) {
            throw new IllegalArgumentException("--output is required for migrate");
        }
        outRoot = o.output != null ? o.output.toAbsolutePath().normalize()
                : src.base.resolveSibling(src.base.getFileName() + "-migrated");
        // the same read-only checks in a dry run, so that it fails where the migration would
        boolean checkOutput = !o.dryRun || o.output != null;
        boolean homeOutput = false;
        String major = String.valueOf(ctx.targetVersion.major());
        switch (src.layout) {
            case DEBIAN: {
                newPackage = "tomcat" + major;
                String old = src.packageName != null ? src.packageName : "tomcat" + ctx.sourceVersion.major();
                ctx.outBase = outRoot.resolve("var/lib/" + newPackage);
                outConf = outRoot.resolve("etc/" + newPackage);
                Path installed = src.root.resolve("usr/share/" + newPackage);
                ctx.outHome = Files.isRegularFile(installed.resolve("lib/catalina.jar")) ? installed
                        : outRoot.resolve("usr/share/" + newPackage);
                finalHome = Paths.get("/usr/share/" + newPackage);
                finalBase = Paths.get("/var/lib/" + newPackage);
                for (String p : new String[] {"/etc/", "/var/lib/", "/usr/share/", "/var/log/", "/var/cache/",
                    "/etc/default/", "/usr/libexec/"}) {
                    pathMap.put(p + old, p + newPackage);
                }
                pathMap.put("/usr/share/" + old + "-admin", "/usr/share/" + newPackage + "-admin");
                break;
            }
            case RPM:
                newPackage = "tomcat";
                ctx.outBase = outRoot.resolve("var/lib/tomcat");
                outConf = outRoot.resolve("etc/tomcat");
                ctx.outHome = outRoot.resolve("usr/share/tomcat");
                finalHome = src.home;
                finalBase = src.base;
                break;
            default:
                if (src.separateBase()) {
                    ctx.outBase = outRoot;
                    ctx.outHome = o.targetHome != null ? o.targetHome.toAbsolutePath().normalize()
                            : outRoot.resolveSibling(outRoot.getFileName() + "-home");
                    homeOutput = o.targetHome == null;
                } else {
                    ctx.outHome = outRoot;
                    ctx.outBase = outRoot;
                }
                outConf = ctx.outBase.resolve("conf");
                finalHome = ctx.outHome;
                finalBase = ctx.outBase;
                pathMap.put(src.home.toString(), finalHome.toString());
                if (src.separateBase()) {
                    pathMap.put(src.base.toString(), finalBase.toString());
                }
        }
        report.meta("New CATALINA_HOME", finalHome);
        report.meta("New CATALINA_BASE", finalBase);
        // what the migration reads besides the installation: nothing of it may lie where the run writes. All of it is
        // checked before anything moves, also in a dry run.
        List<WebappMigrator.SourceLocation> reads = whatTheMigrationReads();
        Map<Path, String> outputs = new LinkedHashMap<>();
        if (checkOutput) {
            outputs.put(outRoot, "--output");
            if (homeOutput) {
                outputs.put(ctx.outHome, "the new CATALINA_HOME next to --output");
            }
        }
        // where things go first (a directory given for external applications is checked on its own, also in a dry run
        // without --output), then what is there, with the locks taken
        for (Path p : outputs.keySet()) {
            checkOutputLocation(p, reads);
        }
        if (o.externalAppsDir != null) {
            checkExternalAppsLocation(o.externalAppsDir, reads, outputs.keySet());
        }
        for (Map.Entry<Path, String> e : outputs.entrySet()) {
            checkOutputContents(e.getKey(), e.getValue());
        }
        if (o.externalAppsDir != null) {
            checkExternalAppsContents(o.externalAppsDir);
        }
        // directories of copies that applications are deployed from: the run records there that it uses them
        for (WebappMigrator.SourceLocation s : reads) {
            Path copies = s.application ? ExternalCopies.directoryOf(s.path) : null;
            // one that this user cannot write to is only read (the report says what that means)
            if (copies != null && Files.isWritable(copies)) {
                ctx.lock(copies, ExternalCopies.LOCK, "a directory of copies that applications are deployed from");
            }
        }
        // and those of the copies that the previous result used: the run gives up there what it no longer uses
        Set<String> previous = replaced.contains(outRoot) ? recordedUses(outRoot) : null;
        for (String used : previous == null ? Set.<String>of() : previous) {
            Path copies;
            try {
                copies = ExternalCopies.directoryOf(Paths.get(used));
            } catch (java.nio.file.InvalidPathException e) {
                continue;
            }
            ctx.previousUses.add(used);
            if (copies != null && Files.isWritable(copies)) {
                ctx.lock(copies, ExternalCopies.LOCK, "a directory of copies that the previous result used");
            }
        }
        ctx.outputDirs.addAll(owned);
        if (!o.dryRun) {
            // --force: the previous result is set aside, not written over, so that nothing of it stays behind; it is
            // removed when the new result is complete (commit) and put back if the run fails (rollback)
            for (Path p : replaced) {
                setAside(p);
            }
            for (Path p : owned) {
                if (!replaced.contains(p)) {
                    // a new output: what the run writes there goes again if it fails (the directory itself, when the
                    // run created it, goes with its lock)
                    Set<String> kept = new HashSet<>();
                    for (Path e : FileUtil.list(p)) {
                        kept.add(FileUtil.fileName(e));
                    }
                    ctx.replacements.onRollback(() -> {
                        for (Path e : FileUtil.list(p)) {
                            if (!kept.contains(FileUtil.fileName(e))) {
                                FileUtil.deleteTree(e);
                            }
                        }
                    });
                }
                Path marker = p.resolve(MARKER);
                ctx.replacements.writing(marker);
                FileUtil.write(marker, marker(p, null));
            }
        }
    }

    /**
     * What the migration reads besides the installation itself, and what the new configuration may keep using from
     * there: the app bases, legacy app bases and xmlBase directories of the Hosts, the applications that context
     * descriptors point to, and what catalina.properties adds to the class loaders from elsewhere.
     */
    private List<WebappMigrator.SourceLocation> whatTheMigrationReads() throws IOException {
        TomcatInstallation src = ctx.source;
        List<WebappMigrator.SourceLocation> reads = new ArrayList<>();
        Path serverXml = src.conf.resolve("server.xml");
        if (Files.isRegularFile(serverXml)) {
            WebappMigrator webapps = new WebappMigrator(ctx, src.base, src.conf, ctx.outBase, outConf, pathMap);
            List<WebappMigrator.HostInfo> hosts = webapps.readHosts(FileUtil.read(serverXml));
            for (WebappMigrator.HostInfo host : hosts) {
                // Both directories are read to discover deployments, and can themselves be in a managed output.
                protectInput(host.srcAppBase, "appBase of Host " + host.name);
                protectInput(host.srcXmlBase, "xmlBase of Host " + host.name);
            }
            reads.addAll(webapps.sourceLocations(hosts));
        }
        Path cp = src.conf.resolve("catalina.properties");
        if (Files.isRegularFile(cp)) {
            reads.addAll(LibMigrator.loaderLocations(ctx, FileUtil.read(cp)));
        }
        for (WebappMigrator.SourceLocation location : reads) {
            protectInput(location.path, location.what);
        }
        return reads;
    }

    /** The lock that a run holds on each output while it may change it. */
    public static final String LOCK = MARKER + ".lock";

    /**
     * Whether the marker in {@code dir} says that migrate created this very directory: a copy of an output, a
     * directory that only holds reports or a CATALINA_HOME that a migration used is not one.
     */
    public static boolean createdByMigrate(Path dir) throws IOException {
        Path marker = dir.resolve(MARKER);
        if (!Files.isRegularFile(marker, java.nio.file.LinkOption.NOFOLLOW_LINKS) || Files.size(marker) > (1 << 20)) {
            return false;
        }
        // the marker of an output, not the manifest of a directory of copies, and naming this very directory
        List<String> lines = FileUtil.read(marker).lines().collect(java.util.stream.Collectors.toList());
        return !lines.isEmpty() && OUTPUT_HEADERS.matcher(lines.get(0)).matches()
                && lines.contains("directory: " + dir.toRealPath());
    }

    /** The first line of the marker of an output. */
    private static final String OUTPUT_HEADER = "tomcat-upgrader created this directory as the output of migrate. "
            + "migrate --force replaces what it holds,";
    /** The first lines of the markers of all builds: the earliest ones named their version after the tool. */
    private static final java.util.regex.Pattern OUTPUT_HEADERS = java.util.regex.Pattern.compile(
            "tomcat-upgrader( \\S+)? created this directory as the output of migrate\\. migrate --force replaces what it "
                    + "holds,");
    /** Starts the list of the copies of external applications that an output uses. */
    private static final String USES = "The configuration here uses these copies of external applications, which the "
            + "migrations that share their directories keep for it:";
    private static final String USE = "uses: ";

    /** The marker of the output {@code dir}, with the copies that it uses (when known). */
    private static String marker(Path dir, java.util.Collection<String> uses) throws IOException {
        StringBuilder text = new StringBuilder(OUTPUT_HEADER).append("\nexcept the entries whose names start with a "
                + "dot, as long as this file names the directory:\ndirectory: ").append(dir.toRealPath()).append('\n');
        if (uses != null) {
            text.append(USES).append('\n');
            for (String u : uses) {
                text.append(USE).append(u).append('\n');
            }
        }
        return text.toString();
    }

    /**
     * What the output that holds the CATALINA_BASE {@code base} records about the copies of external applications that
     * it uses: their real paths, or null when nothing says so (no output of migrate is there any more, or an earlier
     * build made it).
     */
    public static Set<String> recordedUses(Path base) throws IOException {
        if (!Files.isDirectory(base)) {
            return null;
        }
        for (Path d = base.toRealPath(); d != null; d = d.getParent()) {
            if (createdByMigrate(d)) {
                List<String> lines = FileUtil.read(d.resolve(MARKER)).lines().collect(java.util.stream.Collectors
                        .toList());
                if (!lines.contains(USES)) {
                    return null;
                }
                Set<String> uses = new HashSet<>();
                for (String line : lines) {
                    if (line.startsWith(USE)) {
                        uses.add(line.substring(USE.length()));
                    }
                }
                return uses;
            }
        }
        return null;
    }

    /**
     * Where the copies of external applications go: apart from what the migration reads, from the outputs and from
     * other outputs and directories of copies around it.
     */
    private void checkExternalAppsLocation(Path dir, List<WebappMigrator.SourceLocation> reads,
            java.util.Collection<Path> outputs) throws IOException {
        FileUtil.requireDirectory(dir, "--external-apps-dir");
        for (Path in : inputs()) {
            FileUtil.requireSeparatePaths(in, dir);
        }
        Path n = FileUtil.real(dir);
        for (Path out : outputs) {
            Path ro = FileUtil.real(out);
            if (n.equals(ro)) {
                throw new IllegalArgumentException("--external-apps-dir " + dir + " is the output itself: give a "
                        + "directory of its own, or none for external-apps/ in the output");
            }
            if (n.startsWith(ro)) {
                throw new IllegalArgumentException("--external-apps-dir " + dir + " is inside the output " + out
                        + ", which migrate --force replaces as a whole, with the copies of other migrations there: give "
                        + "a directory outside it");
            }
            if (ro.startsWith(n)) {
                throw new IllegalArgumentException("--external-apps-dir " + dir + " contains the output " + out
                        + ": give a directory of its own");
            }
        }
        for (WebappMigrator.SourceLocation s : reads) {
            Path r = FileUtil.real(s.path);
            if (n.startsWith(r)) {
                throw new IllegalArgumentException("--external-apps-dir " + dir + " is inside " + s.path + ", "
                        + s.what + ": give a directory outside it");
            }
            // applications may be deployed from copies there; nothing else the migration reads is there
            if (r.startsWith(n) && !s.application) {
                throw new IllegalArgumentException("--external-apps-dir " + dir + " contains " + s.path + ", "
                        + s.what + ": give a directory of its own");
            }
        }
        // An older release left lock files in shared stores. Reject a known wrong location before taking its lock.
        requireNotInside(dir, "--external-apps-dir " + dir);
    }

    /** The directory for copies of external applications: locked for the run, and no output nor leftover there. */
    private void checkExternalAppsContents(Path dir) throws IOException {
        ctx.lock(dir, ExternalCopies.LOCK, "--external-apps-dir");
        checkOtherWriter(dir, LOCK);
        requireNotInside(dir, "--external-apps-dir " + dir);
        if (Files.isDirectory(dir) && createdByMigrate(dir)) {
            throw new IOException("--external-apps-dir " + dir + " is the output of a migration (" + MARKER
                    + "): give a directory of its own");
        }
        if (Files.exists(dir.resolve(PREVIOUS), java.nio.file.LinkOption.NOFOLLOW_LINKS)) {
            throw new IOException(dir.resolve(PREVIOUS) + " holds what an interrupted migration was replacing: "
                    + "move it back into " + dir + ", or remove it, and run again");
        }
        if (Files.isDirectory(dir)) {
            requireNothingOfOthers(dir, "--external-apps-dir");
        }
        FileUtil.requireNoLinksInto(dir, inputs());
    }

    /** A run may have claimed this directory before it has written its marker or manifest. */
    private static void checkOtherWriter(Path dir, String lock) throws IOException {
        DirectoryLock.probe(dir, lock, "Another migration is using " + dir + ": run them one after the other");
    }

    /**
     * {@code p} must not lie in the output of another migration, which migrate --force replaces as a whole, nor in a
     * directory of copies that migrations share.
     */
    private static void requireNotInside(Path p, String label) throws IOException {
        for (Path a = FileUtil.real(p).getParent(); a != null; a = a.getParent()) {
            checkOtherWriter(a, LOCK);
            checkOtherWriter(a, ExternalCopies.LOCK);
            if (createdByMigrate(a)) {
                throw new IOException(label + " is inside " + a + ", the output of another migration, which migrate "
                        + "--force replaces as a whole: choose a directory outside it");
            }
            if (ExternalCopies.managesCopies(a)) {
                throw new IOException(label + " is inside " + a + ", a directory of copies of external applications "
                        + "that migrations share: choose a directory outside it");
            }
        }
    }

    /**
     * A previous result that --force replaces must not hold the output of another migration or a directory of copies
     * that migrations share (an earlier build allowed one there): replacing it would take them away.
     */
    private static void requireNothingOfOthers(Path output, String label) throws IOException {
        Path root = output.toRealPath();
        Files.walkFileTree(root, new java.nio.file.SimpleFileVisitor<Path>() {
            @Override
            public java.nio.file.FileVisitResult preVisitDirectory(Path dir,
                    java.nio.file.attribute.BasicFileAttributes attrs) throws IOException {
                if (dir.equals(root)) {
                    return java.nio.file.FileVisitResult.CONTINUE;
                }
                checkOtherWriter(dir, LOCK);
                checkOtherWriter(dir, ExternalCopies.LOCK);
                if (createdByMigrate(dir)) {
                    throw new IOException(label + " " + output + " holds " + dir + ", the output of another migration: "
                            + "move it out of " + output + " first");
                }
                if (ExternalCopies.managesCopies(dir)) {
                    throw new IOException(label + " " + output + " holds " + dir + ", a directory of copies of external "
                            + "applications that migrations share: move it out of " + output + " first");
                }
                return java.nio.file.FileVisitResult.CONTINUE;
            }

            @Override
            public java.nio.file.FileVisitResult visitFileFailed(Path file, IOException exc) throws IOException {
                throw new IOException("Cannot check " + label + " " + output + ": " + exc.getMessage(), exc);
            }
        });
    }

    /**
     * {@code s}, which the migration reads, must be neither in the output {@code dir}, which migrate --force replaces,
     * nor around it.
     */
    private static void requireApart(Path dir, WebappMigrator.SourceLocation s) throws IOException {
        Path r = FileUtil.real(s.path);
        Path d = FileUtil.real(dir);
        if (r.startsWith(d)) {
            throw new IllegalArgumentException(Character.toUpperCase(s.what.charAt(0)) + s.what.substring(1) + " is "
                    + s.path + ", inside the output " + dir + ", which migrate --force replaces as a whole: move it out "
                    + "of there first");
        }
        if (d.startsWith(r)) {
            throw new IllegalArgumentException("The output " + dir + " is inside " + s.path + ", " + s.what
                    + ", which the migration reads: choose a directory outside it");
        }
    }

    /**
     * Moves the previous result in {@code dir} into {@link #PREVIOUS}, all of it or nothing. On rollback, what the run
     * wrote there goes (also the entries starting with a dot that it added) and the previous result comes back; on
     * commit, the previous result goes.
     */
    private void setAside(Path dir) throws IOException {
        Log.info("Setting the previous result in %s aside until the new one is complete", dir);
        Set<String> kept = new HashSet<>();
        for (Path p : FileUtil.list(dir)) {
            if (FileUtil.fileName(p).startsWith(".")) {
                kept.add(FileUtil.fileName(p));
            }
        }
        Path previous = Files.createDirectory(dir.resolve(PREVIOUS));
        List<Path> moved = new ArrayList<>();
        try {
            for (Path p : FileUtil.list(dir)) {
                if (!FileUtil.fileName(p).startsWith(".")) {
                    moved.add(Files.move(p, previous.resolve(FileUtil.fileName(p)),
                            java.nio.file.StandardCopyOption.ATOMIC_MOVE));
                }
            }
        } catch (IOException | RuntimeException e) {
            for (Path p : moved) {
                Files.move(p, dir.resolve(FileUtil.fileName(p)), java.nio.file.StandardCopyOption.ATOMIC_MOVE);
            }
            Files.delete(previous);
            throw new IOException("Could not set the previous result in " + dir + " aside: " + e.getMessage(), e);
        }
        ctx.replacements.onRollback(() -> {
            for (Path p : FileUtil.list(dir)) {
                String name = FileUtil.fileName(p);
                if (!kept.contains(name) && !name.equals(PREVIOUS)) {
                    FileUtil.deleteTree(p);
                }
            }
            for (Path p : FileUtil.list(previous)) {
                Files.move(p, dir.resolve(FileUtil.fileName(p)), java.nio.file.StandardCopyOption.ATOMIC_MOVE);
            }
            Files.delete(previous);
            Log.info("The previous result in %s is back in place", dir);
        });
        ctx.replacements.onCommit(() -> FileUtil.deleteTree(previous));
    }

    /** The run succeeded: removes what it replaced. */
    public void commit() {
        ctx.replacements.commit();
    }

    /** The run failed: removes what it wrote in place of earlier results, and puts those back. */
    public void rollback() {
        ctx.replacements.rollback();
    }

    /** Where an output goes: apart from what the migration reads, and from other outputs and directories of copies. */
    private void checkOutputLocation(Path output, List<WebappMigrator.SourceLocation> reads) throws IOException {
        FileUtil.requireDirectory(output, "Output");
        for (Path in : inputs()) {
            FileUtil.requireSeparatePaths(in, output);
        }
        for (WebappMigrator.SourceLocation s : reads) {
            requireApart(output, s);
        }
        requireNotInside(output, "Output " + output);
    }

    /**
     * What an output holds: locked for the run, it is empty unless --force replaces a previous result of migrate
     * there, which holds nothing of other migrations.
     */
    private void checkOutputContents(Path output, String what) throws IOException {
        ctx.lock(output, LOCK, what);
        checkOtherWriter(output, ExternalCopies.LOCK);
        requireNotInside(output, "Output " + output);
        boolean managed = createdByMigrate(output);
        if (managed) {
            MarkerLock.requireNoReaders(output.resolve(MARKER), "Another migration is reading " + output + " (" + what
                    + "): run them one after the other");
        }
        if (Files.isDirectory(output) && ExternalCopies.isCopiesDirectory(output)) {
            throw new IOException("Output directory " + output + " holds copies of external applications ("
                    + ExternalCopies.MANIFEST + "), which other migrations may use: choose another directory");
        }
        if (Files.isDirectory(output) && FileUtil.list(output).stream()
                .anyMatch(p -> !FileUtil.fileName(p).startsWith("."))) {
            if (!o.force) {
                throw new IOException("Output directory " + output + " is not empty (use --force to replace a "
                        + "previous result of migrate)");
            }
            if (!managed) {
                throw new IOException("Output directory " + output + " is not empty, and nothing shows that "
                        + "migrate created it (" + MARKER + " naming this directory): empty it or choose another "
                        + "directory");
            }
            requireNothingOfOthers(output, "Output");
            replaced.add(output);
        }
        owned.add(output);
        if (Files.exists(output.resolve(PREVIOUS), java.nio.file.LinkOption.NOFOLLOW_LINKS)) {
            throw new IOException(output.resolve(PREVIOUS) + " holds what an interrupted migration was replacing: "
                    + "move it back into " + output + ", or remove it, and run again");
        }
        FileUtil.requireNoLinksInto(output, inputs());
    }

    /** What the migration reads and never writes: the installation with its scripts and units, the target home. */
    private List<Path> inputs() {
        TomcatInstallation src = ctx.source;
        List<Path> in = new ArrayList<>(List.of(src.base, src.home, src.conf));
        in.addAll(src.envFiles);
        in.addAll(src.systemdUnits);
        for (Path p : new Path[] {o.targetHome, o.targetDist, o.systemdUnit, o.windowsServiceExport}) {
            if (p != null && Files.exists(p)) {
                in.add(p);
            }
        }
        return in;
    }

    /** A separate CATALINA_BASE given --target-home runs on that installation, which is never written to. */
    private boolean sharedTargetHome() {
        return o.targetHome != null && ctx.outHome.equals(o.targetHome.toAbsolutePath().normalize());
    }

    private void prepareTargetHome(Distribution dist) throws IOException {
        TomcatInstallation src = ctx.source;
        boolean windows = src.layout == Layout.WINDOWS;
        if (src.layout == Layout.DEBIAN || src.layout == Layout.RPM) {
            if (Files.isRegularFile(ctx.outHome.resolve("lib/catalina.jar"))) {
                stockHome = ctx.outHome;
            } else if (o.targetHome != null) {
                stockHome = o.targetHome;
            } else {
                stockHome = Files.createTempDirectory("tomcat-stock-");
                dist.install(ctx.targetVersion, o.targetDist, stockHome, false);
            }
            Files.createDirectories(outConf);
            Files.createDirectories(ctx.outBase);
            return;
        }
        Path home = ctx.outHome;
        if (sharedTargetHome()) {
            stockHome = home;
        } else {
            ownsHome = true;
            if (o.targetHome != null) {
                Log.info("Copying %s to %s", o.targetHome, home);
                FileUtil.copyIntoOutput(o.targetHome, home);
            } else {
                dist.install(ctx.targetVersion, o.targetDist, home, windows);
            }
            stockHome = home;
            report.step("Installed Tomcat " + ctx.targetVersion + " into " + home);
        }
        if (src.separateBase()) {
            Files.createDirectories(ctx.outBase);
        }
    }

    // ------------------------------------------------------------------ findings independent of files

    private void generalFindings() {
        if (ctx.toJakarta()) {
            ctx.add(Rules.JAKARTA.finding(Severity.INFO).message("Tomcat " + ctx.targetVersion.line() + " implements "
                    + ctx.targetVersion.eeLevel() + ": every javax.servlet/jsp/el/websocket based application and "
                    + "server library must be converted to jakarta.*").build());
        }
        if (ctx.crossed(Rules.SECURITY_MANAGER.since())) {
            ctx.add(Rules.SECURITY_MANAGER.finding(Severity.INFO).message("Tomcat 11 cannot run under a "
                    + "SecurityManager (catalina.policy, -security and SECURITY_MANAGER=true are dropped)").build());
        }
        String[][] behaviour = {
            {"10.0.0-M1", "conf/web.xml sets UTF-8 as default request and response encoding"},
            {"10.0.0-M1", "log files are only created once something is written to them"},

            {"10.1.0-M5", "after a committed response hits an error page the connection is closed immediately"},
            {"10.1.0-M1", "requests using the 'identity' transfer encoding are rejected with 501"},
            {"10.1.0-M2", "ServletContext.getResourcePaths() skips symbolic links unless allowLinking=true"},
            {"10.1.0-M7", "HttpServlet.doHead() now calls doGet() (legacy behaviour: init-param "
                    + "jakarta.servlet.http.legacyDoHead=true)"},
            {"11.0.0-M3", "HEAD responses no longer include headers that are only known while generating content"},
            {"11.0.0-M1", "quotes in quoted cookie values are part of the value (RFC 6265)"},
            {"11.0.0-M1", "byte-to-character conversion errors now throw exceptions"},
            {"11.0.0-M11", "invalid request parameters or exceeded parameter limits now throw exceptions from "
                    + "getParameter()"},
            {"11.0.0-M3", "the docs and examples web applications are limited to localhost by default"}};
        for (String[] b : behaviour) {
            if (ctx.crossed(Since.of(b[0]))) {
                ctx.add(Rules.BEHAVIOUR.finding(Severity.INFO).message("Behaviour change (" + b[0].replaceAll("-M\\d+",
                        "") + "): " + b[1]).build());
            }
        }
        // Changes made in patch releases of each line (the first version per line is listed).
        String[][] patchReleases = {
            {"9.0.51,10.0.9,10.1.0-M3", "Tomcat no longer adds an Expires header for a CONFIDENTIAL "
                    + "transport-guarantee (Cache-Control: private only); set caching headers in the application if "
                    + "you relied on it"},
            {"9.0.53,10.0.11,10.1.0-M5", "multipart uploads in progress are buffered with java.nio.file.Files: give "
                    + "the JVM enough direct memory (-XX:MaxDirectMemorySize) for concurrent uploads"},
            {"9.0.49,10.0.8,10.1.0-M2", "HTTP/2 overhead protection is stricter (overheadCountFactor 10): clients "
                    + "that send many small or empty frames may be disconnected"},
            {"9.0.68,10.1.1,11.0.0-M1", "requests with a malformed Content-Length header are always rejected (400)"},
            {"9.0.71,10.1.5,11.0.0-M2", "AccessLogValve writes UTF-8 unless an encoding is set (was the platform "
                    + "encoding)"},
            {"9.0.74,10.1.8,11.0.0-M5", "new installations set maxParameterCount=\"1000\" in server.xml; connectors "
                    + "without the attribute keep the code default"},
            {"9.0.76,10.1.10,11.0.0-M7", "HttpHeaderSecurityFilter no longer sends X-XSS-Protection by default"},
            {"9.0.90,10.0.0-M1", "request and response objects are discarded after each request (discardFacades="
                    + "true): code that keeps them beyond the request gets NullPointerException"},
            {"9.0.94,10.1.29,11.0.0-M25", "log handlers without an explicit level now publish every level, so "
                    + "loggers set to FINE/FINEST produce output"},
            {"9.0.98,10.1.34,11.0.2", "the default servlet rejects range requests with overlapping ranges (416)"},
            {"9.0.110,10.1.46,11.0.12", "strong ETags (useStrongETags) are SHA-256 based; caches see new ETags once"}};
        for (String[] b : patchReleases) {
            Since since = Since.of(b[0].split(","));
            if (ctx.crossed(since)) {
                ctx.add(Rules.BEHAVIOUR.finding(Severity.INFO).message("Behaviour change ("
                        + since.versionFor(ctx.targetVersion).replaceAll("-M\\d+", "") + "): " + b[1]).build());
            }
        }
        io.github.tomcatupgrader.security.SecurityFindings.report(ctx, ctx.sourceVersion, ctx.targetVersion, null);
        knownBadReleases();
    }

    /** Releases the migration guides say to avoid for some configurations. */
    private void knownBadReleases() {
        String t = ctx.targetVersion.toString();
        if (t.equals("9.0.109") || t.equals("10.1.45")) {
            boolean fileStore = false;
            try {
                for (String f : new String[] {"server.xml", "context.xml"}) {
                    java.nio.file.Path p = ctx.source.conf.resolve(f);
                    fileStore |= java.nio.file.Files.isRegularFile(p) && FileUtil.read(p).contains("FileStore");
                }
            } catch (IOException e) {
                Log.debug("Cannot read configuration: %s", e.getMessage());
            }
            ctx.add(Rules.BEHAVIOUR.finding(fileStore ? Severity.ERROR : Severity.INFO).message("Tomcat " + t
                    + " was released without some FileStore support classes" + (fileStore ? " and this installation "
                            + "uses FileStore: choose another release" : "; avoid it if you use FileStore sessions"))
                    .build());
        }
        if (t.equals("9.0.96")) {
            ctx.add(Rules.BEHAVIOUR.finding(Severity.WARNING).message("JSPs compiled before 9.0.96 are not binary "
                    + "compatible with 9.0.96 (fixed in 9.0.97): prefer 9.0.97+ or recompile precompiled JSPs").build());
        }
    }

    // ------------------------------------------------------------------ scripts and services

    private void collectSystemProperties() throws IOException {
        for (Path f : ctx.source.envFiles) {
            for (String tok : JvmOptionMigrator.tokenize(FileUtil.read(f).replace('"', ' ').replace('\'', ' '))) {
                if (tok.startsWith("-D") && tok.contains("=")) {
                    String kv = tok.substring(2);
                    ctx.properties.putIfAbsent(kv.substring(0, kv.indexOf('=')), kv.substring(kv.indexOf('=') + 1));
                }
            }
        }
    }

    /** Migrated scripts, units and service settings, for the OpenText checks. */
    private final List<io.github.tomcatupgrader.vendor.OpenTextChecks.Text> migratedEnv = new ArrayList<>();
    private String oldServiceName;
    private String newServiceName;

    private void scripts() throws IOException {
        TomcatInstallation src = ctx.source;
        EnvScriptMigrator env = new EnvScriptMigrator(ctx, pathMap);
        for (Path f : src.envFiles) {
            String name = FileUtil.fileName(f);
            Path dest;
            if (!f.startsWith(src.base) && f.startsWith(src.home) && !ownsHome) {
                // The new CATALINA_HOME is shared or package-managed and is not written to. catalina.sh and
                // catalina.bat read CATALINA_BASE/bin first, so the script moves there - unless the old CATALINA_BASE
                // had its own, which took precedence over this one.
                if (Files.isRegularFile(src.base.resolve("bin").resolve(name))) {
                    ctx.add(Rules.ENV_FILE.finding(Severity.INFO).file("CATALINA_HOME/bin/" + name).message("Not "
                            + "carried over: CATALINA_BASE/bin/" + name + " took precedence over it, and the new "
                            + "CATALINA_HOME " + ctx.outHome + " is not written to").build());
                    continue;
                }
                dest = ctx.outBase.resolve("bin").resolve(name);
                ctx.add(Rules.ENV_FILE.finding(Severity.INFO).file("CATALINA_HOME/bin/" + name).fixed(true)
                        .message("Placed in the new CATALINA_BASE/bin, which catalina scripts read first, because the "
                                + "new CATALINA_HOME " + ctx.outHome + " is not written to").build());
            } else if (f.startsWith(src.base) || f.startsWith(src.home)) {
                dest = (f.startsWith(src.base) ? ctx.outBase : ctx.outHome).resolve("bin").resolve(name);
            } else if (src.layout == Layout.DEBIAN && f.startsWith(src.root.resolve("etc/default"))) {
                dest = outRoot.resolve("etc/default/" + newPackage);
            } else if (f.startsWith(src.root)) {
                dest = outRoot.resolve(src.root.relativize(f).toString());
            } else {
                dest = outRoot.resolve(f.toString().replaceFirst("^/", ""));
            }
            FileUtil.Text t = FileUtil.readText(f);
            String label = f.toString();
            String migrated = name.toLowerCase().endsWith(".bat") ? env.migrateBatch(t.content, label)
                    : env.migrateShell(t.content, label);
            migratedEnv.add(new io.github.tomcatupgrader.vendor.OpenTextChecks.Text(label, t.content, migrated));
            if (!o.dryRun) {
                FileUtil.write(dest, t, migrated);
                if (name.endsWith(".sh")) {
                    FileUtil.makeExecutable(dest);
                }
                report.fileWritten(dest.toString());
            }
        }
        Map<String, String> repl = new LinkedHashMap<>(pathMap);
        if (newPackage != null && src.packageName != null && !newPackage.equals(src.packageName)) {
            repl.put(src.packageName, newPackage);
        }
        ServiceMigrator svc = new ServiceMigrator(ctx, repl);
        for (Path unit : src.systemdUnits) {
            boolean dropIn = unit.getParent().getFileName().toString().endsWith(".service.d");
            String relUnit = unit.startsWith(src.root) ? src.root.relativize(unit).toString()
                    : unit.toString().replaceFirst("^/", "");
            boolean vendor = relUnit.startsWith("lib/") || relUnit.startsWith("usr/lib/");
            if ((src.layout == Layout.DEBIAN || src.layout == Layout.RPM) && vendor && !dropIn) {
                // The package's own unit is replaced by the new package; local changes live in /etc.
                Log.debug("Skipping vendor unit %s", unit);
                continue;
            }
            String unitText = FileUtil.read(unit);
            String migrated = svc.migrateSystemdUnit(unitText, "/" + relUnit);
            migratedEnv.add(new io.github.tomcatupgrader.vendor.OpenTextChecks.Text("/" + relUnit, unitText, migrated));
            String rel = relUnit;
            if (newPackage != null && src.packageName != null) {
                rel = rel.replace(src.packageName, newPackage);
            }
            if (!o.dryRun) {
                Path dest = outRoot.resolve(src.layout == Layout.TARBALL ? "systemd/" + FileUtil.fileName(unit) : rel);
                FileUtil.write(dest, migrated);
                report.fileWritten(dest.toString());
            }
        }
        if (o.systemdUnit != null) {
            String unitText = FileUtil.read(o.systemdUnit);
            String migrated = svc.migrateSystemdUnit(unitText, o.systemdUnit.toString());
            migratedEnv.add(new io.github.tomcatupgrader.vendor.OpenTextChecks.Text(o.systemdUnit.toString(), unitText,
                    migrated));
            if (!o.dryRun) {
                Path dest = outRoot.resolve("systemd").resolve(FileUtil.fileName(o.systemdUnit));
                FileUtil.write(dest, migrated);
                report.fileWritten(dest.toString());
            }
        }
        windowsService(svc);
    }

    private void windowsService(ServiceMigrator svc) throws IOException {
        Path export = o.windowsServiceExport;
        if (export == null && ctx.source.windowsServiceExe != null && FileUtil.isWindows()) {
            export = exportRegistry();
        }
        if (export == null) {
            if (ctx.source.layout == Layout.WINDOWS) {
                ctx.add(Rules.WINDOWS_SERVICE.finding(Severity.WARNING).message("Windows service settings (JVM "
                        + "options, heap) live in the registry; export them with: reg export \"HKLM\\SOFTWARE\\"
                        + "Apache Software Foundation\\Procrun 2.0\\<ServiceName>\" service.reg /y  (or the "
                        + "WOW6432Node key) and pass --windows-service-export service.reg").build());
            }
            return;
        }
        FileUtil.Text t = FileUtil.readText(export);
        ServiceMigrator.ProcrunService old = ServiceMigrator.parseRegExport(t.content);
        String newName = o.serviceName != null ? o.serviceName : "Tomcat" + ctx.targetVersion.major();
        String script = svc.windowsInstallScript(old, newName, finalHome.toString(), finalBase.toString(),
                o.javaHome == null ? null : o.javaHome.toString(), export.toString());
        // procrun keeps JVM options hex-encoded in registry exports: compare the parsed options
        migratedEnv.add(new io.github.tomcatupgrader.vendor.OpenTextChecks.Text(export.toString(),
                String.join("\n", old.options), script));
        oldServiceName = old.name;
        newServiceName = newName;
        if (!o.dryRun) {
            Path dest = ctx.outBase.resolve("bin/install-service-" + newName + ".bat");
            FileUtil.write(dest, script);
            report.fileWritten(dest.toString());
        }
    }

    private Path exportRegistry() {
        String name = FileUtil.fileName(ctx.source.windowsServiceExe).replace(".exe", "");
        String svcName = Character.toUpperCase(name.charAt(0)) + name.substring(1);
        for (String key : new String[] {"HKLM\\SOFTWARE\\Apache Software Foundation\\Procrun 2.0\\" + svcName,
            "HKLM\\SOFTWARE\\WOW6432Node\\Apache Software Foundation\\Procrun 2.0\\" + svcName}) {
            try {
                Path out = Files.createTempFile("procrun-", ".reg");
                io.github.tomcatupgrader.util.Proc.Result r = io.github.tomcatupgrader.util.Proc.run(
                        List.of("reg", "export", key, out.toString(), "/y"), null, null, 30);
                if (r.ok()) {
                    return out;
                }
            } catch (IOException e) {
                Log.debug("reg export failed: %s", e.getMessage());
            }
        }
        return null;
    }

    private void writeApplyScript() throws IOException {
        StringBuilder sb = new StringBuilder();
        sb.append("#!/bin/sh\n# Generated by tomcat-upgrader. Copies the migrated files into place.\n")
                .append("# Install the ").append(newPackage).append(" package first (e.g. apt install ")
                .append(newPackage).append(").\nset -e\nSTAGING=\"$(cd \"$(dirname \"$0\")\" && pwd)\"\n")
                .append("STAMP=$(date +%Y%m%d%H%M%S)\n")
                .append("for d in etc var; do\n  [ -d \"$STAGING/$d\" ] || continue\n")
                .append("  (cd \"$STAGING\" && find \"$d\" -type f) | while read -r f; do\n")
                .append("    if [ -e \"/$f\" ]; then cp -p \"/$f\" \"/$f.pre-upgrade-$STAMP\"; fi\n")
                .append("    mkdir -p \"$(dirname \"/$f\")\"\n    cp -p \"$STAGING/$f\" \"/$f\"\n  done\ndone\n")
                .append("echo \"Done. Backups use the suffix .pre-upgrade-$STAMP\"\n");
        Path p = outRoot.resolve("apply.sh");
        FileUtil.write(p, sb.toString());
        FileUtil.makeExecutable(p);
        report.fileWritten(p.toString());
    }

    // ------------------------------------------------------------------ next steps

    private void nextSteps() {
        TomcatInstallation src = ctx.source;
        long errors = report.openErrors();
        if (errors > 0) {
            report.nextStep("Resolve the " + errors + " open error(s) listed under 'Action required'.");
        }
        if (ctx.targetJava == null || ctx.targetJava.feature() < ctx.targetVersion.minimumJava()) {
            report.nextStep("Install Java " + ctx.targetVersion.minimumJava() + "+ (Java 21 or 25 LTS recommended) and "
                    + "point JAVA_HOME of the new instance to it.");
        }
        if (o.dryRun) {
            report.nextStep("Run 'tomcat-upgrader migrate' with --output <dir> and omit --dry-run to write the "
                    + "migrated installation.");
            return;
        }
        switch (src.layout) {
            case DEBIAN:
                report.nextStep("Install the " + newPackage + " package, review the staged files under " + outRoot
                        + ", then run " + outRoot.resolve("apply.sh") + " as root.");
                report.nextStep("systemctl stop " + src.packageName + " && systemctl disable " + src.packageName
                        + " && systemctl enable --now " + newPackage);
                break;
            case RPM:
                report.nextStep("Upgrade the tomcat package, review the staged files under " + outRoot + ", then run "
                        + outRoot.resolve("apply.sh") + " as root and restart the service.");
                break;
            case WINDOWS:
                report.nextStep("Stop the old service, then run bin\\install-service-*.bat from the new installation "
                        + "(if generated) or bin\\service.bat install.");
                break;
            default:
                report.nextStep("Stop the old instance, start the new one with " + finalHome.resolve("bin/startup.sh")
                        + (src.separateBase() ? " (CATALINA_BASE=" + finalBase + ")" : "")
                        + ", and update service units or symlinks (see systemd/ if generated).");
        }
        if (!o.verify) {
            report.nextStep("Smoke-test the new instance: tomcat-upgrader verify --home " + ctx.outHome + " --base "
                    + ctx.outBase + (o.javaHome != null ? " --java-home " + o.javaHome : ""));
        }
        report.nextStep("Rollback: the old installation was not modified; stop the new instance and start the old "
                + "one again.");
    }

    /** Count of open errors, used for the exit code. */
    public long openErrors() {
        return report.openErrors();
    }

    static String sev(Finding f) {
        return f.severity().name();
    }
}
