package dev.fugu.lounge;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.HashSet;
import java.util.Set;
import java.util.UUID;
import org.junit.jupiter.api.Test;

/**
 * [P0-1] placement anti-duplication contracts: one in-flight placement per player (double-click
 * suppression across the async DB window) and the failure-return classification for the
 * pre-consumed item (direct return only when online with a free slot, otherwise the durable
 * entitlement path must be taken so the item is never lost).
 */
class LoungeInstallationManagerPlaceTest {

    @Test
    void placementGuardRejectsConcurrentPlacementForSamePlayer() {
        Set<UUID> inFlight = new HashSet<>();
        UUID player = UUID.randomUUID();
        UUID other = UUID.randomUUID();

        assertTrue(LoungeInstallationManager.tryBeginPlacement(inFlight, player));
        assertFalse(LoungeInstallationManager.tryBeginPlacement(inFlight, player),
                "second placement while the first is in flight must be rejected");
        assertTrue(LoungeInstallationManager.tryBeginPlacement(inFlight, other),
                "the guard is per-player");

        LoungeInstallationManager.endPlacement(inFlight, player);
        assertTrue(LoungeInstallationManager.tryBeginPlacement(inFlight, player),
                "placement is allowed again after completion (success or failure)");

        LoungeInstallationManager.endPlacement(inFlight, player);
        LoungeInstallationManager.endPlacement(inFlight, player);
        assertTrue(inFlight.stream().noneMatch(player::equals));
    }

    @Test
    void placementGuardRejectsNullPlayer() {
        Set<UUID> inFlight = new HashSet<>();
        assertFalse(LoungeInstallationManager.tryBeginPlacement(inFlight, null));
        LoungeInstallationManager.endPlacement(inFlight, null);
        assertTrue(inFlight.isEmpty());
    }

    @Test
    void preConsumedItemReturnsDirectlyOnlyWhenOnlineWithSpace() {
        // Pre-consumed + online + free slot: hand the item straight back.
        assertTrue(LoungeInstallationManager.shouldReturnConsumedPlaceItemToInventory(true, true, true));
        // Pre-consumed but offline: durable entitlement path (item must not vanish).
        assertFalse(LoungeInstallationManager.shouldReturnConsumedPlaceItemToInventory(true, false, true));
        assertFalse(LoungeInstallationManager.shouldReturnConsumedPlaceItemToInventory(true, false, false));
        // Pre-consumed but inventory full: durable entitlement path.
        assertFalse(LoungeInstallationManager.shouldReturnConsumedPlaceItemToInventory(true, true, false));
        // Creative placements consume nothing, so there is nothing to return.
        assertFalse(LoungeInstallationManager.shouldReturnConsumedPlaceItemToInventory(false, true, true));
        assertFalse(LoungeInstallationManager.shouldReturnConsumedPlaceItemToInventory(false, false, false));
    }
}
