package io.github.tomcatupgrader.config;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

import io.github.tomcatupgrader.bytecode.Namespaces;
import io.github.tomcatupgrader.core.Finding.Severity;
import io.github.tomcatupgrader.core.MigrationContext;
import io.github.tomcatupgrader.props.PropertiesFile;
import io.github.tomcatupgrader.rules.Rules;
import io.github.tomcatupgrader.text.Diff3;
import io.github.tomcatupgrader.util.FileUtil;
import io.github.tomcatupgrader.util.Log;
import io.github.tomcatupgrader.xml.XmlDocument;
import io.github.tomcatupgrader.xml.XmlElement;

/** Migrates the conf/ directory of an instance. */
public final class ConfMigrator {

    private static final Set<String> HANDLED = Set.of("server.xml", "context.xml", "web.xml", "catalina.properties",
            "logging.properties", "catalina.policy", "tomcat-users.xml", "tomcat-users.xsd", "jaspic-providers.xml",
            "jaspic-providers.xsd");

    private final MigrationContext ctx;
    /** Literal replacements for paths in context descriptors (e.g. Debian admin webapps). */
    private final Map<String, String> pathMap = new LinkedHashMap<>();

    public ConfMigrator(MigrationContext ctx, Map<String, String> pathMap) {
        this.ctx = ctx;
        if (pathMap != null) {
            this.pathMap.putAll(pathMap);
        }
    }

    /** Loads catalina.properties of the source so ${...} references can be resolved. */
    public static void loadProperties(MigrationContext ctx, Path srcConf) throws IOException {
        Path p = srcConf.resolve("catalina.properties");
        if (Files.isRegularFile(p)) {
            PropertiesFile pf = PropertiesFile.parse(FileUtil.read(p));
            for (String k : pf.keys()) {
                ctx.properties.put(k, pf.get(k));
            }
        }
        ctx.properties.putIfAbsent("catalina.base", ctx.source.base.toString());
        ctx.properties.putIfAbsent("catalina.home", ctx.source.home.toString());
    }

