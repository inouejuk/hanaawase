package jp.hanaawase.web.application;

import java.nio.file.Files;
import java.sql.Connection;
import java.sql.SQLException;
import java.sql.Statement;
import java.time.Clock;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.stream.IntStream;
import jp.hanaawase.persistence.GameService;
import jp.hanaawase.persistence.GameSnapshot;
import jp.hanaawase.persistence.SqliteDatabase;
import jp.hanaawase.persistence.ValidatedDatabase;
import jp.hanaawase.web.application.RoundDeleteService.Review;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.mock.web.MockHttpSession;

import static jp.hanaawase.web.application.InputModels.*;
import static jp.hanaawase.web.application.OperationStore.State.*;
import static jp.hanaawase.web.application.UpdateCoordinator.*;
import static jp.hanaawase.web.application.UpdateRejectedException.Reason.*;
import static org.assertj.core.api.Assertions.*;
import static org.mockito.AdditionalAnswers.delegatesTo;
import static org.mockito.Mockito.*;

class RoundDeleteServiceTest extends RoundSaveFixture {
    private static final List<Integer> ALL = IntStream.rangeClosed(1, 48).boxed().toList();
    private final Caller owner = caller(new MockHttpSession());
    private final CountDownLatch recorded = new CountDownLatch(1), resume = new CountDownLatch(1);
    private RoundDraftService rounds;
    private RoundDeleteService deletions;
    private DraftView origin;
    private boolean pause, failPublication, failRecording;

    @BeforeEach void begin() throws Exception {
        save(confirmed(ALL, List.of()));
        save(confirmed(List.of(), ALL));
        rounds = new RoundDraftService(Clock.systemUTC(), control -> new OperationStore(control) {
            @Override void finish(UpdateCoordinator.AcceptedUpdate update, OperationTokens.Receipt receipt, State state, Result result) {
                assertThat(database.hasOpenConnections()).isFalse();
                if (receipt.token().action() == Action.DELETE_ROUND) {
                    assertThat(rounds.drafts().newView()).isEqualTo(origin);
                    if (state == COMMITTED && failRecording)
                        throw new IllegalStateException("injected deletion record failure");
                }
                super.finish(update, receipt, state, result);
                if (state == COMMITTED && pause) {
                    recorded.countDown();
                    try { assertThat(resume.await(30, TimeUnit.SECONDS)).isTrue(); }
                    catch (InterruptedException e) { throw new AssertionError(e); }
                }
            }

            @Override Snapshot snapshot() {
                var snapshot = super.snapshot();
                if (failPublication && snapshot.last() != null && snapshot.last().state() == COMMITTED
                        && rounds.drafts().newView() == null) {
                    failPublication = false;
                    throw new IllegalStateException("injected deletion publication failure");
                }
                return snapshot;
            }
        });
        deletions = new RoundDeleteService(rounds);
        rounds.coordinator().start(owner);
    }

    private BaseSnapshot base(long id) throws Exception {
        return new SqliteDatabase(database).transaction(false, c -> new BaseSnapshot(GameSnapshot.fingerprint(c, id)));
    }

    private Input allocation(List<Long> assigned) {
        return new Input(assigned, ALL.subList(0, 16), ALL.subList(16, 32), null, Stage.C_CONFIRMED, 0L, true);
    }

    private DraftView current() { return rounds.view(owner).inputs().fresh(); }

    private void open(long id, Input input) throws Exception {
        var game = games.game(id);
        var seed = new DraftSeed(id, game.nextRoundNo(), game.totalRounds(), input, base(id),
                new ReturnContext(Screen.S09, null, id, null, 0));
        var start = rounds.prepareAction(owner, Action.RESUME_GAME, seed.target());
        rounds.submit(owner, start, Action.RESUME_GAME, null, new byte[0], cmd ->
                new Completion<>(CompletionKind.SUCCESS, rounds.drafts().createNew(cmd.update(), () -> seed)));
        origin = current();
    }

    private Review review(int number) {
        return deletions.review(owner, database, gameId, number);
    }

    private OperationStore.Status delete(Review shown, ValidatedDatabase db, String approval) {
        var token = shown.token();
        return deletions.delete(owner, db, shown.form(), token.value(), token.inquiryId(), approval);
    }

