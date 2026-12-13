package jp.hanaawase.web.application;

import java.util.List;
import java.util.stream.IntStream;
import jp.hanaawase.persistence.GameSnapshot;
import jp.hanaawase.persistence.SqliteDatabase;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import static jp.hanaawase.web.application.InputModels.*;
import static jp.hanaawase.web.application.UpdateRejectedException.Reason.*;
import static org.assertj.core.api.Assertions.assertThat;

class NewRoundRejectionTest extends RoundSaveFixture {
    @Test void onlyNewWithParticipantsAndCurrentConfirmationWithoutPendingInput() throws Exception {
        var a = List.of(1, 2);
        var b = List.of(5, 6);
        var draft = confirmed(a, b);
        long revision = draft.revision();
        expect(new DraftView(draft.id(), Mode.EDIT, revision, draft.data(), null), STALE);
        for (var input : List.of(
                new Input(players, a, b, null, Stage.C_CONFIRMED, revision, false),
                new Input(players, a, b, null, Stage.B_VALID, revision, true),
                new Input(players, a, b, null, Stage.C_CONFIRMED, null, true),
                new Input(players, a, b, null, Stage.C_CONFIRMED, revision - 1, true),
                new Input(players, a, b, List.of(), null, Stage.C_CONFIRMED, revision, true),
                new Input(players, a, b, null, List.of(), Stage.C_CONFIRMED, revision, true),
                new Input(players, a, b, List.of(3, 4), null, Stage.C_CONFIRMED, revision, true),
                new Input(players, a, b, null, List.of(7, 8), Stage.C_CONFIRMED, revision, true))) {
            expect(withInput(draft, input), STALE);
        }
    }

    @Test void rejectsUnknownDuplicateOverlappingAndOddMonthlyCardsAtSave() throws Exception {
        for (var ids : List.of(List.of(0, 1), List.of(48, 49), List.of(3, 3),
                List.of(1, 5), List.of(1, 2, 3, 5), IntStream.range(1, 48).boxed().toList())) {
            assertThat(rejected(confirmed(ids, List.of()))).isInstanceOf(IllegalArgumentException.class);
            assertThat(rejected(confirmed(List.of(), ids))).isInstanceOf(IllegalArgumentException.class);
        }
        assertThat(rejected(confirmed(List.of(1, 2), List.of(1, 3))))
                .isInstanceOf(IllegalArgumentException.class);
    }

    @Test void distinctPlayersMustBelongToTheRequestedGameAndSeat() throws Exception {
        long a = players.get(0), b = players.get(1), c = players.get(2);
        long outsider = games.registerPlayer("other").playerId();
        games.startGame(3, List.of(a, b, outsider));
        var draft = confirmed(List.of(), List.of());
        for (var order : List.of(List.of(a, b, a), List.of(b, a, c), List.of(a, b, outsider),
                List.of(a, b, Long.MAX_VALUE))) {
            var input = new Input(order, List.of(), List.of(), null, Stage.C_CONFIRMED, draft.revision(), true);
            expect(withInput(draft, input), PARTICIPANTS_REQUIRED);
        }
    }

    @Test void matchingFingerprintDoesNotAuthorizeMissingGameWrongNumberOrWrongTotal() throws Exception {
        var draft = confirmed(List.of(), List.of());
        expect(target(draft, Long.MAX_VALUE, 1, 3), STALE);
        expect(target(draft, gameId, 2, 3), STALE);
        expect(target(draft, gameId, 1, 6), STALE);
    }

    @Test void noOverwriteEvenWithFreshSnapshotOrAfterCompletion() throws Exception {
        var first = confirmed(List.of(), List.of());
        save(first);
        expect(first, STALE);
        var second = confirmed(List.of(1, 2), List.of());
        expect(target(second, gameId, 1, 3), STALE);
        save(second);
        save(confirmed(List.of(), List.of()));
        expect(target(second, gameId, 2, 3), STALE);
    }

