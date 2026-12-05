package dev.fugu.combat.core;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** Aggregated artifact stats from the equipped skill items. */
public final class CombatStats {
    private final Map<StatKey, Integer> values;

    private CombatStats(Map<StatKey, Integer> values) {
        this.values = values;
    }

    public static CombatStats empty() {
        return new CombatStats(Map.of());
    }

    public static CombatStats of(List<SkillItem> items) {
        Map<StatKey, Integer> out = new LinkedHashMap<>();
        if (items != null) {
            for (SkillItem item : items) {
                if (item == null) {
                    continue;
                }
                for (Map.Entry<StatKey, Integer> entry : item.stats().entrySet()) {
                    if (entry.getKey() != null && entry.getValue() != null) {
                        out.merge(entry.getKey(), entry.getValue(), Integer::sum);
                    }
                }
            }
        }
        return new CombatStats(Map.copyOf(out));
    }

    public int get(StatKey key) {
        return key == null ? 0 : Math.max(0, values.getOrDefault(key, 0));
    }

    public int soulCapPercent() {
        return get(StatKey.SOUL_CAP);
    }

    public int cooldownPercent(int capPercent) {
        return Math.min(Math.max(0, capPercent), get(StatKey.COOLDOWN));
    }

    public int soulDamagePercent() {
        return get(StatKey.SOUL_DAMAGE);
    }

    public int soulGainPercent() {
        return get(StatKey.SOUL_GAIN);
    }

    public int soulCostPercent() {
        return get(StatKey.SOUL_COST);
    }

    public int damagePercent() {
        return get(StatKey.DAMAGE);
    }

    public int skillDamagePercent() {
        return get(StatKey.SKILL_DAMAGE);
    }

    public int elementDamagePercent() {
        return get(StatKey.ELEMENT_DAMAGE);
    }

    public int eliteDamagePercent() {
        return get(StatKey.ELITE_DAMAGE);
    }

    public int critChancePercent() {
        return get(StatKey.CRIT_CHANCE);
    }

    public int critDamagePercent() {
        return get(StatKey.CRIT_DAMAGE);
    }

    public int damageReductionPercent() {
        return get(StatKey.DAMAGE_REDUCTION);
    }

    public int maxHealthPercent() {
        return get(StatKey.MAX_HEALTH);
    }

    public int moveSpeedPercent() {
        return get(StatKey.MOVE_SPEED);
    }

    public int healingPercent() {
        return get(StatKey.HEALING);
    }

    public int ccResistPercent() {
        return get(StatKey.CC_RESIST);
    }

    public int skillRange() {
        return get(StatKey.SKILL_RANGE);
    }

    public int castSpeedPercent() {
        return get(StatKey.CAST_SPEED);
    }

    public double effectiveSkillRangeBonus() {
        return Math.min(6.0, Math.max(0, skillRange()));
    }

    public double effectiveAoeBonus() {
        return Math.min(2.5, 0.35 * effectiveSkillRangeBonus());
    }

    public int effectiveCastSpeedCapPercent() {
        return Math.min(50, Math.max(0, castSpeedPercent()));
    }

    public int effectiveCcResistPercent() {
        return Math.min(75, Math.max(0, ccResistPercent()));
    }
}
