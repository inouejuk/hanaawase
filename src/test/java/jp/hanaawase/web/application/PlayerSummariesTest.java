package jp.hanaawase.web.application;

import java.nio.file.Path;
import java.util.List;
import jp.hanaawase.persistence.GameService;
import jp.hanaawase.persistence.SqliteDatabase;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import static org.assertj.core.api.Assertions.assertThat;

class PlayerSummariesTest {
    @TempDir Path work;

    @Test void averagesUseAllAppearancesAcrossGamesIncludingZeroScores() throws Exception {
        var path = work.resolve("weights.db");
        var db = SqliteDatabase.initialize(path, Path.of("."));
        var cli = new GameService(path);
        for (String name : List.of("甲", "乙", "丙")) cli.registerPlayer(name);
        for (int n = 1; n <= 2; n++) cli.startGame(3, List.of(1L,2L,3L));
        // Aggregate-only fixture. The two games have different numbers of confirmed appearances.
        db.transaction(true, c -> {
            try (var sql = c.createStatement()) {
                sql.execute("INSERT INTO rounds VALUES(1,1),(2,1),(2,2),(2,3)");
                sql.execute("INSERT INTO round_results VALUES (1,1,1,1,0,0,20),(2,1,1,1,0,0,15)");
                assertThat(GameService.playerSummaries(c, true).getFirst().average()).isEqualTo("17.5点／回戦");
                sql.execute("UPDATE round_results SET round_score=0 WHERE game_id=2");
                sql.execute("INSERT INTO round_results VALUES (2,2,1,1,0,0,0),(2,3,1,1,0,0,0)");
                assertThat(GameService.playerSummaries(c, true).getFirst().average()).isEqualTo("5.0点／回戦");
            }
            return null;
        });
    }

    @Test void weightsEveryConfirmedAppearanceAndKeepsZeroOrEmptyRows() throws Exception {
        var path = work.resolve("statistics.db");
        var db = SqliteDatabase.initialize(path, Path.of("."));
        var cli = new GameService(path);
        for (String name : List.of("正", "負", "零", "未算出")) cli.registerPlayer(name);
        for (int i = 0; i < 2; i++) cli.startGame(3, List.of(1L,2L,3L));
        cli.deactivatePlayer(4);
        // Synthetic aggregate fixture: four appearances across two games, including three identical zeros.
        db.transaction(true, c -> {
            try (var rounds = c.prepareStatement("INSERT INTO rounds VALUES(?,?)");
                    var result = c.prepareStatement("INSERT INTO round_results VALUES(?,?,?,?,0,0,?)")) {
                for (int n = 0; n < 4; n++) {
                    int game = n == 0 ? 1 : 2;
                    int round = n == 0 ? 1 : n;
                    rounds.setInt(1, game); rounds.setInt(2, round); rounds.executeUpdate();
                    for (int seat = 1; seat <= 3; seat++) {
                        result.setInt(1, game); result.setInt(2, round);
                        result.setInt(3, seat); result.setInt(4, seat);
                        result.setInt(5, n == 0 ? List.of(5,-5,0).get(seat - 1) : 0);
                        result.executeUpdate();
                    }
                }
            }
            return null;
        });
        var rows = db.transaction(false, c -> GameService.playerSummaries(c, false));
        assertThat(rows).extracting(GameService.PlayerSummary::average)
                .containsExactly("1.3点／回戦","-1.3点／回戦","0.0点／回戦","未算出");
        assertThat(rows).extracting(GameService.PlayerSummary::count).containsExactly(4L,4L,4L,0L);
        assertThat(rows.getFirst().games()).containsExactly(1L,2L);
        assertThat(rows.getLast().player().active()).isFalse();
        var small = new GameService.PlayerSummary(rows.getFirst().player(),100,-1,List.of());
        assertThat(small.average()).isEqualTo("0.0点／回戦");
    }

    @Test void activeAndInactiveUseTheSameDenominatorIncludingSingleZero() throws Exception {
        // P2-C02-01. Aggregate inputs only, never used as a playable game.
        var db = SqliteDatabase.initialize(work.resolve("active-inactive.db"), Path.of("."));
        db.transaction(true, c -> {
            for (int i = 1; i <= 6; i++) GameService.registerPlayer(c, "P" + i);
            GameService.startGame(c, 3, List.of(1L, 2L, 3L), () -> {});
            GameService.startGame(c, 3, List.of(4L, 5L, 6L), () -> {});
            try (var sql = c.createStatement()) {
                sql.execute("INSERT INTO rounds VALUES(1,1),(1,2),(2,1),(2,2)");
                sql.execute("INSERT INTO round_results VALUES (1,1,1,1,0,0,20),(1,2,1,1,0,0,15),(1,1,3,3,0,0,0),"
                        + "(2,1,4,1,0,0,20),(2,2,4,1,0,0,15),(2,1,6,3,0,0,0)");
                sql.execute("UPDATE players SET is_active=0 WHERE player_id>3");
            }
            var all = GameService.playerSummaries(c, false);
            assertThat(all).extracting(GameService.PlayerSummary::count).containsExactly(2L,0L,1L,2L,0L,1L);
            assertThat(all).extracting(GameService.PlayerSummary::average)
                    .containsExactly("17.5点／回戦","未算出","0.0点／回戦","17.5点／回戦","未算出","0.0点／回戦");
            assertThat(GameService.playerSummaries(c, true)).containsExactlyElementsOf(all.subList(0,3));
            return null;
        });
    }

    @Test void savedScoresAndHistoricNamesSurviveRenameAndDeactivation() throws Exception {
        Path path = work.resolve("history.db");
        var db = SqliteDatabase.initialize(path, Path.of("."));
        var cli = new GameService(path);
        for (String name : List.of("一", "二", "三")) cli.registerPlayer(name);
        cli.startGame(3, List.of(1L,2L,3L));
        var fixture = jp.hanaawase.io.RoundJsonReader.read(Path.of("examples/round-1.json"));
        for (int n = 1; n <= 3; n++) cli.saveRound(
                new jp.hanaawase.scoring.ScoreModels.RoundInput(1,n,fixture.capturedCards()), false);
        var history = cli.summary(1, null);
        var stats = cli.personalStats(1);
        assertThat(history.game().status()).isEqualTo("COMPLETED");
        db.transaction(true, c -> GameService.renamePlayer(c,1,"現在名"));
        db.transaction(true, c -> GameService.deactivatePlayer(c,1));
        var rows = db.transaction(false, c -> GameService.playerSummaries(c,false));
        assertThat(rows.getFirst().player().name()).isEqualTo("現在名");
        assertThat(rows.getFirst().player().active()).isFalse();
        assertThat(rows.getFirst().score()).isEqualTo(stats.totalScore());
        assertThat(rows.getFirst().count()).isEqualTo(stats.confirmedRoundCount());
        assertThat(cli.summary(1,null)).isEqualTo(history);
        assertThat(cli.personalStats(1).history()).isEqualTo(stats.history());
    }
}
