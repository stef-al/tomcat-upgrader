package io.github.tomcatupgrader.util;

import java.io.IOException;
import java.nio.channels.Channels;
import java.nio.channels.FileChannel;
import java.nio.channels.FileLock;
import java.nio.channels.OverlappingFileLockException;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.nio.file.attribute.BasicFileAttributes;
import java.util.HashMap;
import java.util.Map;

/** Readers of a managed output share its existing ownership marker, including on read-only inputs. */
public final class MarkerLock {

    // Outside the marker contents so regular reads also work on systems with mandatory file locks.
    private static final long POSITION = 1L << 30;
    private static final Map<Object, MarkerLock> readers = new HashMap<>();

    private final FileChannel channel;
    private int count = 1;

    private MarkerLock(FileChannel channel) {
        this.channel = channel;
    }

    /** Hard links share an inode and therefore the same OS lock. */
    private static Object identity(Path file) throws IOException {
        Object key = Files.readAttributes(file, BasicFileAttributes.class).fileKey();
        return key != null ? key : file.toRealPath();
    }

    /** Hold a shared lock until the last migration in this process finishes reading. */
    public static synchronized Replacements.Step share(Path file, String busy) throws IOException {
        Object key = identity(file);
        MarkerLock existing = readers.get(key);
        if (existing == null) {
            FileChannel channel = FileChannel.open(file, StandardOpenOption.READ, LinkOption.NOFOLLOW_LINKS);
            try {
                lock(channel, true, busy);
                readers.put(key, new MarkerLock(channel));
            } catch (IOException | RuntimeException e) {
                channel.close();
                throw e;
            }
        } else {
            existing.count++;
        }
        return () -> release(key);
    }

    private static synchronized void release(Object key) throws IOException {
        MarkerLock reader = readers.get(key);
        if (--reader.count == 0) {
            readers.remove(key);
            reader.channel.close();
        }
    }

    /** The caller holds the writer's directory lock, which prevents another reader from starting after this check. */
    public static synchronized void requireNoReaders(Path file, String busy) throws IOException {
        Object key = identity(file);
        if (readers.containsKey(key)) {
            throw new IOException(busy);
        }
        try (FileChannel channel = FileChannel.open(file, StandardOpenOption.WRITE, LinkOption.NOFOLLOW_LINKS)) {
            lock(channel, false, busy).release();
        }
    }

    private static FileLock lock(FileChannel channel, boolean shared, String busy) throws IOException {
        try {
            FileLock lock = channel.tryLock(POSITION, 1, shared);
            if (lock != null) {
                return lock;
            }
        } catch (OverlappingFileLockException e) {
            throw new IOException(busy, e);
        }
        throw new IOException(busy);
    }

    /** On POSIX, closing a second descriptor for a locked inode can release this process's lock. */
    static synchronized byte[] read(Path file) throws IOException {
        MarkerLock reader = readers.get(identity(file));
        if (reader == null) {
            return Files.readAllBytes(file);
        }
        reader.channel.position(0);
        return Channels.newInputStream(reader.channel).readAllBytes();
    }
}
