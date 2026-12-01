package io.github.tomcatupgrader.util;

import java.io.IOException;
import java.io.InputStream;
import java.math.BigInteger;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.Proxy;
import java.net.ProxySelector;
import java.net.SocketAddress;
import java.net.URI;
import java.net.UnknownHostException;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * Downloads over HTTPS. Uses the JVM's proxy settings when there are any ({@code -Dhttps.proxyHost},
 * {@code -Djava.net.useSystemProxies=true}), otherwise the {@code HTTPS_PROXY} and {@code NO_PROXY} environment
 * variables that most command-line tools read.
 */
public final class Http {

    /** Appended to download errors. */
    public static final String PROXY_HINT = "behind a proxy, set HTTPS_PROXY or run java with -Dhttps.proxyHost=HOST "
            + "-Dhttps.proxyPort=PORT; without network access use the offline options";

    private static HttpClient client;

    private Http() {
    }

    /** The shared client: follows redirects, 20 s connect timeout, proxy as described above. */
    public static synchronized HttpClient client() {
        if (client == null) {
            HttpClient.Builder b = HttpClient.newBuilder().followRedirects(HttpClient.Redirect.NORMAL)
                    .connectTimeout(Duration.ofSeconds(20));
            if (System.getProperty("https.proxyHost") == null && !Boolean.getBoolean("java.net.useSystemProxies")) {
                ProxySelector env = fromEnvironment(System.getenv());
                if (env != null) {
                    b.proxy(env);
                }
            }
            client = b.build();
        }
        return client;
    }

    /** GET {@code url} as text; any status other than 200 is an IOException. */
    public static String getString(String url, Duration timeout) throws IOException {
        return getText(url, timeout).body;
    }

    /** A text response with the address it finally came from (after redirects). */
    public static final class Text {
        public final String body;
        public final URI uri;

        Text(String body, URI uri) {
            this.body = body;
            this.uri = uri;
        }
    }

    /** GET {@code url} as text, keeping the final address; any status other than 200 is an IOException. */
    public static Text getText(String url, Duration timeout) throws IOException {
        HttpResponse<String> r = send(url, timeout, HttpResponse.BodyHandlers.ofString());
        if (r.statusCode() != 200) {
            throw new IOException("HTTP " + r.statusCode() + " for " + url);
        }
        return new Text(r.body(), r.uri());
    }

    /**
     * GET {@code url} into {@code out}, replacing what it held; any status other than 200 is an IOException and leaves
     * no file. Only a 200 response is written, so a busy server's answer before a retry does not end up in the file.
     */
    public static void getFile(String url, Path out, Duration timeout) throws IOException {
        HttpResponse<Path> r = send(url, timeout, info -> info.statusCode() == 200
                ? HttpResponse.BodySubscribers.ofFile(out, StandardOpenOption.CREATE, StandardOpenOption.WRITE,
                        StandardOpenOption.TRUNCATE_EXISTING)
                : HttpResponse.BodySubscribers.replacing(out));
        if (r.statusCode() != 200) {
            Files.deleteIfExists(out);
            throw new IOException("HTTP " + r.statusCode() + " for " + url);
        }
    }

    /** GET {@code url} as bytes; any status other than 200 is an IOException. */
    public static byte[] getBytes(String url, Duration timeout) throws IOException {
        HttpResponse<byte[]> r = send(url, timeout, HttpResponse.BodyHandlers.ofByteArray());
        if (r.statusCode() != 200) {
            throw new IOException("HTTP " + r.statusCode() + " for " + url);
        }
        return r.body();
    }

    /** Tries for a request that the server answers with 429 (too many requests) or 503 (unavailable). */
    private static final int ATTEMPTS = 3;

