package dev.fugu.core.trader;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.fugu.api.trader.TraderStateService;
import dev.fugu.contracts.codec.Sha256;
import dev.fugu.contracts.error.FuguErrorCode;
import dev.fugu.contracts.ids.PlayerId;
import dev.fugu.core.B238ClaimTestSupport;
import dev.fugu.core.FuguCore;
import java.time.Instant;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Test;

/** B-238 TraderStateCore async API: shop-view snapshots and V15 encounter-unlock TX. */
class TraderStateCoreB238Test {
    private static final PlayerId PLAYER = new PlayerId("00000000-0000-0000-0000-0000000000b9");
    private static final Instant NOW = Instant.parse("2026-11-02T00:00:00Z");

    @Test
    void loadShopViewSnapshotAsyncAndIsUnlockedAsync() throws Exception {
        try (FuguCore core = FuguCore.openInMemory()) {
            TraderStateService state = core.traderState();
            assertTrue(state.unlockTrader(PLAYER, "food", NOW));
            state.addReputation(PLAYER, "food", 7, NOW);
            assertTrue(state.tryRecordPurchase(PLAYER, "food", "BREAD", "2026-11-02", 5, NOW));
            assertTrue(state.tryRecordPurchase(PLAYER, "food", "BREAD", "2026-11-02", 5, NOW));
            assertTrue(state.tryReserveGlobalStock("food", "BREAD", "2026-11-02", 10, NOW));

            var snapshot = state.loadShopViewSnapshotAsync(
                            PLAYER, "2026-11-02", Set.of("food", "potion"),
                            Map.of("food", Set.of("BREAD")), 42L, 9L)
                    .get(10, TimeUnit.SECONDS);
            assertTrue(snapshot.isUnlocked("food"));
            assertFalse(snapshot.isUnlocked("potion"));
            assertEquals(7, snapshot.stateOrEmpty("food").reputation());
            assertEquals(2, snapshot.purchasedCount("food", "BREAD"));
            assertEquals(1, snapshot.globalUsedCount("food", "BREAD"));
            assertEquals(42L, snapshot.requestSeq());
            assertEquals(9L, snapshot.catalogGeneration());
            assertTrue(state.isUnlockedAsync(PLAYER, "food").get(10, TimeUnit.SECONDS));
        }
    }

    @Test
    void unlockTraderAsyncNewlyAlreadyReplayAndConflict() throws Exception {
        try (FuguCore core = FuguCore.openInMemory()) {
            var principals = B238ClaimTestSupport.registerPrincipals(core);
            long epoch = B238ClaimTestSupport.joinPlayer(core, PLAYER);
            String npcUuid = UUID.randomUUID().toString();
            core.operationAuthorizationCore().syncNpcAuthority(
                    principals.villager(), new TraderStateService.CoreNpcAuthority("blocks", npcUuid, 7L, true));
            String fingerprint = Sha256.hexOfUtf8("encounter-facts-1");

            var req = new TraderStateService.UnlockTraderRequest(
                    "encounter-1", PLAYER, "blocks", npcUuid, 7L, epoch, fingerprint);
            var first = core.traderState().unlockTraderAsync(req).get(10, TimeUnit.SECONDS);
            assertEquals(FuguErrorCode.OK, first.errorCode());
            assertEquals(TraderStateService.EncounterOutcome.NEWLY_UNLOCKED, first.outcomeOrNull());
            assertTrue(core.traderState().isUnlockedAsync(PLAYER, "blocks").get(10, TimeUnit.SECONDS));

            // Same encounter + same fingerprint replays the FIRST outcome (not ALREADY).
            var replay = core.traderState().unlockTraderAsync(req).get(10, TimeUnit.SECONDS);
            assertEquals(TraderStateService.EncounterOutcome.NEWLY_UNLOCKED, replay.outcomeOrNull());

            // Same encounter, different fingerprint: idempotency conflict, durable row untouched.
            var conflictReq = new TraderStateService.UnlockTraderRequest(
                    "encounter-1", PLAYER, "blocks", npcUuid, 7L, epoch, Sha256.hexOfUtf8("other-facts"));
            var conflict = core.traderState().unlockTraderAsync(conflictReq).get(10, TimeUnit.SECONDS);
            assertEquals(FuguErrorCode.IDEMPOTENCY_CONFLICT, conflict.errorCode());
            assertEquals(null, conflict.outcomeOrNull());

            // A genuinely new encounter after unlock reports ALREADY_UNLOCKED.
            var secondReq = new TraderStateService.UnlockTraderRequest(
                    "encounter-2", PLAYER, "blocks", npcUuid, 7L, epoch, Sha256.hexOfUtf8("encounter-facts-2"));
            var second = core.traderState().unlockTraderAsync(secondReq).get(10, TimeUnit.SECONDS);
            assertEquals(TraderStateService.EncounterOutcome.ALREADY_UNLOCKED, second.outcomeOrNull());

            var found = core.traderState().findEncounterResultAsync("encounter-1", fingerprint).get(10, TimeUnit.SECONDS);
            assertTrue(found.isPresent());
            assertEquals(TraderStateService.EncounterOutcome.NEWLY_UNLOCKED, found.get().outcome());
            assertEquals(7L, found.get().npcRegGen());
            assertEquals(epoch, found.get().connectionEpoch());

            // Fingerprint mismatch / unknown encounter: empty, never inferred from the unlock table.
            assertTrue(core.traderState().findEncounterResultAsync("encounter-1", Sha256.hexOfUtf8("nope"))
                    .get(10, TimeUnit.SECONDS).isEmpty());
            assertTrue(core.traderState().findEncounterResultAsync("encounter-never", fingerprint)
                    .get(10, TimeUnit.SECONDS).isEmpty());
        }
    }

