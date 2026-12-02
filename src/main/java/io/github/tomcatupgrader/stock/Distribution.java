package io.github.tomcatupgrader.stock;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.nio.file.StandardCopyOption;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import io.github.tomcatupgrader.core.TomcatVersion;
import io.github.tomcatupgrader.discovery.InstallationDetector;
import io.github.tomcatupgrader.util.Archives;
import io.github.tomcatupgrader.util.FileUtil;
import io.github.tomcatupgrader.util.Http;
import io.github.tomcatupgrader.util.Log;

/** Obtains an official Apache Tomcat distribution: from a directory, a local archive or a verified download. */
public final class Distribution {

    private static final String DLCDN = "https://dlcdn.apache.org/tomcat";
    private static final String ARCHIVE = "https://archive.apache.org/dist/tomcat";
    private static final String CENTRAL = "https://repo.maven.apache.org/maven2/org/apache/tomcat/tomcat";

    private final Path cacheDir;
    private final String mirror;
    private final boolean offline;
    private final boolean allowUnverified;

    public Distribution(Path cacheDir, String mirror, boolean offline, boolean allowUnverified) {
        this.cacheDir = cacheDir != null ? cacheDir
                : Paths.get(System.getProperty("user.home"), ".cache", "tomcat-upgrader");
        this.mirror = mirror;
        this.offline = offline;
        this.allowUnverified = allowUnverified;
    }

    /** Version of an extracted Tomcat directory, read from lib/catalina.jar. */
    public static TomcatVersion versionOf(Path home) {
        String v = InstallationDetector.serverNumber(home.resolve("lib/catalina.jar"));
        return v == null ? null : TomcatVersion.parse(v);
    }

    /**
     * Resolves a version request such as {@code 11}, {@code 11.0}, {@code latest} or {@code 11.0.29} into an exact
     * version. Falls back to the newest version bundled with this tool when offline.
     */
    public TomcatVersion resolveVersion(String request) {
        String line = lineOf(request);
        if (line == null) {
            return TomcatVersion.parse(request.trim());
        }
        String major = line.substring(0, line.indexOf('.'));
        if (!offline) {
            try {
                String listing = Http.getString(DLCDN + "/tomcat-" + major + "/", Duration.ofSeconds(30));
                Matcher m = Pattern.compile("v(" + Pattern.quote(line) + "\\.\\d+)/").matcher(listing);
                TomcatVersion best = null;
                while (m.find()) {
                    TomcatVersion v = TomcatVersion.parse(m.group(1));
                    if (best == null || v.compareTo(best) > 0) {
                        best = v;
                    }
                }
                if (best != null) {
                    return best;
                }
            } catch (IOException e) {
                Log.warn("Cannot list the %s releases on dlcdn.apache.org (%s); if you are %s.", line,
                        e.getMessage() != null ? e.getMessage() : e.getClass().getSimpleName(), Http.PROXY_HINT);
            }
        }
        TomcatVersion known = StockConfig.bundled().latest(line);
        if (known == null) {
            throw new IllegalArgumentException("Unknown Tomcat line " + line);
        }
        Log.warn("Using %s, the newest %s release known to this build of the tool; pass an exact version (--target X.Y.Z) "
                + "to use a newer one.", known, line);
        return known;
    }

    /**
     * The release line a version request names ({@code 11}, {@code 11.0}, {@code latest} give 11.0, {@code 10} gives
     * 10.1), or null for an exact version such as {@code 11.0.29}.
     */
    public static String lineOf(String request) {
        String r = request.trim().toLowerCase(Locale.ROOT);
        if (r.equals("latest")) {
            return "11.0";
        }
        if (r.matches("\\d+\\.\\d+\\.\\d+(-m\\d+)?")) {
            return null;
        }
        if (r.matches("\\d+")) {
            return r.equals("10") ? "10.1" : r + ".0";
        }
        if (!r.matches("\\d+\\.\\d+")) {
            throw new IllegalArgumentException("Unknown target " + request + " (expected a release line such as 11.0, "
                    + "an exact version such as 11.0.29, or patch)");
        }
        return r;
    }

    /** Extracts (or downloads and extracts) the distribution for {@code v} into {@code dest}. Returns CATALINA_HOME. */
    public Path install(TomcatVersion v, Path localArchive, Path dest, boolean windows) throws IOException {
        Path archive = localArchive != null ? localArchive : download(v, windows);
        Path tmp = Files.createTempDirectory("tomcat-dist-");
        try {
            Archives.extract(archive, tmp);
            Path root = tmp;
            List<Path> top = FileUtil.list(tmp);
            if (top.size() == 1 && Files.isDirectory(top.get(0))) {
                root = top.get(0);
            }
            if (!Files.isRegularFile(root.resolve("lib/catalina.jar"))) {
                throw new IOException(archive + " does not look like a Tomcat distribution");
            }
            Files.createDirectories(dest);
            FileUtil.copyIntoOutput(root, dest);
            for (Path sh : FileUtil.list(dest.resolve("bin"))) {
                if (sh.toString().endsWith(".sh")) {
                    FileUtil.makeExecutable(sh);
                }
            }
            return dest;
        } finally {
            FileUtil.deleteTree(tmp);
        }
    }

