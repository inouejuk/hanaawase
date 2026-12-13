package jp.hanaawase.web.application;

import java.util.List;
import java.util.UUID;
import java.util.stream.IntStream;
import java.util.stream.Stream;
import jp.hanaawase.persistence.GameModels.RoundView;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import org.springframework.mock.web.MockHttpSession;

import static jp.hanaawase.web.application.InputModels.*;
import static jp.hanaawase.web.application.OperationStore.State.*;
import static jp.hanaawase.web.application.UpdateCoordinator.*;
import static org.assertj.core.api.Assertions.*;
import static org.junit.jupiter.params.provider.Arguments.arguments;

/** P2-C18, 53, 64, 65, 67, 75. Fixture creates the next NEW in place of STEP09. */
class RoundCommitServiceTest extends RoundSaveFixture {
    private static final List<Integer> A = IntStream.rangeClosed(1, 16).boxed().toList();
    private static final List<Integer> B = IntStream.rangeClosed(17, 32).boxed().toList();
    private final DatabaseUpdateTest.MutableClock clock = new DatabaseUpdateTest.MutableClock();
    private final Caller owner = caller(new MockHttpSession());
    private final Caller other = caller(new MockHttpSession());
    private final RoundDraftService rounds = new RoundDraftService(clock);
    private final RoundCommitService saves = new RoundCommitService(rounds);

    @BeforeEach void start() { rounds.coordinator().start(owner); }

    private FormStore.Form newDraft(Input input) throws Exception {
        var next = confirmed(A, B).data();
        var empty = new Input(players, List.of(), List.of(), null, Stage.NEW, null, true);
        var seed = new DraftSeed(gameId, next.roundNo(), next.totalRounds(), empty,
                next.baseSnapshot(), next.returnContext());
        var start = rounds.prepareAction(owner, Action.NEXT_ROUND, seed.target());
        var id = rounds.submit(owner, start, Action.NEXT_ROUND, null, new byte[0], command ->
                new Completion<>(CompletionKind.SUCCESS, rounds.drafts().createNew(command.update(), () -> seed))).value();
        return retain(rounds.prepareForm(owner, id), input);
    }

    private FormStore.Form retain(FormStore.Form form, Input input) {
        rounds.submit(owner, form, Action.UPDATE_INPUT, null, new byte[0], command -> {
            rounds.drafts().retainInput(command.update(), form.id(), input);
            return new Completion<>(CompletionKind.SUCCESS, null);
        });
        return rounds.prepareForm(owner, form.id());
    }

    private OperationTokens.Issued ready() throws Exception {
        var form = newDraft(new Input(players, A, B, null, Stage.C_CONFIRMED, 1L, true));
        return saves.issue(owner, database, form);
    }

    private OperationStore.Status submit(OperationTokens.Issued token) throws Exception {
        return saves.commit(owner, database, token.form(), token.value(), token.inquiryId());
    }

    private void assertResult(OperationStore.Status status, int number) {
        var target = Target.round(gameId, number);
        assertThat(status.state()).isEqualTo(COMMITTED);
        assertThat(status.action()).isEqualTo(Action.SAVE_NEW);
        assertThat(status.target()).isEqualTo(target);
        assertThat(status.result()).isEqualTo(new OperationStore.Result(target.id(),
                new ReturnContext(Screen.S06, null, gameId, number, 0)));
        assertThat(status.recoveryRequired()).isFalse();
        assertThat(database.hasOpenConnections()).isFalse();
        assertThat(rounds.status(owner, status.inquiryId())).isEqualTo(status);
        assertThat(rounds.view(owner).inputs()).isEqualTo(new RoundDraftService.Inputs(null, null, null, List.of()));
    }

