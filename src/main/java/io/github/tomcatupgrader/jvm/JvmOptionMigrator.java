package io.github.tomcatupgrader.jvm;

import java.io.IOException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

import io.github.tomcatupgrader.core.Finding.Severity;
import io.github.tomcatupgrader.core.MigrationContext;
import io.github.tomcatupgrader.rules.Rules;
import io.github.tomcatupgrader.util.Log;
import io.github.tomcatupgrader.util.Proc;

/**
 * Migrates a list of JVM options for the target Java and Tomcat: removes or replaces options the target JVM rejects
 * or ignores, converts legacy GC logging to unified logging, and turns removed Tomcat system properties into
 * configuration attributes.
 */
public final class JvmOptionMigrator {

    /** Outcome of probing an option against the real target JVM. */
    enum ProbeResult {
        OK, DEPRECATED, IGNORED, FAILS
    }

    private static final Map<String, ProbeResult> PROBE_CACHE = new HashMap<>();

    private final MigrationContext ctx;
    private final int jdk;
    private final boolean jdkKnown;

    public JvmOptionMigrator(MigrationContext ctx) {
        this(ctx, 0);
    }

    /**
     * @param javaFeature Java version the options will run on (e.g. the Java of a container image), or 0 to use the
     *                    target Java of the context
     */
    public JvmOptionMigrator(MigrationContext ctx, int javaFeature) {
        this.ctx = ctx;
        if (javaFeature > 0) {
            jdk = javaFeature;
            jdkKnown = true;
        } else if (ctx.targetJava != null) {
            jdk = ctx.targetJava.feature();
            jdkKnown = true;
        } else {
            jdk = Math.max(ctx.targetVersion.minimumJava(), 21);
            jdkKnown = false;
        }
    }

    public int assumedJdk() {
        return jdk;
    }

