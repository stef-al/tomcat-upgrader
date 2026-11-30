package io.github.tomcatupgrader.apps;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;

import io.github.tomcatupgrader.bytecode.ApiModel;
import io.github.tomcatupgrader.bytecode.ArchiveScanner;
import io.github.tomcatupgrader.bytecode.ClassFile;
import io.github.tomcatupgrader.bytecode.Namespaces;
import io.github.tomcatupgrader.core.Finding.Severity;
import io.github.tomcatupgrader.core.MigrationContext;
import io.github.tomcatupgrader.core.Report;
import io.github.tomcatupgrader.rules.KnowledgeBase;
import io.github.tomcatupgrader.rules.Rule;
import io.github.tomcatupgrader.rules.Rules;

/** Turns the scan of one application (or library) into findings and a summary. */
public final class AppAnalyzer {

    public enum Namespace {
        JAVAX, JAKARTA, MIXED, NONE
    }

    private final MigrationContext ctx;
    private final Pattern profile;

    public AppAnalyzer(MigrationContext ctx) {
        this.ctx = ctx;
        this.profile = Namespaces.profile(ctx.options.profile);
    }

    public static Namespace namespace(ArchiveScanner.Result r) {
        boolean x = !r.javaxPackages.isEmpty() || !r.jspJavax.isEmpty();
        boolean j = !r.jakartaPackages.isEmpty();
        if (x && j) {
            return Namespace.MIXED;
        }
        return x ? Namespace.JAVAX : j ? Namespace.JAKARTA : Namespace.NONE;
    }

    /** Spring Boot version found among the bundled jars, or null. */
    public static String springBootVersion(ArchiveScanner.Result r) {
        for (ArchiveScanner.JarInfo j : r.jars) {
            if ("org.springframework.boot".equals(j.groupId) && "spring-boot".equals(j.artifactId)) {
                return j.version;
            }
            if (j.fileName().matches("spring-boot-\\d.*\\.jar")) {
                return j.fileName().replaceAll("^spring-boot-|\\.jar$", "");
            }
        }
        if (r.manifest != null) {
            return r.manifest.getMainAttributes().getValue("Spring-Boot-Version");
        }
        return null;
    }

    public static String embeddedTomcatVersion(ArchiveScanner.Result r) {
        for (ArchiveScanner.JarInfo j : r.jars) {
            if ("tomcat-embed-core".equals(j.artifactId)) {
                return j.version;
            }
            if (j.fileName().matches("tomcat-embed-core-\\d.*\\.jar")) {
                return j.fileName().replaceAll("^tomcat-embed-core-|\\.jar$", "");
            }
        }
        return null;
    }

