package jp.hanaawase.web.application;

import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Proxy;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.SQLException;
import java.sql.Statement;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import jp.hanaawase.persistence.SqliteDatabase;
import jp.hanaawase.web.application.UpdateCoordinator.AcceptedUpdate;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.mock.web.MockHttpSession;

import static jp.hanaawase.web.application.InputModels.*;
import static jp.hanaawase.web.application.OperationStore.State.*;
import static jp.hanaawase.web.application.UpdateCoordinator.*;
import static jp.hanaawase.web.application.UpdateRejectedException.Reason.*;
import static org.assertj.core.api.Assertions.*;

/** Real isolated eight-table SQLite + fixed clock + deterministic latches. No application fault API. */
class DatabaseUpdateTest {
    enum Fault { NONE, BEFORE_DB, SQL_MIDDLE, BEFORE_COMMIT, ROLLBACK_CONFIRMED,
        COMMIT_ACK, COMMIT_NOT_APPLIED, ROLLBACK_ACK, CLOSE_ACK, RECORD, REFLECT, REFLECT_AFTER_RELEASE, PUBLICATION }
    private static final Instant ZERO = Instant.parse("2026-12-07T00:00:00Z");
    private static final byte[] BODY = "server-canonical-selection".getBytes(StandardCharsets.UTF_8);
    private final MutableClock clock = new MutableClock();
    private final Caller owner = caller(new MockHttpSession());
    private final Caller other = caller(new MockHttpSession());
    private final AtomicInteger calls = new AtomicInteger();
    private final AtomicInteger reflected = new AtomicInteger();
    private final AtomicInteger opened = new AtomicInteger();
    private final AtomicInteger closed = new AtomicInteger();
    private final List<String> events = new ArrayList<>();
    private RoundDraftService service;
    private UpdateCoordinator control;
    private Path database;
    private UUID draft;
    private Fault fault = Fault.NONE;

    static final class MutableClock extends Clock {
        volatile Instant now = ZERO;
        @Override public ZoneId getZone() { return ZoneOffset.UTC; }
        @Override public Clock withZone(ZoneId zone) { return this; }
        @Override public Instant instant() { return now; }
    }

    @BeforeEach void setup() throws Exception {
        Path parent = Path.of("build/phase2-verification/step05-2-D/DatabaseUpdateTest").toAbsolutePath();
        Files.createDirectories(parent);
        database = Files.createTempDirectory(parent, "run-").resolve("test.db");
        SqliteDatabase.initialize(database, Path.of(".")).transaction(true, c -> {
            try (var s = c.createStatement()) { s.executeUpdate("INSERT INTO players(player_name) VALUES('original')"); }
            return null;
        });
        service = new RoundDraftService(clock, coordinator -> new OperationStore(coordinator) {
            @Override Snapshot snapshot() {
                if (fault == Fault.PUBLICATION && reflected.get() > 0) throw new IllegalStateException("publication injection");
                return super.snapshot();
            }
            @Override void begin(AcceptedUpdate update, OperationTokens.Receipt receipt) {
                super.begin(update, receipt); events.add("accepted");
            }
            @Override void finish(AcceptedUpdate update, OperationTokens.Receipt receipt, State state, Result result) {
                events.add("record:" + state);
                if (fault == Fault.RECORD && state == COMMITTED) throw new IllegalStateException("record injection");
                super.finish(update, receipt, state, result);
            }
        });
        control = service.coordinator();
        control.start(owner);
        var form = service.prepareAction(owner, Action.NEXT_ROUND, Target.round(1, 1));
        draft = service.submit(owner, form, Action.NEXT_ROUND, null, BODY, command ->
                new Completion<>(CompletionKind.SUCCESS, service.drafts().createNew(command.update(), () -> seed(1)))).value();
        events.clear();
    }

    private DraftSeed seed(long game) {
        return new DraftSeed(game, 1, 12,
                new Input(List.of(1L, 2L, 3L), List.of(1, 2), List.of(5, 6, 7), List.of(3), Stage.A_VALID, null, true),
                new BaseSnapshot("a".repeat(64)), new ReturnContext(Screen.S02, null, game, 1, 100));
    }

    private OperationTokens.Issued token() {
        return service.issue(owner, service.prepareForm(owner, draft), Action.SAVE_NEW);
    }

    private Connection connection() throws SQLException {
        opened.incrementAndGet();
        Connection real = DriverManager.getConnection("jdbc:sqlite:" + database);
        return (Connection) Proxy.newProxyInstance(getClass().getClassLoader(), new Class<?>[]{Connection.class}, (proxy, method, args) -> {
            try {
                if (method.getName().equals("createStatement")) {
                    Statement realStatement = real.createStatement();
                    return Proxy.newProxyInstance(getClass().getClassLoader(), new Class<?>[]{Statement.class}, (sp, sm, sa) -> {
                        try {
                            if (sm.getName().equals("execute") && sa[0] instanceof String sql) {
                                events.add(sql);
                                if (sql.equals("COMMIT") && fault == Fault.COMMIT_NOT_APPLIED) throw new SQLException("commit unavailable");
                                Object value = sm.invoke(realStatement, sa);
                                if (sql.equals("COMMIT") && fault == Fault.COMMIT_ACK) throw new SQLException("commit acknowledgement lost");
                                if (sql.equals("ROLLBACK") && fault == Fault.ROLLBACK_ACK) throw new SQLException("rollback acknowledgement lost");
                                return value;
                            }
                            return sm.invoke(realStatement, sa);
                        } catch (InvocationTargetException wrapped) { throw wrapped.getCause(); }
                    });
                }
                if (method.getName().equals("close")) {
                    real.close(); closed.incrementAndGet(); events.add("closed");
                    if (fault == Fault.CLOSE_ACK) throw new SQLException("close acknowledgement lost");
                    return null;
                }
                return method.invoke(real, args);
            } catch (InvocationTargetException wrapped) { throw wrapped.getCause(); }
        });
    }

