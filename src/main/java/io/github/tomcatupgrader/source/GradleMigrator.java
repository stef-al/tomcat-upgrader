package io.github.tomcatupgrader.source;

import java.util.regex.Matcher;
import java.util.regex.Pattern;

import io.github.tomcatupgrader.apps.Libraries;
import io.github.tomcatupgrader.core.Finding.Severity;
import io.github.tomcatupgrader.core.MigrationContext;
import io.github.tomcatupgrader.rules.Rules;

/**
 * Updates Gradle builds (Groovy and Kotlin DSL, and version catalogs). Works on the common declaration styles with
 * regular expressions and reports what it changed; unusual constructs are left for review.
 */
public final class GradleMigrator {

    private static final Pattern GAV = Pattern.compile("([\"'])([\\w.\\-]+):([\\w.\\-]+):([^\"':@]+)(:[^\"']*)?\\1");
    private static final Pattern MAP_NOTATION = Pattern.compile("group\\s*[:=]\\s*([\"'])([\\w.\\-]+)\\1\\s*,\\s*"
            + "name\\s*[:=]\\s*([\"'])([\\w.\\-]+)\\3\\s*,\\s*version\\s*[:=]\\s*([\"'])([^\"']+)\\5");
    private static final Pattern TOML_MODULE = Pattern.compile("module\\s*=\\s*\"([\\w.\\-]+):([\\w.\\-]+)\"(\\s*,\\s*"
            + "version\\s*=\\s*\")([^\"]+)(\")");
    private static final Pattern COMPAT = Pattern.compile("((?:source|target)Compatibility\\s*=\\s*)"
            + "(?:JavaVersion\\.VERSION_(1_8|\\d+)|['\"]?(1\\.8|\\d+)['\"]?)");
    private static final Pattern TOOLCHAIN = Pattern.compile("(JavaLanguageVersion\\.of\\()(\\d+)(\\))");
    private static final Pattern RELEASE = Pattern.compile("((?:options\\.release|release)\\s*(?:=|\\.set\\()\\s*)(\\d+)");
    private static final Pattern BOOT_PLUGIN = Pattern.compile("(id\\s*\\(?\\s*[\"']org\\.springframework\\.boot[\"']"
            + "\\s*\\)?\\s*version\\s*\\(?\\s*[\"'])([^\"']+)([\"'])");

    private final MigrationContext ctx;
    private String file;
    public String springBootVersion;

    public GradleMigrator(MigrationContext ctx) {
        this.ctx = ctx;
    }

    /** True if the build file declares group:artifact (string or map notation). */
    static boolean declares(String text, String group, String artifact) {
        return Pattern.compile("[\"']" + Pattern.quote(group + ":" + artifact) + "[:\"']").matcher(text).find()
                || Pattern.compile("group\\s*[:=]\\s*[\"']" + Pattern.quote(group) + "[\"']\\s*,\\s*name\\s*[:=]\\s*[\"']"
                        + Pattern.quote(artifact) + "[\"']").matcher(text).find();
    }

    /**
     * Adds companion artifacts missing next to dependencies already on their Jakarta coordinates (for example after
     * OpenRewrite): the WebSocket client API, the JSTL implementation.
     */
    public String addCompanions(String text, String fileLabel) {
        this.file = fileLabel;
        return replaceMapNotation(replaceGav(text));
    }

    public String migrate(String text, String fileLabel) {
        this.file = fileLabel;
        String out = text;
        out = replaceGav(out);
        out = replaceMapNotation(out);
        if (fileLabel.endsWith(".toml")) {
            out = replaceToml(out);
        }
        out = javaVersion(out);
        out = springBootPlugin(out);
        return out;
    }

    private int lineOf(String text, int idx) {
        int n = 1;
        for (int i = 0; i < idx && i < text.length(); i++) {
            if (text.charAt(i) == '\n') {
                n++;
            }
        }
        return n;
    }

