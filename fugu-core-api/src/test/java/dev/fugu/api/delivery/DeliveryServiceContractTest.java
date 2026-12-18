package dev.fugu.api.delivery;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.fugu.contracts.control.ControlContext;
import dev.fugu.contracts.error.FuguErrorCode;
import dev.fugu.contracts.ids.ClaimAttemptId;
import dev.fugu.contracts.ids.DeploymentId;
import dev.fugu.contracts.ids.EntitlementId;
import dev.fugu.contracts.ids.PlayerId;
import java.util.Set;
import java.util.UUID;
import org.junit.jupiter.api.Test;

/**
 * Pins the B-238 six-step async delivery contract (design §3.4): legacy sync paths are closed at
 * the API default level, pre-B-238 request constructions keep compiling through secondary
 * constructors, intent arithmetic is enforced, and snapshot readers fail closed by default.
 */
@SuppressWarnings("deprecation")
class DeliveryServiceContractTest {

    private static final PlayerId PLAYER = new PlayerId("11111111-2222-3333-4444-555555555555");
    private static final EntitlementId ENT = new EntitlementId("ent-1");
    private static final ClaimAttemptId ATTEMPT = new ClaimAttemptId("attempt-1");
    private static final ControlContext CTX = new ControlContext(new DeploymentId("dep-1"), 1L);

    private static ClaimReservationToken token() {
        return new ClaimReservationToken("tok-1", PLAYER, ENT, 42L, 1L, 60_000L, "seal");
    }

    @Test
    void legacySyncPathsAreClosedByDefault() {
        DeliveryService service = new DeliveryService() {};
        assertThrows(
                UnsupportedOperationException.class,
                () -> service.startClaim(new DeliveryService.StartClaimRequest(PLAYER, ENT, CTX)));
        assertThrows(
                UnsupportedOperationException.class,
                () -> service.completeClaim(
                        new DeliveryService.CompleteClaimRequest(PLAYER, ENT, ATTEMPT, CTX, true, true)));
        assertThrows(
                UnsupportedOperationException.class,
                () -> service.claim(new DeliveryService.ClaimRequest(PLAYER, ENT, CTX, true, true)));
    }

    @Test
    void asyncDefaultsAllThrowUnsupported() {
        DeliveryService service = new DeliveryService() {};
        assertThrows(
                UnsupportedOperationException.class,
                () -> service.startClaimAsync(new DeliveryService.StartClaimRequest(PLAYER, ENT, CTX)));
        assertThrows(
                UnsupportedOperationException.class,
                () -> service.recordClaimIntentAsync(
                        new DeliveryService.RecordClaimIntentRequest(ATTEMPT, token(), intent(), CTX)));
        assertThrows(
                UnsupportedOperationException.class,
                () -> service.grantClaimStartAsync(grantRequest()));
        assertThrows(
                UnsupportedOperationException.class,
                () -> service.cancelUnstartedAttemptAsync(cancelRequest()));
        assertThrows(
                UnsupportedOperationException.class,
                () -> service.completeClaimAsync(
                        new DeliveryService.CompleteClaimRequest(PLAYER, ENT, ATTEMPT, CTX, proofToken())));
        assertThrows(
                UnsupportedOperationException.class,
                () -> service.quarantineClaimAsync(
                        new DeliveryService.QuarantineClaimRequest(
                                PLAYER, ENT, ATTEMPT, "STATE_C", token(), CTX)));
    }

    @Test
    void startClaimRequestKeepsLegacyThreeArgShape() {
        DeliveryService.StartClaimRequest legacy = new DeliveryService.StartClaimRequest(PLAYER, ENT, CTX);
        assertEquals(Set.of(), legacy.liveReceiptEntitlementIds());
        assertEquals(Set.of(), legacy.liveReceiptAttemptIds());
        assertEquals(Set.of(), legacy.liveInventoryClaimAttemptIds());
        assertEquals(null, legacy.reservationToken());

        var live = new java.util.HashSet<>(Set.of("attempt-x"));
        DeliveryService.StartClaimRequest async =
                new DeliveryService.StartClaimRequest(PLAYER, ENT, CTX, token(), Set.of("ent-9"), live, Set.of());
        live.clear();
        assertEquals(Set.of("attempt-x"), async.liveReceiptAttemptIds());
    }

    @Test
    void completeClaimRequestKeepsLegacySixArgAccessorsAndDesignFiveArgForm() {
        DeliveryService.CompleteClaimRequest legacy =
                new DeliveryService.CompleteClaimRequest(PLAYER, ENT, ATTEMPT, CTX, true, false);
        assertTrue(legacy.inventoryAccepted());
        assertFalse(legacy.playerdataSaveObserved());
        assertEquals(null, legacy.claimProofToken());

        DeliveryService.CompleteClaimRequest async =
                new DeliveryService.CompleteClaimRequest(PLAYER, ENT, ATTEMPT, CTX, proofToken());
        assertEquals(proofToken(), async.claimProofToken());
        assertFalse(async.inventoryAccepted());
    }

    @Test
    void intentEnforcesGenerationAndCountArithmetic() {
        ClaimAttemptIntent intent = intent();
        assertEquals(ClaimAttemptIntent.IntentPhase.FIXED, intent.intentPhase());
        assertEquals(
                ClaimAttemptIntent.IntentPhase.START_GRANTED,
                intent.withPhase(ClaimAttemptIntent.IntentPhase.START_GRANTED).intentPhase());
        assertThrows(
                IllegalArgumentException.class,
                () -> new ClaimAttemptIntent(
                        ATTEMPT, ENT, PLAYER, "op-1", "a".repeat(64), 5L, 7L, 3L, 1L, 4L,
                        "[]", "b".repeat(64), "cp-1", "d".repeat(64), ClaimAttemptIntent.IntentPhase.FIXED));
        assertThrows(
                IllegalArgumentException.class,
                () -> new ClaimAttemptIntent(
                        ATTEMPT, ENT, PLAYER, "op-1", "a".repeat(64), 5L, 6L, 3L, 1L, 9L,
                        "[]", "b".repeat(64), "cp-1", "d".repeat(64), ClaimAttemptIntent.IntentPhase.FIXED));
    }