    private DatabaseUpdate<BaseSnapshot> plan(Runnable accepted, Runnable duringDb, Runnable beforeReflect) {
        return new DatabaseUpdate<>(() -> { }, () -> {
            accepted.run(); return fault != Fault.BEFORE_DB;
        }, new JdbcUpdateTransaction(control, this::connection), c -> {
            calls.incrementAndGet(); events.add("work");
            try (var s = c.createStatement()) {
                s.executeUpdate("UPDATE players SET player_name='changed' WHERE player_id=1");
                if (fault == Fault.SQL_MIDDLE) s.executeUpdate("INSERT INTO missing_table VALUES(1)");
                duringDb.run();
                s.executeUpdate("UPDATE players SET is_active=0 WHERE player_id=1");
            }
            // This snapshot is derived on the very connection performing the update.
            try (var s = c.createStatement(); var rows = s.executeQuery("SELECT player_name,is_active FROM players WHERE player_id=1")) {
                assertThat(rows.next()).isTrue();
                assertThat(rows.getString(1)).isEqualTo("changed");
                assertThat(rows.getInt(2)).isZero();
            }
            events.add("nextBaseSnapshot");
            if (fault == Fault.BEFORE_COMMIT || fault == Fault.ROLLBACK_CONFIRMED || fault == Fault.ROLLBACK_ACK) {
                throw new SQLException("work failure before commit");
            }
            return new BaseSnapshot("b".repeat(64));
        }, value -> new OperationStore.Result("1:1", new ReturnContext(Screen.S06, null, 1L, 1, 0)), (update, value) -> {
            events.add("reflect");
            beforeReflect.run();
            if (fault == Fault.REFLECT) throw new IllegalStateException("reflection injection");
            service.drafts().releaseSaved(update, draft);
            reflected.incrementAndGet();
            if (fault == Fault.REFLECT_AFTER_RELEASE) throw new IllegalStateException("post-release injection");
        });
    }

    private DatabaseUpdate<BaseSnapshot> plan() { return plan(() -> { }, () -> { }, () -> { }); }

    private OperationStore.Status run(OperationTokens.Issued token, DatabaseUpdate<BaseSnapshot> plan) {
        return service.updateDatabase(owner, token.form(), token.action(), token.value(), BODY, plan);
    }

    private List<String> logical() throws Exception {
        var result = new ArrayList<String>();
        try (Connection c = DriverManager.getConnection("jdbc:sqlite:" + database.toUri() + "?mode=ro")) {
            for (String table : List.of("cards", "players", "games", "game_players", "rounds", "round_results", "captured_cards", "round_yaku_results")) {
                try (var s = c.createStatement(); var rows = s.executeQuery("SELECT * FROM " + table + " ORDER BY 1,2")) {
                    result.add(table);
                    while (rows.next()) {
                        var row = new ArrayList<String>();
                        for (int n = 1; n <= rows.getMetaData().getColumnCount(); n++) row.add(rows.getString(n));
                        result.add(row.toString());
                    }
                }
            }
            try (var s = c.createStatement(); var rows = s.executeQuery("PRAGMA user_version")) {
                assertThat(rows.next()).isTrue(); result.add("version=" + rows.getInt(1));
            }
        }
        return result;
    }

    private void rejects(UpdateRejectedException.Reason reason, Runnable request) {
        assertThatThrownBy(request::run).isInstanceOfSatisfying(UpdateRejectedException.class,
                failure -> assertThat(failure.reasonCode()).isEqualTo(reason));
    }

    @Test void normalOrderClosesTransactionBeforeResultAndReleasesLockBeforeResponse() throws Exception {
        var token = token();
        var before = service.view(owner);
        assertThat(service.status(owner, token.inquiryId()).state()).isEqualTo(UNACCEPTED);
        var result = run(token, plan(() -> {
            assertThat(service.status(owner, token.inquiryId()).state()).isEqualTo(IN_PROGRESS);
            assertThat(control.view(owner).inProgress()).isTrue();
        }, () -> { }, () -> {
            assertThat(service.status(owner, token.inquiryId()).state()).isEqualTo(COMMITTED);
            rejects(BUSY, () -> control.start(other));
            assertThat(opened).hasValue(1); assertThat(closed).hasValue(1);
        }));
        events.add("response");
        assertThat(events).containsSubsequence("accepted", "BEGIN IMMEDIATE", "work", "nextBaseSnapshot", "COMMIT", "closed", "record:COMMITTED", "reflect", "response");
        assertThat(result.state()).isEqualTo(COMMITTED);
        assertThat(result.result().id()).isEqualTo("1:1");
        assertThat(service.view(owner).inputs().fresh()).isNull();
        assertThat(service.view(owner).inputs().unaccepted()).isEmpty();
        assertThat(control.view(owner).generation()).isEqualTo(before.operation().generation() + 1);
        assertThat(control.view(owner).inProgress()).isFalse();
        assertThat(logical()).contains("[1, changed, " + playerCreatedAt() + ", 0]");
        var after = service.view(owner);
        clock.now = ZERO.plusSeconds(60);
        assertThat(run(token, plan())).isEqualTo(result);
        assertThat(service.view(owner)).isEqualTo(after);
        assertThat(calls).hasValue(1); assertThat(reflected).hasValue(1);
        assertThat(opened).hasValue(1);
    }

