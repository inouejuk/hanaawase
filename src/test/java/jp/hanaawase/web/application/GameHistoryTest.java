package jp.hanaawase.web.application;

import java.nio.file.Path;
import java.sql.SQLException;
import java.util.List;
import java.util.stream.IntStream;
import jp.hanaawase.Main;
import jp.hanaawase.io.RoundJsonReader;
import jp.hanaawase.persistence.GameModels.SeatChange;
import jp.hanaawase.persistence.GameModels.Standing;
import jp.hanaawase.persistence.GameService;
import jp.hanaawase.persistence.SqliteDatabase;
import jp.hanaawase.scoring.ScoreModels.PlayerCards;
import jp.hanaawase.scoring.ScoreModels.RoundInput;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

class GameHistoryTest extends RoundSaveFixture {
    private static final List<Integer> ALL = IntStream.rangeClosed(1, 48).boxed().toList();

    private GameService.History history() throws Exception {
        return new SqliteDatabase(database).transaction(false, c -> GameService.history(c, gameId));
    }

    @Test void tiedSeatsRetainTheirActualPlayersAndAgreeWithEveryCliRange() throws Exception {
        save(confirmed(ALL, List.of()));
        long originalB = players.get(1);
        long otherB = games.registerPlayer("代打").playerId();
        games.registerSubstitute(gameId, 2, otherB);
        players = List.of(players.get(0), otherB, players.get(2));
        save(confirmed(List.of(), ALL));
        // The Phase1 zero-score fixture has odd monthly counts. Its saved results are still readable.
        var zero = RoundJsonReader.read(Path.of("samples/rounds/three-way-tie.json"));
        games.saveRound(new RoundInput(gameId, 3, IntStream.range(0, 3)
                .mapToObj(i -> new PlayerCards(players.get(i), zero.capturedCards().get(i).cardIds())).toList()), false);
        games.renamePlayer(otherB, "現在名");

        var result = history();
        assertThat(result.standingsByRound().get(1)).containsExactly(
                new Standing(1, 1116, 1), new Standing(2, -558, 2), new Standing(3, -558, 2));
        assertThat(result.standingsByRound().get(2)).containsExactly(
                new Standing(1, 558, 1), new Standing(2, 558, 1), new Standing(3, -1116, 3));
        assertThat(result.summary().changes()).containsExactly(new SeatChange(2, 2, originalB, otherB, "代打"));
        assertThat(result.summary().winningSeats()).containsExactly(1, 2);
        assertThat(result.summary()).isEqualTo(Main.execute(new String[]{
                database.path().toString(), "summary", Long.toString(gameId)}));
        for (int n = 1; n <= 3; n++) {
            var partial = games.summary(gameId, n);
            assertThat(result.standingsByRound().get(n)).isEqualTo(partial.standings());
            if (n < 3) assertThat(partial.winningSeats()).isEmpty();
        }
    }

    @Test void zeroAfterThreeSavedRoundsIsRankedButEmptyGameIsNot() throws Exception {
        var empty = history();
        assertThat(empty.standingsByRound()).isEmpty();
        assertThat(empty.summary().standings()).containsExactly(
                new Standing(1, 0, null), new Standing(2, 0, null), new Standing(3, 0, null));
        assertThat(empty.summary().winningSeats()).isEmpty();
        save(confirmed(ALL, List.of()));
        save(confirmed(List.of(), ALL));
        save(confirmed(List.of(), List.of()));
        var complete = history();
        assertThat(complete.standingsByRound().get(3)).containsExactly(
                new Standing(1, 0, 1), new Standing(2, 0, 1), new Standing(3, 0, 1));
        assertThat(complete.summary().winningSeats()).containsExactly(1, 2, 3);
    }

    // P2-C17-02. Each month is split 2/2. No yaku. Counts of 20/10/5/1 point cards
    // are (1,3,5,13), (1,5,2,8), (3,1,3,3) respectively, hence 88 points each.
    private static final List<Integer> TIE_A = List.of(3,4,5,8,10,11,14,15,18,20,22,23,27,28,29,30,38,39,42,44,46,47);
    private static final List<Integer> TIE_B = List.of(6,7,13,16,17,19,25,26,31,32,33,35,37,40,45,48);

