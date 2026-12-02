package io.github.tomcatupgrader.apps;

import java.io.IOException;
import java.net.URI;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

import io.github.tomcatupgrader.bytecode.ArchiveScanner;
import io.github.tomcatupgrader.bytecode.ClassFile;
import io.github.tomcatupgrader.bytecode.Namespaces;
import io.github.tomcatupgrader.core.Finding.Severity;
import io.github.tomcatupgrader.core.MigrationContext;
import io.github.tomcatupgrader.props.PropertiesFile;
import io.github.tomcatupgrader.rules.KnowledgeBase;
import io.github.tomcatupgrader.rules.Rules;
import io.github.tomcatupgrader.util.FileUtil;
import io.github.tomcatupgrader.vendor.OpenText;
import io.github.tomcatupgrader.util.Log;

/** Migrates the server-level libraries a user added to lib/ (JDBC drivers, mail, custom valves and realms...). */
public final class LibMigrator {

    private final MigrationContext ctx;
    private final AppConverter converter;

    public LibMigrator(MigrationContext ctx) {
        this.ctx = ctx;
        this.converter = new AppConverter(ctx);
    }

    /** Migrates every non-stock jar of {@code fromLib} into {@code toLib}. */
    public void migrate(Path fromLib, Path toLib, String label) throws IOException {
        if (!Files.isDirectory(fromLib)) {
            return;
        }
        for (Path p : FileUtil.list(fromLib)) {
            String name = FileUtil.fileName(p);
            if (Files.isDirectory(p)) {
                if (!ctx.options.dryRun) {
                    FileUtil.copyTree(p, toLib.resolve(name));
                }
                continue;
            }
            if (!name.endsWith(".jar")) {
                if (!ctx.options.dryRun) {
                    FileUtil.copyFile(p, toLib.resolve(name));
                }
                continue;
            }
            if (Libraries.isStockLib(name)) {
                continue;
            }
            String where = label + "/" + name;
            if (Libraries.isVersionSpecificExtra(name)) {
                ctx.add(Rules.LIB_TOMCAT_SPECIFIC.finding(Severity.WARNING).file(where).message(name + " belongs to "
                        + "Tomcat " + ctx.sourceVersion.line() + " and was not copied; install the "
                        + ctx.targetVersion.line() + " equivalent if you still need it").build());
                continue;
            }
            migrateJar(p, toLib.resolve(name), where);
        }
    }

    private void migrateJar(Path src, Path dest, String where) throws IOException {
        Path real = src.toRealPath();
        ArchiveScanner.Result r = new ArchiveScanner(Namespaces.profile(ctx.options.profile)).scan(real);
        ArchiveScanner.JarInfo self = r.jars.isEmpty() ? null : r.jars.get(0);
        boolean javax = !r.javaxPackages.isEmpty();
        Libraries.Advice advice = self == null ? null : Libraries.adviceFor(self);
        internalChecks(r, where);
        OpenText.Detection vendor = ctx.options.vendorChecks ? OpenText.detectLib(FileUtil.fileName(src), r) : null;
        if (vendor != null) {
            ctx.vendorApps.add(vendor);
            ctx.add(Rules.VENDOR_APP.finding(javax && ctx.toJakarta() ? Severity.WARNING : Severity.INFO).file(where)
                    .message(vendor.label() + " server library" + (javax && ctx.toJakarta() ? ": converted below, but "
                            + "OpenText supports only its own releases on Tomcat " + ctx.targetVersion.line()
                            + "; replace it with the OpenText release for that line" : ", no javax APIs") + ". "
                            + OpenText.publishedFor(vendor.product, ctx.targetVersion.line()) + ".").build());
        }
        if (javax && ctx.toJakarta()) {
            if (!ctx.options.dryRun) {
                converter.convert(real, dest);
            }
            ctx.add(Rules.LIB_CONVERTED.finding(Severity.WARNING).file(where).fixed(true)
                    .message((ctx.options.dryRun ? "Would convert " : "Converted ") + FileUtil.fileName(src)
                            + " from javax to jakarta (uses " + ArchiveScanner.summarize(r.javaxPackages, 4) + ")")
                    .build());
            if (advice != null) {
                ctx.add(Rules.LIB_REPLACE.finding(Severity.INFO).file(where).message(advice.name + ": prefer "
                        + advice.jakartaRelease + " over a converted copy").build());
            }
        } else if (!ctx.options.dryRun) {
            FileUtil.copyFile(real, dest);
        }
    }

