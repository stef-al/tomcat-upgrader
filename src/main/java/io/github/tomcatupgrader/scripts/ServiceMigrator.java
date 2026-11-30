package io.github.tomcatupgrader.scripts;

import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import io.github.tomcatupgrader.core.Finding.Severity;
import io.github.tomcatupgrader.core.MigrationContext;
import io.github.tomcatupgrader.jvm.JvmOptionMigrator;
import io.github.tomcatupgrader.rules.Rules;
import io.github.tomcatupgrader.util.FileUtil;

/** Carries service definitions over: systemd units (and drop-ins) and Windows procrun services. */
public final class ServiceMigrator {

    private final MigrationContext ctx;
    private final Map<String, String> replacements;

    /**
     * @param replacements literal replacements applied to unit files, longest first (paths and service names such
     *                     as tomcat9 -> tomcat11)
     */
    public ServiceMigrator(MigrationContext ctx, Map<String, String> replacements) {
        this.ctx = ctx;
        this.replacements = new LinkedHashMap<>();
        replacements.entrySet().stream().sorted((a, b) -> b.getKey().length() - a.getKey().length())
                .forEach(e -> this.replacements.put(e.getKey(), e.getValue()));
    }

    private String replace(String s) {
        String r = s;
        for (Map.Entry<String, String> e : replacements.entrySet()) {
            r = r.replace(e.getKey(), e.getValue());
        }
        return r;
    }

    // ------------------------------------------------------------------ systemd

    private static final Pattern ENV_PAIR = Pattern.compile("\"([^\"]*)\"|(\\S+)");

    public String migrateSystemdUnit(String text, String fileLabel) {
        String[] lines = text.replace("\r\n", "\n").split("\n", -1);
        List<String> out = new ArrayList<>();
        JvmOptionMigrator jvm = new JvmOptionMigrator(ctx);
        for (int i = 0; i < lines.length; i++) {
            String line = lines[i];
            String t = line.trim();
            if (t.startsWith("Environment=")) {
                String rest = t.substring("Environment=".length());
                Matcher m = ENV_PAIR.matcher(rest);
                List<String> parts = new ArrayList<>();
                while (m.find()) {
                    String assignment = m.group(1) != null ? m.group(1) : m.group(2);
                    int eq = assignment.indexOf('=');
                    String var = eq > 0 ? assignment.substring(0, eq) : "";
                    if (eq > 0 && EnvScriptMigrator.isOptionsVar(var)) {
                        List<String> tokens = JvmOptionMigrator.tokenize(assignment.substring(eq + 1));
                        List<String> migrated = jvm.migrate(tokens, fileLabel, i + 1);
                        assignment = assignment.substring(0, eq + 1) + replace(String.join(" ", migrated));
                    } else if ((var.equals("JAVA_HOME") || var.equals("JRE_HOME")) && ctx.options.javaHome != null) {
                        String old = assignment.substring(eq + 1);
                        String now = ctx.options.javaHome.toString();
                        if (!old.equals(now)) {
                            assignment = var + "=" + now;
                            ctx.add(Rules.JAVA_HOME.finding(Severity.INFO).file(fileLabel).line(i + 1).fixed(true)
                                    .message(var + " set to " + now + " (was " + old + ")").build());
                        }
                    } else if (var.equals("JAVA_HOME") || var.equals("JRE_HOME")) {
                        ctx.add(Rules.JAVA_HOME.finding(Severity.WARNING).file(fileLabel).line(i + 1)
                                .message(var + "=" + assignment.substring(eq + 1) + ": make sure it is Java "
                                        + ctx.targetVersion.minimumJava() + "+ (or pass --java-home)").build());
                    } else {
                        assignment = replace(assignment);
                    }
                    parts.add("\"" + assignment + "\"");
                }
                out.add("Environment=" + String.join(" ", parts));
                continue;
            }
            if (t.startsWith("Exec") && t.matches(".*\\s-security(\\s.*)?$")
                    && ctx.inTarget(Rules.SECURITY_MANAGER.since())) {
                ctx.add(Rules.SECURITY_MANAGER.finding(Severity.WARNING).file(fileLabel).line(i + 1).fixed(true)
                        .message("Removed -security: Tomcat " + ctx.targetVersion.line() + " cannot run under a "
                                + "SecurityManager (the old catalina.policy no longer applies)").build());
                line = line.replaceAll("\\s-security(?=\\s|$)", "");
            }
            if (t.startsWith("Description=") && t.contains("Tomcat " + ctx.sourceVersion.line())) {
                line = line.replace("Tomcat " + ctx.sourceVersion.line(), "Tomcat " + ctx.targetVersion.line());
            } else if (t.startsWith("Description=") && t.contains("Tomcat " + ctx.sourceVersion.major() + " ")) {
                line = line.replace("Tomcat " + ctx.sourceVersion.major() + " ", "Tomcat " + ctx.targetVersion.major()
                        + " ");
            }
            out.add(replace(line));
        }
        String result = String.join("\n", out);
        ctx.add(Rules.SYSTEMD.finding(Severity.INFO).file(fileLabel).fixed(true)
                .message("Generated systemd unit for the new installation; run 'systemctl daemon-reload' and enable "
                        + "it after stopping the old service").build());
        return result;
    }

