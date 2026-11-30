package jp.hanaawase.scoring;

import java.util.EnumSet;
import java.util.List;
import java.util.Set;

public final class YakuPointCalculator {
    public List<YakuResult> apply(List<Yaku> established) {
        Set<Yaku> roles = EnumSet.noneOf(Yaku.class);
        for (Yaku role : established) {
            if (role == null || !roles.add(role)) {
                throw new IllegalArgumentException("Null or duplicate established role: " + role);
            }
        }
        Set<Yaku> excluded = EnumSet.noneOf(Yaku.class);
        if (roles.contains(Yaku.GOKO)) excluded.add(Yaku.SHIKO);
        if (roles.contains(Yaku.NANATAN)) excluded.add(Yaku.ROKUTAN);
        if (roles.contains(Yaku.GOKO) || roles.contains(Yaku.SHIKO)) excluded.add(Yaku.OMOTE_SUGAWARA);
        if (roles.contains(Yaku.NOMI)) {
            excluded.add(Yaku.HANAMI);
            excluded.add(Yaku.TSUKIMI);
        }
        return roles.stream().map(role -> new YakuResult(role, !excluded.contains(role))).toList();
    }

    public int total(List<YakuResult> results) {
        Set<Yaku> unique = EnumSet.noneOf(Yaku.class);
        int total = 0;
        for (YakuResult result : results) {
            if (!unique.add(result.yaku())) throw new IllegalArgumentException("Duplicate role result");
            if (result.applied()) total += result.yaku().points();
        }
        return total;
    }
}
