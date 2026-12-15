package jp.hanaawase.web.application;

import java.sql.Connection;
import java.sql.SQLException;
import java.util.ConcurrentModificationException;
import java.util.List;
import java.util.stream.IntStream;
import jp.hanaawase.persistence.GameModels.*;
import jp.hanaawase.persistence.GameService;
import jp.hanaawase.persistence.GameSnapshot;
import jp.hanaawase.persistence.SqliteDatabase;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import static jp.hanaawase.web.application.InputModels.Screen;
import static org.assertj.core.api.Assertions.*;

/** Phase1 cascade, recalculation and verification in a transaction owned by the caller. */
class DeleteRoundPersistenceTest extends RoundSaveFixture {
    private static final List<Integer> ALL = IntStream.rangeClosed(1, 48).boxed().toList();
    private static final List<Integer> A = ALL.subList(0, 16), B = ALL.subList(16, 32);
    private SqliteDatabase db;

    @BeforeEach void connect() throws Exception { db = new SqliteDatabase(database); }

    private String base() throws Exception {
        return db.transaction(false, c -> GameSnapshot.fingerprint(c, gameId));
    }

    private Summary delete(int number) throws Exception {
        var game = games.game(gameId);
        var snapshot = base();
        return db.transaction(true, c -> GameService.deleteRound(c, gameId, number, game.totalRounds(),
                snapshot, current -> assertThat(current).isEqualTo(game)));
    }

    private void assertRemoved(Connection c, int number) throws SQLException {
        for (String table : List.of("rounds", "round_results", "captured_cards", "round_yaku_results")) {
            try (var statement = c.prepareStatement("SELECT 1 FROM " + table + " WHERE game_id=? AND round_no=?")) {
                statement.setLong(1, gameId);
                statement.setInt(2, number);
                try (var rows = statement.executeQuery()) {
                    assertThat(rows.next()).as(table).isFalse();
                }
            }
        }
    }

    @ParameterizedTest @ValueSource(ints = {1, 2, 3})
    void completedGameReopensAndOnlyTheSelectedSubstituteAppearanceDisappears(int number) throws Exception {
        long substitute = games.registerPlayer("代打").playerId();
        games.registerSubstitute(gameId, 2, substitute);
        var regular = players;
        var alternate = List.of(regular.get(0), substitute, regular.get(2));
        for (int n = 1; n <= 3; n++) {
            players = n == number ? alternate : regular;
            save(n == number ? confirmed(List.of(), ALL) : confirmed(A, B));
        }
        var before = games.summary(gameId, null);
        assertThat(before.winningSeats()).containsExactly(2);
        assertThat(games.personalStats(substitute).history()).hasSize(16);
        assertThat(games.inProgressGameIds(regular.get(1))).isEmpty();
        games.renamePlayer(substitute, "改名後");
        games.deactivatePlayer(substitute);

        var after = delete(number);
        assertThat(after.game().status()).isEqualTo("IN_PROGRESS");
        assertThat(after.game().nextDealer()).isEqualTo(new NextDealer(number, number));
        assertThat(after.game().participants()).isEqualTo(before.game().participants());
        assertThat(after.rounds()).isEqualTo(before.rounds().stream().filter(r -> r.roundNo() != number).toList());
        assertThat(after.winningSeats()).isEmpty();
        assertThat(after.changes()).isEmpty();
        assertThat(after.standings()).containsExactly(
                new Standing(1, 280, 1), new Standing(2, -270, 3), new Standing(3, -10, 2));
        var history = db.transaction(false, c -> {
            assertRemoved(c, number);
            return GameService.history(c, gameId);
        });
        assertThat(history.summary()).isEqualTo(after);
        assertThat(history.standingsByRound()).hasSize(2).doesNotContainKey(number);
        assertThat(history.standingsByRound().get(after.rounds().getFirst().roundNo()).getFirst())
                .isEqualTo(new Standing(1, 140, 1));
        var stats = games.personalStats(substitute);
        assertThat(stats.player().active()).isFalse();
        assertThat(stats.participatedGames()).containsExactly(gameId);
        assertThat(stats.confirmedRoundCount()).isZero();
        assertThat(stats.averageScore()).isNull();
        assertThat(stats.history()).isEmpty();
        assertThat(stats.roles()).isEmpty();
        assertThat(games.personalStats(regular.get(0)).averageScore()).isEqualTo(140.0);
        var rows = db.transaction(false, c -> GameService.playerSummaries(c, false));
        assertThat(rows).allSatisfy(row -> assertThat(row.games()).containsExactly(gameId));
        assertThat(rows).filteredOn(row -> row.player().playerId() == substitute).singleElement()
                .satisfies(row -> assertThat(row.average()).isEqualTo("未算出"));
        assertThatThrownBy(() -> games.renamePlayer(regular.get(1), "変更不可"))
                .isInstanceOf(GameService.PlayerChangeBlockedException.class);
        assertThatThrownBy(() -> games.deactivatePlayer(regular.get(1)))
                .isInstanceOf(GameService.PlayerChangeBlockedException.class);

        // The same inactive member may confirm the missing round in the original seat.
        players = alternate;
        assertThat(save(confirmed(List.of(), ALL))).isEqualTo(before);
        assertThat(games.personalStats(substitute).player().active()).isFalse();
        assertThat(games.inProgressGameIds(regular.get(1))).isEmpty();
    }

