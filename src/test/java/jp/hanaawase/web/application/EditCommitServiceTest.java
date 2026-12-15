package jp.hanaawase.web.application;

import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Proxy;
import java.nio.file.Files;
import java.sql.Connection;
import java.sql.SQLException;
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
import static org.mockito.Mockito.*;

class EditCommitServiceTest extends RoundSaveFixture {
    private static final List<Integer> ALL = IntStream.rangeClosed(1, 48).boxed().toList();
    private final Caller owner = caller(new MockHttpSession());
    private final CountDownLatch recorded = new CountDownLatch(1), resume = new CountDownLatch(1);
    private RoundDraftService rounds;
    private EditCommitService edits;
    private DraftView origin, edit;
    private boolean failRecording, failReflection, pause;

    @BeforeEach void begin() throws Exception {
        save(confirmed(ALL.subList(0, 16), ALL.subList(16, 32)));
        rounds = new RoundDraftService(Clock.systemUTC(), control -> new OperationStore(control) {
            @Override void finish(UpdateCoordinator.AcceptedUpdate update, OperationTokens.Receipt receipt, State state, Result result) {
                assertThat(database.hasOpenConnections()).isFalse();
                if (receipt.token().action() == Action.SAVE_EDIT) {
                    assertThat(rounds.drafts().find(edit.id())).isNotNull();
                    assertThat(rounds.drafts().newView()).isEqualTo(origin);
                    if (state == COMMITTED && failRecording)
                        throw new IllegalStateException("injected edit record failure");
                }
                super.finish(update, receipt, state, result);
                if (state == COMMITTED && pause) {
                    recorded.countDown();
                    try { assertThat(resume.await(30, TimeUnit.SECONDS)).isTrue(); }
                    catch (InterruptedException failure) { throw new AssertionError(failure); }
                }
            }
            @Override Snapshot snapshot() {
                var snapshot = super.snapshot();
                if (failReflection && snapshot.last() != null && snapshot.last().state() == COMMITTED
                        && rounds.drafts().find(edit.id()) == null) {
                    failReflection = false;
                    throw new IllegalStateException("injected publication failure");
                }
                return snapshot;
            }
        });
        edits = new EditCommitService(rounds);
        rounds.coordinator().start(owner);
    }

    private BaseSnapshot base(long game) throws Exception {
        return new SqliteDatabase(database).transaction(false, c -> new BaseSnapshot(GameSnapshot.fingerprint(c, game)));
    }

    private void createNew(long id, int number, List<Long> assigned) throws Exception {
        var input = new Input(assigned, ALL, List.of(), null, Stage.C_CONFIRMED, 0L, true);
        var seed = new DraftSeed(id, number, 3, input, base(id), new ReturnContext(Screen.S07, null, id, null, 0));
        var start = rounds.prepareAction(owner, Action.NEXT_ROUND, seed.target());
        rounds.submit(owner, start, Action.NEXT_ROUND, null, new byte[0], cmd ->
                new Completion<>(CompletionKind.SUCCESS, rounds.drafts().createNew(cmd.update(), () -> seed)));
        origin = rounds.view(owner).inputs().fresh();
    }

    private void startEdit() throws Exception {
        var ref = origin == null ? null : new DraftRef(origin.id(), origin.revision());
        var source = origin != null && origin.data().gameId() == gameId ? Screen.S02 : Screen.S10;
        var back = new ReturnContext(source, origin == null ? null : origin.id(), gameId, 1, 0);
        var seed = new DraftSeed(gameId, 1, 3, new Input(players, List.of(), ALL, null, Stage.C_CONFIRMED, 0L, true),
                base(gameId), back);
        var start = rounds.prepareAction(owner, Action.START_EDIT, seed.target());
        rounds.submit(owner, start, Action.START_EDIT, null, new byte[0], cmd ->
                new Completion<>(CompletionKind.SUCCESS, rounds.drafts().createEdit(cmd.update(), ref, () -> seed)));
        edit = rounds.view(owner).inputs().edit();
    }

    private EditCommitService.Review review() {
        return edits.issue(owner, database, rounds.prepareForm(owner, edit.id()));
    }

    private OperationTokens.Issued issue() throws Exception {
        createNew(gameId, 2, players);
        startEdit();
        var review = review();
        assertThat(review.discard()).isNull();
        return review.token();
    }

