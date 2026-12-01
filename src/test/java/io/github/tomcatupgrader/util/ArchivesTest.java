package io.github.tomcatupgrader.util;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.zip.GZIPOutputStream;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class ArchivesTest {

    @TempDir Path temp;

    /** One ustar entry; type '0' for a file, '5' for a directory. */
    private static void tar(OutputStream out, String name, String text, char type) throws IOException {
        byte[] data = text.getBytes(StandardCharsets.UTF_8);
        byte[] h = new byte[512];
        put(h, 0, name);
        put(h, 100, "0000644");
        put(h, 108, "0000000");
        put(h, 116, "0000000");
        put(h, 124, String.format("%011o", data.length));
        put(h, 136, "00000000000");
        h[156] = (byte) type;
        put(h, 257, "ustar");
        put(h, 263, "00");
        for (int i = 148; i < 156; i++) {
            h[i] = ' ';
        }
        int sum = 0;
        for (byte b : h) {
            sum += b & 0xff;
        }
        put(h, 148, String.format("%06o", sum));
        h[154] = 0;
        out.write(h);
        out.write(data);
        out.write(new byte[(512 - data.length % 512) % 512]);
    }

    private static void put(byte[] h, int off, String s) {
        byte[] b = s.getBytes(StandardCharsets.US_ASCII);
        System.arraycopy(b, 0, h, off, b.length);
    }

    @Test
    void listsATarGzWithoutItsTopDirectoryAndExtractsIt() throws IOException {
        Path archive = temp.resolve("apache-tomcat-11.0.29.tar.gz");
        ByteArrayOutputStream raw = new ByteArrayOutputStream();
        tar(raw, "apache-tomcat-11.0.29/", "", '5');
        tar(raw, "apache-tomcat-11.0.29/lib/catalina.jar", "jar", '0');
        tar(raw, "apache-tomcat-11.0.29/webapps/ROOT/index.jsp", "<html/>", '0');
        tar(raw, "apache-tomcat-11.0.29/webapps/docs", "", '5');
        raw.write(new byte[1024]);
        try (OutputStream os = Files.newOutputStream(archive); GZIPOutputStream gz = new GZIPOutputStream(os)) {
            gz.write(raw.toByteArray());
        }
        assertEquals(List.of("lib/catalina.jar", "webapps/ROOT/index.jsp", "webapps/docs/"), Archives.entries(archive));
        Path dest = temp.resolve("x");
        Archives.extract(archive, dest);
        assertEquals("<html/>", Files.readString(dest.resolve("apache-tomcat-11.0.29/webapps/ROOT/index.jsp")));
        assertTrue(Files.isDirectory(dest.resolve("apache-tomcat-11.0.29/webapps/docs")), "empty directories too");
        assertEquals("jar", Files.readString(dest.resolve("apache-tomcat-11.0.29/lib/catalina.jar")));
    }

    @Test
    void listsAZip() throws IOException {
        Path archive = temp.resolve("tomcat.zip");
        try (OutputStream os = Files.newOutputStream(archive); ZipOutputStream z = new ZipOutputStream(os)) {
            for (String n : new String[] {"tomcat/", "tomcat/lib/catalina.jar", "tomcat/webapps/docs/index.html"}) {
                z.putNextEntry(new ZipEntry(n));
                z.closeEntry();
            }
        }
        List<String> entries = Archives.entries(archive);
        assertEquals(List.of("lib/catalina.jar", "webapps/docs/index.html"), entries);
    }
}