    @Test
    void startClaimResultFactoriesSeparateStartedResumedAndRejected() {
        DeliveryService.StartClaimResult started =
                DeliveryService.StartClaimResult.started(ATTEMPT, token());
        assertEquals(DeliveryService.DeliveryClaimOutcome.STARTED, started.outcome());
        assertFalse(started.resumedExisting());

        DeliveryService.StartClaimResult resumed =
                DeliveryService.StartClaimResult.resumed(ATTEMPT, intent(), token());
        assertTrue(resumed.resumedExisting());
        assertEquals(intent(), resumed.existingIntentOrNull());

        DeliveryService.StartClaimResult rejected = DeliveryService.StartClaimResult.rejected(
                DeliveryService.DeliveryClaimOutcome.PARTIAL_RESTORE_SUSPECTED, null);
        assertEquals(null, rejected.attemptIdOrNull());
        assertThrows(
                IllegalArgumentException.class,
                () -> DeliveryService.StartClaimResult.rejected(
                        DeliveryService.DeliveryClaimOutcome.STARTED, null));
    }

    @Test
    void reservationTokenBindsAndExpires() {
        ClaimReservationToken token = token();
        assertTrue(token.binds(PLAYER, ENT));
        assertFalse(token.isExpiredAt(60_000L));
        assertTrue(token.isExpiredAt(60_001L));
    }

    @Test
    void snapshotReaderDefaultsFailClosedAndRecordsNormalize() {
        PlayerdataSnapshotReader reader = new PlayerdataSnapshotReader() {};
        assertThrows(
                UnsupportedOperationException.class,
                () -> reader.readAuthoritativeSnapshotAsync(UUID.randomUUID()));

        PlayerdataSnapshotReader.PlayerdataSnapshot snapshot = new PlayerdataSnapshotReader.PlayerdataSnapshot(
                PlayerdataSnapshotReader.ReadStatus.READABLE, PLAYER.value(), "a".repeat(64),
                6L, 3L, java.util.Map.of(5, "fp-5"), Set.of("attempt-1"), java.util.Map.of("5|fugu:claim_attempt_id", "attempt-1"));
        assertTrue(snapshot.isReadable());
        assertEquals("fp-5", snapshot.slotFingerprintOrNull(5));
        assertEquals("attempt-1", snapshot.stringPdcOrNull(5, "fugu:claim_attempt_id"));
        assertThrows(
                UnsupportedOperationException.class,
                () -> snapshot.slotFingerprintsBySlot().put(6, "x"));
        assertEquals(
                PlayerdataSnapshotReader.ReadStatus.AMBIGUOUS_OR_UNREADABLE,
                PlayerdataSnapshotReader.PlayerdataSnapshot.unreadable(UUID.randomUUID()).status());
    }

    @Test
    void journalReaderDatasetFingerprintMatchesDesignFormula() {
        String expected =
                dev.fugu.contracts.codec.Sha256.hexOfUtf8("dep-1|3|2|cp-1|15");
        assertEquals(
                expected,
                ClaimProofJournalReader.datasetFingerprintSha256("dep-1", 3L, 2L, "cp-1", 15));
        ClaimProofJournalReader reader = new ClaimProofJournalReader() {};
        assertThrows(
                UnsupportedOperationException.class,
                () -> reader.verifyRestoreLedgerForClaim("dep-1", 15, 10L));
        assertThrows(
                UnsupportedOperationException.class, () -> reader.lookupProofAsync(ATTEMPT));
    }

    @Test
    void claimResultFactoriesUnchanged() {
        DeliveryService.ClaimResult ok = DeliveryService.ClaimResult.error(FuguErrorCode.VALIDATION_FAILED);
        assertEquals(FuguErrorCode.VALIDATION_FAILED, ok.errorCode());
        assertTrue(ok.claimAttemptId().isEmpty());
    }

    private static ClaimAttemptIntent intent() {
        return new ClaimAttemptIntent(
                ATTEMPT, ENT, PLAYER, "op-1", "a".repeat(64), 5L, 6L, 3L, 1L, 4L,
                "[]", "b".repeat(64), "cp-1", "d".repeat(64), ClaimAttemptIntent.IntentPhase.FIXED);
    }

    private static DeliveryService.GrantClaimStartRequest grantRequest() {
        return new DeliveryService.GrantClaimStartRequest(
                PLAYER, ENT, ATTEMPT, "b".repeat(64), "cp-1", "d".repeat(64), token(), CTX);
    }

    private static DeliveryService.CancelUnstartedAttemptRequest cancelRequest() {
        return new DeliveryService.CancelUnstartedAttemptRequest(
                PLAYER, ENT, ATTEMPT, "b".repeat(64), "cp-1", "d".repeat(64), token(), CTX);
    }

    private static ClaimProofToken proofToken() {
        return new ClaimProofToken(
                PLAYER.value(), ENT, ATTEMPT, "op-1", "a".repeat(64), 6L, "e".repeat(64),
                "cp-1", "d".repeat(64), 120_000L, "seal");
    }
}