    private String replaceGav(String text) {
        String sep = text.contains("\r\n") ? "\r\n" : "\n";
        String[] lines = text.split("\r?\n", -1);
        StringBuilder out = new StringBuilder();
        boolean kotlin = file != null && file.endsWith(".kts");
        for (int i = 0; i < lines.length; i++) {
            String line = lines[i];
            Matcher m = GAV.matcher(line);
            StringBuilder sb = new StringBuilder();
            String extraLine = null;
            while (m.find()) {
                String q = m.group(1);
                String g = m.group(2);
                String a = m.group(3);
                String v = m.group(4);
                String rest = m.group(5) == null ? "" : m.group(5);
                String replacement = m.group(0);
                DependencyMap.Mapping map = DependencyMap.find(g, a);
                if (map != null && ctx.toJakarta()) {
                    String nv = map.version(ctx.targetVersion);
                    replacement = q + map.newGroup + ":" + map.newArtifact + ":" + nv + rest + q;
                    if (map.extra != null && !declares(text, map.extra.newGroup, map.extra.newArtifact)) {
                        Matcher cfg = Pattern.compile("^(\\s*)(\\w+)").matcher(line);
                        if (cfg.find()) {
                            String coords = map.extra.newGroup + ":" + map.extra.newArtifact + ":"
                                    + map.extra.version(ctx.targetVersion);
                            extraLine = cfg.group(1) + cfg.group(2) + (kotlin ? "(\"" + coords + "\")" : " '" + coords
                                    + "'");
                        }
                    }
                    if (!replacement.equals(m.group(0)) || extraLine != null) {
                        finding(Severity.INFO, i + 1, g + ":" + a + ":" + v + " -> " + map.newGroup + ":"
                                + map.newArtifact + ":" + nv + (extraLine != null ? " (+ " + map.extra.newArtifact
                                        + ")" : ""), true);
                    }
                } else if (DependencyMap.isTomcatArtifact(g) && !v.startsWith("$")) {
                    replacement = q + g + ":" + a + ":" + ctx.targetVersion + rest + q;
                    finding(Severity.INFO, i + 1, g + ":" + a + " " + v + " -> " + ctx.targetVersion, true);
                } else {
                    String advice = DependencyMap.familyAdvice(g, a, v, ctx.targetVersion);
                    if (advice != null && ctx.toJakarta()) {
                        finding(Severity.WARNING, i + 1, advice, false);
                    }
                    if (g.equals("org.springframework.boot")) {
                        springBootVersion = v;
                    }
                }
                m.appendReplacement(sb, Matcher.quoteReplacement(replacement));
            }
            m.appendTail(sb);
            out.append(sb);
            if (extraLine != null) {
                out.append(sep).append(extraLine);
            }
            if (i < lines.length - 1) {
                out.append(sep);
            }
        }
        return out.toString();
    }

    private String replaceMapNotation(String text) {
        Matcher m = MAP_NOTATION.matcher(text);
        StringBuilder sb = new StringBuilder();
        String sep = text.contains("\r\n") ? "\r\n" : "\n";
        boolean kotlin = file != null && file.endsWith(".kts");
        int last = 0;
        while (m.find()) {
            if (m.start() < last) {
                continue;
            }
            String g = m.group(2);
            String a = m.group(4);
            String v = m.group(6);
            String replacement = m.group(0);
            DependencyMap.Mapping map = DependencyMap.find(g, a);
            String extraLine = null;
            if (map != null && ctx.toJakarta()) {
                String q = m.group(1);
                String nv = map.version(ctx.targetVersion);
                replacement = replacement.replace(q + g + q, q + map.newGroup + q).replace(q + a + q, q
                        + map.newArtifact + q).replace(q + v + q, q + nv + q);
                if (map.extra != null && !declares(text, map.extra.newGroup, map.extra.newArtifact)) {
                    // same configuration as the replaced dependency, on a line of its own
                    int lineStart = text.lastIndexOf('\n', m.start()) + 1;
                    Matcher cfg = Pattern.compile("^(\\s*)(\\w+)").matcher(text.substring(lineStart, m.start()));
                    if (cfg.find()) {
                        String coords = map.extra.newGroup + ":" + map.extra.newArtifact + ":"
                                + map.extra.version(ctx.targetVersion);
                        extraLine = cfg.group(1) + cfg.group(2) + (kotlin ? "(\"" + coords + "\")" : " '" + coords
                                + "'");
                    }
                }
                if (!replacement.equals(m.group(0)) || extraLine != null) {
                    finding(Severity.INFO, lineOf(text, m.start()), g + ":" + a + ":" + v + " -> " + map.newGroup
                            + ":" + map.newArtifact + ":" + nv + (extraLine != null ? " (+ " + map.extra.newArtifact
                                    + ")" : ""), true);
                }
            }
            sb.append(text, last, m.start()).append(replacement);
            last = m.end();
            if (extraLine != null) {
                int eol = text.indexOf('\n', m.end());
                int end = eol < 0 ? text.length() : eol > 0 && text.charAt(eol - 1) == '\r' ? eol - 1 : eol;
                sb.append(text, m.end(), end).append(sep).append(extraLine);
                last = end;
            }
        }
        sb.append(text.substring(last));
        return sb.toString();
    }