    @Test void multipleGapsAndNoSavedRoundsKeepNumbersMembershipsAndTheOtherGame() throws Exception {
        var other = save(confirmed(ALL, List.of()));
        gameId = games.startGame(6, players).gameId();
        long substitute = games.registerPlayer("代打").playerId();
        games.registerSubstitute(gameId, 2, substitute);
        var regular = players;
        for (int n = 1; n <= 3; n++) save(confirmed(A, B));
        players = List.of(regular.get(0), substitute, regular.get(2));
        var before = save(confirmed(A, B));
        assertThat(before.game().nextRoundNo()).isEqualTo(5);
        var gap = delete(2);
        assertThat(gap.rounds()).extracting(RoundView::roundNo).containsExactly(1, 3, 4);
        assertThat(gap.game().nextDealer()).isEqualTo(new NextDealer(2, 2));
        var second = db.transaction(false, c -> GameResumeService.prepare(c, gameId, 2, Screen.S09, false));
        assertThat(second.input().playersBySeat()).isEqualTo(regular);
        assertThat(second.input().participantsConfirmed()).isFalse();
        players = regular;
        assertThat(save(confirmed(A, B))).isEqualTo(before);
        var fifth = db.transaction(false, c -> GameResumeService.prepare(c, gameId, 5, Screen.S07, false));
        assertThat(fifth.input().playersBySeat()).containsExactly(regular.get(0), substitute, regular.get(2));
        assertThat(fifth.input().participantsConfirmed()).isFalse();

        delete(2);
        assertThat(delete(4).game().nextRoundNo()).isEqualTo(2);
        assertThat(delete(1).rounds()).containsExactly(before.rounds().get(2));
        var empty = delete(3);
        assertThat(empty.rounds()).isEmpty();
        assertThat(empty.game().participants()).isEqualTo(before.game().participants());
        assertThat(empty.game().nextDealer()).isEqualTo(new NextDealer(1, 1));
        assertThat(empty.standings()).containsExactly(
                new Standing(1, 0, null), new Standing(2, 0, null), new Standing(3, 0, null));
        var first = db.transaction(false, c -> GameResumeService.prepare(c, gameId, 1, Screen.S09, false));
        assertThat(first.input().playersBySeat()).containsExactly(regular.get(0), 0L, regular.get(2));
        assertThat(first.input().participantsConfirmed()).isFalse();
        assertThat(games.summary(other.game().gameId(), null)).isEqualTo(other);
        assertThat(games.personalStats(regular.get(0)).averageScore()).isEqualTo(1116.0);
    }

