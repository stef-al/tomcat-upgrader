package io.github.tomcatupgrader.apps;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.security.CodeSource;
import java.util.ArrayList;
import java.util.Enumeration;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.jar.JarEntry;
import java.util.jar.JarFile;
import java.util.jar.JarOutputStream;

import org.apache.tomcat.jakartaee.Migration;

import io.github.tomcatupgrader.bytecode.ArchiveScanner;
import io.github.tomcatupgrader.bytecode.Namespaces;
import io.github.tomcatupgrader.config.ServerXmlMigrator;
import io.github.tomcatupgrader.config.WebXmlMigrator;
import io.github.tomcatupgrader.core.Finding.Severity;
import io.github.tomcatupgrader.core.MigrationContext;
import io.github.tomcatupgrader.core.Options;
import io.github.tomcatupgrader.core.Report;
import io.github.tomcatupgrader.rules.Rules;
import io.github.tomcatupgrader.util.FileUtil;
import io.github.tomcatupgrader.util.Log;
import io.github.tomcatupgrader.vendor.OpenText;
import io.github.tomcatupgrader.xml.XmlDocument;
import io.github.tomcatupgrader.xml.XmlElement;

/** Finds every deployed web application of an installation and migrates it. */
public final class WebappMigrator {

    public static final Set<String> STOCK_APPS = Set.of("ROOT", "docs", "examples", "manager", "host-manager");

    /** A Host from server.xml. */
    public static final class HostInfo {
        public String engine;
        public String name;
        public String appBase;
        /** The legacyAppBase of the new Host, relative to the new CATALINA_BASE. */
        public String legacyAppBase;
        public Path srcAppBase;
        public Path outAppBase;
        public Path srcLegacyAppBase;
        public Path outLegacyAppBase;
        public Path srcXmlBase;
        /** Engine and host, for directory names: host names are unique within an engine only. */
        String id;
        /** The legacy app base was not configured, so Tomcat uses webapps-javaee. */
        boolean defaultLegacyAppBase;
        /** The new Host gets legacyAppBase set once an application is placed there. */
        boolean setLegacyAppBase;
    }

    /** A deployable application. */
    public static final class AppEntry {
        public HostInfo host;
        public String name;
        public Path src;
        public String contextPath;
        public Path descriptor;
        public boolean external;
        /** Provided by a distribution package (tomcatN-admin and similar), not by the user. */
        public boolean packaged;
    }

    private final MigrationContext ctx;
    private final AppConverter converter;
    private final AppAnalyzer analyzer;
    private final Path srcBase;
    private final Path srcConf;
    private final Path outBase;
    private final Path outConf;
    private final Map<Path, Map<String, String>> pendingXmlPatches = new LinkedHashMap<>();
    /** Where applications were written, and from where: two different ones must not share a destination. */
    private final Map<Path, Path> destinations = new java.util.HashMap<>();

    public WebappMigrator(MigrationContext ctx, Path srcBase, Path srcConf, Path outBase, Path outConf) {
        this.ctx = ctx;
        this.converter = new AppConverter(ctx);
        this.analyzer = new AppAnalyzer(ctx);
        this.srcBase = srcBase;
        this.srcConf = srcConf;
        this.outBase = outBase;
        this.outConf = outConf;
    }

    // ------------------------------------------------------------------ inventory

