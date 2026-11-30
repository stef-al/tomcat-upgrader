package io.github.tomcatupgrader.scripts;

import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import io.github.tomcatupgrader.core.Finding.Severity;
import io.github.tomcatupgrader.core.MigrationContext;
import io.github.tomcatupgrader.discovery.JavaRuntime;
import io.github.tomcatupgrader.jvm.JvmOptionMigrator;
import io.github.tomcatupgrader.rules.Rules;

/**
 * Migrates environment scripts: bin/setenv.sh, bin/setenv.bat, /etc/default/tomcatN, /etc/tomcat/tomcat.conf,
 * /etc/sysconfig/tomcat. JVM option variables are migrated option by option; everything else is kept verbatim.
 */
public final class EnvScriptMigrator {

    private static final Pattern SH_ASSIGN = Pattern.compile("^(\\s*)(export\\s+)?([A-Za-z_][A-Za-z0-9_]*)=(.*)$");
    private static final Pattern BAT_ASSIGN = Pattern.compile("^(\\s*)set\\s+(\"?)([A-Za-z_][A-Za-z0-9_]*)=(.*)$",
            Pattern.CASE_INSENSITIVE);

    private final MigrationContext ctx;
    private final JvmOptionMigrator jvm;
    /** Old path -> new path, longest first. */
    private final Map<String, String> pathMap = new LinkedHashMap<>();

    public EnvScriptMigrator(MigrationContext ctx, Map<String, String> pathMap) {
        this.ctx = ctx;
        this.jvm = new JvmOptionMigrator(ctx);
        if (pathMap != null) {
            pathMap.entrySet().stream().sorted((a, b) -> b.getKey().length() - a.getKey().length())
                    .forEach(e -> this.pathMap.put(e.getKey(), e.getValue()));
        }
    }

    static boolean isOptionsVar(String name) {
        String n = name.toUpperCase(Locale.ROOT);
        return n.endsWith("_OPTS") || n.endsWith("_OPTIONS") || n.equals("JAVA_OPTS") || n.equals("CATALINA_OPTS");
    }

    private String mapPaths(String s) {
        String r = s;
        for (Map.Entry<String, String> e : pathMap.entrySet()) {
            r = r.replace(e.getKey(), e.getValue());
        }
        return r;
    }

    // ------------------------------------------------------------------ shell

    public String migrateShell(String text, String fileLabel) {
        String sep = text.contains("\r\n") ? "\r\n" : "\n";
        String[] lines = text.replace("\r\n", "\n").split("\n", -1);
        List<String> out = new ArrayList<>();
        for (int i = 0; i < lines.length; i++) {
            String line = lines[i];
            int lineNo = i + 1;
            String trimmed = line.trim();
            if (trimmed.startsWith("#") || trimmed.isEmpty()) {
                out.add(line);
                continue;
            }
            Matcher m = SH_ASSIGN.matcher(line);
            if (!m.matches()) {
                out.add(mapPathsLogged(line, fileLabel, lineNo));
                if (trimmed.contains("-security") && ctx.inTarget(Rules.SECURITY_MANAGER.since())) {
                    ctx.add(Rules.SECURITY_MANAGER.finding(Severity.ERROR).file(fileLabel).line(lineNo)
                            .message("This line passes -security; Tomcat " + ctx.targetVersion.line()
                                    + " no longer supports the SecurityManager").build());
                }
                continue;
            }
            // collect a quoted value spanning several lines
            String value = m.group(4);
            int consumed = 0;
            while (unbalanced(value) && i + 1 + consumed < lines.length) {
                consumed++;
                value = value + "\n" + lines[i + consumed];
            }
            i += consumed;
            String indent = m.group(1);
            String export = m.group(2) == null ? "" : m.group(2);
            String name = m.group(3);
            String result = assignment(indent, export, name, value, fileLabel, lineNo, false);
            out.add(result);
        }
        return String.join(sep, out);
    }

