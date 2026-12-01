package io.github.tomcatupgrader.stock;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

import io.github.tomcatupgrader.core.TomcatVersion;
import io.github.tomcatupgrader.util.Archives;
import io.github.tomcatupgrader.util.FileUtil;

/**
 * The files of the target distribution, read without installing it, for a dry run: from {@code --target-home}, from
 * the entries of the {@code --target-dist} archive, or, for a release that the migration downloads, from what every
 * Apache Tomcat binary distribution contains.
 */
public final class TargetContents {

    /** Web applications bundled with every Apache Tomcat binary distribution. */
    static final Set<String> RELEASE_WEBAPPS = Set.of("ROOT", "docs", "examples", "host-manager", "manager");

    private final Path home;
    private final Set<String> entries;
    private final TomcatVersion release;

    private TargetContents(Path home, Set<String> entries, TomcatVersion release) {
        this.home = home;
        this.entries = entries;
        this.release = release;
    }

    /** {@code targetHome} or {@code targetDist} when given, else the release {@code version} to be downloaded. */
    public static TargetContents of(Path targetHome, Path targetDist, TomcatVersion version) throws IOException {
        if (targetHome != null) {
            return new TargetContents(targetHome, null, null);
        }
        if (targetDist != null) {
            List<String> names = Archives.entries(targetDist);
            Set<String> all = new HashSet<>();
            for (String n : names) {
                // directories are implied by the files inside them
                for (String p = n; !p.isEmpty(); p = p.contains("/") ? p.substring(0, p.lastIndexOf('/')) : "") {
                    all.add(p);
                }
            }
            return new TargetContents(null, all, null);
        }
        return new TargetContents(null, null, version);
    }

    /** Whether the distribution has the directory {@code dir} ('/'-separated, relative to CATALINA_HOME). */
    public boolean hasDirectory(String dir) {
        if (home != null) {
            return Files.isDirectory(home.resolve(dir));
        }
        if (entries != null) {
            for (String e : entries) {
                if (e.startsWith(dir + "/")) {
                    return true;
                }
            }
            return false;
        }
        return dir.startsWith("webapps/") && RELEASE_WEBAPPS.contains(dir.substring("webapps/".length()));
    }

    /**
     * Whether lib/ has the Apache migration tool for Jakarta EE, which Tomcat needs to convert applications in a
     * legacy app base. Tomcat 10.1 and later releases include it.
     */
    public boolean hasMigrationTool() throws IOException {
        if (home != null) {
            return hasMigrationTool(home.resolve("lib"));
        }
        if (entries != null) {
            for (String e : entries) {
                if (e.startsWith("lib/") && isMigrationTool(e.substring(4))) {
                    return true;
                }
            }
            return false;
        }
        return release != null && release.isJakarta();
    }

    /** Whether the directory {@code lib} has the Apache migration tool for Jakarta EE. */
    public static boolean hasMigrationTool(Path lib) throws IOException {
        if (!Files.isDirectory(lib)) {
            return false;
        }
        for (Path p : FileUtil.list(lib)) {
            if (isMigrationTool(FileUtil.fileName(p))) {
                return true;
            }
        }
        return false;
    }

    private static boolean isMigrationTool(String name) {
        return name.startsWith("jakartaee-migration") && name.endsWith(".jar") && !name.contains("/");
    }
}
