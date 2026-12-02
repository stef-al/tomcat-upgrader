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
        /** Applications deployed directly by Context elements in server.xml. */
        final Map<String, Path> inlineDocBases = new LinkedHashMap<>();
        /** The xmlBase of the old Host, when it had one. */
        String xmlBase;
        /** Where the context descriptors of the new Host are. */
        public Path outXmlBase;
        /** The descriptors are not in conf/&lt;engine&gt;/&lt;host&gt;, which the configuration step migrates. */
        boolean copyDescriptors;
        /** Engine and host, for directory names: host names are unique within an engine only. */
        String id;
        /** The legacy app base was not configured, so Tomcat uses webapps-javaee. */
        boolean defaultLegacyAppBase;
        /** The new Host gets legacyAppBase set once an application is placed there. */
        boolean setLegacyAppBase;
        /** The legacy app base this Host would share with another Host, when it gets one of its own. */
        String sharedLegacyAppBase;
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
    /** Relative inline docBases to rebase, identified by engine, host and original attribute value. */
    private final Map<List<String>, Map<String, Path>> inlinePatches = new LinkedHashMap<>();
    /** Where applications were written, and from where: two different ones must not share a destination. */
    private final Map<Path, Path> destinations = new java.util.HashMap<>();
    /** Migrates context descriptors that lie outside conf/&lt;engine&gt;/&lt;host&gt;. */
    private final io.github.tomcatupgrader.config.ConfMigrator descriptors;
    /** The copies in a directory given with --external-apps-dir, which other migrations may use as well. */
    private ExternalCopies externals;
    /** The directories of copies of this run, by real path: where its copies go, and where copies it deploys are. */
    private final Map<Path, ExternalCopies> copiesDirs = new LinkedHashMap<>();

    public WebappMigrator(MigrationContext ctx, Path srcBase, Path srcConf, Path outBase, Path outConf,
            Map<String, String> pathMap) {
        this.ctx = ctx;
        this.descriptors = new io.github.tomcatupgrader.config.ConfMigrator(ctx, pathMap);
        this.converter = new AppConverter(ctx);
        this.analyzer = new AppAnalyzer(ctx);
        this.srcBase = srcBase;
        this.srcConf = srcConf;
        this.outBase = outBase;
        this.outConf = outConf;
    }

    // ------------------------------------------------------------------ inventory

    /** The Hosts of server.xml with their directories, as the old installation has them: nothing is reported yet. */
    public List<HostInfo> readHosts(String serverXml) {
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
                hi.outAppBase = outside(ab) ? null : outBase.resolve(hi.appBase).normalize();
                for (XmlElement context : h.children("Context")) {
                    String docBase = context.attr("docBase");
                    if (docBase != null && !docBase.isBlank()) {
                        hi.inlineDocBases.put(docBase, resolveDocBase(hi, Paths.get(ctx.resolve(docBase))));
                    }
                }
                String xmlBase = h.attr("xmlBase");
                if (xmlBase == null) {
                    hi.srcXmlBase = srcConf.resolve(hi.engine).resolve(hi.name);
                    hi.outXmlBase = outConf.resolve(hi.engine).resolve(hi.name);
                } else {
                    // Tomcat resolves a relative xmlBase against CATALINA_BASE; an absolute one may be anywhere
                    hi.xmlBase = ctx.resolve(xmlBase);
                    Path xb = Paths.get(hi.xmlBase);
                    hi.srcXmlBase = xb.isAbsolute() ? xb : srcBase.resolve(xb).normalize();
                    hi.outXmlBase = outside(xb) ? null : mapOut(hi.srcXmlBase);
                    hi.copyDescriptors = !inHostConf(hi.srcXmlBase);
                }
                // Tomcat 10 and later deploy javax applications from here, converting them first
                hi.defaultLegacyAppBase = h.attr("legacyAppBase") == null;
                hi.legacyAppBase = ctx.resolve(h.attr("legacyAppBase", "webapps-javaee"));
                Path lb = Paths.get(hi.legacyAppBase);
                hi.srcLegacyAppBase = lb.isAbsolute() ? lb : srcBase.resolve(hi.legacyAppBase).normalize();
                hi.outLegacyAppBase = outside(lb) ? null : outBase.resolve(hi.legacyAppBase).normalize();
                out.add(hi);
            }
        }
        return out;
    }

    private Path resolveDocBase(HostInfo host, Path docBase) {
        if (docBase.isAbsolute() && ctx.source != null && !ctx.source.root.equals(Paths.get("/"))) {
            return ctx.source.root.resolve(docBase.getRoot().relativize(docBase)).normalize();
        }
        return host.srcAppBase.resolve(docBase).normalize();
    }

    /** A place of the old installation that the migration reads, and that the new configuration may keep using. */
    public static final class SourceLocation {
        public final Path path;
        /** What it is, for messages: "the appBase of Host localhost (Engine Catalina)". */
        public final String what;
        /** An application that a context descriptor points to (copies of applications may be deployed in place). */
        public final boolean application;

        public SourceLocation(Path path, String what, boolean application) {
            this.path = path;
            this.what = what;
            this.application = application;
        }
    }

    /**
     * What the migration reads besides the configuration: the app bases, legacy app bases and xmlBase directories of
     * all Hosts, and the applications outside them that context descriptors point to. Nothing is reported or written.
     */
    public List<SourceLocation> sourceLocations(String serverXml) throws IOException {
        return sourceLocations(readHosts(serverXml));
    }

    /** Inventory deployments once the caller has protected the directories from which they are discovered. */
    public List<SourceLocation> sourceLocations(List<HostInfo> hosts) throws IOException {
        List<SourceLocation> out = new ArrayList<>();
        for (HostInfo h : hosts) {
            String host = "Host " + h.name + " (Engine " + h.engine + ")";
            out.add(new SourceLocation(h.srcAppBase, "the appBase of " + host, false));
            out.add(new SourceLocation(h.srcLegacyAppBase, "the legacyAppBase of " + host, false));
            if (h.xmlBase != null) {
                out.add(new SourceLocation(h.srcXmlBase, "the xmlBase of " + host, false));
            }
            for (Path docBase : h.inlineDocBases.values()) {
                out.add(new SourceLocation(docBase, "the inline Context docBase of " + host, true));
            }
            for (AppEntry a : apps(h)) {
                if (a.external && !a.packaged) {
                    out.add(new SourceLocation(a.src, "the application that " + descriptorLabel(a.descriptor)
                            + " points to", true));
                }
            }
        }
        return out;
    }

    public List<HostInfo> hosts(String serverXml) {
        List<HostInfo> out = readHosts(serverXml);
        // Directory names for hosts: host names are unique within an engine only, and pairs such as
        // public/eu-shop.example.com and public-eu/shop.example.com join alike: a number tells them apart
        Set<String> ids = new java.util.HashSet<>();
        for (HostInfo hi : out) {
            String id = dirName(hi.engine) + "-" + dirName(hi.name);
            for (int n = 2; !ids.add(id.toLowerCase(java.util.Locale.ROOT)); n++) {
                id = dirName(hi.engine) + "-" + dirName(hi.name) + "-" + n;
            }
            hi.id = id;
        }
        // Hosts that share the default legacy app base would each deploy the applications placed there for the
        // others: each gets its own. Next to a Host that configured that directory, the attribute is set at once, so
        // that an empty Host does not deploy the other's applications either.
        Map<Path, List<HostInfo>> sharing = new LinkedHashMap<>();
        for (HostInfo hi : out) {
            if (hi.outLegacyAppBase != null) {
                sharing.computeIfAbsent(hi.outLegacyAppBase, k -> new ArrayList<>()).add(hi);
            }
        }
        Set<String> taken = new java.util.HashSet<>();
        for (HostInfo hi : out) {
            if (hi.outAppBase != null) {
                taken.add(dirKey(hi.outAppBase));
            }
            List<HostInfo> with = hi.outLegacyAppBase == null ? List.of() : sharing.get(hi.outLegacyAppBase);
            if (hi.outLegacyAppBase != null && !(hi.defaultLegacyAppBase && with.size() > 1)) {
                taken.add(dirKey(hi.outLegacyAppBase));
            }
        }
        Set<String> xmlBases = new java.util.HashSet<>();
        for (HostInfo hi : out) {
            if (hi.outXmlBase != null) {
                xmlBases.add(dirKey(hi.outXmlBase));
            }
        }
        for (HostInfo hi : out) {
            if (hi.outXmlBase == null) {
                // the descriptors are copied into the new conf/ before anything edits or disables them
                String name = "xmlbase-" + hi.id;
                for (int n = 2; !xmlBases.add(dirKey(outConf.resolve(name))); n++) {
                    name = "xmlbase-" + hi.id + "-" + n;
                }
                hi.outXmlBase = outConf.resolve(name);
                hi.copyDescriptors = true;
                relocate(hi, "xmlBase", hi.xmlBase, "conf/" + name, hi.outXmlBase, "context descriptors");
            }
            if (hi.outAppBase == null) {
                String name = generated("appbase-", hi, taken);
                hi.outAppBase = outBase.resolve(name);
                relocate(hi, "appBase", hi.appBase, name, hi.outAppBase, "migrated applications");
            }
            if (hi.outLegacyAppBase == null) {
                String old = hi.legacyAppBase;
                hi.legacyAppBase = generated("webapps-javaee-", hi, taken);
                hi.outLegacyAppBase = outBase.resolve(hi.legacyAppBase);
                relocate(hi, "legacyAppBase", old, hi.legacyAppBase, hi.outLegacyAppBase,
                        "applications for conversion at deployment");
            } else if (hi.defaultLegacyAppBase && sharing.get(hi.outLegacyAppBase).size() > 1) {
                boolean configured = sharing.get(hi.outLegacyAppBase).stream().anyMatch(o -> !o.defaultLegacyAppBase);
                hi.sharedLegacyAppBase = hi.legacyAppBase;
                hi.legacyAppBase = generated("webapps-javaee-", hi, taken);
                hi.outLegacyAppBase = outBase.resolve(hi.legacyAppBase);
                hi.setLegacyAppBase = true;
                if (configured) {
                    useLegacyAppBase(hi);
                }
            }
        }
        return out;
    }

    /** A directory of the new CATALINA_BASE for {@code hi}, not used by any other Host. */
    private String generated(String prefix, HostInfo hi, Set<String> taken) {
        String name = prefix + hi.id;
        for (int n = 2; !taken.add(dirKey(outBase.resolve(name))); n++) {
            name = prefix + hi.id + "-" + n;
        }
        return name;
    }

    /** Compares directories the way a case-insensitive file system would, to stay clear of both kinds. */
    private static String dirKey(Path dir) {
        return dir.toAbsolutePath().normalize().toString().toLowerCase(java.util.Locale.ROOT);
    }

    /** Where a path of the old CATALINA_BASE or its conf directory is in the new installation; null for others. */
    private Path mapOut(Path p) {
        Path n = p.toAbsolutePath().normalize();
        Path conf = srcConf.toAbsolutePath().normalize();
        Path base = srcBase.toAbsolutePath().normalize();
        // CATALINA_BASE/conf is the conf directory, also where it links elsewhere (/etc/tomcat9 on Debian)
        for (Path c : List.of(conf, base.resolve("conf"))) {
            if (n.startsWith(c)) {
                return outConf.resolve(c.relativize(n).toString()).normalize();
            }
        }
        return n.startsWith(base) ? outBase.resolve(base.relativize(n).toString()).normalize() : null;
    }

    /** Whether {@code dir} is a conf/&lt;engine&gt;/&lt;host&gt; directory, whose descriptors the configuration step migrates. */
    private boolean inHostConf(Path dir) {
        Path n = dir.toAbsolutePath().normalize();
        for (Path c : List.of(srcConf.toAbsolutePath().normalize(), srcBase.toAbsolutePath().normalize()
                .resolve("conf"))) {
            if (n.startsWith(c) && c.relativize(n).getNameCount() == 2) {
                return true;
            }
        }
        return false;
    }

    /** The descriptor of {@code a} in the new installation. */
    private Path outDescriptor(AppEntry a) {
        return a.host.outXmlBase.resolve(FileUtil.fileName(a.descriptor));
    }

    /** A descriptor of the old installation as findings name it: relative to conf/ when inside. */
    private String descriptorLabel(Path d) {
        return d.startsWith(srcConf) ? FileUtil.rel(srcConf, d) : shown(d);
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
        if (h.setLegacyAppBase && pendingXmlPatches.computeIfAbsent(outConf.resolve("server.xml"),
                k -> new LinkedHashMap<>()).put("Engine[name=" + h.engine + "]/Host[name=" + h.name
                + "]@legacyAppBase", h.legacyAppBase) == null) {
            ctx.add(Rules.APP_DESTINATION.finding(Severity.INFO).file("conf/server.xml").fixed(true).message("Host "
                    + h.name + " of Engine " + h.engine + " would share " + h.sharedLegacyAppBase + " with another "
                    + "Host and deploy the applications placed there for it: its legacyAppBase becomes "
                    + h.legacyAppBase).build());
        }
    }

    /** The name Tomcat deploys a WAR or directory under: shop.war and shop are both "shop", shop##2 its version 2. */
    static String deploymentName(String fileName) {
        return fileName.toLowerCase(java.util.Locale.ROOT).endsWith(".war")
                ? fileName.substring(0, fileName.length() - 4) : fileName;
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
    private boolean claim(Path dest, AppEntry a, String label, Report.AppSummary sum) throws IOException {
        Path first = destinations.putIfAbsent(destinationKey(dest), a.src);
        if (first == null || first.equals(a.src)) {
            return true;
        }
        ctx.add(Rules.APP_DESTINATION.finding(Severity.ERROR).file(label).message("Not migrated: "
                + dest.toAbsolutePath().normalize() + " would deploy as the same application as " + first
                + "; give the hosts separate app bases or rename one of the applications").build());
        sum.action = "not migrated: its destination holds another application";
        ctx.report.addApp(sum);
        disableDescriptor(a, Rules.APP_DESTINATION, "the application was not migrated");
        return false;
    }

    /** Whether {@code dest} can take the copy of {@code src}: free in this run, and not someone else's on disk. */
    private boolean usable(Path dest, Path src) throws IOException {
        return free(dest, src) && (externals == null || externals.usable(dest));
    }

    /** Whether {@code dest} is free for {@code src}. */
    private boolean free(Path dest, Path src) {
        Path first = destinations.get(destinationKey(dest));
        return first == null || first.equals(src);
    }

    /** Tomcat deploys shop.war and shop/ as the same application (/shop); shop##2 is another version of it. */
    private static Path destinationKey(Path dest) {
        Path normalized = dest.toAbsolutePath().normalize();
        return normalized.resolveSibling(deploymentName(FileUtil.fileName(normalized)));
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
                    // the application of that name in the app base
                    AppEntry a = byName.get(name);
                    if (a != null && !a.external) {
                        a.descriptor = d;
                    }
                    continue;
                }
                Path db = Paths.get(ctx.resolve(docBase));
                Path resolved = resolveDocBase(h, db);
                boolean packaged = false;
                if (db.isAbsolute() && ctx.source != null) {
                    String dbs = db.toString().replace('\\', '/');
                    // Debian/Ubuntu tomcatN-admin, -docs and -examples packages keep their webapps in /usr/share
                    packaged = (ctx.source.layout == io.github.tomcatupgrader.discovery.TomcatInstallation.Layout.DEBIAN
                            || ctx.source.layout == io.github.tomcatupgrader.discovery.TomcatInstallation.Layout.RPM)
                            && dbs.matches("/usr/share/tomcat\\d*(-admin|-docs|-examples|/webapps)/.*");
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
        if (ctx.options.externalAppsDir != null) {
            externals = copiesAt(externalDir(), true);
        }
        // descriptors outside conf/<engine>/<host> are copied into the new installation first: the steps below edit
        // or disable those copies, never the old files
        Set<Path> copied = new java.util.HashSet<>();
        for (HostInfo h : hosts) {
            if (h.copyDescriptors && copied.add(h.outXmlBase)) {
                descriptors.migrateDescriptors(h.srcXmlBase, h.outXmlBase, shown(h.srcXmlBase));
            }
        }
        // the applications of all Hosts first: what the new configuration keeps using is known before anything
        // is written, replaced or removed
        Map<HostInfo, List<AppEntry>> appsOf = new LinkedHashMap<>();
        for (HostInfo h : hosts) {
            retainInlineContexts(h);
            appsOf.put(h, apps(h));
            for (AppEntry a : appsOf.get(h)) {
                // the sources of applications are never written over or removed (the old installation and maybe the
                // new one keep using them); where they lie is checked before the output is touched
                if (a.external && !a.packaged) {
                    protectApplication(a.src);
                }
            }
        }
        boolean legacyUsed = false;
        for (HostInfo h : hosts) {
            Set<String> present = new LinkedHashSet<>();
            Map<String, Path> staged = staged(h);
            for (AppEntry a : appsOf.get(h)) {
                present.add(a.name);
                Path original = a.external ? null : staged.get(FileUtil.fileName(a.src));
                if (a.packaged) {
                    packagedApp(a);
                } else if (STOCK_APPS.contains(a.name) && isStock(a) && !a.external) {
                    stockApp(a, targetHome);
                } else if (original != null) {
                    convertedByTomcat(a, original);
                } else {
                    legacyUsed |= userApp(a);
                }
            }
            legacyUsed |= legacyApps(h, staged);
            removeUnusedStockApps(h, present);
        }
        // with --force, this CATALINA_BASE gives up the copies it no longer uses: those of the previous result too
        for (String used : ctx.previousUses) {
            Path copies = ExternalCopies.directoryOf(Paths.get(used));
            if (copies != null) {
                copiesAt(copies, false);
            }
        }
        for (ExternalCopies c : new ArrayList<>(copiesDirs.values())) {
            c.retire();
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
        ctx.add(Rules.STOCK_WEBAPP.finding(Severity.INFO).file(descriptorLabel(a.descriptor)).message("'"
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
        Path dest = a.external ? externalDest(a) : a.host.outAppBase.resolve(FileUtil.fileName(a.src));
        boolean legacy = false;
        Options.AppsMode mode = ctx.options.appsMode;
        OpenText.Detection vendor = ctx.options.vendorChecks ? OpenText.detectApp(a.name, a.src, scan) : null;
        if (vendor != null) {
            Options.AppsMode vendorMode = vendorApp(a, vendor, convert, label, sum, ctx.options.appsMode);
            if (vendorMode == null) {
                ctx.report.addApp(sum);
                return false;
            }
            mode = vendorMode;
        }
        Path legacyDir = a.host.outLegacyAppBase.resolve(FileUtil.fileName(a.src));
        boolean placed = mode != Options.AppsMode.SKIP && !(a.external && !convert);
        boolean toLegacy = placed && mode == Options.AppsMode.LEGACY && !a.external && convert;
        if (placed && !claim(toLegacy ? legacyDir : dest, a, label, sum)) {
            return false;
        }
        if (placed && a.external && externals != null) {
            // an earlier copy there is replaced like the output: set aside until the run succeeds
            externals.prepare(dest);
        }
        if (mode == Options.AppsMode.SKIP) {
            sum.action = "skipped (--apps skip)";
            disableDescriptor(a, Rules.APP_CONVERTED, "the application is skipped (--apps skip)");
            ctx.report.addApp(sum);
            return false;
        } else if (a.external && !convert) {
            // nothing to convert: the application stays where it is and the descriptor keeps pointing to it; a copy
            // that a migration made records this CATALINA_BASE as one that uses it, so that no migration removes it
            Path copies = ExternalCopies.directoryOf(a.src);
            if (copies != null) {
                copiesAt(copies, false).deploys(a.src);
            }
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
                    .message((ctx.options.dryRun ? "Would convert " : "Converted ") + a.name + " ("
                            + scan.javaxEvidence(6) + ")").build());
        }
        if (a.external && mode != Options.AppsMode.SKIP) {
            sum.output = dest.toString();
            ctx.add(Rules.APP_EXTERNAL.finding(Severity.WARNING).file(label).fixed(true).message("docBase is outside "
                    + "the installation; the migrated copy is " + dest + " and the context descriptor now points to it")
                    .build());
            if (a.descriptor != null) {
                pendingXmlPatches.computeIfAbsent(outDescriptor(a), k -> new LinkedHashMap<>()).put("Context@docBase",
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
     * line. What OpenText does not support (a converted copy of its application) is migrated anyway, with a warning,
     * unless --vendor-apps skip leaves the OpenText applications out.
     *
     * @return how to handle the application, or null when it is left out
     */
    private Options.AppsMode vendorApp(AppEntry a, OpenText.Detection vendor, boolean convert, String label,
            Report.AppSummary sum, Options.AppsMode fallback) throws IOException {
        ctx.vendorApps.add(vendor);
        sum.product = vendor.label();
        // an application of your own that bundles OpenText classes is handled like your other applications
        Options.VendorMode vm = vendor.product == OpenText.Product.OTHER ? Options.VendorMode.AUTO
                : ctx.options.vendorApps;
        if (vm == Options.VendorMode.SKIP) {
            ctx.add(Rules.VENDOR_APP.finding(Severity.WARNING).file(label).message(OpenText.leftOut(vendor,
                    ctx.targetVersion)).build());
        } else {
            OpenText.Advice advice = OpenText.advise(vendor, convert, ctx.sourceVersion, ctx.targetVersion,
                    ctx.minor());
            ctx.add(Rules.VENDOR_APP.finding(advice.severity).file(label).message(advice.message).build());
        }
        if (!vendor.settings.isEmpty()) {
            StringBuilder sb = new StringBuilder();
            vendor.settings.forEach((k, v) -> sb.append(sb.length() == 0 ? "" : ", ").append(k).append('=').append(v));
            ctx.add(Rules.VENDOR_SETTINGS.finding(Severity.INFO).file(label + "/WEB-INF/web.xml").message(vendor.product
                    .label + " keeps settings in WEB-INF/web.xml, which a newly deployed " + a.name + " application "
                    + "replaces; re-apply them afterwards: " + sb).build());
        }
        if (vm == Options.VendorMode.SKIP) {
            sum.action = "skipped (--vendor-apps skip)";
            disableDescriptor(a, Rules.VENDOR_APP, "the application is skipped (--vendor-apps skip); the OpenText "
                    + "installer writes a new descriptor");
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
                return fallback;
        }
    }

    /**
     * Renames the migrated context descriptor of an application that is not deployed, so that the new Tomcat does not
     * deploy the old application through it.
     */
    private void disableDescriptor(AppEntry a, io.github.tomcatupgrader.rules.Rule rule, String why)
            throws IOException {
        if (a.descriptor == null) {
            return;
        }
        String rel = descriptorLabel(a.descriptor);
        Path out = outDescriptor(a);
        boolean migrated = Files.isRegularFile(out);
        if (!ctx.options.dryRun && migrated) {
            Files.move(out, out.resolveSibling(FileUtil.fileName(out) + ".disabled"),
                    java.nio.file.StandardCopyOption.REPLACE_EXISTING);
        }
        if (ctx.options.dryRun || migrated) {
            // a planned change in a dry run, like the other automatic edits
            ctx.add(rule.finding(Severity.INFO).file(rel).fixed(true).message("Context descriptor renamed to "
                    + FileUtil.fileName(out) + ".disabled so that the new Tomcat does not deploy the old application: "
                    + why).build());
        }
    }

    private Path externalDir() {
        return ctx.options.externalAppsDir != null ? ctx.options.externalAppsDir : outBase.resolve("external-apps");
    }

    /**
     * Where the copy of an external application goes: external-apps/&lt;file name&gt;, or below a directory of its
     * Host when another application has that name or the directory holds something else there that is not ours to
     * replace (Tomcat does not deploy from there: the descriptor points to it).
     */
    private Path externalDest(AppEntry a) throws IOException {
        String fn = FileUtil.fileName(a.src);
        Path dest = externalDir().resolve(fn);
        if (usable(dest, a.src)) {
            return dest;
        }
        String name = deploymentName(fn);
        dest = externalDir().resolve(a.host.id).resolve(fn);
        for (int n = 2; !usable(dest, a.src); n++) {
            if (n > 1000) {
                throw new IOException("Found no place for the copy of " + a.src + " in " + externalDir()
                        + ": its candidates are all taken or in use");
            }
            dest = externalDir().resolve(a.host.id).resolve(name + "-" + n + fn.substring(name.length()));
        }
        return dest;
    }

    /** Keep static Context deployments in place when the Host moves to a different appBase. */
    private void retainInlineContexts(HostInfo h) throws IOException {
        for (Map.Entry<String, Path> declaration : h.inlineDocBases.entrySet()) {
            Path docBase = declaration.getValue();
            ExternalCopies copies = protectApplication(docBase);
            if (copies != null) {
                copies.deploys(docBase);
            }
            Path configured = Paths.get(ctx.resolve(declaration.getKey()));
            if (!configured.isAbsolute() && !docBase.startsWith(h.srcAppBase.normalize())
                    && !h.outAppBase.resolve(configured).normalize().equals(docBase)) {
                // Absolute inside a package image must be expressed relative to that image's root at runtime.
                Path root = ctx.source.root;
                Path deployed = docBase.startsWith(root) ? root.getRoot().resolve(root.relativize(docBase)) : docBase;
                inlinePatches.computeIfAbsent(List.of(h.engine, h.name), k -> new LinkedHashMap<>())
                        .put(declaration.getKey(), deployed);
                ctx.add(Rules.APP_EXTERNAL.finding(Severity.INFO).file("conf/server.xml").fixed(true)
                        .message("Inline Context of Host " + h.name + " uses external docBase " + deployed
                                + " after the appBase moves").build());
            }
        }
    }

    /** Keep the source in place while other applications are written or retired. */
    private ExternalCopies protectApplication(Path path) throws IOException {
        if (externals != null) {
            externals.use(path);
        }
        Path store = ExternalCopies.directoryOf(path);
        if (store == null) {
            return null;
        }
        ExternalCopies copies = copiesAt(store, false);
        copies.use(path);
        return copies;
    }

    /** The copies in {@code dir}, a directory of copies: where the copies of this run go, or one it deploys from. */
    private ExternalCopies copiesAt(Path dir, boolean destination) throws IOException {
        Path key = FileUtil.real(dir);
        ExternalCopies c = copiesDirs.get(key);
        if (c == null) {
            // the lock was taken before anything changed; this takes it now if it was not (a directory that only
            // holds copies this run deploys is only read when this user cannot write to it)
            if (destination || Files.isWritable(dir)) {
                ctx.lock(dir, ExternalCopies.LOCK, destination ? "--external-apps-dir" : "a directory of copies that "
                        + "applications are deployed from");
            }
            c = new ExternalCopies(ctx, dir, outBase);
            copiesDirs.put(key, c);
        }
        return c;
    }

    /** A path of the old installation as the report shows it: relative to CATALINA_BASE when inside. */
    private String shown(Path p) {
        return p.startsWith(srcBase) ? FileUtil.rel(srcBase, p) : p.toString();
    }

    /** The context descriptor of application {@code name} of {@code h} when it sets no docBase, or null. */
    private static Path plainDescriptor(HostInfo h, String name) {
        Path d = h.srcXmlBase.resolve(name + ".xml");
        if (!Files.isRegularFile(d)) {
            return null;
        }
        try {
            return XmlDocument.parse(FileUtil.read(d)).root().attr("docBase") == null ? d : null;
        } catch (IOException | RuntimeException e) {
            return null;
        }
    }

    /** The WARs and directories of the legacy app base of {@code h}, when Tomcat deploys from there (10 and later). */
    private List<Path> legacyEntries(HostInfo h) throws IOException {
        List<Path> out = new ArrayList<>();
        if (ctx.sourceVersion == null || !ctx.sourceVersion.isJakarta() || !Files.isDirectory(h.srcLegacyAppBase)
                || h.srcLegacyAppBase.equals(h.srcAppBase)) {
            return out;
        }
        for (Path p : FileUtil.list(h.srcLegacyAppBase)) {
            String fn = FileUtil.fileName(p);
            if (!fn.startsWith(".") && (Files.isDirectory(p) || fn.toLowerCase(java.util.Locale.ROOT).endsWith(".war"))) {
                out.add(p);
            }
        }
        return out;
    }

    /**
     * The originals in the legacy app base that Tomcat converts into the app base, by file name. Like Tomcat, only
     * those newer than the file or directory of the same name in the app base: an older one is not converted again.
     */
    private Map<String, Path> staged(HostInfo h) throws IOException {
        Map<String, Path> out = new LinkedHashMap<>();
        for (Path p : legacyEntries(h)) {
            Path converted = h.srcAppBase.resolve(FileUtil.fileName(p));
            if (!Files.exists(converted) || Files.getLastModifiedTime(p).compareTo(Files.getLastModifiedTime(converted)) > 0) {
                out.put(FileUtil.fileName(p), p);
            }
        }
        return out;
    }

    /** An application in the app base that Tomcat replaces with the conversion of a newer original. */
    private void convertedByTomcat(AppEntry a, Path original) {
        Report.AppSummary sum = summary(a, Files.isDirectory(a.src) ? "dir" : "war");
        String label = shown(a.src);
        String from = shown(original);
        sum.action = "not migrated: Tomcat replaces it with the conversion of " + from;
        ctx.add(Rules.APP_CONVERTED.finding(Severity.INFO).file(label).message("Not migrated: at its next start Tomcat "
                + "replaces it with a conversion of " + from + ", which is newer; that original is migrated instead")
                .build());
        ctx.report.addApp(sum);
    }

    /**
     * The applications a Tomcat 10 or later installation deploys from its legacy app base, converting them first: they
     * go to the legacy app base of the new Host, with their descriptors migrated (Tomcat converts only the namespace),
     * or, with --apps convert or --vendor-apps convert, into its app base, converted ahead of time. Returns true when
     * any was carried over to the legacy app base.
     */
    private boolean legacyApps(HostInfo h, Map<String, Path> staged) throws IOException {
        boolean placed = false;
        for (Path p : legacyEntries(h)) {
            String fn = FileUtil.fileName(p);
            String label = shown(p);
            AppEntry a = new AppEntry();
            a.host = h;
            a.name = Files.isDirectory(p) ? fn : fn.substring(0, fn.length() - 4);
            a.src = p;
            a.contextPath = contextPath(a.name);
            a.descriptor = plainDescriptor(h, a.name);
            Report.AppSummary sum = summary(a, Files.isDirectory(p) ? "dir" : "war");
            if (!staged.containsKey(fn)) {
                // nor does Tomcat convert it again
                String newer = shown(h.srcAppBase.resolve(fn));
                sum.action = "not migrated: Tomcat deploys " + newer + " instead";
                ctx.add(Rules.APP_CONVERTED.finding(Severity.INFO).file(label).message("Not migrated: Tomcat converts "
                        + "it only when it is newer than " + newer + ", which it deploys instead").build());
                ctx.report.addApp(sum);
                continue;
            }
            Log.info("    application %s (%s, converted by Tomcat at deployment)", a.name, label);
            ArchiveScanner.Result scan = new ArchiveScanner(Namespaces.profile(ctx.options.profile)).scan(p);
            analyzer.analyze(scan, label, false, sum);
            AppAnalyzer.Namespace ns = AppAnalyzer.namespace(scan);
            boolean javax = ns == AppAnalyzer.Namespace.JAVAX || ns == AppAnalyzer.Namespace.MIXED;
            // they stay staged unless --apps asks for something else
            Options.AppsMode mode = ctx.options.appsModeSet ? ctx.options.appsMode : Options.AppsMode.LEGACY;
            OpenText.Detection vendor = ctx.options.vendorChecks ? OpenText.detectApp(a.name, p, scan) : null;
            if (vendor != null) {
                // the same vendor policy as for applications in the app base
                mode = vendorApp(a, vendor, javax, label, sum, mode);
                if (mode == null) {
                    ctx.report.addApp(sum);
                    continue;
                }
            }
            if (mode == Options.AppsMode.SKIP) {
                sum.action = "skipped (--apps skip)";
                disableDescriptor(a, Rules.APP_CONVERTED, "the application is skipped (--apps skip)");
                ctx.report.addApp(sum);
                continue;
            }
            if (mode == Options.AppsMode.CONVERT) {
                // converted ahead of time into the app base, where Tomcat would have put its conversion: by the same
                // tool, which leaves what needs no conversion as it is
                Path dest = h.outAppBase.resolve(fn);
                if (!claim(dest, a, label, sum)) {
                    continue;
                }
                if (!ctx.options.dryRun) {
                    Files.createDirectories(dest.getParent());
                    converter.convert(p, dest);
                    converter.migrateDescriptors(dest, label);
                } else {
                    converter.planDescriptors(p, label, true);
                }
                sum.action = (javax ? (ctx.options.dryRun ? "would be converted" : "converted") + " to jakarta into "
                        : (ctx.options.dryRun ? "would be placed" : "placed") + " (nothing to convert) in ")
                        + FileUtil.rel(outBase, h.outAppBase);
                sum.output = FileUtil.rel(outBase, dest);
                ctx.add(Rules.APP_CONVERTED.finding(Severity.INFO).file(label).fixed(true).message((ctx.options.dryRun
                        ? "Would convert " : "Converted ") + a.name + " ahead of time into " + FileUtil.rel(outBase,
                        h.outAppBase) + "/ instead of leaving it to Tomcat (" + (javax ? scan.javaxEvidence(6)
                        : "no javax references found") + ")").build());
                ctx.report.addApp(sum);
                continue;
            }
            Path dest = h.outLegacyAppBase.resolve(fn);
            if (!claim(dest, a, label, sum)) {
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
        Path server = outConf.resolve("server.xml");
        if (!inlinePatches.isEmpty()) {
            pendingXmlPatches.computeIfAbsent(server, k -> new LinkedHashMap<>());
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
            if (f.getKey().equals(server) && !inlinePatches.isEmpty()) {
                for (XmlElement engine : d.root().descendants("Engine")) {
                    for (XmlElement host : engine.children("Host")) {
                        Map<String, Path> patches = inlinePatches.get(List.of(engine.attr("name", "Catalina"),
                                host.attr("name", "localhost")));
                        if (patches == null) {
                            continue;
                        }
                        for (XmlElement context : host.children("Context")) {
                            Path updated = patches.get(context.attr("docBase"));
                            if (updated != null) {
                                d.setAttr(context, "docBase", updated.toString());
                            }
                        }
                    }
                }
            }
            FileUtil.write(f.getKey(), t, d.render());
        }
    }
}
