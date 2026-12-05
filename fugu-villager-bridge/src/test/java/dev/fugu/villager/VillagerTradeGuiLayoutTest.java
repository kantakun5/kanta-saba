package dev.fugu.villager;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;

class VillagerTradeGuiLayoutTest {
    @Test
    void inventorySizeAlwaysReservesFinalNineSlotControlBar() {
        assertEquals(27, VillagerTradeGuiLayout.inventorySize(0));
        assertEquals(27, VillagerTradeGuiLayout.inventorySize(1));
        assertEquals(27, VillagerTradeGuiLayout.inventorySize(18));
        assertEquals(36, VillagerTradeGuiLayout.inventorySize(19));
        assertEquals(36, VillagerTradeGuiLayout.inventorySize(27));
        assertEquals(45, VillagerTradeGuiLayout.inventorySize(28));
        assertEquals(45, VillagerTradeGuiLayout.inventorySize(36));
        assertEquals(54, VillagerTradeGuiLayout.inventorySize(37));
        assertEquals(54, VillagerTradeGuiLayout.inventorySize(45));
        assertEquals(54, VillagerTradeGuiLayout.inventorySize(100));

        for (int count : new int[] {0, 18, 19, 27, 28, 36, 37, 60}) {
            int size = VillagerTradeGuiLayout.inventorySize(count);
            assertEquals(9, size - VillagerTradeGuiLayout.itemSlotsPerPage(size));
            assertEquals(size - 9, VillagerTradeGuiLayout.barBase(size));
            assertTrue(VillagerTradeGuiLayout.barBase(size) + VillagerTradeGuiLayout.OFFSET_CLOSE < size);
        }
    }

    @Test
    void pagingCalculatesPagesAndClampsSafely() {
        assertEquals(1, VillagerTradeGuiLayout.totalPages(0));
        assertEquals(1, VillagerTradeGuiLayout.totalPages(45));
        assertEquals(2, VillagerTradeGuiLayout.totalPages(46));
        assertEquals(2, VillagerTradeGuiLayout.totalPages(90));
        assertEquals(3, VillagerTradeGuiLayout.totalPages(91));

        assertEquals(0, VillagerTradeGuiLayout.clampPage(-3, 2));
        assertEquals(0, VillagerTradeGuiLayout.clampPage(0, 2));
        assertEquals(1, VillagerTradeGuiLayout.clampPage(1, 2));
        assertEquals(1, VillagerTradeGuiLayout.clampPage(5, 2));
    }

    @Test
    void fixedPriceBreakdownLoreOmitsEmeraldConversion() {
        String oracleLine =
                VillagerTradeGuiLayout.formatOraclePriceBreakdown("100.00", 1.25, "4%");
        assertEquals("内訳: Oracle 100.00 × 倍率 1.25 → 割引 4%", oracleLine);
        assertFalse(oracleLine.contains("エメラルド"));

        String fixedLine = VillagerTradeGuiLayout.formatFixedPriceBreakdown("5000.00", "8%");
        assertEquals("内訳: 固定価格 5000.00 → 割引 8%", fixedLine);
        assertFalse(fixedLine.contains("エメラルド"));
    }
}