    public List<HostInfo> hosts(String serverXml) {
        List<HostInfo> out = new ArrayList<>();
        XmlDocument d = XmlDocument.parse(serverXml);
        for (XmlElement engine : d.root().descendants("Engine")) {
            for (XmlElement h : engine.children("Host")) {
                HostInfo hi = new HostInfo();
                hi.engine = engine.attr("name", "Catalina");
                hi.name = h.attr("name", "localhost");
                hi.appBase = ctx.resolve(h.attr("appBase", "webapps"));
                Path ab = Paths.get(hi.appBase);
                hi.srcAppBase = ab.isAbsolute() ? ab : srcBase.resolve(hi.appBase).normalize();
                hi.outAppBase = outBase.resolve(hi.appBase).normalize();
                String xmlBase = h.attr("xmlBase");
                hi.srcXmlBase = xmlBase != null ? srcBase.resolve(ctx.resolve(xmlBase))
                        : srcConf.resolve(hi.engine).resolve(hi.name);
                String id = dirName(hi.engine) + "-" + dirName(hi.name);
                hi.id = id;
                if (outside(ab)) {
                    hi.outAppBase = outBase.resolve("appbase-" + id);
                    relocate(hi, "appBase", hi.appBase, "appbase-" + id, hi.outAppBase, "migrated applications");
                }
                // Tomcat 10 and later deploy javax applications from here, converting them first
                hi.defaultLegacyAppBase = h.attr("legacyAppBase") == null;
                String legacy = ctx.resolve(h.attr("legacyAppBase", "webapps-javaee"));
                Path lb = Paths.get(legacy);
                hi.srcLegacyAppBase = lb.isAbsolute() ? lb : srcBase.resolve(legacy).normalize();
                hi.legacyAppBase = outside(lb) ? "webapps-javaee-" + id : legacy;
                hi.outLegacyAppBase = outBase.resolve(hi.legacyAppBase).normalize();
                if (outside(lb)) {
                    relocate(hi, "legacyAppBase", legacy, hi.legacyAppBase, hi.outLegacyAppBase,
                            "applications for conversion at deployment");
                }
                out.add(hi);
            }
        }
        // Hosts that share the default legacy app base would each deploy the applications placed there for the
        // others: each gets its own.
        Map<Path, Integer> sharing = new java.util.HashMap<>();
        for (HostInfo hi : out) {
            sharing.merge(hi.outLegacyAppBase, 1, Integer::sum);
        }
        for (HostInfo hi : out) {
            if (hi.defaultLegacyAppBase && sharing.get(hi.outLegacyAppBase) > 1) {
                hi.legacyAppBase = "webapps-javaee-" + hi.id;
                hi.outLegacyAppBase = outBase.resolve(hi.legacyAppBase);
                hi.setLegacyAppBase = true;
            }
        }
        return out;
    }

    /** An app base outside CATALINA_BASE: the migration must not write there, nor the new Host deploy from there. */
    private static boolean outside(Path appBase) {
        return appBase.isAbsolute() || appBase.normalize().startsWith("..");
    }

    /** Points the attribute of the new Host to a directory of the new CATALINA_BASE instead of one outside it. */
    private void relocate(HostInfo hi, String attribute, String old, String relocated, Path out, String what) {
        ctx.add(Rules.APP_EXTERNAL.finding(Severity.WARNING).file("conf/server.xml").message("Host " + hi.name
                + " of Engine " + hi.engine + " uses " + attribute + " " + old + " outside CATALINA_BASE; " + what
                + " are written to " + out + " and the Host " + attribute + " becomes " + relocated).build());
        pendingXmlPatches.computeIfAbsent(outConf.resolve("server.xml"), k -> new LinkedHashMap<>())
                .put("Engine[name=" + hi.engine + "]/Host[name=" + hi.name + "]@" + attribute, relocated);
    }

    /** Before the first application goes to the legacy app base of {@code h}: makes the new Host use it. */
    private void useLegacyAppBase(HostInfo h) {
        if (h.setLegacyAppBase) {
            pendingXmlPatches.computeIfAbsent(outConf.resolve("server.xml"), k -> new LinkedHashMap<>())
                    .put("Engine[name=" + h.engine + "]/Host[name=" + h.name + "]@legacyAppBase", h.legacyAppBase);
        }
    }

    /** A directory name made of an engine or host name. */
    private static String dirName(String name) {
        return name.replaceAll("[^A-Za-z0-9._-]", "_");
    }

    /**
     * Records that {@code src} is written to {@code dest}. Returns false, with an error, when another application
     * already went there: two hosts whose app bases map to one directory, or two external applications of the same
     * name.
     */
    private boolean claim(Path dest, Path src, String label, Report.AppSummary sum) {
        Path key = dest.toAbsolutePath().normalize();
        Path first = destinations.putIfAbsent(key, src);
        if (first == null || first.equals(src)) {
            return true;
        }
        ctx.add(Rules.APP_DESTINATION.finding(Severity.ERROR).file(label).message("Not migrated: " + key
                + " already holds " + first + "; give the hosts separate app bases or rename one of the applications")
                .build());
        sum.action = "not migrated: its destination holds another application";
        ctx.report.addApp(sum);
        return false;
    }