    /**
     * Analyzes a scanned application.
     *
     * @param label     name used in findings
     * @param converted whether the scan is of the converted (jakarta) output
     */
    public Report.AppSummary analyze(ArchiveScanner.Result r, String label, boolean converted, Report.AppSummary s) {
        Report.AppSummary sum = s != null ? s : new Report.AppSummary();
        Namespace ns = namespace(r);
        if (sum.namespace == null) {
            sum.namespace = ns.name().toLowerCase();
        }
        int risk = 0;
        String sb = springBootVersion(r);
        sum.springBootVersion = sb;
        sum.embeddedTomcatVersion = embeddedTomcatVersion(r);

        if (!converted && ns == Namespace.MIXED) {
            ctx.add(Rules.APP_MIXED.finding(Severity.WARNING).file(label).message("Uses both javax "
                    + ArchiveScanner.summarize(r.javaxPackages, 5) + " and jakarta "
                    + ArchiveScanner.summarize(r.jakartaPackages, 5) + " packages; the javax parts will be converted")
                    .build());
            risk++;
        }
        if (sb != null && !converted) {
            String line = Libraries.tomcatLineForSpringBoot(sb);
            boolean compatible = line != null && line.equals(ctx.targetVersion.line());
            ctx.add(Rules.APP_SPRING_BOOT.finding(compatible ? Severity.INFO : Severity.WARNING).file(label)
                    .message("Spring Boot " + sb + " application (built for Tomcat " + line + ")" + (compatible ? ""
                            : "; for Tomcat " + ctx.targetVersion.line() + " upgrade it to Spring Boot "
                                    + Libraries.springBootForTomcat(ctx.targetVersion.line())
                                    + " in source (tomcat-upgrader source --project ...)"))
                    .build());
            if (!compatible) {
                risk += 2;
            }
        }
        // bundled libraries
        List<String> containerJars = new ArrayList<>();
        List<String> signed = new ArrayList<>();
        Map<String, String> frameworks = new LinkedHashMap<>();
        for (ArchiveScanner.JarInfo j : r.jars) {
            if (j.path.startsWith("WEB-INF/lib-provided/") || j.path.startsWith("BOOT-INF/")) {
                continue;
            }
            if (Libraries.isContainerJar(j)) {
                containerJars.add(j.fileName());
            }
            if (j.signed && !j.javaxPackages.isEmpty()) {
                signed.add(j.fileName());
            }
            Libraries.Advice a = Libraries.adviceFor(j);
            if (a != null && (!j.javaxPackages.isEmpty() || j.jakartaPackages.isEmpty())) {
                frameworks.putIfAbsent(a.name, a.jakartaRelease);
            }
        }
        if (!containerJars.isEmpty() && !converted) {
            ctx.add(Rules.APP_BUNDLED_API.finding(Severity.WARNING).file(label).message("Bundles container jars "
                    + containerJars + " in WEB-INF/lib; Tomcat ignores or conflicts with them - remove them from the "
                    + "build (scope provided)").build());
        }
        if (!signed.isEmpty() && !converted && ctx.toJakarta()) {
            ctx.add(Rules.APP_SIGNED.finding(Severity.WARNING).file(label).message("Signed jars " + signed
                    + " will lose their signatures when converted").build());
        }
        if (!frameworks.isEmpty() && !converted && ctx.toJakarta()) {
            sum.frameworks.addAll(frameworks.keySet());
            StringBuilder d = new StringBuilder();
            for (Map.Entry<String, String> e : frameworks.entrySet()) {
                d.append(e.getKey()).append(" -> ").append(e.getValue()).append('\n');
            }
            ctx.add(Rules.APP_FRAMEWORK.finding(Severity.INFO).file(label).message("Frameworks with native Jakarta "
                    + "releases: " + frameworks.keySet()).detail(d.toString().trim()).build());
            risk++;
        }
        if (r.precompiledJsp) {
            ctx.add(Rules.APP_PRECOMPILED_JSP.finding(Severity.WARNING).file(label).message("Contains precompiled "
                    + "JSP classes (org.apache.jsp.*); rebuild them with the Jasper of Tomcat "
                    + ctx.targetVersion.line() + ", or remove their servlet mappings so the JSP sources are compiled "
                    + "at runtime").build());
            risk += 2;
        }
        if (!r.jspPlugin.isEmpty() && ctx.inTarget(Rules.APP_JSP_PLUGIN.since()) && !converted) {
            ctx.add(Rules.APP_JSP_PLUGIN.finding(Severity.WARNING).file(label).message("jsp:plugin is used in "
                    + r.jspPlugin.size() + " page(s) and now renders nothing, e.g. " + r.jspPlugin.get(0)).build());
        }
        int target = ctx.targetJava != null ? ctx.targetJava.feature() : ctx.targetVersion.minimumJava();
        if (r.maxJava > target) {
            ctx.add(Rules.APP_CLASS_VERSION.finding(Severity.ERROR).file(label).message("Classes need Java "
                    + r.maxJava + " (e.g. " + r.maxJavaWhere + ") but the target runtime is Java " + target).build());
            risk += 3;
        }
        risk += apiChecks(r, label, converted, sum);
        sum.risk = risk >= 4 ? "high" : risk >= 2 ? "medium" : "low";
        return sum;
    }

