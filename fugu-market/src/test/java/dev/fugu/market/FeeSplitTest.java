package dev.fugu.market;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.concurrent.CompletableFuture;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;

class FeeSplitTest {
    @Test
    void oddMinorStaysOnTheBurnSide() {
        assertEquals(0L, FeeSplit.Shares.of(0, 50).treasuryMinor());
        FeeSplit.Shares one = FeeSplit.Shares.of(1, 50);
        assertEquals(0L, one.treasuryMinor());
        assertEquals(1L, one.burnMinor());
        FeeSplit.Shares five = FeeSplit.Shares.of(5, 50);
        assertEquals(2L, five.treasuryMinor());
        assertEquals(3L, five.burnMinor());
        FeeSplit.Shares even = FeeSplit.Shares.of(100, 50);
        assertEquals(50L, even.treasuryMinor());
        assertEquals(50L, even.burnMinor());
    }

    @Test
    void burnHappensBeforeTreasury() {
        AtomicInteger burns = new AtomicInteger();
        FeeSplit.RouteResult result =
                FeeSplit.route(
                                5,
                                50,
                                amount -> {
                                    assertEquals(1, burns.get());
                                    assertEquals(2L, amount);
                                    return CompletableFuture.completedFuture(FeeSplit.TreasuryAttempt.PAID);
                                },
                                (step, amount) -> {
                                    assertEquals("burn", step);
                                    assertEquals(3L, amount);
                                    burns.incrementAndGet();
                                    return CompletableFuture.completedFuture(true);
                                },
                                FeeSplit.FallbackMark.memory())
                        .join();
        assertTrue(result.ok());
        assertEquals(2L, result.treasuryPaid());
        assertEquals(3L, result.burned());
        assertFalse(result.treasuryFellBack());
    }

    @Test
    void treasuryFailureBurnsTheRemainder() {
        FeeSplit.RouteResult result =
                FeeSplit.route(
                                5,
                                50,
                                amount -> CompletableFuture.completedFuture(FeeSplit.TreasuryAttempt.FAILED_SAFE),
                                (step, amount) -> CompletableFuture.completedFuture(true),
                                FeeSplit.FallbackMark.memory())
                        .join();
        assertTrue(result.ok());
        assertEquals(0L, result.treasuryPaid());
        assertEquals(5L, result.burned());
        assertTrue(result.treasuryFellBack());
    }
}
