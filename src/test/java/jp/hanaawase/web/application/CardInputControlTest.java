package jp.hanaawase.web.application;

import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.SQLException;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import jp.hanaawase.io.RoundJsonReader;
import jp.hanaawase.persistence.GameService;
import jp.hanaawase.persistence.GameSnapshot;
import jp.hanaawase.persistence.SqliteDatabase;
import jp.hanaawase.web.lifecycle.ApplicationLifecycle;
import jp.hanaawase.web.lifecycle.ReadinessGuard;
import org.assertj.core.api.ThrowableAssert.ThrowingCallable;
import org.junit.jupiter.api.*;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.core.io.DefaultResourceLoader;
import org.springframework.mock.web.MockHttpSession;
import org.springframework.web.server.ResponseStatusException;

import static jp.hanaawase.web.application.InputModels.*;
import static jp.hanaawase.web.application.OperationStore.State.*;
import static jp.hanaawase.web.application.UpdateCoordinator.*;
import static jp.hanaawase.web.application.UpdateRejectedException.Reason.*;
import static org.assertj.core.api.Assertions.*;

/** P2-C30, 51–53, 63–65, 69, 76. Only the initial Q fixture writes a round. */
class CardInputControlTest {
    @TempDir Path root;
    private final DatabaseUpdateTest.MutableClock clock = new DatabaseUpdateTest.MutableClock();
    private final Caller owner = caller(new MockHttpSession());
    private final Caller other = caller(new MockHttpSession());
    private ApplicationLifecycle life;
    private ReadinessGuard guard;
    private RoundDraftService rounds;
    private CardInputService input;
    private Path path;
    private byte[] baseline;
    private DraftView origin;
    private UUID edit;

    private void boot() throws Exception {
        rounds = new RoundDraftService(clock);
        life = new ApplicationLifecycle(root.resolve("home"), path.toString());
        life.prepareInternalUsage();
        guard = new ReadinessGuard(life, rounds.coordinator());
        assertThat(guard.isReady()).isTrue();
        input = new CardInputService(guard, rounds, new DefaultResourceLoader());
    }

    @BeforeEach void openFixtures() throws Exception {
        Files.createDirectory(root.resolve("home"));
        path = root.resolve("game.db");
        var db = SqliteDatabase.initialize(path, Path.of("."));
        var cli = new GameService(path);
        var players = List.of(1L, 2L, 3L);
        for (String name : List.of("甲", "乙", "丙")) cli.registerPlayer(name);
        cli.startGame(6, players);
        var q = RoundJsonReader.read(Path.of("examples/round-1.json"));
        cli.saveRound(q, false);
        var base = new BaseSnapshot(db.transaction(false, c -> GameSnapshot.fingerprint(c, 1)));
        baseline = Files.readAllBytes(path);
        boot();
        rounds.coordinator().start(owner);
        // Simulate the N and E entry points with server-created seeds, without a resume/edit route.
        var start = rounds.prepareAction(owner, Action.NEXT_ROUND, Target.round(1, 2));
        var newSeed = new DraftSeed(1, 2, 6,
                new Input(players, List.of(), List.of(), null, Stage.NEW, null, true), base,
                new ReturnContext(Screen.S01, null, null, null, 0));
        UUID fresh = rounds.submit(owner, start, Action.NEXT_ROUND, null, new byte[0], command ->
                new Completion<>(CompletionKind.SUCCESS, rounds.drafts().createNew(command.update(), () -> newSeed))).value();
        input.select(owner, rounds.prepareForm(owner, fresh), "a", "b", List.of("1", "2"));
        input.select(owner, rounds.prepareForm(owner, fresh), "b", "c", List.of("5", "6", "7", "8"));
        var c = input.board(owner, fresh, "c").confirmation();
        input.confirmC(owner, c.form(), c.value());
        origin = input.board(owner, fresh, "confirm").draft();
        var open = rounds.prepareAction(owner, Action.START_EDIT, Target.round(1, 1));
        var saved = new Input(players, q.capturedCards().get(0).cardIds(), q.capturedCards().get(1).cardIds(),
                null, Stage.B_VALID, null, true);
        var seed = new DraftSeed(1, 1, 6, saved, base, new ReturnContext(Screen.S02, fresh, 1L, 2, 0));
        edit = rounds.submit(owner, open, Action.START_EDIT, null, new byte[0], command ->
                new Completion<>(CompletionKind.SUCCESS, rounds.drafts().createEdit(command.update(),
                        new DraftRef(fresh, origin.revision()), () -> seed))).value();
    }

