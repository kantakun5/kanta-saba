package dev.fugu.trade;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;

import org.bukkit.event.inventory.ClickType;
import org.junit.jupiter.api.Test;

final class TradeUiEnhancementsTest {
    @Test
    void coinDeltaSupportsRightAndShiftClicksForExtendedAmounts() {
        assertEquals(-1L, TradeGui.coinDeltaMajor(TradeGui.ACT_MINUS, ClickType.LEFT));
        assertEquals(-10L, TradeGui.coinDeltaMajor(TradeGui.ACT_MINUS, ClickType.RIGHT));
        assertEquals(-100L, TradeGui.coinDeltaMajor(TradeGui.ACT_MINUS, ClickType.SHIFT_LEFT));
        assertEquals(-100L, TradeGui.coinDeltaMajor(TradeGui.ACT_MINUS, ClickType.SHIFT_RIGHT));

        assertEquals(1L, TradeGui.coinDeltaMajor(TradeGui.ACT_PLUS_1, ClickType.LEFT));
        assertEquals(10L, TradeGui.coinDeltaMajor(TradeGui.ACT_PLUS_1, ClickType.SHIFT_LEFT));
        assertEquals(10L, TradeGui.coinDeltaMajor(TradeGui.ACT_PLUS_10, ClickType.LEFT));
        assertEquals(100L, TradeGui.coinDeltaMajor(TradeGui.ACT_PLUS_10, ClickType.SHIFT_LEFT));
        assertEquals(100L, TradeGui.coinDeltaMajor(TradeGui.ACT_PLUS_100, ClickType.LEFT));
        assertEquals(1_000L, TradeGui.coinDeltaMajor(TradeGui.ACT_PLUS_100, ClickType.SHIFT_LEFT));
        assertEquals(0L, TradeGui.coinDeltaMajor("unknown", ClickType.LEFT));
    }

    @Test
    void pickerGridIsSymmetricSevenColumnsWithPagingOver21() {
        assertEquals(21, TradePickerGui.PAGE_SIZE);
        assertArrayEquals(
                new int[] {
                    19, 20, 21, 22, 23, 24, 25,
                    28, 29, 30, 31, 32, 33, 34,
                    37, 38, 39, 40, 41, 42, 43
                },
                TradePickerGui.PLAYER_SLOTS);
        assertEquals(19, TradePickerGui.playerSlotForIndex(0));
        assertEquals(25, TradePickerGui.playerSlotForIndex(6));
        assertEquals(28, TradePickerGui.playerSlotForIndex(7));
        assertEquals(43, TradePickerGui.playerSlotForIndex(20));
        assertEquals(-1, TradePickerGui.playerSlotForIndex(21));

        assertEquals(1, TradePickerGui.totalPages(0));
        assertEquals(1, TradePickerGui.totalPages(21));
        assertEquals(2, TradePickerGui.totalPages(22));
        assertEquals(0, TradePickerGui.clampPage(-1, 3));
        assertEquals(2, TradePickerGui.clampPage(9, 3));
    }
}
