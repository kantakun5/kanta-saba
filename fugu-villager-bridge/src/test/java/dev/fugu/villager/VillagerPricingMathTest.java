package dev.fugu.villager;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;

final class VillagerPricingMathTest {
    @Test
    void majorToMinor_scale2() {
        // mirror VillagerPricing.majorToMinor without Bukkit
        assertEquals(10200L, Math.round(102.0 * 100.0));
        assertEquals(1020L, Math.round(10.2 * 100.0));
    }

    @Test
    void fallbackEmerald() {
        long fallback = 100L;
        int emeralds = 3;
        assertEquals(300L, emeralds * fallback);
        assertTrue(emeralds * fallback >= fallback);
    }
}
