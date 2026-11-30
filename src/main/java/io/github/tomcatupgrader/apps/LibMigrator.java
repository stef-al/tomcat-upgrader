package io.github.tomcatupgrader.apps;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

import io.github.tomcatupgrader.bytecode.ArchiveScanner;
import io.github.tomcatupgrader.bytecode.Namespaces;
import io.github.tomcatupgrader.core.Finding.Severity;
import io.github.tomcatupgrader.core.MigrationContext;
import io.github.tomcatupgrader.props.PropertiesFile;
import io.github.tomcatupgrader.rules.KnowledgeBase;
import io.github.tomcatupgrader.rules.Rules;
import io.github.tomcatupgrader.util.FileUtil;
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
        if (javax && ctx.toJakarta()) {
            if (!ctx.options.dryRun) {
                converter.convert(real, dest);
            }
            ctx.add(Rules.LIB_CONVERTED.finding(Severity.WARNING).file(where).fixed(!ctx.options.dryRun)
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
        if (!missing.isEmpty()) {
            ctx.add(Rules.CUSTOM_COMPONENT.finding(Severity.ERROR).file(where).message("Uses Tomcat classes that do not "
                    + "exist in " + ctx.targetVersion.line() + ": " + ArchiveScanner.summarize(missing, 6)
                    + "; rebuild this component against Tomcat " + ctx.targetVersion.line()).build());
        } else if (!internal.isEmpty()) {
            ctx.add(Rules.CUSTOM_COMPONENT.finding(Severity.WARNING).file(where).message("Custom Tomcat component "
                    + "(uses " + ArchiveScanner.summarize(internal, 4) + "); internal APIs are not binary compatible "
                    + "between major versions - recompile against Tomcat " + ctx.targetVersion.line()
                    + " and test").build());
        }
    }

    /** Reports class loader entries in catalina.properties that point outside the installation. */
    public void checkExternalLoaderPaths(String catalinaProperties, Path base, Path home) {
        PropertiesFile p = PropertiesFile.parse(catalinaProperties);
        for (String key : new String[] {"common.loader", "server.loader", "shared.loader"}) {
            String v = p.get(key);
            if (v == null) {
                continue;
            }
            for (String item : PropertiesFile.listItems(v)) {
                String raw = item.replace("\"", "");
                if (raw.contains("${catalina.base}") || raw.contains("${catalina.home}")) {
                    continue;
                }
                String path = ctx.resolve(raw);
                Path dir = Paths.get(path.replace("/*.jar", "").replace("\\*.jar", ""));
                List<String> javaxJars = new ArrayList<>();
                if (Files.isDirectory(dir)) {
                    try {
                        for (Path j : FileUtil.list(dir)) {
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
}
