package dev.fugu.villager;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;

final class VillagerTradeLogDecisionTest {
    @Test
    void failedCaptureDoesNotRecord() {
        assertTrue(VillagerTradeLogDecision.afterCapture(false, "minecraft:emerald", 1, 500L).isEmpty());
    }

    @Test
    void captureRecordsBuyOfResult() {
        VillagerTradeLogDecision.Row row =
                VillagerTradeLogDecision.afterCapture(true, "minecraft:emerald", 1, 500L).orElseThrow();
        assertEquals("minecraft:emerald", row.targetId());
        assertEquals("buy", row.direction());
        assertEquals(1, row.quantity());
        assertEquals(500L, row.amountMinor());
    }

    @Test
    void itemOnlyBarterRecordsBuyWithZeroCoin() {
        assertTrue(VillagerTradeLogDecision.afterItemOnly(false, "minecraft:bread", 3).isEmpty());
        VillagerTradeLogDecision.Row row =
                VillagerTradeLogDecision.afterItemOnly(true, "minecraft:bread", 3).orElseThrow();
        assertEquals("minecraft:bread", row.targetId());
        assertEquals("buy", row.direction());
        assertEquals(3, row.quantity());
        assertEquals(0L, row.amountMinor());
    }
}
