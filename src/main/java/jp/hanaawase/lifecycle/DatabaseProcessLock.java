package jp.hanaawase.lifecycle;

import java.io.IOException;
import java.nio.file.*;

/** Acquire before all DB preparation/connections, after Lifecycle when applicable. */
public final class DatabaseProcessLock implements AutoCloseable {
    private final Path database;
    private final ProcessFileLock handle;
    private DatabaseProcessLock(Path database, ProcessFileLock handle) { this.database = database; this.handle = handle; }
    public static DatabaseProcessLock acquire(Path requested) throws IOException {
        Path database = DatabasePaths.database(requested.toString());
        Files.createDirectories(database.getParent());
        if (!DatabasePaths.database(database.toString()).equals(database)) throw new IOException("Database path changed");
        ProcessFileLock handle = ProcessFileLock.acquire(database.resolveSibling(database.getFileName() + ".lock"));
        try {
            if (!DatabasePaths.database(requested.toString()).equals(database)) throw new IOException("Database path changed");
            return new DatabaseProcessLock(database, handle);
        } catch (IOException | RuntimeException | Error failure) {
            try { handle.close(); } catch (IOException close) { failure.addSuppressed(close); }
            throw failure;
        }
    }
    public Path database() { return database; }
    public void checkHeld() throws IOException {
        if (!handle.isHeld()) throw new IOException("Database process lock is no longer held");
    }
    @Override public void close() throws IOException { handle.close(); }
}
