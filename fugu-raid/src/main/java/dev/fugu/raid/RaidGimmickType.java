package dev.fugu.raid;

import java.util.Objects;

/** Exploration gimmick categories placed deterministically per raid run. */
public enum RaidGimmickType {
    LOCKED_VAULT("施錠金庫"),
    BREAKER("ブレーカー"),
    ALTAR_OF_GREED("呪いの祭壇"),
    AMBUSH("アンブッシュ部屋");

    private final String displayName;

    RaidGimmickType(String displayName) {
        this.displayName = Objects.requireNonNull(displayName, "displayName");
    }

    public String displayName() {
        return displayName;
    }
}