    private void internalChecks(ArchiveScanner.Result r, String where) {
        Set<String> missing = new LinkedHashSet<>();
        Set<String> internal = new LinkedHashSet<>();
        for (String c : r.classRefs.keySet()) {
            String cls = ctx.toJakarta() ? Namespaces.toJakarta(c) : c;
            if (!Namespaces.isTomcatInternal(cls) || r.definedClasses.contains(cls)) {
                continue;
            }
            if (cls.startsWith("org/apache/juli/logging/")) {
                continue;
            }
            if (!KnowledgeBase.tomcatClassExists(cls, ctx.targetVersion)) {
                missing.add(cls.replace('/', '.'));
            } else {
                internal.add(cls.replace('/', '.'));
            }
        }
        boolean stableOnly = !internal.isEmpty() && internal.stream().allMatch(LibMigrator::isStableApi);
        for (ClassFile.MemberRef m : r.memberRefs) {
            if (stableOnly && isStableApi(m.owner.replace('/', '.')) && (m.descriptor.contains("javax/")
                    || m.descriptor.contains("jakarta/"))) {
                stableOnly = false;
            }
        }
        if (!missing.isEmpty()) {
            ctx.add(Rules.CUSTOM_COMPONENT.finding(Severity.ERROR).file(where).message("Uses Tomcat classes that do not "
                    + "exist in " + ctx.targetVersion.line() + ": " + ArchiveScanner.summarize(missing, 6)
                    + "; rebuild this component against Tomcat " + ctx.targetVersion.line()).build());
        } else if (stableOnly && !ctx.minor()) {
            ctx.add(Rules.CUSTOM_COMPONENT.finding(Severity.INFO).file(where).message("Custom Tomcat component that "
                    + "uses only Tomcat's stable API (" + String.join(", ", ArchiveScanner.summarize(internal, 4))
                    + "): these "
                    + "org.apache.catalina interfaces exist in " + ctx.targetVersion.line() + " and the methods it calls "
                    + "take no javax/jakarta types; keep it and test it").build());
        } else if (!internal.isEmpty() && ctx.minor()) {
            ctx.add(Rules.CUSTOM_COMPONENT.finding(Severity.INFO).file(where).message("Custom Tomcat component "
                    + "(uses " + ArchiveScanner.summarize(internal, 4) + "); internal classes rarely change within "
                    + "a release line, but test it on " + ctx.targetVersion).build());
        } else if (!internal.isEmpty()) {
            ctx.add(Rules.CUSTOM_COMPONENT.finding(Severity.WARNING).file(where).message("Custom Tomcat component "
                    + "(uses " + ArchiveScanner.summarize(internal, 4) + "); internal APIs are not binary compatible "
                    + "between major versions - recompile against Tomcat " + ctx.targetVersion.line()
                    + " and test").build());
        }
    }

    /**
     * Whether a class belongs to the API Tomcat keeps stable within a release line: the interfaces directly in
     * org.apache.catalina (RELEASE-NOTES, "API Stability"), and JULI logging.
     */
    static boolean isStableApi(String dotted) {
        if (dotted.startsWith("org.apache.juli.logging.")) {
            return true;
        }
        return dotted.startsWith("org.apache.catalina.") && dotted.indexOf('.', "org.apache.catalina.".length()) < 0;
    }

    /**
     * The directories and jars from outside CATALINA_BASE and CATALINA_HOME that catalina.properties adds to the class
     * loaders: the new installation uses them where they are, like the old one.
     */
    public static List<WebappMigrator.SourceLocation> loaderLocations(MigrationContext ctx, String catalinaProperties) {
        List<WebappMigrator.SourceLocation> out = new ArrayList<>();
        PropertiesFile p = PropertiesFile.parse(catalinaProperties);
        for (String key : new String[] {"common.loader", "server.loader", "shared.loader"}) {
            String v = p.get(key);
            if (v == null) {
                continue;
            }
            for (String item : PropertiesFile.listItems(v)) {
                String raw = item.replace("\"", "").trim();
                Path path = localLoaderPath(ctx.resolve(raw));
                if (path != null && path.isAbsolute()) {
                    out.add(new WebappMigrator.SourceLocation(path, "the " + key + " entry " + raw
                            + " of conf/catalina.properties", false));
                }
            }
        }
        return out;
    }

    /** The local directory or jar Tomcat reads. Remote URLs have no local input to protect or scan. */
    private static Path localLoaderPath(String entry) {
        String path = entry;
        if (path.endsWith("/*.jar") || path.endsWith("\\*.jar")) {
            path = path.substring(0, path.length() - "*.jar".length());
        }
        try {
            if (path.regionMatches(true, 0, "file:", 0, 5)) {
                URI uri = URI.create(path);
                if ("localhost".equalsIgnoreCase(uri.getAuthority()) && uri.getRawQuery() == null
                        && uri.getRawFragment() == null) {
                    uri = URI.create("file:" + uri.getRawPath());
                }
                return Paths.get(uri).normalize();
            }
            return path.contains("://") ? null : Paths.get(path).normalize();
        } catch (IllegalArgumentException e) {
            return null;
        }
    }

