package io.github.tomcatupgrader.util;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.io.OutputStream;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.Proxy;
import java.net.ProxySelector;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import com.sun.net.httpserver.HttpServer;

class HttpTest {

    @Test
    void proxyFromHttpsProxyVariable() {
        ProxySelector ps = Http.fromEnvironment(Map.of("HTTPS_PROXY", "http://proxy.corp.example:3128",
                "NO_PROXY", "localhost,.internal.example,10.0.0.0/8"));
        assertNotNull(ps);
        Proxy p = ps.select(URI.create("https://dlcdn.apache.org/tomcat/")).get(0);
        assertEquals(Proxy.Type.HTTP, p.type());
        assertEquals(3128, ((InetSocketAddress) p.address()).getPort());
        assertEquals("proxy.corp.example", ((InetSocketAddress) p.address()).getHostString());
        assertEquals(Proxy.NO_PROXY, ps.select(URI.create("https://repo.internal.example/x")).get(0));
        assertEquals(Proxy.NO_PROXY, ps.select(URI.create("https://10.1.2.3/x")).get(0));
        assertEquals(Proxy.NO_PROXY, ps.select(URI.create("http://localhost:8080/")).get(0));
    }

    /** Serves /f: {@code fails} times 503 with a 230-byte body, then 200 with "ok". */
    private static HttpServer server(int fails, AtomicInteger calls) throws IOException {
        HttpServer server = HttpServer.create(new InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 0);
        server.createContext("/f", exchange -> {
            boolean busy = calls.getAndIncrement() < fails;
            byte[] body = busy ? "x".repeat(230).getBytes(StandardCharsets.US_ASCII)
                    : "ok".getBytes(StandardCharsets.US_ASCII);
            if (busy) {
                exchange.getResponseHeaders().add("Retry-After", "1");
            }
            exchange.sendResponseHeaders(busy ? 503 : 200, body.length);
            try (OutputStream os = exchange.getResponseBody()) {
                os.write(body);
            }
        });
        server.start();
        return server;
    }

    @Test
    void aRetriedDownloadHoldsOnlyTheLastResponse(@TempDir Path temp) throws IOException {
        AtomicInteger calls = new AtomicInteger();
        HttpServer server = server(1, calls);
        try {
            Path out = Files.write(temp.resolve("f"), new byte[500]);
            Http.getFile("http://127.0.0.1:" + server.getAddress().getPort() + "/f", out, Duration.ofSeconds(20));
            assertEquals(2, calls.get());
            assertEquals("ok", Files.readString(out));
        } finally {
            server.stop(0);
        }
    }

    @Test
    void aDownloadThatKeepsFailingLeavesNoFile(@TempDir Path temp) throws IOException {
        AtomicInteger calls = new AtomicInteger();
        HttpServer server = server(3, calls);
        try {
            Path out = temp.resolve("f");
            assertThrows(IOException.class, () -> Http.getFile("http://127.0.0.1:" + server.getAddress().getPort()
                    + "/f", out, Duration.ofSeconds(20)));
            assertEquals(3, calls.get());
            assertFalse(Files.exists(out));
        } finally {
            server.stop(0);
        }
    }

    @Test
    void busyServersAreAskedAgainAfterAPause() {
        assertEquals(2, Http.retryAfter(null, 1));
        assertEquals(4, Http.retryAfter(null, 2));
        assertEquals(7, Http.retryAfter(" 7 ", 1));
        assertEquals(30, Http.retryAfter("3600", 1), "a long Retry-After is capped");
        assertEquals(1, Http.retryAfter("0", 1));
        assertEquals(4, Http.retryAfter("Wed, 21 Oct 2026 07:28:00 GMT", 2));
    }

    @Test
    void lowerCaseVariablesAndDefaults() {
        ProxySelector ps = Http.fromEnvironment(Map.of("https_proxy", "proxy:8080"));
        assertNotNull(ps);
        assertEquals(Proxy.NO_PROXY, ps.select(URI.create("http://127.0.0.1:8080/")).get(0), "loopback is never proxied");
        assertEquals(Proxy.NO_PROXY, ps.select(URI.create("http://[::1]:8080/")).get(0));
        assertEquals(8080, ((InetSocketAddress) ps.select(URI.create("https://a.b/")).get(0).address()).getPort());
        assertNull(Http.fromEnvironment(Map.of()));
        assertNull(Http.fromEnvironment(Map.of("HTTPS_PROXY", "socks5://proxy:1080")));
    }

    @Test
    void noProxyMatching() {
        List<String> np = Http.parseNoProxy("example.com, *.svc.cluster.local ,.corp, 192.168.0.0/16, ::1, host:8443");
        assertTrue(Http.bypass("example.com", np));
        assertTrue(Http.bypass("www.example.com", np));
        assertFalse(Http.bypass("badexample.com", np));
        assertTrue(Http.bypass("api.default.svc.cluster.local", np));
        assertTrue(Http.bypass("corp", np));
        assertTrue(Http.bypass("git.corp", np));
        assertTrue(Http.bypass("192.168.10.20", np));
        assertFalse(Http.bypass("192.169.0.1", np));
        assertTrue(Http.bypass("[::1]", np));
        assertTrue(Http.bypass("host", np));
        assertFalse(Http.bypass("dlcdn.apache.org", np));
        assertTrue(Http.bypass("anything", Http.parseNoProxy("*")));
    }

    @Test
    void checksumFiles() throws IOException {
        String sha1 = "0123456789abcdef0123456789abcdef01234567";
        assertEquals(sha1, Http.checksumIn(sha1 + "  tomcat-embed-core-10.1.62.jar\n", 40));
        assertEquals(sha1, Http.checksumIn("SHA1(x.jar)= " + sha1.toUpperCase(), 40));
        assertThrows(IOException.class, () -> Http.checksumIn("not found", 40));
        assertEquals("a9993e364706816aba3e25717850c26c9cd0d89d", Http.digest("SHA-1", "abc".getBytes()));
    }
}
