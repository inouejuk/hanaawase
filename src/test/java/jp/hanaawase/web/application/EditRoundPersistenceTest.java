package jp.hanaawase.web.application;

import java.sql.Connection;
import java.sql.SQLException;
import java.util.ConcurrentModificationException;
import java.util.List;
import java.util.UUID;
import java.util.stream.IntStream;
import jp.hanaawase.persistence.GameModels.*;
import jp.hanaawase.persistence.GameService;
import jp.hanaawase.persistence.GameSnapshot;
import jp.hanaawase.persistence.SqliteDatabase;
import jp.hanaawase.scoring.ScoreModels.RoundInput;
import org.junit.jupiter.api.DynamicTest;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestFactory;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import static jp.hanaawase.web.application.InputModels.*;
import static org.assertj.core.api.Assertions.*;

/** The caller owns the transaction. Exercise the EDIT input conversion and Phase1 persistence together. */
class EditRoundPersistenceTest extends RoundSaveFixture {
    private static final List<Integer> ALL = IntStream.rangeClosed(1, 48).boxed().toList();
    private static final List<Integer> A = ALL.subList(0, 16), B = ALL.subList(16, 32);

    private Summary replace(Connection c, int number, List<Integer> a, List<Integer> b) throws SQLException {
        var base = new BaseSnapshot(GameSnapshot.fingerprint(c, gameId));
        var input = new Input(players, a, b, null, Stage.C_CONFIRMED, 7L, true);
        var seed = new DraftSeed(gameId, number, 3, input, base, new ReturnContext(Screen.S10, null, gameId, number, 0));
        var draft = new DraftView(UUID.randomUUID(), Mode.EDIT, 7, seed, null);
        return GameService.saveEditedRound(c, gameId, number, 3, base.fingerprint(),
                (game, master) -> CardSelection.confirmedRound(master, draft));
    }

    @ParameterizedTest @ValueSource(ints = {1, 2, 3})
    void completedGameChangesWinnerAndPersonalHistoryOnlyForTheEditedRound(int number) throws Exception {
        long substitute = games.registerPlayer("代打").playerId();
        long original = players.get(1);
        games.registerSubstitute(gameId, 2, substitute);
        for (int n = 1; n <= 3; n++) save(confirmed(A, B));
        games.renamePlayer(substitute, "改名後");
        games.deactivatePlayer(substitute);
        var before = games.summary(gameId, null);
        assertThat(before.winningSeats()).containsExactly(1);
        assertThat(games.personalStats(substitute).confirmedRoundCount()).isZero();
        players = List.of(players.get(0), substitute, players.get(2));
        var db = new SqliteDatabase(database);
        var saved = db.transaction(true, c -> replace(c, number, List.of(), ALL));
        assertThat(saved.game()).isEqualTo(before.game());
        assertThat(saved.game().status()).isEqualTo("COMPLETED");
        assertThat(saved.winningSeats()).containsExactly(2);
        assertThat(saved.standings()).containsExactly(
                new Standing(1, -278, 2), new Standing(2, 846, 1), new Standing(3, -568, 3));
        var reopened = new GameService(database);
        var history = db.transaction(false, c -> GameService.history(c, gameId));
        assertThat(reopened.summary(gameId, null)).isEqualTo(saved).isEqualTo(history.summary());
        for (int n = 1; n <= 3; n++) {
            if (n != number) assertThat(reopened.round(gameId, n)).isEqualTo(before.rounds().get(n - 1));
            assertThat(history.standingsByRound().get(n).get(1).totalScore())
                    .isEqualTo(n < number ? -135L * n : 1116L - 135L * (n - 1));
        }
        var round = reopened.round(gameId, number);
        assertThat(round.dealer().seatNo()).isEqualTo(number);
        assertThat(round.dealer().playerId()).isEqualTo(players.get(number - 1));
        assertThat(round.results()).extracting(RoundPlayer::cardIds).containsExactly(List.of(), ALL, List.of());
        assertThat(round.results()).extracting(p -> p.score().roundScore()).containsExactly(-558, 1116, -558);
        assertThat(round.results().get(0).roles()).isEmpty();
        assertThat(round.results().get(2).roles()).isEmpty();
        var stats = reopened.personalStats(substitute);
        assertThat(stats.player().active()).isFalse();
        assertThat(stats.confirmedRoundCount()).isOne();
        assertThat(stats.averageScore()).isEqualTo(1116.0);
        assertThat(stats.history()).hasSize(16).allMatch(r -> r.roundNo() == number && r.nameAtGame().equals("代打"));
        assertThat(stats.roles()).contains(new RoleCount("OMOTE_SUGAWARA", 1, 0), new RoleCount("GOKO", 1, 1));
        assertThat(reopened.personalStats(original).confirmedRoundCount()).isEqualTo(2);
        assertThat(reopened.personalStats(original).totalScore()).isEqualTo(-270);
        var rows = db.transaction(false, c -> GameService.playerSummaries(c, false));
        assertThat(rows).filteredOn(row -> row.player().playerId() == substitute).singleElement()
                .satisfies(row -> assertThat(row.average()).isEqualTo("1116.0点／回戦"));
    }

