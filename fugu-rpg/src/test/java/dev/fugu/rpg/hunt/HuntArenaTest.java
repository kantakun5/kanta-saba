package dev.fugu.rpg.hunt;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.bukkit.Location;
import org.junit.jupiter.api.Test;

class HuntArenaTest {
    @Test
    void insideCylinder() {
        Location arena = new Location(null, 0, 64, 0);
        assertTrue(HuntArena.inside(arena, new Location(null, 3, 70, 4), 24, 24));
        assertFalse(HuntArena.inside(arena, new Location(null, 30, 70, 0), 24, 24));
        assertFalse(HuntArena.inside(arena, new Location(null, 0, 100, 0), 24, 24));
        assertFalse(HuntArena.inside(arena, new Location(null, 0, 50, 0), 24, 24));
    }

    @Test
    void clampPullsBackAndLowers() {
        Location arena = new Location(null, 0, 64, 0);
        Location out = HuntArena.clamp(arena, new Location(null, 40, 120, 0), 24, 24);
        assertEquals(23.65, out.getX(), 0.02);
        assertEquals(88.0, out.getY(), 0.02);
        assertEquals(0.0, out.getZ(), 0.02);
    }

    @Test
    void clampBossStaysInsideInset() {
        Location arena = new Location(null, 18000, 180, 18000);
        Location wall = HuntArena.clampBoss(arena, new Location(null, 18000, 180, 17976), 24, 24);
        double dz = wall.getZ() - 18000;
        assertEquals(20.65, Math.abs(dz), 0.02);
    }
}