    @Test void twoWinnersAtTenPointsLeaveThirdPlaceAtMinusTwenty() throws Exception {
        // C20-02: no yaku. Counts of 20/10/5/1 are (1,5,4,8), (2,4,2,8), (2,0,4,8).
        var first = save(confirmed(List.of(5,8,10,11,18,20,22,23,25,26,29,30,37,40,42,44,46,47),
                List.of(1,2,6,7,13,16,17,19,21,24,31,32,33,35,45,48)));
        assertThat(first.rounds().getFirst().results()).extracting(r -> r.score().cardPoints())
                .containsExactly(98, 98, 68);
        assertThat(first.rounds().getFirst().results()).allSatisfy(r -> assertThat(r.roles()).isEmpty());
        save(confirmed(TIE_A, TIE_B));
        save(confirmed(TIE_A, TIE_B));
        var result = history();
        for (int n = 1; n <= 3; n++)
            assertThat(result.standingsByRound().get(n)).containsExactly(
                    new Standing(1, 10, 1), new Standing(2, 10, 1), new Standing(3, -20, 3));
        assertThat(result.summary().winningSeats()).containsExactly(1, 2);
    }

    @Test void dealerFollowsTheNumberThroughTiesSubstitutionEditsAndGaps() throws Exception {
        var original = players;
        var replacements = List.of(games.registerPlayer("代理A").playerId(),
                games.registerPlayer("代理B").playerId(), games.registerPlayer("代理C").playerId());
        for (var scenario : List.of("A", "B", "C", "tie", "substitution")) {
            players = original;
            gameId = games.startGame(12, original).gameId();
            if (scenario.equals("substitution")) {
                for (int seat = 1; seat <= 3; seat++) games.registerSubstitute(gameId, seat, replacements.get(seat - 1));
                players = replacements;
            }
            boolean tie = scenario.equals("tie");
            for (int n = 1; n <= 12; n++) {
                int dealer = "ABCABCABCABC".charAt(n - 1) - 'A' + 1;
                var a = tie ? TIE_A : scenario.equals("A") ? ALL : List.<Integer>of();
                var b = tie ? TIE_B : scenario.equals("B") ? ALL : List.<Integer>of();
                var round = committed(c -> NewRoundSave.save(c, confirmed(c, a, b))).rounds().getLast();
                assertThat(round.roundNo()).isEqualTo(n);
                assertThat(round.dealer().seatNo()).isEqualTo(dealer);
                assertThat(round.dealer().playerId()).isEqualTo(players.get(dealer - 1));
                if (tie) {
                    assertThat(round.results()).allSatisfy(row -> {
                        assertThat(row.score().cardPoints()).isEqualTo(88);
                        assertThat(row.roles()).isEmpty();
                        assertThat(row.score().roundScore()).isZero();
                    });
                } else {
                    int winner = scenario.equals("substitution") ? 3 : scenario.charAt(0) - 'A' + 1;
                    assertThat(round.results().get(winner - 1).score().roundScore()).isEqualTo(1116);
                }
            }
        }
        for (int n = 12; n >= 1; n--) {
            int dealer = "ABCABCABCABC".charAt(n - 1) - 'A' + 1;
            var edited = games.saveRound(new RoundInput(gameId, n, List.of(new PlayerCards(players.get(0), ALL),
                    new PlayerCards(players.get(1), List.of()), new PlayerCards(players.get(2), List.of()))), true);
            var round = edited.rounds().get(n - 1);
            assertThat(round.results().getFirst().score().roundScore()).isEqualTo(1116);
            assertThat(round.dealer().seatNo()).isEqualTo(dealer);
            assertThat(round.dealer().playerId()).isEqualTo(replacements.get(dealer - 1));
            var gap = games.deleteRound(gameId, n, true);
            assertThat(gap.game().nextRoundNo()).isEqualTo(n);
            assertThat(gap.game().nextDealer().seatNo()).isEqualTo(dealer);
            var restored = committed(c -> NewRoundSave.save(c, confirmed(c, TIE_A, TIE_B)));
            assertThat(restored.rounds().get(n - 1).dealer()).isEqualTo(round.dealer());
            assertThat(restored.game().nextDealer()).isNull();
        }
        assertThat(history().summary().winningSeats()).containsExactly(1, 2, 3);
    }

    @Test void historyUsesOnlyTheSuppliedTransactionAndNeverCommitsIt() throws Exception {
        save(confirmed(ALL, List.of()));
        var before = history();
        var failure = rolledBack(c -> {
            var second = NewRoundSave.save(c, confirmed(c, List.of(), ALL));
            var inside = GameService.history(c, gameId);
            assertThat(inside.summary()).isEqualTo(second);
            assertThat(inside.standingsByRound()).containsOnlyKeys(1, 2);
            var outside = new SqliteDatabase(database).transaction(false, other -> GameService.history(other, gameId));
            assertThat(outside).isEqualTo(before);
            throw new SQLException("rollback fixture");
        });
        assertThat(failure).hasMessage("rollback fixture");
        assertThat(history()).isEqualTo(before);
    }
}
