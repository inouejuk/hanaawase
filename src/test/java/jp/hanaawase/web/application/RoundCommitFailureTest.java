package jp.hanaawase.web.application;

import java.nio.file.Files;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.stream.IntStream;
import org.assertj.core.api.ThrowableAssert.ThrowingCallable;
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

/** Real NEW slot and Q allocation. Faults affect only this test's database or operation store. */
class RoundCommitFailureTest extends RoundSaveFixture {
    enum Hook { NONE, FAIL_RECORD, FAIL_AFTER_RELEASE, HOLD_BEFORE_RECORD, HOLD_AFTER_RELEASE }
    private final DatabaseUpdateTest.MutableClock clock = new DatabaseUpdateTest.MutableClock();
    private final Caller owner = caller(new MockHttpSession());
    private final Caller other = caller(new MockHttpSession());
    private final CountDownLatch reached = new CountDownLatch(1);
    private final CountDownLatch resume = new CountDownLatch(1);
    private Hook hook = Hook.NONE;
    private RoundDraftService rounds;
    private RoundCommitService saves;
    private DraftView original;
    private OperationTokens.Issued token;

    @BeforeEach void prepareConfirmedNew() throws Exception {
        rounds = new RoundDraftService(clock, control -> new OperationStore(control) {
            @Override void finish(UpdateCoordinator.AcceptedUpdate update, OperationTokens.Receipt receipt, State state, Result result) {
                assertThat(database.hasOpenConnections()).isFalse();
                assertThat(rounds.drafts().find(original.id())).isNotNull();
                if (state == COMMITTED) {
                    if (hook == Hook.FAIL_RECORD) throw new IllegalStateException("record injection");
                    if (hook == Hook.HOLD_BEFORE_RECORD) pause();
                }
                super.finish(update, receipt, state, result);
            }

            @Override Snapshot snapshot() {
                var snapshot = super.snapshot();
                if (snapshot.last() != null && snapshot.last().state() == COMMITTED
                        && rounds.drafts().find(original.id()) == null) {
                    // After release but before the new inputs have been published.
                    if (hook == Hook.FAIL_AFTER_RELEASE) {
                        hook = Hook.NONE;
                        throw new IllegalStateException("post-release injection");
                    }
                    if (hook == Hook.HOLD_AFTER_RELEASE) pause();
                }
                return snapshot;
            }
        });
        saves = new RoundCommitService(rounds);
        rounds.coordinator().start(owner);
        var q = confirmed(IntStream.rangeClosed(1, 16).boxed().toList(), IntStream.rangeClosed(17, 32).boxed().toList()).data();
        var input = new Input(players, q.input().aCardIds(), q.input().bCardIds(), null, Stage.C_CONFIRMED, 0L, true);
        var seed = new DraftSeed(gameId, q.roundNo(), q.totalRounds(), input, q.baseSnapshot(), q.returnContext());
        var start = rounds.prepareAction(owner, Action.NEXT_ROUND, seed.target());
        rounds.submit(owner, start, Action.NEXT_ROUND, null, new byte[0], command ->
                new Completion<>(CompletionKind.SUCCESS, rounds.drafts().createNew(command.update(), () -> seed)));
        original = rounds.view(owner).inputs().fresh();
        token = issue();
    }

    private OperationTokens.Issued issue() {
        return saves.issue(owner, database, rounds.prepareForm(owner, original.id()));
    }

    private OperationStore.Status commit(OperationTokens.Issued issued) {
        return saves.commit(owner, database, issued.form(), issued.value(), issued.inquiryId());
    }

    private OperationStore.Status status() { return rounds.status(owner, token.inquiryId()); }

    private static void rejects(UpdateRejectedException.Reason reason, ThrowingCallable work) {
        assertThatThrownBy(work).isInstanceOfSatisfying(UpdateRejectedException.class,
                e -> assertThat(e.reasonCode()).isEqualTo(reason));
    }

