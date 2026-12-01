package io.github.tomcatupgrader.vendor;

import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.jar.Attributes;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import io.github.tomcatupgrader.bytecode.ArchiveScanner;
import io.github.tomcatupgrader.core.Finding.Severity;
import io.github.tomcatupgrader.core.TomcatVersion;

/**
 * OpenText products that run on Tomcat: how to recognize them and what OpenText has published about the Tomcat lines
 * they support. OpenText supports only its own releases on a given Tomcat line (not applications converted with the
 * migration tool), so a major Tomcat upgrade is an OpenText product upgrade. The facts below come from public
 * release notes, guides and support articles (see docs/OPENTEXT.md); OpenText's compatibility information on My
 * Support is authoritative.
 */
public final class OpenText {

    /** OpenText's support article with compatibility information, cited by OpenText staff on the developer forum. */
    public static final String COMPATIBILITY_KB = "https://support.opentext.com/csm?id=kb_article_view&sysparm_article="
            + "KB0775259";

    public enum Product {
        OTDS("OpenText Directory Services (OTDS)"),
        CONTENT_WEB_SERVICES("OpenText Content Web Services (Content Server)"),
        EXTENDED_ECM_WEB_SERVICES("OpenText Extended ECM web services"),
        ARCHIVE_CENTER("OpenText Archive Center"),
        IMAGING_WEB_VIEWER("OpenText Imaging Web Viewer"),
        BRAVA("OpenText Brava!"),
        APPWORKS_GATEWAY("OpenText AppWorks Gateway"),
        DOCUMENTUM("OpenText Documentum"),
        APPLICATION_SECURITY("OpenText Application Security (Fortify)"),
        OTHER("OpenText component");

        public final String label;

        Product(String label) {
            this.label = label;
        }
    }

    /** A recognized OpenText application or server library. */
    public static final class Detection {
        public final Product product;
        public final String name;
        public final String location;
        public final String version;
        public final String evidence;
        /** Settings found in the application that a reinstall overwrites (e.g. CWS context parameters). */
        public final Map<String, String> settings = new LinkedHashMap<>();

        Detection(Product product, String name, String location, String version, String evidence) {
            this.product = product;
            this.name = name;
            this.location = location;
            this.version = version;
            this.evidence = evidence;
        }

        public String label() {
            return product.label + (version != null ? " " + version : "");
        }
    }

    /** What to do with a recognized application and what to tell the user. */
    public static final class Advice {
        public final Severity severity;
        public final String message;
        /** False when OpenText does not support the result: a converted copy of its application. */
        public final boolean supported;

        Advice(Severity severity, String message, boolean supported) {
            this.severity = severity;
            this.message = message;
            this.supported = supported;
        }
    }

    /** Context names the OTDS installer creates (its descriptors point into the OTDS installation directory). */
    private static final Set<String> OTDS_CONTEXTS = Set.of("otdsws", "otds-admin", "ot-authws", "otds-v2",
            "otds-usergroup", "otds-fwd", "otds");
    private static final Pattern VERSIONED_JAR = Pattern.compile("(?i)([a-z][a-z0-9_.-]*?)[-_](\\d+\\.\\d+(?:\\.\\d+)*)"
            + "(?:[-_.][A-Za-z0-9]+)*\\.jar");

    private OpenText() {
    }

    // ------------------------------------------------------------------ detection