    /** Checks references to removed container APIs and to Tomcat internals. Returns a risk score. */
    private int apiChecks(ArchiveScanner.Result r, String label, boolean converted, Report.AppSummary sum) {
        int risk = 0;
        ApiModel model = ApiModel.forLine(modelLine());
        boolean normalize = ctx.toJakarta() && !converted;
        Map<String, Set<String>> removed = new LinkedHashMap<>();
        Map<String, Set<String>> push = new LinkedHashMap<>();
        Map<String, Set<String>> internal = new LinkedHashMap<>();
        Map<String, Set<String>> internalMissing = new LinkedHashMap<>();
        for (int i = 0; i < r.memberRefs.size(); i++) {
            ClassFile.MemberRef m = r.memberRefs.get(i);
            String origin = r.memberRefOrigins.get(i);
            ClassFile.MemberRef n = normalize ? new ClassFileRef(m).jakarta() : m;
            if (model != null) {
                ApiModel.Status st = model.check(n);
                if (st == ApiModel.Status.MISSING_MEMBER || st == ApiModel.Status.MISSING_CLASS) {
                    removed.computeIfAbsent(n.toString(), k -> new LinkedHashSet<>()).add(origin);
                }
            }
            if (n.owner.equals("jakarta/servlet/http/HttpServletRequest") && n.name.equals("newPushBuilder")
                    && ctx.inTarget(Rules.APP_PUSH.since())) {
                push.computeIfAbsent(n.toString(), k -> new LinkedHashSet<>()).add(origin);
            }
        }
        for (Map.Entry<String, String> c : r.classRefs.entrySet()) {
            String cls = normalize ? Namespaces.toJakarta(c.getKey()) : c.getKey();
            String origin = c.getValue();
            if (model != null && model.checkClass(cls) == ApiModel.Status.MISSING_CLASS) {
                removed.computeIfAbsent(cls.replace('/', '.'), k -> new LinkedHashSet<>()).add(origin);
            }
            if (Namespaces.isTomcatInternal(cls) && !r.definedClasses.contains(cls) && !origin.contains(".jsp.")
                    && !origin.startsWith("org.apache.jsp") && !fromBundledTomcatJar(r, origin)) {
                if (!KnowledgeBase.tomcatClassExists(cls, ctx.targetVersion)) {
                    internalMissing.computeIfAbsent(cls.replace('/', '.'), k -> new LinkedHashSet<>()).add(origin);
                } else {
                    internal.computeIfAbsent(cls.replace('/', '.'), k -> new LinkedHashSet<>()).add(origin);
                }
            }
        }
        if (!removed.isEmpty()) {
            sum.removedApiUses = removed.size();
            ctx.add(Rules.APP_REMOVED_API.finding(Severity.ERROR).file(label).message(removed.size() + " API member(s) "
                    + "used by the application do not exist in Tomcat " + ctx.targetVersion.line() + " (fails at "
                    + "runtime with NoSuchMethodError/NoClassDefFoundError); change the code or upgrade the library")
                    .detail(describe(removed)).build());
            risk += 3;
        }
        if (!push.isEmpty()) {
            ctx.add(Rules.APP_PUSH.finding(Severity.WARNING).file(label).message("Uses HTTP/2 server push; "
                    + "newPushBuilder() returns null in Tomcat 11").detail(describe(push)).build());
        }
        if (!internalMissing.isEmpty()) {
            sum.internalApiUses += internalMissing.size();
            ctx.add(Rules.APP_INTERNAL_API.finding(Severity.ERROR).file(label).message("References Tomcat classes that "
                    + "no longer exist in " + ctx.targetVersion.line()).detail(describe(internalMissing)).build());
            risk += 3;
        }
        if (!internal.isEmpty()) {
            sum.internalApiUses += internal.size();
            ctx.add(Rules.APP_INTERNAL_API.finding(Severity.WARNING).file(label).message("References " + internal.size()
                    + " Tomcat internal class(es); internal APIs change between major versions - test these code "
                    + "paths").detail(describe(internal)).build());
            risk++;
        }
        return risk;
    }

    private static boolean fromBundledTomcatJar(ArchiveScanner.Result r, String origin) {
        int bang = origin.indexOf('!');
        if (bang < 0) {
            return false;
        }
        String jarPath = origin.substring(0, bang);
        for (ArchiveScanner.JarInfo j : r.jars) {
            if (j.path.equals(jarPath)) {
                return "org.apache.tomcat".equals(j.groupId) || "org.apache.tomcat.embed".equals(j.groupId)
                        || j.fileName().startsWith("tomcat-");
            }
        }
        return false;
    }

    private static String describe(Map<String, Set<String>> m) {
        StringBuilder sb = new StringBuilder();
        int n = 0;
        for (Map.Entry<String, Set<String>> e : m.entrySet()) {
            if (n++ >= 25) {
                sb.append("... and ").append(m.size() - 25).append(" more\n");
                break;
            }
            List<String> o = new ArrayList<>(e.getValue());
            sb.append(e.getKey()).append("  <- ").append(o.get(0));
            if (o.size() > 1) {
                sb.append(" (+").append(o.size() - 1).append(" more)");
            }
            sb.append('\n');
        }
        return sb.toString().trim();
    }

    private String modelLine() {
        int major = ctx.targetVersion.major();
        return major >= 11 ? "11.0" : major == 10 ? "10.1" : "9.0";
    }

    /** Helper to convert a member reference to jakarta names. */
    private static final class ClassFileRef {
        private final ClassFile.MemberRef m;

        ClassFileRef(ClassFile.MemberRef m) {
            this.m = m;
        }

        ClassFile.MemberRef jakarta() {
            return ClassFile.MemberRef.of(Namespaces.toJakarta(m.owner), m.name, Namespaces.toJakarta(m.descriptor), m.method);
        }
    }

    /** Analysis summary of a library jar in lib/. */
    public static Rule libRule() {
        return Rules.LIB_CONVERTED;
    }
}
