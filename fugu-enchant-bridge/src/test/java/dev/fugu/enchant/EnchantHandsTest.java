package dev.fugu.enchant;

import static org.junit.jupiter.api.Assertions.assertEquals;

import org.junit.jupiter.api.Test;

final class EnchantHandsTest {
    @Test
    void softCaps() {
        assertEquals(0, EnchantHands.soft(0, 10));
        assertEquals(10, EnchantHands.soft(99, 10));
        assertEquals(7, EnchantHands.soft(7, 10));
    }

    @Test
    void extraAboveVanillaIsHeadroomOnly() {
        assertEquals(0, EnchantHands.extraAboveVanilla(10, 10));
        assertEquals(0, EnchantHands.extraAboveVanilla(5, 10));
        assertEquals(1793, EnchantHands.extraAboveVanilla(2048, 255));
        assertEquals(2048, EnchantHands.extraAboveVanilla(2048, 0));
    }
}
