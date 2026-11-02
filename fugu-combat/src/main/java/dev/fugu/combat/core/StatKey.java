package dev.fugu.combat.core;

import java.util.List;
import java.util.Locale;

/** Artifact stat pool. Values are percent except SKILL_RANGE (blocks). */
public enum StatKey {
    SOUL_CAP("soul_cap", "ソウル上限", 50, 100, 150),
    COOLDOWN("cooldown", "全体CD", 18, 29, 37),
    SOUL_DAMAGE("soul_damage", "ソウルダメージ", 10, 20, 30),
    SOUL_GAIN("soul_gain", "ソウル獲得", 10, 20, 30),
    SOUL_COST("soul_cost", "ソウルコスト", 5, 10, 15),
    DAMAGE("damage", "与ダメ", 3, 6, 9),
    SKILL_DAMAGE("skill_damage", "スキルダメ", 5, 10, 15),
    ELEMENT_DAMAGE("element_damage", "属性ダメ", 5, 10, 15),
    ELITE_DAMAGE("elite_damage", "精英ダメ", 5, 10, 15),
    CRIT_CHANCE("crit_chance", "クリ率", 2, 4, 6),
    CRIT_DAMAGE("crit_damage", "クリダメ", 10, 20, 30),
    DAMAGE_REDUCTION("damage_reduction", "被ダメ軽減", 3, 6, 9),
    MAX_HEALTH("max_health", "最大HP", 5, 10, 15),
    MOVE_SPEED("move_speed", "移動速度", 3, 6, 9),
    HEALING("healing", "回復力", 10, 20, 30),
    CC_RESIST("cc_resist", "状態異常耐性", 10, 20, 30),
    SKILL_RANGE("skill_range", "スキル範囲", 1, 2, 3),
    CAST_SPEED("cast_speed", "詠唱短縮", 5, 10, 15);

    private final String id;
    private final String display;
    private final int rare;
    private final int epic;
    private final int legendary;

    StatKey(String id, String display, int rare, int epic, int legendary) {
        this.id = id;
        this.display = display;
        this.rare = rare;
        this.epic = epic;
        this.legendary = legendary;
    }

    public String id() {
        return id;
    }

    public String display() {
        return display;
    }

    /** Value for this rarity. Common has no stat lines, so 0 is fine. */
    public int value(Rarity rarity) {
        return switch (rarity) {
            case COMMON -> 0;
            case RARE -> rare;
            case EPIC -> epic;
            case LEGENDARY -> legendary;
        };
    }

    public boolean flat() {
        return this == SKILL_RANGE;
    }

    public static StatKey fromId(String raw) {
        if (raw == null || raw.isBlank()) {
            return null;
        }
        String key = raw.trim().toLowerCase(Locale.ROOT);
        for (StatKey stat : values()) {
            if (stat.id.equals(key) || stat.name().equalsIgnoreCase(key)) {
                return stat;
            }
        }
        return null;
    }

    public static List<StatKey> all() {
        return List.of(values());
    }
}
