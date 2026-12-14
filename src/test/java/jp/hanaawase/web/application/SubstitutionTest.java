package jp.hanaawase.web.application;

import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Proxy;
import java.nio.file.Files;
import java.sql.Connection;
import java.sql.SQLException;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.stream.IntStream;
import jp.hanaawase.persistence.GameService;
import jp.hanaawase.persistence.ValidatedDatabase;
import jp.hanaawase.web.application.SubstitutionService.Choice;
import org.assertj.core.api.ThrowableAssert.ThrowingCallable;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.mock.web.MockHttpSession;
import org.springframework.web.server.ResponseStatusException;

import static jp.hanaawase.web.application.InputModels.*;
import static jp.hanaawase.web.application.OperationStore.State.*;
import static jp.hanaawase.web.application.UpdateCoordinator.*;
import static jp.hanaawase.web.application.UpdateRejectedException.Reason.*;
import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.*;

class SubstitutionTest extends RoundSaveFixture {
    private enum Fault { NONE, RECORD, PUBLICATION, HOLD }
    private final Caller owner = caller(new MockHttpSession());
    private final CountDownLatch reached = new CountDownLatch(1);
    private final CountDownLatch resume = new CountDownLatch(1);
    private Fault fault = Fault.NONE;
    private RoundDraftService rounds;
    private SubstitutionService service;
    private DraftView original;

    @BeforeEach void prepare() throws Exception {
        games.registerPlayer("D");
        rounds = new RoundDraftService(new DatabaseUpdateTest.MutableClock(), control -> new OperationStore(control) {
            @Override void finish(UpdateCoordinator.AcceptedUpdate update, OperationTokens.Receipt receipt, State state, Result result) {
                assertThat(database.hasOpenConnections()).isFalse();
                if (state == COMMITTED && fault != Fault.NONE) {
                    assertThat(rounds.drafts().find(original.id()).data).isEqualTo(original.data());
                    if (fault == Fault.RECORD) throw new IllegalStateException("record injection");
                    if (fault == Fault.HOLD) {
                        reached.countDown();
                        try { assertThat(resume.await(20, TimeUnit.SECONDS)).isTrue(); }
                        catch (InterruptedException interrupted) { throw new AssertionError(interrupted); }
                    }
                }
                super.finish(update, receipt, state, result);
            }

            @Override Snapshot snapshot() {
                var snapshot = super.snapshot();
                if (fault == Fault.PUBLICATION && snapshot.last() != null && snapshot.last().state() == COMMITTED
                        && rounds.drafts().find(original.id()).data.input().playersBySeat().contains(4L)) {
                    fault = Fault.NONE;
                    throw new IllegalStateException("publication injection");
                }
                return snapshot;
            }
        });
        service = new SubstitutionService(rounds);
        rounds.coordinator().start(owner);
    }

    private void begin() throws Exception {
        var q = confirmed(IntStream.rangeClosed(1, 16).boxed().toList(), IntStream.rangeClosed(17, 32).boxed().toList()).data();
        var input = new Input(players, q.input().aCardIds(), q.input().bCardIds(), null, Stage.C_CONFIRMED, 0L, true);
        var seed = new DraftSeed(gameId, q.roundNo(), q.totalRounds(), input, q.baseSnapshot(), q.returnContext());
        var start = rounds.prepareAction(owner, Action.NEXT_ROUND, seed.target());
        rounds.submit(owner, start, Action.NEXT_ROUND, null, new byte[0], cmd ->
                new Completion<>(CompletionKind.SUCCESS, rounds.drafts().createNew(cmd.update(), () -> seed)));
        original = current();
    }

    private DraftView current() { return rounds.view(owner).inputs().fresh(); }
    private SubstitutionService.Board board() { return service.board(owner, database, original.id(), 2); }
    private OperationStore.Status change(OperationTokens.Issued token, long player) {
        return service.change(owner, database, token.form(), token.value(), token.inquiryId(), new Choice(2, player, true));
    }

    private static void rejects(UpdateRejectedException.Reason reason, ThrowingCallable work) {
        assertThatThrownBy(work).isInstanceOfSatisfying(UpdateRejectedException.class,
                e -> assertThat(e.reasonCode()).isEqualTo(reason));
    }

