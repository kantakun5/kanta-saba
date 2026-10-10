package dev.fugu.paper.companion;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;

class DamageNumbersTest {
    @Test
    void formatsWholeAndFractionalHits() {
        assertEquals("12", DamageNumbers.formatAmount(12.0));
        assertEquals("12.4", DamageNumbers.formatAmount(12.4));
        assertEquals("12.4!", DamageNumbers.formatHit(new DamageNumbers.Hit(12.4, false, true)));
        assertEquals("12 ✦", DamageNumbers.formatHit(new DamageNumbers.Hit(12.0, true, false)));
    }

    @Test
    void wireRoundTrip() {
        DamageNumbers.Hit hit = new DamageNumbers.Hit(18.5, true, true);
        assertEquals(hit, DamageNumbers.parseWire(DamageNumbers.wire(hit)));
        assertEquals(new DamageNumbers.Hit(7.0, false, false), DamageNumbers.parseWire("7"));
    }

    @Test
    void killHologramIsSmallerAndMoreTransparent() {
        var kill = new DamageNumbers.Hit(12.4, false, true);
        var hit = new DamageNumbers.Hit(12.4, false, false);
        assertTrue(DamageNumbers.hologramScale(kill) < DamageNumbers.hologramScale(hit));
        assertTrue(DamageNumbers.hologramTextOpacity(kill) < DamageNumbers.hologramTextOpacity(hit));
    }
}
