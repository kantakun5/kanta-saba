package dev.fugu.signshop;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import org.junit.jupiter.api.Test;

class ShopPriceParserTest {
    @Test
    void parsesExactScale2() {
        assertEquals(100L, ShopPriceParser.toMinorExact("1.00", 2));
        assertEquals(150L, ShopPriceParser.toMinorExact("1.5", 2));
        assertEquals("1.50", ShopPriceParser.formatMinor(150L, 2));
    }

    @Test
    void rejectsExtraFraction() {
        assertThrows(ArithmeticException.class, () -> ShopPriceParser.toMinorExact("1.001", 2));
    }

    @Test
    void rejectsNonPositive() {
        assertThrows(IllegalArgumentException.class, () -> ShopPriceParser.toMinorExact("0", 2));
    }
}
