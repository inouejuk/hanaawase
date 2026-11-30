package jp.hanaawase.scoring;

public enum CardType {
    LIGHT("光札", 20, 5), SEED("種札", 10, 9),
    RIBBON("短冊札", 5, 10), CHAFF("カス札", 1, 24);

    private final String label;
    private final int points;
    private final int count;

    CardType(String label, int points, int count) {
        this.label = label;
        this.points = points;
        this.count = count;
    }

    public String label() { return label; }
    public int points() { return points; }
    public int count() { return count; }

    public static CardType fromLabel(String label) {
        for (CardType type : values()) {
            if (type.label.equals(label)) return type;
        }
        throw new IllegalArgumentException("Unknown card type: " + label);
    }
}