    private OperationStore.Status commit(OperationTokens.Issued t, String approval) {
        return edits.commit(owner, database, t.form(), t.value(), t.inquiryId(), approval).status();
    }

    private void retained() {
        var now = rounds.view(owner).inputs();
        assertThat(now.fresh()).isEqualTo(origin);
        assertThat(now.edit().id()).isEqualTo(edit.id());
        assertThat(now.edit().origin()).isEqualTo(edit.origin());
        assertThat(now.edit().data().baseSnapshot()).isEqualTo(edit.data().baseSnapshot());
        assertThat(now.edit().data().input().bCardIds()).isEqualTo(ALL);
        assertThat(now.edit().data().input().confirmedRevision()).isEqualTo(now.edit().revision());
    }

    @Test void editRebindsConfirmationAndNextSaveUsesTheTransactionalBase() throws Exception {
        var t = issue();
        assertThat(t.action()).isEqualTo(Action.SAVE_EDIT);
        var result = commit(t, null);
        assertThat(result.state()).isEqualTo(COMMITTED);
        assertThat(result.result().destination()).isEqualTo(edit.data().returnContext());
        var now = rounds.view(owner).inputs();
        assertThat(now.edit()).isNull();
        var fresh = now.fresh();
        assertThat(fresh.id()).isEqualTo(origin.id());
        assertThat(fresh.revision()).isEqualTo(origin.revision() + 1);
        assertThat(fresh.data().baseSnapshot()).isEqualTo(base(gameId)).isNotEqualTo(origin.data().baseSnapshot());
        assertThat(fresh.data().input().confirmedRevision()).isEqualTo(fresh.revision());
        assertThat(fresh.data().input().aCardIds()).isEqualTo(ALL);
        assertThat(commit(t, null)).isEqualTo(result);
        assertThatThrownBy(() -> commit(t, "different")).isInstanceOf(UpdateRejectedException.class);
        assertThat(rounds.view(owner).inputs()).isEqualTo(now);
        var saves = new RoundCommitService(rounds);
        var next = saves.issue(owner, database, rounds.prepareForm(owner, fresh.id()));
        assertThat(saves.commit(owner, database, next.form(), next.value(), next.inquiryId()).state()).isEqualTo(COMMITTED);
        assertThat(games.summary(gameId, null).rounds()).extracting(r -> r.results().get(0).cardIds())
                .containsExactly(List.of(), ALL);
    }

    @Test void unrelatedNewIsNotComparedOrRebased() throws Exception {
        long other = games.startGame(3, players).gameId();
        createNew(other, 1, players);
        startEdit();
        var t = review().token();
        execute("UPDATE game_players SET player_name_at_game='別試合' WHERE game_id=" + other + " AND seat_no=1");
        var before = base(other);
        assertThat(commit(t, null).state()).isEqualTo(COMMITTED);
        assertThat(rounds.view(owner).inputs().fresh()).isEqualTo(origin);
        assertThat(base(other)).isEqualTo(before).isNotEqualTo(origin.data().baseSnapshot());
    }

    @Test void staleOriginCannotBeRepairedByCurrentEditOrApproval() throws Exception {
        createNew(gameId, 2, players);
        execute("UPDATE game_players SET player_name_at_game='変更' WHERE seat_no=2");
        startEdit();
        assertThatThrownBy(this::review).isInstanceOf(UpdateRejectedException.class);
        var t = rounds.issue(owner, rounds.prepareForm(owner, edit.id()), Action.SAVE_EDIT);
        assertThatThrownBy(() -> commit(t, "yes")).isInstanceOfSatisfying(UpdateRejectedException.class,
                ex -> assertThat(ex.reasonCode()).isEqualTo(STALE));
        assertThat(rounds.status(owner, t.inquiryId()).state()).isEqualTo(UNACCEPTED);
        assertThatThrownBy(() -> commit(t, null)).isInstanceOfSatisfying(UpdateRejectedException.class,
                ex -> assertThat(ex.reasonCode()).isEqualTo(STALE));
        assertThat(rounds.status(owner, t.inquiryId()).state()).isEqualTo(ROLLED_BACK);
        assertThat(base(gameId)).isEqualTo(edit.data().baseSnapshot());
        retained();
    }

