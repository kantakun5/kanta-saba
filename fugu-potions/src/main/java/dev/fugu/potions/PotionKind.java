package dev.fugu.potions;

import java.util.Locale;

public enum PotionKind {
    AMPLIFY("amplify"),
    LOW_GRAVITY("low_gravity"),
    HIGH_GRAVITY("high_gravity"),
    SHRINK("shrink"),
    GROW("grow"),
    DEALT_UP("dealt_up"),
    TAKEN_UP("taken_up"),
    FOOD_DOUBLE("food_double"),
    FOOD_HALF("food_half"),
    POOP_SMELL("poop_smell"),
    POOP_SLIP("poop_slip"),
    FOV_WIDE("fov_wide"),
    FOV_NARROW("fov_narrow"),
    MAGNET("magnet"),
    ORE_SONAR("ore_sonar"),
    MOON_LEAP("moon_leap"),
    DASH_WIND("dash_wind"),
    DECOY_CLONE("decoy_clone"),
    RAINBOW_AURA("rainbow_aura"),
    TITAN_REACH("titan_reach"),
    FEATHER_STEP("feather_step"),
    DOUBLE_XP("double_xp"),
    MYSTERY_BREW("mystery_brew"),
    BOSS_SLAYER_GUARD("boss_slayer_guard"),
    BOSS_SLAYER_FOCUS("boss_slayer_focus"),
    BOSS_SLAYER_PURGE("boss_slayer_purge"),
    ABYSS_ELIXIR("abyss_elixir");

    private final String id;

    PotionKind(String id) {
        this.id = id;
    }

    public String id() {
        return id;
    }

    /** B-251 王殺しの霊薬 4 種（解禁ゲート {@code boss-potions.enabled} 配下）。 */
    public boolean isBossPrep() {
        return switch (this) {
            case BOSS_SLAYER_GUARD, BOSS_SLAYER_FOCUS, BOSS_SLAYER_PURGE, ABYSS_ELIXIR -> true;
            default -> false;
        };
    }

    /** 従来 23 種（図鑑コンプリート判定はこの範囲のまま不変）。 */
    public static int legacyCount() {
        int count = 0;
        for (PotionKind kind : values()) {
            if (!kind.isBossPrep()) {
                count++;
            }
        }
        return count;
    }

    public static PotionKind byId(String raw) {
        if (raw == null || raw.isEmpty()) {
            return null;
        }
        String id = raw.toLowerCase(Locale.ROOT);
        for (PotionKind kind : values()) {
            if (kind.id.equals(id)) {
                return kind;
            }
        }
        return null;
    }
}