    private static boolean unbalanced(String v) {
        int dq = 0;
        int sq = 0;
        for (int i = 0; i < v.length(); i++) {
            char c = v.charAt(i);
            if (c == '\\') {
                i++;
                continue;
            }
            if (c == '"' && sq % 2 == 0) {
                dq++;
            } else if (c == '\'' && dq % 2 == 0) {
                sq++;
            }
        }
        return dq % 2 == 1 || sq % 2 == 1;
    }

    private String mapPathsLogged(String line, String fileLabel, int lineNo) {
        String mapped = mapPaths(line);
        if (!mapped.equals(line)) {
            ctx.add(Rules.ENV_FILE.finding(Severity.INFO).file(fileLabel).line(lineNo).fixed(true)
                    .message("Updated installation path").detail(line.trim() + "\n-> " + mapped.trim()).build());
        }
        return mapped;
    }

    /** Splits {@code "..."}, {@code '...'} or bare values; returns [quote, inner, trailing]. */
    private static String[] splitValue(String value) {
        String v = value;
        if (v.startsWith("\"") || v.startsWith("'")) {
            char q = v.charAt(0);
            int end = -1;
            for (int i = 1; i < v.length(); i++) {
                if (v.charAt(i) == '\\') {
                    i++;
                    continue;
                }
                if (v.charAt(i) == q) {
                    end = i;
                    break;
                }
            }
            if (end > 0) {
                return new String[] {String.valueOf(q), v.substring(1, end), v.substring(end + 1)};
            }
        }
        int sp = indexOfUnescapedSpace(v);
        if (sp >= 0) {
            return new String[] {"", v.substring(0, sp), v.substring(sp)};
        }
        return new String[] {"", v, ""};
    }

    private static int indexOfUnescapedSpace(String v) {
        for (int i = 0; i < v.length(); i++) {
            if (v.charAt(i) == '\\') {
                i++;
                continue;
            }
            if (v.charAt(i) == ' ' || v.charAt(i) == '\t') {
                return i;
            }
        }
        return -1;
    }

    private String assignment(String indent, String prefix, String name, String value, String fileLabel, int lineNo,
            boolean batch) {
        String upper = name.toUpperCase(Locale.ROOT);
        String[] parts = splitValue(value);
        String quote = parts[0];
        String inner = parts[1];
        String trailing = parts[2];
        String rebuiltName = name;
        if (isOptionsVar(name)) {
            List<String> tokens = JvmOptionMigrator.tokenize(inner.replace("\n", " "));
            List<String> migrated = jvm.migrate(tokens, fileLabel, lineNo);
            List<String> mapped = new ArrayList<>();
            for (String t : migrated) {
                mapped.add(mapPaths(t));
            }
            boolean onlySelfRef = true;
            for (String t : mapped) {
                if (!(t.startsWith("$") || t.startsWith("%") || t.startsWith("\"$"))) {
                    onlySelfRef = false;
                }
            }
            String newInner = String.join(" ", mapped);
            if (mapped.equals(tokens)) {
                return render(indent, prefix, rebuiltName, quote, inner, trailing, batch);
            }
            if (mapped.isEmpty() || (onlySelfRef && !tokens.isEmpty() && mapped.size() < tokens.size())) {
                return commentOut(render(indent, prefix, rebuiltName, quote, inner, trailing, batch),
                        "all options on this line were removed for the target Java/Tomcat", batch);
            }
            return render(indent, prefix, rebuiltName, quote, newInner, trailing, batch);
        }
        switch (upper) {
            case "JAVA_HOME":
            case "JRE_HOME":
                return javaHome(indent, prefix, name, quote, inner, trailing, fileLabel, lineNo, batch);
            case "LOGGING_CONFIG":
                if (ctx.inTarget(Rules.LOGGING_CONFIG_ENV.since())) {
                    rebuiltName = batch ? "CATALINA_LOGGING_CONFIG" : "CATALINA_LOGGING_CONFIG";
                    ctx.add(Rules.LOGGING_CONFIG_ENV.finding(Severity.INFO).file(fileLabel).line(lineNo).fixed(true)
                            .message("Renamed LOGGING_CONFIG to CATALINA_LOGGING_CONFIG").build());
                }
                break;
            case "JAVA_ENDORSED_DIRS":
                if (ctx.keepJvmOptions || (ctx.targetJava != null && ctx.targetJava.feature() < 9)) {
                    break; // still supported on Java 8
                }
                List<String> endorsedJars = jarsIn(sourcePath(inner));
                ctx.add(Rules.ENDORSED.finding(endorsedJars.isEmpty() ? Severity.INFO : Severity.WARNING)
                        .file(fileLabel).line(lineNo).fixed(true)
                        .message("Commented out JAVA_ENDORSED_DIRS: endorsed directories are not supported on Java 9+"
                                + (endorsedJars.isEmpty() ? "" : "; the directory holds " + endorsedJars
                                        + ": drop them if the JDK now provides the API, or move them to lib/"))
                        .build());
                return commentOut(render(indent, prefix, name, quote, inner, trailing, batch),
                        "endorsed standards are not supported on Java 9+", batch);
            case "SECURITY_MANAGER":
                if (ctx.inTarget(Rules.SECURITY_MANAGER.since()) && inner.trim().equalsIgnoreCase("true")) {
                    ctx.add(Rules.SECURITY_MANAGER.finding(Severity.WARNING).file(fileLabel).line(lineNo).fixed(true)
                            .message("Disabled SECURITY_MANAGER: Tomcat " + ctx.targetVersion.line()
                                    + " cannot run under a SecurityManager").build());
                    return commentOut(render(indent, prefix, name, quote, inner, trailing, batch),
                            "SecurityManager support was removed in Tomcat 11", batch);
                }
                break;
            default:
                break;
        }
        String mappedInner = mapPaths(inner);
        if (!mappedInner.equals(inner)) {
            ctx.add(Rules.ENV_FILE.finding(Severity.INFO).file(fileLabel).line(lineNo).fixed(true)
                    .message("Updated installation path in " + name).build());
        }
        return render(indent, prefix, rebuiltName, quote, mappedInner, trailing, batch);
    }