    /**
     * Recognizes an OpenText web application from its context name, location and contents.
     *
     * @return the detection, or null for applications that are not OpenText's
     */
    public static Detection detectApp(String name, Path src, ArchiveScanner.Result scan) {
        String n = name == null ? "" : name.toLowerCase(Locale.ROOT);
        String path = src == null ? "" : src.toString().replace('\\', '/').toLowerCase(Locale.ROOT);
        Product product;
        String evidence;
        if (OTDS_CONTEXTS.contains(n) || n.startsWith("otds") && (path.contains("otds")
                || hasPackage(scan, "com/opentext/otds/"))) {
            product = Product.OTDS;
            evidence = "context name " + name + (path.contains("otds") ? ", docBase in the OTDS installation" : "");
        } else if (n.equals("cws") || n.startsWith("cs-services") || n.startsWith("les-services")
                || scan.webXml != null && scan.webXml.contains("LivelinkServer")) {
            product = Product.CONTENT_WEB_SERVICES;
            evidence = scan.webXml != null && scan.webXml.contains("LivelinkServer")
                    ? "LivelinkServer parameter in web.xml" : "context name " + name;
        } else if (n.startsWith("ot-elib") || n.contains("xecm")) {
            product = Product.EXTENDED_ECM_WEB_SERVICES;
            evidence = "context name " + name;
        } else if (n.contains("brava")) {
            product = Product.BRAVA;
            evidence = "context name " + name;
        } else if (n.contains("webviewer") && (hasPackage(scan, "com/opentext/") || hasPackage(scan, "com/ixos/"))) {
            product = Product.IMAGING_WEB_VIEWER;
            evidence = "context name " + name + " with OpenText classes";
        } else if (hasPackage(scan, "com/opentext/ecm/asm/")) {
            product = Product.ARCHIVE_CENTER;
            evidence = "classes in com.opentext.ecm.asm";
        } else if (hasPackage(scan, "com/opentext/otag/")) {
            product = Product.APPWORKS_GATEWAY;
            evidence = "classes in com.opentext.otag";
        } else if (hasPackage(scan, "com/documentum/") || hasPackage(scan, "com/emc/documentum/")
                || hasPackage(scan, "com/emc/d2/")) {
            product = Product.DOCUMENTUM;
            evidence = "Documentum classes";
        } else if (hasPackage(scan, "com/fortify/")) {
            product = Product.APPLICATION_SECURITY;
            evidence = "classes in com.fortify";
        } else if (hasPackage(scan, "com/opentext/") || hasPackage(scan, "com/ixos/") || openTextManifest(scan)) {
            product = Product.OTHER;
            evidence = hasPackage(scan, "com/opentext/otds/") ? "uses the OTDS client classes" : "OpenText classes";
        } else {
            return null;
        }
        Detection d = new Detection(product, name, src == null ? null : src.toString(), version(scan, product),
                evidence);
        if (product == Product.CONTENT_WEB_SERVICES || product == Product.EXTENDED_ECM_WEB_SERVICES) {
            d.settings.putAll(contextParams(scan.webXml));
        }
        return d;
    }

    /** Recognizes an OpenText jar in Tomcat's lib directories; null if it is not OpenText's. */
    public static Detection detectLib(String fileName, ArchiveScanner.Result scan) {
        Product product;
        if (hasPackage(scan, "com/opentext/otag/")) {
            product = Product.APPWORKS_GATEWAY;
        } else if (hasPackage(scan, "com/opentext/ecm/asm/")) {
            product = Product.ARCHIVE_CENTER;
        } else if (hasPackage(scan, "com/documentum/") || hasPackage(scan, "com/emc/documentum/")) {
            product = Product.DOCUMENTUM;
        } else if (hasPackage(scan, "com/opentext/") || hasPackage(scan, "com/ixos/") || openTextManifest(scan)) {
            product = Product.OTHER;
        } else {
            return null;
        }
        return new Detection(product, fileName, fileName, version(scan, product), "OpenText classes");
    }

    static boolean hasPackage(ArchiveScanner.Result scan, String prefix) {
        for (String c : scan.definedClasses) {
            if (c.startsWith(prefix)) {
                return true;
            }
        }
        return false;
    }

    private static boolean openTextManifest(ArchiveScanner.Result scan) {
        if (scan.manifest == null) {
            return false;
        }
        Attributes a = scan.manifest.getMainAttributes();
        return isOpenText(a.getValue("Implementation-Vendor")) || isOpenText(a.getValue("Bundle-Vendor"));
    }

    private static boolean isOpenText(String vendor) {
        return vendor != null && vendor.toLowerCase(Locale.ROOT).replace(" ", "").contains("opentext");
    }

    /** The product version: the application's manifest, then OpenText Maven coordinates, then jar file names. */
    static String version(ArchiveScanner.Result scan, Product product) {
        if (scan.manifest != null) {
            Attributes a = scan.manifest.getMainAttributes();
            String v = a.getValue("Implementation-Version");
            if (v != null && v.matches("\\d+(\\.\\d+)+.*") && (isOpenText(a.getValue("Implementation-Vendor"))
                    || a.getValue("Implementation-Vendor") == null)) {
                return v.trim();
            }
        }
        for (ArchiveScanner.JarInfo j : scan.jars) {
            if (j.groupId != null && j.version != null && (j.groupId.startsWith("com.opentext")
                    || j.groupId.startsWith("com.documentum") || j.groupId.startsWith("com.emc.documentum"))) {
                return j.version;
            }
        }
        for (ArchiveScanner.JarInfo j : scan.jars) {
            Matcher m = VERSIONED_JAR.matcher(j.fileName());
            if (m.matches() && keywordFor(product, m.group(1).toLowerCase(Locale.ROOT))) {
                return m.group(2);
            }
        }
        return null;
    }

