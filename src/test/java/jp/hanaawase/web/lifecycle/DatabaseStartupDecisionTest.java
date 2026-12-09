package jp.hanaawase.web.lifecycle;

import java.io.*;
import java.nio.file.*;
import java.sql.DriverManager;
import java.time.Instant;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicInteger;
import jp.hanaawase.lifecycle.*;
import jp.hanaawase.persistence.*;
import org.junit.jupiter.api.*;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import static jp.hanaawase.web.lifecycle.DatabaseStartupDecision.*;
import static jp.hanaawase.web.lifecycle.DatabaseUsageRecord.*;
import static org.assertj.core.api.Assertions.*;

/** Independent B decisions; every DB/home/temp belongs to this test run. */
class DatabaseStartupDecisionTest {
    Path root, home, db, preserved;
    byte[] preservedBytes;
    java.nio.file.attribute.FileTime preservedTime;
    final List<DatabaseStartupDecision> decisions = new ArrayList<>();

    @BeforeEach void setup() throws Exception {
        Path parent = Path.of("build/phase2-verification/step05-4-B/startup").toAbsolutePath();
        Files.createDirectories(parent); root = Files.createTempDirectory(parent, "run-");
        home = Files.createDirectory(root.resolve("home")); db = root.resolve("selected/existing.db");
        preserved = root.resolve("preserved/saved.db"); initialize(preserved);
        new GameService(preserved).registerPlayer("preserved");
        preservedBytes = Files.readAllBytes(preserved); preservedTime = Files.getLastModifiedTime(preserved);
    }
    @AfterEach void close() throws Exception {
        for (var decision : decisions.reversed()) {
            if (decision.validatedDatabase() != null) decision.validatedDatabase().close();
            if (decision.databaseLock() != null) decision.databaseLock().close();
            if (decision.lifecycleLock() != null) decision.lifecycleLock().close();
        }
        assertThat(Files.readAllBytes(preserved)).isEqualTo(preservedBytes);
        assertThat(Files.getLastModifiedTime(preserved)).isEqualTo(preservedTime);
        for (String suffix : List.of("-journal", "-wal", "-shm")) assertThat(Files.exists(Path.of(preserved + suffix))).isFalse();
    }
    void initialize(Path path) throws Exception { Files.createDirectories(path.getParent()); SqliteDatabase.initialize(path, Path.of(".")); }
    Path registryPath() { return home.resolve(".hanaawase/config/database-state.json"); }
    void record(DatabaseUsageRecord record) throws Exception {
        Files.createDirectories(registryPath().getParent()); Files.write(registryPath(), RegistryCodec.encode(record));
    }
    Event event(Path target, String failure) {
        return new Event(UUID.randomUUID(), Action.REGISTER_EXISTING, target.toString(), null, "OBSERVED", failure, Instant.now(), null);
    }
    DatabaseUsageRecord ready(Path path) {
        Event event = event(path, null);
        return new DatabaseUsageRecord(1, 0, State.READY, path.toString(), List.of(path.toString()), event.operationId(), List.of(event));
    }
    DatabaseStartupDecision inspect(String explicit, boolean create) { return inspect(home, explicit, create, new Hooks() { }); }
    DatabaseStartupDecision inspect(Path selectedHome, String explicit, boolean create, Hooks hooks) {
        var decision = DatabaseStartupDecision.inspect(selectedHome, explicit, create, hooks); decisions.add(decision); return decision;
    }
    void current(DatabaseStartupDecision decision) throws Exception {
        decision.checkCurrent(decision.lifecycleLock(), decision.databaseLock(), decision.target());
    }

