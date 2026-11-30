package jp.hanaawase.scoring;

import java.util.List;
import java.util.Map;

/** Immutable input/output values; no database entities or presentation code. */
public final class ScoreModels {
    private ScoreModels() { }

    public record PlayerCards(long playerId, List<Integer> cardIds) {
        public PlayerCards {
            if (playerId <= 0) throw new IllegalArgumentException("playerId must be positive");
            cardIds = List.copyOf(cardIds);
        }
    }

    public record RoundInput(long gameId, int roundNo, List<PlayerCards> capturedCards) {
        public RoundInput {
            if (gameId <= 0) throw new IllegalArgumentException("gameId must be positive");
            capturedCards = List.copyOf(capturedCards);
        }
    }

    /** A caller-supplied membership snapshot, allowing substitutes in the same seat. */
    public record RoundContext(long gameId, int totalRounds, Map<Long, Integer> seatByPlayer) {
        public RoundContext {
            if (gameId <= 0 || !List.of(3, 6, 9, 12).contains(totalRounds)) {
                throw new IllegalArgumentException("Invalid game ID or planned round count");
            }
            seatByPlayer = Map.copyOf(seatByPlayer);
            for (var entry : seatByPlayer.entrySet()) {
                if (entry.getKey() <= 0 || entry.getValue() < 1 || entry.getValue() > 3) {
                    throw new IllegalArgumentException("Invalid player/seat membership");
                }
            }
        }
    }

    public record Participant(long playerId, int seatNo) { }

    public record PlayerScore(long playerId, int seatNo, int cardCount, int cardPoints,
                              List<YakuResult> yakuResults, int yakuPoints, int roundScore) {
        public PlayerScore { yakuResults = List.copyOf(yakuResults); }
        public List<Yaku> establishedYaku() { return yakuResults.stream().map(YakuResult::yaku).toList(); }
        public List<Yaku> appliedYaku() {
            return yakuResults.stream().filter(YakuResult::applied).map(YakuResult::yaku).toList();
        }
    }

    /** Highest scorers are returned; match lifecycle decides whether a next round exists. */
    public record RoundResult(long gameId, int roundNo, List<PlayerScore> results,
                              List<Participant> highestScorers) {
        public RoundResult {
            results = List.copyOf(results);
            highestScorers = List.copyOf(highestScorers);
        }
    }
}
