package io.github.tomcatupgrader.discovery;

import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.List;
import java.util.Locale;
import java.util.Properties;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;

import io.github.tomcatupgrader.core.TomcatVersion;
import io.github.tomcatupgrader.stock.StockConfig;
import io.github.tomcatupgrader.util.FileUtil;
import io.github.tomcatupgrader.util.Log;

/** Works out CATALINA_HOME, CATALINA_BASE, version and layout of an existing installation. */
public final class InstallationDetector {

    private static final Pattern DEBIAN_HOME = Pattern.compile("(.*)/usr/share/(tomcat\\d+)$");
    private static final Pattern DEBIAN_ETC = Pattern.compile("(.*)/etc/(tomcat\\d+)$");
    private static final Pattern DEBIAN_VARLIB = Pattern.compile("(.*)/var/lib/(tomcat\\d+)$");
    private static final Pattern RPM_ANY = Pattern.compile("(.*)/(?:usr/share|etc|var/lib)/tomcat$");

    /** The filesystem root a matched distro path lives under ("/" unless it is inside an image or chroot). */
    private static Path root(String prefix) {
        return prefix == null || prefix.isEmpty() ? Paths.get("/") : Paths.get(prefix);
    }
    private static final Pattern RELEASE_NOTES = Pattern.compile("Apache Tomcat Version (\\d+\\.\\d+\\.\\d+(?:-M\\d+)?)");
    private static final Pattern JAVA_HOME_LINE = Pattern.compile(
            "^\\s*(?:export\\s+|set\\s+\"?)?(?:JAVA_HOME|JRE_HOME)=\"?([^\"\\s]+)\"?", Pattern.MULTILINE);

    private InstallationDetector() {
    }

    public static TomcatInstallation detect(Path home, Path base, String versionOverride, String layoutHint)
            throws IOException {
        if (home == null && base == null) {
            throw new IllegalArgumentException("--source is required");
        }
        Path start = (base != null ? base : home).toAbsolutePath().normalize();
        TomcatInstallation t = new TomcatInstallation();

        // A conf directory was given (e.g. /etc/tomcat9): derive the base from it.
        String startPath = start.toString().replace('\\', '/');
        if (Files.isRegularFile(start.resolve("server.xml")) && !Files.isDirectory(start.resolve("conf"))) {
            Matcher m = DEBIAN_ETC.matcher(startPath);
            if (m.matches()) {
                t.root = root(m.group(1));
            }
            Path guessBase = m.matches() ? t.root.resolve("var/lib/" + m.group(2)) : start.getParent();
            t.conf = start;
            t.base = Files.isDirectory(guessBase) ? guessBase : start.getParent();
        } else {
            t.base = start;
            t.conf = start.resolve("conf");
            Matcher m = DEBIAN_VARLIB.matcher(startPath);
            Matcher r = RPM_ANY.matcher(startPath);
            if (m.matches()) {
                t.root = root(m.group(1));
                // conf is a symlink to /etc/tomcatN; inside an image it must resolve below the image's root
                Path etc = t.root.resolve("etc/" + m.group(2));
                if (!t.root.equals(Paths.get("/")) && Files.isRegularFile(etc.resolve("server.xml"))) {
                    t.conf = etc;
                }
            } else if (r.matches()) {
                t.root = root(r.group(1));
                Path etc = t.root.resolve("etc/tomcat");
                if (!t.root.equals(Paths.get("/")) && Files.isRegularFile(etc.resolve("server.xml"))) {
                    t.conf = etc;
                }
            }
        }
        if (!Files.isRegularFile(t.conf.resolve("server.xml"))) {
            throw new IOException("No conf/server.xml found under " + start);
        }
        if (t.root.equals(Paths.get("/"))) {
            t.conf = t.conf.toRealPath();
        }

        if (home != null && base != null) {
            t.home = home.toAbsolutePath().normalize();
            Matcher hm = DEBIAN_HOME.matcher(t.home.toString().replace('\\', '/'));
            if (hm.matches() && t.root.equals(Paths.get("/"))) {
                t.root = root(hm.group(1));
            }
        } else if (isHome(t.base)) {
            t.home = t.base;
        } else {
            t.home = guessHome(t);
        }
        if (t.home == null) {
            throw new IOException("Cannot find CATALINA_HOME for " + t.base + "; pass --source-home");
        }

        detectLayout(t, layoutHint);
        detectVersion(t, versionOverride);
        collectEnvFiles(t);
        detectJavaHome(t);
        Log.debug("Detected %s", t);
        return t;
    }