    private String playerCreatedAt() throws Exception {
        try (var c = DriverManager.getConnection("jdbc:sqlite:" + database); var s = c.createStatement();
                var rows = s.executeQuery("SELECT created_at FROM players")) { rows.next(); return rows.getString(1); }
    }

    @ParameterizedTest @EnumSource(Fault.class)
    void independentFaultPositionsPreserveOrStopAccordingToObservedOutcome(Fault selected) throws Exception {
        fault = selected;
        var token = token();
        var before = service.view(owner);
        var dbBefore = logical();
        var revisionHandle = serverRevision();
        clock.now = ZERO.plusSeconds(120);
        boolean stopped = switch (selected) {
            case COMMIT_ACK, COMMIT_NOT_APPLIED, ROLLBACK_ACK, CLOSE_ACK, RECORD, REFLECT, REFLECT_AFTER_RELEASE, PUBLICATION -> true;
            default -> false;
        };
        if (stopped) assertThatThrownBy(() -> run(token, plan())).isInstanceOf(RuntimeException.class);
        else run(token, plan());
        var status = service.status(owner, token.inquiryId());
        var expected = switch (selected) {
            case BEFORE_DB -> REJECTED_BEFORE_EXECUTION;
            case SQL_MIDDLE, BEFORE_COMMIT, ROLLBACK_CONFIRMED -> ROLLED_BACK;
            case NONE, REFLECT, REFLECT_AFTER_RELEASE, PUBLICATION -> COMMITTED;
            default -> UNKNOWN;
        };
        assertThat(status.state()).isEqualTo(expected);
        assertThat(status.recoveryRequired()).isEqualTo(stopped);
        boolean committed = switch (selected) {
            case NONE, COMMIT_ACK, CLOSE_ACK, RECORD, REFLECT, REFLECT_AFTER_RELEASE, PUBLICATION -> true;
            default -> false;
        };
        if (committed) assertThat(logical()).isNotEqualTo(dbBefore);
        else assertThat(logical()).isEqualTo(dbBefore);
        assertThat(calls).hasValue(selected == Fault.BEFORE_DB ? 0 : 1);
        assertThat(opened).hasValue(selected == Fault.BEFORE_DB ? 0 : 1);
        assertThat(closed).hasValue(opened.get());
        assertThat(reflected).hasValue(selected == Fault.NONE || selected == Fault.REFLECT_AFTER_RELEASE || selected == Fault.PUBLICATION ? 1 : 0);
        if (selected != Fault.NONE) {
            assertThat(service.view(owner).inputs().fresh().data()).isEqualTo(before.inputs().fresh().data());
        }
        assertThat(control.view(owner).generation()).isEqualTo(before.operation().generation() + 1);
        assertThat(revisionValue(revisionHandle)).isEqualTo(before.inputs().fresh().revision() + 1);
        var tokenField = RoundDraftService.class.getDeclaredField("tokens"); tokenField.setAccessible(true);
        var pendingField = OperationTokens.class.getDeclaredField("pending"); pendingField.setAccessible(true);
        assertThat((java.util.Map<?, ?>) pendingField.get(tokenField.get(service))).isEmpty();
        if (!stopped && selected != Fault.NONE) {
            assertThat(service.view(owner).inputs().fresh().revision()).isEqualTo(before.inputs().fresh().revision() + 1);
            assertThat(control.view(owner).lastUsedAt()).isEqualTo(clock.now);
            assertThat(service.view(owner).inputs().unaccepted()).isEmpty();
            rejects(INVALID_TOKEN, () -> run(token, plan()));
            assertThat(calls).hasValue(selected == Fault.BEFORE_DB ? 0 : 1);
        }
        if (stopped) assertStopped(token, before);
        var stable = service.view(owner);
        var stableDb = logical();
        for (int i = 0; i < 3; i++) assertThat(service.status(owner, token.inquiryId())).isEqualTo(status);
        assertThat(service.view(owner)).isEqualTo(stable);
        assertThat(logical()).isEqualTo(stableDb);
        var hidden = service.status(other, token.inquiryId());
        assertThat(hidden.state()).isEqualTo(RECORD_UNKNOWN);
        assertThat(hidden.action()).isNull(); assertThat(hidden.target()).isNull(); assertThat(hidden.result()).isNull();
    }

