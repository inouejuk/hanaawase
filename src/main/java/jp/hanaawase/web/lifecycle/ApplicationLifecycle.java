package jp.hanaawase.web.lifecycle;

import java.io.IOException;
import java.nio.file.*;
import java.sql.SQLException;
import jp.hanaawase.lifecycle.*;
import jp.hanaawase.persistence.*;
import org.springframework.context.ApplicationListener;
import org.springframework.context.event.ContextClosedEvent;

/**
 * Process resource scope. Preparation is not permission to use the application.
 * STEP05-4-B supplies registry selection/decisions; C/D supply durable authorization and readiness.
 */
public final class ApplicationLifecycle implements AutoCloseable, ApplicationListener<ContextClosedEvent> {
    public enum State { NOT_STARTED, LOCK_UNAVAILABLE, AUTHORIZATION_REQUIRED, PREPARED_AWAITING_PERMISSION, PREPARATION_FAILED, STOPPING, CLOSED, CLOSE_UNCONFIRMED }
    public record BeforeCreation(boolean userAreaExists, boolean targetExists) { }
    private final Path home;
    private final String explicit;
    private final DatabasePreparation.CreationAuthority authority;
    private final boolean createRequested;
    private DatabaseStartupDecision startupDecision;
    private LifecycleProcessLock lifecycle;
    private DatabaseProcessLock lock;
    private ValidatedDatabase database;
    private volatile State state = State.NOT_STARTED;
    private volatile DatabaseVerifier.Cause cause = DatabaseVerifier.Cause.NONE;
    private BeforeCreation before;
    private DatabasePreparation.Result preparation;
    private boolean unsafeClose;
    private Throwable failure;
    private boolean stopping;
    private int active;

    /** Production uses no creation authority until STEP05-4-C supplies a trusted registry adapter. */
    public ApplicationLifecycle(Path home, String explicit) { this(home, explicit, false, null); }
    public ApplicationLifecycle(Path home, String explicit, DatabasePreparation.CreationAuthority authority) {
        this(home, explicit, false, authority);
    }
    public ApplicationLifecycle(Path home, String explicit, boolean createRequested, DatabasePreparation.CreationAuthority authority) {
        this.home = home; this.explicit = explicit; this.createRequested = createRequested; this.authority = authority;
    }

    public synchronized void start() {
        if (state != State.NOT_STARTED) throw new IllegalStateException("Lifecycle cannot be restarted");
        if (authority == null) {
            // B is observation only: candidates never invoke Preparation or save the registry.
            startupDecision = DatabaseStartupDecision.inspect(home, explicit, createRequested);
            lifecycle = startupDecision.lifecycleLock(); lock = startupDecision.databaseLock();
            database = startupDecision.validatedDatabase(); before = startupDecision.beforeCreation();
            failure = startupDecision.failure();
            var verification = startupDecision.verification();
            cause = verification != null ? verification.cause() : switch (startupDecision.reason()) {
                case INVALID_HOME, INVALID_PATH, INVALID_CONFIGURATION -> DatabaseVerifier.Cause.INVALID_PATH;
                case LIFECYCLE_CONFLICT, DATABASE_CONFLICT, LOCK_UNAVAILABLE -> DatabaseVerifier.Cause.LOCK_REQUIRED;
                case ACCESS_UNAVAILABLE -> DatabaseVerifier.Cause.ACCESS_UNAVAILABLE;
                case NONE -> DatabaseVerifier.Cause.NONE;
                default -> DatabaseVerifier.Cause.UNVERIFIABLE;
            };
            unsafeClose = cause == DatabaseVerifier.Cause.CONNECTION_CLEANUP_UNCONFIRMED
                    || ExistingDatabaseConnections.cleanupUnconfirmed(failure);
            if (lifecycle == null || startupDecision.stage() == DatabaseStartupDecision.Stage.DATABASE_LOCK
                    || startupDecision.stage() == DatabaseStartupDecision.Stage.PATH_SELECTION) state = State.LOCK_UNAVAILABLE;
            else if (startupDecision.reason() == DatabaseStartupDecision.Reason.NONE && database != null) state = State.PREPARED_AWAITING_PERMISSION;
            else if (startupDecision.category() == DatabaseStartupDecision.Category.FIRST_START
                    || startupDecision.category() == DatabaseStartupDecision.Category.EXPLICIT_DATABASE_MISSING) state = State.AUTHORIZATION_REQUIRED;
            else state = State.PREPARATION_FAILED;
            return;
        }
        // Preserve the explicit trusted STEP05-3 adapter used by existing preparation tests.
        // Production supplies no authority; C will connect its separate save/authorization contract.
        try {
            // Always before DB selection, directory creation, or any future registry access.
            lifecycle = LifecycleProcessLock.acquire(home);
            Path target = DatabasePaths.select(explicit, null, home);
            before = new BeforeCreation(exists(home.resolve(".hanaawase")), exists(target));
            // No authority and no existing parent: refuse without creating the user data area.
            // STEP05-4 will preserve this snapshot and make the final decision under both locks.
            if (!before.targetExists() && !Files.isDirectory(target.getParent()) && authority == null) {
                state = State.AUTHORIZATION_REQUIRED; return;
            }
            lock = DatabaseProcessLock.acquire(target);
            lifecycle.checkHeld(); lock.checkHeld();
            if (!DatabasePaths.database(target.toString()).equals(target)) throw new IOException("Database path changed");
            if (exists(target)) {
                var result = DatabaseResources.load().verifier().verify(lifecycle, lock);
                cause = result.cause();
                failure = result.failure();
                unsafeClose = cause == DatabaseVerifier.Cause.CONNECTION_CLEANUP_UNCONFIRMED;
                database = result.database();
                state = database == null ? State.PREPARATION_FAILED : State.PREPARED_AWAITING_PERMISSION;
            } else if (authority == null) state = State.AUTHORIZATION_REQUIRED;
            else {
                preparation = new DatabasePreparation(DatabaseResources.load()).create(lifecycle, lock, authority, java.util.UUID.randomUUID(), before);
                database = preparation.database(); cause = preparation.cause();
                failure = preparation.failure();
                unsafeClose = !preparation.connectionsClosed();
                state = database == null ? State.PREPARATION_FAILED : State.PREPARED_AWAITING_PERMISSION;
            }
        } catch (Exception failure) {
            this.failure = failure;
            unsafeClose |= ExistingDatabaseConnections.cleanupUnconfirmed(failure);
            // Retain any acquired process locks while S00 is displayed; no automatic retry.
            state = lifecycle == null || lock == null ? State.LOCK_UNAVAILABLE : State.PREPARATION_FAILED;
        }
    }

