package dev.fugu.combat.core;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.Random;
import org.junit.jupiter.api.Test;

final class DropTableTest {
    private static Random fixed(int value) {
        return new Random(0) {
            @Override
            public int nextInt(int bound) {
                return Math.floorMod(value, bound);
            }
        };
    }

    @Test
    void eliteWeights() {
        assertEquals(Rarity.COMMON, DropTable.rollRarity(DropTable.Source.ELITE, fixed(699)));
        assertEquals(Rarity.RARE, DropTable.rollRarity(DropTable.Source.ELITE, fixed(700)));
        assertEquals(Rarity.EPIC, DropTable.rollRarity(DropTable.Source.ELITE, fixed(950)));
        assertEquals(Rarity.LEGENDARY, DropTable.rollRarity(DropTable.Source.ELITE, fixed(995)));
    }

    @Test
    void bossWeights() {
        assertEquals(Rarity.COMMON, DropTable.rollRarity(DropTable.Source.BOSS, fixed(399)));
        assertEquals(Rarity.RARE, DropTable.rollRarity(DropTable.Source.BOSS, fixed(400)));
        assertEquals(Rarity.EPIC, DropTable.rollRarity(DropTable.Source.BOSS, fixed(800)));
        assertEquals(Rarity.LEGENDARY, DropTable.rollRarity(DropTable.Source.BOSS, fixed(970)));
    }

    @Test
    void skillLevelsAndUltimate() {
        assertEquals(3, DropTable.rollSkillLevel(DropTable.Source.BOSS, fixed(2)));
        assertEquals(2, DropTable.rollSkillLevel(DropTable.Source.ELITE, fixed(1)));
        assertTrue(DropTable.rollUltimate(DropTable.Source.BOSS, fixed(9)));
        assertFalse(DropTable.rollUltimate(DropTable.Source.BOSS, fixed(10)));
        assertFalse(DropTable.rollUltimate(DropTable.Source.ELITE, fixed(0)));
    }

    @Test
    void pity() {
        assertFalse(DropTable.pityReached(9, 10));
        assertTrue(DropTable.pityReached(10, 10));
        assertFalse(DropTable.pityReached(100, 0));
    }
}
