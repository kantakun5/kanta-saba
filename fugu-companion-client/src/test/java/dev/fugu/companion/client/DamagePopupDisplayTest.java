package dev.fugu.companion.client;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;

class DamagePopupDisplayTest {
    @Test
    void formatsWireFlags() {
        assertEquals("12.4", DamagePopupDisplay.format("12.4"));
        assertEquals("12.4 ✦", DamagePopupDisplay.format("12.4|crit"));
        assertEquals("12.4!", DamagePopupDisplay.format("12.4|crit|kill"));
        assertTrue(DamagePopupDisplay.isKill("12.4|kill"));
        assertTrue(DamagePopupDisplay.hudScale("12.4|kill") < DamagePopupDisplay.hudScale("12.4"));
        assertTrue(DamagePopupDisplay.BELOW_CROSSHAIR_Y > 0);
        assertEquals(DamagePopupDisplay.KILL_ARGB, DamagePopupDisplay.hudArgb("9|kill"));
    }
}