    @ParameterizedTest @ValueSource(booleans = {true, false})
    void discardRequiresExactImpactAndSuccessfulCommit(boolean numberChanged) throws Exception {
        // Normal replacements keep the round set and membership intact. Seed a non-continuable
        // NEW explicitly to test the defensive D04 paths without allowing a stale base.
        createNew(gameId, numberChanged ? 3 : 2, numberChanged ? players : List.of(4L, 1L, 2L));
        startEdit();
        var shown = review();
        assertThat(shown.discard().nextRound()).isEqualTo(2);
        assertThat(shown.discard().unavailable()).isEqualTo(!numberChanged);
        var before = rounds.view(owner);
        assertThatThrownBy(() -> commit(shown.token(), null)).isInstanceOfSatisfying(UpdateRejectedException.class,
                ex -> assertThat(ex.reasonCode()).isEqualTo(APPROVAL_REQUIRED));
        assertThat(rounds.view(owner)).isEqualTo(before);
        assertThat(rounds.status(owner, shown.token().inquiryId()).state()).isEqualTo(UNACCEPTED);
        retained();
        rounds.cancelUnaccepted(owner, shown.token());
        assertThatThrownBy(() -> commit(review().token(), shown.discard().approval())).isInstanceOf(UpdateRejectedException.class);
        retained();
        execute("CREATE TRIGGER fail AFTER INSERT ON captured_cards BEGIN SELECT RAISE(ABORT,'fixture'); END");
        var approved = review();
        assertThat(commit(approved.token(), approved.discard().approval()).state()).isEqualTo(ROLLED_BACK);
        retained();
        assertThat(base(gameId)).isEqualTo(edit.data().baseSnapshot());
        execute("DROP TRIGGER fail");
        var retry = review();
        var done = commit(retry.token(), retry.discard().approval());
        assertThat(done.state()).isEqualTo(COMMITTED);
        assertThat(done.result().destination().originDraftId()).isNull();
        assertThat(rounds.view(owner).inputs().fresh()).isNull();
        assertThat(rounds.view(owner).inputs().edit()).isNull();
    }

    @Test void changedEffectInsideTheWriteTransactionCancelsEvenAnApprovedDiscard() throws Exception {
        createNew(gameId, 2, List.of(4L, 1L, 2L));
        startEdit();
        var approved = review();
        // An additional registration against a pending NEW would invalidate the shown effect.
        execute("CREATE TRIGGER changed AFTER INSERT ON round_results WHEN NEW.seat_no=3 BEGIN "
                + "INSERT INTO game_players SELECT game_id,4,1,'別人' FROM games WHERE game_id=1; END");
        // The fixture DB must contain this person, but no membership when the base was captured.
        assertThat(games.registerPlayer("別人").playerId()).isEqualTo(4);
        var before = base(gameId);
        assertThatThrownBy(() -> commit(approved.token(), approved.discard().approval()))
                .isInstanceOfSatisfying(UpdateRejectedException.class, ex -> assertThat(ex.reasonCode()).isEqualTo(STALE));
        assertThat(rounds.status(owner, approved.token().inquiryId()).state()).isEqualTo(ROLLED_BACK);
        assertThat(base(gameId)).isEqualTo(before);
        retained();
    }

    @Test void nextSnapshotFailureRollsBackTheEditAndProtectsBothDrafts() throws Exception {
        var t = issue();
        var snapshots = new AtomicInteger();
        var db = mock(ValidatedDatabase.class);
        var before = Files.readAllBytes(database.path());
        when(db.open(true)).thenAnswer(invocation -> {
            var c = database.open(true);
            return Proxy.newProxyInstance(Connection.class.getClassLoader(), new Class<?>[]{Connection.class},
                    (proxy, method, args) -> {
                        if (method.getName().equals("prepareStatement") && args[0].equals("SELECT * FROM cards ORDER BY card_id")
                                && snapshots.incrementAndGet() == 2) {
                            assertThat(GameService.round(c, gameId, 1).results().get(1).cardIds()).isEqualTo(ALL);
                            assertThat(games.round(gameId, 1).results().get(1).cardIds()).hasSize(16);
                            throw new SQLException("injected next snapshot failure");
                        }
                        try { return method.invoke(c, args); }
                        catch (InvocationTargetException e) { throw e.getCause(); }
                    });
        });
        assertThat(edits.commit(owner, db, t.form(), t.value(), t.inquiryId(), null).status().state()).isEqualTo(ROLLED_BACK);
        verify(db).open(true);
        assertThat(snapshots).hasValue(2);
        retained();
        assertThat(Files.readAllBytes(database.path())).isEqualTo(before);
        assertThatThrownBy(() -> commit(t, null)).isInstanceOf(UpdateRejectedException.class);
        assertThat(commit(review().token(), null).state()).isEqualTo(COMMITTED);
    }