    @AfterEach void close() throws Exception {
        if (life != null) life.close();
        if (baseline != null) assertThat(Files.readAllBytes(path)).isEqualTo(baseline);
    }

    private static void rejects(UpdateRejectedException.Reason reason, ThrowingCallable work) {
        assertThatThrownBy(work).isInstanceOfSatisfying(UpdateRejectedException.class,
                e -> assertThat(e.reasonCode()).isEqualTo(reason));
    }

    @ParameterizedTest @ValueSource(longs = {1_799_999, 1_800_000, 1_800_001})
    void editAndNewShareOneDeadlineIncludingUnacceptedConfirmation(long millis) throws Exception {
        var before = rounds.view(owner);
        clock.now = clock.now.plusMillis(1_799_999);
        var token = input.board(owner, edit, "c").confirmation();
        assertThat(input.board(owner, edit, "c").confirmation()).isSameAs(token);
        assertThat(rounds.status(owner, token.inquiryId()).state()).isEqualTo(UNACCEPTED);
        rejects(OTHER_OWNER, () -> input.confirmC(other, token.form(), token.value()));
        rejects(INVALID_TOKEN, () -> input.confirmC(owner, token.form(), "incorrect"));
        rejects(OTHER_OWNER, () -> rounds.coordinator().start(other));
        assertThat(rounds.view(owner).operation()).isEqualTo(before.operation());
        clock.now = before.operation().lastUsedAt().plusMillis(millis);
        if (millis < 1_800_000) {
            input.confirmC(owner, token.form(), token.value());
            assertThat(input.board(owner, edit, "confirm").selected()).hasSize(16);
            assertThat(rounds.view(owner).inputs().fresh()).isEqualTo(origin);
            assertThat(rounds.view(owner).operation().lastUsedAt()).isEqualTo(clock.now);
            return;
        }
        rejects(EXPIRED, () -> input.board(owner, edit, "c"));
        assertThat(rounds.view(owner).operation().ownership()).isEqualTo(UpdateView.Ownership.EXPIRED);
        assertThat(rounds.view(owner).operation().generation()).isEqualTo(before.operation().generation());
        rejects(EXPIRED, () -> input.confirmC(owner, token.form(), token.value()));
        assertThat(rounds.view(owner).operation().ownership()).isEqualTo(UpdateView.Ownership.NONE);
        rounds.coordinator().start(owner);
        assertThat(rounds.view(owner).inputs()).isEqualTo(new RoundDraftService.Inputs(null, null, null, List.of()));
        rejects(STALE, () -> input.confirmC(owner, token.form(), token.value()));
        rejects(INVALID_TOKEN, () -> rounds.cancelInquiry(owner, token.inquiryId()));
    }

    @Test void cancellingOnlyTheCurrentEditPreservesConfirmedOriginAndSavedRound() throws Exception {
        var old = input.board(owner, edit, "c").confirmation();
        clock.now = clock.now.plusSeconds(60);
        assertThat(input.select(owner, old.form(), "b", "c", List.of("17")).destination()).isEqualTo("b");
        assertThat(rounds.view(owner).operation().lastUsedAt()).isEqualTo(clock.now);
        assertThat(input.board(owner, edit, "b").selected()).containsExactly(17);
        var cancel = rounds.prepareForm(owner, edit);
        var frozen = rounds.prepareForm(owner, origin.id());
        var expected = rounds.view(owner);
        clock.now = clock.now.plusSeconds(60);
        rejects(STALE, () -> input.confirmC(owner, old.form(), old.value()));
        rejects(STALE, () -> input.cancelEdit(owner, old.form()));
        rejects(OTHER_OWNER, () -> input.cancelEdit(other, cancel));
        rejects(EDIT_BLOCKED, () -> input.board(owner, origin.id(), "a"));
        rejects(EDIT_BLOCKED, () -> input.confirmParticipants(owner, frozen, List.of(1L, 2L, 3L)));
        rejects(STALE, () -> input.confirmParticipants(owner, cancel, List.of(1L, 2L, 3L)));
        rejects(EDIT_BLOCKED, () -> input.select(owner, frozen, "a", "b", List.of()));
        rejects(EDIT_BLOCKED, () -> rounds.end(owner, frozen, true));
        for (var action : List.of(Action.START_EDIT, Action.NEXT_ROUND, Action.RESUME_GAME, Action.SUBSTITUTE))
            rejects(EDIT_BLOCKED, () -> rounds.prepareAction(owner, action, Target.round(1, 2)));
        assertThat(rounds.view(owner)).isEqualTo(expected);
        input.cancelEdit(owner, cancel);
        assertThat(rounds.view(owner).inputs().edit()).isNull();
        assertThat(input.board(owner, origin.id(), "confirm").draft()).isEqualTo(origin);
        rejects(STALE, () -> input.cancelEdit(owner, cancel));
        rejects(STALE, () -> input.select(owner, cancel, "a", "b", List.of()));
    }

