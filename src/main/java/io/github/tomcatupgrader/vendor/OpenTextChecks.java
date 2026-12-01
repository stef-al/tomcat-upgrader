package io.github.tomcatupgrader.vendor;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import io.github.tomcatupgrader.core.Finding.Severity;
import io.github.tomcatupgrader.core.MigrationContext;
import io.github.tomcatupgrader.core.Since;
import io.github.tomcatupgrader.rules.Rules;

/**
 * Installation-wide checks for OpenText products, run after scripts, services, configuration and applications were
 * migrated: native library paths, Tomcat settings OpenText documents for its products, the Windows service OTDS
 * refers to.
 */
public final class OpenTextChecks {

    /** A migrated file: where it came from and its text before and after. */
    public static final class Text {
        public final String label;
        public final String before;
        public final String after;

        public Text(String label, String before, String after) {
            this.label = label;
            this.before = before;
            this.after = after;
        }
    }

    /** maxPartCount (and maxPartHeaderSize) were added to the Connector in these releases. */
    static final Since MAX_PART_COUNT = Since.of("9.0.106", "10.1.42", "11.0.8");

    private static final Pattern LIB_PATH = Pattern.compile("(?i)(LD_LIBRARY_PATH|java\\.library\\.path)\\s*[=:]\\s*"
            + "[\"']?([^\"'\\s;]+(?: [^\"'\\s;=-][^\"'\\s;]*)*)");
    private static final Pattern PATH_VAR = Pattern.compile("(?i)(?:^|[\\s;\"'])(?:set\\s+)?\"?PATH=([^\"\\r\\n]+)");

    private final MigrationContext ctx;

    public OpenTextChecks(MigrationContext ctx) {
        this.ctx = ctx;
    }

    /**
     * @param files       migrated scripts, environment files, units and service definitions
     * @param serverXml   the migrated server.xml (null if unknown)
     * @param oldService  the Windows service name of the old installation (null if none)
     * @param newService  the Windows service name of the new installation (null if none)
     */
    public void run(List<Text> files, String serverXml, String oldService, String newService) {
        archiveCenter(files);
        brava(files);
        webViewerHttp2(serverXml);
        multipartLimits(serverXml);
        otdsService(oldService, newService);
    }

    boolean has(OpenText.Product p) {
        for (OpenText.Detection d : ctx.vendorApps) {
            if (d.product == p) {
                return true;
            }
        }
        return false;
    }

    /** Native library directories configured in the old files, with the file that sets them. */
    static Map<String, String> libraryDirs(List<Text> files, String marker) {
        Map<String, String> out = new LinkedHashMap<>();
        for (Text f : files) {
            if (f.before == null) {
                continue;
            }
            for (Pattern pattern : new Pattern[] {LIB_PATH, PATH_VAR}) {
                Matcher m = pattern.matcher(f.before);
                while (m.find()) {
                    for (String dir : splitPathList(m.group(m.groupCount()))) {
                        if (relevant(dir, marker)) {
                            out.putIfAbsent(dir, f.label);
                        }
                    }
                }
            }
        }
        return out;
    }

    /** Splits a path list: on ';' for Windows paths (whose drive letters contain ':'), else on ':' and ';'. */
    static List<String> splitPathList(String value) {
        boolean windows = value.contains("\\") || value.matches("^[A-Za-z]:[\\\\/].*");
        List<String> out = new java.util.ArrayList<>();
        for (String s : value.split(windows ? ";" : "[:;]")) {
            String t = s.trim().replaceAll("[\"']+$", "");
            if (!t.isEmpty()) {
                out.add(t);
            }
        }
        return out;
    }

    private static boolean relevant(String dir, String marker) {
        String d = dir.trim().toLowerCase(Locale.ROOT);
        return !d.isEmpty() && !d.startsWith("$") && !d.startsWith("%") && d.matches(marker);
    }

    private static boolean keptIn(List<Text> files, String dir) {
        for (Text f : files) {
            if (f.after != null && f.after.contains(dir)) {
                return true;
            }
        }
        return false;
    }

