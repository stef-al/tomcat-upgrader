package io.github.tomcatupgrader.core;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import io.github.tomcatupgrader.discovery.JavaRuntime;
import io.github.tomcatupgrader.discovery.TomcatInstallation;
import io.github.tomcatupgrader.stock.StockConfig;

/** State shared by all migration steps of one run. */
public final class MigrationContext {

    /** An attribute to set on configuration elements, derived from a removed system property. */
    public static final class PendingAttribute {
        /** Element selector: Connector, Engine, Context, Manager, SingleSignOn, JspServlet, ContextParam. */
        public final String element;
        public final String attribute;
        public final String value;
        public final String origin;

        public PendingAttribute(String element, String attribute, String value, String origin) {
            this.element = element;
            this.attribute = attribute;
            this.value = value;
            this.origin = origin;
        }
    }

    public final Options options;
    public final Report report;
    /** What the run replaces in place: kept aside until it succeeds, put back if it fails. */
    public final io.github.tomcatupgrader.util.Replacements replacements =
            new io.github.tomcatupgrader.util.Replacements();
    public TomcatInstallation source;
    public TomcatVersion sourceVersion;
    public TomcatVersion targetVersion;
    /** CATALINA_HOME of the target distribution (stock files and stock webapps come from here). */
    public Path targetHome;
    /** Output CATALINA_HOME and CATALINA_BASE. Equal unless the source used a separate base. */
    public Path outHome;
    public Path outBase;
    /** The output directories that the run fills (and that --force may replace), once checked. */
    public final List<Path> outputDirs = new ArrayList<>();
    /**
     * The copies of external applications in directories of copies (--external-apps-dir) that the new configuration
     * uses, as their real paths: the marker of the output lists them, so that other migrations keep them.
     */
    public final java.util.Set<String> copiesInUse = new java.util.TreeSet<>();
    /** The copies that the previous result in the output used (--force), as its marker lists them. */
    public final java.util.Set<String> previousUses = new java.util.TreeSet<>();
    /** The lock files of the directories this run changes (held) or reads (checked in passing). */
    private final java.util.Set<Path> locks = new java.util.HashSet<>();
    /** Whether this run installs the new CATALINA_HOME and may write to it; false for a shared or packaged home. */
    public boolean homeWritable;
    /** In a dry run: the files of the target distribution that the migration would install as CATALINA_HOME. */
    public io.github.tomcatupgrader.stock.TargetContents plannedHome;
    public JavaRuntime targetJava;
    public StockConfig stock = StockConfig.bundled();
    /** catalina.properties values and -D options, used to resolve ${...} in configuration. */
    public final Map<String, String> properties = new LinkedHashMap<>();
    public final List<PendingAttribute> pendingAttributes = new ArrayList<>();
    /** OpenText applications and libraries recognized during the migration. */
    public final List<io.github.tomcatupgrader.vendor.OpenText.Detection> vendorApps = new ArrayList<>();

    public MigrationContext(Options options, Report report) {
        this.options = options;
        this.report = report;
    }

    /**
     * Takes the lock {@code name} of {@code dir}, which this run changes, until it is committed or rolled back; a dry
     * run, which changes nothing, only fails the same way when another migration holds it.
     *
     * @param what how the user named the directory, for the message
     * @throws java.io.IOException when another migration holds it
     */
    public void lock(Path dir, String name, String what) throws java.io.IOException {
        String busy = "Another migration is using " + dir + " (" + what + "): run them one after the other";
        if (options.dryRun) {
            if (lockFile(dir, name)) {
                io.github.tomcatupgrader.util.DirectoryLock.probe(dir, name, busy);
            }
            return;
        }
        List<Path> created = io.github.tomcatupgrader.util.DirectoryLock.createDirectories(dir);
        if (lockFile(dir, name)) {
            io.github.tomcatupgrader.util.DirectoryLock l = io.github.tomcatupgrader.util.DirectoryLock.take(dir, name,
                    busy, created);
            replacements.onFinish(l::release);
        }
    }

    /**
     * Fails when another migration changes {@code dir}, which this run reads: it holds the lock {@code name} there.
     */
    public void checkNotLocked(Path dir, String name, String what) throws java.io.IOException {
        if (lockFile(dir, name)) {
            io.github.tomcatupgrader.util.DirectoryLock.probe(dir, name, "Another migration is changing " + dir
                    + " (" + what + "): run them one after the other");
        }
    }

    /**
     * Whether the lock file {@code name} of {@code dir} is new to this run. A lock file is opened once only, whatever
     * path leads to it: closing a second channel to it would let go of the lock held through the first.
     */
    private boolean lockFile(Path dir, String name) throws java.io.IOException {
        Path d = java.nio.file.Files.isDirectory(dir) ? dir.toRealPath() : dir.toAbsolutePath().normalize();
        return locks.add(d.resolve(name));
    }

    public boolean crossed(Since since) {
        return since != null && since.crossed(sourceVersion, targetVersion);
    }

    public boolean inTarget(Since since) {
        return since != null && since.in(targetVersion);
    }

    public boolean toJakarta() {
        return !sourceVersion.isJakarta() && targetVersion.isJakarta();
    }

    /** Whether source and target are releases of the same line, e.g. 9.0.85 to 9.0.124 (a minor upgrade). */
    public boolean minor() {
        return sourceVersion != null && targetVersion != null && sourceVersion.line().equals(targetVersion.line());
    }

    /** JVM -X/-XX options are left as they are: a minor upgrade that does not know which Java will run it. */
    public boolean keepJvmOptions;

    public void add(Finding f) {
        report.add(f);
    }

    /** Resolves ${name} and ${name:-default} like Tomcat's digester does (unknown names are left as they are). */
    public String resolve(String value) {
        if (value == null || value.indexOf("${") < 0) {
            return value;
        }
        StringBuilder sb = new StringBuilder();
        int i = 0;
        while (i < value.length()) {
            int s = value.indexOf("${", i);
            if (s < 0) {
                sb.append(value.substring(i));
                break;
            }
            int e = value.indexOf('}', s);
            if (e < 0) {
                sb.append(value.substring(i));
                break;
            }
            sb.append(value, i, s);
            String expr = value.substring(s + 2, e);
            String def = null;
            int d = expr.indexOf(":-");
            if (d >= 0) {
                def = expr.substring(d + 2);
                expr = expr.substring(0, d);
            }
            String v = properties.get(expr);
            if (v == null) {
                v = System.getenv(expr.startsWith("env.") ? expr.substring(4) : "\u0000");
            }
            if (v == null) {
                v = def;
            }
            sb.append(v != null ? v : value.substring(s, e + 1));
            i = e + 1;
        }
        return sb.toString();
    }

    public String rel(Path p) {
        if (outBase != null && p.toAbsolutePath().normalize().startsWith(outBase.toAbsolutePath().normalize())) {
            return io.github.tomcatupgrader.util.FileUtil.rel(outBase, p);
        }
        if (source != null && p.toAbsolutePath().normalize().startsWith(source.base.toAbsolutePath().normalize())) {
            return io.github.tomcatupgrader.util.FileUtil.rel(source.base, p);
        }
        return p.toString();
    }
}