    private Path download(TomcatVersion v, boolean windows) throws IOException {
        String name = "apache-tomcat-" + v + (windows ? "-windows-x64.zip" : ".tar.gz");
        Path cached = cacheDir.resolve(name);
        Path cachedSum = cacheDir.resolve(name + ".sha512");
        if (Files.isRegularFile(cached) && Files.isRegularFile(cachedSum)) {
            if (parseChecksum(Files.readString(cachedSum)).equalsIgnoreCase(sha512(cached))) {
                Log.info("Using cached %s", cached);
                return cached;
            }
            Log.warn("Cached %s does not match its checksum; downloading it again", cached);
            Files.delete(cached);
        }
        if (offline) {
            throw new IOException("Offline mode and " + name + " is not in " + cacheDir
                    + "; pass --target-dist or --target-home");
        }
        Files.createDirectories(cacheDir);
        String major = String.valueOf(v.major());
        List<String> bases = new ArrayList<>();
        if (mirror != null) {
            bases.add(mirror.replaceAll("/$", "") + "/tomcat-" + major + "/v" + v + "/bin/");
        }
        bases.add(DLCDN + "/tomcat-" + major + "/v" + v + "/bin/");
        bases.add(ARCHIVE + "/tomcat-" + major + "/v" + v + "/bin/");
        String expected = null;
        List<String> sums = new ArrayList<>();
        for (String b : bases) {
            sums.add(b + name + ".sha512");
        }
        if (!windows) {
            // the same archive is published to Maven Central
            sums.add(CENTRAL + "/" + v + "/tomcat-" + v + ".tar.gz.sha512");
        }
        IOException why = null;
        String checksumFrom = null;
        for (String u : sums) {
            try {
                Http.Text t = Http.getText(u, Duration.ofSeconds(60));
                expected = parseChecksum(t.body);
                // dlcdn redirects checksum requests of older releases to archive.apache.org: take the archive there
                String from = t.uri.toString();
                Log.debug("SHA-512 of %s from %s", name, from);
                if (from.endsWith(".sha512") && (t.uri.getHost() != null && t.uri.getHost().endsWith(".apache.org")
                        || from.startsWith(CENTRAL))) {
                    checksumFrom = from.substring(0, from.length() - ".sha512".length());
                }
                break;
            } catch (IOException e) {
                why = e;
                Log.debug("No checksum at %s: %s", u, e.getMessage());
            }
        }
        if (expected == null && !allowUnverified) {
            throw new IOException("Could not fetch the SHA-512 checksum for " + name + " from Apache or Maven Central ("
                    + (why != null ? why.getMessage() : "") + "); if you are " + Http.PROXY_HINT
                    + " (--target-dist, --target-home). --allow-unverified skips the verification.");
        }
        List<String> urls = new ArrayList<>();
        for (String b : bases) {
            urls.add(b + name);
        }
        if (!windows) {
            urls.add(CENTRAL + "/" + v + "/tomcat-" + v + ".tar.gz");
        }
        if (checksumFrom != null) {
            // the server that has the checksum has the archive: older releases are only on archive.apache.org
            urls.remove(checksumFrom);
            urls.add(0, checksumFrom);
        }
        Path part = cacheDir.resolve(name + ".part");
        IOException last = null;
        for (String u : urls) {
            try {
                Log.info("Downloading %s", u);
                Http.getFile(u, part, Duration.ofMinutes(10));
                String actual = sha512(part);
                if (expected != null && !expected.equalsIgnoreCase(actual)) {
                    throw new IOException("SHA-512 mismatch for " + u);
                }
                Files.move(part, cached, StandardCopyOption.REPLACE_EXISTING);
                Files.writeString(cacheDir.resolve(name + ".sha512"), actual + "  " + name + "\n");
                return cached;
            } catch (IOException e) {
                last = e;
                Log.debug("Download failed from %s: %s", u, e.getMessage());
            }
        }
        throw new IOException("Could not download " + name + (last != null ? " (" + last.getMessage() + ")" : "")
                + "; if you are " + Http.PROXY_HINT + " (--target-dist, --target-home)");
    }

    static String parseChecksum(String text) throws IOException {
        return Http.checksumIn(text, 128);
    }

    public static String sha512(Path p) throws IOException {
        return Http.digest("SHA-512", p);
    }
}
