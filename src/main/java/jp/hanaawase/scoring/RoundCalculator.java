package jp.hanaawase.scoring;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashSet;
import java.util.List;
import java.util.Objects;
import java.util.Set;
import jp.hanaawase.scoring.ScoreModels.Participant;
import jp.hanaawase.scoring.ScoreModels.PlayerCards;
import jp.hanaawase.scoring.ScoreModels.PlayerScore;
import jp.hanaawase.scoring.ScoreModels.RoundContext;
import jp.hanaawase.scoring.ScoreModels.RoundInput;
import jp.hanaawase.scoring.ScoreModels.RoundResult;

/** Stateless scoring of one complete round. No persistence, JSON, or screen dependency. */
public final class RoundCalculator {
    private final CardMaster master;
    private final CardPointCalculator cardPoints;
    private final YakuDetector detector;
    private final YakuPointCalculator yakuPoints = new YakuPointCalculator();

    public RoundCalculator(CardMaster master) {
        this.master = Objects.requireNonNull(master, "master");
        cardPoints = new CardPointCalculator(master);
        detector = new YakuDetector(master);
    }

    public RoundResult calculate(RoundInput input, RoundContext context) {
        validate(input, context);
        List<PlayerScore> partial = new ArrayList<>();
        for (PlayerCards player : input.capturedCards()) {
            List<YakuResult> roles = yakuPoints.apply(detector.detect(player.cardIds()));
            partial.add(new PlayerScore(player.playerId(), context.seatByPlayer().get(player.playerId()),
                    player.cardIds().size(), cardPoints.calculate(player.cardIds()), roles,
                    yakuPoints.total(roles), 0));
        }
        int totalYakuPoints = partial.stream().mapToInt(PlayerScore::yakuPoints).sum();
        List<PlayerScore> scores = partial.stream().map(player -> new PlayerScore(
                player.playerId(), player.seatNo(), player.cardCount(), player.cardPoints(),
                player.yakuResults(), player.yakuPoints(),
                player.cardPoints() - 88 + player.yakuPoints() * 2 - (totalYakuPoints - player.yakuPoints())))
                .sorted(Comparator.comparingInt(PlayerScore::seatNo)).toList();
        if (scores.stream().mapToInt(PlayerScore::cardPoints).sum() != 264
                || scores.stream().mapToInt(PlayerScore::roundScore).sum() != 0) {
            throw new IllegalStateException("Round scoring totals are inconsistent");
        }
        int highest = scores.stream().mapToInt(PlayerScore::roundScore).max().orElseThrow();
        List<Participant> winners = scores.stream().filter(player -> player.roundScore() == highest)
                .map(player -> new Participant(player.playerId(), player.seatNo())).toList();
        return new RoundResult(input.gameId(), input.roundNo(), scores, winners);
    }

    private void validate(RoundInput input, RoundContext context) {
        if (input.gameId() != context.gameId()) throw new IllegalArgumentException("Unknown game ID");
        if (input.roundNo() < 1 || input.roundNo() > context.totalRounds()) {
            throw new IllegalArgumentException("Round number out of range");
        }
        if (input.capturedCards().size() != 3) throw new IllegalArgumentException("Exactly 3 players required");
        Set<Long> players = new HashSet<>();
        Set<Integer> seats = new HashSet<>();
        Set<Integer> captured = new HashSet<>();
        for (PlayerCards player : input.capturedCards()) {
            if (!players.add(player.playerId())) throw new IllegalArgumentException("Duplicate player ID");
            Integer seat = context.seatByPlayer().get(player.playerId());
            if (seat == null) throw new IllegalArgumentException("Unregistered player: " + player.playerId());
            if (!seats.add(seat)) throw new IllegalArgumentException("More than one player in the same seat");
            Set<Integer> ownCards = master.validateCapturedCards(player.cardIds());
            for (int id : ownCards) {
                if (!captured.add(id)) throw new IllegalArgumentException("Card assigned to multiple players: " + id);
            }
        }
        if (!seats.equals(Set.of(1, 2, 3))) throw new IllegalArgumentException("Seats 1, 2, 3 required");
        if (captured.size() != 48) throw new IllegalArgumentException("All 48 cards must be assigned");
    }
}
