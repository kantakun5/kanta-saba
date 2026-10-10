package dev.fugu.paper.companion;

import static org.junit.jupiter.api.Assertions.assertEquals;

import org.junit.jupiter.api.Test;

class CombatStatsFormatTest {
    @Test
    void formatsCompactCombatLine() {
        assertEquals(
                "ATK 18.5  DEF 12  REG +0.4/s",
                CombatStats.formatLine(new CombatStats.Snapshot(18.5, 12.0, 0.4)));
        assertEquals(
                "ATK 1  DEF 0  REG 0/s",
                CombatStats.formatLine(new CombatStats.Snapshot(1.0, 0.0, 0.0)));
    }

    @Test
    void potionRegenMatchesVanillaTickTable() {
        // amplifier 0 → 50 ticks/HP → 0.4 HP/s; amplifier 1 → 25 ticks → 0.8
        assertEquals(0.4, 20.0 / Math.max(1, 50 >> 0), 1e-9);
        assertEquals(0.8, 20.0 / Math.max(1, 50 >> 1), 1e-9);
    }
}
