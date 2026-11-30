package io.github.tomcatupgrader.discovery;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;

import io.github.tomcatupgrader.core.TomcatVersion;

/** A Tomcat installation: binaries (CATALINA_HOME), instance (CATALINA_BASE) and where its settings live. */
public final class TomcatInstallation {

    public enum Layout {
        /** Apache tar.gz/zip, possibly with a separate CATALINA_BASE. */
        TARBALL,
        /** Debian/Ubuntu tomcatN package: /usr/share/tomcatN, /var/lib/tomcatN, /etc/tomcatN, /etc/default/tomcatN. */
        DEBIAN,
        /** RHEL/Fedora/SUSE tomcat package: /usr/share/tomcat, /etc/tomcat, /var/lib/tomcat/webapps. */
        RPM,
        /** Windows zip or installer, usually running as a procrun service. */
        WINDOWS,
        /** Official Docker image layout (/usr/local/tomcat with webapps.dist). */
        DOCKER
    }

    public Path home;
    public Path base;
    public Path conf;
    public TomcatVersion version;
    public String versionSource;
    public Layout layout = Layout.TARBALL;
    /** Package name for distro layouts, e.g. {@code tomcat9}. */
    public String packageName;
    /**
     * Filesystem root of a Debian/RPM layout: "/" on a live system, or the directory holding an extracted image,
     * snapshot or chroot (its usr/, etc/ and var/ are used instead of the host's).
     */
    public Path root = java.nio.file.Paths.get("/");
    /** Files that set JVM options or environment for this instance. */
    public final List<Path> envFiles = new ArrayList<>();
    public final List<Path> systemdUnits = new ArrayList<>();
    public Path windowsServiceExe;
    public Path javaHome;

    public Path bin() {
        return base.resolve("bin");
    }

    public Path lib() {
        return base.resolve("lib");
    }

    public Path homeLib() {
        return home.resolve("lib");
    }

    public boolean separateBase() {
        return !home.toAbsolutePath().normalize().equals(base.toAbsolutePath().normalize());
    }

    @Override
    public String toString() {
        return "Tomcat " + version + " [" + layout + "] home=" + home + (separateBase() ? " base=" + base : "");
    }
}