    public List<AppEntry> apps(HostInfo h) throws IOException {
        Map<String, AppEntry> byName = new LinkedHashMap<>();
        for (Path p : FileUtil.list(h.srcAppBase)) {
            String fn = FileUtil.fileName(p);
            if (Files.isDirectory(p) && !fn.startsWith(".")) {
                AppEntry a = new AppEntry();
                a.host = h;
                a.name = fn;
                a.src = p;
                byName.putIfAbsent(fn, a);
            } else if (fn.toLowerCase().endsWith(".war")) {
                AppEntry a = new AppEntry();
                a.host = h;
                a.name = fn.substring(0, fn.length() - 4);
                a.src = p;
                byName.put(a.name, a);
            }
        }
        for (Path d : FileUtil.list(h.srcXmlBase)) {
            String fn = FileUtil.fileName(d);
            if (!fn.endsWith(".xml")) {
                continue;
            }
            String name = fn.substring(0, fn.length() - 4);
            try {
                XmlDocument doc = XmlDocument.parse(FileUtil.read(d));
                String docBase = doc.root().attr("docBase");
                if (docBase == null) {
                    continue;
                }
                Path db = Paths.get(ctx.resolve(docBase));
                Path resolved = db.isAbsolute() ? db : h.srcAppBase.resolve(db.toString());
                boolean packaged = false;
                if (db.isAbsolute() && ctx.source != null) {
                    String dbs = db.toString().replace('\\', '/');
                    // Debian/Ubuntu tomcatN-admin, -docs and -examples packages keep their webapps in /usr/share
                    packaged = (ctx.source.layout == io.github.tomcatupgrader.discovery.TomcatInstallation.Layout.DEBIAN
                            || ctx.source.layout == io.github.tomcatupgrader.discovery.TomcatInstallation.Layout.RPM)
                            && dbs.matches("/usr/share/tomcat\\d*(-admin|-docs|-examples|/webapps)/.*");
                    if (!ctx.source.root.equals(Paths.get("/"))) {
                        resolved = ctx.source.root.resolve(dbs.substring(1));
                    }
                }
                boolean inside = resolved.toAbsolutePath().normalize().startsWith(h.srcAppBase.toAbsolutePath().normalize());
                AppEntry a = byName.get(name);
                if (a == null || !inside) {
                    a = new AppEntry();
                    a.host = h;
                    a.name = name;
                    a.src = resolved;
                    a.external = !inside;
                    byName.put(name, a);
                }
                a.packaged = packaged;
                a.descriptor = d;
            } catch (RuntimeException e) {
                Log.debug("Cannot read descriptor %s: %s", d, e.getMessage());
            }
        }
        for (AppEntry a : byName.values()) {
            a.contextPath = contextPath(a.name);
        }
        return new ArrayList<>(byName.values());
    }

    static String contextPath(String name) {
        if (name.equals("ROOT")) {
            return "/";
        }
        String n = name;
        int v = n.indexOf("##");
        if (v >= 0) {
            n = n.substring(0, v);
        }
        return "/" + n.replace('#', '/');
    }

    // ------------------------------------------------------------------ migration

    public void migrateAll(String sourceServerXml, Path targetHome) throws IOException {
        List<HostInfo> hosts = hosts(sourceServerXml);
        boolean legacyUsed = false;
        for (HostInfo h : hosts) {
            Set<String> present = new LinkedHashSet<>();
            for (AppEntry a : apps(h)) {
                present.add(a.name);
                if (a.packaged) {
                    packagedApp(a);
                } else if (STOCK_APPS.contains(a.name) && isStock(a) && !a.external) {
                    stockApp(a, targetHome);
                } else {
                    legacyUsed |= userApp(a);
                }
            }
            legacyUsed |= legacyApps(h);
            removeUnusedStockApps(h, present);
        }
        if (legacyUsed) {
            ensureMigrationToolInLib();
        }
        applyXmlPatches();
    }

    private boolean isStock(AppEntry a) {
        Path s = a.src;
        if (!Files.isDirectory(s)) {
            return false;
        }
        switch (a.name) {
            case "manager":
                return contains(s.resolve("WEB-INF/web.xml"), "org.apache.catalina.manager.ManagerServlet");
            case "host-manager":
                return contains(s.resolve("WEB-INF/web.xml"), "org.apache.catalina.manager.host.HostManagerServlet");
            case "docs":
                return Files.exists(s.resolve("RELEASE-NOTES.txt")) && Files.isDirectory(s.resolve("config"));
            case "examples":
                return Files.isDirectory(s.resolve("WEB-INF/classes")) && Files.exists(s.resolve("servlets"));
            case "ROOT":
                return Files.exists(s.resolve("tomcat.svg")) && Files.exists(s.resolve("RELEASE-NOTES.txt"));
            default:
                return false;
        }
    }

    private static boolean contains(Path p, String s) {
        try {
            return Files.isRegularFile(p) && FileUtil.read(p).contains(s);
        } catch (IOException e) {
            return false;
        }
    }

