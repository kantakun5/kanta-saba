package dev.fugu.combat.core;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

final class CombatStatsTest {
    @Test
    void sumsArtifactStats() {
        Map<StatKey, Integer> first = new LinkedHashMap<>();
        first.put(StatKey.SOUL_CAP, 50);
        first.put(StatKey.COOLDOWN, 18);
        first.put(StatKey.CRIT_CHANCE, 2);
        Map<StatKey, Integer> second = new LinkedHashMap<>();
        second.put(StatKey.SOUL_CAP, 100);
        second.put(StatKey.COOLDOWN, 29);
        second.put(StatKey.CRIT_CHANCE, 4);
        CombatStats stats =
                CombatStats.of(
                        List.of(
                                new SkillItem("hunter_rapid", 1, Rarity.RARE, 1, first),
                                new SkillItem("hunter_trap", 1, Rarity.EPIC, 2, second)));
        assertEquals(150, stats.soulCapPercent());
        assertEquals(47, stats.cooldownPercent(60));
        assertEquals(6, stats.critChancePercent());
    }

    @Test
    void cooldownIsCapped() {
        Map<StatKey, Integer> statsMap = Map.of(StatKey.COOLDOWN, 50);
        CombatStats stats =
                CombatStats.of(List.of(new SkillItem("hunter_rapid", 1, Rarity.LEGENDARY, 3, statsMap)));
        assertEquals(50, stats.cooldownPercent(60));
        assertEquals(50, stats.cooldownPercent(50));
    }

    @Test
    void skillItemPower() {
        SkillItem item = new SkillItem("hunter_rapid", 5, Rarity.LEGENDARY, 3, Map.of());
        assertEquals(1.4, item.levelMultiplier(), 0.0001);
        assertEquals(1.61, item.powerMultiplier(), 0.0001);
        assertTrue(item.uniqueTier() <= Rarity.LEGENDARY.uniqueTier());
    }
}
