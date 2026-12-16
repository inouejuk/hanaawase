package jp.hanaawase.web.application;

import java.nio.file.Path;
import java.util.List;
import java.util.stream.IntStream;
import jp.hanaawase.persistence.GameModels.RoleCount;
import jp.hanaawase.persistence.GameService;
import jp.hanaawase.persistence.SqliteDatabase;
import jp.hanaawase.scoring.ScoreModels.PlayerCards;
import jp.hanaawase.scoring.ScoreModels.RoundInput;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import static org.assertj.core.api.Assertions.assertThat;

class PlayerHistoryTest {
    @TempDir Path temp;

    private static List<Integer> cards(int first) {
        return IntStream.range(first, first + 16).boxed().toList();
    }

    @Test void separatesActualAppearancesFromMembershipsAcrossGames() throws Exception {
        var path = temp.resolve("history.db");
        var db = SqliteDatabase.initialize(path, Path.of("."));
        var games = new GameService(path);
        for (String name : List.of("甲", "乙", "丙", "甲", "未出場")) games.registerPlayer(name);
        for (int number = 1; number <= 2; number++) {
            long id = games.startGame(3, List.of(1L, 2L, 3L)).gameId();
            games.registerSubstitute(id, 1, 4);
            games.registerSubstitute(id, 2, 5);
            for (int n = 1; n <= 3; n++)
                games.saveRound(new RoundInput(id, n, List.of(new PlayerCards(n == 1 ? 1 : 4, cards(1)),
                        new PlayerCards(2, cards(17)), new PlayerCards(3, cards(33)))), false);
            games.renamePlayer(1, "改名" + number);
        }
        games.deactivatePlayer(1);
        db.transaction(false, c -> {
            var all = GameService.playerSummaries(c, false);
            var record = PlayerHistory.read(c, 1);
            assertThat(record.stats().player()).isEqualTo(all.getFirst().player());
            assertThat(record.stats().player().name()).isEqualTo("改名2");
            assertThat(record.stats().player().active()).isFalse();
            assertThat(record.stats().confirmedRoundCount()).isEqualTo(2);
            assertThat(record.stats().totalScore()).isEqualTo(280);
            assertThat(record.average()).isEqualTo("140.0点／回戦").isEqualTo(all.getFirst().average());
            assertThat(record.games()).extracting(p -> p.member().nameAtGame()).containsExactly("改名1", "甲");
            assertThat(record.games()).allSatisfy(p -> {
                assertThat(p.appearances()).containsExactly(new PlayerHistory.Appearance(1, 140));
                assertThat(p.roles()).hasSize(3).allMatch(r -> r.gameId() == p.game().gameId()
                        && r.roundNo() == 1 && r.nameAtGame().equals(p.member().nameAtGame()));
            });
            assertThat(record.stats().roles()).contains(new RoleCount("AKATAN", 2, 2));
            var sub = PlayerHistory.read(c, 4);
            assertThat(sub.stats().totalScore()).isEqualTo(560);
            assertThat(sub.games()).allSatisfy(p -> assertThat(p.appearances()).containsExactly(
                    new PlayerHistory.Appearance(2, 140), new PlayerHistory.Appearance(3, 140)));
            var reserve = PlayerHistory.read(c, 5);
            assertThat(reserve.games()).hasSize(2).allMatch(p -> p.appearances().isEmpty() && p.roles().isEmpty());
            assertThat(reserve.average()).isEqualTo("未算出");
            assertThat(reserve.stats().averageScore()).isNull();
            return null;
        });
        assertThat(db.transaction(false, c -> PlayerHistory.read(c, 1)).stats()).isEqualTo(games.personalStats(1));
    }
}
