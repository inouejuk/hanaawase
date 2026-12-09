package jp.hanaawase.web.lifecycle;

import java.io.IOException;
import java.nio.file.*;
import java.time.Instant;
import java.util.*;
import jp.hanaawase.lifecycle.*;
import jp.hanaawase.persistence.*;

/** One-shot internal startup execution. Persistent READY is never Web/business permission. */
public final class DatabaseUsagePreparation {
    // The five startup states from design 12.2; independent of registry and resource-scope states.
    public enum State { STARTING, INITIALIZING, VALIDATING, READY, FAILED }
    public record Status(State state, String stage, DatabasePreparation.Request request,
                         DatabaseUsageRegistry.Snapshot registry, DatabaseUsageRegistry.SaveResult startSave,
                         DatabasePreparation.Result preparation, DatabaseUsageRegistry.SaveResult successSave,
                         DatabaseUsageRegistry.SaveResult failedSave, Throwable failure) {
        public boolean internallyPrepared() { return state == State.READY; }
    }
    interface Hooks {
        default DatabasePreparation preparation() throws Exception { return new DatabasePreparation(DatabaseResources.load()); }
        default void boundary(Status status) throws Exception { }
    }
    private final DatabaseStartupDecision decision;
    private final Hooks hooks;
    private volatile Status status;
    private DatabaseUsageRegistry store;
    private DatabaseUsageRegistry.Snapshot expected;
    private DatabasePreparation.Request request;
    private DatabaseUsageRecord.Action action;
    private DatabaseUsageRecord lastWritten;
    private DatabaseUsageRegistry.SaveResult startSave, successSave, failedSave;
    private DatabasePreparation.Result preparation;
    private ValidatedDatabase database;
    private boolean authorized;
    private String stage = "DECISION";

    DatabaseUsagePreparation(DatabaseStartupDecision decision, Hooks hooks) {
        this.decision = Objects.requireNonNull(decision); this.hooks = Objects.requireNonNull(hooks);
        expected = decision.registry(); publish(State.STARTING, null);
    }
    public Status status() { return status; }
    ValidatedDatabase database() { return database; }
    void checkReady() throws IOException {
        if (!status.internallyPrepared() || successSave == null || successSave.outcome() != DatabaseUsageRegistry.Outcome.SAVED
                || expected == null || expected.record() == null || expected.record().state() != DatabaseUsageRecord.State.READY
                || !request.target().toString().equals(expected.record().currentDatabase()) || database == null || database.isClosing())
            throw new IOException("Startup success is unavailable");
        synchronized (decision.lifecycleLock()) { checkOwnedRecord(); database.check(); }
    }

