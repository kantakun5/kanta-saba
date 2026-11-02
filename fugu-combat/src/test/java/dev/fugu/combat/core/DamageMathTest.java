package dev.fugu.combat.core;

import static org.junit.jupiter.api.Assertions.assertEquals;

import org.junit.jupiter.api.Test;

final class DamageMathTest {
    @Test
    void skillDamage() {
        assertEquals(9.0, DamageMath.skillDamage(10.0, 0.6, 50.0, false, 50.0), 0.0001);
        assertEquals(13.5, DamageMath.skillDamage(10.0, 0.6, 50.0, true, 50.0), 0.0001);
    }

    @Test
    void basicCombo() {
        assertEquals(1.0, DamageMath.basicMultiplier(true, false, 0, 0, 0, 0), 0.0001);
        assertEquals(1.1, DamageMath.basicMultiplier(true, false, 1, 0, 0, 0), 0.0001);
        assertEquals(1.4, DamageMath.basicMultiplier(true, false, 2, 0, 0, 0), 0.0001);
        assertEquals(1.61, DamageMath.basicMultiplier(true, false, 2, 0, 0, 15), 0.0001);
        assertEquals(1.1, DamageMath.basicMultiplier(false, true, 0, 0, 10, 0), 0.0001);
    }

    @Test
    void clamp() {
        assertEquals(250.0, DamageMath.clamp(999.0, 250.0), 0.0001);
        assertEquals(10.0, DamageMath.clamp(10.0, 0.0), 0.0001);
    }
}
