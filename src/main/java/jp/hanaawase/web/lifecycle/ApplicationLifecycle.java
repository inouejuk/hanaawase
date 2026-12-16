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
 * start observes B; prepareInternalUsage executes C; startInBackground is the managed Web entry.
 */
public final class ApplicationLifecycle implements AutoCloseable, ApplicationListener<ContextClosedEvent> {
    public enum State { NOT_STARTED, LOCK_UNAVAILABLE, AUTHORIZATION_REQUIRED, PREPARED_AWAITING_PERMISSION, PREPARATION_FAILED, STOPPING, CLOSED, CLOSE_UNCONFIRMED }
    public record BeforeCreation(boolean userAreaExists, boolean targetExists) { }
    private final Path home;
    private final String explicit;
    private final DatabasePreparation.CreationAuthority authority;
    private final boolean createRequested;
    private final DatabaseStartupDecision.Hooks inspectionHooks;
    private final DatabaseUsagePreparation.Hooks executionHooks;
    private volatile DatabaseStartupDecision startupDecision;
    private volatile DatabaseUsagePreparation usagePreparation;
    private LifecycleProcessLock lifecycle;
    private DatabaseProcessLock lock;
    private ValidatedDatabase database;
    private volatile State state = State.NOT_STARTED;
    private volatile DatabaseVerifier.Cause cause = DatabaseVerifier.Cause.NONE;
    private BeforeCreation before;
    private DatabasePreparation.Result preparation;
    private boolean unsafeClose;
    private volatile Throwable failure;
    private volatile boolean stopping;
    private int active;
    private boolean started, internalStarted;
    private Thread startupThread;
    private volatile boolean startupFinished, readinessFailed;
    private volatile DatabaseUsagePreparation.State observationPhase = DatabaseUsagePreparation.State.STARTING;

    /** Production creation authority is bound internally to the B decision and durable registry. */
    public ApplicationLifecycle(Path home, String explicit) { this(home, explicit, false, null); }
    public ApplicationLifecycle(Path home, String explicit, DatabasePreparation.CreationAuthority authority) {
        this(home, explicit, false, authority);
    }
    public ApplicationLifecycle(Path home, String explicit, boolean createRequested, DatabasePreparation.CreationAuthority authority) {
        this(home, explicit, createRequested, authority, new DatabaseStartupDecision.Hooks() { });
    }
    ApplicationLifecycle(Path home, String explicit, boolean createRequested, DatabasePreparation.CreationAuthority authority,
                         DatabaseStartupDecision.Hooks inspectionHooks) {
        this(home, explicit, createRequested, authority, inspectionHooks, new DatabaseUsagePreparation.Hooks() { });
    }
    ApplicationLifecycle(Path home, String explicit, boolean createRequested, DatabasePreparation.CreationAuthority authority,
                         DatabaseStartupDecision.Hooks inspectionHooks, DatabaseUsagePreparation.Hooks executionHooks) {
        this.home = home; this.explicit = explicit; this.createRequested = createRequested; this.authority = authority;
        this.inspectionHooks = inspectionHooks;
        this.executionHooks = executionHooks;
    }