    private void assertInputRetained() {
        var current = rounds.view(owner).inputs().fresh();
        assertThat(current.id()).isEqualTo(original.id());
        assertThat(current.revision()).isEqualTo(original.revision() + 1);
        var old = original.data();
        var input = old.input();
        assertThat(current.data()).isEqualTo(new DraftSeed(old.gameId(), old.roundNo(), old.totalRounds(),
                new Input(input.playersBySeat(), input.aCardIds(), input.bCardIds(), null,
                        Stage.C_CONFIRMED, current.revision(), true), old.baseSnapshot(), old.returnContext()));
        assertThat(rounds.view(owner).inputs().unaccepted()).isEmpty();
        assertThat(rounds.view(owner).operation().recoveryRequired()).isFalse();
        rejects(INVALID_TOKEN, () -> commit(token));
        rejects(INVALID_TOKEN, () -> rounds.cancelInquiry(owner, token.inquiryId()));
    }

    @ParameterizedTest @ValueSource(strings = {
            "round_results WHEN NEW.seat_no=2", "captured_cards WHEN NEW.card_id=27",
            "round_yaku_results WHEN NEW.yaku_code='OMOTE_SUGAWARA'"
    })
    void partialWriteRollsBackAndOnlyExplicitFreshRequestCanSave(String event) throws Exception {
        execute("CREATE TRIGGER fail AFTER INSERT ON " + event + " BEGIN SELECT RAISE(ABORT,'fixture'); END");
        var before = Files.readAllBytes(database.path());
        clock.now = clock.now.plusSeconds(60);
        var failed = commit(token);
        assertThat(failed.state()).isEqualTo(ROLLED_BACK);
        assertThat(status()).isEqualTo(failed);
        assertThat(rounds.view(owner).operation().lastUsedAt()).isEqualTo(clock.now);
        assertInputRetained();
        assertThat(Files.readAllBytes(database.path())).isEqualTo(before);
        execute("DROP TRIGGER fail");
        var retry = issue();
        assertThat(retry.form().version().generation()).isEqualTo(token.form().version().generation() + 1);
        assertThat(retry.form().version().revision()).isEqualTo(original.revision() + 1);
        assertThat(retry.inquiryId()).isNotEqualTo(token.inquiryId());
        assertThat(retry.value().equals(token.value())).isFalse();
        rejects(INVALID_TOKEN, () -> saves.commit(owner, database, retry.form(), token.value(), retry.inquiryId()));
        assertThat(status()).isEqualTo(failed);
        assertThat(games.summary(gameId, null).rounds()).isEmpty();
        assertThat(commit(retry).state()).isEqualTo(COMMITTED);
        assertThat(status().state()).isEqualTo(RECORD_UNKNOWN);
        assertThat(rounds.view(owner).inputs().fresh()).isNull();
        assertThat(games.summary(gameId, null).rounds()).hasSize(1);
    }

    @Test void concurrentChangeAfterIssueAlsoBlocksRetryWithTheOldBase() throws Exception {
        execute("UPDATE game_players SET player_name_at_game='changed' WHERE seat_no=2");
        var before = Files.readAllBytes(database.path());
        rejects(STALE, () -> commit(token));
        assertThat(status().state()).isEqualTo(ROLLED_BACK);
        assertInputRetained();
        var retained = rounds.view(owner);
        rejects(STALE, this::issue);
        assertThat(rounds.view(owner)).isEqualTo(retained);
        assertThat(Files.readAllBytes(database.path())).isEqualTo(before);
    }

    @Test void unavailableConnectionBeforeBeginIsNotRollback() throws Exception {
        var path = database.path();
        var before = Files.readAllBytes(path);
        database.close();
        var failed = commit(token);
        assertThat(failed.state()).isEqualTo(REJECTED_BEFORE_EXECUTION);
        assertThat(status()).isEqualTo(failed);
        assertInputRetained();
        assertThat(Files.readAllBytes(path)).isEqualTo(before);
    }

    @Test void unconfirmedRollbackFreezesEvenWhenThereAreNoRows() throws Exception {
        // SQLite itself ends the transaction. The caller's own ROLLBACK cannot confirm it.
        execute("CREATE TRIGGER uncertain AFTER INSERT ON captured_cards BEGIN SELECT RAISE(ROLLBACK,'fixture'); END");
        rejects(RECOVERY_REQUIRED, () -> commit(token));
        assertStopped(UNKNOWN);
        assertThat(games.summary(gameId, null).rounds()).isEmpty();
    }

