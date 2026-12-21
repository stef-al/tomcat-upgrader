package io.github.tomcatupgrader.util;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.attribute.PosixFileAttributeView;
import java.nio.file.attribute.PosixFilePermissions;

/** A single output file. The previous result stays in place until the complete replacement is ready. */
public final class StagedFile implements AutoCloseable {

    private final Path output;
    private Path temporary;

    /** No file is created for a preview or a command that only reports its findings. */
    public StagedFile(Path output) {
        this.output = output;
    }

    public Path output() {
        return output;
    }

    /** Reject unusable destinations before a conversion starts, including during a preview. */
    public void check() throws IOException {
        if (output == null) {
            return;
        }
        if (Files.exists(output, LinkOption.NOFOLLOW_LINKS) && !Files.isRegularFile(output)) {
            throw new IOException("Expected a file as output: " + output);
        }
        FileUtil.requireDirectory(output.toAbsolutePath().getParent(), "Output parent");
    }

    /** Allocate a unique sibling so the final rename stays on the same file system. */
    public Path stage() throws IOException {
        if (temporary != null) {
            throw new IllegalStateException("Output already staged: " + output);
        }
        check();
        Path parent = Files.createDirectories(output.toAbsolutePath().getParent());
        if (Files.getFileAttributeView(parent, PosixFileAttributeView.class) != null) {
            // Use the ordinary file creation mode (subject to umask), so Tomcat can read deployed archives.
            var mode = Files.isRegularFile(output) ? Files.getPosixFilePermissions(output)
                    : PosixFilePermissions.fromString("rw-rw-rw-");
            temporary = Files.createTempFile(parent, ".tomcat-upgrader-", ".tmp",
                    PosixFilePermissions.asFileAttribute(mode));
        } else {
            temporary = Files.createTempFile(parent, ".tomcat-upgrader-", ".tmp");
        }
        return temporary;
    }

    public void publish() throws IOException {
        if (temporary == null) {
            return;
        }
        if (Files.isRegularFile(output) && Files.getFileAttributeView(output, PosixFileAttributeView.class) != null) {
            Files.setPosixFilePermissions(temporary, Files.getPosixFilePermissions(output));
        }
        Files.move(temporary, output, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
        temporary = null;
    }

    @Override
    public void close() throws IOException {
        if (temporary != null) {
            Files.deleteIfExists(temporary);
        }
    }
}