    private static boolean keywordFor(Product p, String jarName) {
        switch (p) {
            case OTDS:
                return jarName.startsWith("otds");
            case BRAVA:
                return jarName.contains("brava");
            case APPWORKS_GATEWAY:
                return jarName.startsWith("otag");
            default:
                return jarName.startsWith("opentext") || jarName.startsWith("ot-");
        }
    }

    /** The context-param name/value pairs of a web.xml (CWS keeps its Content Server address there). */
    static Map<String, String> contextParams(String webXml) {
        Map<String, String> out = new LinkedHashMap<>();
        if (webXml == null) {
            return out;
        }
        Matcher m = Pattern.compile("<context-param>\\s*(?:<description>.*?</description>\\s*)?<param-name>\\s*([^<]+?)"
                + "\\s*</param-name>\\s*<param-value>\\s*([^<]*?)\\s*</param-value>", Pattern.DOTALL).matcher(webXml);
        while (m.find()) {
            out.put(m.group(1), m.group(2));
        }
        return out;
    }

    // ------------------------------------------------------------------ what OpenText published

    /**
     * The first release of a product that runs on the given Tomcat line, when OpenText's published notes say so;
     * null when they do not (which does not mean the combination is unsupported).
     */
    static String firstReleaseFor(Product p, String line) {
        switch (p) {
            case OTDS:
                return line.equals("10.1") ? "23.1" : line.equals("10.0") ? "22.1" : null;
            case CONTENT_WEB_SERVICES:
            case EXTENDED_ECM_WEB_SERVICES:
                return line.equals("10.1") ? "23.3" : null;
            case IMAGING_WEB_VIEWER:
                return line.equals("10.1") ? "23.4" : null;
            case DOCUMENTUM:
                return line.equals("10.1") ? "23.4" : line.equals("11.0") ? "25.4" : null;
            default:
                return null;
        }
    }

    /** What OpenText published about a product and a Tomcat line, with the source. */
    public static String publishedFor(Product p, String line) {
        return published(p, line);
    }

    static String published(Product p, String line) {
        boolean jakarta = !line.equals("9.0");
        switch (p) {
            case OTDS:
                return jakarta ? "OTDS 22.1 moved to Tomcat 10 (jakarta) and Tomcat 10.1 needs OTDS 23.1 or later "
                        + "(OTDS 22.4 release notes); the notes we could check do not list Tomcat 11"
                        : "OTDS 21.x and earlier run on Tomcat 9 or older (javax)";
            case CONTENT_WEB_SERVICES:
                return jakarta ? "Extended ECM CE 23.3 discontinued Tomcat 9 for all components except Archive Center; "
                        + "Content Web Services is deprecated since CE 22.4 in favour of the REST API"
                        : "Content Server releases before CE 23.3 deploy Content Web Services on Tomcat 9";
            case EXTENDED_ECM_WEB_SERVICES:
                return jakarta ? "Extended ECM CE 23.3 discontinued Tomcat 9 for all components except Archive Center"
                        : "Extended ECM releases before CE 23.3 run their web services on Tomcat 9";
            case ARCHIVE_CENTER:
                return "Archive Center 20.2 and later run on Tomcat 9.0 (SAP KBA 3324222); the Extended ECM CE 23.3 "
                        + "and 24.1 release notes keep Archive Center on Tomcat 9 ('will move to Tomcat 10 in the "
                        + "future')";
            case IMAGING_WEB_VIEWER:
                return "Imaging Web Viewer 23.4 runs on Tomcat 10 and 24.4 supports only Tomcat 10.1.x (Imaging Web "
                        + "Viewer 24.4 release notes)";
            case BRAVA:
                return "Brava! 16.6 needs Servlet 3.1/4.0, i.e. Tomcat 8.5 or 9 (Brava! release notes); Extended ECM "
                        + "24.x viewing uses OpenText Intelligent Viewing";
            case APPWORKS_GATEWAY:
                return "AppWorks Gateway 16 was built for Tomcat 8 (otag-tomcat-listener README)";
            case DOCUMENTUM:
                return "Documentum 23.4 supports Tomcat 10.x (Documentum Foundation Services 23.4 release notes, "
                        + "OpenText KB0816041) and Documentum 25.4 Tomcat 11";
            case APPLICATION_SECURITY:
                return "Application Security (Fortify Software Security Center) requires Tomcat 10.1 (release notes "
                        + "26.2)";
            default:
                return "check the release notes of the product and OpenText's compatibility information ("
                        + COMPATIBILITY_KB + ")";
        }
    }

