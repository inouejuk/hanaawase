package jp.hanaawase.scoring;

import java.util.Objects;

/** One immutable entry in the fixed 48-card master. */
public record Card(int id, int month, String name, CardType type, int points, String imagePath) {
    public Card {
        Objects.requireNonNull(name, "name");
        Objects.requireNonNull(type, "type");
        Objects.requireNonNull(imagePath, "imagePath");
        if (id < 1 || id > 48 || month < 1 || month > 12 || name.isBlank()) {
            throw new IllegalArgumentException("Invalid master card: " + id);
        }
        if (points != type.points()) {
            throw new IllegalArgumentException("Card type and points disagree: " + id);
        }
    }
}
