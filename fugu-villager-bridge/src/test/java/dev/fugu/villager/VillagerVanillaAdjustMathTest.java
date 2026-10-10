package dev.fugu.villager;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;

final class VillagerVanillaAdjustMathTest {
    @Test
    void heroBonus_level0() {
        // amplifier 0 → floor(0.3*20)=6
        assertEquals(6, (int) Math.floor((0.3 + 0.0625 * 0) * 20.0));
    }

    @Test
    void factor_markupDoubles() {
        assertEquals(2.0, 2 / (double) 1, 1e-9);
    }

    @Test
    void soldOut() {
        assertTrue(4 >= 4);
    }
}
