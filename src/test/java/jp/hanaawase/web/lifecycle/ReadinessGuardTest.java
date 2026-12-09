package jp.hanaawase.web.lifecycle;

import java.io.*;
import java.nio.file.*;
import java.sql.*;
import java.time.*;
import java.util.*;
import java.util.concurrent.*;
import jp.hanaawase.lifecycle.*;
import jp.hanaawase.persistence.*;
import jp.hanaawase.web.application.*;
import org.junit.jupiter.api.*;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.mock.web.MockHttpSession;
import static org.assertj.core.api.Assertions.*;

class ReadinessGuardTest {
    Path root, home, db;
    @BeforeEach void setup() throws Exception {
        Path parent = Path.of("build/phase2-verification/step05-4-D/guard").toAbsolutePath(); Files.createDirectories(parent);
        root = Files.createTempDirectory(parent, "run-"); home = Files.createDirectory(root.resolve("home")); db = root.resolve("saved.db");
    }
    UpdateCoordinator coordinator() { return new UpdateCoordinator(Clock.systemUTC()); }
    Path registry() { return home.resolve(".hanaawase/config/database-state.json"); }
    void awaitDone(ApplicationLifecycle life) throws Exception {
        long end = System.nanoTime() + TimeUnit.SECONDS.toNanos(30);
        while (life.startupPhase() != DatabaseUsagePreparation.State.READY && life.startupPhase() != DatabaseUsagePreparation.State.FAILED && System.nanoTime() < end) Thread.sleep(10);
        assertThat(life.startupPhase()).isIn(DatabaseUsagePreparation.State.READY, DatabaseUsagePreparation.State.FAILED);
    }
    @Test void managedFirstCreationPublishesDurableReadyOnceAndNeverReopensAfterStop() throws Exception {
        try (var life = new ApplicationLifecycle(home, null)) {
            life.startInBackground(); life.startInBackground(); awaitDone(life);
            var guard = new ReadinessGuard(life, coordinator()); assertThat(guard.isReady()).isTrue();
            assertThat(RegistryCodec.decode(Files.readAllBytes(registry())).history()).hasSize(2);
            life.stopAdmission(); assertThat(guard.isReady()).isFalse();
            assertThatThrownBy(() -> guard.withDatabase(p -> fail("stopped"))).isInstanceOf(org.springframework.web.server.ResponseStatusException.class);
            life.close(); life.startInBackground(); assertThat(life.state()).isEqualTo(ApplicationLifecycle.State.CLOSED);
        }
    }
    @Test void observationProofAndFileExistenceDoNotGrantFormalReadiness() throws Exception {
        SqliteDatabase.initialize(db, Path.of(".")); byte[] bytes = Files.readAllBytes(db);
        try (var life = new ApplicationLifecycle(home, db.toString())) {
            life.start(); var guard = new ReadinessGuard(life, coordinator());
            assertThat(life.startupDecision().verification().verdict()).isEqualTo(DatabaseVerifier.Verdict.VALID);
            assertThat(guard.isReady()).isFalse(); assertThatThrownBy(guard::requireReady).isInstanceOf(org.springframework.web.server.ResponseStatusException.class);
            assertThatThrownBy(() -> guard.withDatabase(p -> fail("unprepared callback"))).isInstanceOf(org.springframework.web.server.ResponseStatusException.class);
            assertThat(Files.exists(registry())).isFalse();
            life.prepareInternalUsage(); assertThat(guard.isReady()).isTrue();
        }
        assertThat(Files.readAllBytes(db)).isEqualTo(bytes);
    }
    @Test void managedStartupRunsOnceAndShutdownWaitsForExistingValidationWithoutHoldingTheQueryMonitor() throws Exception {
        SqliteDatabase.initialize(db, Path.of("."));
        var entered = new CountDownLatch(1); var release = new CountDownLatch(1); var calls = new java.util.concurrent.atomic.AtomicInteger();
        var life = new ApplicationLifecycle(home, db.toString(), false, null, new DatabaseStartupDecision.Hooks() {
            @Override public DatabaseVerifier.Result verify(LifecycleProcessLock l, DatabaseProcessLock d) throws Exception {
                calls.incrementAndGet(); entered.countDown(); if (!release.await(30, TimeUnit.SECONDS)) throw new AssertionError("release missing");
                return DatabaseStartupDecision.Hooks.super.verify(l, d);
            }
        });
        try (var pool = Executors.newVirtualThreadPerTaskExecutor()) {
            life.startInBackground(); assertThat(entered.await(20, TimeUnit.SECONDS)).isTrue();
            var guard = new ReadinessGuard(life, coordinator());
            try {
                for (int i = 0; i < 4; i++) life.startInBackground();
                assertThat(pool.submit(() -> StartupView.of(life, guard)).get(2, TimeUnit.SECONDS).state()).isEqualTo("VALIDATING");
                pool.submit(life::stopAdmission).get(2, TimeUnit.SECONDS);
                var close = pool.submit(() -> { life.close(); return null; });
                assertThat(close.isDone()).isFalse(); assertThat(guard.isReady()).isFalse();
                assertThatThrownBy(() -> LifecycleProcessLock.acquire(home)).isInstanceOf(IOException.class);
                assertThatThrownBy(() -> DatabaseProcessLock.acquire(db)).isInstanceOf(IOException.class);
                release.countDown(); close.get(30, TimeUnit.SECONDS);
                assertThat(life.state()).isEqualTo(ApplicationLifecycle.State.CLOSED);
                assertThat(calls).hasValue(1); assertThat(Files.exists(registry())).isFalse();
                life.startInBackground(); assertThat(life.state()).isEqualTo(ApplicationLifecycle.State.CLOSED);
            } finally { release.countDown(); life.close(); }
        }
    }
    @ParameterizedTest @ValueSource(strings = {"registry", "proof", "lifecycleLock", "databaseLock"})
    void lostReadinessLatchesMemoryFailureWithoutRewritingTheRegistryOrReturningToReady(String fault) throws Exception {
        try (var life = new ApplicationLifecycle(home, null)) {
            life.prepareInternalUsage(); var guard = new ReadinessGuard(life, coordinator()); assertThat(guard.isReady()).isTrue();
            byte[] record = Files.readAllBytes(registry());
            if (fault.equals("registry")) Files.writeString(registry(), "SELECT diagnostic-secret");
            if (fault.equals("proof")) life.withPreparedDatabase(p -> { p.close(); return null; });
            if (fault.equals("lifecycleLock")) life.startupDecision().lifecycleLock().close();
            if (fault.equals("databaseLock")) life.startupDecision().databaseLock().close();
            assertThat(guard.isReady()).isFalse(); assertThat(life.startupPhase()).isEqualTo(DatabaseUsagePreparation.State.FAILED);
            assertThat(StartupView.of(life, guard).message()).doesNotContain("SELECT", "diagnostic-secret", "IOException");
            byte[] afterFailure = Files.readAllBytes(registry());
            if (fault.equals("registry")) { assertThat(new String(afterFailure, java.nio.charset.StandardCharsets.UTF_8)).isEqualTo("SELECT diagnostic-secret"); Files.write(registry(), record); }
            else assertThat(afterFailure).isEqualTo(record);
            assertThat(guard.isReady()).isFalse(); assertThatThrownBy(life::prepareInternalUsage).isInstanceOf(IllegalStateException.class);
        }
    }
    @Test void readyReadAndUpdatePreparationPreserveCoordinatorOwnershipAndRecoveryIndependently() throws Exception {
        var coord = coordinator(); var owner = UpdateCoordinator.caller(new MockHttpSession());
        var other = UpdateCoordinator.caller(new MockHttpSession()); coord.start(owner);
        try (var life = new ApplicationLifecycle(home, null)) {
            life.prepareInternalUsage(); var guard = new ReadinessGuard(life, coord); assertThat(guard.isReady()).isTrue();
            guard.withUpdateDatabase(db -> coord.prepare(owner, p -> p.newRevision()));
            assertThatThrownBy(() -> guard.withUpdateDatabase(db -> coord.prepare(other, p -> p.newRevision()))).isInstanceOf(UpdateRejectedException.class);
            assertThatThrownBy(() -> coord.prepare(owner, p -> { throw new IllegalStateException("test recovery"); })).isInstanceOf(IllegalStateException.class);
            assertThat(guard.isReady()).isTrue(); assertThat(guard.recoveryRequired()).isTrue();
            assertThat(StartupView.of(life, guard).state()).isEqualTo("READY");
            assertThat(StartupView.of(life, guard).guidance()).contains("更新を停止");
            assertThatThrownBy(() -> guard.withUpdateDatabase(db -> fail("no forms while recovery"))).isInstanceOf(UpdateRejectedException.class);
            boolean read = guard.withDatabase(db -> db.path().isAbsolute()); assertThat(read).isTrue();
            assertThat(coord.recoveryRequired()).isTrue();
        }
    }
    @Test void guardedFollowersReachCoordinatorWithoutWaitingForTheAcceptedWork() throws Exception {
        var entered = new CountDownLatch(1); var release = new CountDownLatch(1); var coord = coordinator();
        var owner = UpdateCoordinator.caller(new MockHttpSession()); var other = UpdateCoordinator.caller(new MockHttpSession()); coord.start(owner);
        try (var life = new ApplicationLifecycle(home, null); var pool = Executors.newVirtualThreadPerTaskExecutor()) {
            life.prepareInternalUsage(); var guard = new ReadinessGuard(life, coord);
            var first = pool.submit(() -> guard.withUpdateDatabase(db -> coord.prepare(owner, context -> {
                entered.countDown(); try { if (!release.await(20, TimeUnit.SECONDS)) throw new AssertionError("release missing"); }
                catch (InterruptedException e) { throw new IllegalStateException(e); } return null;
            })));
            try {
                assertThat(entered.await(15, TimeUnit.SECONDS)).isTrue();
                var follower = pool.submit(() -> guard.withUpdateDatabase(db -> coord.start(other)));
                assertThatThrownBy(() -> follower.get(3, TimeUnit.SECONDS)).isInstanceOf(ExecutionException.class).hasCauseInstanceOf(UpdateRejectedException.class);
            } finally { release.countDown(); }
            first.get(15, TimeUnit.SECONDS); assertThat(coord.recoveryRequired()).isFalse();
        }
    }
    @ParameterizedTest @ValueSource(strings = {"used", "explicit", "corrupt", "version", "history", "registry", "initializing", "failed", "invalid"})
    void approvedDisplayCategoriesKeepSpecificCausesAndNeverExposeRawDiagnostics(String kind) throws Exception {
        String explicit = db.toString();
        if (kind.equals("used") || kind.equals("initializing") || kind.equals("failed")) {
            var id = UUID.randomUUID(); var state = kind.equals("used") ? DatabaseUsageRecord.State.READY : kind.equals("failed") ? DatabaseUsageRecord.State.FAILED : DatabaseUsageRecord.State.INITIALIZING;
            var e = new DatabaseUsageRecord.Event(id, DatabaseUsageRecord.Action.INITIALIZE, db.toString(), null, "SQL-secret-stage", kind.equals("failed") ? "SELECT diagnostic-secret" : null, Instant.now(), null);
            var r = new DatabaseUsageRecord(1, 0, state, kind.equals("used") ? db.toString() : null, kind.equals("used") ? List.of(db.toString()) : List.of(), id, List.of(e));
            Files.createDirectories(registry().getParent()); Files.write(registry(), RegistryCodec.encode(r));
        }
        if (kind.equals("corrupt")) Files.writeString(db, "SELECT diagnostic-secret");
        if (kind.equals("version")) { SqliteDatabase.initialize(db, Path.of(".")); new SqliteDatabase(db).transaction(true, c -> { try (var s = c.createStatement()) { s.execute("PRAGMA user_version=0"); } return null; }); }
        if (kind.equals("history")) { Files.createDirectory(home.resolve(".hanaawase")); explicit = null; }
        if (kind.equals("registry")) { Files.createDirectories(registry().getParent()); Files.writeString(registry(), "SELECT diagnostic-secret"); }
        if (kind.equals("invalid")) explicit = "";
        Map<String, String> titles = Map.of("used", "以前使用した保存データが見つかりません", "explicit", "指定した保存先にデータがありません", "corrupt", "保存データを正常に読み込めません", "version", "この保存データは現在のアプリでは使用できません", "history", "保存データの利用履歴を確認できません", "registry", "利用管理情報を確認できません", "initializing", "前回の準備が中断された可能性があります", "failed", "前回の準備に失敗した記録があります", "invalid", "保存先の設定を確認してください");
        try (var life = new ApplicationLifecycle(home, explicit)) {
            life.prepareInternalUsage(); var view = StartupView.of(life, new ReadinessGuard(life, coordinator()));
            assertThat(view.state()).isEqualTo("FAILED"); assertThat(view.title()).isEqualTo(titles.get(kind));
            assertThat(view.toString()).doesNotContain("SELECT", "diagnostic-secret", "SQL-secret-stage", "Exception", "initializing.db", "database-state.json");
            assertThat(view.ready()).isFalse();
        }
    }
}