    @ParameterizedTest @EnumSource(value = Hook.class, names = {"FAIL_RECORD", "FAIL_AFTER_RELEASE"})
    void observedCommitNeverBecomesRollbackOrAllowsAnotherUpdate(Hook fault) throws Exception {
        hook = fault;
        assertThatThrownBy(() -> commit(token)).isInstanceOf(IllegalStateException.class).hasMessageContaining("injection");
        assertStopped(fault == Hook.FAIL_RECORD ? UNKNOWN : COMMITTED);
        assertThat(games.summary(gameId, null).rounds()).hasSize(1);
    }

    private void assertStopped(OperationStore.State state) {
        var record = status();
        assertThat(record.state()).isEqualTo(state);
        assertThat(record.recoveryRequired()).isTrue();
        var frozen = rounds.view(owner);
        assertThat(frozen.inputs().fresh()).isEqualTo(original);
        assertThat(frozen.operation().inProgress()).isFalse();
        clock.now = clock.now.plusSeconds(7200);
        if (state == COMMITTED) assertThat(commit(token)).isEqualTo(record);
        else rejects(INVALID_TOKEN, () -> commit(token));
        rejects(RECOVERY_REQUIRED, () -> rounds.coordinator().start(other));
        rejects(RECOVERY_REQUIRED, () -> rounds.end(owner, token.form(), true));
        rejects(RECOVERY_REQUIRED, () -> rounds.cancelInquiry(owner, token.inquiryId()));
        rejects(RECOVERY_REQUIRED, () -> rounds.prepareSetup(owner));
        rejects(RECOVERY_REQUIRED, this::issue);
        assertThat(status()).isEqualTo(record);
        assertThat(rounds.view(owner)).isEqualTo(frozen);
        assertThat(database.hasOpenConnections()).isFalse();
    }

    private void pause() {
        reached.countDown();
        try { assertThat(resume.await(20, TimeUnit.SECONDS)).isTrue(); }
        catch (InterruptedException interrupted) { throw new AssertionError(interrupted); }
    }

    @ParameterizedTest @EnumSource(value = Hook.class, names = {"HOLD_BEFORE_RECORD", "HOLD_AFTER_RELEASE"})
    void sameLockProtectsRecordingReleaseAndPublicationEvenPastExpiry(Hook position) throws Exception {
        hook = position;
        try (var executor = Executors.newSingleThreadExecutor()) {
            var first = executor.submit(() -> commit(token));
            try {
                assertThat(reached.await(20, TimeUnit.SECONDS)).isTrue();
                clock.now = clock.now.plusSeconds(31 * 60);
                var running = rounds.view(owner);
                assertThat(running.operation().inProgress()).isTrue();
                assertThat(running.inputs().fresh()).isEqualTo(original);
                assertThat(status().state()).isEqualTo(position == Hook.HOLD_BEFORE_RECORD ? IN_PROGRESS : COMMITTED);
                assertThat(rounds.status(other, token.inquiryId()).state()).isEqualTo(RECORD_UNKNOWN);
                rejects(BUSY, () -> commit(token));
                rejects(BUSY, () -> rounds.end(owner, token.form(), true));
                rejects(BUSY, () -> rounds.cancelInquiry(owner, token.inquiryId()));
                rejects(BUSY, () -> rounds.prepareSetup(owner));
                rejects(BUSY, () -> rounds.coordinator().start(other));
                assertThat(rounds.view(owner)).isEqualTo(running);
            } finally { resume.countDown(); }
            assertThat(first.get(20, TimeUnit.SECONDS).state()).isEqualTo(COMMITTED);
        }
        var finished = rounds.view(owner);
        assertThat(finished.operation().inProgress()).isFalse();
        assertThat(finished.operation().lastUsedAt()).isEqualTo(clock.now);
        assertThat(finished.operation().generation()).isEqualTo(token.form().version().generation() + 1);
        assertThat(finished.inputs().fresh()).isNull();
        assertThat(games.summary(gameId, null).rounds()).hasSize(1);
    }
}
