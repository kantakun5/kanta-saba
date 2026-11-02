package dev.fugu.combat.core;

import static org.junit.jupiter.api.Assertions.assertEquals;

import org.junit.jupiter.api.Test;

final class SoulMathTest {
    @Test
    void capUsesPercent() {
        assertEquals(100, SoulMath.cap(100, 0));
        assertEquals(150, SoulMath.cap(100, 50));
        assertEquals(250, SoulMath.cap(100, 150));
    }

    @Test
    void gainAndSpend() {
        assertEquals(80, SoulMath.gain(40, 40, 100));
        assertEquals(100, SoulMath.gain(90, 40, 100));
        assertEquals(60, SoulMath.spend(80, 20));
        assertEquals(-1, SoulMath.spend(10, 20));
        assertEquals(10, SoulMath.spend(10, 0));
    }

    @Test
    void costReduction() {
        assertEquals(20, SoulMath.effectiveCost(20, 0));
        assertEquals(17, SoulMath.effectiveCost(20, 15));
        assertEquals(20, SoulMath.effectiveCost(100, 80));
        assertEquals(1, SoulMath.effectiveCost(1, 100));
    }
}
