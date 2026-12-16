package jp.hanaawase.web.application;

import java.sql.Connection;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;
import jp.hanaawase.persistence.GameModels.Game;
import jp.hanaawase.persistence.GameModels.Membership;
import jp.hanaawase.persistence.GameModels.PersonalStats;
import jp.hanaawase.persistence.GameModels.RoleHistory;
import jp.hanaawase.persistence.GameService;

/** S13. A membership is still shown when nobody has saved a round for this player. */
public record PlayerHistory(PersonalStats stats, List<Participation> games, Map<String, String> roleNames) {
    public record Participation(Game game, Membership member, List<Appearance> appearances, List<RoleHistory> roles) { }
    public record Appearance(int roundNo, int score) { }

    public String average() {
        return GameService.PlayerSummary.formatAverage(stats.confirmedRoundCount(), stats.totalScore());
    }

    static PlayerHistory read(Connection c, long playerId) throws SQLException {
        var stats = GameService.personalStats(c, playerId);
        var roles = stats.history().stream().collect(Collectors.groupingBy(RoleHistory::gameId));
        var names = new HashMap<String, String>();
        for (var item : stats.history()) names.put(item.role().code(), item.role().name());

        var games = new ArrayList<Participation>();
        for (long id : stats.participatedGames()) {
            // Reuse the saved-card replay before exposing scores or roles. Match people, not seats.
            var summary = GameService.history(c, id).summary();
            var member = summary.game().participants().stream()
                    .filter(p -> p.playerId() == playerId).findFirst().orElseThrow();
            var appearances = new ArrayList<Appearance>();
            for (var round : summary.rounds()) {
                for (var person : round.results()) {
                    if (person.playerId() == playerId)
                        appearances.add(new Appearance(round.roundNo(), person.score().roundScore()));
                }
            }
            games.add(new Participation(summary.game(), member, List.copyOf(appearances),
                    List.copyOf(roles.getOrDefault(id, List.of()))));
        }
        games.sort(Comparator.comparing((Participation p) -> p.game().startedAt())
                .thenComparingLong(p -> p.game().gameId()).reversed());
        return new PlayerHistory(stats, List.copyOf(games), Map.copyOf(names));
    }
}