    @ParameterizedTest @ValueSource(strings = {"history", "games", "substitute"})
    void leavingARetainsAnOddPendingSelectionOnlyOnNew(String destination) throws Exception {
        var selection = List.of("1", "2", "3");
        var editing = rounds.prepareForm(owner, edit);
        rejects(EDIT_BLOCKED, () -> input.select(owner, editing, "a", destination, selection));
        input.cancelEdit(owner, editing);
        var form = rounds.prepareForm(owner, origin.id());
        assertThatThrownBy(() -> input.select(owner, form, "b", destination, selection))
                .isInstanceOfSatisfying(ResponseStatusException.class, e -> assertThat(e.getStatusCode().value()).isEqualTo(400));
        var result = input.select(owner, form, "a", destination, selection);
        assertThat(result.destination()).isEqualTo(destination);
        assertThat(result.dialogVersion()).isNull();
        var board = input.board(owner, origin.id(), "a");
        assertThat(board.selected()).containsExactly(1, 2, 3);
        assertThat(board.dealer()).isEqualTo("B");
        var retained = board.draft().data();
        assertThat(retained.baseSnapshot()).isEqualTo(origin.data().baseSnapshot());
        assertThat(retained.input().aCardIds()).containsExactly(1, 2);
        assertThat(retained.input().bCardIds()).containsExactly(5, 6, 7, 8);
        assertThat(retained.input().confirmedRevision()).isEqualTo(origin.revision());
        rejects(STALE, () -> input.select(owner, form, "a", destination, List.of()));
        rejects(STALE, () -> input.board(owner, origin.id(), "confirm"));
        assertThat(rounds.view(owner).inputs().fresh()).isEqualTo(board.draft());
    }

    @Test void editApprovalCannotCrossToOriginOrSurviveExplicitInvalidation() throws Exception {
        var c = input.board(owner, edit, "c").confirmation();
        input.confirmC(owner, c.form(), c.value());
        var before = rounds.view(owner).inputs().edit().data().input();
        var change = List.of("1", "2", "17", "18");
        var version = input.select(owner, rounds.prepareForm(owner, edit), "a", "b", change).dialogVersion();
        var pending = input.board(owner, edit, "a", version.revision(), version.generation()).impact().token();
        var cancelled = input.board(owner, edit, "a").draft().data().input();
        assertThat(cancelled.pendingACardIds()).containsExactly(1, 2, 17, 18);
        assertThat(cancelled.aCardIds()).isEqualTo(before.aCardIds());
        assertThat(cancelled.bCardIds()).isEqualTo(before.bCardIds());
        assertThat(cancelled.confirmedRevision()).isEqualTo(before.confirmedRevision());
        var frozen = rounds.prepareForm(owner, origin.id());
        rejects(EDIT_BLOCKED, () -> input.approve(owner, frozen, pending.value()));
        rounds.cancelInquiry(owner, pending.inquiryId());
        rejects(STALE, () -> input.approve(owner, pending.form(), pending.value()));
        var next = input.select(owner, rounds.prepareForm(owner, edit), "a", "b", change).dialogVersion();
        var latest = input.board(owner, edit, "a", next.revision(), next.generation()).impact().token();
        rejects(INVALID_TOKEN, () -> input.approve(owner, latest.form(), pending.value()));
        input.approve(owner, latest.form(), latest.value());
        assertThat(input.board(owner, edit, "b").selected()).isEqualTo(before.bCardIds().subList(2, 16));
        assertThat(rounds.view(owner).inputs().fresh()).isEqualTo(origin);
        input.cancelEdit(owner, rounds.prepareForm(owner, edit));
        assertThat(input.board(owner, origin.id(), "confirm").draft()).isEqualTo(origin);
    }

