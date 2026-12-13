package dev.fugu.tv.core.furniture;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;

class TvFurnitureSpecTest {
    @Test
    void canonicalConstantsAndPrices() {
        assertEquals("fugu_coin", TvFurnitureSpec.CURRENCY_ID);
        assertEquals(2, TvFurnitureSpec.DEFAULT_CURRENCY_SCALE);
        assertEquals("blocks", TvFurnitureSpec.ASSIGNED_TRADER_ID);
        assertEquals("fugu_tv", TvFurnitureSpec.PROVIDER_ID);
        assertEquals(3, TvFurnitureSpec.MAX_TVS_PER_PLAYER);
        assertTrue(TvFurnitureSpec.FULL_SINK);

        assertEquals("fugu_tv:tv_small_1x1", TvFurnitureSpec.SMALL_1X1.skuId());
        assertEquals(5_000L, TvFurnitureSpec.SMALL_1X1.priceMajorCoins());
        assertEquals("fugu_tv:tv_wide_3x2", TvFurnitureSpec.WIDE_3X2.skuId());
        assertEquals(15_000L, TvFurnitureSpec.WIDE_3X2.priceMajorCoins());
        assertEquals("fugu_tv:tv_theater_4x3", TvFurnitureSpec.THEATER_4X3.skuId());
        assertEquals(30_000L, TvFurnitureSpec.THEATER_4X3.priceMajorCoins());

        assertTrue(TvFurnitureSpec.SMALL_1X1.supportsMount(TvMountType.STAND));
        assertFalse(TvFurnitureSpec.SMALL_1X1.supportsMount(TvMountType.WALL));
        assertTrue(TvFurnitureSpec.WIDE_3X2.supportsMount(TvMountType.STAND));
        assertTrue(TvFurnitureSpec.WIDE_3X2.supportsMount(TvMountType.WALL));
        assertTrue(TvFurnitureSpec.THEATER_4X3.supportsMount(TvMountType.WALL));
        assertFalse(TvFurnitureSpec.THEATER_4X3.supportsMount(TvMountType.STAND));

        assertEquals("fugu_tv:tv_small_1x1_item", TvFurnitureSpec.SMALL_1X1.guiItemId());
        assertEquals("fugu_tv:tv_wide_3x2_item", TvFurnitureSpec.WIDE_3X2.guiItemId());
        assertEquals("fugu_tv:tv_theater_4x3_item", TvFurnitureSpec.THEATER_4X3.guiItemId());
    }

    @Test
    void priceMinorForScaleIsExactAtDefaultAndNonDefaultScales() {
        // default scale 2
        assertEquals(500_000L, TvFurnitureSpec.SMALL_1X1.priceMinorForScale(2));
        assertEquals(1_500_000L, TvFurnitureSpec.WIDE_3X2.priceMinorForScale(2));
        assertEquals(3_000_000L, TvFurnitureSpec.THEATER_4X3.priceMinorForScale(2));
        // non-default scales, no artificial cap at 9
        assertEquals(5_000L, TvFurnitureSpec.SMALL_1X1.priceMinorForScale(0));
        assertEquals(50_000L, TvFurnitureSpec.SMALL_1X1.priceMinorForScale(1));
        assertEquals(5_000_000L, TvFurnitureSpec.SMALL_1X1.priceMinorForScale(3));
        assertEquals(5_000_00_0000L, TvFurnitureSpec.SMALL_1X1.priceMinorForScale(6));
        assertEquals(5_000_000_000_000L, TvFurnitureSpec.SMALL_1X1.priceMinorForScale(9));
        // beyond 9 still computes until long overflow (no own cap of 9)
        assertEquals(5_000L * TvFurnitureSpec.pow10(12), TvFurnitureSpec.SMALL_1X1.priceMinorForScale(12));
    }

    @Test
    void priceMinorForScaleRejectsNegativeAndOverflowWithoutDefaulting() {
        assertThrows(IllegalArgumentException.class, () -> TvFurnitureSpec.SMALL_1X1.priceMinorForScale(-1));
        assertThrows(IllegalArgumentException.class, () -> TvFurnitureSpec.pow10(-3));
        // 10^19 overflows long in the factor itself
        assertThrows(ArithmeticException.class, () -> TvFurnitureSpec.SMALL_1X1.priceMinorForScale(19));
        assertThrows(ArithmeticException.class, () -> TvFurnitureSpec.priceMinorForScale(Long.MAX_VALUE, 1));
        assertThrows(ArithmeticException.class, () -> TvFurnitureSpec.priceMinorForScale(30_000L, 19));
    }

    @Test
    void verifyCurrencyAndPriceRejectsAnyMismatch() {
        TvFurnitureSpec spec = TvFurnitureSpec.SMALL_1X1;
        assertTrue(spec.verifyCurrencyAndPrice("fugu_coin", 2, 1, 500_000L));
        assertTrue(spec.verifyCurrencyAndPrice("fugu_coin", 0, 3, 5_000L));
        assertFalse(spec.verifyCurrencyAndPrice("gem", 2, 1, 500_000L));
        assertFalse(spec.verifyCurrencyAndPrice("fugu_coin", 2, 0, 500_000L));
        assertFalse(spec.verifyCurrencyAndPrice("fugu_coin", 2, -1, 500_000L));
        assertFalse(spec.verifyCurrencyAndPrice("fugu_coin", 2, 1, 500_001L));
        // price quoted at scale 2 must not pass at scale 0 etc.
        assertFalse(spec.verifyCurrencyAndPrice("fugu_coin", 0, 1, 500_000L));
        assertFalse(spec.verifyCurrencyAndPrice("fugu_coin", -1, 1, 500_000L));
        assertFalse(spec.verifyCurrencyAndPrice("fugu_coin", 19, 1, 500_000L));
        assertThrows(IllegalArgumentException.class,
                () -> spec.requireCurrencyAndPrice("gem", 2, 1, 500_000L));

        assertEquals(TvFurnitureSpec.WIDE_3X2, TvFurnitureSpec.fromSkuId("fugu_tv:tv_wide_3x2").orElseThrow());
        assertTrue(TvFurnitureSpec.fromSkuId("fugu_tv:unknown").isEmpty());
        assertTrue(TvFurnitureSpec.fromSkuId(null).isEmpty());
    }
}