    private void assertStopped(OperationTokens.Issued token, RoundDraftService.View before) throws Exception {
        var frozen = service.view(owner);
        var db = logical();
        clock.now = ZERO.plusSeconds(7200);
        // C48-03. A new operation must be rejected before looking up its form or
        // invoking work, even for an action different from the one that stopped us.
        for (Action action : Action.values()) {
            if (action.tokenRequired()) {
                rejects(RECOVERY_REQUIRED, () -> service.updateDatabase(owner, token.form(), action,
                        UUID.randomUUID().toString(), BODY, plan()));
            } else {
                rejects(RECOVERY_REQUIRED, () -> service.submit(owner, token.form(), action, null, BODY,
                        command -> { throw new AssertionError(action); }));
            }
        }
        for (Runnable mutation : List.<Runnable>of(
                () -> control.start(other), () -> control.start(owner),
                () -> control.end(owner, new SessionVersion(token.form().version().bootId(), control.view(owner).generation())),
                () -> service.prepareForm(owner, draft), () -> service.issue(owner, token.form(), token.action()),
                () -> service.cancelUnaccepted(owner, token),
                () -> service.submit(owner, token.form(), Action.DISCARD_NEW, null, BODY,
                        c -> new Completion<>(CompletionKind.SUCCESS, service.drafts().discardNew(c.update(), draft, true))))) {
            rejects(RECOVERY_REQUIRED, mutation);
        }
        assertThat(service.view(owner)).isEqualTo(frozen);
        assertThat(logical()).isEqualTo(db);
        assertThat(control.view(owner).lastUsedAt()).isEqualTo(before.operation().lastUsedAt());
    }

    @ParameterizedTest @ValueSource(strings = {"body", "action", "target", "form", "revision", "generation", "boot", "kind", "owner"})
    void committedTokenCannotBeReusedForDifferentRequestIdentity(String changed) {
        var token = token(); run(token, plan());
        var form = token.form(); var v = form.version();
        var submitted = new FormStore.Form(changed.equals("form") ? UUID.randomUUID() : form.id(),
                changed.equals("kind") ? FormStore.Kind.SETUP : form.kind(),
                changed.equals("target") ? Target.round(1, 2) : form.target(),
                new Version(changed.equals("boot") ? UUID.randomUUID() : v.bootId(),
                        v.generation() + (changed.equals("generation") ? 1 : 0), v.revision() + (changed.equals("revision") ? 1 : 0)));
        rejects(changed.equals("owner") ? OTHER_OWNER : INVALID_TOKEN, () -> service.updateDatabase(
                changed.equals("owner") ? other : owner, submitted, changed.equals("action") ? Action.SAVE_EDIT : token.action(),
                token.value(), changed.equals("body") ? new byte[]{0} : BODY, plan()));
        assertThat(calls).hasValue(1);
        assertThat(control.view(owner).recoveryRequired()).isFalse();
    }

    @Test void rollbackRetryNeedsLatestFormAndTokenAndRevalidatesCurrentBase() throws Exception {
        fault = Fault.SQL_MIDDLE;
        var old = token(); var before = logical(); run(old, plan());
        assertThat(logical()).isEqualTo(before);
        rejects(INVALID_TOKEN, () -> run(old, plan()));
        rejects(INVALID_TOKEN, () -> service.updateDatabase(owner, old.form(), old.action(),
                old.value(), new byte[0], plan()));
        var latest = token();
        assertThat(latest.form().version().revision()).isEqualTo(old.form().version().revision() + 1);
        assertThat(latest.form().version().generation()).isEqualTo(old.form().version().generation() + 1);
        assertThat(latest.value()).isNotEqualTo(old.value());
        fault = Fault.NONE;
        var normal = plan(); var checked = new AtomicInteger();
        var retry = new DatabaseUpdate<>(() -> {
            try { assertThat(logical()).isEqualTo(before); checked.incrementAndGet(); }
            catch (Exception failure) { throw new IllegalStateException(failure); }
        }, normal.validInput(), normal.transaction(), normal.work(), normal.result(), normal.reflect());
        assertThat(run(latest, retry).state()).isEqualTo(COMMITTED);
        assertThat(checked).hasValue(1); assertThat(calls).hasValue(2);
        assertThat(service.status(owner, old.inquiryId()).state()).isEqualTo(RECORD_UNKNOWN);
    }

    @ParameterizedTest @ValueSource(strings = {"accepted", "db", "reflect"})
    void concurrentRequestsNeverWaitOrRunLaterAndReadsStayPure(String phase) throws Exception {
        var token = token(); var before = service.view(owner); var dbBefore = logical();
        var reached = new CountDownLatch(1); var release = new CountDownLatch(1);
        Runnable pause = () -> { reached.countDown(); await(release); };
        var work = plan(phase.equals("accepted") ? pause : () -> { }, phase.equals("db") ? pause : () -> { },
                phase.equals("reflect") ? pause : () -> { });
        try (var executor = Executors.newSingleThreadExecutor()) {
            var first = executor.submit(() -> run(token, work));
            try {
                assertThat(reached.await(5, TimeUnit.SECONDS)).isTrue();
                clock.now = ZERO.plusSeconds(1860);
                var frozen = service.view(owner);
                var status = service.status(owner, token.inquiryId());
                assertThat(status.state()).isEqualTo(phase.equals("reflect") ? COMMITTED : IN_PROGRESS);
                assertThat(logical().equals(dbBefore)).isEqualTo(!phase.equals("reflect"));
                long start = System.nanoTime();
                rejects(BUSY, () -> run(token, plan()));
                rejects(BUSY, () -> service.updateDatabase(owner, token.form(), token.action(),
                        token.value(), new byte[0], plan()));
                rejects(BUSY, () -> control.start(other));
                rejects(BUSY, () -> service.prepareForm(owner, draft));
                rejects(BUSY, () -> service.cancelUnaccepted(owner, token));
                assertThat(System.nanoTime() - start).isLessThan(TimeUnit.SECONDS.toNanos(2));
                for (int i = 0; i < 5; i++) {
                    assertThat(service.status(owner, token.inquiryId())).isEqualTo(status);
                    assertThat(service.view(owner)).isEqualTo(frozen);
                }
                assertThat(control.view(owner).lastUsedAt()).isEqualTo(before.operation().lastUsedAt());
            } finally { release.countDown(); }
            assertThat(first.get(5, TimeUnit.SECONDS).state()).isEqualTo(COMMITTED);
        }
        assertThat(calls).hasValue(1); assertThat(reflected).hasValue(1);
        assertThat(control.view(owner).lastUsedAt()).isEqualTo(clock.now);
        assertThat(service.view(owner).inputs().fresh()).isNull();
        assertThat(service.status(owner, token.inquiryId()).state()).isEqualTo(COMMITTED);
    }

