package io.github.tomcatupgrader.source;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import io.github.tomcatupgrader.bytecode.Namespaces;
import io.github.tomcatupgrader.core.Finding.Severity;
import io.github.tomcatupgrader.core.MigrationContext;
import io.github.tomcatupgrader.rules.Rules;
import io.github.tomcatupgrader.util.FileUtil;
import io.github.tomcatupgrader.xml.XmlDocument;
import io.github.tomcatupgrader.xml.XmlElement;

/**
 * Converts source files and resources of a project from javax to jakarta, updates web.xml schemas, fixes simple
 * removed-API calls and reports the ones that need a developer.
 */
public final class SourceTextMigrator {

    private static final Set<String> EXT = Set.of("java", "kt", "groovy", "scala", "jsp", "jspx", "jspf", "tag", "tagx",
            "tld", "xml", "properties", "json", "yml", "yaml", "html", "xhtml", "vm", "ftl", "txt", "imports");
    private static final Set<String> SKIP_DIRS = Set.of(".git", "target", "build", ".gradle", "node_modules", ".idea",
            ".mvn", "out", ".settings");
    private static final Set<String> BUILD_FILES = Set.of("pom.xml", "build.gradle", "build.gradle.kts",
            "settings.gradle", "settings.gradle.kts", "libs.versions.toml", "build.xml", "ivy.xml");

    /** Mechanical fixes for removed Servlet 6 methods: old call -> new call. */
    private static final Map<Pattern, String> FIXES = new LinkedHashMap<>();
    /** Removed APIs that need a developer: pattern -> explanation. */
    private static final Map<Pattern, String> MANUAL = new LinkedHashMap<>();
    /** The Servlet 6.0 / Pages 3.1 removals start with Tomcat 10.1. */
    private static final io.github.tomcatupgrader.core.Since SERVLET_6 = io.github.tomcatupgrader.core.Since.of(
            "10.1.0-M1");

    static {
        FIXES.put(Pattern.compile("\\.encodeUrl\\("), ".encodeURL(");
        FIXES.put(Pattern.compile("\\.encodeRedirectUrl\\("), ".encodeRedirectURL(");
        FIXES.put(Pattern.compile("\\.isRequestedSessionIdFromUrl\\("), ".isRequestedSessionIdFromURL(");
        MANUAL.put(Pattern.compile("\\bSingleThreadModel\\b"), "SingleThreadModel was removed (Servlet 6.0); "
                + "synchronize explicitly");
        MANUAL.put(Pattern.compile("\\bHttpSessionContext\\b|getSessionContext\\("), "HttpSessionContext was removed");
        MANUAL.put(Pattern.compile("\\bHttpUtils\\b"), "HttpUtils was removed; use HttpServletRequest methods");
        MANUAL.put(Pattern.compile("\\.(getValueNames|putValue|removeValue)\\("), "HttpSession getValueNames/putValue/"
                + "removeValue were removed; use getAttributeNames/setAttribute/removeAttribute");
        MANUAL.put(Pattern.compile("\\.setStatus\\(\\s*[^,()]+,\\s*[^)]+\\)"), "setStatus(int, String) was removed; "
                + "use setStatus(int) (Tomcat has not sent the message since 8.5) or sendError(int, String)");
        MANUAL.put(Pattern.compile("\\b(getServlets|getServletNames)\\(\\)"), "ServletContext.getServlets/"
                + "getServletNames were removed");
        // a ServletContext-like receiver, an argument that is not a string, then a string
        MANUAL.put(Pattern.compile("(?:getServletContext\\(\\s*\\)|\\b\\w*(?:[cC]ontext|[cC]tx)\\w*)\\s*\\.\\s*log\\s*\\(\\s*"
                + "(?!\")(?:[^,;()\"]|\\([^()]*\\))+,\\s*\""), "ServletContext.log(Exception, String) was removed; use "
                + "log(String, Throwable)");
        MANUAL.put(Pattern.compile("\\b(?:req|request)\\w*\\s*\\.\\s*getRealPath\\s*\\("), "ServletRequest.getRealPath was "
                + "removed; use getServletContext().getRealPath");
        MANUAL.put(Pattern.compile("isParmetersProvided\\("), "MethodExpression.isParmetersProvided was removed; use "
                + "isParametersProvided");
        MANUAL.put(Pattern.compile("getFeatureDescriptors\\("), "ELResolver.getFeatureDescriptors was removed in EL "
                + "6.0 (Tomcat 11)");
        MANUAL.put(Pattern.compile("@ManagedBean\\b"), "jakarta.annotation.ManagedBean was removed in Annotations "
                + "3.0 (Tomcat 11); use CDI @Named");
        MANUAL.put(Pattern.compile("newPushBuilder\\("), "HTTP/2 server push was removed in Tomcat 11; "
                + "newPushBuilder() returns null");
        MANUAL.put(Pattern.compile("jsp\\.el\\.(ExpressionEvaluator|VariableResolver|FunctionMapper)"),
                "The legacy JSP EL API (jakarta.servlet.jsp.el.*) was removed in Pages 4.0 (Tomcat 11)");
    }

