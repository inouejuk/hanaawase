package jp.hanaawase.web.lifecycle;

import java.io.*;
import java.lang.reflect.*;
import java.nio.file.*;
import java.sql.*;
import java.util.*;
import java.util.concurrent.*;
import jp.hanaawase.lifecycle.*;
import jp.hanaawase.persistence.*;
import org.junit.jupiter.api.*;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import static org.assertj.core.api.Assertions.*;

/** C uses the production authority and real registry, always in a dedicated home/DB. */
class DatabaseUsagePreparationTest {
    Path root, home, db;
    @BeforeEach void setup() throws Exception {
        Path parent = Path.of("build/phase2-verification/step05-4-C/internal").toAbsolutePath();
        Files.createDirectories(parent); root = Files.createTempDirectory(parent, "run-");
        home = Files.createDirectory(root.resolve("home")); db = root.resolve("指定 空白.db");
    }
    Path registry() { return home.resolve(".hanaawase/config/database-state.json"); }
    ApplicationLifecycle lifecycle(String explicit, boolean create, DatabaseUsageRegistry.IO io) {
        return new ApplicationLifecycle(home, explicit, create, null, new DatabaseStartupDecision.Hooks() {
            @Override public DatabaseUsageRegistry registry(LifecycleProcessLock life) throws IOException { return new DatabaseUsageRegistry(life, io); }
        });
    }
    void ready(ApplicationLifecycle life) {
        assertThat(life.internalUsageStatus().failure()).isNull();
        assertThat(life.internalUsageStatus().state()).isEqualTo(DatabaseUsagePreparation.State.READY);
        assertThat(life.internalUsageStatus().successSave().outcome()).isEqualTo(DatabaseUsageRegistry.Outcome.SAVED);
        assertThat(life.state()).isEqualTo(ApplicationLifecycle.State.PREPARED_AWAITING_PERMISSION);
        assertThat(life.internalUsageReady()).isTrue();
        assertThatThrownBy(life::prepareInternalUsage).isInstanceOf(IllegalStateException.class);
    }
    @Test void trueFirstStartDurablyRecordsBeforeCreateAndOnlyCompletesAfterSuccessSave() throws Exception {
        List<String> stages = new ArrayList<>();
        try (var life = new ApplicationLifecycle(home, null)) {
            life.prepareInternalUsage(new DatabaseUsagePreparation.Hooks() {
                @Override public void boundary(DatabaseUsagePreparation.Status status) throws Exception {
                    stages.add(status.stage());
                    if (status.stage().equals("START_RECORDED")) {
                        var record = RegistryCodec.decode(Files.readAllBytes(registry()));
                        assertThat(record.state()).isEqualTo(DatabaseUsageRecord.State.INITIALIZING);
                        assertThat(record.operationId()).isEqualTo(status.request().operationId());
                        assertThat(record.currentDatabase()).isNull();
                        assertThat(record.history().getLast().temporaryDatabase()).isEqualTo(status.request().temporary().toString());
                        assertThat(Files.exists(status.request().target())).isFalse();
                        assertThat(Files.exists(status.request().temporary())).isFalse();
                        assertThatThrownBy(() -> life.withPreparedDatabase(p -> null)).isInstanceOf(IllegalStateException.class);
                    }
                    if (status.stage().equals("SUCCESS_RECORD")) {
                        assertThat(status.internallyPrepared()).isFalse();
                        assertThat(status.preparation().published()).isTrue();
                        assertThat(status.preparation().connectionsClosed()).isTrue();
                    }
                }
            });
            ready(life);
            assertThat(stages).containsSubsequence("START_RECORD", "START_RECORDED", "TEMPORARY_FILE", "INITIALIZATION", "VALIDATION", "PUBLICATION", "PUBLISHED_VALIDATION", "SUCCESS_RECORD");
            var result = life.internalUsageStatus();
            assertThat(result.request().beforeCreation()).isEqualTo(new ApplicationLifecycle.BeforeCreation(false, false));
            assertThat(result.registry().record().usedDatabases()).containsExactly(result.request().target().toString());
            assertThat(result.registry().record().history()).hasSize(2);
            life.withPreparedDatabase(proof -> { try (var c = proof.open(false); var s = c.createStatement(); var r = s.executeQuery("SELECT count(*), sum(points) FROM cards")) {
                r.next(); assertThat(r.getInt(1)).isEqualTo(48); assertThat(r.getInt(2)).isEqualTo(264);
            } return null; });
        }
    }
    @Test void explicitCreationAndRestartReuseTheSavedDatabaseWithoutReinitializing() throws Exception {
        try (var life = new ApplicationLifecycle(home, db.toString(), true, null)) { life.prepareInternalUsage(); ready(life); }
        var service = new GameService(db);
        for (String name : List.of("保存 A", "B", "C")) service.registerPlayer(name);
        service.startGame(3, List.of(1L, 2L, 3L));
        service.saveRound(jp.hanaawase.io.RoundJsonReader.read(Path.of("examples/round-1.json")), false);
        byte[] before = Files.readAllBytes(db); var modified = Files.getLastModifiedTime(db);
        var record = RegistryCodec.decode(Files.readAllBytes(registry()));
        try (var life = new ApplicationLifecycle(home, null)) {
            life.prepareInternalUsage(new DatabaseUsagePreparation.Hooks() {
                @Override public DatabasePreparation preparation() { throw new AssertionError("must reuse existing proof"); }
            }); ready(life);
            assertThat(life.internalUsageStatus().preparation()).isNull();
            assertThat(life.internalUsageStatus().registry().record().history()).startsWith(record.history().toArray(DatabaseUsageRecord.Event[]::new)).hasSize(3);
            assertThat(life.startupDecision().candidate()).isEqualTo(DatabaseStartupDecision.Candidate.EXISTING_USE);
        }
        assertThat(Files.readAllBytes(db)).isEqualTo(before); assertThat(Files.getLastModifiedTime(db)).isEqualTo(modified);
    }
    @Test void normalUnregisteredVersionOneDatabaseIsRegisteredOnlyAfterFullVerification() throws Exception {
        SqliteDatabase.initialize(db, Path.of(".")); new GameService(db).registerPlayer("unregistered");
        byte[] before = Files.readAllBytes(db);
        try (var life = new ApplicationLifecycle(home, db.toString())) {
            life.start(); var proof = life.startupDecision().validatedDatabase();
            life.prepareInternalUsage(); ready(life);
            ValidatedDatabase reused = life.withPreparedDatabase(p -> p);
            assertThat(reused).isSameAs(proof);
            assertThat(life.internalUsageStatus().registry().record().history().getFirst().action()).isEqualTo(DatabaseUsageRecord.Action.REGISTER_EXISTING);
            assertThat(life.internalUsageStatus().startSave()).isNull();
        }
        assertThat(Files.readAllBytes(db)).isEqualTo(before);
    }
    @ParameterizedTest @ValueSource(strings = {"area", "corruptRegistry", "initializing", "failed", "used", "version0", "corruptDB", "unrequested", "noPathFlag", "existingFlag", "invalidPath"})
    void refusedDecisionsNeverCreateOrRewritePersistentFailure(String kind) throws Exception {
        String explicit = db.toString(); boolean create = true;
        if (kind.equals("area")) { Files.createDirectories(home.resolve(".hanaawase")); explicit = null; create = false; }
        if (kind.equals("corruptRegistry")) { Files.createDirectories(registry().getParent()); Files.writeString(registry(), "broken"); }
        if (Set.of("initializing", "failed", "used").contains(kind)) {
            var id = UUID.randomUUID();
            var state = kind.equals("initializing") ? DatabaseUsageRecord.State.INITIALIZING : kind.equals("failed") ? DatabaseUsageRecord.State.FAILED : DatabaseUsageRecord.State.READY;
            var event = new DatabaseUsageRecord.Event(id, DatabaseUsageRecord.Action.INITIALIZE, db.toString(), null, "OLD", kind.equals("failed") ? "old failure" : null, java.time.Instant.now(), null);
            var old = new DatabaseUsageRecord(1, 0, state, kind.equals("used") ? db.toString() : null, kind.equals("used") ? List.of(db.toString()) : List.of(), id, List.of(event));
            Files.createDirectories(registry().getParent()); Files.write(registry(), RegistryCodec.encode(old));
        }
        if (kind.equals("version0") || kind.equals("existingFlag")) {
            SqliteDatabase.initialize(db, Path.of("."));
            if (kind.equals("version0")) new SqliteDatabase(db).transaction(true, c -> { try (var s = c.createStatement()) { s.execute("PRAGMA user_version=0"); } return null; });
        }
        if (kind.equals("corruptDB")) Files.writeString(db, "preserve corrupt database");
        if (kind.equals("unrequested")) create = false;
        if (kind.equals("noPathFlag")) explicit = null;
        if (kind.equals("invalidPath")) explicit = "";
        byte[] recordBefore = Files.exists(registry()) ? Files.readAllBytes(registry()) : null;
        byte[] dbBefore = Files.exists(db) ? Files.readAllBytes(db) : null;
        try (var life = new ApplicationLifecycle(home, explicit, create, null)) {
            life.prepareInternalUsage(new DatabaseUsagePreparation.Hooks() {
                @Override public DatabasePreparation preparation() { throw new AssertionError("refused decisions must not prepare"); }
            });
            var status = life.internalUsageStatus();
            assertThat(status.state()).isEqualTo(DatabaseUsagePreparation.State.FAILED);
            assertThat(status.preparation()).isNull(); assertThat(status.startSave()).isNull(); assertThat(status.failedSave()).isNull();
            assertThat(life.internalUsageReady()).isFalse();
        }
        assertThat(Files.exists(registry())).isEqualTo(recordBefore != null);
        if (recordBefore != null) assertThat(Files.readAllBytes(registry())).isEqualTo(recordBefore);
        assertThat(Files.exists(db)).isEqualTo(dbBefore != null);
        if (dbBefore != null) assertThat(Files.readAllBytes(db)).isEqualTo(dbBefore);
    }
    @ParameterizedTest @ValueSource(booleans = {false, true})
    void changingCurrentDatabasePreservesOldHistoryAndOnlySwitchesAfterSavedSuccess(boolean fail) throws Exception {
        Path previous = root.resolve("previous.db"); SqliteDatabase.initialize(previous, Path.of("."));
        new GameService(previous).registerPlayer("preserved"); byte[] bytes = Files.readAllBytes(previous);
        try (var first = new ApplicationLifecycle(home, previous.toString())) { first.prepareInternalUsage(); ready(first); }
        var old = RegistryCodec.decode(Files.readAllBytes(registry()));
        try (var next = lifecycle(db.toString(), true, new RegistryFault(fail ? "success-write" : "none"))) {
            next.prepareInternalUsage(new DatabaseUsagePreparation.Hooks() {
                @Override public void boundary(DatabaseUsagePreparation.Status status) {
                    if (status.stage().equals("START_RECORDED")) assertThat(status.registry().record().currentDatabase()).isEqualTo(previous.toString());
                }
            });
            var recorded = RegistryCodec.decode(Files.readAllBytes(registry()));
            assertThat(recorded.history()).startsWith(old.history().toArray(DatabaseUsageRecord.Event[]::new));
            assertThat(recorded.currentDatabase()).isEqualTo(fail ? previous.toString() : db.toString());
            if (!fail) { ready(next); assertThat(recorded.usedDatabases()).containsExactly(previous.toString(), db.toString()); }
            else assertThat(next.internalUsageReady()).isFalse();
        }
        assertThat(Files.readAllBytes(previous)).isEqualTo(bytes);
    }
    @Test void internalPreparationDoesNotClearCoordinatorRecoveryRequired() throws Exception {
        var coordinator = new jp.hanaawase.web.application.UpdateCoordinator(java.time.Clock.systemUTC());
        var owner = jp.hanaawase.web.application.UpdateCoordinator.caller(new org.springframework.mock.web.MockHttpSession());
        coordinator.start(owner);
        assertThatThrownBy(() -> coordinator.prepare(owner, preparation -> { throw new IllegalStateException("uncertain previous operation"); })).isInstanceOf(IllegalStateException.class);
        assertThat(coordinator.view(owner).recoveryRequired()).isTrue();
        try (var life = new ApplicationLifecycle(home, null)) { life.prepareInternalUsage(); ready(life); }
        assertThat(coordinator.view(owner).recoveryRequired()).isTrue();
        assertThatThrownBy(() -> coordinator.start(owner)).isInstanceOf(jp.hanaawase.web.application.UpdateRejectedException.class);
    }
    @ParameterizedTest @ValueSource(strings = {"start-write", "start-move", "success-write", "success-move", "success-done"})
    void registryFailuresNeverGrantInternalReadinessAndPreservePublishedDatabase(String fault) throws Exception {
        var io = new RegistryFault(fault);
        try (var life = lifecycle(null, false, io)) {
            life.prepareInternalUsage();
            var status = life.internalUsageStatus();
            assertThat(status.state()).isEqualTo(DatabaseUsagePreparation.State.FAILED);
            assertThat(status.failure()).isNotNull();
            assertThatThrownBy(() -> life.withPreparedDatabase(p -> null)).isInstanceOf(IllegalStateException.class);
            assertThat(Files.exists(status.request().target())).isEqualTo(!fault.startsWith("start"));
            assertThat(Files.exists(status.request().temporary())).isFalse();
            if (fault.startsWith("start")) assertThat(status.preparation().stage()).isEqualTo(DatabasePreparation.Stage.AUTHORIZATION);
            else { assertThat(status.preparation().published()).isTrue(); assertThat(status.successSave().outcome()).isNotEqualTo(DatabaseUsageRegistry.Outcome.SAVED); }
        }
        byte[] bytes = Files.exists(home.resolve(".hanaawase/data/hanaawase.db")) ? Files.readAllBytes(home.resolve(".hanaawase/data/hanaawase.db")) : null;
        try (var restarted = new ApplicationLifecycle(home, null)) {
            restarted.prepareInternalUsage(); assertThat(restarted.internalUsageStatus().state()).isEqualTo(DatabaseUsagePreparation.State.FAILED);
            assertThat(restarted.internalUsageStatus().preparation()).isNull();
        }
        if (bytes != null) assertThat(Files.readAllBytes(home.resolve(".hanaawase/data/hanaawase.db"))).isEqualTo(bytes);
    }
    static class RegistryFault implements DatabaseUsageRegistry.IO {
        final String fault; DatabaseUsageRecord.State writing;
        RegistryFault(String fault) { this.fault = fault; }
        @Override public void write(Path p, byte[] bytes) throws IOException {
            if (p.toString().endsWith(".intent")) writing = RegistryCodec.decode(bytes).state();
            if ((fault.equals("start-write") && writing == DatabaseUsageRecord.State.INITIALIZING)
                    || (fault.equals("success-write") && writing == DatabaseUsageRecord.State.READY)
                    || (fault.equals("failed-write") && writing == DatabaseUsageRecord.State.FAILED)) throw new IOException("injected " + fault);
            DatabaseUsageRegistry.IO.super.write(p, bytes);
        }
        @Override public void move(Path source, Path target) throws IOException {
            if (fault.equals("success-done") && writing == DatabaseUsageRecord.State.READY && target.toString().endsWith(".done"))
                throw new IOException("injected completion receipt failure");
            DatabaseUsageRegistry.IO.super.move(source, target);
            if ((fault.equals("start-move") && writing == DatabaseUsageRecord.State.INITIALIZING)
                    || (fault.equals("success-move") && writing == DatabaseUsageRecord.State.READY))
                throw new IOException("injected move response " + fault);
        }
    }
    @ParameterizedTest @ValueSource(strings = {"temporary", "ddl", "master", "version", "commit", "commitAfter", "rollback", "close", "validation", "late", "publish", "publishAfter", "publishedValidation", "failedRecord"})
    void preparationFailuresKeepOperationFactsAndNeverRetryOrUnlockUnconfirmedConnections(String fault) throws Exception {
        var io = new FaultIO(fault);
        var life = lifecycle(null, false, new RegistryFault(fault.equals("failedRecord") ? "failed-write" : "none"));
        try {
            life.prepareInternalUsage(new DatabaseUsagePreparation.Hooks() {
                @Override public DatabasePreparation preparation() throws Exception { return new DatabasePreparation(DatabaseResources.load(), io); }
            });
            var status = life.internalUsageStatus();
            assertThat(status.state()).isEqualTo(DatabaseUsagePreparation.State.FAILED);
            assertThat(status.startSave().outcome()).isEqualTo(DatabaseUsageRegistry.Outcome.SAVED);
            assertThat(status.failure()).isNotNull();
            assertThatThrownBy(life::prepareInternalUsage).isInstanceOf(IllegalStateException.class);
            assertThatThrownBy(() -> life.withPreparedDatabase(p -> null)).isInstanceOf(IllegalStateException.class);
            assertThat(io.connects).isLessThanOrEqualTo(1); assertThat(io.publishes).isLessThanOrEqualTo(1);
            assertThat(status.preparation().connectionsClosed()).isEqualTo(!fault.equals("close"));
            if (fault.equals("publishAfter")) {
                assertThat(status.preparation().outcome()).isEqualTo(DatabasePreparation.Outcome.PUBLICATION_UNCONFIRMED);
                assertThat(status.registry().record().history().getLast().stage()).contains("publication=UNCONFIRMED");
                assertThat(Files.exists(status.request().target())).isTrue();
            } else if (fault.equals("publishedValidation")) {
                assertThat(status.preparation().published()).isTrue(); assertThat(Files.exists(status.request().target())).isTrue();
            } else if (fault.equals("late")) assertThat(Files.readString(status.request().target())).isEqualTo("late winner");
            else assertThat(Files.exists(status.request().target())).isFalse();
            if (fault.equals("failedRecord")) assertThat(status.failedSave().outcome()).isNotEqualTo(DatabaseUsageRegistry.Outcome.SAVED);
            else {
                assertThat(status.failedSave().outcome()).isEqualTo(DatabaseUsageRegistry.Outcome.SAVED);
                var event = status.registry().record().history().getLast();
                assertThat(event.operationId()).isEqualTo(status.request().operationId());
                assertThat(event.targetDatabase()).isEqualTo(status.request().target().toString());
                assertThat(event.temporaryDatabase()).isEqualTo(status.request().temporary().toString());
                assertThat(event.stage()).contains("connectionsClosed=" + !fault.equals("close"));
            }
            if (fault.equals("close")) {
                assertThatThrownBy(life::close).isInstanceOf(SQLException.class);
                assertThat(life.state()).isEqualTo(ApplicationLifecycle.State.CLOSE_UNCONFIRMED);
                assertThatThrownBy(() -> LifecycleProcessLock.acquire(home)).isInstanceOf(IOException.class);
                assertThatThrownBy(() -> DatabaseProcessLock.acquire(status.request().target())).isInstanceOf(IOException.class);
                assertThatThrownBy(() -> DatabaseProcessLock.acquire(status.request().temporary())).isInstanceOf(IOException.class);
            }
        } finally { if (life.state() != ApplicationLifecycle.State.CLOSE_UNCONFIRMED) life.close(); }
        if (!fault.equals("close")) try (var restarted = new ApplicationLifecycle(home, null)) {
            restarted.prepareInternalUsage(); assertThat(restarted.internalUsageStatus().state()).isEqualTo(DatabaseUsagePreparation.State.FAILED);
            assertThat(restarted.internalUsageStatus().preparation()).isNull();
        }
    }
    static class FaultIO implements DatabasePreparation.IO {
        final String fault; int connects, publishes;
        FaultIO(String fault) { this.fault = fault; }
        @Override public void create(Path path) throws IOException {
            if (fault.equals("temporary") || fault.equals("failedRecord")) throw new IOException("create failed");
            DatabasePreparation.IO.super.create(path);
        }
        @Override public Connection connect(Path path) throws Exception {
            connects++; Connection c = DatabasePreparation.IO.super.connect(path);
            return DatabasePreparationTest.proxy(Connection.class, c, (method, args) -> {
                if (method.equals("close")) {
                    if (fault.equals("validation")) try (var s = c.createStatement()) { s.execute("PRAGMA user_version=2"); }
                    c.close(); if (fault.equals("close")) throw new SQLException("close response lost"); return null;
                }
                if (method.equals("createStatement")) return DatabasePreparationTest.proxy(Statement.class, c.createStatement(), (name, values) -> {
                    if (name.equals("execute")) {
                        String sql = (String) values[0];
                        if ((fault.equals("ddl") && sql.startsWith("CREATE TABLE game"))
                                || ((fault.equals("master") || fault.equals("rollback")) && sql.startsWith("INSERT INTO \"cards\" VALUES(10,"))
                                || (fault.equals("version") && sql.startsWith("PRAGMA user_version = 1"))
                                || (fault.equals("commit") && sql.equals("COMMIT"))
                                || (fault.equals("rollback") && sql.equals("ROLLBACK"))) throw new SQLException("SQL failed: " + fault);
                        if (fault.equals("commitAfter") && sql.equals("COMMIT")) {
                            try (var s = c.createStatement()) { s.execute(sql); } throw new SQLException("commit response lost");
                        }
                    }
                    return DatabasePreparationTest.PASS;
                });
                return DatabasePreparationTest.PASS;
            });
        }
        @Override public void publish(Path source, Path target) throws IOException {
            publishes++;
            if (fault.equals("late")) Files.writeString(target, "late winner", StandardOpenOption.CREATE_NEW);
            if (fault.equals("publish")) throw new IOException("publish failed");
            DatabasePreparation.IO.super.publish(source, target);
            if (fault.equals("publishAfter")) throw new IOException("publish response lost");
            if (fault.equals("publishedValidation")) try (var c = ExistingDatabaseConnections.open(target, true); var s = c.createStatement()) {
                s.execute("PRAGMA user_version=2");
            } catch (SQLException e) { throw new IOException(e); }
        }
    }
    @ParameterizedTest @ValueSource(strings = {"AUTHORIZATION", "START_RECORD", "EXISTING_VERIFICATION"})
    void changedDecisionBeforeAuthorizationNeverWritesFailureForUnownedFacts(String stage) throws Exception {
        if (stage.equals("EXISTING_VERIFICATION")) SqliteDatabase.initialize(db, Path.of("."));
        try (var life = new ApplicationLifecycle(home, db.toString(), !stage.equals("EXISTING_VERIFICATION"), null)) {
            life.prepareInternalUsage(new DatabaseUsagePreparation.Hooks() {
                @Override public void boundary(DatabaseUsagePreparation.Status status) throws Exception {
                    if (status.stage().equals(stage)) Files.writeString(root.resolve("unrecorded.backup"), "new evidence");
                }
            });
            assertThat(life.internalUsageStatus().state()).isEqualTo(DatabaseUsagePreparation.State.FAILED);
            assertThat(life.internalUsageStatus().startSave()).isNull();
            assertThat(life.internalUsageStatus().failedSave()).isNull();
            assertThat(Files.exists(registry())).isFalse();
        }
    }
    @Test void statusCanBePolledWhileExecutionIsBlockedAndShutdownDrainsBeforeUnlock() throws Exception {
        var entered = new CountDownLatch(1); var release = new CountDownLatch(1);
        try (var pool = Executors.newVirtualThreadPerTaskExecutor(); var life = new ApplicationLifecycle(home, null)) {
            var executing = pool.submit(() -> life.prepareInternalUsage(new DatabaseUsagePreparation.Hooks() {
                @Override public void boundary(DatabaseUsagePreparation.Status status) throws Exception {
                    if (status.stage().equals("START_RECORDED")) { entered.countDown(); assertThat(release.await(20, TimeUnit.SECONDS)).isTrue(); }
                }
            }));
            assertThat(entered.await(20, TimeUnit.SECONDS)).isTrue();
            assertThat(pool.submit(life::internalUsageStatus).get(2, TimeUnit.SECONDS).state()).isEqualTo(DatabaseUsagePreparation.State.INITIALIZING);
            life.stopAdmission(); var closing = pool.submit(() -> { life.close(); return null; });
            assertThat(life.internalUsageReady()).isFalse();
            assertThat(closing.isDone()).isFalse(); assertThatThrownBy(() -> LifecycleProcessLock.acquire(home)).isInstanceOf(IOException.class);
            release.countDown(); executing.get(20, TimeUnit.SECONDS); closing.get(20, TimeUnit.SECONDS);
            assertThat(life.state()).isEqualTo(ApplicationLifecycle.State.CLOSED);
            assertThatThrownBy(() -> life.withPreparedDatabase(p -> null)).isInstanceOf(IllegalStateException.class);
        }
    }
}