    static void await(CountDownLatch latch) {
        try { if (!latch.await(5, TimeUnit.SECONDS)) throw new IllegalStateException("Latch timeout"); }
        catch (InterruptedException interrupted) { Thread.currentThread().interrupt(); throw new IllegalStateException(interrupted); }
    }

    @ParameterizedTest @ValueSource(booleans = {true, false})
    void cancellationAndDelayedRequestHaveExactlyOneWinner(boolean cancelFirst) throws Exception {
        var token = token(); var dbBefore = logical();
        if (cancelFirst) {
            service.cancelUnaccepted(owner, token);
            rejects(STALE, () -> run(token, plan()));
            assertThat(service.status(owner, token.inquiryId()).state()).isEqualTo(RECORD_UNKNOWN);
            assertThat(logical()).isEqualTo(dbBefore); assertThat(calls).hasValue(0);
            var latest = token(); assertThat(latest.value()).isNotEqualTo(token.value());
            assertThat(run(latest, plan()).state()).isEqualTo(COMMITTED);
        } else {
            var reached = new CountDownLatch(1); var release = new CountDownLatch(1);
            try (var executor = Executors.newSingleThreadExecutor()) {
                var first = executor.submit(() -> run(token, plan(() -> { reached.countDown(); await(release); }, () -> { }, () -> { })));
                try {
                    assertThat(reached.await(5, TimeUnit.SECONDS)).isTrue();
                    rejects(BUSY, () -> service.cancelUnaccepted(owner, token));
                } finally { release.countDown(); }
                first.get(5, TimeUnit.SECONDS);
            }
            rejects(STALE, () -> service.cancelUnaccepted(owner, token));
            assertThat(run(token, plan()).state()).isEqualTo(COMMITTED);
        }
        assertThat(calls).hasValue(1); assertThat(reflected).hasValue(1);
    }

    @Test void htmlFailureAfterUnlockDoesNotChangeSuccessOrReexecute() {
        var token = token(); run(token, plan());
        var after = service.view(owner);
        assertThat(control.view(owner).inProgress()).isFalse();
        assertThatThrownBy(() -> { throw new IllegalStateException("HTML rendering failed"); }).isInstanceOf(IllegalStateException.class);
        for (int n = 0; n < 3; n++) {
            assertThat(service.status(owner, token.inquiryId()).state()).isEqualTo(COMMITTED);
            assertThat(run(token, plan()).state()).isEqualTo(COMMITTED);
        }
        assertThat(service.view(owner)).isEqualTo(after);
        assertThat(calls).hasValue(1); assertThat(reflected).hasValue(1);
    }

    @Test void nonexistentDatabaseIsExecutionBeforeRejectionAndNeverCreatesFile() {
        var token = token(); var normal = plan(); Path missing = database.resolveSibling("absent.db");
        var absent = new DatabaseUpdate<>(normal.admission(), normal.validInput(), new JdbcUpdateTransaction(control, missing),
                normal.work(), normal.result(), normal.reflect());
        assertThat(run(token, absent).state()).isEqualTo(REJECTED_BEFORE_EXECUTION);
        assertThat(missing).doesNotExist(); assertThat(calls).hasValue(0);
        assertThat(control.view(owner).recoveryRequired()).isFalse();
    }

