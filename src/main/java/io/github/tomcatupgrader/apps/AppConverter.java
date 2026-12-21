package io.github.tomcatupgrader.apps;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Enumeration;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.logging.Level;
import java.util.logging.Logger;
import java.util.zip.CRC32;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;
import java.util.zip.ZipOutputStream;

import org.apache.tomcat.jakartaee.EESpecProfile;
import org.apache.tomcat.jakartaee.EESpecProfiles;
import org.apache.tomcat.jakartaee.Migration;

import io.github.tomcatupgrader.config.ServerXmlMigrator;
import io.github.tomcatupgrader.config.WebXmlMigrator;
import io.github.tomcatupgrader.core.MigrationContext;
import io.github.tomcatupgrader.util.FileUtil;
import io.github.tomcatupgrader.util.StagedFile;

/**
 * Converts applications and libraries from javax to jakarta with the Apache Tomcat migration tool for Jakarta EE,
 * then migrates the Tomcat-specific descriptors inside them (META-INF/context.xml, WEB-INF/web.xml).
 */
public final class AppConverter {

    private final MigrationContext ctx;

    /**
     * The javax-to-jakarta profiles the bundled migration tool offers, in lower case: tomcat and ee, and servlet in
     * migration tool releases that have it (JEE8 converts the other way and is left out).
     */
    public static String[] profiles() {
        List<String> names = new ArrayList<>();
        for (EESpecProfiles p : EESpecProfiles.values()) {
            if ("javax".equals(p.getSource())) {
                names.add(p.name().toLowerCase(Locale.ROOT));
            }
        }
        return names.toArray(new String[0]);
    }

    public AppConverter(MigrationContext ctx) {
        this.ctx = ctx;
        Logger.getLogger("org.apache.tomcat.jakartaee").setLevel(Level.WARNING);
    }

    /** Converts {@code source} (WAR, JAR or directory) to {@code dest}. Returns true if anything changed. */
    public boolean convert(Path source, Path dest) throws IOException {
        FileUtil.requireSeparatePaths(source, dest);
        // the migration tool writes into an existing directory as it finds it
        FileUtil.requireNoLinksInto(dest, List.of(source));
        Migration m = new Migration();
        m.setSource(source.toFile());
        m.setDestination(dest.toFile());
        m.setEESpecProfile(profile());
        if (dest.getParent() != null) {
            Files.createDirectories(dest.getParent());
        }
        m.execute();
        return m.hasConverted();
    }

    /** Where the migration tool writes when only its verdict counts: nothing is stored. */
    private static final java.io.File DISCARD = new java.io.File(FileUtil.isWindows() ? "NUL" : "/dev/null");

    /**
     * Whether {@link #convert} would change anything in {@code source}, decided by the migration tool itself with its
     * output discarded, so a dry run writes nothing. Files of a directory are run one by one, as the tool does.
     */
    public boolean wouldConvert(Path source) throws IOException {
        if (!Files.isDirectory(source)) {
            return discarded(source);
        }
        try (java.util.stream.Stream<Path> files = Files.walk(source, java.nio.file.FileVisitOption.FOLLOW_LINKS)) {
            for (Path f : (Iterable<Path>) files.filter(Files::isRegularFile)::iterator) {
                if (discarded(f)) {
                    return true;
                }
            }
        }
        return false;
    }

    private boolean discarded(Path file) throws IOException {
        Migration m = new Migration();
        m.setSource(file.toFile());
        m.setDestination(DISCARD);
        m.setEESpecProfile(profile());
        m.execute();
        return m.hasConverted();
    }

    /**
     * Applies Tomcat rules to the descriptors of a web application in place (directory or WAR). Returns the number of
     * files changed.
     */
    public int migrateDescriptors(Path app, String label) throws IOException {
        return descriptors(app, label, null, true);
    }

    /**
     * The dry-run counterpart of {@link #migrateDescriptors}: reports the changes it would make to the descriptors of
     * {@code app} and writes nothing. With {@code converted}, the descriptors are first converted to jakarta in memory
     * the way {@link #convert} converts them, so the plan matches what a migration reports.
     */
    public int planDescriptors(Path app, String label, boolean converted) throws IOException {
        return descriptors(app, label, converted ? profile() : null, false);
    }