    private OperationStore.Status submit(Review shown) {
        return delete(shown, database, shown.discard() == null ? null : shown.discard().approval());
    }

    private void saveCurrent() {
        var saves = new RoundCommitService(rounds);
        var t = saves.issue(owner, database, rounds.prepareForm(owner, current().id()));
        assertThat(saves.commit(owner, database, t.form(), t.value(), t.inquiryId()).state()).isEqualTo(COMMITTED);
    }

    @Test void refillingSecondRoundUsesFirstThenFifthUsesActualFourthPlayers() throws Exception {
        gameId = games.startGame(6, players).gameId();
        for (int i = 1; i <= 3; i++) save(confirmed(ALL, List.of()));
        long sub = games.registerPlayer("第4回戦の代打").playerId();
        games.registerSubstitute(gameId, 2, sub);
        var assigned = List.of(players.get(0), sub, players.get(2));
        open(gameId, allocation(assigned));
        saveCurrent();
        var third = games.round(gameId, 3);
        var fourth = games.round(gameId, 4);
        open(gameId, allocation(assigned));
        assertThat(origin.data().roundNo()).isEqualTo(5);
        var shown = review(2);
        assertThat(shown.discard()).isNotNull();
        assertThat(submit(shown).state()).isEqualTo(COMMITTED);
        assertThatThrownBy(() -> rounds.prepareForm(owner, origin.id())).isInstanceOf(UpdateRejectedException.class);
        var sql = new SqliteDatabase(database);
        var refill = sql.transaction(false, c -> GameResumeService.prepare(c, gameId, 2, Screen.S09, false));
        assertThat(refill.input()).isEqualTo(new Input(players, List.of(), List.of(), null, Stage.NEW, null, false));
        assertThat(games.game(gameId).nextDealer().seatNo()).isEqualTo(2);
        open(gameId, allocation(refill.input().playersBySeat()));
        saveCurrent();
        assertThat(games.round(gameId, 3)).isEqualTo(third);
        assertThat(games.round(gameId, 4)).isEqualTo(fourth);
        boolean consecutive = rounds.followsSave(owner, gameId, 5);
        assertThat(consecutive).isFalse();
        var next = sql.transaction(false, c -> GameResumeService.prepare(c, gameId, 5, Screen.S07, consecutive));
        assertThat(next.input()).isEqualTo(new Input(assigned, List.of(), List.of(), null, Stage.NEW, null, false));
        assertThat(games.game(gameId).nextDealer().seatNo()).isEqualTo(2);
    }

    private void gap() {
        var first = review(1);
        assertThat(first.token().action()).isEqualTo(Action.DELETE_ROUND);
        assertThat(first.form().target()).isEqualTo(Target.round(gameId, 1));
        assertThat(first.discard()).isNull();
        assertThat(submit(first).state()).isEqualTo(COMMITTED);
        assertThat(current()).isNull();
    }

    @Test void sameGapPreservesPlannedSubstituteAndCanSaveAgainstNewBase() throws Exception {
        var sub = games.registerPlayer("代打").playerId();
        games.registerSubstitute(gameId, 1, sub);
        gap();
        var assigned = List.of(sub, players.get(1), players.get(2));
        open(gameId, allocation(assigned));
        var shown = review(2);
        assertThat(shown.discard()).isNull();
        assertThat(shown.nextRound()).isEqualTo(1);
        var result = submit(shown);
        assertThat(result.state()).isEqualTo(COMMITTED);
        assertThat(games.game(gameId).confirmedRoundCount()).isZero();
        var continued = current();
        assertThat(continued.id()).isEqualTo(origin.id());
        assertThat(continued.revision()).isEqualTo(origin.revision() + 1);
        assertThat(continued.data().baseSnapshot()).isEqualTo(base(gameId)).isNotEqualTo(origin.data().baseSnapshot());
        assertThat(continued.data().input()).isEqualTo(new Input(assigned, ALL.subList(0, 16), ALL.subList(16, 32),
                null, Stage.C_CONFIRMED, continued.revision(), true));
        assertThat(submit(shown)).isEqualTo(result);
        assertThat(current()).isEqualTo(continued);
        saveCurrent();
        assertThat(games.round(gameId, 1).dealer().playerId()).isEqualTo(sub);
        assertThat(games.game(gameId).nextRoundNo()).isEqualTo(2);
        assertThatThrownBy(() -> submit(shown)).isInstanceOf(UpdateRejectedException.class);
    }