    /** Splits an option string like a shell would (quotes respected, quotes kept on the token). */
    public static List<String> tokenize(String s) {
        List<String> out = new ArrayList<>();
        StringBuilder cur = new StringBuilder();
        char quote = 0;
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            if (quote != 0) {
                cur.append(c);
                if (c == quote && (i == 0 || s.charAt(i - 1) != '\\')) {
                    quote = 0;
                }
            } else if (c == '"' || c == '\'') {
                quote = c;
                cur.append(c);
            } else if (Character.isWhitespace(c)) {
                if (cur.length() > 0) {
                    out.add(cur.toString());
                    cur.setLength(0);
                }
            } else {
                cur.append(c);
            }
        }
        if (cur.length() > 0) {
            out.add(cur.toString());
        }
        return out;
    }

    private static String unquote(String t) {
        return t.replace("\\\"", "\u0000").replace("\"", "").replace("'", "").replace("\u0000", "\"");
    }

    /** Migrates options; {@code origin}/{@code line} identify where they came from for the report. */
    public List<String> migrate(List<String> tokens, String origin, int line) {
        List<String> out = new ArrayList<>();
        List<String> gcLegacy = new ArrayList<>();
        int gcInsertAt = -1;
        boolean loggc = false;
        for (String x : tokens) {
            loggc |= unquote(x).startsWith("-Xloggc:");
        }
        for (int i = 0; i < tokens.size(); i++) {
            String raw = tokens.get(i);
            String t = unquote(raw);
            if (t.startsWith("$") || t.startsWith("%") || t.startsWith("${")) {
                out.add(raw);
                continue;
            }
            if (loggc && !ctx.keepJvmOptions && jdk >= 9 && (t.equals("-verbose:gc") || t.equals("-verbosegc"))) {
                // With -Xloggc the verbose output went to the GC log file; the new -Xlog setting covers it, while
                // keeping -verbose:gc would add GC lines to catalina.out.
                gcLegacy.add(t);
                if (gcInsertAt < 0) {
                    gcInsertAt = out.size();
                }
                continue;
            }
            // two-token options such as "--add-opens java.base/java.lang=ALL-UNNAMED" are kept as they are
            if (t.startsWith("-D")) {
                String kv = t.substring(2);
                int eq = kv.indexOf('=');
                String key = eq < 0 ? kv : kv.substring(0, eq);
                String val = eq < 0 ? "" : kv.substring(eq + 1);
                if ((key.equals("java.security.manager") || key.equals("java.security.policy"))
                        && ctx.inTarget(Rules.SECURITY_MANAGER.since())) {
                    finding(Rules.SECURITY_MANAGER, Severity.WARNING, origin, line, "Removed " + t
                            + ": Tomcat " + ctx.targetVersion.line() + " cannot run under a SecurityManager", true);
                    continue;
                }
                String renamed = SystemProperties.renamed(ctx, key);
                if (renamed != null) {
                    out.add(raw.replace(key, renamed));
                    finding(Rules.SYSPROP_REMOVED, Severity.INFO, origin, line, "Renamed -D" + key + " to -D"
                            + renamed, true);
                    continue;
                }
                String rewritten = SystemProperties.rewriteValue(key, val);
                if (!rewritten.equals(val)) {
                    out.add(raw.replace(val, rewritten));
                    finding(Rules.SYSPROP_ATTRIBUTE, Severity.INFO, origin, line, "Updated -D" + key + " to the "
                            + "class name used by Tomcat " + ctx.targetVersion.line(), true);
                    continue;
                }
                if (SystemProperties.apply(ctx, key, val, origin, line)) {
                    continue;
                }
            }
            if (ctx.keepJvmOptions && t.startsWith("-X")) {
                out.add(raw);
                continue;
            }
            JvmFlags.Flag f = JvmFlags.match(t);
            // Java 8 has no unified logging: the legacy GC flags are the right ones there.
            if (f != null && f.action == JvmFlags.Action.GC_LOG && jdk >= 9) {
                gcLegacy.add(t);
                if (gcInsertAt < 0) {
                    gcInsertAt = out.size();
                }
                continue;
            }
            if (f != null && f.action != JvmFlags.Action.GC_LOG && f.affects(jdk)) {
                boolean breaks = (f.failsIn > 0 && jdk >= f.failsIn) || (f.ignoredIn > 0 && jdk >= f.ignoredIn);
                if (f.action == JvmFlags.Action.REPLACE) {
                    String repl = replacement(f, t);
                    out.add(repl);
                    finding(Rules.JVM_OPTION, breaks ? Severity.WARNING : Severity.INFO, origin, line, "Replaced " + t
                            + " with " + repl + " (" + f.status(jdk) + "; " + f.note + ")", true);
                } else if (breaks) {
                    finding(Rules.JVM_OPTION, f.harmlessToDrop() ? Severity.INFO : Severity.WARNING, origin, line,
                            "Removed " + t + " (" + f.status(jdk) + "; " + f.note + ")", true);
                } else {
                    out.add(raw);
                    finding(Rules.JVM_OPTION, Severity.INFO, origin, line, t + " is " + f.status(jdk) + " (" + f.note
                            + ")", false);
                }
                continue;
            }
            if (f == null && (t.startsWith("-XX:") || (t.startsWith("-X") && !t.startsWith("-Xlog")))) {
                ProbeResult pr = probe(t);
                if (pr == ProbeResult.FAILS || pr == ProbeResult.IGNORED) {
                    finding(Rules.JVM_OPTION, Severity.WARNING, origin, line, "Removed " + t + ": "
                            + ctx.targetJava + (pr == ProbeResult.FAILS ? " refuses to start with it" : " ignores it"),
                            true);
                    continue;
                }
                if (pr == ProbeResult.DEPRECATED) {
                    finding(Rules.JVM_OPTION, Severity.INFO, origin, line, t + " is deprecated in " + ctx.targetJava,
                            false);
                }
            }
            out.add(raw);
        }
        if (!gcLegacy.isEmpty()) {
            String xlog = toUnifiedLogging(gcLegacy);
            if (xlog != null) {
                out.add(gcInsertAt, xlog);
            }
            finding(Rules.GC_LOGGING, Severity.WARNING, origin, line, "Converted " + gcLegacy + " to "
                    + (xlog == null ? "(nothing)" : xlog), true);
        }
        return out;
    }

    private static String replacement(JvmFlags.Flag f, String t) {
        if (f.replacement.endsWith("Percentage=")) {
            String n = t.substring(t.indexOf('=') + 1);
            try {
                double frac = Double.parseDouble(n);
                long pct = Math.round(100.0 / frac);
                return f.replacement + pct;
            } catch (NumberFormatException e) {
                return f.replacement + "25";
            }
        }
        return f.replacement;
    }

    /** Builds one -Xlog option equivalent to the legacy GC logging flags. */
    static String toUnifiedLogging(List<String> legacy) {
        boolean details = false;
        boolean any = false;
        String file = null;
        boolean date = false;
        boolean uptime = false;
        String count = null;
        String size = null;
        boolean rotation = false;
        Set<String> extra = new LinkedHashSet<>();
        for (String t : legacy) {
            boolean on = !t.startsWith("-XX:-");
            if (t.matches("-XX:[+-]PrintGCDetails")) {
                details = on;
                any |= on;
            } else if (t.matches("-XX:[+-]PrintGC")) {
                any |= on;
            } else if (t.startsWith("-Xloggc:")) {
                file = t.substring("-Xloggc:".length());
                any = true;
            } else if (t.contains("PrintGCDateStamps")) {
                date = on;
            } else if (t.contains("PrintGCTimeStamps")) {
                uptime = on;
            } else if (t.contains("UseGCLogFileRotation")) {
                rotation = on;
            } else if (t.startsWith("-XX:NumberOfGCLogFiles=")) {
                count = t.substring(t.indexOf('=') + 1);
            } else if (t.startsWith("-XX:GCLogFileSize=")) {
                size = t.substring(t.indexOf('=') + 1);
            } else if (on && t.contains("PrintTenuringDistribution")) {
                extra.add("gc+age=trace");
            } else if (on && t.contains("PrintHeapAtGC")) {
                extra.add("gc+heap=debug");
            } else if (on && (t.contains("PrintGCApplicationStoppedTime")
                    || t.contains("PrintGCApplicationConcurrentTime"))) {
                extra.add("safepoint");
            } else if (on && t.contains("PrintAdaptiveSizePolicy")) {
                extra.add("gc+ergo*=trace");
            } else if (on && t.contains("PrintReferenceGC")) {
                extra.add("gc+ref=debug");
            } else if (on && t.contains("PrintStringDeduplicationStatistics")) {
                extra.add("gc+stringdedup*=debug");
            }
        }
        if (!any && extra.isEmpty()) {
            return null;
        }
        StringBuilder sel = new StringBuilder(details || !any ? "gc*" : "gc");
        for (String e : extra) {
            sel.append(',').append(e);
        }
        StringBuilder sb = new StringBuilder("-Xlog:").append(sel);
        String decorators = (date ? "time," : "") + "uptime,level,tags";
        if (file != null) {
            sb.append(":file=").append(file).append(':').append(decorators);
            if (rotation && (count != null || size != null)) {
                sb.append(':');
                if (count != null) {
                    sb.append("filecount=").append(count);
                }
                if (size != null) {
                    sb.append(count != null ? "," : "").append("filesize=").append(size.toUpperCase().replace("B", ""));
                }
            }
        } else if (date || uptime) {
            sb.append(":stdout:").append(decorators);
        }
        return sb.toString();
    }

    private ProbeResult probe(String option) {
        if (!ctx.options.probeJvm || ctx.targetJava == null || ctx.targetJava.executable() == null) {
            return ProbeResult.OK;
        }
        String key = ctx.targetJava.home() + "|" + option;
        synchronized (PROBE_CACHE) {
            if (PROBE_CACHE.containsKey(key)) {
                return PROBE_CACHE.get(key);
            }
        }
        ProbeResult r = ProbeResult.OK;
        try {
            Path java = ctx.targetJava.executable();
            Proc.Result res = Proc.run(List.of(java.toString(), option, "-version"), null, null, 30);
            String o = res.output.toLowerCase();
            if (!res.ok()) {
                r = ProbeResult.FAILS;
            } else if (o.contains("ignoring option") || o.contains("support was removed") || o.contains("obsolete")) {
                r = ProbeResult.IGNORED;
            } else if (o.contains("deprecated")) {
                r = ProbeResult.DEPRECATED;
            }
        } catch (IOException e) {
            Log.debug("Probe of %s failed: %s", option, e.getMessage());
        }
        synchronized (PROBE_CACHE) {
            PROBE_CACHE.put(key, r);
        }
        return r;
    }

    private void finding(io.github.tomcatupgrader.rules.Rule rule, Severity sev, String origin, int line, String msg,
            boolean fixed) {
        ctx.add(rule.finding(sev).file(origin).line(line).message(msg).fixed(fixed)
                .detail(jdkKnown ? null : "Target Java unknown; assumed Java " + jdk + ". Pass --java-home to check "
                        + "against the real runtime.").build());
    }
}
