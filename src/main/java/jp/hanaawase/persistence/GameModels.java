package jp.hanaawase.persistence;

import java.util.List;
import jp.hanaawase.scoring.ScoreModels.Participant;
import jp.hanaawase.scoring.ScoreModels.PlayerScore;

public final class GameModels {
    private GameModels() { }
    public record Player(long playerId, String name, boolean active, String createdAt) { }
    public record Membership(long playerId, int seatNo, String nameAtGame) { }
    public record Game(long gameId, int totalRounds, String status, String startedAt,
                       int confirmedRoundCount, Integer nextRoundNo, List<Membership> participants) {
        public Game { participants = List.copyOf(participants); }
    }
    public record Standing(int seatNo, long totalScore, Integer rank) { }
    public record SeatChange(int roundNo, int seatNo, long previousPlayerId, long playerId, String nameAtGame) { }
    public record Summary(Game game, int throughRound, List<RoundView> rounds, List<Standing> standings,
                          List<SeatChange> changes, List<Integer> winningSeats) {
        public Summary {
            rounds = List.copyOf(rounds); standings = List.copyOf(standings);
            changes = List.copyOf(changes); winningSeats = List.copyOf(winningSeats);
        }
    }
    public record RoleDetail(String code, String name, int points, boolean applied) { }
    public record RoundPlayer(long playerId, int seatNo, String nameAtGame, List<Integer> cardIds,
                              PlayerScore score, List<RoleDetail> roles) {
        public RoundPlayer { cardIds = List.copyOf(cardIds); roles = List.copyOf(roles); }
    }
    public record RoundView(long gameId, int roundNo, List<RoundPlayer> results,
                            List<Participant> nextDealerCandidates) {
        public RoundView { results = List.copyOf(results); nextDealerCandidates = List.copyOf(nextDealerCandidates); }
    }
    public record RoleCount(String code, long establishedCount, long appliedCount) { }
    public record RoleHistory(long gameId, int roundNo, String nameAtGame, RoleDetail role) { }
    public record PersonalStats(Player player, long confirmedRoundCount, long totalScore, Double averageScore,
                                List<Long> participatedGames, List<RoleCount> roles, List<RoleHistory> history) {
        public PersonalStats {
            participatedGames = List.copyOf(participatedGames); roles = List.copyOf(roles); history = List.copyOf(history);
        }
    }
}