    @ParameterizedTest @ValueSource(ints = {0, 1, 3})
    void sameGapPreservesUnconfirmedPlayersAndOddPendingHands(int count) throws Exception {
        var sub = games.registerPlayer("代打").playerId();
        games.registerSubstitute(gameId, 1, sub);
        gap();
        var waiting = new SqliteDatabase(database).transaction(false,
                c -> GameResumeService.prepare(c, gameId, 1, Screen.S09, false)).input();
        assertThat(waiting.playersBySeat()).containsExactly(0L, players.get(1), players.get(2));
        assertThat(waiting.participantsConfirmed()).isFalse();
        var input = switch (count) {
            case 1 -> new Input(players, List.of(), List.of(), List.of(1), Stage.NEW, null, true);
            case 3 -> new Input(players, List.of(1, 2), List.of(), null, List.of(5, 6, 7), Stage.A_VALID, null, true);
            default -> waiting;
        };
        open(gameId, input);
        var shown = review(2);
        assertThat(shown.discard()).isNull();
        assertThat(submit(shown).state()).isEqualTo(COMMITTED);
        assertThat(current().data().baseSnapshot()).isEqualTo(base(gameId));
        assertThat(current().data().input()).isEqualTo(input);
        assertThat(current().revision()).isEqualTo(origin.revision() + 1);
    }

    @Test void approvedDiscardIsBoundToTargetAndRequiresCommit() throws Exception {
        open(gameId, allocation(players));
        var shown = review(2);
        assertThat(shown.nextRound()).isEqualTo(2);
        var other = review(1);
        assertThatThrownBy(() -> delete(shown, database, null)).isInstanceOfSatisfying(UpdateRejectedException.class,
                e -> assertThat(e.reasonCode()).isEqualTo(APPROVAL_REQUIRED));
        assertThatThrownBy(() -> delete(shown, database, other.discard().approval()))
                .isInstanceOf(UpdateRejectedException.class);
        assertThat(rounds.status(owner, shown.token().inquiryId()).state()).isEqualTo(UNACCEPTED);
        assertThat(current()).isEqualTo(origin);
        execute("CREATE TRIGGER fail AFTER DELETE ON captured_cards BEGIN SELECT RAISE(ABORT,'fixture'); END");
        assertThat(submit(shown).state()).isEqualTo(ROLLED_BACK);
        assertThat(base(gameId)).isEqualTo(origin.data().baseSnapshot());
        assertThat(current()).isEqualTo(origin);
        execute("DROP TRIGGER fail");
        assertThatThrownBy(() -> submit(shown)).isInstanceOf(UpdateRejectedException.class);
        var retry = review(2);
        var done = submit(retry);
        assertThat(done.state()).isEqualTo(COMMITTED);
        assertThat(done.result().destination()).isEqualTo(new ReturnContext(Screen.S10, null, gameId, 2, 0));
        assertThat(current()).isNull();
        assertThat(games.game(gameId).nextRoundNo()).isEqualTo(2);
        assertThat(submit(retry)).isEqualTo(done);
        assertThatThrownBy(() -> delete(retry, database, null)).isInstanceOf(UpdateRejectedException.class);
        assertThatThrownBy(() -> submit(other)).isInstanceOf(UpdateRejectedException.class);
        assertThat(games.game(gameId).confirmedRoundCount()).isOne();
    }

    @Test void evenAnUnchangedNumberRequiresConsentIfAssignmentsCannotContinue() throws Exception {
        gap();
        var outsider = games.registerPlayer("未所属").playerId();
        open(gameId, allocation(List.of(outsider, players.get(1), players.get(2))));
        var shown = review(2);
        assertThat(shown.nextRound()).isEqualTo(origin.data().roundNo());
        assertThat(shown.discard()).isNotNull();
        assertThatThrownBy(() -> delete(shown, database, null)).isInstanceOf(UpdateRejectedException.class);
        assertThat(current()).isEqualTo(origin);
        assertThat(submit(shown).state()).isEqualTo(COMMITTED);
        assertThat(current()).isNull();
    }

