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

class DatabasePreparationTest {
    Path root, home, target;
    DatabaseResources resources;
    @BeforeEach void setup() throws Exception {
        Path parent = Path.of("build/phase2-verification/step05-3-C/preparation").toAbsolutePath();
        Files.createDirectories(parent); root = Files.createTempDirectory(parent, "run-");
        home = Files.createDirectory(root.resolve("home")); target = root.resolve("空白 新規.db");
        resources = DatabaseResources.load();
    }
    static boolean supported() throws IOException {
        return System.getProperty("os.name").startsWith("Windows") && Files.getFileStore(Path.of(".")).type().equals("NTFS");
    }

    @Test void bundledResourcesAreIdenticalToAuthoritativeFiles() throws Exception {
        assertThat(resources.masterSql()).isEqualTo(Files.readString(Path.of("hanafuda_cards.sql")));
        assertThat(resources.gameSql()).isEqualTo(Files.readString(Path.of("db/migrations/001_add_game_tables.sql")));
        assertThat(resources.master().cards()).isEqualTo(jp.hanaawase.io.CsvCardMasterReader.read(Path.of("hanafuda_cards.csv")).cards());
    }
    @Test void authorizedCreationVerifiesAndPublishesOnlyOneDatabase() throws Exception {
        try (var life = LifecycleProcessLock.acquire(home); var lock = DatabaseProcessLock.acquire(target)) {
            List<DatabasePreparation.Request> starts = new ArrayList<>();
            var result = new DatabasePreparation(resources).create(life, lock, request -> {
                life.checkHeld(); lock.checkHeld();
                assertThat(Files.exists(request.temporary())).isFalse(); starts.add(request);
            });
            if (!supported()) {
                assertThat(result.outcome()).isEqualTo(DatabasePreparation.Outcome.PUBLICATION_UNCONFIRMED);
                assertThat(Files.exists(target)).isFalse(); return;
            }
            assertThat(result.outcome()).isEqualTo(DatabasePreparation.Outcome.PREPARED);
            assertThat(result.published()).isTrue(); assertThat(result.connectionsClosed()).isTrue();
            assertThat(starts).containsExactly(result.request());
            assertThat(Files.exists(result.request().temporary())).isFalse();
            assertThat(Files.exists(Path.of(result.request().temporary() + ".lock"))).isTrue();
            try (var proof = result.database(); var connection = proof.open(false); var statement = connection.createStatement()) {
                try (var rows = statement.executeQuery("SELECT count(*),sum(points) FROM cards")) {
                    assertThat(rows.next()).isTrue(); assertThat(rows.getInt(1)).isEqualTo(48); assertThat(rows.getInt(2)).isEqualTo(264);
                }
                try (var rows = statement.executeQuery("SELECT count(*) FROM sqlite_schema WHERE type='table' AND name NOT LIKE 'sqlite_%'")) {
                    rows.next(); assertThat(rows.getInt(1)).isEqualTo(8);
                }
                assertThatThrownBy(() -> statement.execute("DELETE FROM cards")).isInstanceOf(SQLException.class);
            }
            assertThat(resources.verifier().verify(life, lock).verdict()).isEqualTo(DatabaseVerifier.Verdict.VALID);
        }
        assertThat(Files.exists(home.resolve(".hanaawase"))).isFalse();
        for (String suffix : List.of("-journal", "-wal", "-shm")) assertThat(Files.exists(Path.of(target + suffix))).isFalse();
    }
    @Test void noAuthorityAndDeniedStartRecordNeverCreateTemporaryDatabase() throws Exception {
        try (var life = LifecycleProcessLock.acquire(home); var lock = DatabaseProcessLock.acquire(target)) {
            var preparation = new DatabasePreparation(resources);
            var missing = preparation.create(life, lock, null);
            var denied = preparation.create(life, lock, request -> { throw new IOException("registry write failed"); });
            for (var result : List.of(missing, denied)) {
                assertThat(result.outcome()).isEqualTo(DatabasePreparation.Outcome.REFUSED);
                assertThat(Files.exists(result.request().temporary())).isFalse();
            }
            assertThat(Files.exists(target)).isFalse();
        }
    }
    @ParameterizedTest @ValueSource(strings = {"valid", "corrupt", "version0", "version2"})
    void anyExistingTargetIsNeverInitialized(String kind) throws Exception {
        if (kind.equals("corrupt")) Files.writeString(target, "preserve invalid DB");
        else {
            SqliteDatabase.initialize(target, Path.of("."));
            if (!kind.equals("valid")) new SqliteDatabase(target).transaction(true, connection -> {
                try (var statement = connection.createStatement()) { statement.execute("PRAGMA user_version=" + (kind.equals("version0") ? 0 : 2)); }
                return null;
            });
        }
        byte[] bytes = Files.readAllBytes(target);
        try (var life = LifecycleProcessLock.acquire(home); var lock = DatabaseProcessLock.acquire(target)) {
            var result = new DatabasePreparation(resources).create(life, lock, request -> fail("must not authorize existing DB"));
            assertThat(result.outcome()).isEqualTo(DatabasePreparation.Outcome.REFUSED);
            assertThat(result.stage()).isEqualTo(DatabasePreparation.Stage.PRECONDITIONS);
        }
        assertThat(Files.readAllBytes(target)).isEqualTo(bytes);
    }
    @Test void lateTargetAndTemporaryNameCollisionPreserveUnknownFiles() throws Exception {
        try (var life = LifecycleProcessLock.acquire(home); var lock = DatabaseProcessLock.acquire(target)) {
            var result = new DatabasePreparation(resources).create(life, lock,
                    request -> Files.writeString(request.temporary(), "unknown previous file", StandardOpenOption.CREATE_NEW));
            assertThat(result.stage()).isEqualTo(DatabasePreparation.Stage.TEMPORARY_FILE);
            assertThat(Files.readString(result.request().temporary())).isEqualTo("unknown previous file");
            var late = new DatabasePreparation(resources).create(life, lock,
                    request -> Files.writeString(target, "late contender", StandardOpenOption.CREATE_NEW));
            assertThat(late.outcome()).isEqualTo(DatabasePreparation.Outcome.REFUSED);
            assertThat(Files.readString(target)).isEqualTo("late contender");
        }
    }
    @ParameterizedTest @ValueSource(strings = {"temporary", "ddl", "master", "version", "commit", "commitAfter", "rollback", "close", "validation", "beforePublish", "publish", "afterPublish"})
    void independentFailuresPreserveFilesAndDoNotAutomaticallyRetry(String fault) throws Exception {
        var io = new FaultIO(fault);
        try (var life = LifecycleProcessLock.acquire(home); var lock = DatabaseProcessLock.acquire(target)) {
            var result = new DatabasePreparation(resources, io).create(life, lock, request -> { });
            assertThat(result.outcome()).isNotEqualTo(DatabasePreparation.Outcome.PREPARED);
            assertThat(io.connects).isLessThanOrEqualTo(1);
            assertThat(io.publishes).isLessThanOrEqualTo(1);
            assertThat(result.connectionsClosed()).isEqualTo(!fault.equals("close"));
            if (fault.equals("temporary")) assertThat(Files.exists(result.request().temporary())).isFalse();
            else if (!fault.equals("afterPublish")) assertThat(Files.exists(result.request().temporary())).isTrue();
            if (fault.equals("afterPublish") && supported()) {
                assertThat(result.published()).isTrue(); assertThat(Files.exists(target)).isTrue();
                assertThat(result.stage()).isEqualTo(DatabasePreparation.Stage.PUBLISHED_VALIDATION);
                assertThat(result.cause()).isEqualTo(DatabaseVerifier.Cause.VERSION_MISMATCH);
            } else if (fault.equals("beforePublish")) assertThat(Files.readString(target)).isEqualTo("race winner");
            else assertThat(Files.exists(target)).isFalse();
            if (io.delegate != null) assertThat(io.delegate.isClosed()).isTrue();
            if (fault.equals("close")) {
                // The injected close threw *after* physically closing. Caller must still treat it as unconfirmed.
                assertThatThrownBy(() -> DatabaseProcessLock.acquire(result.request().temporary())).isInstanceOf(IOException.class);
            }
            if (fault.equals("rollback")) assertThat(io.events).contains("ROLLBACK");
        }
    }
    class FaultIO implements DatabasePreparation.IO {
        final String fault;
        Connection delegate;
        int connects, publishes;
        final List<String> events = new ArrayList<>();
        FaultIO(String fault) { this.fault = fault; }
        @Override public void create(Path path) throws IOException {
            if (fault.equals("temporary")) throw new IOException("injected create failure");
            DatabasePreparation.IO.super.create(path);
        }
        @Override public Connection connect(Path path) throws Exception {
            connects++; delegate = DatabasePreparation.IO.super.connect(path);
            return proxy(Connection.class, delegate, (method, args) -> {
                if (method.equals("close")) {
                    if (fault.equals("validation")) try (var s = delegate.createStatement()) { s.execute("PRAGMA user_version=2"); }
                    delegate.close();
                    if (fault.equals("close")) throw new SQLException("injected close uncertainty");
                    return null;
                }
                if (method.equals("createStatement")) return proxy(Statement.class, delegate.createStatement(), (name, values) -> {
                    if (name.equals("execute")) {
                        String sql = (String) values[0]; events.add(sql);
                        if ((fault.equals("ddl") && sql.startsWith("CREATE TABLE game"))
                                || ((fault.equals("master") || fault.equals("rollback")) && sql.startsWith("INSERT INTO \"cards\" VALUES(10,"))
                                || (fault.equals("version") && sql.startsWith("PRAGMA user_version = 1"))
                                || (fault.equals("commit") && sql.equals("COMMIT"))
                                || (fault.equals("rollback") && sql.equals("ROLLBACK"))) throw new SQLException("injected SQL failure");
                        if (fault.equals("commitAfter") && sql.equals("COMMIT")) {
                            try (var s = delegate.createStatement()) { s.execute(sql); }
                            throw new SQLException("injected commit response failure");
                        }
                    }
                    return PASS;
                });
                return PASS;
            });
        }
        @Override public void publish(Path source, Path destination) throws IOException {
            publishes++;
            if (fault.equals("beforePublish")) Files.writeString(destination, "race winner", StandardOpenOption.CREATE_NEW);
            if (fault.equals("publish")) throw new IOException("injected move failure");
            DatabasePreparation.IO.super.publish(source, destination);
            if (fault.equals("afterPublish")) try (var c = ExistingDatabaseConnections.open(destination, true); var s = c.createStatement()) {
                s.execute("PRAGMA user_version=2");
            } catch (SQLException failure) { throw new IOException(failure); }
        }
    }
    static final Object PASS = new Object();
    interface Invocation { Object invoke(String name, Object[] args) throws Throwable; }
    static <T> T proxy(Class<T> type, T delegate, Invocation intercept) {
        return type.cast(Proxy.newProxyInstance(type.getClassLoader(), new Class<?>[]{type}, (p, method, args) -> {
            Object result = intercept.invoke(method.getName(), args);
            if (result != PASS) return result;
            try { return method.invoke(delegate, args); } catch (InvocationTargetException failure) { throw failure.getCause(); }
        }));
    }
    @Test void publisherDoesNotReplaceTargetCreatedInsideFinalMoveWindow() throws Exception {
        Path source = Files.writeString(root.resolve("ready.tmp"), "validated candidate");
        Files.writeString(target, "existing winner");
        assertThatThrownBy(() -> DatabasePublisher.publish(source, target)).isInstanceOf(IOException.class);
        assertThat(Files.readString(target)).isEqualTo("existing winner");
        assertThat(Files.readString(source)).isEqualTo("validated candidate");
    }