    @Test void confirmedNewRoundIsBoundToTheServerVersionAndSeparateSaveAction() throws Exception {
        input.cancelEdit(owner, rounds.prepareForm(owner, edit));
        var page = input.board(owner, origin.id(), "confirm");
        var form = rounds.prepareForm(owner, origin.id());
        var current = page.draft();
        assertThat(form.version()).isEqualTo(new Version(page.operation().bootId(),
                page.operation().generation(), current.revision()));
        assertThat(current.mode()).isEqualTo(Mode.NEW);
        assertThat(current.data().totalRounds()).isEqualTo(6);
        assertThat(page.seats()).extracting("seatNo", "playerId", "nameAtGame")
                .containsExactly(tuple(1, 1L, "甲"), tuple(2, 2L, "乙"), tuple(3, 3L, "丙"));
        var master = guard.withDatabase(db -> new SqliteDatabase(db).transaction(false, connection -> {
            assertThat(GameSnapshot.fingerprint(connection, 1)).isEqualTo(current.data().baseSnapshot().fingerprint());
            return SqliteDatabase.loadMaster(connection);
        }));
        var round = CardSelection.confirmedRound(master, current);
        assertThat(round.gameId()).isOne();
        assertThat(round.roundNo()).isEqualTo(2);
        assertThat(round.capturedCards()).extracting("playerId").containsExactly(1L, 2L, 3L);
        assertThat(round.capturedCards().get(0).cardIds()).containsExactly(1, 2);
        assertThat(round.capturedCards().get(1).cardIds()).containsExactly(5, 6, 7, 8);
        assertThat(round.capturedCards().get(2).cardIds()).hasSize(42).isEqualTo(page.selected());
        var confirm = input.board(owner, origin.id(), "c").confirmation();
        var save = rounds.issue(owner, form, Action.SAVE_NEW);
        assertThat(save.value()).isNotEqualTo(confirm.value());
        rejects(STALE, () -> rounds.issue(owner, form, Action.SAVE_EDIT));
        rejects(INVALID_TOKEN, () -> input.confirmC(owner, form, save.value()));
        input.select(owner, form, "a", "setup", List.of("1", "2", "3"));
        rejects(STALE, () -> rounds.issue(owner, form, Action.SAVE_NEW));
        rejects(STALE, () -> rounds.cancelUnaccepted(owner, save));
        rejects(STALE, () -> input.board(owner, origin.id(), "confirm"));
        rejects(STALE, () -> CardSelection.confirmedRound(master, rounds.view(owner).inputs().fresh()));
        assertThat(rounds.view(owner).inputs().unaccepted()).isEmpty();
    }

    enum Fault { ROLLBACK, UNKNOWN_RESULT, REFLECTION }

    // Run a transaction that reads Q without saving anything. The common coordinator observes
    // the actual transaction boundary and the same draft remains available for comparison.
    private OperationStore.Status exerciseBoundary(OperationTokens.Issued issued, Fault fault,
            CountDownLatch entered, CountDownLatch release) throws Exception {
        return guard.withUpdateDatabase(db -> {
            var plan = new DatabaseUpdate<Integer>(() -> { }, () -> true, new JdbcUpdateTransaction(rounds.coordinator(), db),
                    c -> {
                        var count = GameService.game(c, 1).confirmedRoundCount();
                        entered.countDown();
                        try { assertThat(release.await(30, TimeUnit.SECONDS)).isTrue(); }
                        catch (InterruptedException e) { throw new AssertionError(e); }
                        if (fault == Fault.REFLECTION) return count;
                        if (fault == Fault.UNKNOWN_RESULT) {
                            // The coordinator cannot confirm a second ROLLBACK.
                            try (var statement = c.createStatement()) { statement.execute("ROLLBACK"); }
                        }
                        throw new SQLException("test interruption before commit");
                    }, count -> new OperationStore.Result("fixture", origin.data().returnContext()),
                    (update, count) -> { throw new IllegalStateException("test reflection failure"); });
            return rounds.updateDatabase(owner, issued.form(), issued.action(), issued.value(), new byte[0], plan);
        });
    }

    private void frozen(UpdateRejectedException.Reason reason, FormStore.Form form, FormStore.Form newForm) {
        var expected = rounds.view(owner);
        rejects(reason, () -> input.cancelEdit(owner, form));
        rejects(reason, () -> input.board(owner, edit, "c"));
        rejects(reason, () -> input.select(owner, form, "b", "c", List.of()));
        rejects(reason, () -> input.confirmC(owner, form, "old"));
        rejects(reason, () -> rounds.end(owner, newForm, true));
        rejects(reason, () -> rounds.coordinator().start(other));
        assertThat(rounds.view(owner)).isEqualTo(expected);
    }

