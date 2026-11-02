package dev.fugu.core.trader;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.fugu.api.trader.TraderStateService;
import dev.fugu.contracts.ids.PlayerId;
import dev.fugu.core.FuguCore;
import java.time.Instant;
import org.junit.jupiter.api.Test;

class TraderStateCoreTest {
    private static final PlayerId PLAYER =
            new PlayerId("00000000-0000-0000-0000-0000000000b1");
    private static final Instant NOW = Instant.parse("2026-11-02T00:00:00Z");

    @Test
    void reputationAccumulatesAndClampsAtZero() {
        try (FuguCore core = FuguCore.openInMemory()) {
            TraderStateService state = core.traderState();
            assertEquals(0, state.get(PLAYER, "food").reputation());
            assertEquals(10, state.addReputation(PLAYER, "food", 10, NOW));
            assertEquals(15, state.addReputation(PLAYER, "food", 5, NOW));
            assertEquals(0, state.addReputation(PLAYER, "food", -100, NOW));
        }
    }

    @Test
    void deliveryIsIdempotentPerPeriodAndOrder() {
        try (FuguCore core = FuguCore.openInMemory()) {
            TraderStateService state = core.traderState();
            assertTrue(
                    state.completeDelivery(PLAYER, "food", "2026-11-02", "wheat_bread", NOW));
            assertFalse(
                    state.completeDelivery(PLAYER, "food", "2026-11-02", "wheat_bread", NOW));
            assertTrue(
                    state.completeDelivery(PLAYER, "food", "2026-11-03", "wheat_bread", NOW));
        }
    }

    @Test
    void purchaseLimitIsPerItemAndPeriod() {
        try (FuguCore core = FuguCore.openInMemory()) {
            TraderStateService state = core.traderState();
            assertTrue(
                    state.tryRecordPurchase(PLAYER, "food", "BREAD", "2026-11-02", 2, NOW));
            assertTrue(
                    state.tryRecordPurchase(PLAYER, "food", "BREAD", "2026-11-02", 2, NOW));
            assertFalse(
                    state.tryRecordPurchase(PLAYER, "food", "BREAD", "2026-11-02", 2, NOW));
            assertEquals(2, state.purchased(PLAYER, "food", "BREAD", "2026-11-02"));
            assertEquals(0, state.purchased(PLAYER, "food", "BREAD", "2026-11-03"));
            assertTrue(
                    state.tryRecordPurchase(PLAYER, "food", "APPLE", "2026-11-02", 1, NOW));
        }
    }

    @Test
    void saleRepCapIsSeparateFromPurchases() {
        try (FuguCore core = FuguCore.openInMemory()) {
            TraderStateService state = core.traderState();
            for (int i = 0; i < 5; i++) {
                assertTrue(
                        state.tryRecordSaleRep(PLAYER, "food", "2026-11-02", 5, NOW));
            }
            assertFalse(state.tryRecordSaleRep(PLAYER, "food", "2026-11-02", 5, NOW));
            assertEquals(5, state.saleRepCount(PLAYER, "food", "2026-11-02"));
            assertEquals(0, state.saleRepCount(PLAYER, "food", "2026-11-03"));
            assertEquals(0, state.purchased(PLAYER, "food", "BREAD", "2026-11-02"));
            assertTrue(
                    state.tryRecordPurchase(PLAYER, "food", "BREAD", "2026-11-02", 1, NOW));
            assertEquals(5, state.saleRepCount(PLAYER, "food", "2026-11-02"));
        }
    }
}