    public static boolean isHome(Path p) {
        return Files.isRegularFile(p.resolve("lib/catalina.jar")) || Files.exists(p.resolve("bin/catalina.sh"))
                || Files.exists(p.resolve("bin/catalina.bat"));
    }

    private static Path guessHome(TomcatInstallation t) throws IOException {
        String b = t.base.toString().replace('\\', '/');
        Matcher m = DEBIAN_VARLIB.matcher(b);
        if (m.matches()) {
            Path p = t.root.resolve("usr/share/" + m.group(2));
            if (isHome(p)) {
                return p;
            }
        }
        if (RPM_ANY.matcher(b).matches()) {
            Path p = t.root.resolve("usr/share/tomcat");
            if (isHome(p)) {
                return p;
            }
        }
        // setenv or catalina scripts sometimes record CATALINA_HOME
        for (Path s : new Path[] {t.base.resolve("bin/setenv.sh"), t.base.resolve("bin/setenv.bat")}) {
            if (Files.isRegularFile(s)) {
                Matcher h = Pattern.compile("CATALINA_HOME=\"?([^\"\\s]+)").matcher(FileUtil.read(s));
                if (h.find() && isHome(Paths.get(h.group(1)))) {
                    return Paths.get(h.group(1));
                }
            }
        }
        String env = System.getenv("CATALINA_HOME");
        if (env != null && isHome(Paths.get(env))) {
            return Paths.get(env);
        }
        return null;
    }

    private static void detectLayout(TomcatInstallation t, String hint) {
        String home = t.home.toString().replace('\\', '/');
        Matcher deb = DEBIAN_HOME.matcher(home);
        if (hint != null && !hint.equalsIgnoreCase("auto")) {
            t.layout = TomcatInstallation.Layout.valueOf(hint.toUpperCase(Locale.ROOT));
        } else if (deb.matches() && Files.isDirectory(t.root.resolve("etc/" + deb.group(2)))) {
            t.layout = TomcatInstallation.Layout.DEBIAN;
        } else if (deb.matches() || t.conf.toString().replace('\\', '/').matches(".*/etc/tomcat\\d+$")) {
            t.layout = TomcatInstallation.Layout.DEBIAN;
        } else if (home.endsWith("/usr/share/tomcat") || t.conf.toString().replace('\\', '/').endsWith("/etc/tomcat")) {
            t.layout = TomcatInstallation.Layout.RPM;
        } else if (hasWindowsService(t) || FileUtil.isWindows()) {
            t.layout = TomcatInstallation.Layout.WINDOWS;
        } else if (home.endsWith("/usr/local/tomcat") && Files.isDirectory(t.home.resolve("webapps.dist"))) {
            t.layout = TomcatInstallation.Layout.DOCKER;
        }
        if (t.layout == TomcatInstallation.Layout.DEBIAN) {
            Matcher e = DEBIAN_ETC.matcher(t.conf.toString().replace('\\', '/'));
            if (deb.matches()) {
                t.packageName = deb.group(2);
            } else if (e.matches()) {
                t.packageName = e.group(2);
            } else {
                Matcher m = Pattern.compile("(tomcat\\d+)").matcher(home + " " + t.conf);
                t.packageName = m.find() ? m.group(1) : null;
            }
        } else if (t.layout == TomcatInstallation.Layout.RPM) {
            t.packageName = "tomcat";
        }
    }

    private static boolean hasWindowsService(TomcatInstallation t) {
        try {
            for (Path p : FileUtil.list(t.home.resolve("bin"))) {
                String n = FileUtil.fileName(p).toLowerCase(Locale.ROOT);
                if (n.matches("tomcat\\d+\\.exe")) {
                    t.windowsServiceExe = p;
                    return true;
                }
            }
        } catch (IOException e) {
            return false;
        }
        return false;
    }

    private static void detectVersion(TomcatInstallation t, String override) throws IOException {
        if (override != null) {
            t.version = TomcatVersion.parse(override);
            t.versionSource = "--source-version";
            return;
        }
        Path jar = t.home.resolve("lib/catalina.jar");
        if (Files.exists(jar)) {
            String v = serverNumber(jar);
            if (v != null) {
                t.version = TomcatVersion.parse(v);
                t.versionSource = "lib/catalina.jar";
                return;
            }
        }
        for (Path rn : new Path[] {t.home.resolve("RELEASE-NOTES"), t.home.resolve("RELEASE-NOTES.txt")}) {
            if (Files.isRegularFile(rn)) {
                Matcher m = RELEASE_NOTES.matcher(FileUtil.read(rn));
                if (m.find()) {
                    t.version = TomcatVersion.parse(m.group(1));
                    t.versionSource = FileUtil.fileName(rn);
                    return;
                }
            }
        }
        // Fingerprint unmodified stock files.
        for (String f : new String[] {"web.xml", "catalina.properties", "logging.properties", "context.xml"}) {
            Path p = t.conf.resolve(f);
            if (Files.isRegularFile(p)) {
                List<TomcatVersion> vs = StockConfig.bundled().versionsMatching(f, FileUtil.read(p));
                if (!vs.isEmpty()) {
                    t.version = vs.get(vs.size() - 1);
                    t.versionSource = "fingerprint of conf/" + f + " (matches " + vs.get(0) + " .. "
                            + vs.get(vs.size() - 1) + ")";
                    return;
                }
            }
        }
        throw new IOException("Cannot determine the Tomcat version of " + t.home + "; pass --source-version");
    }