    /**
     * Advice for a recognized application.
     *
     * @param needsConversion the application uses javax and the target is a jakarta line
     * @param minor whether source and target are in the same line
     */
    public static Advice advise(Detection d, boolean needsConversion, TomcatVersion source, TomcatVersion target,
            boolean minor) {
        String line = target.line();
        if (minor) {
            return new Advice(Severity.INFO, d.label() + " (" + d.evidence + ") stays on Tomcat " + line + ": OpenText "
                    + "certifies Tomcat release lines, check that " + target + " is not excluded in the release notes "
                    + "of your release.", true);
        }
        if (needsConversion && d.product == Product.OTHER) {
            // an application of your own that bundles OpenText classes (client libraries): converted like any other
            return new Advice(Severity.WARNING, d.name + " contains OpenText classes (" + d.evidence + "); it is "
                    + "converted like your other applications. OpenText libraries bundled in it are javax builds: "
                    + "prefer the jakarta releases of those libraries if OpenText offers them.", true);
        }
        if (needsConversion) {
            String alternative = d.product == Product.ARCHIVE_CENTER ? " Keep the Tomcat that hosts Archive Center on "
                    + "9.0 (--target patch) until your Archive Center release supports Tomcat " + line + "." : "";
            String first = firstReleaseFor(d.product, line);
            return new Advice(Severity.WARNING, d.label() + " (" + d.evidence + ") is built for javax (Tomcat "
                    + source.line() + "). OpenText does not support converted copies of its applications: use the "
                    + "result for tests only, and for production install the " + d.product.label.replace("OpenText ", "")
                    + " release for Tomcat " + line + (first != null ? " (" + first + " or later)" : "")
                    + " and re-apply its configuration. " + published(d.product, line) + "." + alternative
                    + " --vendor-apps skip leaves it out.", false);
        }
        String first = firstReleaseFor(d.product, line);
        if (first != null && d.version != null && compare(d.version, first) < 0) {
            return new Advice(Severity.WARNING, d.label() + " runs on jakarta, but OpenText supports Tomcat " + line
                    + " from release " + first + ": " + published(d.product, line) + ".", true);
        }
        if (first == null) {
            return new Advice(Severity.WARNING, d.label() + " (" + d.evidence + "): " + published(d.product, line)
                    + ". Confirm that your release supports Tomcat " + line + " before going live.", true);
        }
        return new Advice(Severity.INFO, d.label() + " (" + d.evidence + "): supported on Tomcat " + line
                + " from release " + first + " (" + published(d.product, line) + ").", true);
    }

    /** What to do about an OpenText application that --vendor-apps skip leaves out of the new instance. */
    public static String leftOut(Detection d, TomcatVersion target) {
        String line = target.line();
        String first = firstReleaseFor(d.product, line);
        return d.label() + " (" + d.evidence + ") is left out (--vendor-apps skip): install the "
                + d.product.label.replace("OpenText ", "") + " release for Tomcat " + line
                + (first != null ? " (" + first + " or later)" : "") + " and re-apply its configuration. "
                + published(d.product, line) + ".";
    }

    /** Compares dotted numeric versions ("16.6.3" &lt; "23.1"); non-numeric parts compare as 0. */
    static int compare(String a, String b) {
        String[] x = a.split("[.\\-_]");
        String[] y = b.split("[.\\-_]");
        for (int i = 0; i < Math.max(x.length, y.length); i++) {
            long p = i < x.length ? num(x[i]) : 0;
            long q = i < y.length ? num(y[i]) : 0;
            if (p != q) {
                return Long.compare(p, q);
            }
        }
        return 0;
    }

    private static long num(String s) {
        Matcher m = Pattern.compile("^\\d+").matcher(s);
        return m.find() ? Long.parseLong(m.group()) : 0;
    }
}
