package jp.hanaawase.web.application;

import java.util.List;
import java.util.Set;
import java.util.stream.IntStream;
import jp.hanaawase.persistence.GameModels.*;
import jp.hanaawase.persistence.GameService;
import jp.hanaawase.persistence.SqliteDatabase;
import jp.hanaawase.scoring.Yaku;
import org.junit.jupiter.api.DynamicTest;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestFactory;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import static jp.hanaawase.scoring.Yaku.*;
import static jp.hanaawase.web.application.InputModels.Mode;
import static org.assertj.core.api.Assertions.*;

class NewRoundSaveTest extends RoundSaveFixture {
    private static final List<Integer> A = ids(1, 16), B = ids(17, 32), C = ids(33, 48);

    private static List<Integer> ids(int first, int last) {
        return IntStream.rangeClosed(first, last).boxed().toList();
    }

    @Test void baselineMatchesPhaseOneAndTheCommittedTables() throws Exception {
        var summary = save(confirmed(A.reversed(), B));
        assertThat(games.summary(gameId, null)).isEqualTo(summary);
        assertThat(summary.rounds()).hasSize(1);
        var round = games.round(gameId, 1);
        assertThat(round).isEqualTo(summary.rounds().getFirst());
        assertThat(round.results()).extracting(RoundPlayer::playerId).containsExactlyElementsOf(players);
        assertThat(round.results()).extracting(RoundPlayer::cardIds).containsExactly(A, B, C);
        assertThat(round.results()).extracting(p -> p.score().cardPoints(), p -> p.score().yakuPoints(),
                p -> p.score().roundScore()).containsExactly(tuple(88, 90, 140), tuple(83, 0, -135), tuple(93, 40, -5));
        assertThat(round.results().get(0).roles()).containsExactlyInAnyOrder(
                new RoleDetail("AKATAN", "赤短", 40, true), new RoleDetail("OMOTE_SUGAWARA", "表菅原", 30, true),
                new RoleDetail("FUJISHIMA", "藤島", 20, true));
        assertThat(round.results().get(1).roles()).isEmpty();
        assertThat(round.results().get(2).roles()).containsExactlyInAnyOrder(
                new RoleDetail("KIRISHIMA", "桐島", 20, true), new RoleDetail("AMESHIMA", "雨島", 20, true));
        new SqliteDatabase(database).transaction(false, connection -> {
            try (var statement = connection.createStatement(); var rows = statement.executeQuery("""
                    SELECT (SELECT count(*) FROM rounds), count(*), (SELECT count(*) FROM captured_cards),
                           (SELECT count(*) FROM round_yaku_results), sum(card_points), sum(round_score)
                    FROM round_results
                    """)) {
                assertThat(rows.next()).isTrue();
                assertThat(List.of(rows.getInt(1), rows.getInt(2), rows.getInt(3), rows.getInt(4),
                        rows.getInt(5), rows.getInt(6))).containsExactly(1, 3, 48, 5, 264, 0);
            }
            return null;
        });
        for (var result : round.results()) {
            var stats = games.personalStats(result.playerId());
            assertThat(stats.confirmedRoundCount()).isOne();
            assertThat(stats.averageScore()).isEqualTo((double) result.score().roundScore());
        }
    }

    @Test void splitEveryMonthLeavesAnEmptyComplement() throws Exception {
        var first = ids(1, 48).stream().filter(id -> (id - 1) % 4 < 2).toList();
        var second = ids(1, 48).stream().filter(id -> (id - 1) % 4 >= 2).toList();
        save(confirmed(first, second));
        assertThat(games.round(gameId, 1).results()).extracting(RoundPlayer::cardIds)
                .containsExactly(first, second, List.of());
    }