    @ParameterizedTest @EnumSource(Fault.class)
    void inProgressProtectsBothSlotsAndOnlyConfirmedRollbackAllowsFurtherInput(Fault fault) throws Exception {
        var c = input.board(owner, edit, "c").confirmation();
        input.confirmC(owner, c.form(), c.value());
        var form = rounds.prepareForm(owner, edit);
        var newForm = rounds.prepareForm(owner, origin.id());
        var issued = rounds.issue(owner, form, Action.SAVE_EDIT);
        var before = rounds.view(owner);
        var entered = new CountDownLatch(1);
        var release = new CountDownLatch(1);
        try (var executor = Executors.newSingleThreadExecutor()) {
            var result = executor.submit(() -> exerciseBoundary(issued, fault, entered, release));
            try {
                assertThat(entered.await(30, TimeUnit.SECONDS)).isTrue();
                clock.now = clock.now.plusSeconds(31 * 60);
                assertThat(rounds.status(owner, issued.inquiryId()).state()).isEqualTo(IN_PROGRESS);
                assertThat(rounds.view(owner).inputs().edit()).isEqualTo(before.inputs().edit());
                frozen(BUSY, form, newForm);
            } finally { release.countDown(); }
            if (fault == Fault.ROLLBACK) {
                assertThat(result.get(30, TimeUnit.SECONDS).state()).isEqualTo(ROLLED_BACK);
                assertThat(rounds.view(owner).operation().lastUsedAt()).isEqualTo(clock.now);
                var updated = input.board(owner, edit, "confirm").draft();
                assertThat(updated.data().baseSnapshot()).isEqualTo(origin.data().baseSnapshot());
                assertThat(updated.data().input().aCardIds()).isEqualTo(before.inputs().edit().data().input().aCardIds());
                assertThat(updated.data().input().bCardIds()).isEqualTo(before.inputs().edit().data().input().bCardIds());
                rejects(STALE, () -> input.cancelEdit(owner, form));
                input.cancelEdit(owner, rounds.prepareForm(owner, edit));
                assertThat(rounds.view(owner).inputs().edit()).isNull();
                assertThat(rounds.view(owner).inputs().fresh()).isEqualTo(origin);
                return;
            }
            assertThatThrownBy(() -> result.get(30, TimeUnit.SECONDS))
                    .hasCauseInstanceOf(fault == Fault.REFLECTION ? IllegalStateException.class : UpdateRejectedException.class);
        }
        var status = rounds.status(owner, issued.inquiryId());
        assertThat(status.state()).isEqualTo(fault == Fault.REFLECTION ? COMMITTED : UNKNOWN);
        assertThat(status.recoveryRequired()).isTrue();
        assertThat(rounds.view(owner).operation().lastUsedAt()).isEqualTo(before.operation().lastUsedAt());
        frozen(RECOVERY_REQUIRED, form, newForm);
        assertThat(rounds.view(owner).inputs().fresh()).isEqualTo(origin);
        assertThat(rounds.view(owner).inputs().edit()).isEqualTo(before.inputs().edit());
        assertThat(new GameSetupService(guard, rounds).players(true)).hasSize(3);
        assertThat(rounds.status(owner, issued.inquiryId())).isEqualTo(status);
        restartAndReject(c);
        assertThat(rounds.status(owner, issued.inquiryId()).state()).isEqualTo(RECORD_UNKNOWN);
    }

    @Test void nonReadyAndRestartRejectUnconsumedConfirmation() throws Exception {
        restartAndReject(input.board(owner, edit, "c").confirmation());
    }

    private void restartAndReject(OperationTokens.Issued c) throws Exception {
        life.close();
        assertThat(life.state()).isEqualTo(ApplicationLifecycle.State.CLOSED);
        for (ThrowingCallable request : List.<ThrowingCallable>of(() -> input.cancelEdit(owner, c.form()),
                () -> input.board(owner, edit, "a"), () -> input.confirmC(owner, c.form(), c.value()),
                () -> input.select(owner, c.form(), "a", "b", List.of()))) {
            assertThatThrownBy(request).isInstanceOfSatisfying(ResponseStatusException.class,
                    e -> assertThat(e.getStatusCode().value()).isEqualTo(503));
        }
        boot();
        assertThat(rounds.view(owner).operation().bootId()).isNotEqualTo(c.form().version().bootId());
        assertThat(rounds.view(owner).operation().ownership()).isEqualTo(UpdateView.Ownership.NONE);
        rejects(NO_OWNER, () -> input.confirmC(owner, c.form(), c.value()));
        rounds.coordinator().start(owner);
        assertThat(rounds.view(owner).inputs()).isEqualTo(new RoundDraftService.Inputs(null, null, null, List.of()));
        rejects(STALE, () -> input.confirmC(owner, c.form(), c.value()));
        rejects(INVALID_TOKEN, () -> rounds.cancelInquiry(owner, c.inquiryId()));
        var game = guard.withDatabase(db -> new SqliteDatabase(db).transaction(false, conn -> GameService.game(conn, 1)));
        assertThat(game.confirmedRoundCount()).isOne();
    }
}
