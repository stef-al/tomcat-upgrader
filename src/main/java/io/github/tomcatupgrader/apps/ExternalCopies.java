package io.github.tomcatupgrader.apps;

import io.github.tomcatupgrader.core.MigrationContext;
import io.github.tomcatupgrader.install.InstallUpgrader;
import io.github.tomcatupgrader.util.FileUtil;
import io.github.tomcatupgrader.util.Log;
import java.io.IOException;
import java.nio.channels.FileChannel;
import java.nio.channels.FileLock;
import java.nio.channels.OverlappingFileLockException;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;

/**
 * The copies of external applications in a directory given with --external-apps-dir, which other migrations may use as
 * well. A manifest there ({@value #MANIFEST}) names each copy that migrate made, with the new CATALINA_BASE it was made
 * for. A copy is replaced only for that CATALINA_BASE, only with --force, and like the output: the earlier copy is set
 * aside while the run lasts, removed when it succeeds and put back if it fails. A run holds a lock on the directory
 * from the start to its commit or rollback, so that migrations sharing it take turns, and it changes the manifest entry
 * by entry, undoing only its own changes on rollback.
 */
public final class ExternalCopies {

    /** The manifest: not {@value InstallUpgrader#MARKER}, which marks an output that --force may replace whole. */
    public static final String MANIFEST = InstallUpgrader.MARKER + "-copies";
    /** The first line of the manifest, which tells it from the marker of an output. */
    public static final String HEADER = "tomcat-upgrader keeps here the copies of external applications that migrate made, "
            + "each for the CATALINA_BASE named after it.";
    private static final String COPY = "copy: ";
    private static final String FOR = "  for: ";

    private final MigrationContext ctx;
    private final Path dir;
    /** The new CATALINA_BASE, as the manifest names it. */
    private final String base;
    /** Copy (relative to {@link #dir}) to the CATALINA_BASE it was made for, as the manifest says when the run starts. */
    private final Map<String, String> copies;
    /** Where this run writes copies. */
    private final Set<Path> placed = new HashSet<>();
    /** What the new configuration uses here: the sources of the external applications of this run. */
    private final Set<Path> inUse = new HashSet<>();

    ExternalCopies(MigrationContext ctx, Path dir, Path outBase) throws IOException {
        this.ctx = ctx;
        this.dir = dir.toAbsolutePath().normalize();
        this.base = identity(outBase);
        if (!ctx.options.dryRun) {
            lock();
        }
        this.copies = read();
    }

    /** Takes the lock of the directory until the run is committed or rolled back. */
    private void lock() throws IOException {
        boolean existed = Files.isDirectory(dir);
        Files.createDirectories(dir);
        Path lockFile = dir.resolve(MANIFEST + ".lock");
        FileChannel channel = FileChannel.open(lockFile, StandardOpenOption.CREATE, StandardOpenOption.WRITE);
        FileLock lock;
        try {
            lock = channel.tryLock();
        } catch (OverlappingFileLockException e) {
            lock = null;
        }
        if (lock == null) {
            channel.close();
            throw new IOException("Another migration is using " + dir + " (--external-apps-dir): run them one after "
                    + "the other");
        }
        FileLock held = lock;
        ctx.replacements.onFinish(() -> {
            held.release();
            channel.close();
            // a directory that this run created for nothing (it failed) goes again
            if (!existed && FileUtil.list(dir).equals(List.of(lockFile))) {
                Files.delete(lockFile);
                Files.delete(dir);
            }
        });
    }

    /** The copies that the manifest names, when it is a manifest of copies and names this very directory. */
    private Map<String, String> read() throws IOException {
        Map<String, String> out = new LinkedHashMap<>();
        Path manifest = dir.resolve(MANIFEST);
        if (Files.isRegularFile(manifest, LinkOption.NOFOLLOW_LINKS) && Files.size(manifest) < (1 << 20)) {
            List<String> lines = FileUtil.read(manifest).lines().collect(Collectors.toList());
            // a manifest copied from elsewhere says nothing about the copies here
            if (!lines.isEmpty() && lines.get(0).equals(HEADER) && lines.contains("directory: " + identity(dir))) {
                for (String line : lines) {
                    int f = line.indexOf(FOR);
                    if (line.startsWith(COPY) && f > 0) {
                        out.put(line.substring(COPY.length(), f), line.substring(f + FOR.length()));
                    }
                }
            }
        }
        return out;
    }

    /** Whether {@code dir} holds a manifest of copies, so that it must not be taken for something else. */
    public static boolean isCopiesDirectory(Path dir) throws IOException {
        Path manifest = dir.resolve(MANIFEST);
        return Files.isRegularFile(manifest, LinkOption.NOFOLLOW_LINKS) && Files.size(manifest) < (1 << 20)
                && FileUtil.read(manifest).lines().findFirst().map(HEADER::equals).orElse(false);
    }