    @Test void onlyRunningAndMostRecentEndedRecordSurviveThreeOperations() throws Exception {
        var first = token(); run(first, plan());
        var second = service.issue(owner, service.prepareAction(owner, Action.RENAME_PLAYER, Target.player(1)), Action.RENAME_PLAYER);
        var normal = plan();
        var noDraft = new DatabaseUpdate<>(normal.admission(), normal.validInput(), normal.transaction(), normal.work(), normal.result(),
                (AcceptedUpdate update, BaseSnapshot value) -> reflected.incrementAndGet());
        run(second, noDraft);
        assertThat(service.status(owner, first.inquiryId()).state()).isEqualTo(RECORD_UNKNOWN);
        var third = service.issue(owner, service.prepareAction(owner, Action.RENAME_PLAYER, Target.player(1)), Action.RENAME_PLAYER);
        var reached = new CountDownLatch(1); var release = new CountDownLatch(1);
        var paused = new DatabaseUpdate<>(noDraft.admission(), () -> { reached.countDown(); await(release); return true; },
                noDraft.transaction(), noDraft.work(), noDraft.result(), noDraft.reflect());
        try (var executor = Executors.newSingleThreadExecutor()) {
            var running = executor.submit(() -> run(third, paused));
            try {
                assertThat(reached.await(5, TimeUnit.SECONDS)).isTrue();
                var records = store().snapshot();
                assertThat(records.running().inquiryId()).isEqualTo(third.inquiryId());
                assertThat(records.last().inquiryId()).isEqualTo(second.inquiryId());
                assertThat(service.status(owner, second.inquiryId()).state()).isEqualTo(COMMITTED);
                assertThat(service.status(owner, third.inquiryId()).state()).isEqualTo(IN_PROGRESS);
            } finally { release.countDown(); }
            running.get(5, TimeUnit.SECONDS);
        }
        assertThat(store().snapshot().running()).isNull();
        assertThat(store().snapshot().last().inquiryId()).isEqualTo(third.inquiryId());
        assertThat(service.status(owner, second.inquiryId()).state()).isEqualTo(RECORD_UNKNOWN);
        var after = logical();
        assertThatThrownBy(() -> run(first, plan())).isInstanceOf(UpdateRejectedException.class);
        assertThat(logical()).isEqualTo(after);
        assertThat(calls).hasValue(3);
        // Record structure contains no draft, selection, snapshot, request bytes, plan, or callback.
        Class<?> record = java.util.Arrays.stream(OperationStore.class.getDeclaredClasses())
                .filter(type -> type.getSimpleName().equals("Record")).findFirst().orElseThrow();
        assertThat(java.util.Arrays.stream(record.getRecordComponents()).map(java.lang.reflect.RecordComponent::getName))
                .containsExactly("owner", "receipt", "state", "result");
    }

    private OperationStore store() throws Exception {
        var field = RoundDraftService.class.getDeclaredField("operations"); field.setAccessible(true);
        return (OperationStore) field.get(service);
    }

    private Revision serverRevision() throws Exception {
        var field = DraftStore.class.getDeclaredField("fresh"); field.setAccessible(true);
        return ((DraftStore.Entry) field.get(service.drafts())).revision;
    }

    private long revisionValue(Revision revision) throws Exception {
        var field = Revision.class.getDeclaredField("value"); field.setAccessible(true);
        return field.getLong(revision);
    }

    @Test void missingRequiredAcceptedRecordStopsAtMutationEntranceWithoutInquiryRepair() throws Exception {
        var token = token(); run(token, plan());
        var field = OperationStore.class.getDeclaredField("last"); field.setAccessible(true); field.set(store(), null);
        var before = control.view(owner);
        // Reads use the previously published immutable state and cannot repair or detect-and-mutate.
        service.status(owner, token.inquiryId());
        assertThat(control.view(owner)).isEqualTo(before);
        clock.now = ZERO.plusSeconds(7200);
        rejects(RECOVERY_REQUIRED, () -> run(token, plan()));
        rejects(RECOVERY_REQUIRED, () -> service.prepareAction(owner, Action.RENAME_PLAYER, Target.player(1)));
        assertThat(service.status(owner, token.inquiryId()).state()).isEqualTo(RECORD_UNKNOWN);
        assertThat(control.view(owner).recoveryRequired()).isTrue();
        rejects(RECOVERY_REQUIRED, () -> run(token, plan()));
        assertThat(calls).hasValue(1);
    }

    @Test void stoppedCommittedReplayOnlyReturnsExistingDestinationAndNeverReflectsAgain() {
        fault = Fault.REFLECT;
        var token = token(); assertThatThrownBy(() -> run(token, plan())).isInstanceOf(IllegalStateException.class);
        var before = service.view(owner);
        clock.now = ZERO.plusSeconds(7200);
        var result = run(token, plan());
        assertThat(result.state()).isEqualTo(COMMITTED); assertThat(result.recoveryRequired()).isTrue();
        assertThat(result.result().destination().screen()).isEqualTo(Screen.S06);
        assertThat(service.view(owner)).isEqualTo(before);
        assertThat(calls).hasValue(1); assertThat(reflected).hasValue(0);
    }

    @Test void rebootHasNewBootAndNoDraftOrOperationHistoryAndRejectsOldPost() throws Exception {
        var token = token(); run(token, plan()); var db = logical();
        var rebooted = new RoundDraftService(clock); var boot = rebooted.coordinator();
        assertThat(boot.view(owner).bootId()).isNotEqualTo(control.view(owner).bootId());
        boot.start(owner);
        assertThat(rebooted.view(owner).inputs().fresh()).isNull();
        assertThat(rebooted.view(owner).inputs().edit()).isNull();
        assertThat(rebooted.view(owner).inputs().unaccepted()).isEmpty();
        assertThat(rebooted.status(owner, token.inquiryId()).state()).isEqualTo(RECORD_UNKNOWN);
        var latest = rebooted.prepareSetup(owner);
        var issued = rebooted.issue(owner, latest, Action.REGISTER_PLAYER);
        rejects(STALE, () -> rebooted.updateDatabase(owner, token.form(), token.action(), token.value(), BODY, plan()));
        assertThat(logical()).isEqualTo(db); assertThat(calls).hasValue(1);
        assertThat(issued.value()).isNotEqualTo(token.value());
    }