    private String replaceToml(String text) {
        Matcher m = TOML_MODULE.matcher(text);
        StringBuilder sb = new StringBuilder();
        while (m.find()) {
            String g = m.group(1);
            String a = m.group(2);
            String replacement = m.group(0);
            DependencyMap.Mapping map = DependencyMap.find(g, a);
            if (map != null && ctx.toJakarta()) {
                String nv = map.version(ctx.targetVersion);
                replacement = "module = \"" + map.newGroup + ":" + map.newArtifact + "\"" + m.group(3) + nv + m.group(5);
                finding(Severity.INFO, lineOf(text, m.start()), g + ":" + a + " -> " + map.newGroup + ":"
                        + map.newArtifact + ":" + nv, true);
            }
            m.appendReplacement(sb, Matcher.quoteReplacement(replacement));
        }
        m.appendTail(sb);
        String out = sb.toString();
        if (out.contains("javax.") && ctx.toJakarta()) {
            finding(Severity.WARNING, 0, "Version catalog still mentions javax artifacts (e.g. with version.ref); "
                    + "update them manually", false);
        }
        return out;
    }

    private String javaVersion(String text) {
        int required = ctx.targetVersion.minimumJava();
        String out = text;
        Matcher m = COMPAT.matcher(out);
        StringBuilder sb = new StringBuilder();
        while (m.find()) {
            String v = m.group(2) != null ? m.group(2).replace('_', '.') : m.group(3);
            int f = PomMigrator.javaFeature(v);
            String rep = m.group(0);
            if (f > 0 && f < required) {
                rep = m.group(1) + (m.group(2) != null ? "JavaVersion.VERSION_" + required : "'" + required + "'");
                finding(Severity.INFO, lineOf(text, m.start()), m.group(0).trim() + " -> " + rep.trim(), true);
            }
            m.appendReplacement(sb, Matcher.quoteReplacement(rep));
        }
        m.appendTail(sb);
        out = sb.toString();
        for (Pattern p : new Pattern[] {TOOLCHAIN, RELEASE}) {
            Matcher t = p.matcher(out);
            StringBuilder sb2 = new StringBuilder();
            while (t.find()) {
                int f = Integer.parseInt(t.group(2));
                String rep = t.group(0);
                if (f < required) {
                    rep = t.group(1) + required + (t.groupCount() >= 3 && t.group(3) != null ? t.group(3) : "");
                    finding(Severity.INFO, lineOf(out, t.start()), t.group(0).trim() + " -> " + rep.trim(), true);
                }
                t.appendReplacement(sb2, Matcher.quoteReplacement(rep));
            }
            t.appendTail(sb2);
            out = sb2.toString();
        }
        return out;
    }

    private String springBootPlugin(String text) {
        Matcher m = BOOT_PLUGIN.matcher(text);
        StringBuilder sb = new StringBuilder();
        while (m.find()) {
            String v = m.group(2);
            springBootVersion = v;
            String rep = m.group(0);
            String line = Libraries.tomcatLineForSpringBoot(v);
            if (!ctx.targetVersion.line().equals(line)) {
                if (ctx.options.springBootVersion != null) {
                    rep = m.group(1) + ctx.options.springBootVersion + m.group(3);
                    ctx.add(Rules.SRC_SPRING_BOOT.finding(Severity.WARNING).file(file).line(lineOf(text, m.start()))
                            .fixed(true).message("Spring Boot plugin " + v + " -> " + ctx.options.springBootVersion
                                    + "; review the Spring Boot migration guide").build());
                } else {
                    ctx.add(Rules.SRC_SPRING_BOOT.finding(Severity.ERROR).file(file).line(lineOf(text, m.start()))
                            .message("Spring Boot " + v + " embeds Tomcat " + line + "; Tomcat "
                                    + ctx.targetVersion.line() + " needs Spring Boot "
                                    + Libraries.springBootForTomcat(ctx.targetVersion.line()) + " (use --engine "
                                    + "openrewrite or --spring-boot-version)").build());
                }
            }
            m.appendReplacement(sb, Matcher.quoteReplacement(rep));
        }
        m.appendTail(sb);
        return sb.toString();
    }

    private void finding(Severity s, int line, String msg, boolean fixed) {
        ctx.add(Rules.SRC_DEPENDENCY.finding(s).file(file).line(line).message(msg).fixed(fixed).build());
    }
}
