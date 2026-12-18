package dev.fugu.life.core;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;

class LifeForgeRepairTest {
    @Test
    void forgeLevel1IsZeroExceptSoulBuff() {
        assertEquals(0, LifeForgeBonusTable.successBonusBps(1, false, false));
        assertEquals(0, LifeForgeBonusTable.successBonusBps(1, true, false));
        assertEquals(500, LifeForgeBonusTable.successBonusBps(1, false, true));
        assertEquals(500, LifeForgeBonusTable.successBonusBps(1, true, true));
        assertEquals(0, LifeForgeBonusTable.greatSuccessBonusBps(1, true));
        assertEquals(0, LifeForgeBonusTable.critFailReductionBps(1, false));
        assertEquals(0, LifeForgeBonusTable.curseResistBps(1, true));
        assertEquals(5.0, LifeForgeBonusTable.getSuccessBonusPct(1, true, true), 1e-9);
        assertEquals(0.0, LifeForgeBonusTable.getCurseResistFactor(1, false), 1e-9);
    }

    @Test
    void forgeLevel50SpecValues() {
        // Non-main: 8.90 / 4.94 / 2.47 / 0.1484 ; main: 12.37 / 7.42 / 3.95 / 0.2474 ; soul main success 17.37.
        assertEquals(890, LifeForgeBonusTable.successBonusBps(50, false, false));
        assertEquals(494, LifeForgeBonusTable.greatSuccessBonusBps(50, false));
        assertEquals(247, LifeForgeBonusTable.critFailReductionBps(50, false));
        assertEquals(1484, LifeForgeBonusTable.curseResistBps(50, false));

        assertEquals(1237, LifeForgeBonusTable.successBonusBps(50, true, false));
        assertEquals(742, LifeForgeBonusTable.greatSuccessBonusBps(50, true));
        assertEquals(395, LifeForgeBonusTable.critFailReductionBps(50, true));
        assertEquals(2474, LifeForgeBonusTable.curseResistBps(50, true));
        assertEquals(1737, LifeForgeBonusTable.successBonusBps(50, true, true));

        assertEquals(8.90, LifeForgeBonusTable.getSuccessBonusPct(50, false, false), 1e-9);
        assertEquals(4.94, LifeForgeBonusTable.getGreatSuccessBonusPct(50, false), 1e-9);
        assertEquals(2.47, LifeForgeBonusTable.getCritFailReductionPct(50, false), 1e-9);
        assertEquals(0.1484, LifeForgeBonusTable.getCurseResistFactor(50, false), 1e-9);
        assertEquals(12.37, LifeForgeBonusTable.getSuccessBonusPct(50, true, false), 1e-9);
        assertEquals(7.42, LifeForgeBonusTable.getGreatSuccessBonusPct(50, true), 1e-9);
        assertEquals(3.95, LifeForgeBonusTable.getCritFailReductionPct(50, true), 1e-9);
        assertEquals(0.2474, LifeForgeBonusTable.getCurseResistFactor(50, true), 1e-9);
        assertEquals(17.37, LifeForgeBonusTable.getSuccessBonusPct(50, true, true), 1e-9);
    }

    @Test
    void forgeLevel100AndClamping() {
        assertEquals(1800, LifeForgeBonusTable.successBonusBps(100, false, false));
        assertEquals(1000, LifeForgeBonusTable.greatSuccessBonusBps(100, false));
        assertEquals(500, LifeForgeBonusTable.critFailReductionBps(100, false));
        assertEquals(3000, LifeForgeBonusTable.curseResistBps(100, false));

        assertEquals(2500, LifeForgeBonusTable.successBonusBps(100, true, false));
        assertEquals(1500, LifeForgeBonusTable.greatSuccessBonusBps(100, true));
        assertEquals(800, LifeForgeBonusTable.critFailReductionBps(100, true));
        assertEquals(5000, LifeForgeBonusTable.curseResistBps(100, true));
        // Soul tempering at main Lv100 clamps to the 30.00 cap.
        assertEquals(3000, LifeForgeBonusTable.successBonusBps(100, true, true));
        assertEquals(30.0, LifeForgeBonusTable.getSuccessBonusPct(100, true, true), 1e-9);
        assertEquals(18.0, LifeForgeBonusTable.getSuccessBonusPct(100, false, false), 1e-9);
        assertEquals(0.3000, LifeForgeBonusTable.getCurseResistFactor(100, false), 1e-9);
        assertEquals(0.5000, LifeForgeBonusTable.getCurseResistFactor(100, true), 1e-9);

        assertEquals(0, LifeForgeBonusTable.successBonusBps(0, false, false));
        assertEquals(1800, LifeForgeBonusTable.successBonusBps(10_000, false, false));
        assertEquals(1, LifeForgeBonusTable.getSmithingLevel(0));
        assertEquals(100, LifeForgeBonusTable.getSmithingLevel(10_000));
    }

    @Test
    void forgeInterpolationIsMonotoneAndExactAtEnds() {
        int previous = -1;
        for (int level = 1; level <= 100; level++) {
            int value = LifeForgeBonusTable.successBonusBps(level, true, false);
            assertTrue(value >= previous, "level " + level);
            previous = value;
        }
        assertEquals(0, previous == 0 ? -1 : LifeForgeBonusTable.successBonusBps(1, true, false));
    }

    @Test
    void repairFormula() {
        assertEquals(75L, LifeRepairCalculator.repairAmount(250L, 30));
        assertEquals(125L, LifeRepairCalculator.repairAmount(250L, 50));
        // floor(3 * 30 / 100) = 0 -> minimum 1.
        assertEquals(1L, LifeRepairCalculator.repairAmount(3L, 30));
        assertEquals(1L, LifeRepairCalculator.repairAmount(1L, 30));
        assertEquals(1L, LifeRepairCalculator.repairAmount(3L, 50));
        assertEquals(99L, LifeRepairCalculator.repairAmount(331L, 30)); // floor(99.3)
        assertEquals(75L, LifeRepairCalculator.repairAmount(250L, false));
        assertEquals(125L, LifeRepairCalculator.repairAmount(250L, true));
    }

    @Test
    void repairedDamage() {
        assertEquals(175L, LifeRepairCalculator.repairedDamage(250L, 250L, 30));
        assertEquals(0L, LifeRepairCalculator.repairedDamage(10L, 250L, 30));
        assertEquals(0L, LifeRepairCalculator.repairedDamage(0L, 250L, 30));
        assertThrows(IllegalArgumentException.class, () -> LifeRepairCalculator.repairAmount(0L, 30));
        assertThrows(IllegalArgumentException.class, () -> LifeRepairCalculator.repairAmount(250L, 101));
        assertThrows(IllegalArgumentException.class, () -> LifeRepairCalculator.repairedDamage(251L, 250L, 30));
    }
}