    @Test void otherGameIsNotRebasedEvenIfItsOwnDatabaseStateHasChanged() throws Exception {
        var other = games.startGame(3, players).gameId();
        open(other, allocation(players));
        var shown = review(1);
        assertThat(shown.discard()).isNull();
        execute("UPDATE game_players SET player_name_at_game='別試合' WHERE game_id=" + other + " AND seat_no=1");
        var otherBase = base(other);
        assertThat(submit(shown).state()).isEqualTo(COMMITTED);
        assertThat(current()).isEqualTo(origin);
        assertThat(base(other)).isEqualTo(otherBase).isNotEqualTo(origin.data().baseSnapshot());
    }

    @Test void changedInputAfterReviewRejectsOldDiscard() throws Exception {
        open(gameId, allocation(players));
        var shown = review(2);
        var input = new Input(players, ALL, List.of(), null, Stage.A_VALID, null, true);
        rounds.submit(owner, rounds.prepareForm(owner, origin.id()), Action.UPDATE_INPUT, null, new byte[0], cmd -> {
            rounds.drafts().retainInput(cmd.update(), origin.id(), input);
            return new Completion<>(CompletionKind.SUCCESS, null);
        });
        assertThatThrownBy(() -> submit(shown)).isInstanceOf(UpdateRejectedException.class);
        assertThatThrownBy(() -> delete(review(2), database, shown.discard().approval()))
                .isInstanceOf(UpdateRejectedException.class);
        assertThat(current().data().input()).isEqualTo(input);
        assertThat(base(gameId)).isEqualTo(origin.data().baseSnapshot());
    }

    @Test void changedDatabaseAfterConsentAndStaleOriginAreBothRejected() throws Exception {
        open(gameId, allocation(players));
        var shown = review(2);
        execute("UPDATE game_players SET player_name_at_game='変更' WHERE seat_no=1");
        var changed = base(gameId);
        assertThatThrownBy(() -> submit(shown)).isInstanceOfSatisfying(UpdateRejectedException.class,
                e -> assertThat(e.reasonCode()).isEqualTo(STALE));
        assertThat(rounds.status(owner, shown.token().inquiryId()).state()).isEqualTo(ROLLED_BACK);
        assertThatThrownBy(() -> review(2)).isInstanceOf(UpdateRejectedException.class);
        assertThat(current()).isEqualTo(origin);
        assertThat(base(gameId)).isEqualTo(changed).isNotEqualTo(origin.data().baseSnapshot());
    }

    @Test void changedGapWithinTransactionRollsBackDespiteConsent() throws Exception {
        open(gameId, allocation(players));
        var shown = review(2);
        execute("CREATE TRIGGER extra AFTER DELETE ON rounds WHEN OLD.round_no=2 BEGIN "
                + "DELETE FROM rounds WHERE game_id=OLD.game_id AND round_no=1; END");
        assertThatThrownBy(() -> submit(shown)).isInstanceOfSatisfying(UpdateRejectedException.class,
                e -> assertThat(e.reasonCode()).isEqualTo(STALE));
        assertThat(rounds.status(owner, shown.token().inquiryId()).state()).isEqualTo(ROLLED_BACK);
        assertThat(current()).isEqualTo(origin);
        assertThat(base(gameId)).isEqualTo(origin.data().baseSnapshot());
    }

    @ParameterizedTest @ValueSource(ints = {2, 3})
    void failureReadingOrCheckingNewBaseRollsBackOnTheSameConnection(int failAt) throws Exception {
        gap();
        open(gameId, allocation(players));
        var shown = review(2);
        var reads = new AtomicInteger();
        var before = Files.readAllBytes(database.path());
        var db = mock(ValidatedDatabase.class);
        when(db.open(true)).thenAnswer(invocation -> {
            var real = database.open(true);
            var connection = mock(Connection.class, delegatesTo(real));
            // The same fingerprint query reads the old base, then the new one and its recheck.
            String scan = "SELECT * FROM cards ORDER BY card_id";
            doAnswer(query -> {
                if (reads.incrementAndGet() == failAt) {
                    assertThat(GameService.game(real, gameId).confirmedRoundCount()).isZero();
                    assertThat(games.game(gameId).confirmedRoundCount()).isOne();
                    throw new SQLException("injected next base failure");
                }
                return real.prepareStatement(scan);
            }).when(connection).prepareStatement(scan);
            return connection;
        });
        assertThat(delete(shown, db, null).state()).isEqualTo(ROLLED_BACK);
        verify(db).open(true);
        assertThat(reads).hasValue(failAt);
        assertThat(Files.readAllBytes(database.path())).isEqualTo(before);
        assertThat(current()).isEqualTo(origin);
        assertThat(submit(review(2)).state()).isEqualTo(COMMITTED);
    }