    public State state() { return state; }
    public synchronized DatabaseStartupDecision startupDecision() { return startupDecision; }
    public DatabaseVerifier.Cause cause() { return cause; }
    public synchronized Throwable failure() { return failure; }
    public synchronized BeforeCreation beforeCreation() { return before; }
    public synchronized DatabasePreparation.Result preparation() { return preparation; }
    public String displayMessage() {
        return switch (state) {
            case PREPARED_AWAITING_PERMISSION -> "保存データの検証は完了しました。正式な利用許可の確認機能は未実装です。";
            case AUTHORIZATION_REQUIRED -> "新規作成の正式な許可を確認できないため、保存データを作成していません。";
            case LOCK_UNAVAILABLE -> "起動に必要な排他資源または保存先を確保できません。先行処理と設定を確認してください。";
            case PREPARATION_FAILED, CLOSE_UNCONFIRMED -> "保存データの準備・検証を完了できませんでした。データを保全して停止しています。";
            case STOPPING, CLOSED -> "終了処理中、または終了済みです。";
            default -> "保存データの準備前です。";
        };
    }

    /** Trusted Java adapter only, after the future readiness guard. Keep the entire update callback and DB resources in this scope. */
    public <T> T withPreparedDatabase(DatabaseWork<T> work) throws Exception {
        synchronized (this) {
            if (stopping || state != State.PREPARED_AWAITING_PERMISSION || database == null || database.isClosing()) throw new IllegalStateException("Database scope unavailable");
            // No filesystem/JDBC work while admitting callers: UpdateCoordinator must reject followers immediately.
            // Connection/path use performs the evidence check inside the caller's operation.
            active++;
        }
        try { return work.run(database); }
        finally { synchronized (this) { active--; notifyAll(); } }
    }
    @FunctionalInterface public interface DatabaseWork<T> { T run(ValidatedDatabase database) throws Exception; }
    public synchronized void stopAdmission() { stopping = true; if (state != State.CLOSED) state = State.STOPPING; }
    @Override public void onApplicationEvent(ContextClosedEvent event) { stopAdmission(); }

    @Override public synchronized void close() throws IOException, SQLException {
        if (state == State.CLOSED || state == State.CLOSE_UNCONFIRMED) return;
        stopAdmission();
        boolean interrupted = false;
        while (active != 0) {
            try { wait(); } catch (InterruptedException interruption) { interrupted = true; }
        }
        try {
            if (unsafeClose) throw new SQLException("Preparation connection cleanup unconfirmed", failure);
            if (database != null) database.close();
            if (lock != null) lock.close();
            if (lifecycle != null) lifecycle.close();
            state = State.CLOSED;
        } catch (IOException | SQLException | RuntimeException failure) {
            if (ExistingDatabaseConnections.cleanupUnconfirmed(failure)) {
                unsafeClose = true; cause = DatabaseVerifier.Cause.CONNECTION_CLEANUP_UNCONFIRMED;
            }
            if (this.failure == null) this.failure = failure;
            else if (this.failure != failure && failure.getCause() != this.failure) this.failure.addSuppressed(failure);
            state = State.CLOSE_UNCONFIRMED;
            DatabasePreparation.retain(this); // OS releases on process termination, never unlock before connection cleanup.
            throw failure;
        } finally { if (interrupted) Thread.currentThread().interrupt(); }
    }
    private static boolean exists(Path path) throws IOException {
        try { Files.readAttributes(path, java.nio.file.attribute.BasicFileAttributes.class, LinkOption.NOFOLLOW_LINKS); return true; }
        catch (NoSuchFileException absent) { return false; }
    }
}
