package dev.fugu.cooking.companion;

import static org.junit.jupiter.api.Assertions.assertEquals;

import dev.fugu.api.trader.TraderStateService;
import dev.fugu.contracts.ids.PlayerId;
import java.time.Instant;
import java.util.UUID;
import org.junit.jupiter.api.Test;

class CookingShopUnlockGateTest {

    private static final class StubTraderService implements TraderStateService {
        private final boolean unlocked;
        private final boolean explode;

        StubTraderService(boolean unlocked, boolean explode) {
            this.unlocked = unlocked;
            this.explode = explode;
        }

        @Override
        public boolean isUnlocked(PlayerId playerId, String traderId) {
            if (explode) {
                throw new IllegalStateException("boom");
            }
            return unlocked && "food".equals(traderId);
        }

        @Override
        public State get(PlayerId playerId, String traderId) {
            return new State(0, "", "", "");
        }

        @Override
        public int addReputation(PlayerId playerId, String traderId, int delta, Instant nowUtc) {
            return 0;
        }

        @Override
        public boolean completeDelivery(PlayerId playerId, String traderId, String periodId, String orderKey, Instant nowUtc) {
            return false;
        }

        @Override
        public int purchased(PlayerId playerId, String traderId, String itemKey, String periodId) {
            return 0;
        }

        @Override
        public boolean tryRecordPurchase(PlayerId playerId, String traderId, String itemKey, String periodId, int limit, Instant nowUtc) {
            return false;
        }

        @Override
        public void reset(PlayerId playerId, String traderId) {
        }
    }

    @Test
    void utensilLockedWhenFoodTraderNotUnlocked() {
        UUID player = UUID.randomUUID();
        assertEquals(
                CookingShopUnlockGate.GateResult.LOCKED,
                CookingShopUnlockGate.check(true, true, new StubTraderService(false, false), player));
        assertEquals(
                CookingShopUnlockGate.GateResult.ALLOWED,
                CookingShopUnlockGate.check(true, true, new StubTraderService(true, false), player));
    }

    @Test
    void seasoningNeverLocked() {
        UUID player = UUID.randomUUID();
        assertEquals(
                CookingShopUnlockGate.GateResult.ALLOWED,
                CookingShopUnlockGate.check(true, false, new StubTraderService(false, false), player));
        assertEquals(
                CookingShopUnlockGate.GateResult.ALLOWED,
                CookingShopUnlockGate.check(true, false, null, player));
    }

    @Test
    void missingServiceFailsClosedAndGateFlagGrantsNoUnlockBypass() {
        UUID player = UUID.randomUUID();
        // B-238: the legacy allow-when-service-absent fallback is abolished (fail-closed).
        assertEquals(
                CookingShopUnlockGate.GateResult.DENIED_ERROR,
                CookingShopUnlockGate.check(true, true, null, player));
        assertEquals(
                CookingShopUnlockGate.GateResult.DENIED_ERROR,
                CookingShopUnlockGate.check(false, true, null, player));
        assertEquals(
                CookingShopUnlockGate.GateResult.LOCKED,
                CookingShopUnlockGate.check(false, true, new StubTraderService(false, false), player));
        assertEquals(
                CookingShopUnlockGate.GateResult.ALLOWED,
                CookingShopUnlockGate.check(false, true, new StubTraderService(true, false), player));
        assertEquals(
                CookingShopUnlockGate.GateResult.DENIED_ERROR,
                CookingShopUnlockGate.checkWithLookup(true, true, () -> null, player));
        assertEquals(
                CookingShopUnlockGate.GateResult.DENIED_ERROR,
                CookingShopUnlockGate.check(true, true, new StubTraderService(true, false), null));
    }

    @Test
    void serviceExceptionFailsClosed() {
        UUID player = UUID.randomUUID();
        assertEquals(
                CookingShopUnlockGate.GateResult.DENIED_ERROR,
                CookingShopUnlockGate.check(true, true, new StubTraderService(true, true), player));
        assertEquals(
                CookingShopUnlockGate.GateResult.DENIED_ERROR,
                CookingShopUnlockGate.checkWithLookup(true, true, () -> {
                    throw new IllegalStateException("lookup boom");
                }, player));
        // Seasonings stay purchasable even when the lookup explodes.
        assertEquals(
                CookingShopUnlockGate.GateResult.ALLOWED,
                CookingShopUnlockGate.checkWithLookup(true, false, () -> {
                    throw new IllegalStateException("lookup boom");
                }, player));
    }
}