    @ParameterizedTest @ValueSource(ints = {1, 2, 3})
    void allCardsInOneSeatRetainsEveryRoleAndBothZeroCardResults(int seat) throws Exception {
        var all = ids(1, 48);
        save(confirmed(seat == 1 ? all : List.of(), seat == 2 ? all : List.of()));
        var results = games.round(gameId, 1).results();
        assertThat(results).hasSize(3);
        var excluded = Set.of(SHIKO, ROKUTAN, OMOTE_SUGAWARA, HANAMI, TSUKIMI);
        for (var result : results) {
            boolean winner = result.seatNo() == seat;
            assertThat(result.playerId()).isEqualTo(players.get(result.seatNo() - 1));
            assertThat(result.cardIds()).isEqualTo(winner ? all : List.of());
            assertThat(result.score().cardPoints()).isEqualTo(winner ? 264 : 0);
            assertThat(result.score().yakuPoints()).isEqualTo(winner ? 470 : 0);
            assertThat(result.score().roundScore()).isEqualTo(winner ? 1116 : -558);
            if (winner) {
                assertThat(result.roles()).hasSize(16);
                for (Yaku yaku : Yaku.values()) {
                    assertThat(result.roles()).contains(new RoleDetail(yaku.name(), yaku.displayName(),
                            yaku.points(), !excluded.contains(yaku)));
                }
                assertThat(result.roles()).filteredOn(RoleDetail::applied).hasSize(11);
            } else assertThat(result.roles()).isEmpty();
        }
    }

    @Test void substituteContributesToTheSeatButHasSeparatePersonalStats() throws Exception {
        var original = players;
        save(confirmed(A, B));
        long substitute = games.registerPlayer("代打").playerId();
        games.registerSubstitute(gameId, 2, substitute);
        players = List.of(original.get(0), substitute, original.get(2));
        var summary = save(confirmed(A, B));
        assertThat(summary.standings()).extracting(Standing::totalScore).containsExactly(280L, -270L, -10L);
        assertThat(summary.changes()).containsExactly(new SeatChange(2, 2, original.get(1), substitute, "代打"));
        assertThat(games.round(gameId, 2).dealer()).isEqualTo(new Dealer(2, substitute, "代打"));
        for (long id : List.of(original.get(1), substitute)) {
            var stats = games.personalStats(id);
            assertThat(stats.confirmedRoundCount()).isOne();
            assertThat(stats.totalScore()).isEqualTo(-135);
        }
    }

    @Test void averagesCountOnlyTheActualPlayersAcrossGames() throws Exception {
        var original = players;
        save(confirmed(A, B));
        gameId = games.startGame(3, players).gameId();
        save(confirmed(A, B));
        long other = games.registerPlayer("代打A").playerId();
        games.registerSubstitute(gameId, 1, other);
        players = List.of(other, original.get(1), original.get(2));
        save(confirmed(List.of(), List.of()));
        var a = games.personalStats(original.get(0));
        assertThat(a.participatedGames()).hasSize(2);
        assertThat(a.confirmedRoundCount()).isEqualTo(2);
        assertThat(a.totalScore()).isEqualTo(280);
        assertThat(a.averageScore()).isEqualTo(140.0);
        var entries = new SqliteDatabase(database).transaction(false, c -> GameService.playerSummaries(c, true));
        assertThat(entries).filteredOn(e -> e.player().playerId() == original.get(0)).singleElement()
                .satisfies(e -> assertThat(e.average()).isEqualTo("140.0点／回戦"));
    }