    /**
     * Handles the class loader entries of catalina.properties: extra directories below CATALINA_BASE or
     * CATALINA_HOME (shared/lib, lib/ext, ...) are migrated like lib/; entries outside the installation are reported.
     *
     * @param ownsHome whether the new CATALINA_HOME was created by this run (otherwise it is not written to)
     */
    public void migrateLoaderPaths(String catalinaProperties, Path srcBase, Path srcHome, Path outBase, Path outHome,
            boolean ownsHome) throws IOException {
        PropertiesFile p = PropertiesFile.parse(catalinaProperties);
        java.util.Set<Path> done = new java.util.HashSet<>();
        for (String key : new String[] {"common.loader", "server.loader", "shared.loader"}) {
            String v = p.get(key);
            if (v == null) {
                continue;
            }
            for (String item : PropertiesFile.listItems(v)) {
                String raw = item.replace("\"", "").trim();
                boolean inBase = raw.startsWith("${catalina.base}");
                boolean inHome = raw.startsWith("${catalina.home}");
                if (inBase || inHome) {
                    String rel = raw.substring("${catalina.base}".length()).replace('\\', '/');
                    while (rel.startsWith("/")) {
                        rel = rel.substring(1);
                    }
                    String jar = null;
                    if (rel.endsWith("*.jar")) {
                        rel = rel.substring(0, rel.length() - 5);
                    } else if (rel.endsWith(".jar")) {
                        int slash = rel.lastIndexOf('/');
                        jar = rel.substring(slash + 1);
                        rel = slash < 0 ? "" : rel.substring(0, slash);
                    }
                    while (rel.endsWith("/")) {
                        rel = rel.substring(0, rel.length() - 1);
                    }
                    if (rel.isEmpty() || rel.equals("lib")) {
                        continue; // the regular lib/ migration covers these
                    }
                    Path srcRoot = inBase ? srcBase : srcHome;
                    Path src = srcRoot.resolve(rel).normalize();
                    if (!src.startsWith(srcRoot) || !Files.isDirectory(src) || !done.add(src.resolve(jar == null ? "" : jar))) {
                        continue;
                    }
                    boolean toBase = inBase || !ownsHome;
                    Path dest = (toBase ? outBase : outHome).resolve(rel);
                    String label = (inBase ? "CATALINA_BASE/" : "CATALINA_HOME/") + rel;
                    if (jar != null) {
                        if (Files.isRegularFile(src.resolve(jar))) {
                            migrateJar(src.resolve(jar), dest.resolve(jar), label + "/" + jar);
                        }
                    } else {
                        migrate(src, dest, label);
                        looseClasses(src, label);
                    }
                    ctx.add(Rules.LIB_EXTERNAL.finding(Severity.INFO).file("conf/catalina.properties").fixed(true)
                            .message((ctx.options.dryRun ? "Would migrate " : "Migrated ") + key + " entry " + raw
                                    + (inHome && !ownsHome ? " into the new CATALINA_BASE (the new CATALINA_HOME is "
                                            + "not written to; change the entry to ${catalina.base}/" + rel + ")"
                                            : ""))
                            .build());
                    continue;
                }
                Path dir = localLoaderPath(ctx.resolve(raw));
                List<String> javaxJars = new ArrayList<>();
                if (dir != null && (Files.isDirectory(dir) || Files.isRegularFile(dir))) {
                    try {
                        for (Path j : Files.isDirectory(dir) ? FileUtil.list(dir) : List.of(dir)) {
                            if (j.toString().endsWith(".jar")) {
                                ArchiveScanner.Result r = new ArchiveScanner(Namespaces.TOMCAT, 2000).scan(j);
                                if (!r.javaxPackages.isEmpty()) {
                                    javaxJars.add(FileUtil.fileName(j));
                                }
                            }
                        }
                    } catch (IOException e) {
                        Log.debug("Cannot scan %s: %s", dir, e.getMessage());
                    }
                }
                boolean bad = !javaxJars.isEmpty() && ctx.toJakarta();
                ctx.add(Rules.LIB_EXTERNAL.finding(bad ? Severity.ERROR : Severity.WARNING).file("conf/catalina.properties")
                        .message(key + " includes " + raw + " outside CATALINA_HOME/CATALINA_BASE; it is shared with "
                                + "the old installation" + (bad ? " and contains javax-based jars " + javaxJars
                                        + " that must be migrated (tomcat-upgrader can convert them: copy them to the "
                                        + "new lib/ directory first)" : "; check its jars for javax usage"))
                        .build());
            }
        }
    }

    /** Class files lying in a class loader directory are copied as they are; javax ones need conversion. */
    private void looseClasses(Path dir, String label) throws IOException {
        List<Path> javax = new ArrayList<>();
        for (Path f : FileUtil.walkFiles(dir)) {
            if (f.toString().endsWith(".class")) {
                java.util.regex.Pattern profile = Namespaces.profile(ctx.options.profile);
                for (String ref : io.github.tomcatupgrader.bytecode.ClassFile.parse(Files.readAllBytes(f)).classRefs()) {
                    if (Namespaces.usesJavax(ref, profile)) {
                        javax.add(f);
                        break;
                    }
                }
            }
        }
        if (!javax.isEmpty() && ctx.toJakarta()) {
            ctx.add(Rules.LIB_CONVERTED.finding(Severity.ERROR).file(label).message(javax.size() + " class file(s) use "
                    + "javax APIs and were copied unchanged; convert the directory with 'tomcat-upgrader convert "
                    + "--in <dir> --out <dir>' or package them as a jar").build());
        }
    }
}