    // In every case round 2 is still the next number and its players are still members.
    @ParameterizedTest
    @ValueSource(strings = {
            "UPDATE games SET started_at='changed' WHERE game_id=%d",
            "UPDATE game_players SET player_name_at_game='changed' WHERE game_id=%d AND seat_no=1",
            "UPDATE players SET is_active=0 WHERE player_id IN (SELECT player_id FROM game_players WHERE game_id=%d)",
            "UPDATE round_results SET round_score=round_score+1 WHERE game_id=%d AND round_no=1 AND seat_no=1",
            // Swap equivalent cards between A and C. Even a valid round with identical scores is a change.
            "UPDATE captured_cards SET player_id=(SELECT player_id FROM game_players WHERE game_id=%1$d"
                    + " AND seat_no=CASE captured_cards.card_id WHEN 3 THEN 3 ELSE 1 END)"
                    + " WHERE game_id=%1$d AND round_no=1 AND card_id IN (3,4)",
            "UPDATE round_yaku_results SET is_applied=1-is_applied WHERE game_id=%d AND round_no=1",
            "UPDATE cards SET name='changed' WHERE card_id=1"
    })
    void changedGameOrScoringDataIsAConflictBeforeCalculation(String sql) throws Exception {
        save(confirmed(List.of(1, 3), List.of()));
        var second = confirmed(List.of(), List.of());
        execute(sql.formatted(gameId));
        expect(second, STALE);
    }

    @Test void membershipAdditionInvalidatesEvenAnUnchangedLineup() throws Exception {
        long substitute = games.registerPlayer("substitute").playerId();
        var draft = confirmed(List.of(), List.of());
        games.registerSubstitute(gameId, 3, substitute);
        expect(draft, STALE);
    }

    @Test void orphanMembershipIsNotVisibleToTheFingerprintButStillRejected() throws Exception {
        var draft = confirmed(List.of(), List.of());
        var failure = rolledBack(c -> {
            try (var statement = c.createStatement()) {
                statement.execute("PRAGMA defer_foreign_keys=ON");
                statement.executeUpdate("INSERT INTO game_players VALUES(" + gameId + ",999,2,'orphan')");
            }
            assertThat(GameSnapshot.fingerprint(c, gameId)).isEqualTo(draft.data().baseSnapshot().fingerprint());
            return NewRoundSave.save(c, draft);
        });
        assertThat(failure).isInstanceOfSatisfying(UpdateRejectedException.class,
                e -> assertThat(e.reasonCode()).isEqualTo(STALE));
    }

    @Test void matchingFingerprintDoesNotReplaceValidationOfLatestCardMaster() throws Exception {
        var draft = confirmed(List.of(), List.of());
        execute("UPDATE cards SET month=2 WHERE card_id=1");
        expect(draft, STALE);
        assertThat(rejected(target(draft, gameId, 1, 3))).isInstanceOf(IllegalArgumentException.class);
    }

    private DraftView target(DraftView draft, long game, int number, int total) throws Exception {
        var fingerprint = new SqliteDatabase(database).transaction(false, c -> GameSnapshot.fingerprint(c, game));
        return new DraftView(draft.id(), draft.mode(), draft.revision(), new DraftSeed(game, number, total,
                draft.data().input(), new BaseSnapshot(fingerprint), draft.data().returnContext()), null);
    }

    private static DraftView withInput(DraftView draft, Input input) {
        var data = draft.data();
        return new DraftView(draft.id(), draft.mode(), draft.revision(), new DraftSeed(data.gameId(),
                data.roundNo(), data.totalRounds(), input, data.baseSnapshot(), data.returnContext()), null);
    }

    private void expect(DraftView draft, UpdateRejectedException.Reason reason) throws Exception {
        assertThat(rejected(draft)).isInstanceOfSatisfying(UpdateRejectedException.class,
                failure -> assertThat(failure.reasonCode()).isEqualTo(reason));
    }
}