    @Test void twelveExplicitSavesReleaseEachDraftAndKeepOnlyTheLatestResult() throws Exception {
        gameId = games.startGame(12, players).gameId();
        OperationTokens.Issued previous = null;
        for (int number = 1; number <= 12; number++) {
            var token = ready();
            assertThat(token.action()).isEqualTo(Action.SAVE_NEW);
            assertThat(token.form().kind()).isEqualTo(FormStore.Kind.DRAFT);
            var before = rounds.view(owner);
            assertThat(before.inputs().unaccepted()).hasSize(1);
            if (previous != null) {
                // The previous result still exists while the next form is unaccepted.
                assertThat(submit(previous).target()).isEqualTo(Target.round(gameId, number - 1));
                assertThat(rounds.view(owner)).isEqualTo(before);
            }
            var result = submit(token);
            assertResult(result, number);
            assertThat(result.inquiryId()).isEqualTo(token.inquiryId());
            var after = rounds.view(owner);
            assertThat(after.operation().generation()).isEqualTo(before.operation().generation() + 1);
            clock.now = clock.now.plusSeconds(1);
            assertThat(submit(token)).isEqualTo(result);
            assertThatThrownBy(() -> rounds.prepareForm(owner, token.form().id()))
                    .isInstanceOf(UpdateRejectedException.class);
            if (previous != null) {
                var retired = previous;
                assertThat(rounds.status(owner, retired.inquiryId()).state()).isEqualTo(RECORD_UNKNOWN);
                assertThatThrownBy(() -> submit(retired)).isInstanceOf(UpdateRejectedException.class);
            }
            assertThat(rounds.view(owner)).isEqualTo(after);
            assertThat(rounds.status(owner, token.inquiryId())).isEqualTo(result);
            assertThat(games.game(gameId).confirmedRoundCount()).isEqualTo(number);
            previous = token;
        }
        assertThat(games.game(gameId).status()).isEqualTo("COMPLETED");
    }

    @Test void fillingTheGapReturnsTheSavedRoundEvenWhenItIsNotLastInTheSummary() throws Exception {
        assertResult(submit(ready()), 1);
        // Copy the fixture's first round into slot 3, leaving slot 2 vacant.
        committed(c -> {
            try (var statement = c.createStatement()) {
                statement.executeUpdate("INSERT INTO rounds VALUES(" + gameId + ",3)");
                var first = " WHERE game_id=" + gameId + " AND round_no=1";
                statement.executeUpdate("INSERT INTO round_results SELECT game_id,3,player_id,seat_no,"
                        + "card_points,yaku_points,round_score FROM round_results" + first);
                statement.executeUpdate("INSERT INTO captured_cards SELECT game_id,3,player_id,card_id"
                        + " FROM captured_cards" + first);
                statement.executeUpdate("INSERT INTO round_yaku_results SELECT game_id,3,player_id,"
                        + "yaku_code,yaku_name,yaku_points,is_applied FROM round_yaku_results" + first);
            }
            return gameId;
        });
        assertResult(submit(ready()), 2);
        var summary = games.summary(gameId, null);
        assertThat(summary.rounds()).extracting(RoundView::roundNo).containsExactly(1, 2, 3);
        assertThat(summary.game().status()).isEqualTo("COMPLETED");
    }

    static Stream<Arguments> ineligible() {
        return Stream.of(
                arguments(false, Stage.C_CONFIRMED, 1L, null, null),
                arguments(true, Stage.B_VALID, 1L, null, null),
                arguments(true, Stage.C_CONFIRMED, null, null, null),
                arguments(true, Stage.C_CONFIRMED, 0L, null, null),
                arguments(true, Stage.C_CONFIRMED, 1L, List.of(), null),
                arguments(true, Stage.C_CONFIRMED, 1L, List.of(1), null),
                arguments(true, Stage.C_CONFIRMED, 1L, null, List.of()),
                arguments(true, Stage.C_CONFIRMED, 1L, null, List.of(17)));
    }

    @ParameterizedTest @MethodSource("ineligible")
    void bothIssuanceAndAdmissionRequireCurrentConfirmation(boolean participants, Stage stage, Long confirmed,
            List<Integer> pendingA, List<Integer> pendingB) throws Exception {
        var form = newDraft(new Input(players, A, B, pendingA, pendingB, stage, confirmed, participants));
        assertThat(form.version().revision()).isOne();
        assertThatThrownBy(() -> saves.issue(owner, database, form)).isInstanceOf(UpdateRejectedException.class);
        assertThat(rounds.view(owner).inputs().unaccepted()).isEmpty();
        // Even a matching token from the lower-level fixture cannot replace the admission check.
        var token = rounds.issue(owner, form, Action.SAVE_NEW);
        var before = rounds.view(owner);
        assertThatThrownBy(() -> submit(token)).isInstanceOf(UpdateRejectedException.class);
        assertThat(rounds.view(owner)).isEqualTo(before);
        assertThat(rounds.status(owner, token.inquiryId()).state()).isEqualTo(UNACCEPTED);
        assertThat(games.game(gameId).confirmedRoundCount()).isZero();
    }

