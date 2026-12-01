package io.github.tomcatupgrader.apps;

import io.github.tomcatupgrader.core.MigrationContext;
import io.github.tomcatupgrader.install.InstallUpgrader;
import io.github.tomcatupgrader.util.FileUtil;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * The copies of external applications in a directory given with --external-apps-dir, which may hold copies that other
 * migrations made. A manifest there ({@value InstallUpgrader#MARKER}) names each copy that migrate made, with the new
 * CATALINA_BASE it was made for. A copy is replaced only for that CATALINA_BASE, only with --force, and like the
 * output: the earlier copy is set aside while the run lasts, removed when it succeeds and put back if it fails.
 */
final class ExternalCopies {

    private static final String COPY = "copy: ";
    private static final String FOR = "  for: ";

    private final MigrationContext ctx;
    private final Path dir;
    /** The new CATALINA_BASE, as the manifest names it. */
    private final String base;
    /** Copy (relative to {@link #dir}) to the CATALINA_BASE it was made for, when the manifest names {@link #dir}. */
    private final Map<String, String> copies = new LinkedHashMap<>();
    /** Where this run writes copies. */
    private final Set<Path> placed = new HashSet<>();

    ExternalCopies(MigrationContext ctx, Path dir, Path outBase) throws IOException {
        this.ctx = ctx;
        this.dir = dir.toAbsolutePath().normalize();
        this.base = identity(outBase);
        Path manifest = this.dir.resolve(InstallUpgrader.MARKER);
        if (Files.isRegularFile(manifest, LinkOption.NOFOLLOW_LINKS) && Files.size(manifest) < (1 << 20)) {
            List<String> lines = FileUtil.read(manifest).lines().collect(java.util.stream.Collectors.toList());
            // a manifest copied from elsewhere says nothing about the copies here
            if (lines.contains("directory: " + identity(this.dir))) {
                for (String line : lines) {
                    int f = line.indexOf(FOR);
                    if (line.startsWith(COPY) && f > 0) {
                        copies.put(line.substring(COPY.length(), f), line.substring(f + FOR.length()));
                    }
                }
            }
        }
    }

    /** A directory as the manifest names it: its real path once it exists. */
    private static String identity(Path p) throws IOException {
        return (Files.exists(p) ? p.toRealPath() : p.toAbsolutePath().normalize()).toString();
    }

    private String rel(Path dest) {
        return dir.relativize(dest.toAbsolutePath().normalize()).toString().replace('\\', '/');
    }

    /** Whether the copy that migrate made for this CATALINA_BASE is at {@code dest}. */
    private boolean ours(Path dest) {
        return base.equals(copies.get(rel(dest)));
    }

    /**
     * Whether {@code dest} can take a copy: nothing is there, this run put a copy there, or migrate made the copy there
     * for this CATALINA_BASE. Anything else belongs to someone else and stays as it is.
     */
    boolean usable(Path dest) {
        return placed.contains(normal(dest)) || !Files.exists(dest, LinkOption.NOFOLLOW_LINKS) || ours(dest);
    }

    private static Path normal(Path p) {
        return p.toAbsolutePath().normalize();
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
            copies.put(rel(dest), base);
            writeManifest();
        }
    }

    /**
     * After the applications: with --force, the copies that an earlier migration made for this CATALINA_BASE and that
     * this run no longer makes go as well, like the rest of the earlier result (set aside until the run succeeds).
     */
    void retireTheOthers() throws IOException {
        if (!ctx.options.force || ctx.options.dryRun) {
            return;
        }
        List<String> retired = new ArrayList<>();
        for (Map.Entry<String, String> e : copies.entrySet()) {
            if (base.equals(e.getValue()) && !placed.contains(normal(dir.resolve(e.getKey())))) {
                retired.add(e.getKey());
            }
        }
        if (retired.isEmpty()) {
            return;
        }
        for (String r : retired) {
            Path copy = dir.resolve(r);
            if (Files.exists(copy, LinkOption.NOFOLLOW_LINKS)) {
                io.github.tomcatupgrader.util.Log.info("Removing %s: no application of %s uses it any more", copy, base);
                setAside(copy);
            }
            copies.remove(r);
        }
        writeManifest();
    }

    private void setAside(Path entry) throws IOException {
        Path previous = dir.resolve(InstallUpgrader.PREVIOUS);
        if (!Files.exists(previous)) {
            ctx.replacements.onRollback(() -> FileUtil.deleteTree(previous));
            ctx.replacements.onCommit(() -> FileUtil.deleteTree(previous));
        }
        ctx.replacements.setAside(entry, previous.resolve(rel(entry)));
    }

    private void writeManifest() throws IOException {
        Path manifest = dir.resolve(InstallUpgrader.MARKER);
        ctx.replacements.writing(manifest);
        StringBuilder text = new StringBuilder("tomcat-upgrader keeps here the copies of external applications that "
                + "migrate made, each for the CATALINA_BASE named after it.\nmigrate --force replaces a copy only for "
                + "that CATALINA_BASE, as long as this file names this directory:\ndirectory: ")
                .append(identity(dir)).append('\n');
        for (Map.Entry<String, String> e : copies.entrySet()) {
            text.append(COPY).append(e.getKey()).append(FOR).append(e.getValue()).append('\n');
        }
        FileUtil.write(manifest, text.toString());
    }
}