    private String javaHome(String indent, String prefix, String name, String quote, String inner, String trailing,
            String fileLabel, int lineNo, boolean batch) {
        int required = ctx.targetVersion.minimumJava();
        String given = ctx.options.javaHome == null ? null : ctx.options.javaHome.toString();
        boolean windowsPath = given != null && (given.matches("^[A-Za-z]:[\\\\/].*") || given.startsWith("\\\\"));
        if (given != null && windowsPath != batch) {
            // --java-home describes this machine; a setenv.bat on Linux (or setenv.sh on Windows) is for another one.
            ctx.add(Rules.JAVA_HOME.finding(Severity.WARNING).file(fileLabel).line(lineNo)
                    .message(name + "=" + inner + " is for " + (batch ? "Windows" : "Unix") + " hosts and was left "
                            + "unchanged (--java-home is a " + (windowsPath ? "Windows" : "Unix") + " path); point it "
                            + "to a Java " + required + "+ installation there").build());
            return render(indent, prefix, name, quote, inner, trailing, batch);
        }
        if (given != null) {
            String newHome = given;
            if (!newHome.equals(inner)) {
                ctx.add(Rules.JAVA_HOME.finding(Severity.INFO).file(fileLabel).line(lineNo).fixed(true)
                        .message(name + " set to " + newHome + " (was " + inner + ")").build());
            }
            return render(indent, prefix, name, quote, newHome, trailing, batch);
        }
        if (!inner.contains("$") && !inner.contains("%")) {
            Path p = Paths.get(inner);
            if (Files.isDirectory(p)) {
                JavaRuntime jr = JavaRuntime.at(p);
                if (jr != null && jr.feature() < required) {
                    ctx.add(Rules.JAVA_HOME.finding(Severity.ERROR).file(fileLabel).line(lineNo)
                            .message(name + " points to Java " + jr.version() + "; Tomcat "
                                    + ctx.targetVersion.line() + " needs Java " + required + "+. Pass --java-home or "
                                    + "edit this line").build());
                }
            } else {
                ctx.add(Rules.JAVA_HOME.finding(Severity.WARNING).file(fileLabel).line(lineNo)
                        .message(name + "=" + inner + " cannot be checked on this machine; make sure it is Java "
                                + required + "+").build());
            }
        }
        return render(indent, prefix, name, quote, inner, trailing, batch);
    }