    /**
     * @param srcConf     the user's conf directory
     * @param stockTarget conf directory of the target distribution (stock files), may be null
     * @param outConf     where migrated files go
     */
    public void migrate(Path srcConf, Path stockTarget, Path outConf) throws IOException {
        if (!ctx.options.dryRun) {
            Files.createDirectories(outConf);
        }
        String tv = ctx.targetVersion.toString();
        // catalina.properties first: it may define system properties that become attributes elsewhere
        Path cp = srcConf.resolve("catalina.properties");
        if (Files.isRegularFile(cp)) {
            PropertiesMerger pm = new PropertiesMerger(ctx);
            String mine = FileUtil.read(cp);
            String merged = pm.merge(stock(ctx.sourceVersion, "catalina.properties"), mine,
                    targetStock(stockTarget, "catalina.properties", mine), "conf/catalina.properties");
            write(outConf.resolve("catalina.properties"), pm.postProcessCatalinaProperties(merged,
                    "conf/catalina.properties"));
        }
        Path lp = srcConf.resolve("logging.properties");
        if (Files.isRegularFile(lp)) {
            String mine = FileUtil.read(lp);
            write(outConf.resolve("logging.properties"), new PropertiesMerger(ctx).merge(
                    stock(ctx.sourceVersion, "logging.properties"), mine, targetStock(stockTarget,
                            "logging.properties", mine), "conf/logging.properties"));
        }
        Path sx = srcConf.resolve("server.xml");
        FileUtil.Text sxt = FileUtil.readText(sx);
        write(outConf.resolve("server.xml"), sxt, new ServerXmlMigrator(ctx).migrate(sxt.content, "conf/server.xml",
                ServerXmlMigrator.Kind.SERVER));
        Path cx = srcConf.resolve("context.xml");
        if (Files.isRegularFile(cx)) {
            FileUtil.Text cxt = FileUtil.readText(cx);
            write(outConf.resolve("context.xml"), cxt, new ServerXmlMigrator(ctx).migrate(cxt.content,
                    "conf/context.xml", ServerXmlMigrator.Kind.GLOBAL_CONTEXT));
        }
        Path wx = srcConf.resolve("web.xml");
        if (Files.isRegularFile(wx)) {
            String mine = FileUtil.read(wx);
            WebXmlMigrator wm = new WebXmlMigrator(ctx);
            String theirs = targetStock(stockTarget, "web.xml", null);
            String merged;
            if (theirs != null) {
                merged = wm.mergeConfWebXml(stock(ctx.sourceVersion, "web.xml"), mine, theirs, "conf/web.xml");
            } else {
                merged = mine;
                ctx.add(Rules.CONF_MERGE.finding(Severity.WARNING).file("conf/web.xml").message("No stock web.xml for "
                        + tv + " available; kept your file").build());
            }
            write(outConf.resolve("web.xml"), wm.applyRules(merged, "conf/web.xml", true));
        }
        policy(srcConf, stockTarget, outConf);
        for (String f : new String[] {"tomcat-users.xml", "jaspic-providers.xml"}) {
            Path p = srcConf.resolve(f);
            if (Files.isRegularFile(p)) {
                write(outConf.resolve(f), FileUtil.read(p));
            }
        }
        // everything else: context descriptors, keystores, custom files
        for (Path p : FileUtil.walkFiles(srcConf)) {
            String rel = FileUtil.rel(srcConf, p);
            if (HANDLED.contains(rel)) {
                continue;
            }
            Path dest = outConf.resolve(rel);
            if (rel.startsWith("policy.d/") && ctx.inTarget(Rules.SECURITY_MANAGER.since())) {
                // Debian builds catalina.policy from these fragments; without a SecurityManager they are unused.
                ctx.add(Rules.SECURITY_MANAGER.finding(Severity.INFO).file("conf/" + rel).fixed(true)
                        .message("Not carried over: Tomcat " + ctx.targetVersion.line() + " has no SecurityManager, "
                                + "so security policy fragments are not used").build());
                continue;
            }
            if (rel.endsWith(".xml") && rel.split("/").length == 3 && isContextDescriptor(p)) {
                FileUtil.Text pt = FileUtil.readText(p);
                String migrated = new ServerXmlMigrator(ctx).migrate(pt.content, "conf/" + rel,
                        ServerXmlMigrator.Kind.CONTEXT);
                write(dest, pt, mapDocBase(migrated, "conf/" + rel));
                continue;
            }
            if (isPackageLayout() && rel.matches("policy\\.d/0[1-4][^/]*\\.policy")) {
                // Fragments 01-04 belong to the package; the new package installs its own versions.
                Path template = ctx.source.home.resolve("etc").resolve(rel);
                boolean changed = Files.isRegularFile(template)
                        && !FileUtil.read(template).replace("\r\n", "\n").equals(FileUtil.read(p).replace("\r\n", "\n"));
                if (!changed) {
                    ctx.add(Rules.CONF_MERGE.finding(Severity.INFO).file("conf/" + rel).message("Packaged policy "
                            + "fragment left to the new package (local grants belong in policy.d/50local.policy)")
                            .build());
                    continue;
                }
                ctx.add(Rules.CONF_MERGE.finding(Severity.WARNING).file("conf/" + rel).message("You changed this "
                        + "packaged policy fragment; it was copied, compare it with the new package's version").build());
            }
            if (isPackageLayout() && isText(rel) && !pathMap.isEmpty()) {
                // Distribution package paths (/var/lib/tomcat9, /usr/share/tomcat9-admin ...) move with the package.
                FileUtil.Text pt = FileUtil.readText(p);
                String mapped = pt.content;
                for (Map.Entry<String, String> e : pathMap.entrySet()) {
                    mapped = mapped.replace(e.getKey(), e.getValue());
                }
                if (!mapped.equals(pt.content)) {
                    ctx.add(Rules.ENV_FILE.finding(Severity.INFO).file("conf/" + rel).fixed(true)
                            .message("Updated package paths for " + ctx.targetVersion.line()).build());
                }
                write(dest, pt, mapped);
                continue;
            }
            if (!ctx.options.dryRun) {
                FileUtil.copyFile(p, dest);
            }
            if (isText(rel) && ctx.toJakarta()) {
                String text = FileUtil.read(p);
                if (Namespaces.usesJavax(text, Namespaces.TOMCAT)) {
                    ctx.add(Rules.JAKARTA_IN_CONFIG.finding(Severity.WARNING).file("conf/" + rel)
                            .message("References javax.* classes provided by Tomcat; review whether they must become "
                                    + "jakarta.*").build());
                }
            }
        }
    }

    private String stock(io.github.tomcatupgrader.core.TomcatVersion v, String name) {
        String s = ctx.stock.get(v, name);
        if (s == null) {
            Log.warn("No stock %s for %s", name, v);
        } else if (!ctx.stock.isExact(v)) {
            Log.debug("Using stock %s of %s for %s", name, ctx.stock.resolve(v), v);
        }
        return s;
    }

    private String targetStock(Path stockTarget, String name, String fallback) throws IOException {
        if (stockTarget != null && Files.isRegularFile(stockTarget.resolve(name))) {
            return FileUtil.read(stockTarget.resolve(name));
        }
        String s = ctx.stock.get(ctx.targetVersion, name);
        return s != null ? s : fallback;
    }

