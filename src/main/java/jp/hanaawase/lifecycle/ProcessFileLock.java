package jp.hanaawase.lifecycle;

import java.io.IOException;
import java.nio.channels.*;
import java.nio.file.*;

/** Non-waiting cooperative OS lock. Lock files are never truncated, replaced or deleted. */
final class ProcessFileLock implements AutoCloseable {
    private static final java.util.Set<Path> HELD = new java.util.HashSet<>();
    private final Path key;
    private final FileChannel channel;
    private final FileLock lock;
    private ProcessFileLock(Path key, FileChannel channel, FileLock lock) { this.key = key; this.channel = channel; this.lock = lock; }

    static ProcessFileLock acquire(Path path) throws IOException {
        Path key = DatabasePaths.realOrCandidate(path.toAbsolutePath().normalize());
        synchronized (HELD) {
            if (!HELD.add(key)) throw new IOException("Lock already held in this JVM: " + path);
        }
        FileChannel channel = null;
        FileLock lock = null;
        try {
            // Existing links were resolved above; never follow a replacement at open.
            if (Files.isSymbolicLink(key)) throw new IOException("Lock path changed: " + key);
            if (Files.exists(key, LinkOption.NOFOLLOW_LINKS)) DatabasePaths.requireSingleLink(key);
            channel = FileChannel.open(key, StandardOpenOption.CREATE, StandardOpenOption.WRITE, LinkOption.NOFOLLOW_LINKS);
            try { lock = channel.tryLock(); }
            catch (OverlappingFileLockException overlap) { throw new IOException("Lock already held: " + key, overlap); }
            if (lock == null) throw new IOException("Lock already held: " + key);
            DatabasePaths.requireSingleLink(key);
            return new ProcessFileLock(key, channel, lock);
        } catch (IOException | RuntimeException | Error failure) {
            if (lock != null) try { lock.release(); } catch (IOException release) { failure.addSuppressed(release); }
            if (channel != null) try { channel.close(); } catch (IOException close) { failure.addSuppressed(close); }
            // If close itself failed and the channel remains open, retain the reservation.
            if (channel == null || !channel.isOpen()) synchronized (HELD) { HELD.remove(key); }
            throw failure;
        }
    }

    @Override public synchronized void close() throws IOException {
        if (!channel.isOpen()) return;
        IOException failure = null;
        try { lock.release(); } catch (IOException release) { failure = release; }
        try { channel.close(); }
        catch (IOException close) { if (failure == null) failure = close; else failure.addSuppressed(close); }
        finally { if (!channel.isOpen()) synchronized (HELD) { HELD.remove(key); } }
        if (failure != null) throw failure;
    }

    synchronized boolean isHeld() { return channel.isOpen() && lock.isValid(); }
}
