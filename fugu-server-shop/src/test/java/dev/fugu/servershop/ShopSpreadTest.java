package dev.fugu.servershop;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;

class ShopSpreadTest {
    @Test
    void defaultSpread_noRoundTripProfit() {
        long oracle = 10_000L;
        long buy = ShopSpread.buyMinor(oracle, 12_000);
        long sell = ShopSpread.sellMinor(oracle, 8_000, buy);
        assertEquals(12_000L, buy);
        assertEquals(8_000L, sell);
        assertTrue(buy > sell);
    }

    @Test
    void tinyOracle_stillHasSpread() {
        long buy = ShopSpread.buyMinor(1L, 12_000);
        long sell = ShopSpread.sellMinor(1L, 8_000, buy);
        assertEquals(2L, buy);
        assertEquals(1L, sell);
    }

    @Test
    void ceilBuy_fromOddOracle() {
        assertEquals(3L, ShopSpread.buyMinor(2L, 12_000));
    }

    @Test
    void listedBagPrice_hasSpread() {
        long buy = ShopBagCatalog.majorToMinor(25_000L, 2);
        long sell = ShopSpread.listedSellMinor(buy, 8_000);
        assertEquals(2_500_000L, buy);
        assertEquals(2_000_000L, sell);
        assertTrue(buy > sell);
    }

    @Test
    void listedLegendary_roundTripLoss() {
        long buy = ShopBagCatalog.majorToMinor(2_500_000L, 2);
        long sell = ShopSpread.listedSellMinor(buy, 8_000);
        assertEquals(250_000_000L, buy);
        assertEquals(200_000_000L, sell);
    }
}
