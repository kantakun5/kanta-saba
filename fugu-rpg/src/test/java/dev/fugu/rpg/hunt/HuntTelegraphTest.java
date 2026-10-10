package dev.fugu.rpg.hunt;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;

class HuntTelegraphTest {
    @Test
    void impactFiresAtRequestedTick() {
        assertEquals(1L, HuntTelegraph.impactDelayTicks(0));
        assertEquals(10L, HuntTelegraph.impactDelayTicks(10));
        assertEquals(22L, HuntTelegraph.impactDelayTicks(22));
        assertEquals(33L, HuntTelegraph.impactDelayTicks(33));
    }
}

class HuntKitDamageTest {
    @Test
    void kitFlagIsOnlySetInsideRun() {
        assertFalse(HuntKitDamage.isKitHit());
        final boolean[] inside = {false};
        HuntKitDamage.run(() -> inside[0] = HuntKitDamage.isKitHit());
        assertTrue(inside[0]);
        assertFalse(HuntKitDamage.isKitHit());
    }
}