    @Test void lastNumberAlreadyPresentStillRequiresEachGapIncludingAnInactiveMember() throws Exception {
        // Build a second game with only round 3 saved. No edits to the reference round.
        save(confirmed(A, B));
        long source = gameId;
        gameId = games.startGame(3, players).gameId();
        committed(connection -> {
            try (var statement = connection.createStatement()) {
                statement.executeUpdate("INSERT INTO rounds VALUES(" + gameId + ",3)");
                statement.executeUpdate("""
                        INSERT INTO round_results SELECT %d,3,player_id,seat_no,card_points,yaku_points,round_score
                        FROM round_results WHERE game_id=%d
                        """.formatted(gameId, source));
                statement.executeUpdate("INSERT INTO captured_cards SELECT %d,3,player_id,card_id FROM captured_cards WHERE game_id=%d"
                        .formatted(gameId, source));
                statement.executeUpdate("""
                        INSERT INTO round_yaku_results SELECT %d,3,player_id,yaku_code,yaku_name,yaku_points,is_applied
                        FROM round_yaku_results WHERE game_id=%d
                        """.formatted(gameId, source));
                statement.executeUpdate("UPDATE players SET is_active=0 WHERE player_id=" + players.get(1));
            }
            return gameId;
        });
        var partial = save(confirmed(A, B));
        assertThat(partial.rounds()).extracting(RoundView::roundNo).containsExactly(1, 3);
        assertThat(partial.game().status()).isEqualTo("IN_PROGRESS");
        assertThat(partial.game().nextRoundNo()).isEqualTo(2);
        long firstAppearance = games.registerPlayer("初出場").playerId();
        games.registerSubstitute(gameId, 2, firstAppearance);
        execute("UPDATE players SET is_active=0 WHERE player_id=" + firstAppearance);
        assertThat(games.personalStats(firstAppearance).confirmedRoundCount()).isZero();
        assertThat(games.personalStats(players.get(1)).player().active()).isFalse();
        players = List.of(players.get(0), firstAppearance, players.get(2));
        var complete = save(confirmed(A, B));
        assertThat(complete.game().status()).isEqualTo("COMPLETED");
        assertThat(games.round(gameId, 2).dealer()).isEqualTo(new Dealer(2, firstAppearance, "初出場"));
        assertThat(games.personalStats(firstAppearance).player().active()).isFalse();
        assertThat(games.personalStats(firstAppearance).confirmedRoundCount()).isOne();
    }

    @ParameterizedTest @ValueSource(ints = {3, 6, 9, 12})
    void onlyTheLastPlannedRoundCompletesTheGame(int total) throws Exception {
        if (total != 3) gameId = games.startGame(total, players).gameId();
        for (int n = 1; n <= total; n++) {
            var summary = committed(c -> NewRoundSave.save(c, confirmed(c, A, B)));
            assertThat(summary.game().confirmedRoundCount()).isEqualTo(n);
            assertThat(summary.game().status()).isEqualTo(n == total ? "COMPLETED" : "IN_PROGRESS");
            assertThat(summary.rounds().getLast().dealer().seatNo()).isEqualTo((n - 1) % 3 + 1);
        }
        var saved = games.game(gameId);
        assertThat(saved.nextRoundNo()).isNull();
        assertThat(saved.nextDealer()).isNull();
        assertThat(games.inProgressGameIds(players.getFirst())).doesNotContain(gameId);
        var gap = games.deleteRound(gameId, 2, true);
        assertThat(gap.game().status()).isEqualTo("IN_PROGRESS");
        assertThat(gap.game().nextRoundNo()).isEqualTo(2);
        assertThat(gap.game().nextDealer().seatNo()).isEqualTo(2);
        assertThat(gap.winningSeats()).isEmpty();
        assertThat(gap.rounds().getLast().roundNo()).isEqualTo(total);
    }

    @TestFactory List<DynamicTest> candidatePermutationsPersistExactIdsAndUnchangedScoring() throws Exception {
        gameId = games.startGame(12, players).gameId();
        var tests = CardCandidateExchangeTest.permutations(List.of(Mode.NEW), (mode, a, b, c) -> {
            var saved = committed(connection -> NewRoundSave.save(connection, confirmed(connection, a.ids(), b.ids())));
            var results = saved.rounds().getLast().results();
            for (int i = 0; i < 3; i++) {
                var hand = List.of(a, b, c).get(i);
                assertThat(results.get(i).cardIds()).containsExactlyInAnyOrderElementsOf(hand.ids());
                hand.points().check(results.get(i).score());
            }
            if (saved.game().nextRoundNo() == null) gameId = games.startGame(12, players).gameId();
        });
        assertThat(tests).hasSize(102);
        return tests;
    }
}
