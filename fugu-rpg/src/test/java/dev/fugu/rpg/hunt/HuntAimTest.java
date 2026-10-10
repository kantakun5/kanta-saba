package dev.fugu.rpg.hunt;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.bukkit.Location;
import org.junit.jupiter.api.Test;

class HuntAimTest {
    @Test
    void blinkWhenFartherThanTwelve() {
        assertFalse(HuntAim.shouldBlink(12.0));
        assertFalse(HuntAim.shouldBlink(11.0));
        assertTrue(HuntAim.shouldBlink(12.01));
        assertTrue(HuntAim.shouldBlink(40.0));
    }

    @Test
    void landingStopsSixBlocksShort() {
        Location from = new Location(null, 0, 64, 0);
        Location target = new Location(null, 20, 64, 0);
        Location land = HuntAim.landing(from, target);
        assertEquals(14.0, land.getX(), 1.0e-6);
        assertEquals(64.0, land.getY(), 1.0e-6);
        assertEquals(0.0, land.getZ(), 1.0e-6);
        assertEquals(6.0, HuntAim.horizontalDist(land, target), 1.0e-6);
    }
}
