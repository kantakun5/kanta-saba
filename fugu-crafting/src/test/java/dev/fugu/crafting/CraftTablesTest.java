package dev.fugu.crafting;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

class CraftTablesTest {
    @Test
    void defaultsMatchThePlan() {
        CraftTables tables = CraftTables.defaults();
        assertArrayEquals(new int[] {0, 20, 60, 150, 300}, tables.thresholds());
        assertArrayEquals(new double[] {60, 25, 10, 4, 1}, tables.weightsFor(1));
        assertArrayEquals(new double[] {40, 30, 18, 9, 6}, tables.weightsFor(5));
        assertEquals(1, tables.slots(Rarity.COMMON));
        assertEquals(1, tables.slots(Rarity.UNCOMMON));
        assertEquals(1, tables.slots(Rarity.RARE));
        assertEquals(2, tables.slots(Rarity.EPIC));
        assertEquals(2, tables.slots(Rarity.LEGENDARY));
        assertEquals(0.5, tables.rareSecondSlotChance());
        assertEquals(2, tables.percent(AffixKind.ATTACK, Rarity.COMMON));
        assertEquals(8, tables.percent(AffixKind.ATTACK, Rarity.LEGENDARY));
        assertEquals(5, tables.percent(AffixKind.MINING, Rarity.COMMON));
        assertEquals(20, tables.percent(AffixKind.MINING, Rarity.LEGENDARY));
        assertEquals(5, tables.percent(AffixKind.DURABILITY, Rarity.COMMON));
        assertEquals(25, tables.percent(AffixKind.DURABILITY, Rarity.LEGENDARY));
        assertEquals(2, tables.percent(AffixKind.MOVE, Rarity.COMMON));
        assertEquals(4, tables.percent(AffixKind.MOVE, Rarity.UNCOMMON));
        assertEquals(6, tables.percent(AffixKind.MOVE, Rarity.RARE));
        assertEquals(8, tables.percent(AffixKind.MOVE, Rarity.EPIC));
        assertEquals(10, tables.percent(AffixKind.MOVE, Rarity.LEGENDARY));
        assertEquals(5, tables.percent(AffixKind.FALL, Rarity.COMMON));
        assertEquals(25, tables.percent(AffixKind.FALL, Rarity.LEGENDARY));
        assertEquals(2, tables.percent(AffixKind.LUCK, Rarity.COMMON));
        assertEquals(10, tables.percent(AffixKind.LUCK, Rarity.LEGENDARY));
        assertEquals(2, tables.percent(AffixKind.HEALTH, Rarity.COMMON));
        assertEquals(12, tables.percent(AffixKind.HEALTH, Rarity.LEGENDARY));
        assertEquals(1, tables.percent(AffixKind.DEFENSE, Rarity.COMMON));
        assertEquals(6, tables.percent(AffixKind.DEFENSE, Rarity.LEGENDARY));
        assertEquals(5, tables.percent(AffixKind.KNOCKBACK, Rarity.COMMON));
        assertEquals(20, tables.percent(AffixKind.KNOCKBACK, Rarity.LEGENDARY));
        assertEquals(3, tables.percent(AffixKind.HASTE, Rarity.COMMON));
        assertEquals(15, tables.percent(AffixKind.HASTE, Rarity.LEGENDARY));
        assertEquals(3, tables.percent(AffixKind.CRIT, Rarity.COMMON));
        assertEquals(15, tables.percent(AffixKind.CRIT, Rarity.LEGENDARY));
        assertEquals(4, tables.percent(AffixKind.REACH, Rarity.COMMON));
        assertEquals(20, tables.percent(AffixKind.REACH, Rarity.LEGENDARY));
        assertEquals(20, tables.defenseMaxPercent());
        assertEquals(1.35, tables.critDamageMultiplier(), 1.0e-9);
        assertTrue(tables.feedbackEnabled());
    }

    @Test
    void weightsInterpolateLinearlyByLevel() {
        CraftTables tables = CraftTables.defaults();
        assertArrayEquals(new double[] {55, 26.25, 12, 5.25, 2.25}, tables.weightsFor(2));
        assertArrayEquals(new double[] {50, 27.5, 14, 6.5, 3.5}, tables.weightsFor(3));
        assertArrayEquals(new double[] {45, 28.75, 16, 7.75, 4.75}, tables.weightsFor(4));
        assertArrayEquals(tables.weightsFor(1), tables.weightsFor(0));
        assertArrayEquals(tables.weightsFor(5), tables.weightsFor(9));
        double[] sums = {100.0, 100.75, 101.5, 102.25, 103.0};
        for (int level = 1; level <= 5; level++) {
            double sum = 0.0;
            for (double weight : tables.weightsFor(level)) {
                sum += weight;
            }
            assertEquals(sums[level - 1], sum, 1.0e-9);
        }
    }

    @Test
    void invalidSectionsFallBackOneAtATime() {
        CraftTables parsed =
                CraftTables.parse(
                        List.of(5, 4),
                        List.of(1.0, 0.0, 0.0, 0.0, 0.0),
                        List.of(),
                        0,
                        3,
                        1,
                        2,
                        2,
                        2.0,
                        Map.of(AffixKind.ATTACK, List.of(9, 9, 9, 9, 9)));
        assertArrayEquals(new int[] {0, 20, 60, 150, 300}, parsed.thresholds());
        assertArrayEquals(new double[] {1, 0, 0, 0, 0}, parsed.weightsFor(1));
        assertArrayEquals(CraftTables.defaults().weightsFor(5), parsed.weightsFor(5));
        assertEquals(1, parsed.slots(Rarity.COMMON));
        assertEquals(3, parsed.slots(Rarity.UNCOMMON));
        assertEquals(0.5, parsed.rareSecondSlotChance());
        assertEquals(9, parsed.percent(AffixKind.ATTACK, Rarity.COMMON));
        assertEquals(5, parsed.percent(AffixKind.MINING, Rarity.COMMON));
        assertEquals(20, parsed.defenseMaxPercent());
        assertEquals(1.35, parsed.critDamageMultiplier(), 1.0e-9);
        assertTrue(parsed.feedbackEnabled());
    }

    @Test
    void v2OptionsClampAndValidate() {
        CraftTables clampedHigh =
                CraftTables.parse(
                        null, null, null, 1, 1, 1, 2, 2, 0.5, Map.of(AffixKind.CRIT, List.of(5, 7, 9, 12, 18)),
                        120, 1.5, false);
        assertEquals(80, clampedHigh.defenseMaxPercent());
        assertEquals(1.5, clampedHigh.critDamageMultiplier(), 1.0e-9);
        assertFalse(clampedHigh.feedbackEnabled());
        assertEquals(18, clampedHigh.percent(AffixKind.CRIT, Rarity.LEGENDARY));

        CraftTables clampedLow =
                CraftTables.parse(
                        null, null, null, 1, 1, 1, 2, 2, 0.5, Map.of(),
                        -5, 0.8, true);
        assertEquals(0, clampedLow.defenseMaxPercent());
        assertEquals(1.35, clampedLow.critDamageMultiplier(), 1.0e-9);
        assertTrue(clampedLow.feedbackEnabled());
    }
}
