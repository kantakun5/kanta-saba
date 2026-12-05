package dev.fugu.combat.core;

import java.util.Locale;

/** Player combat stance: LIFE (safe vanilla interactions) vs COMBAT (combat skills/HUD). */
public enum CombatMode {
    LIFE("life", "生活モード"),
    COMBAT("combat", "戦闘モード");

    private final String id;
    private final String display;

    CombatMode(String id, String display) {
        this.id = id;
        this.display = display;
    }

    public String id() {
        return id;
    }

    public String display() {
        return display;
    }

    public CombatMode toggled() {
        return this == COMBAT ? LIFE : COMBAT;
    }

    public static CombatMode fromId(String raw) {
        if (raw == null || raw.isBlank()) {
            return LIFE;
        }
        String key = raw.trim().toLowerCase(Locale.ROOT);
        for (CombatMode mode : values()) {
            if (mode.id.equals(key) || mode.name().equalsIgnoreCase(key)) {
                return mode;
            }
        }
        return LIFE;
    }
}