    private void stockApp(AppEntry a, Path targetHome) throws IOException {
        Report.AppSummary sum = summary(a, "dir");
        sum.namespace = "stock";
        sum.action = "replaced with the " + ctx.targetVersion + " version";
        Path out = a.host.outAppBase.resolve(a.name);
        Path stockNew = targetHome == null ? null : targetHome.resolve("webapps").resolve(a.name);
        if (!ctx.options.dryRun && !Files.isDirectory(out) && stockNew != null && Files.isDirectory(stockNew)) {
            FileUtil.copyTree(stockNew, out);
        }
        String label = FileUtil.rel(srcBase, a.src);
        Path srcCtx = a.src.resolve("META-INF/context.xml");
        String stockCtxOld = ctx.stock.get(ctx.sourceVersion, "webapps/" + a.name + "/META-INF/context.xml");
        if (Files.isRegularFile(srcCtx)) {
            String mine = FileUtil.read(srcCtx);
            if (stockCtxOld == null || !norm(mine).equals(norm(stockCtxOld))) {
                String migrated = new ServerXmlMigrator(ctx).migrate(mine, label + "/META-INF/context.xml",
                        ServerXmlMigrator.Kind.CONTEXT);
                if (!ctx.options.dryRun) {
                    FileUtil.write(out.resolve("META-INF/context.xml"), migrated);
                }
                ctx.add(Rules.STOCK_WEBAPP.finding(Severity.WARNING).file(label + "/META-INF/context.xml").fixed(true)
                        .message("Kept your customized META-INF/context.xml of the " + a.name + " application; "
                                + "compare it with the " + ctx.targetVersion + " default (for example new "
                                + "CookieProcessor/Manager settings) before going live").build());
                sum.action += ", customized context.xml kept";
            }
        }
        Path srcWeb = a.src.resolve("WEB-INF/web.xml");
        String stockPath = "webapps/" + a.name + "/WEB-INF/web.xml";
        String stockWebOld = ctx.stock.get(ctx.sourceVersion, stockPath);
        Path outWeb = out.resolve("WEB-INF/web.xml");
        Path targetApp = ctx.options.dryRun ? stockNew : out;
        Path targetWeb = targetApp == null ? null : targetApp.resolve("WEB-INF/web.xml");
        String theirs = targetWeb == null ? ctx.stock.get(ctx.targetVersion, stockPath)
                : Files.isRegularFile(targetWeb) ? FileUtil.read(targetWeb) : null;
        if (Files.isRegularFile(srcWeb) && stockWebOld != null && theirs != null) {
            String mine = FileUtil.read(srcWeb);
            if (!norm(mine).equals(norm(stockWebOld))) {
                String merged = new WebXmlMigrator(ctx).mergeConfWebXml(stockWebOld, mine, theirs,
                        label + "/WEB-INF/web.xml");
                if (!ctx.options.dryRun) {
                    FileUtil.write(outWeb, merged);
                }
                sum.action += ", web.xml customizations merged";
            }
        }
        ctx.report.addApp(sum);
    }

    /** An application installed by a distribution package (e.g. tomcat9-admin): the new package provides it. */
    private void packagedApp(AppEntry a) {
        Report.AppSummary sum = summary(a, "package");
        String pkg = a.src.toString().replaceAll(".*/usr/share/([^/]+)/.*", "$1");
        String newPkg = pkg.replaceAll("tomcat\\d+", "tomcat" + ctx.targetVersion.major());
        sum.namespace = "stock";
        sum.action = "provided by the " + newPkg + " package";
        ctx.add(Rules.STOCK_WEBAPP.finding(Severity.INFO).file(FileUtil.rel(srcConf, a.descriptor)).message("'"
                + a.name + "' comes from the " + pkg + " package; install " + newPkg + " (the context descriptor now "
                + "points to its files)").build());
        ctx.report.addApp(sum);
    }

    private static String norm(String s) {
        return s.replace("\r\n", "\n").trim();
    }

    private void removeUnusedStockApps(HostInfo h, Set<String> present) throws IOException {
        if (ctx.options.includeStockApps) {
            return;
        }
        for (String n : STOCK_APPS) {
            Path p = h.outAppBase.resolve(n);
            if (present.contains(n) || !(ctx.options.dryRun ? bundled(h, n) : Files.isDirectory(p))) {
                continue;
            }
            if (!ctx.options.dryRun) {
                FileUtil.deleteTree(p);
            }
            ctx.add(Rules.STOCK_WEBAPP.finding(Severity.INFO).file(FileUtil.rel(outBase, p)).fixed(true)
                    .message("Did not deploy the bundled '" + n + "' application because the old installation "
                            + "did not have it (use --include-stock-apps to keep it)").build());
        }
    }