    @Test void recordFailureAfterCommitFreezesBothInputsAndBlocksReplay() throws Exception {
        var t = issue();
        failRecording = true;
        assertThatThrownBy(() -> commit(t, null)).isInstanceOf(IllegalStateException.class)
                .hasMessage("injected edit record failure");
        var inquiry = rounds.inquiry(owner, t.inquiryId());
        assertThat(inquiry.status().state()).isEqualTo(UNKNOWN);
        assertThat(inquiry.status().result()).isNull();
        assertThat(inquiry.status().recoveryRequired()).isTrue();
        assertThat(inquiry.view().inputs().fresh()).isEqualTo(origin);
        assertThat(inquiry.view().inputs().edit()).isEqualTo(edit);
        assertThat(games.round(gameId, 1).results().get(1).cardIds()).isEqualTo(ALL);
        var committed = Files.readAllBytes(database.path());
        assertThatThrownBy(() -> commit(t, null)).isInstanceOf(UpdateRejectedException.class);
        assertThatThrownBy(() -> rounds.prepareSetup(owner)).isInstanceOfSatisfying(UpdateRejectedException.class,
                ex -> assertThat(ex.reasonCode()).isEqualTo(RECOVERY_REQUIRED));
        assertThat(rounds.inquiry(owner, t.inquiryId())).isEqualTo(inquiry);
        assertThat(Files.readAllBytes(database.path())).isEqualTo(committed);
    }

    @ParameterizedTest @ValueSource(booleans = {true, false})
    void uncertainRollbackOrPublicationFailureFreezesBothInputs(boolean unknown) throws Exception {
        var t = issue();
        if (unknown)
            execute("CREATE TRIGGER fail AFTER INSERT ON captured_cards BEGIN SELECT RAISE(ROLLBACK,'fixture'); END");
        else failReflection = true;
        assertThatThrownBy(() -> commit(t, null)).isInstanceOf(unknown ? UpdateRejectedException.class : IllegalStateException.class);
        var status = rounds.status(owner, t.inquiryId());
        assertThat(status.state()).isEqualTo(unknown ? UNKNOWN : COMMITTED);
        assertThat(status.recoveryRequired()).isTrue();
        assertThat(rounds.view(owner).inputs().fresh()).isEqualTo(origin);
        assertThat(rounds.view(owner).inputs().edit()).isEqualTo(edit);
        assertThat(games.round(gameId, 1).results().get(1).cardIds()).hasSize(unknown ? 16 : 48);
        assertThatThrownBy(() -> rounds.prepareSetup(owner)).isInstanceOf(UpdateRejectedException.class);
        assertThatThrownBy(() -> rounds.coordinator().start(caller(new MockHttpSession()))).isInstanceOf(UpdateRejectedException.class);
        assertThatThrownBy(() -> rounds.end(owner, t.form(), true)).isInstanceOf(UpdateRejectedException.class);
    }

    @Test void noSecondWriterOrIntermediatePublicationBeforeReflection() throws Exception {
        var t = issue();
        pause = true;
        try (var executor = Executors.newSingleThreadExecutor()) {
            var first = executor.submit(() -> commit(t, null));
            try {
                assertThat(recorded.await(20, TimeUnit.SECONDS)).isTrue();
                assertThat(rounds.view(owner).operation().inProgress()).isTrue();
                assertThat(rounds.view(owner).inputs().edit()).isEqualTo(edit);
                assertThat(rounds.view(owner).inputs().fresh()).isEqualTo(origin);
                assertThatThrownBy(() -> commit(t, null)).isInstanceOfSatisfying(UpdateRejectedException.class,
                        ex -> assertThat(ex.reasonCode()).isEqualTo(BUSY));
            } finally { resume.countDown(); }
            assertThat(first.get(20, TimeUnit.SECONDS).state()).isEqualTo(COMMITTED);
        }
        assertThat(rounds.view(owner).inputs().edit()).isNull();
    }
}