    @Test void onlyTheChangedSeatLosesItsOwnPendingAndAppliedCards() {
        var a = List.of(1, 2);
        var b = List.of(3, 4);
        var pendingA = List.of(1, 1, 99);
        var pendingB = List.of(3);
        var old = new Input(players, a, b, pendingA, pendingB, Stage.C_CONFIRMED, 7L, true, "E04");
        for (int seat : List.of(1, 2, 3)) {
            assertThat(SubstitutionService.replace(old, new Choice(seat, players.get(seat - 1), false))).isSameAs(old);
            rejects(APPROVAL_REQUIRED, () -> SubstitutionService.replace(old, new Choice(seat, 4, false)));
        }
        assertThat(SubstitutionService.replace(old, new Choice(1, 4, true))).isEqualTo(
                new Input(List.of(4L, 1L, 2L), List.of(), b, null, pendingB, Stage.NEW, null, true));
        assertThat(SubstitutionService.replace(old, new Choice(2, 4, true))).isEqualTo(
                new Input(List.of(3L, 4L, 2L), a, List.of(), pendingA, null, Stage.A_VALID, null, true, "E04"));
        assertThat(SubstitutionService.replace(old, new Choice(3, 4, true))).isEqualTo(
                new Input(List.of(3L, 1L, 4L), a, b, pendingA, pendingB, Stage.B_VALID, null, true, "E04"));
        var empty = new Input(players, List.of(), List.of(), null, Stage.NEW, null, true);
        for (int seat : List.of(1, 2, 3)) assertThat(SubstitutionService.needsApproval(empty, seat)).isFalse();
        assertThat(SubstitutionService.needsApproval(new Input(players, a, List.of(), null,
                Stage.B_VALID, null, true), 2)).isTrue();
    }

    @Test void zeroAppearancesStillBlockRenameAndDeactivationAfterReturn() throws Exception {
        begin();
        for (long player : List.of(4L, 1L, 4L, 1L)) {
            assertThat(change(board().token(), player).state()).isEqualTo(COMMITTED);
            assertThat(current().data().input().playersBySeat()).containsExactly(3L, player, 2L);
            assertThat(games.game(gameId).participants()).hasSize(4);
        }
        assertThat(games.inProgressGameIds(4)).containsExactly(gameId);
        assertThat(games.personalStats(4).confirmedRoundCount()).isZero();
        assertThat(games.personalStats(4).averageScore()).isNull();
        assertThatThrownBy(() -> games.renamePlayer(4, "other")).isInstanceOf(GameService.PlayerChangeBlockedException.class);
        assertThatThrownBy(() -> games.deactivatePlayer(4)).isInstanceOf(GameService.PlayerChangeBlockedException.class);
    }

    @Test void inactiveExistingMembersAreNeverSelectableIncludingAnUnchangedAssignment() throws Exception {
        games.registerSubstitute(gameId, 2, 4);
        execute("UPDATE players SET is_active=0 WHERE player_id IN (1,4)");
        begin();
        assertThat(board().current().playerId()).isOne();
        assertThat(board().candidates()).isEmpty();
        var bytes = Files.readAllBytes(database.path());
        for (long id : List.of(1L, 4L)) {
            var token = board().token();
            assertThatThrownBy(() -> change(token, id)).isInstanceOfSatisfying(ResponseStatusException.class,
                    e -> assertThat(e.getStatusCode().value()).isEqualTo(400));
            assertThat(rounds.status(owner, token.inquiryId()).state()).isEqualTo(ROLLED_BACK);
            assertThat(current().data().input().playersBySeat()).isEqualTo(players);
        }
        assertThat(Files.readAllBytes(database.path())).isEqualTo(bytes);
    }

    @Test void sameSeatReturnUsesFixedNameAndLeavesPriorRoundsUntouched() throws Exception {
        var before = save(confirmed(List.of(), List.of())).rounds();
        games.registerSubstitute(gameId, 2, 4);
        execute("UPDATE players SET player_name='D now' WHERE player_id=4");
        begin();
        assertThat(board().candidates()).contains(new SubstitutionService.Candidate(4, "D", "D now", true));
        change(board().token(), 4);
        assertThat(board().current().nameAtGame()).isEqualTo("D");
        assertThat(games.summary(gameId, null).rounds()).isEqualTo(before);
    }

    @Test void nextSnapshotFailureRollsBackMembershipAndRebindsOldConfirmation() throws Exception {
        begin();
        var token = board().token();
        var bytes = Files.readAllBytes(database.path());
        var snapshots = new AtomicInteger();
        var db = mock(ValidatedDatabase.class);
        when(db.open(true)).thenAnswer(invocation -> {
            var c = database.open(true);
            return Proxy.newProxyInstance(Connection.class.getClassLoader(), new Class<?>[]{ Connection.class },
                    (proxy, method, args) -> {
                        if (method.getName().equals("prepareStatement") && args[0].equals("SELECT * FROM cards ORDER BY card_id")
                                && snapshots.incrementAndGet() == 2) {
                            assertThat(GameService.game(c, gameId).participants()).hasSize(4);
                            assertThat(games.game(gameId).participants()).hasSize(3);
                            throw new SQLException("injected next snapshot failure");
                        }
                        try { return method.invoke(c, args); }
                        catch (InvocationTargetException failure) { throw failure.getCause(); }
                    });
        });
        var status = service.change(owner, db, token.form(), token.value(), token.inquiryId(), new Choice(2, 4, true));
        verify(db).open(true);
        assertThat(snapshots.get()).isEqualTo(2);
        assertThat(status.state()).isEqualTo(ROLLED_BACK);
        assertThat(Files.readAllBytes(database.path())).isEqualTo(bytes);
        var old = original.data();
        var input = old.input();
        assertThat(current().revision()).isEqualTo(original.revision() + 1);
        assertThat(current().data()).isEqualTo(new DraftSeed(gameId, 1, 3, new Input(players, input.aCardIds(),
                input.bCardIds(), null, Stage.C_CONFIRMED, current().revision(), true), old.baseSnapshot(), old.returnContext()));
        rejects(INVALID_TOKEN, () -> change(token, 4));
        assertThat(change(board().token(), 4).state()).isEqualTo(COMMITTED);
    }