    @Test void lifecyclePreservesSavedDataAndDrainsBeforeUnlockAndInvalidatesEvidence() throws Exception {
        SqliteDatabase.initialize(target, Path.of("."));
        var service = new GameService(target);
        for (String name : List.of("保存済み", "B", "C")) service.registerPlayer(name);
        service.startGame(3, List.of(1L, 2L, 3L));
        service.saveRound(jp.hanaawase.io.RoundJsonReader.read(Path.of("examples/round-1.json")), false);
        byte[] before = Files.readAllBytes(target);
        var lifecycle = new ApplicationLifecycle(home, target.toString()); lifecycle.start();
        assertThat(lifecycle.state()).isEqualTo(ApplicationLifecycle.State.PREPARED_AWAITING_PERMISSION);
        var acquired = new CountDownLatch(1); var release = new CountDownLatch(1);
        var pool = Executors.newVirtualThreadPerTaskExecutor();
        var proof = lifecycle.withPreparedDatabase(database -> database);
        var work = pool.submit(() -> lifecycle.withPreparedDatabase(database -> {
            try (var connection = database.open(false)) { acquired.countDown(); assertThat(release.await(15, TimeUnit.SECONDS)).isTrue(); }
            return null;
        }));
        assertThat(acquired.await(15, TimeUnit.SECONDS)).isTrue();
        lifecycle.stopAdmission();
        var shutdown = pool.submit(() -> { lifecycle.close(); return null; });
        assertThatThrownBy(() -> lifecycle.withPreparedDatabase(database -> null)).isInstanceOf(IllegalStateException.class);
        assertThatThrownBy(() -> DatabaseProcessLock.acquire(target)).isInstanceOf(IOException.class);
        assertThatThrownBy(() -> LifecycleProcessLock.acquire(home)).isInstanceOf(IOException.class);
        assertThat(shutdown.isDone()).isFalse();
        release.countDown(); work.get(15, TimeUnit.SECONDS); shutdown.get(15, TimeUnit.SECONDS); pool.close();
        assertThatThrownBy(proof::path).isInstanceOf(IOException.class);
        try (var lock = DatabaseProcessLock.acquire(target); var life = LifecycleProcessLock.acquire(home)) { assertThat(life).isNotNull(); }
        assertThat(Files.readAllBytes(target)).isEqualTo(before);
    }
    @Test void lifecycleClosesOutstandingConnectionsBeforeReleasingLocks() throws Exception {
        SqliteDatabase.initialize(target, Path.of("."));
        var lifecycle = new ApplicationLifecycle(home, target.toString()); lifecycle.start();
        Connection outstanding = lifecycle.withPreparedDatabase(database -> database.open(false));
        lifecycle.close(); assertThat(outstanding.isClosed()).isTrue();
        try (var life = LifecycleProcessLock.acquire(home); var db = DatabaseProcessLock.acquire(target)) { assertThat(db).isNotNull(); }
    }
    @Test void productionCreatesOnlyRequiredLockAreaAndNeverDatabaseOrReady() throws Exception {
        var lifecycle = new ApplicationLifecycle(home, null); lifecycle.start();
        assertThat(lifecycle.beforeCreation()).isEqualTo(new ApplicationLifecycle.BeforeCreation(false, false));
        assertThat(lifecycle.state()).isEqualTo(ApplicationLifecycle.State.AUTHORIZATION_REQUIRED);
        Path area = home.resolve(".hanaawase");
        try (var paths = Files.walk(area)) {
            assertThat(paths.toList()).containsExactlyInAnyOrder(area, area.resolve("data"), area.resolve("data/hanaawase.db.lock"));
        }
        assertThat(Files.exists(area.resolve("data/hanaawase.db"))).isFalse();
        assertThat(Files.exists(area.resolve("config/database-state.json"))).isFalse();
        var decision = lifecycle.startupDecision();
        assertThat(decision.candidate()).isEqualTo(DatabaseStartupDecision.Candidate.AUTOMATIC_CREATION);
        decision.checkCurrent(decision.lifecycleLock(), decision.databaseLock(), decision.target());
        assertThatThrownBy(() -> lifecycle.withPreparedDatabase(database -> null)).isInstanceOf(IllegalStateException.class);
        lifecycle.close();
    }
    @Test void invalidPathAndPartialLockFailureHaveNoDatabaseEffects() throws Exception {
        var invalid = new ApplicationLifecycle(home, ""); invalid.start();
        assertThat(invalid.state()).isEqualTo(ApplicationLifecycle.State.LOCK_UNAVAILABLE); invalid.close();
        try (var held = DatabaseProcessLock.acquire(target)) {
            var lifecycle = new ApplicationLifecycle(home, target.toString(), request -> fail("must not authorize")); lifecycle.start();
            assertThat(lifecycle.state()).isEqualTo(ApplicationLifecycle.State.LOCK_UNAVAILABLE);
            assertThat(Files.exists(target)).isFalse(); lifecycle.close();
            try (var life = LifecycleProcessLock.acquire(home)) { assertThat(life).isNotNull(); }
        }
    }
    @Test void lifecyclePassesPreDirectorySnapshotToTrustedAuthorityAfterBothLocks() throws Exception {
        var calls = new java.util.concurrent.atomic.AtomicInteger();
        try (var lifecycle = new ApplicationLifecycle(home, null, request -> {
            calls.incrementAndGet();
            assertThat(request.beforeCreation()).isEqualTo(new ApplicationLifecycle.BeforeCreation(false, false));
            assertThat(Files.isDirectory(request.target().getParent())).isTrue();
            assertThat(Files.exists(request.target())).isFalse();
            assertThatThrownBy(() -> LifecycleProcessLock.acquire(home)).isInstanceOf(IOException.class);
            assertThatThrownBy(() -> DatabaseProcessLock.acquire(request.target())).isInstanceOf(IOException.class);
        })) {
            lifecycle.start(); assertThat(calls).hasValue(1);
            assertThat(lifecycle.state()).isEqualTo(supported() ? ApplicationLifecycle.State.PREPARED_AWAITING_PERMISSION : ApplicationLifecycle.State.PREPARATION_FAILED);
        }
    }
}