    @Test void neitherAnEditNorItsFrozenOriginCanBeSavedAsNew() throws Exception {
        assertResult(submit(ready()), 1);
        var original = ready();
        var draft = rounds.view(owner).inputs().fresh();
        var seed = new DraftSeed(gameId, 1, 3, new Input(players, A, B, null, Stage.C_CONFIRMED, 0L, true),
                draft.data().baseSnapshot(), new ReturnContext(Screen.S02, draft.id(), gameId, 2, 0));
        var open = rounds.prepareAction(owner, Action.START_EDIT, seed.target());
        var editId = rounds.submit(owner, open, Action.START_EDIT, null, new byte[0], command ->
                new Completion<>(CompletionKind.SUCCESS, rounds.drafts().createEdit(command.update(),
                        new DraftRef(draft.id(), draft.revision()), () -> seed))).value();
        var edit = rounds.prepareForm(owner, editId);
        var blocked = rounds.prepareForm(owner, draft.id());
        var editToken = rounds.issue(owner, edit, Action.SAVE_EDIT);
        var before = rounds.view(owner);
        assertThatThrownBy(() -> submit(original)).isInstanceOf(UpdateRejectedException.class);
        assertThatThrownBy(() -> saves.issue(owner, database, blocked)).isInstanceOf(UpdateRejectedException.class);
        assertThatThrownBy(() -> saves.issue(owner, database, edit)).isInstanceOf(UpdateRejectedException.class);
        assertThatThrownBy(() -> submit(editToken)).isInstanceOf(UpdateRejectedException.class);
        assertThat(rounds.view(owner)).isEqualTo(before);
        assertThat(before.inputs().fresh()).isEqualTo(draft);
        assertThat(games.game(gameId).confirmedRoundCount()).isOne();
    }

    @Test void aNewRevisionInvalidatesOldTabsAndInputTokensCannotAuthorizeSaving() throws Exception {
        var old = ready();
        var latest = retain(old.form(), rounds.view(owner).inputs().fresh().data().input());
        var confirmation = rounds.issue(owner, latest, Action.UPDATE_INPUT);
        var current = saves.issue(owner, database, latest);
        var before = rounds.view(owner);
        assertThatThrownBy(() -> submit(old)).isInstanceOf(UpdateRejectedException.class);
        assertThatThrownBy(() -> saves.issue(owner, database, old.form())).isInstanceOf(UpdateRejectedException.class);
        assertThatThrownBy(() -> saves.commit(owner, database, latest, old.value(), old.inquiryId()))
                .isInstanceOf(UpdateRejectedException.class);
        assertThatThrownBy(() -> saves.commit(owner, database, latest, current.value(), confirmation.inquiryId()))
                .isInstanceOf(UpdateRejectedException.class);
        assertThatThrownBy(() -> submit(confirmation)).isInstanceOf(UpdateRejectedException.class);
        assertThat(rounds.view(owner)).isEqualTo(before);
        assertThat(games.game(gameId).confirmedRoundCount()).isZero();
        assertResult(submit(current), 1);
    }

    @Test void explicitCancellationRejectsTheLatePostAndRebindsValidConfirmation() throws Exception {
        var old = ready();
        var before = rounds.view(owner);
        assertThat(rounds.status(owner, old.inquiryId()).state()).isEqualTo(UNACCEPTED);
        assertThat(rounds.view(owner)).isEqualTo(before);
        rounds.cancelInquiry(owner, old.inquiryId());
        var after = rounds.view(owner);
        assertThat(after.operation().generation()).isEqualTo(before.operation().generation() + 1);
        var fresh = after.inputs().fresh();
        assertThat(fresh.revision()).isEqualTo(old.form().version().revision() + 1);
        assertThat(fresh.data().input().confirmedRevision()).isEqualTo(fresh.revision());
        assertThat(after.inputs().unaccepted()).isEmpty();
        assertThat(rounds.status(owner, old.inquiryId()).state()).isEqualTo(RECORD_UNKNOWN);
        var current = saves.issue(owner, database, rounds.prepareForm(owner, fresh.id()));
        assertThat(current.inquiryId()).isNotEqualTo(old.inquiryId());
        assertThatThrownBy(() -> submit(old)).isInstanceOf(UpdateRejectedException.class);
        assertThat(games.game(gameId).confirmedRoundCount()).isZero();
        var saved = submit(current);
        assertThatThrownBy(() -> rounds.cancelInquiry(owner, current.inquiryId()))
                .isInstanceOf(UpdateRejectedException.class);
        assertResult(saved, 1);
    }