    private boolean batchQuoted = true;

    private String render(String indent, String prefix, String name, String quote, String inner,
            String trailing, boolean batch) {
        if (batch) {
            boolean q = batchQuoted;
            return indent + "set " + (q ? "\"" : "") + name + "=" + inner + (q ? "\"" : "") + trailing;
        }
        return indent + prefix + name + "=" + quote + inner + quote + trailing;
    }

    private static String commentOut(String line, String reason, boolean batch) {
        String c = batch ? "rem " : "# ";
        StringBuilder sb = new StringBuilder();
        sb.append(c).append("tomcat-upgrader: ").append(reason).append(batch ? "\r\n" : "\n");
        String[] ls = line.split("\n", -1);
        for (int i = 0; i < ls.length; i++) {
            if (i > 0) {
                sb.append('\n');
            }
            sb.append(c).append(ls[i]);
        }
        return sb.toString();
    }

    // ------------------------------------------------------------------ Windows batch

    public String migrateBatch(String text, String fileLabel) {
        String sep = text.contains("\r\n") ? "\r\n" : "\n";
        String[] lines = text.replace("\r\n", "\n").split("\n", -1);
        List<String> out = new ArrayList<>();
        for (int i = 0; i < lines.length; i++) {
            String line = lines[i];
            String trimmed = line.trim().toLowerCase(Locale.ROOT);
            if (trimmed.startsWith("rem") || trimmed.startsWith("::") || trimmed.isEmpty()) {
                out.add(line);
                continue;
            }
            Matcher m = BAT_ASSIGN.matcher(line);
            if (!m.matches()) {
                out.add(mapPathsLogged(line, fileLabel, i + 1));
                continue;
            }
            String quoted = m.group(2);
            String rest = m.group(4);
            String trailing = "";
            String inner = rest;
            if (!quoted.isEmpty()) {
                int end = rest.lastIndexOf('"');
                if (end >= 0) {
                    inner = rest.substring(0, end);
                    trailing = rest.substring(end + 1);
                }
            }
            batchQuoted = !quoted.isEmpty();
            String value = "\"" + inner + (quoted.isEmpty() ? trailing : "") + "\"" + (quoted.isEmpty() ? "" : trailing);
            String r = assignment(m.group(1), "", m.group(3), value, fileLabel, i + 1, true);
            out.add(r.replace("\n", sep));
        }
        return String.join(sep, out);
    }

    /** Resolves $CATALINA_HOME / $CATALINA_BASE style references against the source installation. */
    private Path sourcePath(String v) {
        if (ctx.source == null) {
            return null;
        }
        String s = v.replace("\"", "");
        for (String n : new String[] {"CATALINA_HOME", "CATALINA_BASE"}) {
            String repl = (n.equals("CATALINA_HOME") ? ctx.source.home : ctx.source.base).toString();
            s = s.replace("${" + n + "}", repl).replace("$" + n, repl).replace("%" + n + "%", repl);
        }
        if (s.contains("$") || s.contains("%")) {
            return null;
        }
        try {
            return Paths.get(s);
        } catch (RuntimeException e) {
            return null;
        }
    }

    private static List<String> jarsIn(Path dir) {
        List<String> l = new java.util.ArrayList<>();
        if (dir == null || !Files.isDirectory(dir)) {
            return l;
        }
        try (java.util.stream.Stream<Path> st = Files.list(dir)) {
            st.map(p -> p.getFileName().toString()).filter(n -> n.endsWith(".jar")).sorted().forEach(l::add);
        } catch (java.io.IOException e) {
            // unreadable: nothing to report
        }
        return l;
    }
}