    private static <T> HttpResponse<T> send(String url, Duration timeout, HttpResponse.BodyHandler<T> body)
            throws IOException {
        try {
            for (int attempt = 1;; attempt++) {
                HttpResponse<T> r = client().send(HttpRequest.newBuilder(URI.create(url)).timeout(timeout).GET()
                        .build(), body);
                if (r.statusCode() != 429 && r.statusCode() != 503 || attempt == ATTEMPTS) {
                    return r;
                }
                long wait = retryAfter(r.headers().firstValue("Retry-After").orElse(null), attempt);
                Log.info("HTTP %d for %s; trying again in %d s", r.statusCode(), url, wait);
                Thread.sleep(wait * 1000);
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IOException("Interrupted while downloading " + url, e);
        }
    }

    /** Seconds to wait before the next try: the server's Retry-After in seconds, at most 30, else 2, 4, 8 ... */
    static long retryAfter(String header, int attempt) {
        long backoff = 2L << Math.min(attempt - 1, 4);
        if (header == null) {
            return backoff;
        }
        try {
            return Math.max(1, Math.min(30, Long.parseLong(header.trim())));
        } catch (NumberFormatException e) {
            // an HTTP date: wait as without one
            return backoff;
        }
    }

    /** Hex digest ({@code SHA-512}, {@code SHA-1} ...) of a file. */
    public static String digest(String algorithm, Path p) throws IOException {
        MessageDigest md = md(algorithm);
        try (InputStream in = Files.newInputStream(p)) {
            byte[] b = new byte[65536];
            int n;
            while ((n = in.read(b)) > 0) {
                md.update(b, 0, n);
            }
        }
        return hex(md.digest());
    }

    /** Hex digest of bytes. */
    public static String digest(String algorithm, byte[] data) throws IOException {
        return hex(md(algorithm).digest(data));
    }

    /** The first hexadecimal checksum of {@code hexLength} characters in a .sha512/.sha1 file. */
    public static String checksumIn(String text, int hexLength) throws IOException {
        java.util.regex.Matcher m = java.util.regex.Pattern.compile("(?<![0-9a-fA-F])([0-9a-fA-F]{" + hexLength
                + "})(?![0-9a-fA-F])").matcher(text);
        if (!m.find()) {
            throw new IOException("No checksum found");
        }
        return m.group(1).toLowerCase(Locale.ROOT);
    }

    private static MessageDigest md(String algorithm) throws IOException {
        try {
            return MessageDigest.getInstance(algorithm);
        } catch (NoSuchAlgorithmException e) {
            throw new IOException(e);
        }
    }

    private static String hex(byte[] d) {
        StringBuilder sb = new StringBuilder(d.length * 2);
        for (byte x : d) {
            sb.append(String.format("%02x", x));
        }
        return sb.toString();
    }

    // ------------------------------------------------------------------ proxy from the environment

    /** A proxy selector for HTTPS_PROXY/NO_PROXY in {@code env}, or null when no usable proxy is set. */
    static ProxySelector fromEnvironment(Map<String, String> env) {
        String spec = first(env, "HTTPS_PROXY", "https_proxy");
        if (spec == null || spec.isBlank()) {
            return null;
        }
        spec = spec.trim();
        URI u;
        try {
            u = URI.create(spec.contains("://") ? spec : "http://" + spec);
        } catch (IllegalArgumentException e) {
            Log.warn("Ignoring HTTPS_PROXY=%s: %s", spec, e.getMessage());
            return null;
        }
        String scheme = u.getScheme().toLowerCase(Locale.ROOT);
        if (!scheme.equals("http") && !scheme.equals("https") || u.getHost() == null) {
            Log.warn("Ignoring HTTPS_PROXY=%s: only HTTP proxies (http://host:port) are supported", spec);
            return null;
        }
        if (u.getUserInfo() != null) {
            Log.warn("HTTPS_PROXY contains credentials, which this tool does not send; configure an "
                    + "unauthenticated proxy or java's own proxy settings");
        }
        int port = u.getPort() >= 0 ? u.getPort() : scheme.equals("https") ? 443 : 80;
        Proxy proxy = new Proxy(Proxy.Type.HTTP, new InetSocketAddress(u.getHost(), port));
        String noProxy = first(env, "NO_PROXY", "no_proxy");
        return new EnvProxySelector(proxy, noProxy == null ? List.of() : parseNoProxy(noProxy));
    }

    private static String first(Map<String, String> env, String... names) {
        for (String n : names) {
            String v = env.get(n);
            if (v != null && !v.isBlank()) {
                return v;
            }
        }
        return null;
    }

    static List<String> parseNoProxy(String value) {
        List<String> entries = new ArrayList<>();
        for (String e : value.split(",")) {
            e = e.trim().toLowerCase(Locale.ROOT);
            if (e.startsWith("*.")) {
                e = e.substring(1);
            }
            // host:port - the port is not considered
            if (e.indexOf(':') > 0 && e.indexOf(':') == e.lastIndexOf(':') && !e.contains("/")) {
                e = e.substring(0, e.indexOf(':'));
            }
            if (!e.isEmpty()) {
                entries.add(e);
            }
        }
        return entries;
    }

    /** True if {@code host} matches a NO_PROXY entry: *, a name, a .domain suffix, an IP address or a CIDR range. */
    static boolean bypass(String host, List<String> noProxy) {
        String h = host.toLowerCase(Locale.ROOT);
        if (h.startsWith("[") && h.endsWith("]")) {
            h = h.substring(1, h.length() - 1);
        }
        // this machine is never reached through a proxy, as with Java's own default for http.nonProxyHosts
        if (h.equals("localhost") || h.startsWith("127.") || h.equals("::1") || h.equals("0:0:0:0:0:0:0:1")) {
            return true;
        }
        for (String e : noProxy) {
            if (e.equals("*") || e.equals(h)) {
                return true;
            }
            if (e.contains("/")) {
                if (inCidr(h, e)) {
                    return true;
                }
            } else if (e.startsWith(".") ? h.endsWith(e) || h.equals(e.substring(1)) : h.endsWith("." + e)) {
                return true;
            }
        }
        return false;
    }

    private static boolean inCidr(String host, String cidr) {
        if (!isIpLiteral(host)) {
            return false;
        }
        try {
            int slash = cidr.indexOf('/');
            byte[] net = InetAddress.getByName(cidr.substring(0, slash)).getAddress();
            byte[] addr = InetAddress.getByName(host).getAddress();
            int bits = Integer.parseInt(cidr.substring(slash + 1));
            if (net.length != addr.length || bits < 0 || bits > net.length * 8) {
                return false;
            }
            BigInteger mask = BigInteger.ONE.shiftLeft(net.length * 8).subtract(BigInteger.ONE)
                    .shiftRight(bits).not();
            return new BigInteger(1, net).and(mask).equals(new BigInteger(1, addr).and(mask));
        } catch (UnknownHostException | NumberFormatException e) {
            return false;
        }
    }

    private static boolean isIpLiteral(String h) {
        return h.matches("\\d{1,3}(\\.\\d{1,3}){3}") || h.contains(":") && h.matches("[0-9a-f:.]+");
    }

    static final class EnvProxySelector extends ProxySelector {

        private final Proxy proxy;
        private final List<String> noProxy;

        EnvProxySelector(Proxy proxy, List<String> noProxy) {
            this.proxy = proxy;
            this.noProxy = noProxy;
        }

        @Override
        public List<Proxy> select(URI uri) {
            String host = uri.getHost();
            return List.of(host == null || bypass(host, noProxy) ? Proxy.NO_PROXY : proxy);
        }

        @Override
        public void connectFailed(URI uri, SocketAddress sa, IOException e) {
            Log.debug("Proxy connection to %s failed: %s", sa, e.getMessage());
        }

        Proxy proxy() {
            return proxy;
        }
    }
}