    @Test void normalExpiryLosesOwnershipAndOldTokenButDoesNotTurnAcceptedRecordIntoUnaccepted() {
        fault = Fault.BEFORE_COMMIT;
        var token = token(); run(token, plan());
        clock.now = ZERO.plusSeconds(1800);
        assertThat(service.status(owner, token.inquiryId()).state()).isEqualTo(RECORD_UNKNOWN);
        rejects(EXPIRED, () -> run(token, plan()));
        assertThat(service.view(owner).inputs().fresh()).isNull();
        control.start(other);
        assertThat(service.status(other, token.inquiryId()).state()).isEqualTo(RECORD_UNKNOWN);
        assertThatThrownBy(() -> run(token, plan())).isInstanceOf(UpdateRejectedException.class);
        assertThat(calls).hasValue(1);
        assertThat(control.view(other).recoveryRequired()).isFalse();
    }

    @ParameterizedTest @EnumSource(value = Action.class, names = {"REGISTER_PLAYER", "RENAME_PLAYER", "DEACTIVATE_PLAYER", "START_GAME",
            "SAVE_NEW", "SAVE_EDIT", "DELETE_ROUND", "SUBSTITUTE"})
    void everyDbActionUsesTheSameReceiptAndReplayContractWithSyntheticSql(Action action) throws Exception {
        var form = service.prepareAction(owner, action, action == Action.SAVE_NEW || action == Action.SAVE_EDIT
                || action == Action.DELETE_ROUND ? Target.round(1, 1) : Target.player(1));
        var token = service.issue(owner, form, action); var normal = plan();
        var atReflection = new CountDownLatch(1);
        var resume = new CountDownLatch(1);
        var noDraft = new DatabaseUpdate<>(normal.admission(), normal.validInput(), normal.transaction(), normal.work(), normal.result(),
                (AcceptedUpdate update, BaseSnapshot value) -> {
                    events.add("reflect");
                    atReflection.countDown();
                    await(resume);
                    reflected.incrementAndGet();
                });
        try (var executor = Executors.newSingleThreadExecutor()) {
            var first = executor.submit(() -> run(token, noDraft));
            try {
                assertThat(atReflection.await(5, TimeUnit.SECONDS)).isTrue();
                assertThat(service.status(owner, token.inquiryId()).state()).isEqualTo(COMMITTED);
                assertThat(closed).hasValue(1);
                rejects(BUSY, () -> run(token, noDraft));
                rejects(BUSY, () -> control.start(other));
                rejects(BUSY, () -> service.prepareForm(owner, draft));
                assertThat(reflected).hasValue(0);
            } finally { resume.countDown(); }
            assertThat(first.get(5, TimeUnit.SECONDS).state()).isEqualTo(COMMITTED);
        }
        events.add("response");
        assertThat(events).containsSubsequence("accepted", "BEGIN IMMEDIATE", "work", "nextBaseSnapshot",
                "COMMIT", "closed", "record:COMMITTED", "reflect", "response");
        assertThat(control.view(owner).inProgress()).isFalse();
        assertThat(run(token, noDraft).state()).isEqualTo(COMMITTED);
        assertThat(calls).hasValue(1); assertThat(reflected).hasValue(1);
    }

    @ParameterizedTest @ValueSource(booleans = {true, false})
    void nextBaseIsSameTransactionTemporaryValueAppliedOnlyAfterCommitAndEditAloneReleased(boolean success) {
        DraftView origin = service.view(owner).inputs().fresh();
        DraftRef ref = new DraftRef(origin.id(), origin.revision());
        var editForm = service.prepareAction(owner, Action.START_EDIT, Target.round(1, 1));
        UUID edit = service.submit(owner, editForm, Action.START_EDIT, null, BODY, command ->
                new Completion<>(CompletionKind.SUCCESS, service.drafts().createEdit(command.update(), ref, () -> seed(1)))).value();
        var token = service.issue(owner, service.prepareForm(owner, edit), Action.SAVE_EDIT);
        if (!success) fault = Fault.BEFORE_COMMIT;
        var normal = plan();
        var rebase = new DatabaseUpdate<>(normal.admission(), normal.validInput(), normal.transaction(), normal.work(), normal.result(),
                (AcceptedUpdate update, BaseSnapshot value) -> {
                    assertThat(events).containsSubsequence("nextBaseSnapshot", "COMMIT", "closed", "record:COMMITTED");
                    service.drafts().applyNextBase(update, ref, value);
                    service.drafts().releaseSaved(update, edit); reflected.incrementAndGet();
                });
        var result = run(token, rebase);
        if (success) {
            assertThat(result.state()).isEqualTo(COMMITTED);
            assertThat(service.view(owner).inputs().edit()).isNull();
            assertThat(service.view(owner).inputs().fresh().data().baseSnapshot()).isEqualTo(new BaseSnapshot("b".repeat(64)));
            assertThat(service.view(owner).inputs().fresh().data().input()).isEqualTo(origin.data().input());
            assertThat(service.view(owner).inputs().fresh().revision()).isEqualTo(ref.revision() + 1);
        } else {
            assertThat(result.state()).isEqualTo(ROLLED_BACK);
            assertThat(service.view(owner).inputs().fresh()).isEqualTo(origin);
            assertThat(service.view(owner).inputs().edit()).isNotNull(); assertThat(reflected).hasValue(0);
        }
    }