    public void start() {
        synchronized (this) {
            if (started || stopping || state != State.NOT_STARTED) throw new IllegalStateException("Lifecycle cannot be restarted");
            started = true; active++;
        }
        try { observe(); }
        finally { synchronized (this) { if (stopping) state = State.STOPPING; active--; notifyAll(); } }
    }
    private void observe() {
        if (authority == null) {
            // B is observation only: candidates never invoke Preparation or save the registry.
            startupDecision = DatabaseStartupDecision.inspect(home, explicit, createRequested, new DatabaseStartupDecision.Hooks() {
                @Override public DatabaseUsageRegistry registry(LifecycleProcessLock life) throws IOException { return inspectionHooks.registry(life); }
                @Override public void beforeLock(Path target) throws Exception { inspectionHooks.beforeLock(target); }
                @Override public void afterLock(Path target) throws Exception { inspectionHooks.afterLock(target); }
                @Override public DatabaseVerifier.Result verify(LifecycleProcessLock life, DatabaseProcessLock db) throws Exception {
                    observationPhase = DatabaseUsagePreparation.State.VALIDATING;
                    return inspectionHooks.verify(life, db);
                }
                @Override public void afterVerification(Path target) throws Exception { inspectionHooks.afterVerification(target); }
            });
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
        // This explicit Java adapter is independent of the production registry authorization.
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
    public DatabaseStartupDecision startupDecision() { return startupDecision; }
    public DatabaseVerifier.Cause cause() { return cause; }
    public synchronized Throwable failure() { return failure; }
    public synchronized BeforeCreation beforeCreation() { return before; }
    public synchronized DatabasePreparation.Result preparation() { return preparation; }
    /**
     * One-shot production Java entry for C, separate from B observation and D's HTTP readiness.
     * No caller-supplied authority or configuration flag can bypass its durable authorization.
     * Poll internalUsageStatus without taking this object's execution/drain monitor.
     */
    public void prepareInternalUsage() { prepareInternalUsage(executionHooks); }
    void prepareInternalUsage(DatabaseUsagePreparation.Hooks hooks) {
        DatabaseUsagePreparation execution = null;
        boolean needsStart;
        synchronized (this) {
            if (stopping || internalStarted || authority != null) throw new IllegalStateException("Internal startup cannot be repeated or use a foreign authority");
            internalStarted = true; needsStart = !started;
            active++;
        }
        try {
            if (needsStart) start();
            synchronized (this) {
                if (stopping) return;
                if (startupDecision == null) throw new IllegalStateException("Startup observation is incomplete");
                execution = new DatabaseUsagePreparation(startupDecision, hooks);
                usagePreparation = execution;
                state = State.AUTHORIZATION_REQUIRED;
            }
            execution.execute();
        } catch (RuntimeException | Error problem) {
            failReadiness(problem); throw problem;
        }
        finally {
            synchronized (this) {
                if (execution != null) {
                    var result = execution.status();
                    if (execution.database() != null) database = execution.database();
                    preparation = result.preparation();
                    if (preparation != null) { cause = preparation.cause(); unsafeClose |= !preparation.connectionsClosed(); }
                    if (result.failure() != null) {
                        failure = result.failure(); unsafeClose |= ExistingDatabaseConnections.cleanupUnconfirmed(failure);
                    }
                    if (!stopping) state = result.internallyPrepared() ? State.PREPARED_AWAITING_PERMISSION : State.PREPARATION_FAILED;
                }
                startupFinished = true;
                active--; notifyAll();
            }
        }
    }
    /** Reserve the drain scope before starting the sole worker; HTTP listeners are already available. */
    public void startInBackground() {
        synchronized (this) {
            if (startupThread != null || started || stopping) return;
            active++;
            startupThread = new Thread(() -> {
                try { prepareInternalUsage(); }
                catch (RuntimeException | Error problem) { failReadiness(problem); }
                finally { synchronized (this) { active--; notifyAll(); } }
            }, "hanaawase-startup");
            try { startupThread.start(); }
            catch (RuntimeException | Error problem) { active--; failReadiness(problem); notifyAll(); throw problem; }
        }
    }
    /** No I/O and no execution monitor: safe to poll during B's verification or C's transaction. */
    public DatabaseUsagePreparation.State startupPhase() {
        if (readinessFailed || stopping || state == State.STOPPING || state == State.CLOSED || state == State.CLOSE_UNCONFIRMED)
            return DatabaseUsagePreparation.State.FAILED;
        var status = internalUsageStatus();
        if (status == null) return observationPhase;
        return status.state() == DatabaseUsagePreparation.State.READY && !startupFinished
                ? DatabaseUsagePreparation.State.VALIDATING : status.state();
    }
    /** Validate the original lock/proof/registry scope. Failure never writes a guessed persistent FAILED. */
    public void checkInternalUsage() throws IOException {
        try {
            if (!internalUsageReady()) throw new IOException("Internal database usage is unavailable");
            usagePreparation.checkReady();
        }
        catch (IOException | RuntimeException problem) { failReadiness(problem); throw problem; }
    }
    private synchronized void failReadiness(Throwable problem) {
        readinessFailed = true;
        unsafeClose |= ExistingDatabaseConnections.cleanupUnconfirmed(problem);
        if (failure == null) failure = problem;
        else if (failure != problem) failure.addSuppressed(problem);
        if (!stopping) state = State.PREPARATION_FAILED;
    }
    /** Only the explicitly approved lock path is exposed on a classified Lifecycle conflict. */
    public Path lifecycleLockPath() { var decision = startupDecision; return decision == null ? null : decision.lifecycleLockPath(); }
    /** Internal diagnostics only. Never serialize exceptions, raw paths or proofs directly to HTTP. */
    public DatabaseUsagePreparation.Status internalUsageStatus() {
        var execution = usagePreparation; return execution == null ? null : execution.status();
    }
    /** D must also check its business guard, recoveryRequired and the fixed proof at use time. */
    public synchronized boolean internalUsageReady() {
        if (!unsafeClose && database != null && database.isClosing() && database.cleanupFailure() != null) {
            unsafeClose = true; cause = DatabaseVerifier.Cause.CONNECTION_CLEANUP_UNCONFIRMED;
            failReadiness(database.cleanupFailure());
        }
        var result = internalUsageStatus();
        return result != null && result.internallyPrepared() && startupFinished && !readinessFailed && !stopping && !unsafeClose
                && state == State.PREPARED_AWAITING_PERMISSION && database != null && !database.isClosing();
    }
    public String displayMessage() {
        return switch (state) {
            case PREPARED_AWAITING_PERMISSION -> "保存データの検証は完了しました。利用の可否は起動画面で確認してください。";
            case AUTHORIZATION_REQUIRED -> "新規作成の正式な許可を確認できないため、保存データを作成していません。";
            case LOCK_UNAVAILABLE -> "起動に必要な排他資源または保存先を確保できません。先行処理と設定を確認してください。";
            case PREPARATION_FAILED, CLOSE_UNCONFIRMED -> "保存データの準備・検証を完了できませんでした。データを保全して停止しています。";
            case STOPPING, CLOSED -> "終了処理中、または終了済みです。";
            default -> "保存データの準備前です。";
        };
    }

    /** Resource scope beneath ReadinessGuard. Keep Coordinator through final result/draft reflection inside work. */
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