    private void assertStopped(Review shown, OperationStore.State expected) throws Exception {
        var inquiry = rounds.inquiry(owner, shown.token().inquiryId());
        assertThat(inquiry.status().state()).isEqualTo(expected);
        assertThat(inquiry.status().recoveryRequired()).isTrue();
        assertThat(inquiry.view().inputs().fresh()).isEqualTo(origin);
        assertThat(games.game(gameId).nextRoundNo()).isEqualTo(2);
        assertThatThrownBy(() -> rounds.prepareSetup(owner)).isInstanceOfSatisfying(UpdateRejectedException.class,
                e -> assertThat(e.reasonCode()).isEqualTo(RECOVERY_REQUIRED));
        assertThatThrownBy(() -> rounds.coordinator().start(caller(new MockHttpSession())))
                .isInstanceOf(UpdateRejectedException.class);
        assertThat(rounds.inquiry(owner, shown.token().inquiryId())).isEqualTo(inquiry);
    }

    @Test void lostCommitReplyFreezesTheDraftEvenThoughDeletionReachedDisk() throws Exception {
        open(gameId, allocation(players));
        var shown = review(2);
        var db = mock(ValidatedDatabase.class);
        when(db.open(true)).thenAnswer(invocation -> {
            var real = database.open(true);
            var connection = mock(Connection.class, delegatesTo(real));
            doAnswer(create -> {
                var statement = real.createStatement();
                var wrapper = mock(Statement.class, delegatesTo(statement));
                doAnswer(commit -> {
                    statement.execute("COMMIT");
                    throw new SQLException("injected lost COMMIT response");
                }).when(wrapper).execute("COMMIT");
                return wrapper;
            }).when(connection).createStatement();
            return connection;
        });
        assertThatThrownBy(() -> delete(shown, db, shown.discard().approval()))
                .isInstanceOf(UpdateRejectedException.class);
        assertStopped(shown, UNKNOWN);
        assertThatThrownBy(() -> submit(shown)).isInstanceOf(UpdateRejectedException.class);
    }

    @ParameterizedTest @ValueSource(booleans = {true, false})
    void failureAfterCommitStopsUpdatesWithoutPublishingDiscard(boolean recording) throws Exception {
        open(gameId, allocation(players));
        var shown = review(2);
        failRecording = recording;
        failPublication = !recording;
        assertThatThrownBy(() -> submit(shown)).isInstanceOf(IllegalStateException.class)
                .hasMessageStartingWith("injected deletion");
        assertStopped(shown, recording ? UNKNOWN : COMMITTED);
    }

    @Test void concurrentRequestCannotDeleteOrPublishBeforeReflection() throws Exception {
        open(gameId, allocation(players));
        var shown = review(2);
        pause = true;
        try (var executor = Executors.newSingleThreadExecutor()) {
            var first = executor.submit(() -> submit(shown));
            try {
                assertThat(recorded.await(20, TimeUnit.SECONDS)).isTrue();
                assertThat(games.game(gameId).nextRoundNo()).isEqualTo(2);
                assertThat(rounds.view(owner).operation().inProgress()).isTrue();
                assertThat(current()).isEqualTo(origin);
                assertThatThrownBy(() -> submit(shown)).isInstanceOfSatisfying(UpdateRejectedException.class,
                        e -> assertThat(e.reasonCode()).isEqualTo(BUSY));
            } finally { resume.countDown(); }
            assertThat(first.get(20, TimeUnit.SECONDS).state()).isEqualTo(COMMITTED);
        }
        assertThat(current()).isNull();
    }
}