    /**
     * For a dry run: whether the new installation will bring the bundled application {@code name} into the app base
     * of {@code h}. It does when the new CATALINA_BASE is the distribution this run installs and that has it.
     */
    private boolean bundled(HostInfo h, String name) {
        if (ctx.plannedHome == null || !outBase.equals(ctx.outHome) || !h.outAppBase.startsWith(outBase)) {
            return false;
        }
        return ctx.plannedHome.hasDirectory(FileUtil.rel(outBase, h.outAppBase.resolve(name)).replace('\\', '/'));
    }

    private Report.AppSummary summary(AppEntry a, String kind) {
        Report.AppSummary s = new Report.AppSummary();
        s.name = a.name;
        s.path = a.src.toString();
        s.contextPath = a.contextPath;
        s.kind = kind;
        return s;
    }

    /** Migrates one user application. Returns true when it was placed in the legacy app base. */
    private boolean userApp(AppEntry a) throws IOException {
        boolean war = Files.isRegularFile(a.src);
        Report.AppSummary sum = summary(a, war ? "war" : "dir");
        String label = a.external ? a.src.toString() : FileUtil.rel(srcBase, a.src);
        if (!Files.exists(a.src)) {
            ctx.add(Rules.APP_EXTERNAL.finding(Severity.ERROR).file(label).message("docBase of " + a.name
                    + " does not exist").build());
            sum.action = "missing";
            ctx.report.addApp(sum);
            return false;
        }
        Log.info("    application %s (%s)", a.name, label);
        ArchiveScanner.Result scan = new ArchiveScanner(Namespaces.profile(ctx.options.profile)).scan(a.src);
        analyzer.analyze(scan, label, false, sum);
        AppAnalyzer.Namespace ns = AppAnalyzer.namespace(scan);
        boolean convert = ctx.toJakarta() && (ns == AppAnalyzer.Namespace.JAVAX || ns == AppAnalyzer.Namespace.MIXED);
        Path dest = a.external ? externalDir().resolve(FileUtil.fileName(a.src))
                : a.host.outAppBase.resolve(FileUtil.fileName(a.src));
        boolean legacy = false;
        Options.AppsMode mode = ctx.options.appsMode;
        OpenText.Detection vendor = OpenText.detectApp(a.name, a.src, scan);
        if (vendor != null) {
            Options.AppsMode vendorMode = vendorApp(a, vendor, convert, label, sum);
            if (vendorMode == null) {
                ctx.report.addApp(sum);
                return false;
            }
            mode = vendorMode;
        }
        Path legacyDir = a.host.outLegacyAppBase.resolve(FileUtil.fileName(a.src));
        boolean placed = mode != Options.AppsMode.SKIP && !(a.external && !convert);
        boolean toLegacy = placed && mode == Options.AppsMode.LEGACY && !a.external && convert;
        if (placed && !claim(toLegacy ? legacyDir : dest, a.src, label, sum)) {
            return false;
        }
        if (mode == Options.AppsMode.SKIP) {
            sum.action = "skipped (--apps skip)";
        } else if (a.external && !convert) {
            // nothing to convert: the application stays where it is and the descriptor keeps pointing to it
            sum.action = "kept in place (no conversion needed)";
            sum.output = a.src.toString();
            ctx.add(Rules.APP_EXTERNAL.finding(Severity.INFO).file(label).message("docBase is outside the installation "
                    + "and needs no conversion; the new instance uses it where it is").build());
            ctx.report.addApp(sum);
            return false;
        } else if (mode == Options.AppsMode.COPY || !convert) {
            if (!ctx.options.dryRun) {
                copy(a.src, dest);
                converter.migrateDescriptors(dest, label);
            } else {
                converter.planDescriptors(a.src, label, false);
            }
            sum.action = convert ? "copied unchanged (--apps copy): will NOT run on Tomcat " + ctx.targetVersion.line()
                    : "copied (no conversion needed)";
            if (convert) {
                ctx.add(Rules.APP_CONVERTED.finding(Severity.ERROR).file(label).message("Application uses javax.* "
                        + "and was copied unchanged; it cannot run on Tomcat " + ctx.targetVersion.line()).build());
            }
        } else if (mode == Options.AppsMode.LEGACY && !a.external) {
            useLegacyAppBase(a.host);
            // Tomcat converts only the namespace when it deploys the application: Tomcat's own changes (a removed
            // cookie processor in META-INF/context.xml, removed filters in WEB-INF/web.xml) are made here
            if (!ctx.options.dryRun) {
                copy(a.src, legacyDir);
                converter.migrateDescriptors(legacyDir, label);
            } else {
                converter.planDescriptors(a.src, label, false);
            }
            legacy = true;
            sum.action = "placed in " + a.host.legacyAppBase + " for conversion at deployment";
            ctx.add(Rules.APP_CONVERTED.finding(Severity.INFO).file(label).fixed(true)
                    .message("Placed in " + a.host.legacyAppBase + "/; Tomcat converts it to jakarta when deploying "
                            + "(slower first start; tomcat-upgrader still checked it for removed APIs)").build());
        } else {
            if (!ctx.options.dryRun) {
                Files.createDirectories(dest.getParent());
                converter.convert(a.src, dest);
                converter.migrateDescriptors(dest, label);
            } else {
                converter.planDescriptors(a.src, label, true);
            }
            sum.action = ctx.options.dryRun ? "would be converted to jakarta" : "converted to jakarta";
            // planned in a dry run: the report lists it with the other automatic changes
            ctx.add(Rules.APP_CONVERTED.finding(Severity.INFO).file(label).fixed(true)
                    .message((ctx.options.dryRun ? "Would convert " : "Converted ") + a.name + " (javax packages: "
                            + ArchiveScanner.summarize(scan.javaxPackages, 6) + ")").build());
        }
        if (a.external && mode != Options.AppsMode.SKIP) {
            sum.output = dest.toString();
            ctx.add(Rules.APP_EXTERNAL.finding(Severity.WARNING).file(label).fixed(true).message("docBase is outside "
                    + "the installation; the migrated copy is " + dest + " and the context descriptor now points to it")
                    .build());
            if (a.descriptor != null) {
                Path outDesc = outConf.resolve(FileUtil.rel(srcConf, a.descriptor));
                pendingXmlPatches.computeIfAbsent(outDesc, k -> new LinkedHashMap<>()).put("Context@docBase",
                        dest.toString());
            }
        } else {
            sum.output = FileUtil.rel(outBase, dest);
        }
        ctx.report.addApp(sum);
        return legacy;
    }