    private static final Pattern TAGLIB_URI = Pattern.compile("http://java\\.sun\\.com/jsp/jstl/(core|fmt|sql|xml|"
            + "functions)");

    private final MigrationContext ctx;
    private final Pattern profile;
    private int converted;
    private int renamed;

    public SourceTextMigrator(MigrationContext ctx) {
        this.ctx = ctx;
        this.profile = Namespaces.profile(ctx.options.profile);
    }

    public void migrate(Path root) throws IOException {
        Files.walkFileTree(root, new java.nio.file.SimpleFileVisitor<Path>() {
            @Override
            public java.nio.file.FileVisitResult preVisitDirectory(Path dir,
                    java.nio.file.attribute.BasicFileAttributes attrs) {
                return !dir.equals(root) && SKIP_DIRS.contains(FileUtil.fileName(dir))
                        ? java.nio.file.FileVisitResult.SKIP_SUBTREE : java.nio.file.FileVisitResult.CONTINUE;
            }

            @Override
            public java.nio.file.FileVisitResult visitFile(Path file, java.nio.file.attribute.BasicFileAttributes a)
                    throws IOException {
                handle(root, file);
                return java.nio.file.FileVisitResult.CONTINUE;
            }
        });
        if (converted > 0 || renamed > 0) {
            // named after the project, also when a copy of it was migrated
            Path project = ctx.options.project != null ? ctx.options.project : root;
            ctx.add(Rules.SRC_TEXT.finding(Severity.INFO).file(FileUtil.fileName(project)).fixed(true)
                    .message((ctx.options.dryRun ? "Would update " : "Updated ") + converted + " source/resource "
                            + "file(s)" + (renamed > 0 ? ", " + renamed + " service file rename(s)" : "")).build());
        }
    }

    private void handle(Path root, Path file) throws IOException {
        String name = FileUtil.fileName(file);
        String rel = FileUtil.rel(root, file);
        if (BUILD_FILES.contains(name)) {
            return;
        }
        Path target = file;
        if (rel.contains("META-INF/services/") && Namespaces.usesJavax(name, profile) && ctx.toJakarta()) {
            target = file.resolveSibling(Namespaces.convert(name, profile));
            if (!ctx.options.dryRun) {
                Files.move(file, target);
            }
            renamed++;
        }
        int dot = name.lastIndexOf('.');
        String ext = dot < 0 ? "" : name.substring(dot + 1).toLowerCase();
        boolean service = rel.contains("META-INF/services/");
        if (!EXT.contains(ext) && !service) {
            return;
        }
        FileUtil.Text t = FileUtil.readText(ctx.options.dryRun ? file : target);
        String s = t.content;
        String out = ctx.toJakarta() ? Namespaces.convert(s, profile) : s;
        if ((ext.equals("java") || ext.equals("kt") || ext.equals("groovy")) && SERVLET_6.in(ctx.targetVersion)) {
            out = fixes(out, rel);
        }
        if ((ext.equals("jsp") || ext.equals("jspx") || ext.equals("jspf") || ext.equals("tag"))
                && ctx.options.updateTaglibUris) {
            Matcher m = TAGLIB_URI.matcher(out);
            out = m.replaceAll("jakarta.tags.$1");
        }
        if (name.equals("web.xml") || name.equals("web-fragment.xml")) {
            if (ctx.toJakarta() || !ctx.minor()) {
                out = webXmlSchema(out, rel);
            }
            // the same rules as for deployed applications: removed filters, init-params, JAX-RPC ...
            out = new io.github.tomcatupgrader.config.WebXmlMigrator(ctx).applyRules(out, rel, false);
        }
        if (name.equals("context.xml") && rel.replace('\\', '/').contains("META-INF/")) {
            out = new io.github.tomcatupgrader.config.ServerXmlMigrator(ctx).migrate(out, rel,
                    io.github.tomcatupgrader.config.ServerXmlMigrator.Kind.CONTEXT);
        }
        if (!out.equals(s)) {
            if (!ctx.options.dryRun) {
                FileUtil.write(target, t, out);
            }
            converted++;
        }
    }

