package io.github.tomcatupgrader.util;

import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.CodingErrorAction;
import java.nio.charset.StandardCharsets;
import java.nio.file.FileVisitResult;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.SimpleFileVisitor;
import java.nio.file.StandardCopyOption;
import java.nio.file.attribute.BasicFileAttributes;
import java.nio.file.attribute.PosixFilePermission;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.function.Predicate;
import java.util.stream.Collectors;
import java.util.stream.Stream;

/** File helpers. Text files are read as UTF-8 and fall back to ISO-8859-1 so no byte is ever lost. */
public final class FileUtil {

    /** The names of what the upgrader keeps for itself in its outputs start like this: never copied into one. */
    public static final String UPGRADER_METADATA = ".tomcat-upgrader";

    private FileUtil() {
    }

    public static boolean isWindows() {
        return System.getProperty("os.name", "").toLowerCase(Locale.ROOT).contains("win");
    }

    /** Text plus the charset it was decoded with, so it can be written back the same way. */
    public static final class Text {
        public final String content;
        public final java.nio.charset.Charset charset;
        public final boolean bom;

        Text(String content, java.nio.charset.Charset charset, boolean bom) {
            this.content = content;
            this.charset = charset;
            this.bom = bom;
        }
    }

    public static Text readText(Path p) throws IOException {
        byte[] b = readBytes(p);
        boolean bom = b.length >= 3 && (b[0] & 0xff) == 0xEF && (b[1] & 0xff) == 0xBB && (b[2] & 0xff) == 0xBF;
        int off = bom ? 3 : 0;
        if (b.length >= 2 && (b[0] & 0xff) == 0xFF && (b[1] & 0xff) == 0xFE) {
            return new Text(new String(b, 2, b.length - 2, StandardCharsets.UTF_16LE), StandardCharsets.UTF_16LE, true);
        }
        try {
            String s = StandardCharsets.UTF_8.newDecoder().onMalformedInput(CodingErrorAction.REPORT)
                    .onUnmappableCharacter(CodingErrorAction.REPORT)
                    .decode(java.nio.ByteBuffer.wrap(b, off, b.length - off)).toString();
            return new Text(s, StandardCharsets.UTF_8, bom);
        } catch (CharacterCodingException e) {
            return new Text(new String(b, off, b.length - off, StandardCharsets.ISO_8859_1), StandardCharsets.ISO_8859_1,
                    false);
        }
    }

    static byte[] readBytes(Path p) throws IOException {
        return UPGRADER_METADATA.equals(fileName(p)) ? MarkerLock.read(p) : Files.readAllBytes(p);
    }

    public static String read(Path p) throws IOException {
        return readText(p).content;
    }

    public static void write(Path p, String content) throws IOException {
        write(p, content, StandardCharsets.UTF_8, false);
    }

    public static void write(Path p, Text like, String content) throws IOException {
        write(p, content, like.charset, like.bom);
    }

    public static void write(Path p, String content, java.nio.charset.Charset cs, boolean bom) throws IOException {
        if (p.getParent() != null) {
            Files.createDirectories(p.getParent());
        }
        byte[] body = content.getBytes(cs);
        if (bom) {
            byte[] prefix = cs.equals(StandardCharsets.UTF_16LE) ? new byte[] {(byte) 0xFF, (byte) 0xFE}
                    : new byte[] {(byte) 0xEF, (byte) 0xBB, (byte) 0xBF};
            byte[] all = new byte[prefix.length + body.length];
            System.arraycopy(prefix, 0, all, 0, prefix.length);
            System.arraycopy(body, 0, all, prefix.length, body.length);
            body = all;
        }
        Files.write(p, body);
    }

    /** The dominant line separator in a text, defaulting to the platform one. */
    public static String lineSeparator(String text) {
        int crlf = 0;
        int lf = 0;
        for (int i = 0; i < text.length(); i++) {
            if (text.charAt(i) == '\n') {
                if (i > 0 && text.charAt(i - 1) == '\r') {
                    crlf++;
                } else {
                    lf++;
                }
            }
        }
        if (crlf == 0 && lf == 0) {
            return System.lineSeparator();
        }
        return crlf > lf ? "\r\n" : "\n";
    }