    /**
     * Applies the vendor policy to a recognized OpenText application: reports what OpenText published for the target
     * line and, by default, does not deploy javax applications in a jakarta instance (OpenText supports its own
     * releases, not converted copies).
     *
     * @return how to handle the application, or null when it is not deployed
     */
    private Options.AppsMode vendorApp(AppEntry a, OpenText.Detection vendor, boolean convert, String label,
            Report.AppSummary sum) throws IOException {
        ctx.vendorApps.add(vendor);
        sum.product = vendor.label();
        OpenText.Advice advice = OpenText.advise(vendor, convert, ctx.sourceVersion, ctx.targetVersion, ctx.minor());
        Options.VendorMode vm = ctx.options.vendorApps;
        if (!advice.deploy && vm != Options.VendorMode.AUTO && vm != Options.VendorMode.SKIP) {
            ctx.add(Rules.VENDOR_APP.finding(Severity.WARNING).file(label).message(vendor.label() + " is handled with "
                    + "--vendor-apps " + vm.name().toLowerCase() + ", although OpenText does not support converted "
                    + "copies of its applications; use the result for tests only and install the OpenText release for "
                    + "Tomcat " + ctx.targetVersion.line() + " in production").build());
        } else {
            ctx.add(Rules.VENDOR_APP.finding(advice.severity).file(label).message(advice.message).build());
        }
        if (!vendor.settings.isEmpty()) {
            StringBuilder sb = new StringBuilder();
            vendor.settings.forEach((k, v) -> sb.append(sb.length() == 0 ? "" : ", ").append(k).append('=').append(v));
            ctx.add(Rules.VENDOR_SETTINGS.finding(Severity.INFO).file(label + "/WEB-INF/web.xml").message(vendor.product
                    .label + " keeps settings in WEB-INF/web.xml, which a newly deployed " + a.name + " application "
                    + "replaces; re-apply them afterwards: " + sb).build());
        }
        if (vm == Options.VendorMode.SKIP || vm == Options.VendorMode.AUTO && !advice.deploy) {
            sum.action = vm == Options.VendorMode.SKIP ? "skipped (--vendor-apps skip)"
                    : "not deployed: install the OpenText release for Tomcat " + ctx.targetVersion.line();
            disableDescriptor(a);
            return null;
        }
        switch (vm) {
            case CONVERT:
                return Options.AppsMode.CONVERT;
            case LEGACY:
                return Options.AppsMode.LEGACY;
            case COPY:
                return Options.AppsMode.COPY;
            default:
                return ctx.options.appsMode;
        }
    }

