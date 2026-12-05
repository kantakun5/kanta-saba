package dev.fugu.core.trader;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.fugu.api.trader.TraderStateService;
import dev.fugu.contracts.ids.PlayerId;
import dev.fugu.core.FuguCore;
import java.time.Instant;
import java.util.Set;
import org.junit.jupiter.api.Test;

class TraderStateCoreTest {
    private static final PlayerId PLAYER =
            new PlayerId("00000000-0000-0000-0000-0000000000b1");
    private static final PlayerId OTHER_PLAYER =
            new PlayerId("00000000-0000-0000-0000-0000000000b2");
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

    @Test
    void traderUnlockIsIdempotentAndIsolatedPerPlayer() {
        try (FuguCore core = FuguCore.openInMemory()) {
            TraderStateService state = core.traderState();
            assertFalse(state.isUnlocked(PLAYER, "food"));
            assertEquals(Set.of(), state.unlockedTraders(PLAYER));

            assertTrue(state.unlockTrader(PLAYER, "food", NOW));
            assertFalse(state.unlockTrader(PLAYER, "food", NOW.plusSeconds(10)));
            assertTrue(state.unlockTrader(PLAYER, "mineral", NOW));

            assertTrue(state.isUnlocked(PLAYER, "food"));
            assertTrue(state.isUnlocked(PLAYER, "mineral"));
            assertFalse(state.isUnlocked(PLAYER, "potion"));
            assertEquals(Set.of("food", "mineral"), state.unlockedTraders(PLAYER));
            assertEquals(Set.of(), state.unlockedTraders(OTHER_PLAYER));
        }
    }

    @Test
    void globalStockReservesAtomicallyReleasesAndResets() {
        try (FuguCore core = FuguCore.openInMemory()) {
            TraderStateService state = core.traderState();
            assertEquals(0, state.globalUsed("food", "BREAD", "2026-11-02"));
            assertFalse(state.tryReserveGlobalStock("food", "BREAD", "2026-11-02", 0, NOW));

            assertTrue(state.tryReserveGlobalStock("food", "BREAD", "2026-11-02", 2, NOW));
            assertTrue(state.tryReserveGlobalStock("food", "BREAD", "2026-11-02", 2, NOW));
            assertFalse(state.tryReserveGlobalStock("food", "BREAD", "2026-11-02", 2, NOW));
            assertEquals(2, state.globalUsed("food", "BREAD", "2026-11-02"));
            assertEquals(0, state.globalUsed("food", "BREAD", "2026-11-03"));

            state.releaseGlobalStock("food", "BREAD", "2026-11-02", NOW.plusSeconds(5));
            assertEquals(1, state.globalUsed("food", "BREAD", "2026-11-02"));
            assertTrue(state.tryReserveGlobalStock("food", "BREAD", "2026-11-02", 2, NOW));
            assertEquals(2, state.globalUsed("food", "BREAD", "2026-11-02"));

            // Release on zero/missing row does not go negative
            state.releaseGlobalStock("food", "APPLE", "2026-11-02", NOW);
            assertEquals(0, state.globalUsed("food", "APPLE", "2026-11-02"));

            assertTrue(state.tryReserveGlobalStock("mineral", "IRON", "2026-11-02", 5, NOW));
            assertTrue(state.tryReserveGlobalStock("mineral", "IRON", "2026-11-03", 5, NOW));
            state.resetGlobalStock("food", "2026-11-02");
            assertEquals(0, state.globalUsed("food", "BREAD", "2026-11-02"));
            assertEquals(1, state.globalUsed("mineral", "IRON", "2026-11-02"));

            // Null or blank traderId resets all traders for the given period only
            state.resetGlobalStock("  ", "2026-11-02");
            assertEquals(0, state.globalUsed("mineral", "IRON", "2026-11-02"));
            assertEquals(1, state.globalUsed("mineral", "IRON", "2026-11-03"));

            assertTrue(state.tryReserveGlobalStock("mineral", "IRON", "2026-11-02", 5, NOW));
            state.resetGlobalStock(null, "2026-11-02");
            assertEquals(0, state.globalUsed("mineral", "IRON", "2026-11-02"));
            assertEquals(1, state.globalUsed("mineral", "IRON", "2026-11-03"));
        }
    }

    @Test
    void releasePurchaseRollsBackCountWithoutGoingNegative() {
        try (FuguCore core = FuguCore.openInMemory()) {
            TraderStateService state = core.traderState();
            assertTrue(state.tryRecordPurchase(PLAYER, "food", "BREAD", "2026-11-02", 1, NOW));
            assertFalse(state.tryRecordPurchase(PLAYER, "food", "BREAD", "2026-11-02", 1, NOW));

            state.releasePurchase(PLAYER, "food", "BREAD", "2026-11-02", NOW.plusSeconds(1));
            assertEquals(0, state.purchased(PLAYER, "food", "BREAD", "2026-11-02"));
            // Releasing again at 0 stays at 0
            state.releasePurchase(PLAYER, "food", "BREAD", "2026-11-02", NOW.plusSeconds(2));
            assertEquals(0, state.purchased(PLAYER, "food", "BREAD", "2026-11-02"));
            assertTrue(state.tryRecordPurchase(PLAYER, "food", "BREAD", "2026-11-02", 1, NOW));
        }
    }

    @Test
    void addReputationSaturatesOnOverflowAndUnderflow() {
        try (FuguCore core = FuguCore.openInMemory()) {
            TraderStateService state = core.traderState();
            assertEquals(Integer.MAX_VALUE, state.addReputation(PLAYER, "food", Integer.MAX_VALUE, NOW));
            assertEquals(Integer.MAX_VALUE, state.addReputation(PLAYER, "food", 1000, NOW));
            assertEquals(0, state.addReputation(PLAYER, "food", Integer.MIN_VALUE, NOW));
        }
    }
}
