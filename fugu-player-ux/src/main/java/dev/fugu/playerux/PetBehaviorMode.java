package dev.fugu.playerux;

import java.util.Locale;

/** Companion AI behavior modes exposed in UI and executed by {@link PetRpgService}. */
public enum PetBehaviorMode {
    AGGRESSIVE("積極攻撃"),
    DEFENSIVE("防衛"),
    PASSIVE("非戦闘"),
    STAY("待機");

    private final String japaneseLabel;

    PetBehaviorMode(String japaneseLabel) {
        this.japaneseLabel = japaneseLabel;
    }

    public String japaneseLabel() {
        return japaneseLabel;
    }

    public PetBehaviorMode next() {
        PetBehaviorMode[] all = values();
        return all[(ordinal() + 1) % all.length];
    }

    public static PetBehaviorMode fromName(String raw) {
        if (raw == null || raw.isBlank()) {
            return DEFENSIVE;
        }
        try {
            return valueOf(raw.trim().toUpperCase(Locale.ROOT));
        } catch (IllegalArgumentException ex) {
            return DEFENSIVE;
        }
    }
}
