package dev.fugu.signshop;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;

final class SignTradeLogDecisionTest {
    @Test
    void failedCaptureDoesNotRecord() {
        assertTrue(SignTradeLogDecision.afterCapture(false, "buy", "minecraft:oak_log", 1, 40L).isEmpty());
        assertTrue(SignTradeLogDecision.afterCapture(false, "sell", "minecraft:oak_log", 1, 40L).isEmpty());
    }

    @Test
    void captureRecordsPlayerBuyAndPlayerSell() {
        SignTradeLogDecision.Row buy =
                SignTradeLogDecision.afterCapture(true, "buy", "minecraft:oak_log", 1, 40L).orElseThrow();
        assertEquals("minecraft:oak_log", buy.targetId());
        assertEquals("buy", buy.direction());
        assertEquals(1, buy.quantity());
        assertEquals(40L, buy.amountMinor());

        SignTradeLogDecision.Row sell =
                SignTradeLogDecision.afterCapture(true, "sell", "minecraft:oak_log", 1, 25L).orElseThrow();
        assertEquals("sell", sell.direction());
        assertEquals(25L, sell.amountMinor());
    }
}
