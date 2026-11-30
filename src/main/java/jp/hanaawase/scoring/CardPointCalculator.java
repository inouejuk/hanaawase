package jp.hanaawase.scoring;

import java.util.List;
import java.util.Objects;

public final class CardPointCalculator {
    private final CardMaster master;

    public CardPointCalculator(CardMaster master) {
        this.master = Objects.requireNonNull(master, "master");
    }

    public int calculate(List<Integer> cardIds) {
        master.validateCapturedCards(cardIds);
        return cardIds.stream().mapToInt(id -> master.card(id).points()).sum();
    }
}
