package dev.fugu.combat.core;

import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;

/** Immutable skill item payload. */
public record SkillItem(
        String skillId,
        int level,
        Rarity rarity,
        int uniqueTier,
        Map<StatKey, Integer> stats,
        boolean evolved) {

    public SkillItem(
            String skillId,
            int level,
            Rarity rarity,
            int uniqueTier,
            Map<StatKey, Integer> stats) {
        this(skillId, level, rarity, uniqueTier, stats, false);
    }

    public SkillItem {
        if (skillId == null || skillId.isBlank()) {
            throw new IllegalArgumentException("skillId");
        }
        level = Math.max(1, Math.min(5, level));
        rarity = rarity == null ? Rarity.COMMON : rarity;
        uniqueTier = Math.max(0, Math.min(rarity.uniqueTier(), uniqueTier));
        stats = stats == null
                ? Map.of()
                : Collections.unmodifiableMap(new LinkedHashMap<>(stats));
    }

    public double levelMultiplier() {
        return 1.0 + 0.10 * (level - 1);
    }

    public double powerMultiplier() {
        return rarity.multiplier() * levelMultiplier();
    }
}
