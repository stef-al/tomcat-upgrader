package io.github.tomcatupgrader.source;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

import io.github.tomcatupgrader.apps.Libraries;
import io.github.tomcatupgrader.core.Finding.Severity;
import io.github.tomcatupgrader.core.MigrationContext;
import io.github.tomcatupgrader.rules.Rules;
import io.github.tomcatupgrader.xml.XmlDocument;
import io.github.tomcatupgrader.xml.XmlElement;

/** Updates a Maven pom.xml for the target Tomcat: Jakarta dependencies, Java release, plugins, Spring Boot. */
public final class PomMigrator {

    private static final Set<String> JAVA_PROPS = Set.of("maven.compiler.source", "maven.compiler.target",
            "maven.compiler.release", "java.version", "jdk.version", "java.release", "javaVersion");

    private final MigrationContext ctx;
    private String file;
    /** groupId:artifactId of every dependency in the pom being migrated. */
    private final Set<String> declared = new HashSet<>();
    /** Spring Boot version found in the parent or BOM. */
    public String springBootVersion;

    public PomMigrator(MigrationContext ctx) {
        this.ctx = ctx;
    }

    public String migrate(String text, String fileLabel) {
        this.file = fileLabel;
        XmlDocument d = XmlDocument.parse(text).keepRemovedAsComments(false);
        XmlElement project = d.root();
        collectDeclared(project);
        int required = ctx.targetVersion.minimumJava();
        // Spring Boot parent
        XmlElement parent = project.child("parent");
        if (parent != null && "org.springframework.boot".equals(parent.childText("groupId"))) {
            springBootVersion = parent.childText("version");
            springBoot(d, parent.child("version"), "parent spring-boot-starter-parent");
        }
        for (XmlElement dep : project.descendants("dependency")) {
            String g = dep.childText("groupId");
            String a = dep.childText("artifactId");
            if (g == null || a == null) {
                continue;
            }
            if (g.equals("org.springframework.boot") && a.equals("spring-boot-dependencies")) {
                springBootVersion = resolveProp(project, dep.childText("version"));
                springBoot(d, dep.child("version"), "spring-boot-dependencies BOM");
                continue;
            }
            dependency(d, project, dep, g, a);
        }
        // properties
        XmlElement props = project.child("properties");
        if (props != null) {
            for (XmlElement p : props.children()) {
                String name = p.localName();
                String v = p.text().trim();
                if (JAVA_PROPS.contains(name) && javaFeature(v) > 0 && javaFeature(v) < required) {
                    d.setText(p, String.valueOf(required));
                    finding(Rules.SRC_JAVA, Severity.INFO, p, name + " " + v + " -> " + required, true);
                }
                if (name.equals("tomcat.version") && springBootVersion != null) {
                    String sbLine = Libraries.tomcatLineForSpringBoot(springBootVersion);
                    if (ctx.targetVersion.line().equals(sbLine)) {
                        d.setText(p, ctx.targetVersion.toString());
                        finding(Rules.SRC_SPRING_BOOT, Severity.INFO, p, "tomcat.version " + v + " -> "
                                + ctx.targetVersion + " (embedded Tomcat of Spring Boot " + springBootVersion + ")",
                                true);
                    }
                }
            }
        }
        plugins(d, project, required);
        return d.render();
    }

    private void collectDeclared(XmlElement project) {
        declared.clear();
        for (XmlElement dep : project.descendants("dependency")) {
            declared.add(dep.childText("groupId") + ":" + dep.childText("artifactId"));
        }
    }

    /** True if the mapping adds an artifact the pom does not declare yet. */
    private boolean extraMissing(DependencyMap.Mapping m) {
        return m.extra != null && !declared.contains(m.extra.newGroup + ":" + m.extra.newArtifact);
    }