    private void policy(Path srcConf, Path stockTarget, Path outConf) throws IOException {
        Path p = srcConf.resolve("catalina.policy");
        if (!Files.isRegularFile(p)) {
            return;
        }
        String mine = FileUtil.read(p);
        String base = ctx.stock.get(ctx.sourceVersion, "catalina.policy");
        boolean customized = base == null || !base.replace("\r\n", "\n").equals(mine.replace("\r\n", "\n"));
        if (ctx.inTarget(Rules.SECURITY_MANAGER.since())) {
            ctx.add(Rules.SECURITY_MANAGER.finding(customized ? Severity.WARNING : Severity.INFO).file("conf/catalina.policy")
                    .fixed(true).message("catalina.policy was not carried over: Tomcat " + ctx.targetVersion.line()
                            + " has no SecurityManager support" + (customized ? " (your file had custom grants)" : ""))
                    .build());
            return;
        }
        String theirs = targetStock(stockTarget, "catalina.policy", null);
        if (theirs == null || base == null) {
            write(outConf.resolve("catalina.policy"), mine);
            return;
        }
        Diff3.Result r = Diff3.merge(Diff3.lines(base), Diff3.lines(mine), Diff3.lines(theirs), "//");
        write(outConf.resolve("catalina.policy"), Diff3.join(r.lines, FileUtil.lineSeparator(theirs), true));
        if (customized) {
            ctx.add(Rules.CONF_MERGE.finding(r.conflicts > 0 ? Severity.WARNING : Severity.INFO)
                    .file("conf/catalina.policy").fixed(true).message("Merged your catalina.policy grants into the "
                            + ctx.targetVersion + " policy" + (r.conflicts > 0 ? " with " + r.conflicts
                                    + " conflict(s) marked with '// tomcat-upgrader'" : ""))
                    .build());
        }
    }

    /**
     * Migrates the context descriptors in {@code srcDir}, the xmlBase of a Host outside conf/&lt;engine&gt;/&lt;host&gt;,
     * into {@code outDir} of the new installation, the way the descriptors in conf/ are migrated. Other files there
     * are copied; Tomcat reads only the files of the directory itself.
     *
     * @param label how the findings name {@code srcDir}
     */
    public void migrateDescriptors(Path srcDir, Path outDir, String label) throws IOException {
        for (Path p : FileUtil.list(srcDir)) {
            if (!Files.isRegularFile(p)) {
                continue;
            }
            String fn = FileUtil.fileName(p);
            Path dest = outDir.resolve(fn);
            if (fn.endsWith(".xml") && isContextDescriptor(p)) {
                FileUtil.Text pt = FileUtil.readText(p);
                String migrated = new ServerXmlMigrator(ctx).migrate(pt.content, label + "/" + fn,
                        ServerXmlMigrator.Kind.CONTEXT);
                write(dest, pt, mapDocBase(migrated, label + "/" + fn));
            } else if (!ctx.options.dryRun) {
                FileUtil.copyFile(p, dest);
            }
        }
    }

    private static boolean isContextDescriptor(Path p) {
        try {
            String t = FileUtil.read(p);
            XmlDocument d = XmlDocument.parse(t);
            return d.root().is("Context");
        } catch (IOException | RuntimeException e) {
            return false;
        }
    }

    private String mapDocBase(String xml, String label) {
        if (pathMap.isEmpty()) {
            return xml;
        }
        XmlDocument d = XmlDocument.parse(xml);
        XmlElement root = d.root();
        String db = root.attr("docBase");
        if (db == null) {
            return xml;
        }
        String mapped = db;
        for (Map.Entry<String, String> e : pathMap.entrySet()) {
            mapped = mapped.replace(e.getKey(), e.getValue());
        }
        if (mapped.equals(db)) {
            return xml;
        }
        d.setAttr(root, "docBase", mapped);
        ctx.add(Rules.ENV_FILE.finding(Severity.INFO).file(label).fixed(true).message("docBase changed from " + db
                + " to " + mapped).build());
        return d.render();
    }

    private boolean isPackageLayout() {
        return ctx.source != null && (ctx.source.layout == io.github.tomcatupgrader.discovery.TomcatInstallation.Layout.DEBIAN
                || ctx.source.layout == io.github.tomcatupgrader.discovery.TomcatInstallation.Layout.RPM);
    }

    private static boolean isText(String rel) {
        String l = rel.toLowerCase();
        return l.endsWith(".xml") || l.endsWith(".properties") || l.endsWith(".conf") || l.endsWith(".config")
                || l.endsWith(".policy");
    }

    private void write(Path p, String content) throws IOException {
        if (!ctx.options.dryRun) {
            FileUtil.write(p, content);
            ctx.report.fileWritten(p.toString());
        }
    }

    private void write(Path p, FileUtil.Text like, String content) throws IOException {
        if (!ctx.options.dryRun) {
            FileUtil.write(p, like, content);
            ctx.report.fileWritten(p.toString());
        }
    }

    public static List<String> handledFiles() {
        return List.copyOf(HANDLED);
    }
}
