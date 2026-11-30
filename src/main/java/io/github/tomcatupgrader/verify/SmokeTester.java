package io.github.tomcatupgrader.verify;

import java.io.IOException;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.TimeUnit;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import io.github.tomcatupgrader.core.Finding.Severity;
import io.github.tomcatupgrader.core.MigrationContext;
import io.github.tomcatupgrader.rules.Rules;
import io.github.tomcatupgrader.util.FileUtil;
import io.github.tomcatupgrader.util.Log;
import io.github.tomcatupgrader.xml.XmlDocument;
import io.github.tomcatupgrader.xml.XmlElement;

/**
 * Starts the migrated instance from a throw-away copy of its CATALINA_BASE with all ports shifted, waits for start-up,
 * requests every deployed application, shuts it down and reports problems found in the logs.
 */
public final class SmokeTester {

    private static final Pattern DEPLOYED = Pattern.compile(
            "Deployment of (?:web application archive|web application directory|deployment descriptor) \\[([^\\]]+)\\] "
                    + "has finished");
    private static final Pattern UNKNOWN_PROPERTY = Pattern.compile(
            "\\[SetPropertiesRule\\]\\{([^}]+)\\} Setting property \\[?'?([^'\\]]+)'?\\]? to \\[?'?([^'\\]]*)'?\\]? did not "
                    + "find a matching property");
    private static final Pattern STARTUP = Pattern.compile("Server startup in \\[?(\\d+)\\]? (?:ms|milliseconds)");

    private final MigrationContext ctx;

    public SmokeTester(MigrationContext ctx) {
        this.ctx = ctx;
    }

    /** Result of a run, for callers that want more than findings. */
    public static final class Outcome {
        public boolean started;
        public long startupMillis;
        public final Map<String, Integer> probes = new LinkedHashMap<>();
        public final List<String> problems = new ArrayList<>();
        public Path workDir;
        /** Exit code when the process ended before start-up completed, otherwise null. */
        public Integer exitCode;
    }