    /** Declares the mapping's companion artifact next to {@code dep}, with the same scope. */
    private void insertExtra(XmlDocument d, XmlElement dep, DependencyMap.Mapping m) {
        String scope = dep.childText("scope");
        String xml = "<dependency>\n\t<groupId>" + m.extra.newGroup + "</groupId>\n\t<artifactId>"
                + m.extra.newArtifact + "</artifactId>\n" + (dep.child("version") != null ? "\t<version>"
                        + version(m.extra) + "</version>\n" : "") + (scope != null ? "\t<scope>" + scope
                                + "</scope>\n" : "") + "</dependency>";
        d.insertAfter(dep, xml);
        declared.add(m.extra.newGroup + ":" + m.extra.newArtifact);
    }

    /**
     * Adds companion artifacts that are missing next to dependencies already on their Jakarta coordinates (for
     * example after OpenRewrite): the WebSocket client API, the JSTL implementation.
     */
    public String addCompanions(String text, String fileLabel) {
        this.file = fileLabel;
        XmlDocument d = XmlDocument.parse(text).keepRemovedAsComments(false);
        XmlElement project = d.root();
        collectDeclared(project);
        for (XmlElement dep : project.descendants("dependency")) {
            String g = dep.childText("groupId");
            String a = dep.childText("artifactId");
            DependencyMap.Mapping m = g == null || a == null ? null : DependencyMap.find(g, a);
            if (m != null && g.equals(m.newGroup) && a.equals(m.newArtifact) && extraMissing(m)) {
                insertExtra(d, dep, m);
                finding(Rules.SRC_DEPENDENCY, Severity.INFO, dep, "Added " + m.extra.newGroup + ":"
                        + m.extra.newArtifact + " next to " + g + ":" + a + (m.note != null ? " - " + m.note : ""),
                        true);
            }
        }
        return d.render();
    }

    private void dependency(XmlDocument d, XmlElement project, XmlElement dep, String g, String a) {
        XmlElement verEl = dep.child("version");
        String version = verEl == null ? null : verEl.text().trim();
        DependencyMap.Mapping m = DependencyMap.find(g, a);
        boolean coordsChange = m != null && (!g.equals(m.newGroup) || !a.equals(m.newArtifact));
        if (m != null && (coordsChange || !version(m).equals(resolveProp(project, version)) || extraMissing(m))) {
            if (!ctx.toJakarta() && coordsChange) {
                return;
            }
            d.setText(dep.child("groupId"), m.newGroup);
            d.setText(dep.child("artifactId"), m.newArtifact);
            String nv = version(m);
            if (verEl != null) {
                d.setText(verEl, nv);
            }
            boolean extra = extraMissing(m);
            if (extra) {
                insertExtra(d, dep, m);
            }
            finding(Rules.SRC_DEPENDENCY, Severity.INFO, dep, g + ":" + a + (version != null ? ":" + version : "")
                    + " -> " + m.newGroup + ":" + m.newArtifact + (verEl != null ? ":" + nv : " (version managed "
                            + "elsewhere)") + (extra ? " + " + m.extra.newGroup + ":" + m.extra.newArtifact : "")
                    + (m.note != null && extra ? " - " + m.note : ""), true);
            return;
        }
        if (DependencyMap.isTomcatArtifact(g) && verEl != null) {
            String rv = resolveProp(project, version);
            if (rv != null && !rv.equals(ctx.targetVersion.toString())) {
                if (version.startsWith("${")) {
                    XmlElement prop = property(project, version);
                    if (prop != null) {
                        d.setText(prop, ctx.targetVersion.toString());
                    }
                } else {
                    d.setText(verEl, ctx.targetVersion.toString());
                }
                finding(Rules.SRC_DEPENDENCY, Severity.INFO, dep, g + ":" + a + " " + rv + " -> "
                        + ctx.targetVersion, true);
            }
            return;
        }
        String advice = DependencyMap.familyAdvice(g, a, resolveProp(project, version), ctx.targetVersion);
        if (advice != null && ctx.toJakarta()) {
            finding(Rules.SRC_DEPENDENCY, Severity.WARNING, dep, advice + " (the openrewrite engine automates many "
                    + "of these upgrades)", false);
        }
    }

    private String version(DependencyMap.Mapping m) {
        return m.version(ctx.targetVersion);
    }

