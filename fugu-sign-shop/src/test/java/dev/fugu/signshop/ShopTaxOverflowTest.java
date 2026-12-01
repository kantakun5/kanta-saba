package dev.fugu.signshop;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;

/** Regression tests for BUG-073 (overflow-free tax & treasury share math). */
final class ShopTaxOverflowTest {
    @Test
    void taxMinorNeverOverflowsEvenAtLongMaxValue() {
        assertEquals(2L, ShopTax.taxMinor(100L, 2));
        assertEquals(1L, ShopTax.taxMinor(99L, 2));
        long maxTax = ShopTax.taxMinor(Long.MAX_VALUE, 100);
        assertEquals(Long.MAX_VALUE, maxTax);
        long twoPct = ShopTax.taxMinor(Long.MAX_VALUE, 2);
        assertTrue(twoPct > 0L && twoPct < Long.MAX_VALUE);
        ShopTax.Shares shares = ShopTax.Shares.of(Long.MAX_VALUE, 50);
        assertEquals(Long.MAX_VALUE, shares.total());
    }
}