    private int descriptors(Path app, String label, EESpecProfile convert, boolean write) throws IOException {
        Map<String, String> changed = new LinkedHashMap<>();
        if (Files.isDirectory(app)) {
            for (String name : new String[] {"META-INF/context.xml", "WEB-INF/web.xml"}) {
                Path file = app.resolve(name);
                if (Files.isRegularFile(file)) {
                    FileUtil.Text t = FileUtil.readText(file);
                    String in = convert == null ? t.content : convert.convert(t.content);
                    String out = descriptor(name, in, label);
                    if (!out.equals(in)) {
                        if (write) {
                            FileUtil.write(file, t, out);
                        }
                        changed.put(name, out);
                    }
                }
            }
            return changed.size();
        }
        try (ZipFile z = new ZipFile(app.toFile())) {
            for (String name : new String[] {"META-INF/context.xml", "WEB-INF/web.xml"}) {
                ZipEntry e = z.getEntry(name);
                if (e != null) {
                    String in = convert == null ? read(z, e) : convert.convert(read(z, e));
                    String out = descriptor(name, in, label);
                    if (!out.equals(in)) {
                        changed.put(name, out);
                    }
                }
            }
        }
        if (write && !changed.isEmpty()) {
            replaceEntries(app, changed);
        }
        return changed.size();
    }

    private String descriptor(String name, String text, String label) {
        return name.equals("WEB-INF/web.xml")
                ? new WebXmlMigrator(ctx).applyRules(text, label + "!/" + name, false)
                : new ServerXmlMigrator(ctx).migrate(text, label + "!/" + name, ServerXmlMigrator.Kind.CONTEXT);
    }

    /** The javax-to-jakarta profile chosen with --profile; TOMCAT when the bundled tool does not know it. */
    private EESpecProfiles profile() {
        try {
            return EESpecProfiles.valueOf(ctx.options.profile.toUpperCase(Locale.ROOT));
        } catch (IllegalArgumentException | NullPointerException e) {
            return EESpecProfiles.TOMCAT;
        }
    }

    private static String read(ZipFile z, ZipEntry e) throws IOException {
        try (InputStream in = z.getInputStream(e)) {
            return new String(in.readAllBytes(), StandardCharsets.UTF_8);
        }
    }

    /** Rewrites a zip replacing some entries, keeping order, methods (STORED stays STORED) and other entries. */
    public static void replaceEntries(Path zip, Map<String, String> replacements) throws IOException {
        Map<String, byte[]> bytes = new LinkedHashMap<>();
        for (Map.Entry<String, String> e : replacements.entrySet()) {
            bytes.put(e.getKey(), e.getValue().getBytes(StandardCharsets.UTF_8));
        }
        replaceEntryBytes(zip, bytes);
    }

    public static void replaceEntryBytes(Path zip, Map<String, byte[]> replacements) throws IOException {
        try (StagedFile output = new StagedFile(zip)) {
            rewrite(zip, output.stage(), replacements);
            output.publish();
        }
    }

    private static void rewrite(Path zip, Path tmp, Map<String, byte[]> replacements) throws IOException {
        try (ZipFile z = new ZipFile(zip.toFile()); OutputStream os = Files.newOutputStream(tmp);
                ZipOutputStream out = new ZipOutputStream(os)) {
            if (z.getComment() != null) {
                out.setComment(z.getComment());
            }
            Enumeration<? extends ZipEntry> en = z.entries();
            while (en.hasMoreElements()) {
                ZipEntry e = en.nextElement();
                writeEntry(z, e, out, e.getName(), replacements.get(e.getName()), e.getMethod() == ZipEntry.STORED);
            }
        }
    }

    /** Copy one archive entry, streaming unchanged content even when switching a nested jar to STORED. */
    public static void writeEntry(ZipFile archive, ZipEntry entry, ZipOutputStream result, String name,
            byte[] replacement, boolean stored) throws IOException {
        ZipEntry updated = new ZipEntry(name);
        updated.setTime(entry.getTime());
        updated.setComment(entry.getComment());
        if (stored) {
            updated.setMethod(ZipEntry.STORED);
            if (replacement == null) {
                updated.setCrc(entry.getCrc());
                updated.setSize(entry.getSize());
            } else {
                CRC32 crc = new CRC32();
                crc.update(replacement);
                updated.setCrc(crc.getValue());
                updated.setSize(replacement.length);
            }
        }
        result.putNextEntry(updated);
        if (replacement == null) {
            try (InputStream original = archive.getInputStream(entry)) {
                original.transferTo(result);
            }
        } else {
            result.write(replacement);
        }
        result.closeEntry();
    }
}
