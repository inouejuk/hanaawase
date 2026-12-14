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