    /** Changes the manifest as it is now: the copy {@code rel} made for {@code owner}, or none when null. */
    private void update(String rel, String owner) throws IOException {
        Map<String, String> now = read();
        if (owner == null) {
            now.remove(rel);
        } else {
            now.put(rel, owner);
        }
        if (now.isEmpty()) {
            // no copies recorded: as if there never was a manifest
            Files.deleteIfExists(dir.resolve(MANIFEST));
            return;
        }
        StringBuilder text = new StringBuilder(HEADER).append("\nmigrate --force replaces a copy only for that "
                + "CATALINA_BASE, as long as this file names this directory:\ndirectory: ").append(identity(dir))
                .append('\n');
        for (Map.Entry<String, String> e : now.entrySet()) {
            text.append(COPY).append(e.getKey()).append(FOR).append(e.getValue()).append('\n');
        }
        FileUtil.write(dir.resolve(MANIFEST), text.toString());
    }

    /** A directory as the manifest names it: its real path once it exists. */
    private static String identity(Path p) throws IOException {
        return (Files.exists(p) ? p.toRealPath() : p.toAbsolutePath().normalize()).toString();
    }

    private static Path normal(Path p) {
        return p.toAbsolutePath().normalize();
    }

    private String rel(Path dest) {
        return dir.relativize(normal(dest)).toString().replace('\\', '/');
    }

    /** Whether the copy that migrate made for this CATALINA_BASE is at {@code dest}. */
    private boolean ours(Path dest) {
        return base.equals(copies.get(rel(dest)));
    }

    /**
     * {@code p} is the source of an application of this run: the new configuration may keep using it, so nothing
     * replaces or removes it, nor writes a copy where it is.
     */
    void use(Path p) {
        inUse.add(normal(p));
    }

    private boolean inUse(Path p) {
        Path n = normal(p);
        return inUse.stream().anyMatch(u -> u.startsWith(n) || n.startsWith(u));
    }

    /**
     * Whether {@code dest} can take a copy: nothing the run uses is there, and it is empty, holds a copy of this run or
     * one that migrate made for this CATALINA_BASE. Anything else belongs to someone else and stays as it is.
     */
    boolean usable(Path dest) {
        return !inUse(dest) && (placed.contains(normal(dest)) || !Files.exists(dest, LinkOption.NOFOLLOW_LINKS)
                || ours(dest));
    }

    /**
     * Before the copy at {@code dest} is written: an earlier copy is set aside (with --force), a new one is recorded in
     * the manifest. A dry run checks the same and changes nothing.
     */
    void prepare(Path dest) throws IOException {
        if (!placed.add(normal(dest))) {
            return;
        }
        boolean exists = Files.exists(dest, LinkOption.NOFOLLOW_LINKS);
        if (exists && !ctx.options.force) {
            throw new IOException(dest + " holds the copy that an earlier migration made for " + base
                    + ": use --force to replace it");
        }
        if (ctx.options.dryRun) {
            return;
        }
        // the directories this run creates go again on rollback, the deepest first
        List<Path> missing = new ArrayList<>();
        for (Path p = dest.getParent(); p != null && !Files.exists(p, LinkOption.NOFOLLOW_LINKS); p = p.getParent()) {
            missing.add(0, p);
        }
        for (Path p : missing) {
            Files.createDirectory(p);
            ctx.replacements.created(p);
        }
        if (exists) {
            setAside(dest);
        } else {
            ctx.replacements.created(dest);
        }
        if (!ours(dest)) {
            record(rel(dest), base);
        }
    }

    /** Records {@code rel} for {@code owner} (null: removes it); only this change is undone on rollback. */
    private void record(String rel, String owner) throws IOException {
        String before = copies.get(rel);
        update(rel, owner);
        if (owner == null) {
            copies.remove(rel);
        } else {
            copies.put(rel, owner);
        }
        ctx.replacements.onRollback(() -> update(rel, before));
    }

    /**
     * After the applications: with --force, the copies that an earlier migration made for this CATALINA_BASE and that
     * this run neither makes nor uses go as well, like the rest of the earlier result (set aside until it succeeds).
     */
    void retireTheOthers() throws IOException {
        if (!ctx.options.force || ctx.options.dryRun) {
            return;
        }
        List<String> retired = new ArrayList<>();
        for (Map.Entry<String, String> e : copies.entrySet()) {
            Path copy = dir.resolve(e.getKey());
            if (base.equals(e.getValue()) && !placed.contains(normal(copy)) && !inUse(copy)) {
                retired.add(e.getKey());
            }
        }
        for (String r : retired) {
            Path copy = dir.resolve(r);
            if (Files.exists(copy, LinkOption.NOFOLLOW_LINKS)) {
                Log.info("Removing %s: no application of %s uses it any more", copy, base);
                setAside(copy);
            }
            record(r, null);
        }
    }

    private void setAside(Path entry) throws IOException {
        Path previous = dir.resolve(InstallUpgrader.PREVIOUS);
        if (!Files.exists(previous)) {
            ctx.replacements.onRollback(() -> FileUtil.deleteTree(previous));
            ctx.replacements.onCommit(() -> FileUtil.deleteTree(previous));
        }
        ctx.replacements.setAside(entry, previous.resolve(rel(entry)));
    }
}
