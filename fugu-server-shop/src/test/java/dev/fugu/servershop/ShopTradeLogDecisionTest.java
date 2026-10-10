package dev.fugu.servershop;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;

final class ShopTradeLogDecisionTest {
    @Test
    void buy_recordsOnlyAfterChargeWhenPlayerStaysOnline() {
        assertTrue(ShopTradeLogDecision.buy(false, true, "minecraft:blaze_rod", 2, 100L).isEmpty());
        assertTrue(ShopTradeLogDecision.buy(true, false, "minecraft:blaze_rod", 2, 100L).isEmpty());
        assertTrue(ShopTradeLogDecision.buy(false, false, "minecraft:blaze_rod", 2, 100L).isEmpty());
        ShopTradeLogDecision.Row row =
                ShopTradeLogDecision.buy(true, true, "minecraft:blaze_rod", 2, 100L).orElseThrow();
        assertEquals("minecraft:blaze_rod", row.targetId());
        assertEquals("buy", row.direction());
        assertEquals(2, row.quantity());
        assertEquals(100L, row.amountMinor());
    }

    @Test
    void sell_recordsOnlyAfterReward() {
        assertTrue(ShopTradeLogDecision.sell(false, "minecraft:iron_ingot", 4, 80L).isEmpty());
        ShopTradeLogDecision.Row row =
                ShopTradeLogDecision.sell(true, "minecraft:iron_ingot", 4, 80L).orElseThrow();
        assertEquals("minecraft:iron_ingot", row.targetId());
        assertEquals("sell", row.direction());
        assertEquals(4, row.quantity());
        assertEquals(80L, row.amountMinor());
    }
}
