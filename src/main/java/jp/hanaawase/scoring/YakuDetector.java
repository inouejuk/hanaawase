package jp.hanaawase.scoring;

import java.util.Arrays;
import java.util.List;
import java.util.Objects;
import java.util.Set;

public final class YakuDetector {
    private final CardMaster master;

    public YakuDetector(CardMaster master) {
        this.master = Objects.requireNonNull(master, "master");
    }

    /** Allows a subset of the deck for single-player role checks. */
    public List<Yaku> detect(List<Integer> cardIds) {
        Set<Integer> captured = master.validateCapturedCards(cardIds);
        return Arrays.stream(Yaku.values()).filter(yaku -> yaku.matches(captured)).toList();
    }
}
