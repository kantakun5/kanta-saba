package dev.fugu.villager;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.fugu.api.trader.TraderStateService;
import dev.fugu.contracts.ids.PlayerId;
import java.nio.file.Path;
import java.time.Instant;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class TraderUnlockVerifierTest {

    @TempDir Path tempDir;

    static final class FakeState implements TraderStateService {
        enum Mode { OK, CONFLICT_THEN_FOUND, FAIL_NOT_FOUND }

        volatile Mode mode = Mode.OK;
        volatile TraderStateService.EncounterOutcome outcome =
                TraderStateService.EncounterOutcome.NEWLY_UNLOCKED;

        @Override
        public TraderStateService.State get(PlayerId playerId, String traderId) {
            return new TraderStateService.State(0, null, null, null);
        }

        @Override
        public int addReputation(PlayerId playerId, String traderId, int delta, Instant nowUtc) {
            return 0;
        }

        @Override
        public boolean completeDelivery(
                PlayerId playerId, String traderId, String periodId, String orderKey, Instant nowUtc) {
            return false;
        }

        @Override
        public int purchased(PlayerId playerId, String traderId, String itemKey, String periodId) {
            return 0;
        }

        @Override
        public boolean tryRecordPurchase(
                PlayerId playerId,
                String traderId,
                String itemKey,
                String periodId,
                int limit,
                Instant nowUtc) {
            return false;
        }

        @Override
        public void reset(PlayerId playerId, String traderId) {}

        @Override
        public CompletableFuture<TraderStateService.UnlockTraderResult> unlockTraderAsync(
                TraderStateService.UnlockTraderRequest req) {
            return switch (mode) {
                case OK -> CompletableFuture.completedFuture(
                        TraderStateService.UnlockTraderResult.ok(req.encounterId(), outcome));
                case CONFLICT_THEN_FOUND -> CompletableFuture.completedFuture(
                        TraderStateService.UnlockTraderResult.conflict(req.encounterId()));
                case FAIL_NOT_FOUND -> CompletableFuture.failedFuture(
                        new IllegalStateException("core unavailable"));
            };
        }

        @Override
        public CompletableFuture<Optional<TraderStateService.EncounterCoreResult>> findEncounterResultAsync(
                String encounterId, String expectedRequestFingerprintSha256) {
            if (mode == Mode.FAIL_NOT_FOUND) {
                return CompletableFuture.completedFuture(Optional.empty());
            }
            return CompletableFuture.completedFuture(
                    Optional.of(
                            new TraderStateService.EncounterCoreResult(
                                    encounterId,
                                    UUID.randomUUID().toString(),
                                    "blocks",
                                    UUID.randomUUID().toString(),
                                    1L,
                                    42L,
                                    expectedRequestFingerprintSha256,
                                    outcome,
                                    "2026-12-15T00:00:00Z")));
        }
    }

    private record Harness(
            TraderUnlockVerifier verifier, EquipmentOrderStore store, UUID npcUuid, long regGen) {}

    private Harness newHarness(FakeState state) {
        EquipmentOrderStore store = new EquipmentOrderStore(tempDir.resolve("equipment-orders.db"));
        TraderAuthorityStore authority = new TraderAuthorityStore(store, () -> null, () -> null, null);
        UUID npc = UUID.randomUUID();
        var row =
                authority
                        .bind("blocks", npc, "world", 0.0, 64.0, 0.0, "test")
                        .orElseThrow();
        TraderUnlockVerifier verifier = new TraderUnlockVerifier(store, authority, () -> state, null);
        return new Harness(verifier, store, npc, row.regGen());
    }

    private TraderUnlockVerifier.EncounterRequest request(Harness h, UUID player, double distance) {
        return new TraderUnlockVerifier.EncounterRequest(
                player, "blocks", h.npcUuid(), h.regGen(), 42L, "world", 0.0, 64.0, 0.0,
                distance, true, true);
    }

    @Test
    void newlyUnlockedCompletesEncounterRow() {
        var h = newHarness(new FakeState());
        var store = h.store();
        try (store; TraderUnlockVerifier verifier = h.verifier()) {
            var outcome = verifier.verifyAsync(request(h, UUID.randomUUID(), 2.0)).join();
            assertEquals(
                    Optional.of(TraderStateService.EncounterOutcome.NEWLY_UNLOCKED), outcome);
            var rows = h.store().listEncountersByAuditState("COMPLETED");
            assertEquals(1, rows.size());
            assertEquals("NEWLY_UNLOCKED", rows.get(0).unlockOutcomeOrNull());
        }
    }

    @Test
    void responseLossRecoversDurableOutcomeByEncounterId() {
        FakeState state = new FakeState();
        state.mode = FakeState.Mode.CONFLICT_THEN_FOUND;
        state.outcome = TraderStateService.EncounterOutcome.ALREADY_UNLOCKED;
        var h = newHarness(state);
        var store = h.store();
        try (store; TraderUnlockVerifier verifier = h.verifier()) {
            var outcome = verifier.verifyAsync(request(h, UUID.randomUUID(), 1.0)).join();
            assertEquals(
                    Optional.of(TraderStateService.EncounterOutcome.ALREADY_UNLOCKED), outcome);
            assertEquals(1, h.store().listEncountersByAuditState("COMPLETED").size());
        }
    }

    @Test
    void unconfirmedEncounterStaysCoreUnknownWithNullOutcome() {
        FakeState state = new FakeState();
        state.mode = FakeState.Mode.FAIL_NOT_FOUND;
        var h = newHarness(state);
        var store = h.store();
        try (store; TraderUnlockVerifier verifier = h.verifier()) {
            var outcome = verifier.verifyAsync(request(h, UUID.randomUUID(), 1.0)).join();
            assertTrue(outcome.isEmpty());
            var unknown = h.store().listEncountersByAuditState("CORE_UNKNOWN");
            assertEquals(1, unknown.size());
            assertEquals(null, unknown.get(0).unlockOutcomeOrNull());

            // Once Core can answer, recovery completes it from the durable row only.
            state.mode = FakeState.Mode.CONFLICT_THEN_FOUND;
            verifier.recoverPendingAsync().join();
            assertEquals(1, h.store().listEncountersByAuditState("COMPLETED").size());
            assertTrue(h.store().listEncountersByAuditState("CORE_UNKNOWN").isEmpty());
        }
    }

    @Test
    void staleDistanceRejectsWithoutEncounterRow() {
        var h = newHarness(new FakeState());
        var store = h.store();
        try (store; TraderUnlockVerifier verifier = h.verifier()) {
            var outcome = verifier.verifyAsync(request(h, UUID.randomUUID(), 7.5)).join();
            assertEquals(
                    Optional.of(TraderStateService.EncounterOutcome.REJECTED_STALE_PRECONDITION),
                    outcome);
            assertTrue(h.store().listEncountersByAuditState("CORE_PENDING").isEmpty());
            assertTrue(h.store().listEncountersByAuditState("COMPLETED").isEmpty());
        }
    }
}