    private String fixes(String text, String rel) {
        String out = text;
        for (Map.Entry<Pattern, String> f : FIXES.entrySet()) {
            Matcher m = f.getKey().matcher(out);
            if (m.find()) {
                out = m.replaceAll(Matcher.quoteReplacement(f.getValue()));
                ctx.add(Rules.SRC_API.finding(Severity.INFO).file(rel).fixed(true).message("Replaced removed "
                        + f.getKey().pattern().replace("\\", "") + " with " + f.getValue()).build());
            }
        }
        RemovedServletApi.Result r = RemovedServletApi.fix(out);
        out = r.text;
        for (Map.Entry<String, Integer> c : r.changes.entrySet()) {
            ctx.add(Rules.SRC_API.finding(Severity.INFO).file(rel).fixed(true).message("Replaced removed "
                    + c.getKey() + (c.getValue() > 1 ? " (" + c.getValue() + " calls)" : "")).build());
        }
        String[] lines = out.split("\n", -1);
        for (Map.Entry<Pattern, String> f : MANUAL.entrySet()) {
            if (f.getValue().contains("Tomcat 11") && ctx.targetVersion.major() < 11) {
                continue;
            }
            List<Integer> at = new ArrayList<>();
            for (int i = 0; i < lines.length; i++) {
                String l = lines[i].trim();
                if (f.getKey().matcher(lines[i]).find() && !l.startsWith("//") && !l.startsWith("*")) {
                    at.add(i + 1);
                }
            }
            if (!at.isEmpty()) {
                ctx.add(Rules.SRC_API.finding(Severity.ERROR).file(rel).line(at.get(0)).message(f.getValue()
                        + (at.size() > 1 ? " (lines " + at.stream().map(String::valueOf)
                                .collect(java.util.stream.Collectors.joining(", ")) + ")" : ""))
                        .detail(lines[at.get(0) - 1].trim()).build());
            }
        }
        return out;
    }

    /** Moves a schema-based web.xml to the Jakarta EE namespace and the target Servlet version. */
    private String webXmlSchema(String text, String rel) {
        XmlDocument d;
        try {
            d = XmlDocument.parse(text);
        } catch (RuntimeException e) {
            return text;
        }
        XmlElement root = d.root();
        String ns = root.attr("xmlns");
        if (ns == null) {
            ctx.add(Rules.SRC_WEBXML.finding(Severity.INFO).file(rel).message("DTD-based (Servlet 2.3 or older) "
                    + "descriptor left unchanged; Tomcat still accepts it").build());
            return text;
        }
        String servlet = ctx.targetVersion.servletSpec();
        String xsd = (root.is("web-fragment") ? "web-fragment_" : "web-app_") + servlet.replace('.', '_') + ".xsd";
        String newNs = "https://jakarta.ee/xml/ns/jakartaee";
        if (ns.equals(newNs) && servlet.equals(root.attr("version"))) {
            return text;
        }
        String oldVersion = root.attr("version", "?");
        d.setAttr(root, "xmlns", newNs);
        if (root.hasAttr("xsi:schemaLocation")) {
            d.setAttr(root, "xsi:schemaLocation", newNs + " " + newNs + "/" + xsd);
        }
        d.setAttr(root, "version", servlet);
        ctx.add(Rules.SRC_WEBXML.finding(Severity.INFO).file(rel).fixed(true).message("Descriptor moved to the "
                + "Jakarta EE namespace, Servlet " + servlet + " (was " + oldVersion + ")").build());
        return d.render();
    }
}