    /** Reads {@code server.number} from catalina.jar's ServerInfo.properties. */
    public static String serverNumber(Path catalinaJar) {
        try (ZipFile z = new ZipFile(catalinaJar.toRealPath().toFile())) {
            ZipEntry e = z.getEntry("org/apache/catalina/util/ServerInfo.properties");
            if (e == null) {
                return null;
            }
            Properties p = new Properties();
            try (InputStream in = z.getInputStream(e)) {
                p.load(in);
            }
            String num = p.getProperty("server.number");
            if (num != null && TomcatVersion.isValid(num)) {
                return num.replaceAll("^(\\d+\\.\\d+\\.\\d+).*$", "$1");
            }
            String info = p.getProperty("server.info", "");
            Matcher m = Pattern.compile("(\\d+\\.\\d+\\.\\d+(?:-M\\d+)?)").matcher(info);
            return m.find() ? m.group(1) : null;
        } catch (IOException e) {
            return null;
        }
    }

    private static void collectEnvFiles(TomcatInstallation t) {
        for (Path p : new Path[] {t.base.resolve("bin/setenv.sh"), t.base.resolve("bin/setenv.bat"),
                t.home.resolve("bin/setenv.sh"), t.home.resolve("bin/setenv.bat")}) {
            if (Files.isRegularFile(p) && !t.envFiles.contains(p)) {
                t.envFiles.add(p);
            }
        }
        if (t.layout == TomcatInstallation.Layout.DEBIAN && t.packageName != null) {
            add(t, t.root.resolve("etc/default/" + t.packageName));
            addUnit(t, t.root.resolve("lib/systemd/system/" + t.packageName + ".service"));
            addUnit(t, t.root.resolve("usr/lib/systemd/system/" + t.packageName + ".service"));
            addUnit(t, t.root.resolve("etc/systemd/system/" + t.packageName + ".service"));
            addDropIns(t, t.root.resolve("etc/systemd/system/" + t.packageName + ".service.d"));
        } else if (t.layout == TomcatInstallation.Layout.RPM) {
            add(t, t.root.resolve("etc/tomcat/tomcat.conf"));
            add(t, t.root.resolve("etc/sysconfig/tomcat"));
            addUnit(t, t.root.resolve("usr/lib/systemd/system/tomcat.service"));
            addUnit(t, t.root.resolve("etc/systemd/system/tomcat.service"));
            addDropIns(t, t.root.resolve("etc/systemd/system/tomcat.service.d"));
        }
    }

    private static void add(TomcatInstallation t, Path p) {
        if (Files.isRegularFile(p)) {
            t.envFiles.add(p);
        }
    }

    private static void addUnit(TomcatInstallation t, Path p) {
        if (Files.isRegularFile(p)) {
            t.systemdUnits.add(p);
        }
    }

    /** Drop-in files (*.conf) of a unit, e.g. override.conf written by "systemctl edit". */
    private static void addDropIns(TomcatInstallation t, Path dir) {
        if (!Files.isDirectory(dir)) {
            return;
        }
        try {
            for (Path p : FileUtil.list(dir)) {
                if (FileUtil.fileName(p).endsWith(".conf")) {
                    addUnit(t, p);
                }
            }
        } catch (IOException e) {
            Log.debug("Cannot list %s: %s", dir, e.getMessage());
        }
    }

    private static void detectJavaHome(TomcatInstallation t) {
        for (Path f : t.envFiles) {
            try {
                Matcher m = JAVA_HOME_LINE.matcher(FileUtil.read(f));
                if (m.find() && !m.group(1).contains("$") && !m.group(1).contains("%")) {
                    t.javaHome = Paths.get(m.group(1));
                    return;
                }
            } catch (IOException e) {
                // ignore
            }
        }
    }
}