    public Outcome run(Path home, Path base, Path conf) throws IOException {
        Outcome out = new Outcome();
        Path tmp = Files.createTempDirectory("tomcat-verify-");
        out.workDir = tmp;
        int offset = ctx.options.portOffset;
        FileUtil.copyTree(conf, tmp.resolve("conf"));
        Ports ports = shiftPorts(tmp.resolve("conf/server.xml"), offset);
        for (String d : appBases(tmp.resolve("conf/server.xml"))) {
            Path srcDir = base.resolve(d);
            if (Files.isDirectory(srcDir) && !java.nio.file.Paths.get(d).isAbsolute()) {
                FileUtil.copyTree(srcDir, tmp.resolve(d));
            }
        }
        if (!base.equals(home) && Files.isDirectory(base.resolve("lib"))) {
            FileUtil.copyTree(base.resolve("lib"), tmp.resolve("lib"));
        }
        // Other directories of the base (shared/lib and similar class loader entries, relocated applications).
        for (Path d : FileUtil.list(base)) {
            String n = FileUtil.fileName(d);
            if (Files.isDirectory(d) && !Files.exists(tmp.resolve(n)) && !n.equals("upgrade-report")
                    && !java.util.Arrays.asList("bin", "conf", "lib", "logs", "temp", "work").contains(n)) {
                FileUtil.copyTree(d, tmp.resolve(n));
            }
        }
        for (String s : new String[] {"setenv.sh", "setenv.bat"}) {
            if (Files.isRegularFile(base.resolve("bin").resolve(s))) {
                FileUtil.copyFile(base.resolve("bin").resolve(s), tmp.resolve("bin").resolve(s));
            }
        }
        for (String d : new String[] {"logs", "temp", "work"}) {
            Files.createDirectories(tmp.resolve(d));
        }
        Path console = tmp.resolve("logs/console.log");
        boolean win = FileUtil.isWindows();
        List<String> cmd = new ArrayList<>();
        if (win) {
            cmd.add("cmd.exe");
            cmd.add("/c");
            cmd.add(home.resolve("bin/catalina.bat").toString());
        } else {
            cmd.add("/bin/sh");
            cmd.add(home.resolve("bin/catalina.sh").toString());
        }
        cmd.add("run");
        ProcessBuilder pb = new ProcessBuilder(cmd);
        pb.directory(tmp.toFile());
        pb.redirectErrorStream(true);
        pb.redirectOutput(console.toFile());
        Map<String, String> env = pb.environment();
        for (String v : new String[] {"_JAVA_OPTIONS", "JAVA_TOOL_OPTIONS", "JDK_JAVA_OPTIONS", "JAVA_OPTS",
            "CATALINA_OPTS", "CATALINA_PID", "CATALINA_OUT", "CATALINA_TMPDIR"}) {
            env.remove(v);
        }
        env.put("CATALINA_HOME", home.toString());
        env.put("CATALINA_BASE", tmp.toString());
        if (ctx.targetJava != null) {
            env.put("JAVA_HOME", ctx.targetJava.home().toString());
            env.remove("JRE_HOME");
        }
        Log.info("    starting Tomcat from %s (ports +%d)", tmp, offset);
        Process p = pb.start();
        long deadline = System.currentTimeMillis() + ctx.options.verifyTimeoutSeconds * 1000L;
        String log = "";
        try {
            while (System.currentTimeMillis() < deadline) {
                log = Files.exists(console) ? FileUtil.read(console) : "";
                Matcher m = STARTUP.matcher(log);
                if (m.find()) {
                    out.started = true;
                    out.startupMillis = Long.parseLong(m.group(1));
                    break;
                }
                if (!p.isAlive()) {
                    out.exitCode = p.exitValue();
                    break;
                }
                Thread.sleep(500);
            }
            if (out.started) {
                probe(out, log, ports);
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        } finally {
            stop(p, ports);
            log = Files.exists(console) ? FileUtil.read(console) : log;
        }
        analyzeLog(out, log, tmp);
        report(out, tmp);
        return out;
    }

    // ------------------------------------------------------------------ ports

    static final class Ports {
        int shutdown = -1;
        String shutdownCommand = "SHUTDOWN";
        int http = -1;
        int https = -1;
    }

    private Ports shiftPorts(Path serverXml, int offset) throws IOException {
        Ports ports = new Ports();
        XmlDocument d = XmlDocument.parse(FileUtil.read(serverXml));
        XmlElement server = d.root();
        String sp = ctx.resolve(server.attr("port", "8005"));
        try {
            int port = Integer.parseInt(sp);
            if (port > 0) {
                ports.shutdown = shift(port, offset);
                d.setAttr(server, "port", String.valueOf(ports.shutdown));
            }
        } catch (NumberFormatException e) {
            // leave as is
        }
        ports.shutdownCommand = server.attr("shutdown", "SHUTDOWN");
        for (XmlElement c : d.root().descendants("Connector")) {
            for (String a : new String[] {"port", "redirectPort"}) {
                String v = ctx.resolve(c.attr(a));
                if (v == null) {
                    continue;
                }
                try {
                    int port = Integer.parseInt(v);
                    if (port > 0) {
                        int np = shift(port, offset);
                        d.setAttr(c, a, String.valueOf(np));
                        if (a.equals("port")) {
                            String proto = c.attr("protocol", "HTTP/1.1").toUpperCase();
                            boolean ssl = "true".equalsIgnoreCase(c.attr("SSLEnabled"));
                            if (!proto.contains("AJP")) {
                                if (ssl && ports.https < 0) {
                                    ports.https = np;
                                } else if (!ssl && ports.http < 0) {
                                    ports.http = np;
                                }
                            }
                        }
                    }
                } catch (NumberFormatException e) {
                    // property placeholder that cannot be resolved; keep
                }
            }
        }
        FileUtil.write(serverXml, d.render());
        return ports;
    }

    private static int shift(int port, int offset) {
        int np = port + offset;
        return np > 65535 ? 20000 + (port % 10000) : np;
    }

    private Set<String> appBases(Path serverXml) throws IOException {
        Set<String> out = new LinkedHashSet<>();
        XmlDocument d = XmlDocument.parse(FileUtil.read(serverXml));
        for (XmlElement h : d.root().descendants("Host")) {
            out.add(ctx.resolve(h.attr("appBase", "webapps")));
            out.add(ctx.resolve(h.attr("legacyAppBase", "webapps-javaee")));
        }
        return out;
    }

    // ------------------------------------------------------------------ probing

    private void probe(Outcome out, String log, Ports ports) {
        if (ports.http < 0) {
            out.problems.add("no plain HTTP connector to probe");
            return;
        }
        Set<String> paths = new LinkedHashSet<>();
        Matcher m = DEPLOYED.matcher(log);
        while (m.find()) {
            String f = m.group(1).replace('\\', '/');
            String name = f.substring(f.lastIndexOf('/') + 1).replaceAll("\\.(war|xml)$", "");
            paths.add(contextPath(name) + "/");
        }
        paths.addAll(ctx.options.probePaths);
        for (String path : paths) {
            String url = "http://127.0.0.1:" + ports.http + path.replace("//", "/");
            try {
                HttpURLConnection c = (HttpURLConnection) new URL(url).openConnection(java.net.Proxy.NO_PROXY);
                c.setInstanceFollowRedirects(false);
                c.setConnectTimeout(5000);
                c.setReadTimeout(30000);
                int code = c.getResponseCode();
                out.probes.put(path, code);
                c.disconnect();
            } catch (IOException e) {
                out.probes.put(path, -1);
            }
        }
    }

    static String contextPath(String name) {
        if (name.equals("ROOT")) {
            return "";
        }
        String n = name;
        int v = n.indexOf("##");
        if (v >= 0) {
            n = n.substring(0, v);
        }
        return "/" + n.replace('#', '/');
    }

    private void stop(Process p, Ports ports) {
        if (!p.isAlive()) {
            return;
        }
        if (ports.shutdown > 0) {
            try (Socket s = new Socket()) {
                s.connect(new InetSocketAddress("127.0.0.1", ports.shutdown), 3000);
                OutputStream os = s.getOutputStream();
                os.write(ports.shutdownCommand.getBytes(StandardCharsets.US_ASCII));
                os.flush();
            } catch (IOException e) {
                Log.debug("Shutdown port not reachable: %s", e.getMessage());
            }
        }
        try {
            if (!p.waitFor(30, TimeUnit.SECONDS)) {
                p.descendants().forEach(ProcessHandle::destroy);
                p.destroy();
                if (!p.waitFor(10, TimeUnit.SECONDS)) {
                    p.descendants().forEach(ProcessHandle::destroyForcibly);
                    p.destroyForcibly();
                }
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            p.destroyForcibly();
        }
    }

    // ------------------------------------------------------------------ log analysis

    private void analyzeLog(Outcome out, String log, Path tmp) throws IOException {
        StringBuilder all = new StringBuilder(log);
        for (Path f : FileUtil.list(tmp.resolve("logs"))) {
            String n = FileUtil.fileName(f);
            if (n.startsWith("localhost.") && n.endsWith(".log")) {
                all.append('\n').append(FileUtil.read(f));
            }
        }
        String text = all.toString();
        Matcher u = UNKNOWN_PROPERTY.matcher(text);
        Set<String> seen = new LinkedHashSet<>();
        while (u.find()) {
            String key = u.group(1) + "@" + u.group(2);
            if (seen.add(key)) {
                ctx.add(Rules.VERIFY.finding(Severity.WARNING).file("conf/server.xml").message("Tomcat ignored "
                        + "attribute " + u.group(2) + "=\"" + u.group(3) + "\" on " + u.group(1)
                        + " (no matching property)").build());
            }
        }
        String[][] patterns = {
            {"Unrecognized VM option", "The JVM rejected an option"},
            {"Could not create the Java Virtual Machine", "The JVM did not start"},
            {"UnsupportedClassVersionError", "A class needs a newer Java"},
            {"One or more listeners failed to start", "An application's listener failed"},
            {"startup failed due to previous errors", "An application failed to start"},
            {"Error deploying", "An application could not be deployed"},
            {"java.lang.NoClassDefFoundError", "A class is missing at runtime"},
            {"java.lang.ClassNotFoundException", "A class could not be found"},
            {"java.lang.NoSuchMethodError", "A method is missing at runtime"},
            {"java.net.BindException", "A port is already in use"},
            {"Failed to initialize component", "A component failed to initialize"},
            {"Failed to start component", "A component failed to start"}};
        String[] lines = text.split("\r?\n");
        for (String[] pt : patterns) {
            for (int i = 0; i < lines.length; i++) {
                if (lines[i].contains(pt[0])) {
                    String context = lines[i].trim();
                    if (context.length() > 400) {
                        context = context.substring(0, 400) + "...";
                    }
                    out.problems.add(pt[1] + ": " + context);
                    ctx.add(Rules.VERIFY.finding(Severity.ERROR).file("verification log").message(pt[1])
                            .detail(context).build());
                    break;
                }
            }
        }
        int severe = 0;
        Set<String> warnings = new LinkedHashSet<>();
        for (String l : lines) {
            if (l.contains(" SEVERE ") || l.startsWith("SEVERE")) {
                severe++;
            }
            int w = l.indexOf(" WARNING [");
            if (w > 0 && !UNKNOWN_PROPERTY.matcher(l).find()) {
                // "dd-MMM-yyyy HH:mm:ss.SSS WARNING [thread] logger message": keep logger and message
                int close = l.indexOf("] ", w);
                String m = (close > 0 ? l.substring(close + 2) : l.substring(w)).trim();
                warnings.add(m.length() > 300 ? m.substring(0, 300) + "..." : m);
            }
        }
        if (!warnings.isEmpty()) {
            ctx.add(Rules.VERIFY.finding(Severity.INFO).file("verification log").message(warnings.size()
                    + " distinct WARNING message(s) during the test start (compare with the old instance's log)")
                    .detail(String.join("\n", warnings)).build());
        }
        if (severe > 0) {
            ctx.add(Rules.VERIFY.finding(Severity.WARNING).file("verification log").message(severe
                    + " SEVERE log line(s) during the test start; see " + tmp.resolve("logs")).build());
        }
    }

    private void report(Outcome out, Path tmp) {
        if (out.started) {
            ctx.add(Rules.VERIFY.finding(Severity.INFO).fixed(true).message("Migrated instance started in "
                    + out.startupMillis + " ms on Tomcat " + ctx.targetVersion + (ctx.targetJava != null ? " with "
                            + ctx.targetJava : "")).build());
        } else {
            ctx.add(Rules.VERIFY.finding(Severity.ERROR).message((out.exitCode != null ? "Tomcat exited with code "
                    + out.exitCode + " before start-up completed" : "Migrated instance did not start within "
                    + ctx.options.verifyTimeoutSeconds + " s") + "; see " + tmp.resolve("logs/console.log")).build());
        }
        for (Map.Entry<String, Integer> e : out.probes.entrySet()) {
            int code = e.getValue();
            // A context root without a welcome page answers 404; only requested probe paths must exist.
            boolean requested = ctx.options.probePaths.contains(e.getKey());
            Severity s = code < 0 || code >= 500 ? Severity.ERROR
                    : code == 404 && requested ? Severity.WARNING : Severity.INFO;
            ctx.add(Rules.VERIFY.finding(s).fixed(s == Severity.INFO && code != 404).message("GET " + e.getKey()
                    + " -> " + (code < 0 ? "no response" : "HTTP " + code)
                    + (code == 404 && !requested ? " (no welcome page at the context root)" : "")).build());
        }
        ctx.report.meta("Verification directory", tmp);
    }
}
