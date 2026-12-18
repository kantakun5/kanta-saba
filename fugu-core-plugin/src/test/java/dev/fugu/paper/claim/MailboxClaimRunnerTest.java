package dev.fugu.paper.claim;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.fugu.api.delivery.ClaimAttemptIntent;
import dev.fugu.api.delivery.ClaimProofJournalReader;
import dev.fugu.api.delivery.ClaimReservationToken;
import dev.fugu.api.delivery.DeliveryService;
import dev.fugu.contracts.codec.Sha256;
import dev.fugu.contracts.ids.ClaimAttemptId;
import dev.fugu.contracts.ids.EntitlementId;
import dev.fugu.contracts.state.ClaimStatus;
import dev.fugu.contracts.state.EntitlementStatus;
import dev.fugu.core.migration.MigrationRunner;
import java.nio.file.Path;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.lang.reflect.Field;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class MailboxClaimRunnerTest {
    @TempDir Path temp;

    @Test
    void canFitInStorageHandlesNullEmptyPartialMergeAndUnstackable() {
        // FuguCorePlugin.canFitInStorage null-safety without Paper bootstrap
        assertFalse(invokePluginCanFitNull());

        var diamond1 = new FakeClaimTestSupport.FakeItem("diamond", 1, 64);
        var diamond40 = new FakeClaimTestSupport.FakeItem("diamond", 40, 64);
        var sword = new FakeClaimTestSupport.FakeItem("diamond_sword", 1, 1);

        FakeClaimTestSupport.FakeItem[] oneEmpty = new FakeClaimTestSupport.FakeItem[] {
                new FakeClaimTestSupport.FakeItem("stone", 64, 64), null};
        assertTrue(canFitFake(oneEmpty, diamond40));
        assertTrue(canFitFake(oneEmpty, sword));

        FakeClaimTestSupport.FakeItem[] partialMerge = new FakeClaimTestSupport.FakeItem[] {
                new FakeClaimTestSupport.FakeItem("diamond", 34, 64),
                new FakeClaimTestSupport.FakeItem("diamond", 54, 64)};
        assertTrue(canFitFake(partialMerge, diamond40));
        assertFalse(canFitFake(partialMerge, new FakeClaimTestSupport.FakeItem("diamond", 41, 64)));

        FakeClaimTestSupport.FakeItem[] fullWithSword =
                new FakeClaimTestSupport.FakeItem[] {new FakeClaimTestSupport.FakeItem("diamond_sword", 1, 1)};
        assertFalse(canFitFake(fullWithSword, sword));

        FakeClaimTestSupport.FakeItem[] overstacked = new FakeClaimTestSupport.FakeItem[] {
                new FakeClaimTestSupport.FakeItem("diamond", 80, 64),
                new FakeClaimTestSupport.FakeItem("diamond", 63, 64)};
        assertTrue(canFitFake(overstacked, diamond1));
        assertFalse(canFitFake(overstacked, new FakeClaimTestSupport.FakeItem("diamond", 2, 64)));
    }

    @Test
    void fullInventoryAbortsBeforeReservationAndSucceedsOnceSpaceIsFreed() throws Exception {
        try (var fixture = FakeClaimTestSupport.Fixture.open(temp, FakeClaimTestSupport.PLAYER)) {
            var storage = new FakeClaimTestSupport.FakeItem[] {
                    new FakeClaimTestSupport.FakeItem("stone", 64, 64)};
            var session = new FakeClaimTestSupport.FakeSession(
                    FakeClaimTestSupport.PLAYER, storage, fixture.epoch);
            EntitlementId entId = fixture.grant(session, "full-retry-1", "{\"id\":\"minecraft:diamond\",\"count\":1}");
            List<String> messages = new ArrayList<>();

            var outcome = fixture.runner().claimBatchAsync(session, messages::add).get(15, TimeUnit.SECONDS);
            assertEquals(0, outcome.claimed());
            assertTrue(outcome.inventoryFull());
            assertTrue(messages.stream().anyMatch(m -> m.contains("inventory full")));
            // Crucial invariant: NO reservation attempt was burned and nothing quarantined.
            assertEquals(0, countAttempts(fixture, entId));
            assertEquals(EntitlementStatus.AVAILABLE, fixture.entry(session, entId).status());
            assertEquals(0, session.saveCalls);
            assertTrue(session.receipts.isEmpty());

            storage[0] = null;
            var reclaimed = FakeClaimTestSupport.claimBatchSync(fixture.runner(), session);
            assertEquals(1, reclaimed.claimed());
            assertEquals(1, countAttempts(fixture, entId));
            assertEquals(ClaimStatus.CLAIMED.name(), singleAttemptStatus(fixture, entId));
            assertTrue(fixture.mailbox.listAvailable(FakeClaimTestSupport.PLAYER, fixture.ctx).isEmpty());
            assertEquals("diamond", storage[0].key());
            assertEquals(1, storage[0].amount());
            assertTrue(storage[0].claimAttemptId() != null);
            // Receipt was pruned after proven read-back; journal reached PRUNED with a hash.
            assertTrue(session.receipts.isEmpty());
            String attemptId = storage[0].claimAttemptId();
            var record = fixture.journal.findByAttempt(attemptId).orElseThrow();
            assertEquals(ClaimReceiptJournal.STAGE_PRUNED, record.stage());
            assertTrue(fixture.journal.prunedDatSha256(attemptId).orElseThrow().matches("[0-9a-f]{64}"));
            assertEquals(2L, session.claimGen); // eg=1 (claim) then pruneGen=2 (prune)
        }
    }

    @Test
    void batchStopsAtFullInventoryWithoutBurningRemainingAttempts() throws Exception {
        try (var fixture = FakeClaimTestSupport.Fixture.open(temp, FakeClaimTestSupport.PLAYER)) {
            var storage = new FakeClaimTestSupport.FakeItem[] {
                    new FakeClaimTestSupport.FakeItem("stone", 64, 64), null};
            var session = new FakeClaimTestSupport.FakeSession(
                    FakeClaimTestSupport.PLAYER, storage, fixture.epoch);
            EntitlementId e1 = fixture.grant(session, "batch-1", "{\"id\":\"minecraft:diamond\",\"count\":1}");
            EntitlementId e2 = fixture.grant(session, "batch-2", "{\"id\":\"minecraft:emerald\",\"count\":1}");
            EntitlementId e3 = fixture.grant(session, "batch-3", "{\"id\":\"minecraft:gold_ingot\",\"count\":1}");

            var first = FakeClaimTestSupport.claimBatchSync(fixture.runner(), session);
            assertEquals(1, first.claimed());
            assertTrue(first.inventoryFull());
            assertEquals(ClaimStatus.CLAIMED.name(), singleAttemptStatus(fixture, e1));
            assertEquals(0, countAttempts(fixture, e2));
            assertEquals(0, countAttempts(fixture, e3));

            storage[0] = new FakeClaimTestSupport.FakeItem("stone", 64, 64);
            // storage[1] holds e1's diamond; free both slots for the remaining two.
            storage[0] = null;
            storage[1] = null;
            session.receipts.clear();
            var second = FakeClaimTestSupport.claimBatchSync(fixture.runner(), session);
            assertEquals(2, second.claimed());
            assertEquals(ClaimStatus.CLAIMED.name(), singleAttemptStatus(fixture, e2));
            assertEquals(ClaimStatus.CLAIMED.name(), singleAttemptStatus(fixture, e3));
            assertTrue(fixture.mailbox.listAvailable(FakeClaimTestSupport.PLAYER, fixture.ctx).isEmpty());
        }
    }

    @Test
    void corruptedPayloadIsQuarantinedAndSkippedWhileSubsequentValidItemSucceeds() throws Exception {
        try (var fixture = FakeClaimTestSupport.Fixture.open(temp, FakeClaimTestSupport.PLAYER)) {
            var storage = new FakeClaimTestSupport.FakeItem[] {null};
            var session = new FakeClaimTestSupport.FakeSession(
                    FakeClaimTestSupport.PLAYER, storage, fixture.epoch);
            EntitlementId bad = fixture.grant(session, "corrupt-1", "{\"id\":\"minecraft:diamond\",\"count\":0}");
            EntitlementId good = fixture.grant(session, "valid-after-bad", "{\"id\":\"minecraft:diamond\",\"count\":2}");

            var outcome = FakeClaimTestSupport.claimBatchSync(fixture.runner(), session);
            assertEquals(1, outcome.claimed());
            assertEquals(ClaimStatus.QUARANTINED.name(), singleAttemptStatus(fixture, bad));
            assertEquals(ClaimStatus.CLAIMED.name(), singleAttemptStatus(fixture, good));
            assertEquals(2, storage[0].amount());
        }
    }

    @Test
    void postGrantPlacementFailureQuarantinesWithoutCompensationRestore() throws Exception {
        try (var fixture = FakeClaimTestSupport.Fixture.open(temp, FakeClaimTestSupport.PLAYER)) {
            var storage = new FakeClaimTestSupport.FakeItem[] {
                    new FakeClaimTestSupport.FakeItem("bread", 3, 64), null};
            var session = new FakeClaimTestSupport.FakeSession(
                    FakeClaimTestSupport.PLAYER, storage, fixture.epoch);
            session.failPlaceAfterPartial = true;
            EntitlementId entId = fixture.grant(session, "boom-placement", "{\"id\":\"minecraft:diamond\",\"count\":1}");

            var outcome = FakeClaimTestSupport.claimBatchSync(fixture.runner(), session);
            assertEquals(0, outcome.claimed());
            assertEquals(ClaimStatus.QUARANTINED.name(), singleAttemptStatus(fixture, entId));
            // Evidence is preserved (no restoreAndSave after the start grant): the partially
            // placed stamped stack remains exactly where the failed placement left it.
            assertEquals("bread", storage[0].key());
            assertEquals("diamond", storage[1] == null ? null : storage[1].key());
        }
    }

    @Test
    void disconnectAfterIntentFixationCancelsPreStartAndKeepsEntitlementAvailable() throws Exception {
        try (var fixture = FakeClaimTestSupport.Fixture.open(temp, FakeClaimTestSupport.PLAYER)) {
            var storage = new FakeClaimTestSupport.FakeItem[] {null};
            var session = new FakeClaimTestSupport.FakeSession(
                    FakeClaimTestSupport.PLAYER, storage, fixture.epoch);
            // Active checks: precheck(1) ok, simulate(2) ok, post-fix recheck(3) disconnected.
            session.activeChecksUntilDisconnect = 2;
            EntitlementId entId = fixture.grant(session, "cancel-1", "{\"id\":\"minecraft:diamond\",\"count\":1}");

            var cancelled = FakeClaimTestSupport.claimBatchSync(fixture.runner(), session);
            assertEquals(0, cancelled.claimed());
            assertEquals(0, countAttempts(fixture, entId)); // reservation row physically deleted
            assertEquals(EntitlementStatus.AVAILABLE, fixture.entry(session, entId).status());
            assertEquals("CANCELLED_PRE_START", intentPhase(fixture, singleAttemptIdGuess(fixture, entId)));
            assertEquals(0, session.saveCalls);
            assertTrue(session.receipts.isEmpty());

            // Reconnect: the same entitlement can be claimed cleanly afterwards.
            session.activeChecksUntilDisconnect = -1;
            session.active = true;
            var claimed = FakeClaimTestSupport.claimBatchSync(fixture.runner(), session);
            assertEquals(1, claimed.claimed());
            assertEquals(ClaimStatus.CLAIMED.name(), singleAttemptStatus(fixture, entId));
        }
    }

    @Test
    void resumeStateBCompletesFromFirstGenerationImageWithoutReplacing() throws Exception {
        try (var fixture = FakeClaimTestSupport.Fixture.open(temp, FakeClaimTestSupport.PLAYER)) {
            var storage = new FakeClaimTestSupport.FakeItem[] {null};
            var session = new FakeClaimTestSupport.FakeSession(
                    FakeClaimTestSupport.PLAYER, storage, fixture.epoch);
            EntitlementId entId = fixture.grant(session, "resume-b-1", "{\"id\":\"minecraft:diamond\",\"count\":1}");
            String operationId = session.operationByEntitlement.get(entId.value());

            // Drive the protocol manually up to placement+save, then "crash" (no journal stage).
            var started = fixture.core.delivery().startClaimAsync(new DeliveryService.StartClaimRequest(
                            FakeClaimTestSupport.PLAYER, entId, fixture.ctx,
                            reservation(fixture, session, entId), Set.of(), Set.of(), Set.of()))
                    .get(10, TimeUnit.SECONDS);
            assertEquals(DeliveryService.DeliveryClaimOutcome.STARTED, started.outcome());
            var attemptId = started.attemptIdOrNull();
            ManualIntent manual = manualIntent(fixture, session, entId, operationId, attemptId);
            assertEquals(DeliveryService.DeliveryClaimOutcome.INTENT_FIXED,
                    fixture.core.delivery().recordClaimIntentAsync(new DeliveryService.RecordClaimIntentRequest(
                                    attemptId, started.reservationToken(), manual.intent(), fixture.ctx))
                            .get(10, TimeUnit.SECONDS).outcome());
            assertEquals(DeliveryService.DeliveryClaimOutcome.START_GRANTED,
                    fixture.core.delivery().grantClaimStartAsync(new DeliveryService.GrantClaimStartRequest(
                                    FakeClaimTestSupport.PLAYER, entId, attemptId,
                                    manual.intent().expectedSlotDeltasSha256(),
                                    manual.intent().restoreCheckpointId(),
                                    manual.intent().datasetFingerprintSha256(),
                                    started.reservationToken(), fixture.ctx))
                            .get(10, TimeUnit.SECONDS).outcome());
            assertTrue(session.placeItems(manual.gifts(), attemptId.value()));
            session.writeClaimReceipt(manual.receipt(attemptId.value()), manual.intent().expectedSaveGen());
            session.saveData();

            // Resume through the runner: state B must complete without placing a second item.
            var outcome = FakeClaimTestSupport.claimBatchSync(fixture.runner(), session);
            assertEquals(1, outcome.claimed());
            assertEquals(ClaimStatus.CLAIMED.name(), singleAttemptStatus(fixture, entId));
            assertEquals(1, storage[0].amount());
            assertEquals(attemptId.value(), storage[0].claimAttemptId());
            var record = fixture.journal.findByAttempt(attemptId.value()).orElseThrow();
            assertEquals(ClaimReceiptJournal.STAGE_PRUNED, record.stage());
        }
    }

    @Test
    void resumeWithoutIntentIsStateCQuarantine() throws Exception {
        try (var fixture = FakeClaimTestSupport.Fixture.open(temp, FakeClaimTestSupport.PLAYER)) {
            var storage = new FakeClaimTestSupport.FakeItem[] {null};
            var session = new FakeClaimTestSupport.FakeSession(
                    FakeClaimTestSupport.PLAYER, storage, fixture.epoch);
            EntitlementId entId = fixture.grant(session, "resume-c-1", "{\"id\":\"minecraft:diamond\",\"count\":1}");

            var started = fixture.core.delivery().startClaimAsync(new DeliveryService.StartClaimRequest(
                            FakeClaimTestSupport.PLAYER, entId, fixture.ctx,
                            reservation(fixture, session, entId), Set.of(), Set.of(), Set.of()))
                    .get(10, TimeUnit.SECONDS);
            assertEquals(DeliveryService.DeliveryClaimOutcome.STARTED, started.outcome());

            var outcome = FakeClaimTestSupport.claimBatchSync(fixture.runner(), session);
            assertEquals(0, outcome.claimed());
            assertEquals(ClaimStatus.QUARANTINED.name(), singleAttemptStatus(fixture, entId));
            assertEquals(null, storage[0]);
        }
    }

    @Test
    void unknownLiveReceiptAttemptIsPartialRestoreSuspectedAndBurnsNothing() throws Exception {
        try (var fixture = FakeClaimTestSupport.Fixture.open(temp, FakeClaimTestSupport.PLAYER)) {
            var storage = new FakeClaimTestSupport.FakeItem[] {null};
            var session = new FakeClaimTestSupport.FakeSession(
                    FakeClaimTestSupport.PLAYER, storage, fixture.epoch);
            session.receipts.add(new PlayerdataNbtInspector.ClaimReceipt(
                    "claim-unknown-xyz", "some-entitlement", "some-op", FakeClaimTestSupport.PLAYER.value(),
                    "0".repeat(64), 0L, 1L, 0L, 1L, 1L, "f".repeat(64)));
            EntitlementId entId = fixture.grant(session, "partial-1", "{\"id\":\"minecraft:diamond\",\"count\":1}");

            var outcome = FakeClaimTestSupport.claimBatchSync(fixture.runner(), session);
            assertEquals(0, outcome.claimed());
            assertEquals(0, countAttempts(fixture, entId));
            assertEquals(EntitlementStatus.AVAILABLE, fixture.entry(session, entId).status());
        }
    }

    @Test
    void cancelCasFailureAfterFixationQuarantinesInsteadOfReportingSafeInterruption() throws Exception {
        try (var fixture = FakeClaimTestSupport.Fixture.open(temp, FakeClaimTestSupport.PLAYER)) {
            var storage = new FakeClaimTestSupport.FakeItem[] {null};
            var session = new FakeClaimTestSupport.FakeSession(
                    FakeClaimTestSupport.PLAYER, storage, fixture.epoch);
            // Active checks: precheck(1) ok, simulate(2) ok, post-fix recheck(3) disconnected.
            session.activeChecksUntilDisconnect = 2;
            EntitlementId entId = fixture.grant(session, "cancel-fail-1", "{\"id\":\"minecraft:diamond\",\"count\":1}");
            // At disconnect, a racing grant has already moved the intent past FIXED, so the
            // pre-start cancel CAS (1 row, intent_phase='FIXED') can no longer land.
            session.onDisconnect = () -> fixture.core.engine().submitAndJoin(() -> {
                try (PreparedStatement ps = fixture.core.engine().connection().prepareStatement(
                        "UPDATE claim_attempt_intents SET intent_phase = 'START_GRANTED' WHERE entitlement_id = ?")) {
                    ps.setString(1, entId.value());
                    ps.executeUpdate();
                    return null;
                }
            });

            var outcome = FakeClaimTestSupport.claimBatchSync(fixture.runner(), session);
            assertEquals(0, outcome.claimed());
            // Cancel did not land -> terminal quarantine, never a reported safe interruption.
            assertEquals(ClaimStatus.QUARANTINED.name(), singleAttemptStatus(fixture, entId));
            assertEquals(0, session.saveCalls);
            assertTrue(session.receipts.isEmpty());
        }
    }

    @Test
    void pruneIsDeferredWhenJournalOriginalLineageDiffersFromCurrentAnchor() throws Exception {
        try (var fixture = FakeClaimTestSupport.Fixture.open(temp, FakeClaimTestSupport.PLAYER)) {
            var storage = new FakeClaimTestSupport.FakeItem[] {null};
            var session = new FakeClaimTestSupport.FakeSession(
                    FakeClaimTestSupport.PLAYER, storage, fixture.epoch);
            String attemptId = "claim-lineage-mismatch";
            String savedDatSha = "a".repeat(64);
            var record = new ClaimProofJournalReader.ClaimProofRecord(
                    new ClaimAttemptId(attemptId),
                    new EntitlementId("ent-lineage"),
                    "op-lineage",
                    FakeClaimTestSupport.PLAYER.value(),
                    "0".repeat(64),
                    1L,
                    savedDatSha,
                    ClaimReceiptJournal.STAGE_PROVEN_PENDING_CORE,
                    "cp-stale-generation",
                    "b".repeat(64));
            assertTrue(fixture.journal.stageProvenPendingCore(record));
            assertTrue(fixture.journal.promoteCoreConfirmed(attemptId, savedDatSha));
            session.receipts.add(new PlayerdataNbtInspector.ClaimReceipt(
                    attemptId, "ent-lineage", "op-lineage", FakeClaimTestSupport.PLAYER.value(),
                    "0".repeat(64), 0L, 1L, 0L, 1L, 1L, "f".repeat(64)));
            session.claimGen = 1L;

            int pruned = fixture.runner().pruneConfirmedAsync(session).get(15, TimeUnit.SECONDS);
            // The original belongs to a stale restore generation: the .dat receipt (the only
            // live evidence of that generation) must survive untouched, with no save at all.
            assertEquals(0, pruned);
            assertEquals(1, session.receipts.size());
            assertEquals(0, session.saveCalls);
            assertEquals(
                    ClaimReceiptJournal.STAGE_CORE_CONFIRMED,
                    fixture.journal.findByAttempt(attemptId).orElseThrow().stage());
        }
    }

    @Test
    void awaitFutureWithinClaimIsBoundedByRemainingDeadlineBudget() throws Exception {
        try (var fixture = FakeClaimTestSupport.Fixture.open(temp, FakeClaimTestSupport.PLAYER)) {
            var runner = fixture.runner();
            Field field = MailboxClaimRunner.class.getDeclaredField("activeDeadlineNanos");
            field.setAccessible(true);
            @SuppressWarnings("unchecked")
            ThreadLocal<Long> deadline = (ThreadLocal<Long>) field.get(runner);
            Method awaitFuture =
                    MailboxClaimRunner.class.getDeclaredMethod("awaitFuture", CompletableFuture.class);
            awaitFuture.setAccessible(true);

            // No claim deadline bound: a completed future returns normally.
            assertEquals("ok", awaitFuture.invoke(runner, CompletableFuture.completedFuture("ok")));

            // Exhausted per-entitlement budget: an incomplete future times out immediately
            // (remaining-budget floor), not after a fresh PER_ENTITLEMENT_TIMEOUT_MS.
            deadline.set(System.nanoTime() - TimeUnit.MILLISECONDS.toNanos(1));
            try {
                long startNanos = System.nanoTime();
                InvocationTargetException ex = assertThrows(
                        InvocationTargetException.class,
                        () -> awaitFuture.invoke(runner, new CompletableFuture<>()));
                assertTrue(ex.getCause() instanceof IllegalStateException, String.valueOf(ex.getCause()));
                long elapsedMs = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - startNanos);
                assertTrue(elapsedMs < 5_000L, "awaitFuture blocked " + elapsedMs + "ms on exhausted budget");
            } finally {
                deadline.remove();
            }
        }
    }

    // -------------------------------------------------------------------------------------------------
    // Manual protocol driving (state B setup)
    // -------------------------------------------------------------------------------------------------

    private record ManualIntent(
            ClaimAttemptIntent intent,
            List<FakeClaimTestSupport.FakeItem> gifts) {
        PlayerdataNbtInspector.ClaimReceipt receipt(String attemptValue) {
            return new PlayerdataNbtInspector.ClaimReceipt(
                    attemptValue, intent.entitlementId().value(), intent.operationId(),
                    intent.playerId().value(), intent.payloadSha256(), intent.beforeSaveGen(),
                    intent.expectedSaveGen(), intent.beforeCount(), intent.deltaCount(),
                    intent.minAfterCount(), intent.expectedSlotDeltasSha256());
        }
    }

    private ManualIntent manualIntent(
            FakeClaimTestSupport.Fixture fixture,
            FakeClaimTestSupport.FakeSession session,
            EntitlementId entId,
            String operationId,
            dev.fugu.contracts.ids.ClaimAttemptId attemptId) {
        String payload = "{\"id\":\"minecraft:diamond\",\"count\":1}";
        List<FakeClaimTestSupport.FakeItem> gifts = List.of(new FakeClaimTestSupport.FakeItem("diamond", 1, 64));
        var before = session.snapshotStorage();
        Map<Integer, String> beforeFp = session.slotFingerprints(before);
        var simulated = session.simulatePlacement(session.snapshotStorage(), gifts, attemptId.value());
        Map<Integer, String> afterFp = session.slotFingerprints(simulated);
        String deltas = CanonicalSlotFingerprint.deltasJson(beforeFp, afterFp);
        String checkpoint = fixture.journal.currentRestoreCheckpointId(
                        FakeClaimTestSupport.DEPLOYMENT.value(), MigrationRunner.MAX_SCHEMA_VERSION)
                .orElseThrow();
        String dataset = fixture.journal.currentDatasetFingerprint(
                        FakeClaimTestSupport.DEPLOYMENT.value(), MigrationRunner.MAX_SCHEMA_VERSION)
                .orElseThrow();
        long beforeCount = session.totalItemCount(before);
        var intent = new ClaimAttemptIntent(
                attemptId, entId, FakeClaimTestSupport.PLAYER, operationId,
                Sha256.hexOfUtf8(payload), 0L, 1L, beforeCount, 1L, beforeCount + 1L,
                deltas, CanonicalSlotFingerprint.deltasSha256(deltas), checkpoint, dataset,
                ClaimAttemptIntent.IntentPhase.FIXED);
        return new ManualIntent(intent, gifts);
    }

    private ClaimReservationToken reservation(
            FakeClaimTestSupport.Fixture fixture,
            FakeClaimTestSupport.FakeSession session,
            EntitlementId entId) {
        return fixture.core.operationAuthorizationCore().issueClaimReservationToken(
                fixture.corePrincipal, session.playerId(), entId, fixture.epoch, fixture.ctx);
    }

    private static boolean canFitFake(FakeClaimTestSupport.FakeItem[] storage, FakeClaimTestSupport.FakeItem gift) {
        return ClaimStorageFit.canFit(
                storage, gift,
                slot -> slot == null || slot.amount() <= 0 || "air".equals(slot.key()),
                (a, b) -> a.key().equals(b.key()),
                FakeClaimTestSupport.FakeItem::amount,
                FakeClaimTestSupport.FakeItem::maxStack);
    }

    private static boolean invokePluginCanFitNull() {
        return dev.fugu.paper.FuguCorePlugin.canFitInStorage(null, null);
    }

    private static int countAttempts(FakeClaimTestSupport.Fixture fixture, EntitlementId entId) {
        return fixture.core.engine().submitAndJoin(() -> {
            try (PreparedStatement ps = fixture.core.engine().connection().prepareStatement(
                    "SELECT COUNT(*) FROM claim_attempts WHERE entitlement_id = ?")) {
                ps.setString(1, entId.value());
                try (ResultSet rs = ps.executeQuery()) {
                    return rs.next() ? rs.getInt(1) : -1;
                }
            }
        });
    }

    private static String singleAttemptStatus(FakeClaimTestSupport.Fixture fixture, EntitlementId entId) {
        return fixture.core.engine().submitAndJoin(() -> {
            try (PreparedStatement ps = fixture.core.engine().connection().prepareStatement(
                    "SELECT status FROM claim_attempts WHERE entitlement_id = ?")) {
                ps.setString(1, entId.value());
                try (ResultSet rs = ps.executeQuery()) {
                    return rs.next() ? rs.getString(1) : null;
                }
            }
        });
    }

    private static String singleAttemptIdGuess(FakeClaimTestSupport.Fixture fixture, EntitlementId entId) {
        return fixture.core.engine().submitAndJoin(() -> {
            try (PreparedStatement ps = fixture.core.engine().connection().prepareStatement(
                    "SELECT claim_attempt_id FROM claim_attempt_intents WHERE entitlement_id = ?")) {
                ps.setString(1, entId.value());
                try (ResultSet rs = ps.executeQuery()) {
                    return rs.next() ? rs.getString(1) : null;
                }
            }
        });
    }

    private static String intentPhase(FakeClaimTestSupport.Fixture fixture, String attemptId) {
        if (attemptId == null) {
            return null;
        }
        return fixture.core.engine().submitAndJoin(() -> {
            try (PreparedStatement ps = fixture.core.engine().connection().prepareStatement(
                    "SELECT intent_phase FROM claim_attempt_intents WHERE claim_attempt_id = ?")) {
                ps.setString(1, attemptId);
                try (ResultSet rs = ps.executeQuery()) {
                    return rs.next() ? rs.getString(1) : null;
                }
            }
        });
    }
}