    @Test void aGenericConfirmationTokenCannotCommitTheCurrentDraftEvenWithTheRightTarget() throws Exception {
        var current = ready();
        var form = rounds.prepareAction(owner, Action.SAVE_NEW, current.form().target());
        var token = rounds.issue(owner, form, Action.SAVE_NEW);
        var before = rounds.view(owner);
        assertThatThrownBy(() -> saves.issue(owner, database, form)).isInstanceOf(UpdateRejectedException.class);
        assertThatThrownBy(() -> submit(token)).isInstanceOf(UpdateRejectedException.class);
        assertThat(rounds.view(owner)).isEqualTo(before);
        assertThat(games.game(gameId).confirmedRoundCount()).isZero();
        assertResult(submit(current), 1);
    }

    @Test void ownerAndOriginalFormAreRequiredEvenForResultOnlyReplay() throws Exception {
        var token = ready();
        var form = token.form();
        var v = form.version();
        var result = submit(token);
        var after = rounds.view(owner);
        for (var changed : List.of(
                new FormStore.Form(UUID.randomUUID(), form.kind(), form.target(), v),
                new FormStore.Form(form.id(), form.kind(), Target.round(gameId + 1, 1), v),
                new FormStore.Form(form.id(), form.kind(), Target.round(gameId, 2), v),
                new FormStore.Form(form.id(), form.kind(), form.target(),
                        new Version(v.bootId(), v.generation(), v.revision() + 1)))) {
            assertThatThrownBy(() -> saves.commit(owner, database, changed, token.value(), token.inquiryId()))
                    .isInstanceOf(UpdateRejectedException.class);
        }
        assertThatThrownBy(() -> saves.commit(owner, database, form, token.value(), UUID.randomUUID()))
                .isInstanceOf(UpdateRejectedException.class);
        assertThatThrownBy(() -> saves.commit(other, database, form, token.value(), token.inquiryId()))
                .isInstanceOf(UpdateRejectedException.class);
        assertThat(rounds.status(other, token.inquiryId()).state()).isEqualTo(RECORD_UNKNOWN);
        assertThat(submit(token)).isEqualTo(result);
        assertThat(rounds.view(owner)).isEqualTo(after);
        var restarted = new RoundDraftService(clock);
        restarted.coordinator().start(owner);
        assertThat(restarted.status(owner, token.inquiryId()).state()).isEqualTo(RECORD_UNKNOWN);
        assertThatThrownBy(() -> new RoundCommitService(restarted).commit(owner, database, form,
                token.value(), token.inquiryId()))
                .isInstanceOf(UpdateRejectedException.class);
        assertThat(games.game(gameId).confirmedRoundCount()).isOne();
    }

    @Test void lastSaveLinkIsOwnerOnlyAndReadingItDoesNotExtendTheLease() throws Exception {
        var token = ready();
        assertThat(rounds.lastRoundInquiry(owner)).isNull();
        assertResult(submit(token), 1);
        var saved = rounds.view(owner);
        clock.now = clock.now.plusSeconds(1799);
        assertThat(rounds.lastRoundInquiry(other)).isNull();
        assertThat(rounds.lastRoundInquiry(owner)).isEqualTo(token.inquiryId());
        assertThat(rounds.view(owner)).isEqualTo(saved);
        clock.now = clock.now.plusSeconds(1);
        assertThat(rounds.lastRoundInquiry(owner)).isNull();
        assertThat(rounds.view(owner).operation().ownership()).isEqualTo(UpdateView.Ownership.EXPIRED);
    }

    @Test void issuanceInquiryAndOwnerRejectionDoNotExtendTheThirtyMinuteLease() throws Exception {
        var token = ready();
        var before = rounds.view(owner);
        clock.now = clock.now.plusMillis(1_799_999);
        assertThat(saves.issue(owner, database, token.form())).isSameAs(token);
        assertThat(rounds.status(owner, token.inquiryId()).state()).isEqualTo(UNACCEPTED);
        assertThatThrownBy(() -> saves.commit(other, database, token.form(), token.value(), token.inquiryId()))
                .isInstanceOf(UpdateRejectedException.class);
        assertThat(rounds.view(owner)).isEqualTo(before);
        clock.now = clock.now.plusMillis(1);
        assertThatThrownBy(() -> submit(token)).isInstanceOfSatisfying(UpdateRejectedException.class,
                e -> assertThat(e.reasonCode()).isEqualTo(UpdateRejectedException.Reason.EXPIRED));
        assertThat(rounds.view(owner).operation().ownership()).isEqualTo(UpdateView.Ownership.NONE);
        assertThat(games.game(gameId).confirmedRoundCount()).isZero();
    }
}
