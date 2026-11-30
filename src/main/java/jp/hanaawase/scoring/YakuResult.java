package jp.hanaawase.scoring;

import java.util.Objects;

/** Every established role is retained, including roles excluded from scoring. */
public record YakuResult(Yaku yaku, boolean applied) {
    public YakuResult { Objects.requireNonNull(yaku, "yaku"); }
}