    private void springBoot(XmlDocument d, XmlElement versionEl, String where) {
        String v = versionEl == null ? null : versionEl.text().trim();
        String line = Libraries.tomcatLineForSpringBoot(v);
        String wanted = Libraries.springBootForTomcat(ctx.targetVersion.line());
        if (line != null && line.equals(ctx.targetVersion.line())) {
            pinTomcatVersion(d, v);
            return;
        }
        if (ctx.options.springBootVersion != null && versionEl != null) {
            d.setText(versionEl, ctx.options.springBootVersion);
            finding(Rules.SRC_SPRING_BOOT, Severity.WARNING, versionEl, where + " " + v + " -> "
                    + ctx.options.springBootVersion + "; Spring Boot major upgrades also need code changes - review "
                    + "the Spring Boot migration guide or use --engine openrewrite", true);
            if (ctx.targetVersion.line().equals(Libraries.tomcatLineForSpringBoot(ctx.options.springBootVersion))) {
                pinTomcatVersion(d, ctx.options.springBootVersion);
            }
        } else {
            finding(Rules.SRC_SPRING_BOOT, Severity.ERROR, versionEl, "Spring Boot " + v + " embeds Tomcat " + line
                    + "; Tomcat " + ctx.targetVersion.line() + " needs Spring Boot " + wanted + ". Use --engine "
                    + "openrewrite (recipe " + OpenRewrite.springBootRecipe(ctx.targetVersion) + ") or pass "
                    + "--spring-boot-version", false);
        }
    }

    /**
     * Pins the embedded Tomcat of a Spring Boot project whose Spring Boot version already uses the target line (for
     * example after OpenRewrite upgraded Spring Boot) to the target release.
     */
    public String pinEmbeddedTomcat(String text, String fileLabel) {
        this.file = fileLabel;
        XmlDocument d = XmlDocument.parse(text).keepRemovedAsComments(false);
        XmlElement parent = d.root().child("parent");
        if (parent == null || !"org.springframework.boot".equals(parent.childText("groupId"))) {
            return text;
        }
        String v = resolveProp(d.root(), parent.childText("version"));
        if (v == null || !ctx.targetVersion.line().equals(Libraries.tomcatLineForSpringBoot(v))) {
            return text;
        }
        pinTomcatVersion(d, v);
        return d.render();
    }

    /**
     * Spring Boot manages the embedded Tomcat through the tomcat.version property; overriding it picks up newer patch
     * releases (and their security fixes) without changing Spring Boot.
     */
    private void pinTomcatVersion(XmlDocument d, String bootVersion) {
        XmlElement project = d.root();
        XmlElement props = project.child("properties");
        String target = ctx.targetVersion.toString();
        XmlElement existing = props == null ? null : props.child("tomcat.version");
        if (existing != null) {
            String old = existing.text().trim();
            if (!old.equals(target) && io.github.tomcatupgrader.core.TomcatVersion.isValid(old)
                    && io.github.tomcatupgrader.core.TomcatVersion.parse(old).compareTo(ctx.targetVersion) < 0) {
                d.setText(existing, target);
                finding(Rules.SRC_SPRING_BOOT, Severity.INFO, existing, "tomcat.version " + old + " -> " + target
                        + " (embedded Tomcat of Spring Boot " + bootVersion + ")", true);
            }
            return;
        }
        String xml = "<tomcat.version>" + target + "</tomcat.version>";
        if (props != null) {
            d.appendChild(props, xml);
        } else {
            XmlElement parent = project.child("parent");
            String block = "<properties>\n\t" + xml + "\n</properties>";
            if (parent != null) {
                d.insertAfter(parent, block);
            } else {
                d.prependChild(project, block);
            }
        }
        finding(Rules.SRC_SPRING_BOOT, Severity.INFO, project, "Spring Boot " + bootVersion + " already uses Tomcat "
                + ctx.targetVersion.line() + "; set tomcat.version=" + target + " to run the embedded Tomcat at that "
                + "patch level (remove the property when you upgrade Spring Boot)", true);
    }

