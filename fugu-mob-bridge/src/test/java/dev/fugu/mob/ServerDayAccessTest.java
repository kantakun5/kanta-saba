package dev.fugu.mob;

import static org.junit.jupiter.api.Assertions.assertEquals;

import org.junit.jupiter.api.Test;

class ServerDayAccessTest {
    @Test
    void enchantScalesEightPercentPerDay() {
        assertEquals(10, ServerDayAccess.scaleEnchant(10, 1, 8));
        assertEquals(11, ServerDayAccess.scaleEnchant(10, 2, 8)); // +8%
        assertEquals(18, ServerDayAccess.scaleEnchant(10, 11, 8)); // +80%
        assertEquals(5, ServerDayAccess.scaleEnchant(5, 1, 8));
        // 5 * 1.24 = 6.2 → ceil 7
        assertEquals(7, ServerDayAccess.scaleEnchant(5, 4, 8));
    }
}