    @ParameterizedTest @ValueSource(booleans = {false, true})
    void interveningChangeConflictsAtSubstitutionOrLaterSave(boolean after) throws Exception {
        begin();
        var token = board().token();
        if (after) {
            change(token, 4);
            var q = original.data().input();
            var form = rounds.prepareForm(owner, original.id());
            var assigned = current().data().input().playersBySeat();
            rounds.submit(owner, form, Action.UPDATE_INPUT, null, new byte[0], cmd -> {
                rounds.drafts().retainInput(cmd.update(), form.id(), new Input(assigned, q.aCardIds(), q.bCardIds(),
                        null, Stage.C_CONFIRMED, form.version().revision() + 1, true));
                return new Completion<>(CompletionKind.SUCCESS, true);
            });
        }
        var saves = new RoundCommitService(rounds);
        var issued = after ? saves.issue(owner, database, rounds.prepareForm(owner, original.id())) : token;
        var before = current().data();
        execute("UPDATE game_players SET player_name_at_game='outside' WHERE seat_no=1");
        var bytes = Files.readAllBytes(database.path());
        if (after) rejects(STALE, () -> saves.commit(owner, database, issued.form(), issued.value(), issued.inquiryId()));
        else rejects(STALE, () -> change(token, 4));
        assertThat(rounds.status(owner, issued.inquiryId()).state()).isEqualTo(ROLLED_BACK);
        assertThat(current().data().baseSnapshot()).isEqualTo(before.baseSnapshot());
        assertThat(current().data().input().playersBySeat()).isEqualTo(before.input().playersBySeat());
        assertThat(Files.readAllBytes(database.path())).isEqualTo(bytes);
    }

    @ParameterizedTest @EnumSource(value = Fault.class, names = {"NONE", "RECORD", "PUBLICATION"})
    void ambiguousRollbackAndPostCommitFaultsFreezeUpdates(Fault injection) throws Exception {
        begin();
        var token = board().token();
        fault = injection;
        if (injection == Fault.NONE) {
            execute("CREATE TRIGGER uncertain AFTER INSERT ON game_players BEGIN SELECT RAISE(ROLLBACK,'fixture'); END");
            rejects(RECOVERY_REQUIRED, () -> change(token, 4));
        } else {
            assertThatThrownBy(() -> change(token, 4)).isInstanceOf(IllegalStateException.class).hasMessageContaining("injection");
        }
        var status = rounds.status(owner, token.inquiryId());
        assertThat(status.recoveryRequired()).isTrue();
        assertThat(status.state()).isEqualTo(injection == Fault.PUBLICATION ? COMMITTED : UNKNOWN);
        assertThat(current()).isEqualTo(original);
        rejects(RECOVERY_REQUIRED, () -> rounds.prepareSetup(owner));
        assertThat(games.game(gameId).participants()).hasSize(injection == Fault.NONE ? 3 : 4);
    }

    @Test void duplicateCannotRaceRecordOrPublishTwice() throws Exception {
        begin();
        var token = board().token();
        fault = Fault.HOLD;
        try (var executor = Executors.newSingleThreadExecutor()) {
            var first = executor.submit(() -> change(token, 4));
            try {
                assertThat(reached.await(20, TimeUnit.SECONDS)).isTrue();
                assertThat(games.game(gameId).participants()).hasSize(4);
                assertThat(rounds.status(owner, token.inquiryId()).state()).isEqualTo(IN_PROGRESS);
                assertThat(current()).isEqualTo(original);
                rejects(BUSY, () -> change(token, 4));
            } finally { resume.countDown(); }
            var result = first.get(20, TimeUnit.SECONDS);
            assertThat(result.state()).isEqualTo(COMMITTED);
            var updated = current();
            assertThat(updated.data().input().playersBySeat()).containsExactly(3L, 4L, 2L);
            assertThat(change(token, 4)).isEqualTo(result);
            assertThat(current()).isEqualTo(updated);
        }
    }
}