    /** Renames the migrated context descriptor of an application that is not deployed, so Tomcat ignores it. */
    private void disableDescriptor(AppEntry a) throws IOException {
        if (a.descriptor == null || !a.descriptor.startsWith(srcConf)) {
            return;
        }
        String rel = FileUtil.rel(srcConf, a.descriptor);
        Path out = outConf.resolve(rel);
        boolean migrated = Files.isRegularFile(out);
        if (!ctx.options.dryRun && migrated) {
            Files.move(out, out.resolveSibling(FileUtil.fileName(out) + ".disabled"),
                    java.nio.file.StandardCopyOption.REPLACE_EXISTING);
        }
        if (ctx.options.dryRun || migrated) {
            // a planned change in a dry run, like the other automatic edits
            ctx.add(Rules.VENDOR_APP.finding(Severity.INFO).file(rel).fixed(true).message("Context descriptor "
                    + "renamed to " + FileUtil.fileName(out) + ".disabled so that the new Tomcat does not deploy the "
                    + "old application; the OpenText installer writes a new one").build());
        }
    }

    private Path externalDir() {
        return ctx.options.externalAppsDir != null ? ctx.options.externalAppsDir : outBase.resolve("external-apps");
    }

    /**
     * The applications a Tomcat 10 or later installation deploys from its legacy app base, converting them first: they
     * go to the legacy app base of the new Host, with their descriptors migrated (Tomcat converts only the namespace).
     * Returns true when any was carried over.
     */
    private boolean legacyApps(HostInfo h) throws IOException {
        if (ctx.sourceVersion == null || !ctx.sourceVersion.isJakarta() || !Files.isDirectory(h.srcLegacyAppBase)
                || h.srcLegacyAppBase.equals(h.srcAppBase)) {
            return false;
        }
        boolean placed = false;
        for (Path p : FileUtil.list(h.srcLegacyAppBase)) {
            String fn = FileUtil.fileName(p);
            if (fn.startsWith(".") || !(Files.isDirectory(p) || fn.toLowerCase(java.util.Locale.ROOT).endsWith(".war"))) {
                continue;
            }
            AppEntry a = new AppEntry();
            a.host = h;
            a.name = Files.isDirectory(p) ? fn : fn.substring(0, fn.length() - 4);
            a.src = p;
            a.contextPath = contextPath(a.name);
            Report.AppSummary sum = summary(a, Files.isDirectory(p) ? "dir" : "war");
            String label = p.startsWith(srcBase) ? FileUtil.rel(srcBase, p) : p.toString();
            Log.info("    application %s (%s, converted by Tomcat at deployment)", a.name, label);
            ArchiveScanner.Result scan = new ArchiveScanner(Namespaces.profile(ctx.options.profile)).scan(p);
            analyzer.analyze(scan, label, false, sum);
            Options.AppsMode mode = ctx.options.appsMode;
            OpenText.Detection vendor = OpenText.detectApp(a.name, p, scan);
            if (vendor != null) {
                // the same vendor policy as for applications in the app base
                AppAnalyzer.Namespace ns = AppAnalyzer.namespace(scan);
                mode = vendorApp(a, vendor, ns == AppAnalyzer.Namespace.JAVAX || ns == AppAnalyzer.Namespace.MIXED,
                        label, sum);
                if (mode == null) {
                    ctx.report.addApp(sum);
                    continue;
                }
            }
            if (mode == Options.AppsMode.SKIP) {
                sum.action = "skipped (--apps skip)";
                ctx.report.addApp(sum);
                continue;
            }
            Path dest = h.outLegacyAppBase.resolve(fn);
            if (!claim(dest, p, label, sum)) {
                continue;
            }
            useLegacyAppBase(h);
            boolean descriptors = mode != Options.AppsMode.COPY;
            if (!ctx.options.dryRun) {
                copy(p, dest);
                if (descriptors) {
                    converter.migrateDescriptors(dest, label);
                }
            } else if (descriptors) {
                converter.planDescriptors(p, label, false);
            }
            sum.action = "kept in " + h.legacyAppBase + " for conversion at deployment";
            sum.output = dest.toString();
            ctx.add(Rules.APP_CONVERTED.finding(Severity.INFO).file(label).fixed(true).message("Carried over to "
                    + h.legacyAppBase + "/" + (descriptors ? " with its descriptors migrated" : " unchanged (--apps copy)")
                    + "; Tomcat converts it to jakarta when deploying").build());
            ctx.report.addApp(sum);
            placed = true;
        }
        return placed;
    }

    private static void copy(Path src, Path dest) throws IOException {
        if (Files.isDirectory(src)) {
            FileUtil.copyTree(src, dest);
        } else {
            FileUtil.copyFile(src, dest);
        }
    }

