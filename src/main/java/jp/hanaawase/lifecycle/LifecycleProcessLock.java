package jp.hanaawase.lifecycle;

import java.io.IOException;
import java.nio.file.Path;

/** Acquire BEFORE DB selection/registry access. Keep until web/command termination. */
public final class LifecycleProcessLock implements AutoCloseable {
    private final ProcessFileLock handle;
    private final Path home;
    private LifecycleProcessLock(ProcessFileLock handle, Path home) { this.handle = handle; this.home = home; }
    public static LifecycleProcessLock acquire(Path home) throws IOException {
        DatabasePaths.validateHome(home);
        Path canonical = home.toRealPath();
        return new LifecycleProcessLock(ProcessFileLock.acquire(canonical.resolve(".hanaawase-lifecycle.lock")), canonical);
    }
    /** Registry location belongs to this original lock scope, never a separately supplied home. */
    public Path home() throws IOException { checkHeld(); return home; }
    @Override public void close() throws IOException { handle.close(); }
    public void checkHeld() throws IOException {
        if (!handle.isHeld()) throw new IOException("Lifecycle process lock is no longer held");
    }
}