    @Test
    void unlockTraderAsyncRejectsStaleEpochAndStaleNpcDurably() throws Exception {
        try (FuguCore core = FuguCore.openInMemory()) {
            var principals = B238ClaimTestSupport.registerPrincipals(core);
            long epoch = B238ClaimTestSupport.joinPlayer(core, PLAYER);
            String npcUuid = UUID.randomUUID().toString();
            core.operationAuthorizationCore().syncNpcAuthority(
                    principals.villager(), new TraderStateService.CoreNpcAuthority("blocks", npcUuid, 7L, true));
            String fingerprint = Sha256.hexOfUtf8("encounter-facts-stale");

            // Stale connection epoch.
            var staleEpochReq = new TraderStateService.UnlockTraderRequest(
                    "encounter-stale-epoch", PLAYER, "blocks", npcUuid, 7L, epoch + 999L, fingerprint);
            var staleEpoch = core.traderState().unlockTraderAsync(staleEpochReq).get(10, TimeUnit.SECONDS);
            assertEquals(TraderStateService.EncounterOutcome.REJECTED_STALE_PRECONDITION, staleEpoch.outcomeOrNull());
            assertFalse(core.traderState().isUnlockedAsync(PLAYER, "blocks").get(10, TimeUnit.SECONDS));
            var staleFound = core.traderState().findEncounterResultAsync("encounter-stale-epoch", fingerprint)
                    .get(10, TimeUnit.SECONDS);
            assertTrue(staleFound.isPresent());
            assertEquals(TraderStateService.EncounterOutcome.REJECTED_STALE_PRECONDITION, staleFound.get().outcome());

            // Stale NPC registry generation (authority moved on to gen 8).
            core.operationAuthorizationCore().syncNpcAuthority(
                    principals.villager(), new TraderStateService.CoreNpcAuthority("blocks", npcUuid, 8L, true));
            var staleNpcReq = new TraderStateService.UnlockTraderRequest(
                    "encounter-stale-npc", PLAYER, "blocks", npcUuid, 7L, epoch, fingerprint);
            var staleNpc = core.traderState().unlockTraderAsync(staleNpcReq).get(10, TimeUnit.SECONDS);
            assertEquals(TraderStateService.EncounterOutcome.REJECTED_STALE_PRECONDITION, staleNpc.outcomeOrNull());
            assertFalse(core.traderState().isUnlockedAsync(PLAYER, "blocks").get(10, TimeUnit.SECONDS));

            // Unsynced trader at all: fail closed with a durable rejection, no unlock.
            var unsyncedReq = new TraderStateService.UnlockTraderRequest(
                    "encounter-unsynced", PLAYER, "potion", npcUuid, 1L, epoch, fingerprint);
            var unsynced = core.traderState().unlockTraderAsync(unsyncedReq).get(10, TimeUnit.SECONDS);
            assertEquals(TraderStateService.EncounterOutcome.REJECTED_STALE_PRECONDITION, unsynced.outcomeOrNull());
            assertFalse(core.traderState().isUnlockedAsync(PLAYER, "potion").get(10, TimeUnit.SECONDS));
        }
    }

