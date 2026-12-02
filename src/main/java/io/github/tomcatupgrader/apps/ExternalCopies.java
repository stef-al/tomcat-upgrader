package io.github.tomcatupgrader.apps;

import io.github.tomcatupgrader.core.Finding.Severity;
import io.github.tomcatupgrader.core.MigrationContext;
import io.github.tomcatupgrader.install.InstallUpgrader;
import io.github.tomcatupgrader.rules.Rules;
import io.github.tomcatupgrader.util.FileUtil;
import io.github.tomcatupgrader.util.Log;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.InvalidPathException;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;

/**
 * The copies of external applications in a directory of copies: the one given with --external-apps-dir, where the
 * copies of this run go, or one with copies that the new configuration deploys where they are. Other migrations may use
 * the same directory. A manifest there ({@value #MANIFEST}) names each copy that migrate made, with every new
 * CATALINA_BASE that uses it: the one it was made for, and those that deploy it in place.
 *
 * <p>A copy is replaced only for a CATALINA_BASE that alone uses it, only with --force, and like the output: the earlier
 * copy is set aside while the run lasts, removed when it succeeds and put back if it fails. With --force, a CATALINA_BASE
 * gives up the copies it no longer uses, and a copy goes once none of the CATALINA_BASEs recorded for it uses it any
 * more: a CATALINA_BASE counts as no longer using it only when the marker of its output lists what it uses, without
 * this copy. A run holds a lock on the directory from its start to its commit or rollback, so that migrations sharing it
 * take turns: a rollback puts the manifest back as the run found it.
 */
public final class ExternalCopies {

    /** The manifest: not {@value InstallUpgrader#MARKER}, which marks an output that --force may replace whole. */
    public static final String MANIFEST = InstallUpgrader.MARKER + "-copies";
    /** The lock that a run holds while it may change the directory. */
    public static final String LOCK = MANIFEST + ".lock";
    /** The first line of the manifest, which tells it from the marker of an output. */
    public static final String HEADER = "tomcat-upgrader keeps here the copies of external applications that migrate made, "
            + "each for the CATALINA_BASE named after it.";
    private static final String COPY = "copy: ";
    private static final String FOR = "  for: ";

    private final MigrationContext ctx;
    private final Path dir;
    /** The new CATALINA_BASE, as the manifest names it. */
    private final String base;
    /** Each copy (relative to {@link #dir}) with the CATALINA_BASEs that use it, as this run sees the manifest. */
    private final Map<String, Set<String>> copies;
    /**
     * The manifest is the one that an earlier build wrote under the name of the output marker: the first change
     * replaces it with {@value #MANIFEST}.
     */
    private boolean legacy;
    /** Where this run writes copies. */
    private final Set<Path> placed = new HashSet<>();
    /** The sources of the external applications of this run, which nothing replaces or removes. */
    private final Set<Path> inUse = new HashSet<>();
    /** The copies here that the new configuration deploys where they are. */
    private final Set<String> deployed = new HashSet<>();
    /** Whether the manifest as the run found it is kept for a rollback. */
    private boolean saved;
    /** Whether this user may change the directory: one that only holds copies the run deploys may be read-only. */
    private final boolean writable;
    /** What other CATALINA_BASEs record about the copies they use (null: nothing), by CATALINA_BASE. */
    private final Map<String, Set<String>> recordedUses = new HashMap<>();

    ExternalCopies(MigrationContext ctx, Path dir, Path outBase) throws IOException {
        this.ctx = ctx;
        this.dir = normal(dir);
        this.base = identity(outBase);
        this.copies = read();
        this.writable = !Files.isDirectory(this.dir) || Files.isWritable(this.dir);
        if (legacy && writable && !ctx.options.dryRun) {
            // the manifest of the earlier build becomes one under its own name, which no output marker has
            save();
        }
    }

    /** The copies that the manifest names, with their CATALINA_BASEs; it also tells whether it is the earlier one. */
    private Map<String, Set<String>> read() throws IOException {
        Map<String, Set<String>> out = new LinkedHashMap<>();
        List<String> lines = manifestLines(dir, MANIFEST);
        legacy = false;
        if (lines == null) {
            lines = manifestLines(dir, InstallUpgrader.MARKER);
            legacy = lines != null;
        }
        for (String line : lines == null ? List.<String>of() : lines) {
            int f = line.indexOf(FOR);
            if (line.startsWith(COPY) && f > 0) {
                out.computeIfAbsent(line.substring(COPY.length(), f), k -> new LinkedHashSet<>())
                        .add(line.substring(f + FOR.length()));
            }
        }
        return out;
    }