    /**
     * Writes the shaded migration tool into lib/ so Tomcat can convert apps from legacyAppBase, unless the new
     * CATALINA_HOME has it (Tomcat 10.1 and later releases do). Tomcat loads it with the common class loader, which
     * also reads CATALINA_BASE/lib: that is where it goes when the new CATALINA_HOME is shared and not written to.
     */
    private void ensureMigrationToolInLib() throws IOException {
        boolean present = ctx.options.dryRun && ctx.plannedHome != null ? ctx.plannedHome.hasMigrationTool()
                : io.github.tomcatupgrader.stock.TargetContents.hasMigrationTool(ctx.outHome.resolve("lib"));
        if (present) {
            return;
        }
        Path lib = (ctx.homeWritable ? ctx.outHome : outBase).resolve("lib");
        Path dest = lib.resolve("jakartaee-migration-shaded.jar");
        CodeSource cs = Migration.class.getProtectionDomain().getCodeSource();
        if (cs == null) {
            return;
        }
        Path from;
        try {
            from = Paths.get(cs.getLocation().toURI());
        } catch (java.net.URISyntaxException e) {
            return;
        }
        if (!Files.isRegularFile(from)) {
            return;
        }
        String where = ctx.homeWritable || outBase.equals(ctx.outHome) ? "lib/"
                : "the new CATALINA_BASE/lib (the new CATALINA_HOME " + ctx.outHome + " is not written to)";
        if (ctx.options.dryRun) {
            ctx.add(Rules.APP_CONVERTED.finding(Severity.INFO).file("lib/jakartaee-migration-shaded.jar").fixed(true)
                    .message("Added the Apache migration tool to " + where + " so Tomcat can convert applications placed "
                            + "in the legacy app base").build());
            return;
        }
        Files.createDirectories(lib);
        try (JarFile in = new JarFile(from.toFile()); OutputStream os = Files.newOutputStream(dest);
                JarOutputStream out = new JarOutputStream(os)) {
            Enumeration<JarEntry> en = in.entries();
            while (en.hasMoreElements()) {
                JarEntry e = en.nextElement();
                if (e.isDirectory() || !e.getName().startsWith("org/apache/tomcat/jakartaee/")) {
                    continue;
                }
                out.putNextEntry(new JarEntry(e.getName()));
                try (InputStream is = in.getInputStream(e)) {
                    is.transferTo(out);
                }
                out.closeEntry();
            }
        }
        ctx.add(Rules.APP_CONVERTED.finding(Severity.INFO).file("lib/jakartaee-migration-shaded.jar").fixed(true)
                .message("Added the Apache migration tool to " + where + " so Tomcat can convert applications placed "
                        + "in the legacy app base").build());
    }

    /**
     * Whether {@code e} is the last step of {@code path} ("Element" or "Element[name=x]"), inside elements that match
     * the steps before it ("Engine[name=a]/Host[name=b]"). A missing name counts as Tomcat's default.
     */
    private static boolean selects(XmlElement e, String[] path) {
        XmlElement at = e;
        for (int i = path.length - 1; i >= 0; i--) {
            String step = path[i];
            String el = step.contains("[") ? step.substring(0, step.indexOf('[')) : step;
            String name = step.contains("[name=") ? step.substring(step.indexOf("[name=") + 6, step.length() - 1)
                    : null;
            if (i < path.length - 1) {
                // the nearest enclosing element of that kind
                at = at.parent();
                while (at != null && !at.is(el)) {
                    at = at.parent();
                }
            }
            String fallback = el.equals("Engine") ? "Catalina" : el.equals("Host") ? "localhost" : null;
            if (at == null || !at.is(el) || name != null && !name.equals(at.attr("name", fallback))) {
                return false;
            }
        }
        return true;
    }

    /** Applies attribute changes to output XML files: key "Element[name=x]@attr" or "Element@attr", or a path
     *  of such steps ("Engine[name=a]/Host[name=b]@attr"). */
    private void applyXmlPatches() throws IOException {
        if (ctx.options.dryRun) {
            return;
        }
        for (Map.Entry<Path, Map<String, String>> f : pendingXmlPatches.entrySet()) {
            if (!Files.isRegularFile(f.getKey())) {
                continue;
            }
            FileUtil.Text t = FileUtil.readText(f.getKey());
            XmlDocument d = XmlDocument.parse(t.content);
            for (Map.Entry<String, String> p : f.getValue().entrySet()) {
                String[] path = p.getKey().substring(0, p.getKey().indexOf('@')).split("/");
                String attr = p.getKey().substring(p.getKey().indexOf('@') + 1);
                for (XmlElement e : d.allElements()) {
                    if (selects(e, path)) {
                        d.setAttr(e, attr, p.getValue());
                    }
                }
            }
            FileUtil.write(f.getKey(), t, d.render());
        }
    }
}
