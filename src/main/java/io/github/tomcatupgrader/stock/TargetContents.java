package io.github.tomcatupgrader.stock;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HashSet;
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
    private final Set<String> files;
    private final Set<String> directories;
    private final TomcatVersion release;

    private TargetContents(Path home, Set<String> files, Set<String> directories, TomcatVersion release) {
        this.home = home;
        this.files = files;
        this.directories = directories;
        this.release = release;
    }

    /** {@code targetHome} or {@code targetDist} when given, else the release {@code version} to be downloaded. */
    public static TargetContents of(Path targetHome, Path targetDist, TomcatVersion version) throws IOException {
        if (targetHome != null) {
            return new TargetContents(targetHome, null, null, null);
        }
        if (targetDist != null) {
            Set<String> files = new HashSet<>();
            Set<String> directories = new HashSet<>();
            for (String n : Archives.entries(targetDist)) {
                // a directory is listed by its own entry, empty or not, and by the entries inside it
                String p = n.endsWith("/") ? n.substring(0, n.length() - 1) : n;
                (n.endsWith("/") ? directories : files).add(p);
                for (int i = p.lastIndexOf('/'); i > 0; i = p.lastIndexOf('/', i - 1)) {
                    directories.add(p.substring(0, i));
                }
            }
            return new TargetContents(null, files, directories, null);
        }
        return new TargetContents(null, null, null, version);
    }

    /** Whether the distribution has the directory {@code dir} ('/'-separated, relative to CATALINA_HOME). */
    public boolean hasDirectory(String dir) {
        if (home != null) {
            return Files.isDirectory(home.resolve(dir));
        }
        if (directories != null) {
            return directories.contains(dir);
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
        if (files != null) {
            for (String f : files) {
                if (f.startsWith("lib/") && isMigrationTool(f.substring(4))) {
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