    /**
     * The lines of the manifest {@code name} in {@code dir} when it is a manifest of copies and names this very
     * directory (one copied from elsewhere says nothing about the copies here); null otherwise.
     */
    private static List<String> manifestLines(Path dir, String name) throws IOException {
        Path manifest = dir.resolve(name);
        if (!Files.isRegularFile(manifest, LinkOption.NOFOLLOW_LINKS) || Files.size(manifest) >= (1 << 20)) {
            return null;
        }
        List<String> lines = FileUtil.read(manifest).lines().collect(Collectors.toList());
        return !lines.isEmpty() && lines.get(0).equals(HEADER) && lines.contains("directory: " + identity(dir)) ? lines
                : null;
    }

    /**
     * Whether {@code dir} holds a manifest of copies, also one that an earlier build wrote or one copied from
     * elsewhere, so that it must not be taken for something else.
     */
    public static boolean isCopiesDirectory(Path dir) throws IOException {
        for (String name : new String[] {MANIFEST, InstallUpgrader.MARKER}) {
            Path manifest = dir.resolve(name);
            if (Files.isRegularFile(manifest, LinkOption.NOFOLLOW_LINKS) && Files.size(manifest) < (1 << 20)
                    && FileUtil.read(manifest).lines().findFirst().map(HEADER::equals).orElse(false)) {
                return true;
            }
        }
        return false;
    }

    /** Whether {@code dir} is a directory of copies that migrations use: its manifest names this very directory. */
    public static boolean managesCopies(Path dir) throws IOException {
        return Files.isDirectory(dir) && (manifestLines(dir, MANIFEST) != null
                || manifestLines(dir, InstallUpgrader.MARKER) != null);
    }

    /** The directory of copies that {@code p} lies in, or null. */
    public static Path directoryOf(Path p) throws IOException {
        for (Path d = FileUtil.real(p).getParent(); d != null; d = d.getParent()) {
            if (managesCopies(d)) {
                return d;
            }
        }
        return null;
    }

    /**
     * Writes the manifest with the copies as this run sees them, or removes it when there are none. The manifest as it
     * was comes back on rollback (the lock keeps other migrations from changing it meanwhile); that of an earlier
     * build goes the first time, so that only one of the two names this directory.
     */
    private void save() throws IOException {
        Path manifest = dir.resolve(MANIFEST);
        Path old = dir.resolve(InstallUpgrader.MARKER);
        if (!saved) {
            ctx.replacements.writing(manifest);
            if (legacy) {
                ctx.replacements.writing(old);
            }
            saved = true;
        }
        if (legacy) {
            Files.delete(old);
            legacy = false;
        }
        if (copies.isEmpty()) {
            // no copies recorded: as if there never was a manifest
            Files.deleteIfExists(manifest);
            return;
        }
        StringBuilder text = new StringBuilder(HEADER).append("\nmigrate --force replaces a copy only for that "
                + "CATALINA_BASE, as long as this file names this directory:\ndirectory: ").append(identity(dir))
                .append('\n');
        for (Map.Entry<String, Set<String>> e : copies.entrySet()) {
            for (String u : e.getValue()) {
                text.append(COPY).append(e.getKey()).append(FOR).append(u).append('\n');
            }
        }
        FileUtil.write(manifest, text.toString());
    }

    /**
     * Records that {@code user} uses the copy {@code rel}, or no longer does. A dry run changes only what it sees, so
     * that it decides the rest as the migration does.
     */
    private void record(String rel, String user, boolean add) throws IOException {
        Set<String> users = copies.computeIfAbsent(rel, k -> new LinkedHashSet<>());
        boolean changed = add ? users.add(user) : users.remove(user);
        if (users.isEmpty()) {
            copies.remove(rel);
        }
        if (changed && !ctx.options.dryRun) {
            save();
        }
    }

    /** A directory as the manifest names it: its real path (for one that does not exist yet, as it will be). */
    private static String identity(Path p) throws IOException {
        return FileUtil.real(p).toString();
    }

    private static Path normal(Path p) {
        return p.toAbsolutePath().normalize();
    }

    private String rel(Path dest) {
        return dir.relativize(normal(dest)).toString().replace('\\', '/');
    }

    /** The copy {@code rel} as the marker of an output lists it. */
    private String copyPath(String rel) throws IOException {
        return Paths.get(identity(dir)).resolve(rel).normalize().toString();
    }

    /** The CATALINA_BASEs that the manifest records for the copy {@code rel}. */
    private Set<String> users(String rel) {
        return copies.getOrDefault(rel, Set.of());
    }

    /**
     * Whether {@code user}, a CATALINA_BASE other than this one, may still use the copy {@code rel}: it does not only
     * when the marker of its output lists the copies it uses and this one is not among them. An output that is gone or
     * moved, or that an earlier build made, may still use it.
     */
    private boolean stillUses(String user, String rel) throws IOException {
        if (!recordedUses.containsKey(user)) {
            Set<String> uses;
            try {
                uses = InstallUpgrader.recordedUses(Paths.get(user));
            } catch (IOException | InvalidPathException e) {
                uses = null;
            }
            recordedUses.put(user, uses);
        }
        Set<String> uses = recordedUses.get(user);
        return uses == null || uses.contains(copyPath(rel));
    }

