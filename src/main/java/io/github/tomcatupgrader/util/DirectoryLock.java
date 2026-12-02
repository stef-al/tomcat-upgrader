package io.github.tomcatupgrader.util;

import java.io.IOException;
import java.nio.channels.FileChannel;
import java.nio.channels.FileLock;
import java.nio.channels.OverlappingFileLockException;
import java.nio.file.AccessDeniedException;
import java.nio.file.DirectoryNotEmptyException;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.NoSuchFileException;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.nio.file.attribute.BasicFileAttributes;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Objects;
import java.util.Set;

/**
 * The lock that a migration holds on a directory it changes, from its start to its commit or rollback, so that two
 * migrations that would change the same directory take turns: the second one stops at once instead of replacing or
 * rolling back what the first one does. The lock is a file in the directory, created for the run and deleted at its
 * end while it is still held.
 *
 * <p>The locks are those of the operating system (POSIX record locks on Linux and macOS): a process loses its lock when
 * it closes any other channel to the lock file, so this class never opens the file a second time, and it checks with
 * file attributes alone that the file it locked is still the one with that name.
 */
public final class DirectoryLock {

    /** What a name refers to when there is no file. */
    private static final Object MISSING = new Object();
    /** What an existing file is where the file system has no file keys (Windows). */
    private static final Object PRESENT = new Object();

    // A second channel in this JVM would drop its POSIX lock when closed, even after a failed tryLock.
    private static final Set<Path> held = new HashSet<>();

    private final Path file;
    private final List<Path> created;
    private final FileChannel channel;
    private final FileLock lock;

    private DirectoryLock(Path file, List<Path> created, FileChannel channel, FileLock lock) {
        this.file = file;
        this.created = created;
        this.channel = channel;
        this.lock = lock;
    }

    /**
     * Creates {@code dir} with its missing parents.
     *
     * @return the directories created, the deepest first
     */
    public static List<Path> createDirectories(Path dir) throws IOException {
        List<Path> created = new ArrayList<>();
        for (Path p = dir.toAbsolutePath().normalize(); p != null && !Files.exists(p, LinkOption.NOFOLLOW_LINKS);
                p = p.getParent()) {
            created.add(p);
        }
        Files.createDirectories(dir);
        return created;
    }

    /**
     * Takes the lock {@code name} of the directory {@code dir}.
     *
     * @param created the directories that the run created for this lock (see {@link #createDirectories}): they go
     *        again when nothing else is there
     * @throws IOException with the message {@code busy} when another migration holds it
     */
    public static synchronized DirectoryLock take(Path dir, String name, String busy, List<Path> created) throws IOException {
        Path file = dir.toRealPath().resolve(name);
        if (held.contains(file)) {
            throw new IOException(busy);
        }
        boolean taken = false;
        try {
            for (int attempt = 0; attempt < 5; attempt++) {
                FileChannel channel;
                try {
                    channel = FileChannel.open(file, StandardOpenOption.CREATE, StandardOpenOption.WRITE,
                            LinkOption.NOFOLLOW_LINKS);
                } catch (AccessDeniedException e) {
                    // the holder is deleting it (Windows), or a run of another user left it behind
                    throw new IOException(busy + " (if none runs, remove " + file + ", which you cannot write)", e);
                }
                boolean keep = false;
                try {
                    Object opened = key(file);
                    FileLock lock;
                    try {
                        lock = channel.tryLock();
                    } catch (OverlappingFileLockException e) {
                        lock = null;
                    }
                    if (lock == null) {
                        throw new IOException(busy);
                    }
                    // the holder deletes the file before it lets go: a lock on a file that has gone is no lock
                    if (opened != MISSING && Objects.equals(opened, key(file))) {
                        keep = true;
                        taken = true;
                        held.add(file);
                        return new DirectoryLock(file, created, channel, lock);
                    }
                } finally {
                    if (!keep) {
                        channel.close();
                    }
                }
            }
            throw new IOException(busy);
        } finally {
            if (!taken) {
                deleteIfEmpty(created);
            }
        }
    }

    /**
     * For a dry run: fails like {@link #take} when another migration holds the lock {@code name} of {@code dir}, and
     * holds nothing itself.
     */
    public static synchronized void probe(Path dir, String name, String busy) throws IOException {
        Path file = dir.resolve(name);
        if (!Files.isRegularFile(file, LinkOption.NOFOLLOW_LINKS)) {
            return;
        }
        if (held.contains(dir.toRealPath().resolve(name))) {
            throw new IOException(busy);
        }
        try (FileChannel channel = FileChannel.open(file, StandardOpenOption.READ, LinkOption.NOFOLLOW_LINKS)) {
            FileLock lock;
            try {
                lock = channel.tryLock(0, Long.MAX_VALUE, true);
            } catch (OverlappingFileLockException e) {
                lock = null;
            }
            if (lock == null) {
                throw new IOException(busy);
            }
            lock.release();
        } catch (NoSuchFileException e) {
            // its holder just let it go
        }
    }

    /**
     * Lets go of the lock: deletes the lock file first, while still holding it, and then the directories created for
     * the lock that nothing else is in (those of a run that failed).
     */
    public void release() throws IOException {
        synchronized (DirectoryLock.class) {
            try {
                Files.deleteIfExists(file);
            } finally {
                held.remove(file);
                try {
                    lock.release();
                } finally {
                    channel.close();
                }
            }
        }
        deleteIfEmpty(created);
    }

    /** Deletes the directories, the deepest first, as long as they are empty. */
    private static void deleteIfEmpty(List<Path> dirs) {
        for (Path dir : dirs) {
            try {
                Files.deleteIfExists(dir);
            } catch (DirectoryNotEmptyException e) {
                // something is there: it stays, and so do its parents
                return;
            } catch (IOException e) {
                Log.debug("Could not remove %s: %s", dir, e.getMessage());
                return;
            }
        }
    }

    /** What {@code file} names now, without opening it (which would let go of a lock held on it). */
    private static Object key(Path file) {
        try {
            Object key = Files.readAttributes(file, BasicFileAttributes.class, LinkOption.NOFOLLOW_LINKS).fileKey();
            return key != null ? key : PRESENT;
        } catch (IOException e) {
            return MISSING;
        }
    }
}