    private void archiveCenter(List<Text> files) {
        boolean mentioned = false;
        for (Text f : files) {
            if (f.before != null && f.before.toLowerCase(Locale.ROOT).matches("(?s).*(ds_jni|[/\\\\]otac).*")) {
                mentioned = true;
            }
        }
        if (!has(OpenText.Product.ARCHIVE_CENTER) && !mentioned) {
            return;
        }
        // Archive Center's own directories (Brava!'s license library is reported separately)
        Map<String, String> dirs = libraryDirs(files, "(?!.*brava).*(otac|archive|opentext|ixos).*");
        if (dirs.isEmpty()) {
            ctx.add(Rules.VENDOR_ENVIRONMENT.finding(Severity.WARNING).message("Archive Center loads native libraries "
                    + "(libds_jni and the libraries it needs) from its installation; none of the migrated scripts, "
                    + "units or service settings puts them on LD_LIBRARY_PATH, PATH or java.library.path, so the old "
                    + "Tomcat gets them elsewhere (the service account's environment, a wrapper script). Give the new "
                    + "Tomcat the same setting, or Archive Center fails with UnsatisfiedLinkError (SAP KBA 3331486)")
                    .build());
            return;
        }
        dirs.forEach((dir, where) -> {
            boolean kept = keptIn(files, dir);
            ctx.add(Rules.VENDOR_ENVIRONMENT.finding(kept ? Severity.INFO : Severity.WARNING).file(where).fixed(kept)
                    .message(kept ? "Archive Center native library directory " + dir + " kept for the new Tomcat"
                            : "Archive Center native library directory " + dir + " is not in the migrated files; "
                                    + "add it to the new Tomcat's environment").build());
        });
    }

    private void brava(List<Text> files) {
        Map<String, String> dirs = libraryDirs(files, ".*brava.*");
        if (dirs.isEmpty() && !has(OpenText.Product.BRAVA)) {
            return;
        }
        dirs.forEach((dir, where) -> {
            boolean kept = keptIn(files, dir);
            ctx.add(Rules.VENDOR_ENVIRONMENT.finding(kept ? Severity.INFO : Severity.WARNING).file(where).fixed(kept)
                    .message(kept ? "Brava! license library path " + dir + " kept for the new Tomcat"
                            : "Brava! license library path " + dir + " is not in the migrated files").build());
        });
        if (has(OpenText.Product.BRAVA)) {
            ctx.add(Rules.VENDOR_ENVIRONMENT.finding(Severity.INFO).message("Brava! Server's server.properties holds "
                    + "URLs of this Tomcat (done.servlet.url, routing.service.callback.host/port); check them if the "
                    + "new instance uses another host name or port").build());
        }
    }

    private void webViewerHttp2(String serverXml) {
        if (serverXml == null || !has(OpenText.Product.IMAGING_WEB_VIEWER) || ctx.targetVersion.major() < 10
                || !serverXml.contains("Http2Protocol")) {
            return;
        }
        ctx.add(Rules.VENDOR_TOMCAT.finding(Severity.WARNING).file("conf/server.xml").message("Imaging Web Viewer: "
                + "OpenText reports that Web Viewer 23.4 and later is unresponsive in Firefox when HTTP/2 is "
                + "configured on Tomcat 10 (Imaging Web Viewer 24.4 release notes); the migrated server.xml enables "
                + "HTTP/2 (Http2Protocol). Apply the release notes' workaround or serve Web Viewer from a connector "
                + "without HTTP/2").build());
    }

    private void multipartLimits(String serverXml) {
        if (!has(OpenText.Product.APPLICATION_SECURITY) || !ctx.inTarget(MAX_PART_COUNT)
                || serverXml != null && serverXml.contains("maxPartCount")) {
            return;
        }
        ctx.add(Rules.VENDOR_TOMCAT.finding(Severity.WARNING).file("conf/server.xml").message("Application Security: "
                + "OpenText documents maxPartCount=\"-1\" on the Connector for recent Tomcat 10.1 releases, which "
                + "limit the number of parts of a multipart request (System Requirements 25.4). Add it to the "
                + "connector that serves Application Security if uploads fail; it removes the limit, so keep "
                + "maxPostSize in place").build());
    }

    private void otdsService(String oldService, String newService) {
        if (!has(OpenText.Product.OTDS) || oldService == null || newService == null
                || oldService.equalsIgnoreCase(newService)) {
            return;
        }
        ctx.add(Rules.VENDOR_TOMCAT.finding(Severity.WARNING).message("OTDS records the Tomcat it is installed in "
                + "(service name and directory, in its Windows registry settings). The new service is " + newService
                + " instead of " + oldService + ": install the OTDS release for Tomcat " + ctx.targetVersion.line()
                + " against the new Tomcat, which updates these settings").build());
    }
}