    /** The CATALINA_BASEs other than this one that may still use the copy {@code rel}. */
    private List<String> others(String rel) throws IOException {
        List<String> others = new ArrayList<>();
        for (String user : users(rel)) {
            if (!user.equals(base) && stillUses(user, rel)) {
                others.add(user);
            }
        }
        return others;
    }

    /**
     * {@code p} is the source of an application of this run: the old configuration uses it and the new one may keep
     * using it, so nothing replaces or removes it, nor writes a copy where it is.
     */
    void use(Path p) {
        inUse.add(normal(p));
    }

    private boolean inUse(Path p) {
        Path n = normal(p);
        return inUse.stream().anyMatch(u -> u.startsWith(n) || n.startsWith(u));
    }

    /**
     * Whether {@code dest} can take a copy: nothing the run uses is there, no other CATALINA_BASE may use what is
     * there, and it is empty, holds a copy of this run or one that migrate made for this CATALINA_BASE. Anything else
     * belongs to someone else and stays as it is.
     */
    boolean usable(Path dest) throws IOException {
        if (inUse(dest)) {
            return false;
        }
        if (placed.contains(normal(dest))) {
            return true;
        }
        String rel = rel(dest);
        return others(rel).isEmpty() && (!Files.exists(dest, LinkOption.NOFOLLOW_LINKS) || users(rel).contains(base));
    }

    /**
     * Before the copy at {@code dest} is written: an earlier copy is set aside (with --force), this CATALINA_BASE is
     * recorded in the manifest. A dry run checks the same and changes nothing.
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
        String rel = rel(dest);
        ctx.copiesInUse.add(copyPath(rel));
        if (ctx.options.dryRun) {
            record(rel, base, true);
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
        record(rel, base, true);
    }

    /**
     * The new configuration deploys {@code src} where it is: when that is a copy that migrate made here, this
     * CATALINA_BASE is recorded as one that uses it, so that the migrations that share the directory keep it.
     */
    void deploys(Path src) throws IOException {
        Path n = FileUtil.real(src);
        for (String rel : new ArrayList<>(copies.keySet())) {
            Path copy = FileUtil.real(dir.resolve(rel));
            if (n.startsWith(copy)) {
                deployed.add(rel);
                ctx.copiesInUse.add(copyPath(rel));
                if (!writable) {
                    ctx.add(Rules.APP_EXTERNAL.finding(Severity.WARNING).file(src.toString()).message("This user "
                            + "cannot write to " + dir + ", so its " + MANIFEST + " cannot record that this "
                            + "installation deploys the copy " + copy + ": a forced migration of "
                            + String.join(", ", users(rel)) + " may remove it. Run this migration as a user who may "
                            + "write there").build());
                    return;
                }
                record(rel, base, true);
                return;
            }
        }
    }

    /**
     * After the applications, with --force: this CATALINA_BASE gives up the copies here that it no longer uses, and
     * such a copy goes as well (set aside until the run succeeds) unless another CATALINA_BASE recorded for it may
     * still use it, or the old installation deploys from it. Copies that only other CATALINA_BASEs use are theirs. A
     * dry run plans the same.
     */
    void retire() throws IOException {
        if (!ctx.options.force || !writable) {
            return;
        }
        for (String rel : new ArrayList<>(copies.keySet())) {
            Path copy = dir.resolve(rel);
            if (!users(rel).contains(base) || placed.contains(normal(copy)) || deployed.contains(rel)) {
                continue;
            }
            List<String> others = others(rel);
            record(rel, base, false);
            if (!others.isEmpty()) {
                ctx.add(Rules.APP_EXTERNAL.finding(Severity.INFO).file(copy.toString()).message("Kept the copy " + copy
                        + ", which this installation no longer uses: " + String.join(", ", others) + " may still use "
                        + "it (" + MANIFEST + ")").build());
                continue;
            }
            // none of them uses it: their records go with it
            for (String user : new ArrayList<>(users(rel))) {
                record(rel, user, false);
            }
            if (inUse(copy) || !Files.exists(copy, LinkOption.NOFOLLOW_LINKS)) {
                // the old installation deploys from it: it stays for that one
                continue;
            }
            ctx.add(Rules.APP_EXTERNAL.finding(Severity.INFO).file(copy.toString()).fixed(true).message((ctx.options
                    .dryRun ? "Would remove" : "Removed") + " the copy " + copy + ", which no installation recorded in "
                    + MANIFEST + " uses any more").build());
            if (!ctx.options.dryRun) {
                Log.info("Removing %s: no installation uses it any more", copy);
                setAside(copy);
            }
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