    // ------------------------------------------------------------------ Windows procrun

    /** Procrun settings of one service, read from a .reg export. */
    public static final class ProcrunService {
        public String name;
        public String jvm;
        public final List<String> options = new ArrayList<>();
        public final List<String> options9 = new ArrayList<>();
        public Integer jvmMs;
        public Integer jvmMx;
        public Integer jvmSs;
        public String startMode;
        public String logPath;
        public String stdOutput;
        public String stdError;
    }

    private static final Pattern KEY = Pattern.compile("^\\[(.+)\\]$");
    private static final Pattern VALUE = Pattern.compile("^\"([^\"]+)\"=(.*)$");

    /** Parses a {@code reg export} file (UTF-16LE or UTF-8). */
    public static ProcrunService parseRegExport(String text) {
        ProcrunService s = new ProcrunService();
        String[] raw = text.replace("\r\n", "\n").split("\n");
        List<String> lines = new ArrayList<>();
        StringBuilder cont = null;
        for (String l : raw) {
            String t = l.trim();
            if (cont != null) {
                cont.append(t);
                if (!t.endsWith("\\")) {
                    lines.add(cont.toString());
                    cont = null;
                } else {
                    cont.setLength(cont.length() - 1);
                }
                continue;
            }
            if (t.endsWith("\\")) {
                cont = new StringBuilder(t.substring(0, t.length() - 1));
                continue;
            }
            lines.add(t);
        }
        String key = "";
        for (String l : lines) {
            Matcher k = KEY.matcher(l);
            if (k.matches()) {
                key = k.group(1);
                Matcher n = Pattern.compile("Procrun 2\\.0\\\\([^\\\\]+)").matcher(key);
                if (n.find()) {
                    s.name = n.group(1);
                }
                continue;
            }
            Matcher v = VALUE.matcher(l);
            if (!v.matches()) {
                continue;
            }
            String name = v.group(1);
            String val = v.group(2);
            String section = key.substring(key.lastIndexOf('\\') + 1);
            if (section.equals("Java")) {
                switch (name) {
                    case "Jvm":
                        s.jvm = regString(val);
                        break;
                    case "Options":
                        s.options.addAll(regMulti(val));
                        break;
                    case "Options9":
                        s.options9.addAll(regMulti(val));
                        break;
                    case "JvmMs":
                        s.jvmMs = regDword(val);
                        break;
                    case "JvmMx":
                        s.jvmMx = regDword(val);
                        break;
                    case "JvmSs":
                        s.jvmSs = regDword(val);
                        break;
                    default:
                        break;
                }
            } else if (section.equals("Start") && name.equals("Mode")) {
                // launch mode (jvm/exe/Java); the service start type lives in the SCM, not in this key
                s.startMode = regString(val);
            } else if (section.equals("Log")) {
                if (name.equals("Path")) {
                    s.logPath = regString(val);
                } else if (name.equals("StdOutput")) {
                    s.stdOutput = regString(val);
                } else if (name.equals("StdError")) {
                    s.stdError = regString(val);
                }
            }
        }
        return s;
    }

    private static String regString(String v) {
        if (v.startsWith("\"") && v.endsWith("\"")) {
            return v.substring(1, v.length() - 1).replace("\\\\", "\\").replace("\\\"", "\"");
        }
        return v;
    }

    private static Integer regDword(String v) {
        if (v.startsWith("dword:")) {
            return Integer.parseUnsignedInt(v.substring(6), 16);
        }
        return null;
    }

    private static List<String> regMulti(String v) {
        List<String> out = new ArrayList<>();
        if (!v.startsWith("hex(7):")) {
            out.add(regString(v));
            return out;
        }
        ByteArrayOutputStream b = new ByteArrayOutputStream();
        for (String h : v.substring(7).split(",")) {
            String x = h.trim();
            if (!x.isEmpty()) {
                b.write(Integer.parseInt(x, 16));
            }
        }
        String all = new String(b.toByteArray(), StandardCharsets.UTF_16LE);
        for (String s : all.split("\u0000")) {
            if (!s.isEmpty()) {
                out.add(s);
            }
        }
        return out;
    }

