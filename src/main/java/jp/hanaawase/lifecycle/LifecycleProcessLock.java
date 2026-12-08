package jp.hanaawase.lifecycle;

import java.io.IOException;
import java.nio.file.Path;

/** Acquire BEFORE DB selection/registry access. Keep until web/command termination. */
public final class LifecycleProcessLock implements AutoCloseable {
    private final ProcessFileLock handle;
    private LifecycleProcessLock(ProcessFileLock handle) { this.handle = handle; }
    public static LifecycleProcessLock acquire(Path home) throws IOException {
        DatabasePaths.validateHome(home);
        return new LifecycleProcessLock(ProcessFileLock.acquire(home.toRealPath().resolve(".hanaawase-lifecycle.lock")));
    }
    @Override public void close() throws IOException { handle.close(); }
    public void checkHeld() throws IOException {
        if (!handle.isHeld()) throw new IOException("Lifecycle process lock is no longer held");
    }
}
