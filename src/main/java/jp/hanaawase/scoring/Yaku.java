package jp.hanaawase.scoring;

import java.util.Arrays;
import java.util.Set;
import java.util.stream.Collectors;

/** F-07 definitions, including the nine eligible (non-willow) ribbons. */
public enum Yaku {
    GOKO("五光", 200, 5, 1, 9, 29, 41, 45),
    SHIKO("四光", 60, 4, 1, 9, 29, 45),
    AKATAN("赤短", 40, 3, 2, 6, 10),
    AOTAN("青短", 40, 3, 22, 34, 38),
    NANATAN("七短", 40, 7, 2, 6, 10, 14, 18, 22, 26, 34, 38),
    ROKUTAN("六短", 30, 6, 2, 6, 10, 14, 18, 22, 26, 34, 38),
    OMOTE_SUGAWARA("表菅原", 30, 3, 1, 5, 9),
    NOMI("のみ", 30, 3, 9, 29, 33),
    MATSUKIRI_BOZU("松桐坊主", 20, 3, 1, 29, 45),
    INOSHIKACHO("猪鹿蝶", 20, 3, 21, 25, 37),
    HANAMI("花見で一杯", 20, 2, 9, 33),
    TSUKIMI("月見で一杯", 20, 2, 29, 33),
    KUSA("くさ", 20, 3, 14, 18, 26),
    FUJISHIMA("藤島", 20, 4, 13, 14, 15, 16),
    KIRISHIMA("桐島", 20, 4, 45, 46, 47, 48),
    AMESHIMA("雨島", 20, 4, 41, 42, 43, 44);

    private final String displayName;
    private final int points;
    private final int requiredCount;
    private final Set<Integer> eligibleCards;

    Yaku(String displayName, int points, int requiredCount, int... eligibleCards) {
        this.displayName = displayName;
        this.points = points;
        this.requiredCount = requiredCount;
        this.eligibleCards = Arrays.stream(eligibleCards).boxed().collect(Collectors.toUnmodifiableSet());
    }

    public String displayName() { return displayName; }
    public int points() { return points; }

    boolean matches(Set<Integer> capturedCards) {
        return eligibleCards.stream().filter(capturedCards::contains).count() >= requiredCount;
    }
}
