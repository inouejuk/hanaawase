package jp.hanaawase.web.application;

import java.lang.reflect.*;
import java.nio.file.*;
import java.sql.*;
import java.time.Clock;
import java.util.concurrent.atomic.AtomicInteger;
import jp.hanaawase.persistence.*;
import jp.hanaawase.web.lifecycle.ApplicationLifecycle;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.mock.web.MockHttpSession;
import static jp.hanaawase.web.application.InputModels.*;
import static jp.hanaawase.web.application.OperationStore.State.*;
import static org.assertj.core.api.Assertions.*;

class LifecycleUpdateTest {
    @ParameterizedTest @ValueSource(strings = {"success", "rollback", "unknown", "reflect"})
    void lifecycleScopeKeepsCoordinatorTransactionAndRecoveryContracts(String mode) throws Exception {
        Path parent = Path.of("build/phase2-verification/step05-3-C/update").toAbsolutePath(); Files.createDirectories(parent);
        Path root = Files.createTempDirectory(parent, "run-"), home = Files.createDirectory(root.resolve("home")), path = root.resolve("saved.db");
        SqliteDatabase.initialize(path, Path.of(".")); new GameService(path).registerPlayer("before");
        var service = new RoundDraftService(Clock.systemUTC()); var owner = UpdateCoordinator.caller(new MockHttpSession());
        service.coordinator().start(owner);
        var form = service.prepareAction(owner, Action.RENAME_PLAYER, Target.player(1));
        var token = service.issue(owner, form, Action.RENAME_PLAYER); AtomicInteger calls = new AtomicInteger();
        try (var lifecycle = new ApplicationLifecycle(home, path.toString())) {
            lifecycle.start();
            lifecycle.withPreparedDatabase(database -> {
                var transaction = mode.equals("unknown") ? new JdbcUpdateTransaction(service.coordinator(), () -> openUncertain(database))
                        : new JdbcUpdateTransaction(service.coordinator(), database);
                var plan = new DatabaseUpdate<String>(() -> { }, () -> true, transaction, connection -> {
                    calls.incrementAndGet();
                    try (var statement = connection.createStatement()) { statement.executeUpdate("UPDATE players SET player_name='after' WHERE player_id=1"); }
                    if (mode.equals("rollback")) throw new SQLException("injected SQL failure");
                    return "1";
                }, id -> new OperationStore.Result(id, new ReturnContext(Screen.S01, null, null, null, 0)), (update, value) -> {
                    if (mode.equals("reflect")) throw new IllegalStateException("injected reflection failure");
                });
                if (mode.equals("unknown")) assertThatThrownBy(() -> service.updateDatabase(owner, form, Action.RENAME_PLAYER, token.value(), new byte[]{1}, plan))
                        .isInstanceOf(UpdateRejectedException.class);
                else if (mode.equals("reflect")) assertThatThrownBy(() -> service.updateDatabase(owner, form, Action.RENAME_PLAYER, token.value(), new byte[]{1}, plan))
                        .isInstanceOf(IllegalStateException.class);
                else service.updateDatabase(owner, form, Action.RENAME_PLAYER, token.value(), new byte[]{1}, plan);
                var status = service.status(owner, token.inquiryId());
                assertThat(status.state()).isEqualTo(mode.equals("unknown") ? UNKNOWN : mode.equals("rollback") ? ROLLED_BACK : COMMITTED);
                assertThat(service.status(owner, token.inquiryId()).state()).isEqualTo(status.state());
                if (mode.equals("success")) assertThat(service.updateDatabase(owner, form, Action.RENAME_PLAYER, token.value(), new byte[]{1}, plan)).isEqualTo(status);
                assertThat(calls).hasValue(1);
                assertThat(new GameService(database).players(true).getFirst().name()).isEqualTo(mode.equals("rollback") ? "before" : "after");
                boolean stopped = mode.equals("unknown") || mode.equals("reflect");
                assertThat(service.view(owner).operation().recoveryRequired()).isEqualTo(stopped);
                database.check(); // A healthy file does not clear the coordinator's recoveryRequired flag.
                assertThat(service.view(owner).operation().recoveryRequired()).isEqualTo(stopped);
                if (stopped) assertThatThrownBy(() -> service.coordinator().start(UpdateCoordinator.caller(new MockHttpSession())))
                        .isInstanceOf(UpdateRejectedException.class);
                return null;
            });
        }
        try (var restarted = new ApplicationLifecycle(home, path.toString())) {
            restarted.start();
            var fresh = new RoundDraftService(Clock.systemUTC()); fresh.coordinator().start(owner);
            assertThat(fresh.view(owner).operation().bootId()).isNotEqualTo(service.view(owner).operation().bootId());
            assertThat(fresh.view(owner).inputs().fresh()).isNull(); assertThat(fresh.view(owner).inputs().edit()).isNull();
            assertThat(fresh.status(owner, token.inquiryId()).state()).isEqualTo(RECORD_UNKNOWN);
            assertThatThrownBy(() -> fresh.issue(owner, form, Action.RENAME_PLAYER)).isInstanceOf(UpdateRejectedException.class);
        }
    }
    @org.junit.jupiter.api.Test void lifecycleAdmissionDoesNotQueueFollowersBeforeCoordinator() throws Exception {
        Path parent = Path.of("build/phase2-verification/step05-3-C/update").toAbsolutePath(); Files.createDirectories(parent);
        Path root = Files.createTempDirectory(parent, "run-"), home = Files.createDirectory(root.resolve("home")), db = root.resolve("scope.db");
        SqliteDatabase.initialize(db, Path.of("."));
        var service = new RoundDraftService(Clock.systemUTC()); var owner = UpdateCoordinator.caller(new MockHttpSession());
        service.coordinator().start(owner);
        var entered = new java.util.concurrent.CountDownLatch(1); var release = new java.util.concurrent.CountDownLatch(1);
        try (var lifecycle = new ApplicationLifecycle(home, db.toString()); var pool = java.util.concurrent.Executors.newVirtualThreadPerTaskExecutor()) {
            lifecycle.start();
            var first = pool.submit(() -> lifecycle.withPreparedDatabase(database -> service.coordinator().prepare(owner, preparation -> {
                entered.countDown();
                try { if (!release.await(10, java.util.concurrent.TimeUnit.SECONDS)) throw new AssertionError("release missing"); }
                catch (InterruptedException failure) { throw new IllegalStateException(failure); }
                return null;
            })));
            try {
                assertThat(entered.await(10, java.util.concurrent.TimeUnit.SECONDS)).isTrue();
                var follower = pool.submit(() -> lifecycle.withPreparedDatabase(database -> service.coordinator().start(UpdateCoordinator.caller(new MockHttpSession()))));
                assertThatThrownBy(() -> follower.get(3, java.util.concurrent.TimeUnit.SECONDS))
                        .isInstanceOf(java.util.concurrent.ExecutionException.class).hasCauseInstanceOf(UpdateRejectedException.class);
            } finally { release.countDown(); }
            first.get(10, java.util.concurrent.TimeUnit.SECONDS);
        }
    }
    private Connection openUncertain(ValidatedDatabase database) throws SQLException {
        try { return uncertain(database.open(true)); }
        catch (java.io.IOException failure) { throw new SQLException(failure); }
    }
    private Connection uncertain(Connection connection) {
        return (Connection) Proxy.newProxyInstance(Connection.class.getClassLoader(), new Class<?>[]{Connection.class}, (p, method, args) -> {
            try {
                Object result = method.invoke(connection, args);
                if (method.getName().equals("createStatement")) return Proxy.newProxyInstance(Statement.class.getClassLoader(), new Class<?>[]{Statement.class}, (sp, sm, sa) -> {
                    try {
                        Object value = sm.invoke(result, sa);
                        if (sm.getName().equals("execute") && sa[0].equals("COMMIT")) throw new SQLException("injected lost commit acknowledgement");
                        return value;
                    } catch (InvocationTargetException failure) { throw failure.getCause(); }
                });
                return result;
            } catch (InvocationTargetException failure) { throw failure.getCause(); }
        });
    }
}