    @Test
    void unlockTraderAsyncPrincipalOverloadRequiresVillagerBridgeOwner() throws Exception {
        try (FuguCore core = FuguCore.openInMemory()) {
            var principals = B238ClaimTestSupport.registerPrincipals(core);
            long epoch = B238ClaimTestSupport.joinPlayer(core, PLAYER);
            String npcUuid = UUID.randomUUID().toString();
            core.operationAuthorizationCore().syncNpcAuthority(
                    principals.villager(), new TraderStateService.CoreNpcAuthority("blocks", npcUuid, 7L, true));
            String fingerprint = Sha256.hexOfUtf8("encounter-facts-principal");

            // Wrong owner (lounge principal): fail closed, no unlock row, no encounter row.
            var wrongOwnerReq = new TraderStateService.UnlockTraderRequest(
                    "encounter-wrong-owner", PLAYER, "blocks", npcUuid, 7L, epoch, fingerprint);
            ExecutionException wrongOwner = assertThrows(ExecutionException.class,
                    () -> core.traderState().unlockTraderAsync(principals.lounge(), wrongOwnerReq)
                            .get(10, TimeUnit.SECONDS));
            assertTrue(wrongOwner.getCause() instanceof SecurityException, String.valueOf(wrongOwner.getCause()));
            assertFalse(core.traderState().isUnlockedAsync(PLAYER, "blocks").get(10, TimeUnit.SECONDS));
            assertTrue(core.traderState().findEncounterResultAsync("encounter-wrong-owner", fingerprint)
                    .get(10, TimeUnit.SECONDS).isEmpty());

            // Null principal: fail closed as well.
            ExecutionException nullPrincipal = assertThrows(ExecutionException.class,
                    () -> core.traderState().unlockTraderAsync(null, wrongOwnerReq)
                            .get(10, TimeUnit.SECONDS));
            assertTrue(nullPrincipal.getCause() instanceof SecurityException,
                    String.valueOf(nullPrincipal.getCause()));

            // The registered FuguVillagerBridge principal commits the unlock.
            var req = new TraderStateService.UnlockTraderRequest(
                    "encounter-owner-ok", PLAYER, "blocks", npcUuid, 7L, epoch, fingerprint);
            var first = core.traderState().unlockTraderAsync(principals.villager(), req).get(10, TimeUnit.SECONDS);
            assertEquals(FuguErrorCode.OK, first.errorCode());
            assertEquals(TraderStateService.EncounterOutcome.NEWLY_UNLOCKED, first.outcomeOrNull());
            assertTrue(core.traderState().isUnlockedAsync(PLAYER, "blocks").get(10, TimeUnit.SECONDS));
        }
    }

    @Test
    void legacyUnlockTraderAsyncFailsClosedWithoutRegisteredVillagerPrincipal() throws Exception {
        try (FuguCore core = FuguCore.openInMemory()) {
            // No principals registered at all: the legacy no-handle signature must not commit.
            var req = new TraderStateService.UnlockTraderRequest(
                    "encounter-no-principal", PLAYER, "blocks", UUID.randomUUID().toString(), 1L, 1L,
                    Sha256.hexOfUtf8("encounter-facts-none"));
            ExecutionException ex = assertThrows(ExecutionException.class,
                    () -> core.traderState().unlockTraderAsync(req).get(10, TimeUnit.SECONDS));
            assertTrue(ex.getCause() instanceof SecurityException, String.valueOf(ex.getCause()));
            assertFalse(core.traderState().isUnlockedAsync(PLAYER, "blocks").get(10, TimeUnit.SECONDS));
        }
    }

    @Test
    void findEncounterResultNeverInfersFromLegacyUnlock() throws Exception {
        try (FuguCore core = FuguCore.openInMemory()) {
            // Legacy synchronous unlock creates no V15 encounter row; lookup must stay empty.
            assertTrue(core.traderState().unlockTrader(PLAYER, "food", NOW));
            assertTrue(core.traderState().findEncounterResultAsync("anything", Sha256.hexOfUtf8("x"))
                    .get(10, TimeUnit.SECONDS).isEmpty());
        }
    }
}
