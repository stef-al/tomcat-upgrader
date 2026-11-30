package io.github.tomcatupgrader.stock;

import java.io.IOException;
import java.io.InputStream;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.nio.file.StandardCopyOption;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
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
    private HttpClient http;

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
        String r = request.trim().toLowerCase(Locale.ROOT);
        if (r.equals("latest")) {
            r = "11.0";
        }
        if (r.matches("\\d+\\.\\d+\\.\\d+(-m\\d+)?")) {
            return TomcatVersion.parse(request);
        }
        String line = r.matches("\\d+") ? (r.equals("10") ? "10.1" : r + ".0") : r;
        String major = line.substring(0, line.indexOf('.'));
        if (!offline) {
            try {
                String listing = fetchString(DLCDN + "/tomcat-" + major + "/");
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
                Log.debug("Cannot list releases on dlcdn.apache.org: %s", e.getMessage());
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
            FileUtil.copyTree(root, dest);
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
        if (Files.isRegularFile(cached) && Files.isRegularFile(cacheDir.resolve(name + ".sha512"))) {
            Log.info("Using cached %s", cached);
            return cached;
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
        for (String b : bases) {
            try {
                expected = parseChecksum(fetchString(b + name + ".sha512"));
                break;
            } catch (IOException e) {
                Log.debug("No checksum at %s: %s", b, e.getMessage());
            }
        }
        if (expected == null && !allowUnverified) {
            throw new IOException("Could not fetch the SHA-512 checksum for " + name
                    + " from Apache; use --allow-unverified to skip verification");
        }
        List<String> urls = new ArrayList<>();
        for (String b : bases) {
            urls.add(b + name);
        }
        if (!windows) {
            urls.add(CENTRAL + "/" + v + "/tomcat-" + v + ".tar.gz");
        }
        Path part = cacheDir.resolve(name + ".part");
        IOException last = null;
        for (String u : urls) {
            try {
                Log.info("Downloading %s", u);
                fetchToFile(u, part);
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
        throw new IOException("Could not download " + name + (last != null ? ": " + last.getMessage() : ""));
    }

    static String parseChecksum(String text) throws IOException {
        Matcher m = Pattern.compile("([0-9a-fA-F]{128})").matcher(text);
        if (!m.find()) {
            throw new IOException("No SHA-512 value found");
        }
        return m.group(1);
    }

    public static String sha512(Path p) throws IOException {
        try {
            MessageDigest md = MessageDigest.getInstance("SHA-512");
            try (InputStream in = Files.newInputStream(p)) {
                byte[] b = new byte[65536];
                int n;
                while ((n = in.read(b)) > 0) {
                    md.update(b, 0, n);
                }
            }
            StringBuilder sb = new StringBuilder();
            for (byte x : md.digest()) {
                sb.append(String.format("%02x", x));
            }
            return sb.toString();
        } catch (NoSuchAlgorithmException e) {
            throw new IOException(e);
        }
    }

    private HttpClient http() {
        if (http == null) {
            http = HttpClient.newBuilder().followRedirects(HttpClient.Redirect.NORMAL)
                    .connectTimeout(Duration.ofSeconds(20)).build();
        }
        return http;
    }

    private String fetchString(String url) throws IOException {
        try {
            HttpResponse<String> r = http().send(HttpRequest.newBuilder(URI.create(url))
                    .timeout(Duration.ofSeconds(60)).GET().build(), HttpResponse.BodyHandlers.ofString());
            if (r.statusCode() != 200) {
                throw new IOException("HTTP " + r.statusCode() + " for " + url);
            }
            return r.body();
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IOException(e);
        }
    }

    private void fetchToFile(String url, Path out) throws IOException {
        try {
            HttpResponse<Path> r = http().send(HttpRequest.newBuilder(URI.create(url))
                    .timeout(Duration.ofMinutes(10)).GET().build(), HttpResponse.BodyHandlers.ofFile(out));
            if (r.statusCode() != 200) {
                Files.deleteIfExists(out);
                throw new IOException("HTTP " + r.statusCode() + " for " + url);
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IOException(e);
        }
    }
}
