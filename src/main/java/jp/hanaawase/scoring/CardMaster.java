package jp.hanaawase.scoring;

import java.util.Collection;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/** Validates the fixed ID convention used by F-07; performs no I/O. */
public final class CardMaster {
    private static final Set<Integer> LIGHT_IDS = Set.of(1, 9, 29, 41, 45);
    private static final Set<Integer> SEED_IDS = Set.of(5, 13, 17, 21, 25, 30, 33, 37, 42);
    private static final Set<Integer> RIBBON_IDS = Set.of(2, 6, 10, 14, 18, 22, 26, 34, 38, 43);
    private final Map<Integer, Card> cards;

    public CardMaster(Collection<Card> source) {
        Map<Integer, Card> indexed = new HashMap<>();
        for (Card card : source) {
            if (indexed.putIfAbsent(card.id(), card) != null) {
                throw new IllegalArgumentException("Duplicate master card: " + card.id());
            }
            CardType expected = LIGHT_IDS.contains(card.id()) ? CardType.LIGHT
                    : SEED_IDS.contains(card.id()) ? CardType.SEED
                    : RIBBON_IDS.contains(card.id()) ? CardType.RIBBON : CardType.CHAFF;
            String expectedPath = "cards/" + (card.id() < 10 ? "0" : "") + card.id() + ".png";
            if (card.month() != (card.id() - 1) / 4 + 1 || card.type() != expected
                    || !card.imagePath().equals(expectedPath)) {
                throw new IllegalArgumentException("Master disagrees with fixed card ID: " + card.id());
            }
        }
        if (indexed.size() != 48 || indexed.values().stream().mapToInt(Card::points).sum() != 264) {
            throw new IllegalArgumentException("Master must contain all 48 cards and total 264 points");
        }
        for (CardType type : CardType.values()) {
            if (indexed.values().stream().filter(card -> card.type() == type).count() != type.count()) {
                throw new IllegalArgumentException("Wrong master count for " + type);
            }
        }
        cards = Map.copyOf(indexed);
    }

    public Card card(int id) {
        Card card = cards.get(id);
        if (card == null) throw new IllegalArgumentException("Unknown card ID: " + id);
        return card;
    }

    public List<Card> cards() {
        return cards.values().stream().sorted(java.util.Comparator.comparingInt(Card::id)).toList();
    }

    /** Detect duplicates before converting an input list to a set. */
    public Set<Integer> validateCapturedCards(List<Integer> cardIds) {
        Set<Integer> unique = new HashSet<>();
        for (Integer id : cardIds) {
            if (id == null) throw new IllegalArgumentException("Null card ID");
            card(id);
            if (!unique.add(id)) throw new IllegalArgumentException("Duplicate captured card: " + id);
        }
        return Set.copyOf(unique);
    }
}