    @Test void completelyFreshEnvironmentIsOnlyAnAutomaticCandidateAndDoesNotSaveOrPrepare() throws Exception {
        var result = inspect(null, false);
        assertThat(result.category()).isEqualTo(Category.FIRST_START);
        assertThat(result.candidate()).isEqualTo(Candidate.AUTOMATIC_CREATION);
        assertThat(result.reason()).isEqualTo(Reason.NONE);
        assertThat(result.beforeCreation()).isEqualTo(new ApplicationLifecycle.BeforeCreation(false, false));
        assertThat(result.target()).isEqualTo(home.resolve(".hanaawase/data/hanaawase.db"));
        assertThat(result.verification()).isNull(); current(result);
        assertThat(Files.exists(result.target())).isFalse(); assertThat(Files.exists(registryPath())).isFalse();
        try (var files = Files.walk(home)) { assertThat(files.noneMatch(path -> path.toString().contains(".initializing.db"))).isTrue(); }
        assertThatThrownBy(() -> LifecycleProcessLock.acquire(home)).isInstanceOf(ProcessLockConflictException.class);
        assertThatThrownBy(() -> DatabaseProcessLock.acquire(result.target())).isInstanceOf(ProcessLockConflictException.class);
    }
    @Test void explicitUnusedRecordCanConfirmNoPriorUsageWithoutTreatingTheDirectoryAsNew() throws Exception {
        record(DatabaseUsageRecord.unused()); byte[] before = Files.readAllBytes(registryPath());
        var result = inspect(null, false);
        assertThat(result.beforeCreation().userAreaExists()).isTrue();
        assertThat(result.category()).isEqualTo(Category.FIRST_START); current(result);
        assertThat(Files.readAllBytes(registryPath())).isEqualTo(before);
    }
    @ParameterizedTest @ValueSource(booleans = {false, true})
    void manualMissingPathNeedsExplicitCreationAndStillCreatesNoDatabase(boolean create) throws Exception {
        var result = inspect(db.toString(), create);
        assertThat(result.category()).isEqualTo(Category.EXPLICIT_DATABASE_MISSING);
        assertThat(result.candidate()).isEqualTo(create ? Candidate.EXPLICIT_CREATION : Candidate.NONE);
        assertThat(result.reason()).isEqualTo(create ? Reason.NONE : Reason.CREATION_NOT_REQUESTED);
        assertThat(Files.exists(db)).isFalse(); assertThat(Files.exists(registryPath())).isFalse();
        if (create) current(result);
    }
    @ParameterizedTest @ValueSource(strings = {"no-path", "relative"})
    void creationFlagWithoutExplicitAbsolutePathIsInvalidConfiguration(String kind) {
        var result = inspect(kind.equals("no-path") ? null : "relative/unused.db", true);
        assertThat(result.reason()).isEqualTo(Reason.INVALID_CONFIGURATION);
        assertThat(result.candidate()).isEqualTo(Candidate.NONE); assertThat(result.databaseLock()).isNull();
        assertThat(Files.exists(home.resolve(".hanaawase"))).isFalse();
    }
    @ParameterizedTest @ValueSource(booleans = {false, true})
    void validExistingDatabaseIsVerifiedWithOrWithoutRegistryAndNeverReinitialized(boolean managed) throws Exception {
        initialize(db); if (managed) record(ready(db));
        byte[] before = Files.readAllBytes(db); var time = Files.getLastModifiedTime(db);
        var result = inspect(managed ? null : db.toString(), false);
        assertThat(result.category()).isEqualTo(Category.EXISTING_DATABASE);
        assertThat(result.candidate()).isEqualTo(managed ? Candidate.EXISTING_USE : Candidate.EXISTING_REGISTRATION);
        assertThat(result.verification().verdict()).isEqualTo(DatabaseVerifier.Verdict.VALID); current(result);
        assertThat(Files.readAllBytes(db)).isEqualTo(before); assertThat(Files.getLastModifiedTime(db)).isEqualTo(time);
        assertThat(Files.exists(registryPath())).isEqualTo(managed);
    }
    @Test void unmanagedValidDatabaseWithBackupRemainsAnExistingRegistrationCandidate() throws Exception {
        initialize(db); Files.copy(db, db.resolveSibling("saved-backup.bak"));
        var result = inspect(db.toString(), false);
        assertThat(result.category()).isEqualTo(Category.EXISTING_DATABASE);
        assertThat(result.candidate()).isEqualTo(Candidate.EXISTING_REGISTRATION);
    }
    @Test void creationFlagDoesNotAuthorizeAnExistingDatabase() throws Exception {
        initialize(db); byte[] before = Files.readAllBytes(db);
        var result = inspect(db.toString(), true);
        assertThat(result.category()).isEqualTo(Category.EXISTING_DATABASE);
        assertThat(result.reason()).isEqualTo(Reason.EXISTING_CREATION_TARGET);
        assertThat(result.candidate()).isEqualTo(Candidate.NONE); assertThat(Files.readAllBytes(db)).isEqualTo(before);
    }
    @ParameterizedTest @ValueSource(booleans = {false, true})
    void usedMissingDatabaseCannotBeFilledEvenWithExplicitCreation(boolean explicit) throws Exception {
        record(ready(db)); Path fallback = home.resolve(".hanaawase/data/hanaawase.db"); initialize(fallback);
        byte[] before = Files.readAllBytes(registryPath());
        var result = inspect(explicit ? db.toString() : null, explicit);
        assertThat(result.target()).isEqualTo(db); assertThat(result.category()).isEqualTo(Category.USED_DATABASE_MISSING);
        assertThat(result.candidate()).isEqualTo(Candidate.NONE); assertThat(result.reason()).isEqualTo(Reason.USED_DATABASE_MISSING);
        assertThat(Files.exists(db)).isFalse(); assertThat(Files.readAllBytes(registryPath())).isEqualTo(before);
    }
    @Test void explicitSelectionWinsOverRegisteredAndDefaultWithoutChangingCurrentRecord() throws Exception {
        initialize(db); record(ready(preserved));
        Path fallback = home.resolve(".hanaawase/data/hanaawase.db"); initialize(fallback);
        byte[] before = Files.readAllBytes(registryPath());
        var result = inspect(db.toString(), false);
        assertThat(result.selection()).isEqualTo(Selection.EXPLICIT); assertThat(result.target()).isEqualTo(db);
        assertThat(result.candidate()).isEqualTo(Candidate.EXISTING_REGISTRATION);
        assertThat(Files.readAllBytes(registryPath())).isEqualTo(before);
    }
    @Test void knownReadyHistoryAllowsOnlyExplicitUnusedOtherPathAsCreationCandidate() throws Exception {
        record(ready(preserved)); byte[] before = Files.readAllBytes(registryPath());
        var result = inspect(db.toString(), true);
        assertThat(result.candidate()).isEqualTo(Candidate.EXPLICIT_CREATION); current(result);
        assertThat(result.registry().record().currentDatabase()).isEqualTo(preserved.toString());
        assertThat(Files.readAllBytes(registryPath())).isEqualTo(before);
    }
    @ParameterizedTest @ValueSource(strings = {"blank", "directory"})
    void badExplicitPathNeverFallsBackAndHasTypedCause(String kind) throws Exception {
        record(ready(preserved));
        var result = inspect(kind.equals("blank") ? "" : home.toString(), false);
        assertThat(result.stage()).isEqualTo(Stage.PATH_SELECTION);
        assertThat(result.reason()).isEqualTo(kind.equals("blank") ? Reason.INVALID_CONFIGURATION : Reason.INVALID_PATH);
        assertThat(result.databaseLock()).isNull(); assertThat(result.target()).isNull();
    }
    @ParameterizedTest @ValueSource(strings = {"INITIALIZING", "FAILED"})
    void incompleteRegistryCannotBeBypassedByAnotherPathOrFlag(String state) throws Exception {
        var event = event(preserved, state.equals("FAILED") ? "retained failure" : null);
        record(new DatabaseUsageRecord(1, 0, State.valueOf(state), null, List.of(), event.operationId(), List.of(event)));
        byte[] before = Files.readAllBytes(registryPath());
        var result = inspect(db.toString(), true);
        assertThat(result.reason()).isEqualTo(Reason.INCOMPLETE_OPERATION); assertThat(result.databaseLock()).isNull();
        assertThat(Files.readAllBytes(registryPath())).isEqualTo(before); assertThat(Files.exists(db)).isFalse();
    }
    @ParameterizedTest @ValueSource(strings = {"empty", "corrupt", "version", "missing-history", "pending", "done"})
    void abnormalOrMissingRegistryWithSaveEvidenceIsNeverUnused(String kind) throws Exception {
        Files.createDirectories(registryPath().getParent());
        switch (kind) {
            case "empty" -> Files.writeString(registryPath(), "");
            case "corrupt" -> Files.writeString(registryPath(), "{");
            case "version" -> Files.writeString(registryPath(), new String(RegistryCodec.encode(DatabaseUsageRecord.unused()), java.nio.charset.StandardCharsets.UTF_8).replace("\"formatVersion\" : 1", "\"formatVersion\" : 2"));
            case "missing-history" -> Files.writeString(registryPath(), "{\"formatVersion\":1}");
            default -> Files.writeString(registryPath().resolveSibling("database-state.json.saved." + kind), "preserved facts");
        }
        var before = tree(home);
        var result = inspect(db.toString(), true);
        assertThat(result.registry().kind()).isNotIn(DatabaseUsageRegistry.Kind.MISSING, DatabaseUsageRegistry.Kind.PRESENT);
        assertThat(result.candidate()).isEqualTo(Candidate.NONE); assertThat(result.category()).isNull();
        assertThat(tree(home)).containsAllEntriesOf(before);
    }
    @Test void inaccessibleRegistryHasItsOwnReadKindAndNeverBecomesMissing() throws Exception {
        record(DatabaseUsageRecord.unused()); byte[] before = Files.readAllBytes(registryPath());
        var result = inspect(home, db.toString(), true, new Hooks() {
            @Override public DatabaseUsageRegistry registry(LifecycleProcessLock life) throws IOException {
                return new DatabaseUsageRegistry(life, new DatabaseUsageRegistry.IO() {
                    @Override public byte[] read(Path path) throws IOException { throw new AccessDeniedException(path.toString()); }
                });
            }
        });
        assertThat(result.registry().kind()).isEqualTo(DatabaseUsageRegistry.Kind.ACCESS_UNAVAILABLE);
        assertThat(result.reason()).isEqualTo(Reason.REGISTRY_UNAVAILABLE); assertThat(result.databaseLock()).isNull();
        assertThat(Files.readAllBytes(registryPath())).isEqualTo(before);
    }
    @ParameterizedTest @ValueSource(strings = {"directory", "temporary", "backup", "other-db"})
    void missingRegistryAndResidualFactsDoNotProveFirstUse(String kind) throws Exception {
        if (kind.equals("directory")) Files.createDirectories(home.resolve(".hanaawase"));
        else {
            Files.createDirectories(db.getParent());
            Files.writeString(db.resolveSibling(kind.equals("temporary") ? "old.initializing.db" : kind.equals("backup") ? "old-backup.bak" : "old.db"), "retained");
        }
        var result = inspect(kind.equals("directory") ? null : db.toString(), !kind.equals("directory"));
        assertThat(result.candidate()).isEqualTo(Candidate.NONE);
        assertThat(result.reason()).isEqualTo(kind.equals("temporary") ? Reason.INCOMPLETE_OPERATION : Reason.HISTORY_UNKNOWN);
        assertThat(Files.exists(result.target())).isFalse(); assertThat(Files.exists(registryPath())).isFalse();
    }
    @ParameterizedTest @ValueSource(strings = {"bytes", "version0", "version2", "version99", "schema", "master", "journal"})
    void databaseClassificationKeepsInvalidSeparateFromUnverifiable(String kind) throws Exception {
        initialize(db);
        if (kind.equals("bytes")) Files.writeString(db, "not SQLite");
        else if (kind.equals("journal")) Files.writeString(Path.of(db + "-wal"), "unverifiable journal");
        else try (var connection = DriverManager.getConnection("jdbc:sqlite:" + db); var sql = connection.createStatement()) {
            sql.execute(kind.startsWith("version") ? "PRAGMA user_version=" + kind.substring(7)
                    : kind.equals("schema") ? "CREATE TABLE extra(value TEXT)" : "UPDATE cards SET name='different' WHERE card_id=1");
        }
        var before = tree(db.getParent()); var result = inspect(db.toString(), false);
        assertThat(result.candidate()).isEqualTo(Candidate.NONE);
        assertThat(result.verification().verdict()).isEqualTo(kind.equals("journal") ? DatabaseVerifier.Verdict.UNVERIFIABLE : DatabaseVerifier.Verdict.INVALID);
        assertThat(result.category()).isEqualTo(kind.equals("journal") ? null : kind.equals("bytes") ? Category.CORRUPT_DATABASE : Category.UNSUPPORTED_DATABASE);
        assertThat(tree(db.getParent())).containsAllEntriesOf(before);
    }
    @ParameterizedTest @ValueSource(booleans = {false, true})
    void sameSchemaCauseIsNotEnoughToCallUnverifiableDatabaseCorrupt(boolean invalid) throws Exception {
        initialize(db);
        var result = inspect(home, db.toString(), false, new Hooks() {
            @Override public DatabaseVerifier.Result verify(LifecycleProcessLock life, DatabaseProcessLock lock) {
                return new DatabaseVerifier.Result(invalid ? DatabaseVerifier.Verdict.INVALID : DatabaseVerifier.Verdict.UNVERIFIABLE,
                        DatabaseVerifier.Cause.SCHEMA_MISMATCH, null);
            }
        });
        assertThat(result.category()).isEqualTo(invalid ? Category.UNSUPPORTED_DATABASE : null);
        assertThat(result.reason()).isEqualTo(invalid ? Reason.DATABASE_INVALID : Reason.DATABASE_UNVERIFIABLE);
    }
    @ParameterizedTest @ValueSource(strings = {"target-before", "directory-before", "registry-before", "target-after", "registry-after", "backup-after", "validation-after"})
    void factsChangedAroundLockOrVerificationStopWithoutWriting(String kind) throws Exception {
        boolean existing = kind.equals("validation-after") || kind.equals("registry-after");
        if (existing) initialize(db);
        if (kind.equals("registry-after")) record(ready(db));
        AtomicInteger calls = new AtomicInteger();
        var result = inspect(home, kind.equals("directory-before") ? null : db.toString(), !existing && !kind.equals("directory-before"), new Hooks() {
            @Override public void beforeLock(Path path) throws Exception {
                if (kind.equals("target-before")) initialize(path);
                if (kind.equals("directory-before")) Files.createDirectories(home.resolve(".hanaawase"));
                if (kind.equals("registry-before")) record(DatabaseUsageRecord.unused());
            }
            @Override public void afterLock(Path path) throws Exception {
                if (kind.equals("target-after")) initialize(path);
                if (kind.equals("registry-after")) Files.writeString(registryPath(), Files.readString(registryPath()) + " ");
                if (kind.equals("backup-after")) Files.writeString(path.resolveSibling("late-backup.bak"), "retained");
            }
            @Override public DatabaseVerifier.Result verify(LifecycleProcessLock life, DatabaseProcessLock lock) throws Exception {
                calls.incrementAndGet(); return Hooks.super.verify(life, lock);
            }
            @Override public void afterVerification(Path path) throws Exception {
                if (kind.equals("validation-after")) Files.write(path, new byte[]{1, 2, 3});
            }
        });
        assertThat(result.reason()).isEqualTo(Reason.STATE_CHANGED); assertThat(result.candidate()).isEqualTo(Candidate.NONE);
        assertThat(calls).hasValue(kind.equals("validation-after") ? 1 : 0);
    }
    @Test void decisionCannotBeReusedForAnotherPathOrNewLockScopeOrAfterEvidenceChanges() throws Exception {
        var result = inspect(db.toString(), true); current(result);
        assertThatThrownBy(() -> result.checkCurrent(result.lifecycleLock(), result.databaseLock(), preserved)).isInstanceOf(IOException.class);
        result.databaseLock().close();
        try (var replacement = DatabaseProcessLock.acquire(db)) {
            assertThatThrownBy(() -> result.checkCurrent(result.lifecycleLock(), replacement, db)).isInstanceOf(IOException.class);
        }
        assertThatThrownBy(() -> current(result)).isInstanceOf(IOException.class);
    }
    @Test void decisionRechecksEvidenceAndOriginalLifecycleAtHandoff() throws Exception {
        initialize(db); var result = inspect(db.toString(), false); current(result);
        record(ready(db));
        assertThatThrownBy(() -> current(result)).isInstanceOf(IOException.class);
        result.lifecycleLock().close();
        assertThatThrownBy(() -> current(result)).isInstanceOf(IOException.class);
    }
    @ParameterizedTest @ValueSource(strings = {"lifecycle", "database"})
    void separateJvmConflictRetainsTypedStageAndNeverWritesRegistry(String kind) throws Exception {
        initialize(db);
        Path temp = Files.createDirectory(root.resolve("child-tmp")); Path log = root.resolve("child.log");
        Process child = new ProcessBuilder(Path.of(System.getProperty("java.home"), "bin/java").toString(), "-Duser.home=" + home,
                "-Djava.io.tmpdir=" + temp, "-Dorg.sqlite.tmpdir=" + temp, "-cp", System.getProperty("java.class.path"), Worker.class.getName(), db.toString())
                .redirectErrorStream(true).redirectOutput(log.toFile()).start();
        try {
            long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(30);
            while (!Files.exists(log) || !Files.readString(log).contains("DECISION_HELD")) {
                if (!child.isAlive() || System.nanoTime() > deadline) throw new AssertionError(Files.exists(log) ? Files.readString(log) : "no child output");
                Thread.sleep(20);
            }
            Path selectedHome = kind.equals("lifecycle") ? home : Files.createDirectory(root.resolve("other-home"));
            var result = inspect(selectedHome, db.toString(), false, new Hooks() { });
            assertThat(result.reason()).isEqualTo(kind.equals("lifecycle") ? Reason.LIFECYCLE_CONFLICT : Reason.DATABASE_CONFLICT);
            assertThat(result.stage()).isEqualTo(kind.equals("lifecycle") ? Stage.LIFECYCLE_LOCK : Stage.DATABASE_LOCK);
            assertThat(result.databaseLock()).isNull(); assertThat(Files.exists(registryPath())).isFalse();
        } finally {
            child.outputWriter().write("exit\n"); child.outputWriter().flush();
            if (!child.waitFor(30, TimeUnit.SECONDS)) { child.destroyForcibly(); child.waitFor(); }
        }
        assertThat(child.exitValue()).isZero();
    }
    @Test void applicationRetainsS53R03DiagnosticsAndProductionCreatesNothing() throws Exception {
        try (var invalid = new ApplicationLifecycle(home, "")) {
            invalid.start(); assertThat(invalid.startupDecision().reason()).isEqualTo(Reason.INVALID_CONFIGURATION);
            assertThat(invalid.cause()).isEqualTo(DatabaseVerifier.Cause.INVALID_PATH);
        }
        try (var owner = LifecycleProcessLock.acquire(home); var conflict = new ApplicationLifecycle(home, db.toString())) {
            conflict.start(); assertThat(conflict.startupDecision().reason()).isEqualTo(Reason.LIFECYCLE_CONFLICT);
            assertThat(conflict.cause()).isEqualTo(DatabaseVerifier.Cause.LOCK_REQUIRED);
            owner.checkHeld();
        }
        try (var fresh = new ApplicationLifecycle(home, db.toString(), true, null)) {
            fresh.start(); assertThat(fresh.startupDecision().candidate()).isEqualTo(Candidate.EXPLICIT_CREATION);
            assertThat(fresh.preparation()).isNull(); assertThat(Files.exists(db)).isFalse(); assertThat(Files.exists(registryPath())).isFalse();
        }
    }
    @Test void cleanupUnconfirmedStopsWithoutForcingItIntoSixDatabaseCategories() throws Exception {
        initialize(db);
        var result = inspect(home, db.toString(), false, new Hooks() {
            @Override public DatabaseVerifier.Result verify(LifecycleProcessLock life, DatabaseProcessLock lock) {
                return new DatabaseVerifier.Result(DatabaseVerifier.Verdict.UNVERIFIABLE, DatabaseVerifier.Cause.CONNECTION_CLEANUP_UNCONFIRMED, null,
                        new java.sql.SQLException("injected close status", "CONNECTION_CLEANUP_UNCONFIRMED"));
            }
        });
        assertThat(result.reason()).isEqualTo(Reason.DATABASE_UNVERIFIABLE); assertThat(result.category()).isNull();
        assertThat(result.verification().cause()).isEqualTo(DatabaseVerifier.Cause.CONNECTION_CLEANUP_UNCONFIRMED);
        assertThat(result.failure()).isSameAs(result.verification().failure());
        assertThat(result.failure().getMessage()).contains("injected close status");
        result.lifecycleLock().checkHeld(); result.databaseLock().checkHeld();
    }
    @Test void oldOperationTargetCannotBeRecreatedEvenWhenAbsentFromUsedDatabaseList() throws Exception {
        var failed = event(db, "old unpublished failure"); var complete = event(preserved, null);
        record(new DatabaseUsageRecord(1, 1, State.READY, preserved.toString(), List.of(preserved.toString()),
                complete.operationId(), List.of(failed, complete)));
        var result = inspect(db.toString(), true);
        assertThat(result.category()).isEqualTo(Category.USED_DATABASE_MISSING);
        assertThat(result.candidate()).isEqualTo(Candidate.NONE); assertThat(Files.exists(db)).isFalse();
    }
    @ParameterizedTest @ValueSource(strings = {"used", "unreadable"})
    void unusedRecordCannotEraseContradictoryOrUnknownPreviousSaveFacts(String kind) throws Exception {
        record(DatabaseUsageRecord.unused());
        Path previous = registryPath().resolveSibling("database-state.json.old.previous");
        Files.write(previous, kind.equals("used") ? RegistryCodec.encode(ready(preserved)) : new byte[]{1, 2, 3});
        var result = inspect(null, false);
        assertThat(result.reason()).isEqualTo(Reason.HISTORY_UNKNOWN); assertThat(result.candidate()).isEqualTo(Candidate.NONE);
    }
    @Test void emptyExistingAreaCannotBeBypassedByExplicitNewPath() throws Exception {
        Files.createDirectories(home.resolve(".hanaawase"));
        var result = inspect(db.toString(), true);
        assertThat(result.reason()).isEqualTo(Reason.HISTORY_UNKNOWN); assertThat(result.candidate()).isEqualTo(Candidate.NONE);
    }
    @Test void lockFilesystemFailureIsDistinctFromObservedContention() throws Exception {
        Files.createDirectory(home.resolve(".hanaawase-lifecycle.lock"));
        var result = inspect(db.toString(), false);
        assertThat(result.stage()).isEqualTo(Stage.LIFECYCLE_LOCK);
        assertThat(result.reason()).isIn(Reason.LOCK_UNAVAILABLE, Reason.ACCESS_UNAVAILABLE);
        assertThat(result.lifecycleLock()).isNull(); assertThat(result.registry()).isNull();
    }
    @Test void validSqliteWithCorruptedSavedDataIsClassifiedByVerifierCause() throws Exception {
        initialize(db); var service = new GameService(db);
        for (String name : List.of("A", "B", "C")) service.registerPlayer(name);
        service.startGame(3, List.of(1L, 2L, 3L));
        service.saveRound(jp.hanaawase.io.RoundJsonReader.read(Path.of("examples/round-1.json")), false);
        try (var connection = DriverManager.getConnection("jdbc:sqlite:" + db); var statement = connection.createStatement()) {
            statement.executeUpdate("UPDATE round_results SET round_score=round_score+1 WHERE player_id=1");
        }
        byte[] before = Files.readAllBytes(db); var result = inspect(db.toString(), false);
        assertThat(result.category()).isEqualTo(Category.CORRUPT_DATABASE);
        assertThat(result.verification().cause()).isEqualTo(DatabaseVerifier.Cause.LOGICAL_INCONSISTENCY);
        assertThat(Files.readAllBytes(db)).isEqualTo(before);
    }
    @ParameterizedTest @ValueSource(strings = {"null", "blank", "missing", "file"})
    void invalidHomeStopsBeforeAnyLifecycleAcquisition(String kind) {
        Path requested = switch (kind) { case "null" -> null; case "blank" -> Path.of(""); case "missing" -> root.resolve("missing-home"); default -> preserved; };
        var result = inspect(requested, db.toString(), false, new Hooks() { });
        assertThat(result.stage()).isEqualTo(Stage.HOME); assertThat(result.reason()).isEqualTo(Reason.INVALID_HOME);
        assertThat(result.lifecycleLock()).isNull(); assertThat(result.registry()).isNull();
    }
    @Test void aLaterStartupDoesNotTreatUnrecordedLockDirectoryAsTheOriginalFreshEnvironment() throws Exception {
        var first = inspect(null, false); assertThat(first.candidate()).isEqualTo(Candidate.AUTOMATIC_CREATION);
        first.databaseLock().close(); first.lifecycleLock().close();
        var second = inspect(null, false);
        assertThat(second.beforeCreation().userAreaExists()).isTrue();
        assertThat(second.reason()).isEqualTo(Reason.HISTORY_UNKNOWN); assertThat(second.candidate()).isEqualTo(Candidate.NONE);
    }
    @Test void databaseLockFilesystemFailureRetainsOnlyItsOwnedLifecycleLock() throws Exception {
        Files.createDirectories(db.getParent()); Files.createDirectory(Path.of(db + ".lock"));
        var result = inspect(db.toString(), false);
        assertThat(result.stage()).isEqualTo(Stage.DATABASE_LOCK);
        assertThat(result.reason()).isIn(Reason.LOCK_UNAVAILABLE, Reason.ACCESS_UNAVAILABLE);
        assertThat(result.databaseLock()).isNull(); result.lifecycleLock().checkHeld();
        assertThat(Files.exists(registryPath())).isFalse(); assertThat(Files.exists(db)).isFalse();
    }
    @Test void residualTemporaryLockWithoutTemporaryDatabaseIsNotAnInterruptedDatabase() throws Exception {
        Path managed = home.resolve(".hanaawase/data/hanaawase.db"); initialize(managed); record(ready(managed));
        Files.writeString(managed.resolveSibling("old.initializing.db.lock"), "");
        var result = inspect(null, false);
        assertThat(result.category()).isEqualTo(Category.EXISTING_DATABASE);
        assertThat(result.candidate()).isEqualTo(Candidate.EXISTING_USE); current(result);
    }
    @ParameterizedTest @ValueSource(strings = {"none", "backup", "evidence", "past"})
    void recordedExternalEvidenceParticipatesInRecheckWithoutRewritingPastPaths(String kind) throws Exception {
        initialize(db);
        Path archive = Files.createDirectory(root.resolve("external-archive"));
        Path past = archive.resolve("source.db"), backupPath = archive.resolve("saved-backup.db"), proof = archive.resolve("checks.txt");
        Files.copy(db, past); Files.copy(db, backupPath); Files.writeString(proof, "original evidence");
        Instant at = Instant.parse("2026-12-09T00:00:00Z");
        var backup = new Backup(backupPath.toString(), at, past.toString(), 1, "validated fixture", null);
        var recovery = new Recovery(past.toString(), null, at, at, "REGISTERED", backup, List.of(proof.toString()));
        var event = new Event(UUID.randomUUID(), Action.REGISTER_RESTORED, db.toString(), null, "COMPLETE", null, at, recovery);
        record(new DatabaseUsageRecord(1, 0, State.READY, db.toString(), List.of(past.toString(), db.toString()), event.operationId(), List.of(event)));
        byte[] dbBefore = Files.readAllBytes(db), registryBefore = Files.readAllBytes(registryPath());
        var result = inspect(home, null, false, new Hooks() {
            @Override public void afterLock(Path target) throws Exception {
                if (!kind.equals("none")) Files.writeString(kind.equals("backup") ? backupPath : kind.equals("evidence") ? proof : past, "changed externally");
            }
        });
        assertThat(result.reason()).isEqualTo(kind.equals("none") ? Reason.NONE : Reason.STATE_CHANGED);
        assertThat(result.evidence()).contains(past, backupPath, proof);
        if (kind.equals("none")) { assertThat(result.candidate()).isEqualTo(Candidate.EXISTING_USE); current(result); }
        else assertThat(result.candidate()).isEqualTo(Candidate.NONE);
        assertThat(Files.readAllBytes(db)).isEqualTo(dbBefore); assertThat(Files.readAllBytes(registryPath())).isEqualTo(registryBefore);
    }
    static Map<Path, String> tree(Path directory) throws Exception {
        var result = new TreeMap<Path, String>();
        if (Files.exists(directory)) try (var files = Files.walk(directory)) {
            for (Path path : files.filter(Files::isRegularFile).filter(path -> !path.toString().endsWith(".lock")).toList())
                result.put(path, HexFormat.of().formatHex(java.security.MessageDigest.getInstance("SHA-256").digest(Files.readAllBytes(path))));
        }
        return result;
    }
    public static class Worker {
        public static void main(String[] args) throws Exception {
            try (var app = new ApplicationLifecycle(Path.of(System.getProperty("user.home")), args[0])) {
                app.start();
                if (app.startupDecision().candidate() != Candidate.EXISTING_REGISTRATION) throw new AssertionError(app.startupDecision().reason());
                System.out.println("DECISION_HELD"); System.out.flush(); System.in.read();
            }
        }
    }
}