    @Test void roleExclusionChangesAndRevertsWithoutAffectingAnotherGame() throws Exception {
        long first = gameId;
        var previous = save(confirmed(A, B));
        gameId = games.startGame(3, players).gameId();
        var other = save(confirmed(A, B));
        gameId = first;
        var db = new SqliteDatabase(database);
        var updated = db.transaction(true, c -> replace(c, 1, ALL, List.of()));
        assertThat(updated.game().nextRoundNo()).isEqualTo(2);
        assertThat(games.personalStats(players.get(0)).roles()).contains(new RoleCount("OMOTE_SUGAWARA", 2, 1));
        assertThat(games.summary(other.game().gameId(), null)).isEqualTo(other);
        var restored = db.transaction(true, c -> replace(c, 1, A, B));
        assertThat(restored).isEqualTo(previous);
        assertThat(games.personalStats(players.get(0)).roles()).hasSize(3)
                .contains(new RoleCount("OMOTE_SUGAWARA", 2, 2));
        assertThat(games.summary(other.game().gameId(), null)).isEqualTo(other);
    }

    @ParameterizedTest @ValueSource(strings = {
            "DELETE ON round_results",
            "INSERT ON round_results WHEN NEW.seat_no=2",
            "INSERT ON captured_cards WHEN NEW.card_id=27",
            "INSERT ON round_yaku_results WHEN NEW.yaku_code='GOKO'",
            "UPDATE ON games"
    })
    void failureInsideReplacementRestoresEveryOriginalRow(String event) throws Exception {
        save(confirmed(A, B));
        var before = save(confirmed(A, B));
        var db = new SqliteDatabase(database);
        var base = db.transaction(false, c -> GameSnapshot.fingerprint(c, gameId));
        assertThatThrownBy(() -> db.transaction(true, c -> {
            try (var statement = c.createStatement()) {
                statement.execute("CREATE TEMP TRIGGER fail AFTER " + event
                        + " BEGIN SELECT RAISE(ABORT, 'injected edit failure'); END");
            }
            return replace(c, 1, List.of(), ALL);
        })).isInstanceOf(SQLException.class).hasMessageContaining("injected edit failure");
        assertThat(games.summary(gameId, null)).isEqualTo(before);
        String after = db.transaction(false, c -> GameSnapshot.fingerprint(c, gameId));
        assertThat(after).isEqualTo(base);
    }

    @Test void missingOrStaleTargetCannotBeInsertedAndCallbackCannotRedirectTheEdit() throws Exception {
        save(confirmed(A, B));
        var db = new SqliteDatabase(database);
        String stale = db.transaction(false, c -> GameSnapshot.fingerprint(c, gameId));
        var previous = save(confirmed(A, B));
        String fresh = db.transaction(false, c -> GameSnapshot.fingerprint(c, gameId));
        assertThatThrownBy(() -> db.transaction(true, c -> replace(c, 3, A, B)))
                .isInstanceOf(ConcurrentModificationException.class);
        assertThatThrownBy(() -> db.transaction(true, c -> GameService.saveEditedRound(c, gameId, 1, 3, stale,
                (game, master) -> { throw new AssertionError("stale input reached conversion"); })))
                .isInstanceOf(ConcurrentModificationException.class);
        assertThatThrownBy(() -> db.transaction(true, c -> GameService.saveEditedRound(c, gameId, 1, 3, fresh,
                (game, master) -> new RoundInput(gameId, 2, List.of()))))
                .isInstanceOf(IllegalArgumentException.class).hasMessageContaining("Unexpected round target");
        assertThat(games.summary(gameId, null)).isEqualTo(previous);
    }

    @Test void onlyTheCallerSeesTheVerifiedReplacementAndCanStillRollItBack() throws Exception {
        var previous = save(confirmed(A, B));
        var db = new SqliteDatabase(database);
        assertThatThrownBy(() -> db.transaction(true, c -> {
            var saved = replace(c, 1, List.of(), ALL);
            assertThat(GameService.history(c, gameId).summary()).isEqualTo(saved).isNotEqualTo(previous);
            try (var other = database.open(false)) {
                assertThat(GameService.history(other, gameId).summary()).isEqualTo(previous);
            }
            throw new SQLException("abort in caller");
        })).isInstanceOf(SQLException.class).hasMessage("abort in caller");
        assertThat(games.summary(gameId, null)).isEqualTo(previous);
    }

    @Test void invalidConfirmedSelectionLeavesTheSavedCardsAndResultsUntouched() throws Exception {
        var previous = save(confirmed(A, B));
        var db = new SqliteDatabase(database);
        for (var invalid : List.of(List.of(7), List.of(5, 6, 7), List.of(9, 9), List.of(3, 4), List.of(8, 49))) {
            assertThatThrownBy(() -> db.transaction(true, c -> replace(c, 1, List.of(1, 3), invalid)))
                    .isInstanceOf(IllegalArgumentException.class);
        }
        assertThat(games.summary(gameId, null)).isEqualTo(previous);
    }

    @TestFactory List<DynamicTest> equivalentCardPermutationsPersistExactIdsAndUnchangedScores() throws Exception {
        save(confirmed(A, B));
        var db = new SqliteDatabase(database);
        var tests = CardCandidateExchangeTest.permutations(List.of(Mode.EDIT), (mode, a, b, c) -> {
            var saved = db.transaction(true, connection -> replace(connection, 1, a.ids(), b.ids()));
            assertThat(saved.rounds()).hasSize(1);
            var results = saved.rounds().getFirst().results();
            for (int i = 0; i < 3; i++) {
                var hand = List.of(a, b, c).get(i);
                assertThat(results.get(i).cardIds()).containsExactlyInAnyOrderElementsOf(hand.ids());
                hand.points().check(results.get(i).score());
            }
        });
        assertThat(tests).hasSize(102);
        return tests;
    }
}
