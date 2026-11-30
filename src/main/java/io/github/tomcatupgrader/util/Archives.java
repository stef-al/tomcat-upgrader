package io.github.tomcatupgrader.util;

import java.io.BufferedInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Enumeration;
import java.util.zip.GZIPInputStream;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;

/** Extracts .tar.gz and .zip archives safely (no path traversal), keeping executable bits of tar entries. */
public final class Archives {

    private Archives() {
    }

    public static void extract(Path archive, Path dest) throws IOException {
        String n = archive.getFileName().toString().toLowerCase(java.util.Locale.ROOT);
        if (n.endsWith(".tar.gz") || n.endsWith(".tgz")) {
            extractTarGz(archive, dest);
        } else if (n.endsWith(".zip") || n.endsWith(".war") || n.endsWith(".jar")) {
            extractZip(archive, dest);
        } else {
            throw new IOException("Unsupported archive type: " + archive);
        }
    }

    private static Path safe(Path dest, String name) throws IOException {
        Path p = dest.resolve(name).normalize();
        if (!p.startsWith(dest.normalize())) {
            throw new IOException("Archive entry escapes destination: " + name);
        }
        return p;
    }

    public static void extractZip(Path archive, Path dest) throws IOException {
        Files.createDirectories(dest);
        try (ZipFile z = new ZipFile(archive.toFile())) {
            Enumeration<? extends ZipEntry> en = z.entries();
            while (en.hasMoreElements()) {
                ZipEntry e = en.nextElement();
                Path p = safe(dest, e.getName());
                if (e.isDirectory()) {
                    Files.createDirectories(p);
                    continue;
                }
                Files.createDirectories(p.getParent());
                try (InputStream in = z.getInputStream(e)) {
                    Files.copy(in, p, java.nio.file.StandardCopyOption.REPLACE_EXISTING);
                }
                if (e.getName().endsWith(".sh")) {
                    FileUtil.makeExecutable(p);
                }
            }
        }
    }

    /** Minimal ustar/GNU/pax tar reader. */
    public static void extractTarGz(Path archive, Path dest) throws IOException {
        Files.createDirectories(dest);
        try (InputStream raw = new GZIPInputStream(new BufferedInputStream(Files.newInputStream(archive)))) {
            byte[] header = new byte[512];
            String longName = null;
            while (true) {
                if (readFully(raw, header) < 512) {
                    break;
                }
                boolean empty = true;
                for (byte b : header) {
                    if (b != 0) {
                        empty = false;
                        break;
                    }
                }
                if (empty) {
                    break;
                }
                String name = cstr(header, 0, 100);
                String prefix = cstr(header, 345, 155);
                if (!prefix.isEmpty() && longName == null) {
                    name = prefix + "/" + name;
                }
                if (longName != null) {
                    name = longName;
                    longName = null;
                }
                long size = octal(header, 124, 12);
                int mode = (int) octal(header, 100, 8);
                char type = (char) header[156];
                if (type == 'L' || type == 'x') {
                    byte[] data = readBytes(raw, size);
                    skipPadding(raw, size);
                    String s = new String(data, StandardCharsets.UTF_8);
                    if (type == 'L') {
                        longName = s.replace("\0", "");
                    } else {
                        for (String rec : s.split("\n")) {
                            int sp = rec.indexOf(' ');
                            if (sp > 0 && rec.substring(sp + 1).startsWith("path=")) {
                                longName = rec.substring(sp + 6);
                            }
                        }
                    }
                    continue;
                }
                Path p = safe(dest, name);
                if (type == '5') {
                    Files.createDirectories(p);
                } else if (type == '0' || type == 0 || type == '7') {
                    Files.createDirectories(p.getParent());
                    try (OutputStream out = Files.newOutputStream(p)) {
                        copy(raw, out, size);
                    }
                    skipPadding(raw, size);
                    if ((mode & 0100) != 0) {
                        FileUtil.makeExecutable(p);
                    }
                    continue;
                } else if (type == '2') {
                    // symbolic links are not needed in Tomcat distributions; ignore
                }
                skip(raw, size);
                skipPadding(raw, size);
            }
        }
    }

    private static String cstr(byte[] b, int off, int len) {
        int end = off;
        while (end < off + len && b[end] != 0) {
            end++;
        }
        return new String(b, off, end - off, StandardCharsets.UTF_8);
    }

    private static long octal(byte[] b, int off, int len) {
        long v = 0;
        for (int i = off; i < off + len; i++) {
            byte c = b[i];
            if (c == 0 || c == ' ') {
                if (v > 0) {
                    break;
                }
                continue;
            }
            v = v * 8 + (c - '0');
        }
        return v;
    }

    private static int readFully(InputStream in, byte[] b) throws IOException {
        int total = 0;
        while (total < b.length) {
            int n = in.read(b, total, b.length - total);
            if (n < 0) {
                break;
            }
            total += n;
        }
        return total;
    }

    private static byte[] readBytes(InputStream in, long size) throws IOException {
        byte[] b = new byte[(int) size];
        readFully(in, b);
        return b;
    }

    private static void copy(InputStream in, OutputStream out, long size) throws IOException {
        byte[] buf = new byte[65536];
        long left = size;
        while (left > 0) {
            int n = in.read(buf, 0, (int) Math.min(buf.length, left));
            if (n < 0) {
                throw new IOException("Truncated tar archive");
            }
            out.write(buf, 0, n);
            left -= n;
        }
    }

    private static void skip(InputStream in, long size) throws IOException {
        long left = size;
        byte[] buf = new byte[8192];
        while (left > 0) {
            int n = in.read(buf, 0, (int) Math.min(buf.length, left));
            if (n < 0) {
                break;
            }
            left -= n;
        }
    }

    private static void skipPadding(InputStream in, long size) throws IOException {
        long pad = (512 - (size % 512)) % 512;
        skip(in, pad);
    }
}