    @Test void admissionRejectionDoesNotConsumeTokenAdvanceVersionsOrOpenDb() {
        var token = token(); var before = service.view(owner); var normal = plan();
        var refused = new DatabaseUpdate<>(() -> { throw new UpdateRejectedException(STALE); }, normal.validInput(),
                normal.transaction(), normal.work(), normal.result(), normal.reflect());
        rejects(STALE, () -> run(token, refused));
        assertThat(service.view(owner)).isEqualTo(before);
        assertThat(service.status(owner, token.inquiryId()).state()).isEqualTo(UNACCEPTED);
        assertThat(opened).hasValue(0); assertThat(calls).hasValue(0);
        assertThat(run(token, normal).state()).isEqualTo(COMMITTED);
    }

    @Test void productionTransactionConstructorUsesExistingDbAndTheSameConfirmedOutcome() {
        var token = token(); var normal = plan();
        var productionTx = new DatabaseUpdate<>(normal.admission(), normal.validInput(), new JdbcUpdateTransaction(control, database),
                normal.work(), normal.result(), normal.reflect());
        assertThat(run(token, productionTx).state()).isEqualTo(COMMITTED);
        assertThat(calls).hasValue(1); assertThat(reflected).hasValue(1);
    }

    @Test void resultDescriptionFailureAfterCommitStopsWithoutDraftReflection() throws Exception {
        var token = token(); var normal = plan(); var before = logical();
        var failedResult = new DatabaseUpdate<BaseSnapshot>(normal.admission(), normal.validInput(), normal.transaction(), normal.work(),
                value -> { throw new IllegalStateException("result projection failure"); }, normal.reflect());
        assertThatThrownBy(() -> run(token, failedResult)).isInstanceOf(IllegalStateException.class);
        assertThat(logical()).isNotEqualTo(before);
        assertThat(service.status(owner, token.inquiryId()).state()).isEqualTo(UNKNOWN);
        assertThat(control.view(owner).recoveryRequired()).isTrue();
        assertThat(reflected).hasValue(0); assertThat(calls).hasValue(1);
    }

    @Test void connectionFactoryCleanupUnconfirmedStopsBeforeAnyWork() throws Exception {
        var token = token(); var normal = plan();
        var transaction = new JdbcUpdateTransaction(control, () -> {
            throw new SQLException("cleanup unconfirmed", "CONNECTION_CLEANUP_UNCONFIRMED");
        });
        var failed = new DatabaseUpdate<>(normal.admission(), normal.validInput(), transaction,
                normal.work(), normal.result(), normal.reflect());
        assertThatThrownBy(() -> run(token, failed)).isInstanceOf(RuntimeException.class);
        assertThat(service.status(owner, token.inquiryId()).state()).isEqualTo(UNKNOWN);
        assertThat(control.view(owner).recoveryRequired()).isTrue();
        assertThat(calls).hasValue(0);
    }

    @Test void committedOnlyDraftOperationsCannotRunInAnInputCallback() {
        var form = service.prepareForm(owner, draft);
        assertThatThrownBy(() -> service.submit(owner, form, Action.UPDATE_INPUT, null, BODY, command -> {
            service.drafts().releaseSaved(command.update(), draft);
            return new Completion<>(CompletionKind.SUCCESS, null);
        })).isInstanceOf(IllegalStateException.class);
        assertThat(service.view(owner).inputs().fresh()).isNotNull();
        assertThat(control.view(owner).recoveryRequired()).isTrue();
        assertThat(calls).hasValue(0);
    }

    @ParameterizedTest @ValueSource(strings = {"success", "rollback", "unknown", "reflection"})
    void replacingNewNeverDisposesOldInputBeforeCommitAndResultFinalization(String mode) throws Exception {
        var before = service.view(owner).inputs().fresh();
        var ref = new DraftRef(before.id(), before.revision());
        var form = service.prepareAction(owner, Action.START_GAME, Target.game(2));
        var token = service.issue(owner, form, Action.START_GAME);
        fault = switch (mode) { case "rollback" -> Fault.BEFORE_COMMIT; case "unknown" -> Fault.COMMIT_ACK; default -> Fault.NONE; };
        var normal = plan();
        var replacement = new DatabaseUpdate<>(normal.admission(), () -> {
            service.drafts().validateNewReference(ref); return true;
        }, normal.transaction(), normal.work(), normal.result(), (AcceptedUpdate update, BaseSnapshot value) -> {
            assertThat(service.status(owner, token.inquiryId()).state()).isEqualTo(COMMITTED);
            assertThat(service.view(owner).inputs().fresh()).isEqualTo(before);
            service.drafts().replaceNew(update, ref, Target.round(2, 1), true, () -> {
                if (mode.equals("reflection")) throw new IllegalStateException("new draft preparation failure");
                return seed(2);
            }); reflected.incrementAndGet();
        });
        if (mode.equals("unknown") || mode.equals("reflection")) {
            assertThatThrownBy(() -> run(token, replacement)).isInstanceOf(RuntimeException.class);
            assertThat(control.view(owner).recoveryRequired()).isTrue();
        } else run(token, replacement);
        if (mode.equals("success")) {
            assertThat(service.view(owner).inputs().fresh().id()).isNotEqualTo(before.id());
            assertThat(service.view(owner).inputs().fresh().data()).isEqualTo(seed(2));
            assertThat(service.view(owner).inputs().edit()).isNull();
            assertThat(reflected).hasValue(1);
        } else {
            assertThat(service.view(owner).inputs().fresh()).isEqualTo(before);
            assertThat(reflected).hasValue(0);
        }
        assertThat(calls).hasValue(1);
    }
}