    void execute() {
        try {
            if (decision.candidate() == DatabaseStartupDecision.Candidate.NONE)
                throw new IOException("Startup decision refused: " + decision.stage() + "/" + decision.reason(), decision.failure());
            synchronized (decision.lifecycleLock()) { executeLocked(); }
        } catch (Exception | Error failure) {
            String failedStage = stage;
            // Only this operation's durably established facts may be extended to FAILED.
            // Never write on a rejected B decision, lost ownership, or uncertain registry save.
            if (authorized) {
                try {
                    checkOwnedRecord();
                    failedSave = save(next(DatabaseUsageRecord.State.FAILED, failedStage + diagnostics(), describe(failure)));
                    if (failedSave.outcome() == DatabaseUsageRegistry.Outcome.SAVED) reload(DatabaseUsageRecord.State.FAILED);
                    else if (failedSave.failure() != null) failure.addSuppressed(failedSave.failure());
                } catch (Exception | Error recording) { if (recording != failure) failure.addSuppressed(recording); }
            }
            stage = failedStage; publish(State.FAILED, failure);
        }
    }
    private void executeLocked() throws Exception {
        decision.checkCurrent(decision.lifecycleLock(), decision.databaseLock(), decision.target());
        store = decision.registryStore();
        boolean creating = decision.candidate() == DatabaseStartupDecision.Candidate.AUTOMATIC_CREATION
                || decision.candidate() == DatabaseStartupDecision.Candidate.EXPLICIT_CREATION;
        UUID id = UUID.randomUUID();
        Path target = decision.target();
        request = new DatabasePreparation.Request(id, target, creating
                ? target.resolveSibling("." + target.getFileName() + "." + id + ".initializing.db") : null, decision.beforeCreation());
        action = creating ? DatabaseUsageRecord.Action.INITIALIZE : DatabaseUsageRecord.Action.REGISTER_EXISTING;
        if (creating) {
            stage = "AUTHORIZATION"; boundary(State.STARTING);
            preparation = hooks.preparation().create(decision.lifecycleLock(), decision.databaseLock(),
                    this::authorizeAndRecordStart, id, request.beforeCreation(), entered -> {
                        stage = entered.name();
                        boundary(entered == DatabasePreparation.Stage.AUTHORIZATION ? State.STARTING
                                : entered == DatabasePreparation.Stage.VALIDATION || entered == DatabasePreparation.Stage.PUBLISHED_VALIDATION
                                ? State.VALIDATING : State.INITIALIZING);
                    });
            stage = preparation.stage().name(); publish(State.INITIALIZING, null);
            if (preparation.outcome() != DatabasePreparation.Outcome.PREPARED || !preparation.connectionsClosed()
                    || !preparation.published() || preparation.database() == null || !request.equals(preparation.request()))
                throw new IOException("Database preparation failed: " + preparation.outcome() + "/" + preparation.stage() + "/" + preparation.cause(), preparation.failure());
            database = preparation.database();
        } else {
            stage = "EXISTING_VERIFICATION"; boundary(State.VALIDATING);
            // B already performed the complete read-only verification. Reuse that exact proof and lock scope.
            decision.checkCurrent(decision.lifecycleLock(), decision.databaseLock(), target);
            database = decision.validatedDatabase();
            if (database == null || !database.path().equals(target) || database.hasOpenConnections())
                throw new IOException("Existing database proof is unavailable");
            authorized = true;
        }
        stage = "SUCCESS_RECORD"; boundary(State.VALIDATING);
        if (creating) checkOwnedRecord();
        else decision.checkCurrent(decision.lifecycleLock(), decision.databaseLock(), target);
        database.check();
        successSave = save(next(DatabaseUsageRecord.State.READY, "COMPLETE" + diagnostics(), null));
        requireSaved(successSave);
        reload(DatabaseUsageRecord.State.READY);
        checkOwnedRecord(); database.check();
        stage = "COMPLETE"; publish(State.READY, null);
    }
    /** Bound to one B decision, original locks, exact request and its before-directory snapshot. */
    private void authorizeAndRecordStart(DatabasePreparation.Request supplied) throws Exception {
        if (authorized || request == null || !request.equals(supplied) || supplied.beforeCreation() == null
                || supplied.beforeCreation().targetExists() || supplied.temporary() == null)
            throw new IOException("Creation request does not match the startup decision");
        decision.checkCurrent(decision.lifecycleLock(), decision.databaseLock(), supplied.target());
        if (!DatabasePaths.database(supplied.temporary().toString()).equals(supplied.temporary()))
            throw new IOException("Temporary database path changed");
        try { Files.readAttributes(supplied.temporary(), java.nio.file.attribute.BasicFileAttributes.class, LinkOption.NOFOLLOW_LINKS); }
        catch (NoSuchFileException absent) {
            stage = "START_RECORD"; boundary(State.STARTING);
            // The boundary may wait in tests; recheck after it, immediately before saving.
            decision.checkCurrent(decision.lifecycleLock(), decision.databaseLock(), supplied.target());
            startSave = save(next(DatabaseUsageRecord.State.INITIALIZING, "START_RECORD", null));
            requireSaved(startSave);
            reload(DatabaseUsageRecord.State.INITIALIZING);
            authorized = true;
            stage = "START_RECORDED"; boundary(State.INITIALIZING);
            checkOwnedRecord();
            return;
        }
        throw new FileAlreadyExistsException(supplied.temporary().toString());
    }
    private void checkOwnedRecord() throws IOException {
        var life = decision.lifecycleLock(); var lock = decision.databaseLock();
        life.checkHeld(); lock.checkHeld();
        if (!lock.database().equals(request.target()) || !DatabasePaths.database(request.target().toString()).equals(request.target()))
            throw new IOException("Startup target changed");
        var latest = store.read();
        if (latest.kind() != expected.kind() || !Objects.equals(latest.record(), expected.record()) || !latest.evidence().equals(expected.evidence()))
            throw new IOException("Startup registry changed");
        // Before the first save existing adoption still owns the exact B snapshot.
        if (startSave == null && successSave == null) {
            decision.checkCurrent(life, lock, request.target()); return;
        }
        var record = latest.record();
        if (record == null || !request.operationId().equals(record.operationId())) throw new IOException("Startup operation changed");
        var event = record.history().getLast();
        if (event.action() != action || !event.targetDatabase().equals(request.target().toString())
                || !Objects.equals(event.temporaryDatabase(), request.temporary() == null ? null : request.temporary().toString()))
            throw new IOException("Startup operation facts changed");
    }
    private DatabaseUsageRecord next(DatabaseUsageRecord.State state, String eventStage, String reason) {
        var old = expected.record();
        var history = new ArrayList<>(old == null ? List.<DatabaseUsageRecord.Event>of() : old.history());
        history.add(new DatabaseUsageRecord.Event(request.operationId(), action, request.target().toString(),
                request.temporary() == null ? null : request.temporary().toString(), eventStage, reason, Instant.now(), null));
        var used = new ArrayList<>(old == null ? List.<String>of() : old.usedDatabases());
        String current = old == null ? null : old.currentDatabase();
        if (state == DatabaseUsageRecord.State.READY) {
            current = request.target().toString(); if (!used.contains(current)) used.add(current);
        }
        return new DatabaseUsageRecord(1, old == null ? 0 : Math.addExact(old.revision(), 1), state, current, used, request.operationId(), history);
    }
    private void reload(DatabaseUsageRecord.State state) throws IOException {
        var saved = store.read();
        if (saved.kind() != DatabaseUsageRegistry.Kind.PRESENT || saved.record() == null || saved.record().state() != state
                || !saved.record().operationId().equals(request.operationId())
                || !saved.record().equals(lastWritten)) {
            throw new IOException("Saved startup record could not be confirmed");
        }
        expected = saved;
    }
    private DatabaseUsageRegistry.SaveResult save(DatabaseUsageRecord record) {
        lastWritten = record;
        return store.save(expected, decision.databaseLock(), record);
    }
    private static void requireSaved(DatabaseUsageRegistry.SaveResult save) throws IOException {
        if (save.outcome() != DatabaseUsageRegistry.Outcome.SAVED) throw new IOException("Registry save failed: " + save.outcome(), save.failure());
    }
    private String diagnostics() {
        return preparation == null ? "" : ";publication=" + (preparation.outcome() == DatabasePreparation.Outcome.PUBLICATION_UNCONFIRMED
                ? "UNCONFIRMED" : preparation.published() ? "PUBLISHED" : "NOT_PUBLISHED") + ";connectionsClosed=" + preparation.connectionsClosed();
    }
    private static String describe(Throwable failure) {
        var details = new StringBuilder();
        var seen = Collections.newSetFromMap(new IdentityHashMap<Throwable, Boolean>());
        for (Throwable cause = failure; cause != null && seen.add(cause); cause = cause.getCause()) {
            if (!details.isEmpty()) details.append("; caused by ");
            details.append(cause.getClass().getName()).append(": ").append(cause.getMessage());
            for (Throwable suppressed : cause.getSuppressed())
                details.append("; suppressed ").append(suppressed.getClass().getName()).append(": ").append(suppressed.getMessage());
        }
        return details.toString();
    }
    private void publish(State state, Throwable failure) { status = new Status(state, stage, request, expected, startSave, preparation, successSave, failedSave, failure); }
    private void boundary(State state) throws Exception { publish(state, null); hooks.boundary(status); }
}