    @ParameterizedTest @ValueSource(ints = {6, 9, 12})
    void finalNumberAloneCannotKeepAGameComplete(int total) throws Exception {
        gameId = games.startGame(total, players).gameId();
        db.transaction(true, c -> {
            for (int i = 1; i <= total; i++) NewRoundSave.save(c, confirmed(c, A, B));
            return null;
        });
        assertThat(games.game(gameId).status()).isEqualTo("COMPLETED");
        var after = delete(2);
        assertThat(after.game().status()).isEqualTo("IN_PROGRESS");
        assertThat(after.rounds().getLast().roundNo()).isEqualTo(total);
        assertThat(after.game().nextRoundNo()).isEqualTo(2);
        assertThat(after.winningSeats()).isEmpty();
    }

    @Test void aMissingRoundOrChangedGameNeverReachesTheApprovalCallback() throws Exception {
        save(confirmed(A, B));
        var stale = base();
        var before = save(confirmed(A, B));
        var current = base();
        for (int number : List.of(1, 3)) {
            assertThatThrownBy(() -> db.transaction(true, c -> GameService.deleteRound(c, gameId, number, 3,
                    number == 1 ? stale : current, game -> { throw new AssertionError("unexpected approval"); })))
                    .isInstanceOf(ConcurrentModificationException.class);
        }
        assertThatThrownBy(() -> db.transaction(true, c -> GameService.deleteRound(c, gameId, 1, 3, current,
                game -> { throw new IllegalArgumentException("refused"); })))
                .isInstanceOf(IllegalArgumentException.class).hasMessage("refused");
        assertThat(base()).isEqualTo(current);
        assertThat(games.summary(gameId, null)).isEqualTo(before);
    }

    @Test void onlyTheCallerSeesTheDeletionAndCanStillRollItBack() throws Exception {
        var before = save(confirmed(ALL, List.of()));
        var snapshot = base();
        assertThatThrownBy(() -> db.transaction(true, c -> {
            var after = GameService.deleteRound(c, gameId, 1, 3, snapshot, game -> assertThat(game).isEqualTo(before.game()));
            assertThat(after.rounds()).isEmpty();
            assertRemoved(c, 1);
            try (var other = database.open(false)) {
                assertThat(GameService.history(other, gameId).summary()).isEqualTo(before);
            }
            throw new SQLException("abort in caller");
        })).isInstanceOf(SQLException.class).hasMessage("abort in caller");
        assertThat(base()).isEqualTo(snapshot);
    }

    @ParameterizedTest @ValueSource(strings = {"DELETE ON rounds", "DELETE ON round_results",
            "DELETE ON captured_cards", "DELETE ON round_yaku_results", "UPDATE ON games"})
    void cascadeOrStatusFailureRestoresTheEntireCompletedGame(String event) throws Exception {
        for (int i = 1; i <= 3; i++) save(confirmed(ALL, List.of()));
        var snapshot = base();
        assertThatThrownBy(() -> db.transaction(true, c -> {
            try (var statement = c.createStatement()) {
                statement.execute("CREATE TEMP TRIGGER fail AFTER " + event
                        + " BEGIN SELECT RAISE(ABORT, 'injected deletion failure'); END");
            }
            return GameService.deleteRound(c, gameId, 2, 3, snapshot, game -> {});
        })).isInstanceOf(SQLException.class).hasMessageContaining("injected deletion failure");
        assertThat(base()).isEqualTo(snapshot);
        assertThat(games.game(gameId).status()).isEqualTo("COMPLETED");
    }

    @Test void unexpectedLossOfAnotherRoundAbortsTheDeletion() throws Exception {
        save(confirmed(A, B));
        var before = save(confirmed(A, B));
        var snapshot = base();
        assertThatThrownBy(() -> db.transaction(true, c -> {
            try (var statement = c.createStatement()) {
                statement.execute("""
                        CREATE TEMP TRIGGER extra AFTER DELETE ON rounds WHEN OLD.round_no=1
                        BEGIN DELETE FROM rounds WHERE game_id=OLD.game_id AND round_no=2; END
                        """);
            }
            return GameService.deleteRound(c, gameId, 1, 3, snapshot, game -> {});
        })).isInstanceOf(ConcurrentModificationException.class);
        assertThat(base()).isEqualTo(snapshot);
        assertThat(games.summary(gameId, null)).isEqualTo(before);
    }
}