    /** Options that service.bat sets itself; they are not copied to avoid duplicates. */
    private static boolean managedByServiceBat(String opt) {
        String o = opt.toLowerCase(Locale.ROOT);
        return o.startsWith("-dcatalina.home=") || o.startsWith("-dcatalina.base=") || o.startsWith("-djava.io.tmpdir=")
                || o.startsWith("-dignore.endorsed.dirs=")
                || o.startsWith("-djava.util.logging.manager=") || o.startsWith("-djava.util.logging.config.file=")
                || o.startsWith("--add-opens") || o.startsWith("--add-exports") || o.startsWith("-djdk.tls.ephemeraldhkeysize")
                || o.startsWith("-djava.protocol.handler.pkgs") || o.startsWith("-dorg.apache.catalina.security.securitylistener.umask")
                || o.startsWith("--enable-native-access") || o.startsWith("-dsun.io.useCanonCaches".toLowerCase());
    }

    /** Generates a .bat that installs the new service with the migrated settings. */
    public String windowsInstallScript(ProcrunService old, String newName, String outHome, String outBase,
            String javaHome, String fileLabel) {
        JvmOptionMigrator jvm = new JvmOptionMigrator(ctx);
        List<String> opts = new ArrayList<>();
        String oldHome = null;
        String oldBase = null;
        for (String o : old.options) {
            String l = o.toLowerCase(Locale.ROOT);
            if (l.startsWith("-dcatalina.home=")) {
                oldHome = o.substring(o.indexOf('=') + 1);
            } else if (l.startsWith("-dcatalina.base=")) {
                oldBase = o.substring(o.indexOf('=') + 1);
            }
            if (!managedByServiceBat(o)) {
                opts.add(o);
            }
        }
        List<String> migrated = jvm.migrate(opts, fileLabel, 0);
        List<String> mapped = new ArrayList<>();
        for (String o : migrated) {
            // Paths of the old installation become the new one; cmd expands the variables when the script runs.
            String m = o;
            if (oldBase != null && !oldBase.isEmpty()) {
                m = m.replace(oldBase, "%CATALINA_BASE%");
            }
            if (oldHome != null && !oldHome.isEmpty() && !oldHome.equals(oldBase)) {
                m = m.replace(oldHome, "%CATALINA_HOME%");
            }
            mapped.add(replace(m));
        }
        String exe = "tomcat" + ctx.targetVersion.major() + ".exe";
        StringBuilder sb = new StringBuilder();
        sb.append("@echo off\r\n");
        sb.append("rem Generated by tomcat-upgrader: installs service ").append(newName).append(" for Tomcat ")
                .append(ctx.targetVersion).append("\r\n");
        sb.append("rem Old service: ").append(old.name).append(". Stop it first: net stop ").append(old.name)
                .append("\r\n");
        sb.append("setlocal\r\n");
        sb.append("set \"CATALINA_HOME=").append(outHome).append("\"\r\n");
        sb.append("set \"CATALINA_BASE=").append(outBase).append("\"\r\n");
        if (javaHome != null) {
            sb.append("set \"JAVA_HOME=").append(javaHome).append("\"\r\n");
        }
        sb.append("call \"%CATALINA_HOME%\\bin\\service.bat\" install ").append(newName).append("\r\n");
        sb.append("if errorlevel 1 exit /b 1\r\n");
        StringBuilder upd = new StringBuilder("\"%CATALINA_HOME%\\bin\\").append(exe).append("\" //US//")
                .append(newName);
        if (old.jvmMs != null) {
            upd.append(" --JvmMs ").append(old.jvmMs);
        }
        if (old.jvmMx != null) {
            upd.append(" --JvmMx ").append(old.jvmMx);
        }
        if (old.jvmSs != null) {
            upd.append(" --JvmSs ").append(old.jvmSs);
        }

        if (!mapped.isEmpty()) {
            upd.append(" ++JvmOptions \"").append(String.join(";", mapped).replace("\"", "\\\"")).append('"');
        }
        sb.append(upd).append("\r\n");
        sb.append("endlocal\r\n");
        if (!FileUtil.isWindows()) {
            ctx.add(Rules.WINDOWS_SERVICE.finding(Severity.WARNING).file(fileLabel).message("The service script was "
                    + "generated on a non-Windows machine: set CATALINA_HOME, CATALINA_BASE" + (javaHome != null
                            ? " and JAVA_HOME" : "") + " at its top to the Windows paths before running it").build());
        }
        ctx.add(Rules.WINDOWS_SERVICE.finding(Severity.INFO).file(fileLabel).fixed(true)
                .message("Generated an install script for service " + newName + " with " + mapped.size()
                        + " migrated JVM option(s)" + (old.jvmMx != null ? " and heap " + old.jvmMs + "/" + old.jvmMx
                                + " MB" : ""))
                .build());
        return sb.toString();
    }
}