    private void plugins(XmlDocument d, XmlElement project, int required) {
        for (XmlElement p : project.descendants("plugin")) {
            String g = p.childText("groupId");
            String a = p.childText("artifactId");
            if (a == null) {
                continue;
            }
            String v = resolveProp(project, p.childText("version"));
            if (a.equals("maven-war-plugin") && v != null && compare(v, "3.3.2") < 0 && !ctx.minor()) {
                d.setText(p.child("version"), "3.4.0");
                finding(Rules.SRC_PLUGIN, Severity.INFO, p, "maven-war-plugin " + v + " -> 3.4.0 (older versions "
                        + "fail on Java 16+)", true);
            } else if (a.equals("maven-compiler-plugin")) {
                if (v != null && compare(v, "3.8.0") < 0) {
                    d.setText(p.child("version"), "3.13.0");
                    finding(Rules.SRC_PLUGIN, Severity.INFO, p, "maven-compiler-plugin " + v + " -> 3.13.0", true);
                }
                XmlElement conf = p.child("configuration");
                if (conf != null) {
                    for (String c : new String[] {"source", "target", "release"}) {
                        XmlElement e = conf.child(c);
                        if (e != null && javaFeature(e.text().trim()) > 0 && javaFeature(e.text().trim()) < required) {
                            d.setText(e, String.valueOf(required));
                            finding(Rules.SRC_JAVA, Severity.INFO, e, "maven-compiler-plugin " + c + " -> " + required,
                                    true);
                        }
                    }
                }
            } else if ("org.apache.tomcat.maven".equals(g) || a.startsWith("tomcat7-maven-plugin")
                    || a.startsWith("tomcat6-maven-plugin")) {
                finding(Rules.SRC_PLUGIN, Severity.WARNING, p, DependencyMap.familyAdvice("org.apache.tomcat.maven", a,
                        v, ctx.targetVersion), false);
            } else if (a.equals("jetty-maven-plugin") && v != null && v.matches("^(9|10)\\..*")) {
                finding(Rules.SRC_PLUGIN, Severity.WARNING, p, "jetty-maven-plugin " + v + " runs javax; use Jetty 12 "
                        + "(org.eclipse.jetty.ee10/ee11:jetty-ee1x-maven-plugin) for local runs", false);
            }
        }
    }

    static int javaFeature(String v) {
        if (v == null || v.isEmpty()) {
            return 0;
        }
        String s = v.startsWith("1.") ? v.substring(2) : v;
        try {
            return Integer.parseInt(s.replaceAll("[^0-9].*$", ""));
        } catch (NumberFormatException e) {
            return 0;
        }
    }

    static int compare(String a, String b) {
        String[] x = a.split("[.-]");
        String[] y = b.split("[.-]");
        for (int i = 0; i < Math.max(x.length, y.length); i++) {
            int xi = i < x.length ? parse(x[i]) : 0;
            int yi = i < y.length ? parse(y[i]) : 0;
            if (xi != yi) {
                return Integer.compare(xi, yi);
            }
        }
        return 0;
    }

    private static int parse(String s) {
        try {
            return Integer.parseInt(s.replaceAll("\\D.*$", ""));
        } catch (NumberFormatException e) {
            return 0;
        }
    }

    private static XmlElement property(XmlElement project, String ref) {
        if (ref == null || !ref.startsWith("${") || !ref.endsWith("}")) {
            return null;
        }
        XmlElement props = project.child("properties");
        return props == null ? null : props.child(ref.substring(2, ref.length() - 1));
    }

    static String resolveProp(XmlElement project, String v) {
        if (v == null || !v.startsWith("${")) {
            return v;
        }
        XmlElement p = property(project, v);
        return p == null ? v : p.text().trim();
    }

    private void finding(io.github.tomcatupgrader.rules.Rule r, Severity s, XmlElement e, String msg, boolean fixed) {
        ctx.add(r.finding(s).file(file).line(e == null ? 0 : e.line()).message(msg).fixed(fixed).build());
    }

    /** Artifacts (groupId:artifactId) referenced by a pom, for reporting. */
    public static List<String> artifacts(String text) {
        List<String> out = new ArrayList<>();
        XmlDocument d = XmlDocument.parse(text);
        for (XmlElement dep : d.root().descendants("dependency")) {
            out.add(dep.childText("groupId") + ":" + dep.childText("artifactId"));
        }
        return out;
    }
}