    public static String readResource(String name) {
        try (InputStream in = FileUtil.class.getResourceAsStream("/io/github/tomcatupgrader/" + name)) {
            if (in == null) {
                return null;
            }
            return new String(in.readAllBytes(), StandardCharsets.UTF_8);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    public static void copyFile(Path from, Path to) throws IOException {
        if (Files.exists(to, LinkOption.NOFOLLOW_LINKS)) {
            requireSeparatePaths(from, to);
        }
        if (to.getParent() != null) {
            Files.createDirectories(to.getParent());
        }
        Files.copy(from, to, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.COPY_ATTRIBUTES);
    }

    /** Rejects a destination that aliases, contains or sits inside the input, before the first write. */
    public static void requireSeparatePaths(Path input, Path output) throws IOException {
        Path source = input.toRealPath();
        Path resolved = resolveForWriting(output);
        if (resolved.startsWith(source) || source.startsWith(resolved)
                || Files.exists(resolved) && Files.isSameFile(source, resolved)) {
            throw overlap(output, input);
        }
    }

    /**
     * Where a write to {@code path} ends up: the real path of its deepest existing ancestor, links resolved, with the
     * rest appended. A dangling link counts as missing, since copying replaces the link itself.
     */
    /** The real path of {@code path}: that of its nearest existing ancestor, with the rest of the path appended. */
    public static Path real(Path path) throws IOException {
        return resolveForWriting(path);
    }

    static Path resolveForWriting(Path path) throws IOException {
        Path destination = path.toAbsolutePath().normalize();
        Path existing = destination;
        while (existing.getParent() != null && !Files.exists(existing)) {
            existing = existing.getParent();
        }
        return existing.toRealPath().resolve(existing.relativize(destination));
    }

    private static IllegalArgumentException overlap(Path output, Path input) {
        return new IllegalArgumentException("Output " + output + " overlaps input " + input
                + ". Choose a separate output path.");
    }

    /**
     * Rejects an existing output that contains a link into an input: a symbolic link to a path inside an input (or to a
     * directory that contains one), or a hard link to an input file. Writing through such a link changes the input,
     * so this runs before the first write into an output that {@code --force} reuses. Other links are left alone.
     */
    public static void requireNoLinksInto(Path output, List<Path> inputs) throws IOException {
        requireNoLinksInto(output, inputs, true);
    }

    /** With {@code linkCounts} false, as on file systems without them (Windows): every output file may be a link. */
    static void requireNoLinksInto(Path output, List<Path> inputs, boolean linkCounts) throws IOException {
        if (!Files.isDirectory(output)) {
            return;
        }
        java.util.Set<Path> found = new java.util.LinkedHashSet<>();
        for (Path in : inputs) {
            if (in != null && Files.exists(in)) {
                found.add(in.toRealPath());
            }
        }
        // an input inside another one is checked with it
        List<Path> real = new ArrayList<>();
        for (Path in : found) {
            if (found.stream().noneMatch(other -> !other.equals(in) && in.startsWith(other))) {
                real.add(in);
            }
        }
        // Output files that may be hard links, by size and modification time, which all names of a file share. A link
        // count of one rules a file out; where there is no count (Windows), any file may have another name.
        Map<List<Object>, List<Path>> candidates = new HashMap<>();
        Files.walkFileTree(output.toRealPath(), new SimpleFileVisitor<Path>() {
            @Override
            public FileVisitResult visitFile(Path file, BasicFileAttributes attrs) throws IOException {
                if (attrs.isSymbolicLink()) {
                    Path target = resolveForWriting(file.toAbsolutePath().getParent().resolve(
                            Files.readSymbolicLink(file)));
                    for (Path in : real) {
                        if (target.startsWith(in) || in.startsWith(target)) {
                            throw new IllegalArgumentException("Output " + output + " contains " + file + ", a link to "
                                    + target + " that leads into the input " + in + ". Remove the link or choose a "
                                    + "separate output path.");
                        }
                    }
                } else if (attrs.isRegularFile() && (!linkCounts || linkCount(file) != 1)) {
                    candidates.computeIfAbsent(List.of(attrs.size(), attrs.lastModifiedTime()), k -> new ArrayList<>())
                            .add(file);
                }
                return FileVisitResult.CONTINUE;
            }

            @Override
            public FileVisitResult visitFileFailed(Path file, IOException exc) throws IOException {
                // what cannot be read cannot be checked, and the command would write there
                throw new IOException("Cannot check the existing output " + output + " for links into the input: "
                        + (exc instanceof java.nio.file.AccessDeniedException ? "permission denied: " + file
                                : exc.getMessage()), exc);
            }
        });
        if (candidates.isEmpty()) {
            return;
        }
        for (Path in : real) {
            Files.walkFileTree(in, new SimpleFileVisitor<Path>() {
                @Override
                public FileVisitResult visitFile(Path file, BasicFileAttributes attrs) throws IOException {
                    List<Path> same = attrs.isRegularFile()
                            ? candidates.get(List.of(attrs.size(), attrs.lastModifiedTime())) : null;
                    if (same != null) {
                        for (Path alias : same) {
                            if (Files.isSameFile(alias, file)) {
                                throw new IllegalArgumentException("Output file " + alias + " is a hard link to the "
                                        + "input " + file + ". Remove it or choose a separate output path.");
                            }
                        }
                    }
                    return FileVisitResult.CONTINUE;
                }

                @Override
                public FileVisitResult visitFileFailed(Path file, IOException exc) {
                    // the command does not read what it cannot read either
                    Log.debug("Not checked for hard links: %s (%s)", file, exc.getMessage());
                    return FileVisitResult.CONTINUE;
                }
            });
        }
    }

    /** The number of names of {@code file}, or 0 where the file system does not tell. */
    private static int linkCount(Path file) {
        try {
            return ((Number) Files.getAttribute(file, "unix:nlink", LinkOption.NOFOLLOW_LINKS)).intValue();
        } catch (UnsupportedOperationException | IllegalArgumentException | IOException e) {
            return 0;
        }
    }

    /** Copies a tree, following the top-level link but preserving nested symbolic links as copies of their targets. */
    public static void copyTree(Path from, Path to) throws IOException {
        copyTree(from, to, dir -> false);
    }

    /**
     * Copies a tree like {@link #copyTree(Path, Path)}, leaving out the directories that {@code skip} accepts (given
     * relative to {@code from}). Each directory and file is checked before it is written: a link in an existing output
     * must not lead back into the input.
     */
    public static void copyTree(Path from, Path to, Predicate<Path> skip) throws IOException {
        copyTree(from, to, skip, file -> false);
    }

    /**
     * Copies a Tomcat home or distribution into an output directory. What the upgrader keeps for itself there
     * ({@link #UPGRADER_METADATA}) is not copied, and the entries of the output whose names start with a dot (which a
     * replacement keeps) stay as they are.
     */
    public static void copyIntoOutput(Path from, Path to) throws IOException {
        Set<String> kept = new java.util.HashSet<>();
        for (Path p : list(to)) {
            if (fileName(p).startsWith(".")) {
                kept.add(fileName(p));
            }
        }
        Predicate<Path> skip = rel -> fileName(rel).startsWith(UPGRADER_METADATA)
                || rel.getNameCount() == 1 && kept.contains(fileName(rel));
        copyTree(from, to, skip, skip);
    }

    /**
     * Rejects an output that exists as something other than a directory, or that a file in its path keeps from being
     * created: read-only, so that a dry run fails where the command would.
     */
    public static void requireDirectory(Path output, String what) throws IOException {
        Path p = output.toAbsolutePath().normalize();
        while (p != null && !Files.exists(p)) {
            p = p.getParent();
        }
        if (p != null && !Files.isDirectory(p)) {
            throw new IOException(what + " " + output + (p.equals(output.toAbsolutePath().normalize())
                    ? " is not a directory" : " cannot be created: " + p + " is not a directory"));
        }
    }

    /**
     * Copies a tree, leaving out the directories that {@code skipDir} and the files that {@code skipFile} accept (both
     * given relative to {@code from}).
     */
    public static void copyTree(Path from, Path to, Predicate<Path> skip, Predicate<Path> skipFile) throws IOException {
        requireSeparatePaths(from, to);
        Path src = from.toRealPath();
        Files.walkFileTree(src, new SimpleFileVisitor<Path>() {
            @Override
            public FileVisitResult preVisitDirectory(Path dir, BasicFileAttributes attrs) throws IOException {
                Path rel = src.relativize(dir);
                if (!dir.equals(src) && skip.test(rel)) {
                    return FileVisitResult.SKIP_SUBTREE;
                }
                Path target = to.resolve(rel.toString());
                insideOutput(target);
                Files.createDirectories(target);
                return FileVisitResult.CONTINUE;
            }

            @Override
            public FileVisitResult visitFile(Path file, BasicFileAttributes attrs) throws IOException {
                Path dest = to.resolve(src.relativize(file).toString());
                if (Files.isRegularFile(file) && !skipFile.test(src.relativize(file))) {
                    insideOutput(dest);
                    copyFile(file, dest);
                }
                return FileVisitResult.CONTINUE;
            }

            /** A link inside an existing output tree (--force) must not lead back into the input. */
            private void insideOutput(Path target) throws IOException {
                if (resolveForWriting(target).startsWith(src)) {
                    throw overlap(target, from);
                }
            }

            @Override
            public FileVisitResult visitFileFailed(Path file, IOException exc) throws IOException {
                // leaving out what cannot be read would make an incomplete copy look complete
                throw exc;
            }
        });
    }

    public static void deleteTree(Path p) throws IOException {
        if (!Files.exists(p, LinkOption.NOFOLLOW_LINKS)) {
            return;
        }
        if (Files.isSymbolicLink(p) || !Files.isDirectory(p)) {
            Files.delete(p);
            return;
        }
        try (Stream<Path> s = Files.walk(p)) {
            List<Path> all = s.sorted(Comparator.reverseOrder()).collect(Collectors.toList());
            for (Path x : all) {
                Files.deleteIfExists(x);
            }
        }
    }

    public static List<Path> list(Path dir) throws IOException {
        if (!Files.isDirectory(dir)) {
            return new ArrayList<>();
        }
        try (Stream<Path> s = Files.list(dir)) {
            return s.sorted().collect(Collectors.toList());
        }
    }

    public static List<Path> walkFiles(Path dir) throws IOException {
        if (!Files.isDirectory(dir)) {
            return new ArrayList<>();
        }
        try (Stream<Path> s = Files.walk(dir)) {
            return s.filter(Files::isRegularFile).sorted().collect(Collectors.toList());
        }
    }

    public static void makeExecutable(Path p) {
        try {
            Set<PosixFilePermission> perms = Files.getPosixFilePermissions(p);
            perms.add(PosixFilePermission.OWNER_EXECUTE);
            perms.add(PosixFilePermission.GROUP_EXECUTE);
            Files.setPosixFilePermissions(p, perms);
        } catch (UnsupportedOperationException | IOException e) {
            // not a POSIX file system
        }
    }

    /** Path of {@code p} relative to {@code base} with forward slashes, or the absolute path if outside. */
    public static String rel(Path base, Path p) {
        try {
            Path a = base.toAbsolutePath().normalize();
            Path b = p.toAbsolutePath().normalize();
            if (b.startsWith(a)) {
                return a.relativize(b).toString().replace('\\', '/');
            }
        } catch (RuntimeException e) {
            // fall through
        }
        return p.toString().replace('\\', '/');
    }

    public static String fileName(Path p) {
        Path f = p.getFileName();
        return f == null ? p.toString() : f.toString();
    }

    public static String stripExtension(String name) {
        int i = name.lastIndexOf('.');
        return i > 0 ? name.substring(0, i) : name;
    }
}
