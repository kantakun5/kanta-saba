package dev.fugu.rewards;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.fugu.api.delivery.ClaimAttemptIntent;
import dev.fugu.api.delivery.ClaimProofToken;
import dev.fugu.api.delivery.ClaimReservationToken;
import dev.fugu.api.delivery.DeliveryService;
import dev.fugu.api.entitlement.EntitlementService;
import dev.fugu.api.operation.OperationAuthorizationService;
import dev.fugu.api.operation.PrincipalHandle;
import dev.fugu.contracts.control.ControlContext;
import dev.fugu.contracts.error.FuguErrorCode;
import dev.fugu.contracts.ids.ClaimAttemptId;
import dev.fugu.contracts.ids.DeploymentId;
import dev.fugu.contracts.ids.EntitlementId;
import dev.fugu.contracts.ids.PlayerId;
import dev.fugu.contracts.state.ClaimStatus;
import dev.fugu.contracts.state.EntitlementStatus;
import java.util.List;
import java.util.Optional;
import java.util.OptionalLong;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.Test;

/**
 * B-238 boundary unification: the orchestrator must delegate only through the async six-step
 * protocol bound by reservation/proof tokens, fail closed on token-binding mismatches without
 * touching Core, and never invoke any legacy synchronous delivery path.
 */
class MailboxClaimOrchestratorTest {
    private static final PlayerId PLAYER = new PlayerId("p1");
    private static final EntitlementId ENTITLEMENT = new EntitlementId("ent-1");
    private static final ClaimAttemptId ATTEMPT = new ClaimAttemptId("att-1");
    private static final ControlContext CTX = new ControlContext(new DeploymentId("dep"), 1L);
    private static final String OPERATION_ID = "op-1";
    private static final String PAYLOAD_SHA = "a".repeat(64);
    private static final String SLOT_SHA = "b".repeat(64);
    private static final String DATASET_SHA = "c".repeat(64);
    private static final String CHECKPOINT = "cp-1";

    private static ClaimReservationToken reservationToken(PlayerId player, EntitlementId entitlement) {
        return new ClaimReservationToken("tok-1", player, entitlement, 7L, 3L, 9_999_999_999L, "seal");
    }

    private static ClaimAttemptIntent intent(ClaimAttemptIntent.IntentPhase phase) {
        return new ClaimAttemptIntent(
                ATTEMPT,
                ENTITLEMENT,
                PLAYER,
                OPERATION_ID,
                PAYLOAD_SHA,
                5L,
                6L,
                3L,
                1L,
                4L,
                "[]",
                SLOT_SHA,
                CHECKPOINT,
                DATASET_SHA,
                phase);
    }

    private static ClaimProofToken proofToken(ClaimAttemptId attempt) {
        return new ClaimProofToken(
                PLAYER.value(),
                ENTITLEMENT,
                attempt,
                OPERATION_ID,
                PAYLOAD_SHA,
                6L,
                "d".repeat(64),
                CHECKPOINT,
                DATASET_SHA,
                9_999_999_999L,
                "proof-seal");
    }

    private static EntitlementService entitlementService(FuguErrorCode code, List<EntitlementService.MailboxEntry> entries) {
        return request -> new EntitlementService.MailboxResult(code, entries);
    }

    /** Fake Core delivery boundary: records async calls; any synchronous call is a test failure. */
    private static final class FakeDelivery implements DeliveryService {
        final AtomicInteger syncCalls = new AtomicInteger();
        final AtomicReference<Object> lastStart = new AtomicReference<>();
        final AtomicReference<Object> lastIntent = new AtomicReference<>();
        final AtomicReference<Object> lastGrant = new AtomicReference<>();
        final AtomicReference<Object> lastCancel = new AtomicReference<>();
        final AtomicReference<Object> lastComplete = new AtomicReference<>();
        final AtomicReference<Object> lastQuarantine = new AtomicReference<>();

        @Deprecated
        @Override
        public ClaimResult startClaim(StartClaimRequest request) {
            syncCalls.incrementAndGet();
            throw new AssertionError("legacy synchronous start must never be called");
        }

        @Deprecated
        @Override
        public ClaimResult completeClaim(CompleteClaimRequest request) {
            syncCalls.incrementAndGet();
            throw new AssertionError("legacy synchronous complete must never be called");
        }

        @Deprecated
        @Override
        public ClaimResult claim(ClaimRequest request) {
            syncCalls.incrementAndGet();
            throw new AssertionError("legacy synchronous claim must never be called");
        }

        @Override
        public CompletableFuture<StartClaimResult> startClaimAsync(StartClaimRequest request) {
            lastStart.set(request);
            return CompletableFuture.completedFuture(StartClaimResult.started(ATTEMPT, request.reservationToken()));
        }

        @Override
        public CompletableFuture<ClaimIntentResult> recordClaimIntentAsync(RecordClaimIntentRequest request) {
            lastIntent.set(request);
            return CompletableFuture.completedFuture(ClaimIntentResult.fixed());
        }

        @Override
        public CompletableFuture<ClaimStartGrantResult> grantClaimStartAsync(GrantClaimStartRequest request) {
            lastGrant.set(request);
            return CompletableFuture.completedFuture(ClaimStartGrantResult.granted());
        }

        @Override
        public CompletableFuture<CancelAttemptResult> cancelUnstartedAttemptAsync(
                CancelUnstartedAttemptRequest request) {
            lastCancel.set(request);
            return CompletableFuture.completedFuture(CancelAttemptResult.cancelled());
        }

        @Override
        public CompletableFuture<ClaimResult> completeClaimAsync(CompleteClaimRequest request) {
            lastComplete.set(request);
            return CompletableFuture.completedFuture(
                    ClaimResult.ok(ATTEMPT, ClaimStatus.CLAIMED, EntitlementStatus.FULFILLED));
        }

        @Override
        public CompletableFuture<ClaimResult> quarantineClaimAsync(QuarantineClaimRequest request) {
            lastQuarantine.set(request);
            return CompletableFuture.completedFuture(
                    ClaimResult.ok(ATTEMPT, ClaimStatus.QUARANTINED, EntitlementStatus.AVAILABLE));
        }

        void assertNoSyncCalls() {
            assertEquals(0, syncCalls.get(), "legacy synchronous DeliveryService path must stay closed");
        }
    }

    private static MailboxClaimOrchestrator orchestrator(FakeDelivery delivery) {
        return new MailboxClaimOrchestrator(entitlementService(FuguErrorCode.OK, List.of()), delivery);
    }

    @Test
    void listAvailableAndAvailableCountKeepExistingSemantics() {
        var available = new EntitlementService.MailboxEntry(ENTITLEMENT, EntitlementStatus.AVAILABLE, "item", "{}");
        var fulfilled =
                new EntitlementService.MailboxEntry(new EntitlementId("ent-2"), EntitlementStatus.FULFILLED, "item", "{}");
        var ok = new MailboxClaimOrchestrator(
                entitlementService(FuguErrorCode.OK, List.of(available, fulfilled)), new FakeDelivery());
        assertEquals(List.of(available), ok.listAvailable(PLAYER, CTX));
        assertEquals(1, ok.availableCount(PLAYER, CTX).orElseThrow());

        var failing = new MailboxClaimOrchestrator(
                entitlementService(FuguErrorCode.INTERNAL, List.of()), new FakeDelivery());
        assertTrue(failing.listAvailable(PLAYER, CTX).isEmpty());
        assertTrue(failing.availableCount(PLAYER, CTX).isEmpty(), "lookup failure must stay unknown, not zero");
    }

    @Test
    @SuppressWarnings("deprecation")
    void claimOneIsClosedAndNeverTouchesSynchronousDelivery() {
        FakeDelivery delivery = new FakeDelivery();
        MailboxClaimOrchestrator orchestrator = orchestrator(delivery);

        assertThrows(
                UnsupportedOperationException.class,
                () -> orchestrator.claimOne(PLAYER, ENTITLEMENT, CTX, true, true));
        delivery.assertNoSyncCalls();
    }

    @Test
    void startClaimAsyncDelegatesWithReservationTokenAndLiveSets() throws Exception {
        FakeDelivery delivery = new FakeDelivery();
        MailboxClaimOrchestrator orchestrator = orchestrator(delivery);
        ClaimReservationToken token = reservationToken(PLAYER, ENTITLEMENT);

        DeliveryService.StartClaimResult result = orchestrator
                .startClaimAsync(PLAYER, ENTITLEMENT, CTX, token, Set.of("ent-live"), Set.of("att-live"), Set.of("att-inv"))
                .get(5, TimeUnit.SECONDS);

        assertEquals(DeliveryService.DeliveryClaimOutcome.STARTED, result.outcome());
        assertEquals(ATTEMPT, result.attemptIdOrNull());
        var captured = (DeliveryService.StartClaimRequest) delivery.lastStart.get();
        assertSame(token, captured.reservationToken());
        assertEquals(Set.of("ent-live"), captured.liveReceiptEntitlementIds());
        assertEquals(Set.of("att-live"), captured.liveReceiptAttemptIds());
        assertEquals(Set.of("att-inv"), captured.liveInventoryClaimAttemptIds());
        delivery.assertNoSyncCalls();
    }

    @Test
    void startClaimAsyncRejectsMismatchedOrMissingTokenWithoutCallingCore() throws Exception {
        FakeDelivery delivery = new FakeDelivery();
        MailboxClaimOrchestrator orchestrator = orchestrator(delivery);

        var mismatched = orchestrator
                .startClaimAsync(
                        PLAYER,
                        ENTITLEMENT,
                        CTX,
                        reservationToken(PLAYER, new EntitlementId("ent-other")),
                        Set.of(),
                        Set.of(),
                        Set.of())
                .get(5, TimeUnit.SECONDS);
        assertEquals(DeliveryService.DeliveryClaimOutcome.VALIDATION_FAILED, mismatched.outcome());

        var missing = orchestrator
                .startClaimAsync(new DeliveryService.StartClaimRequest(PLAYER, ENTITLEMENT, CTX))
                .get(5, TimeUnit.SECONDS);
        assertEquals(DeliveryService.DeliveryClaimOutcome.VALIDATION_FAILED, missing.outcome());

        assertEquals(null, delivery.lastStart.get());
        delivery.assertNoSyncCalls();
    }

    @Test
    void recordIntentDelegatesOnlyForBoundFixedIntent() throws Exception {
        FakeDelivery delivery = new FakeDelivery();
        MailboxClaimOrchestrator orchestrator = orchestrator(delivery);
        ClaimReservationToken token = reservationToken(PLAYER, ENTITLEMENT);
        ClaimAttemptIntent intent = intent(ClaimAttemptIntent.IntentPhase.FIXED);

        var fixed = orchestrator.recordClaimIntentAsync(ATTEMPT, token, intent, CTX).get(5, TimeUnit.SECONDS);
        assertEquals(DeliveryService.DeliveryClaimOutcome.INTENT_FIXED, fixed.outcome());
        var captured = (DeliveryService.RecordClaimIntentRequest) delivery.lastIntent.get();
        assertSame(token, captured.reservationToken());
        assertSame(intent, captured.intent());

        // Wrong-phase intent and token/intent mismatch are rejected locally.
        var wrongPhase = orchestrator
                .recordClaimIntentAsync(ATTEMPT, token, intent(ClaimAttemptIntent.IntentPhase.START_GRANTED), CTX)
                .get(5, TimeUnit.SECONDS);
        assertEquals(DeliveryService.DeliveryClaimOutcome.VALIDATION_FAILED, wrongPhase.outcome());
        assertEquals(FuguErrorCode.VALIDATION_FAILED, wrongPhase.errorCode());

        var wrongToken = orchestrator
                .recordClaimIntentAsync(
                        ATTEMPT, reservationToken(new PlayerId("other"), ENTITLEMENT), intent, CTX)
                .get(5, TimeUnit.SECONDS);
        assertEquals(DeliveryService.DeliveryClaimOutcome.VALIDATION_FAILED, wrongToken.outcome());
        assertSame(captured, delivery.lastIntent.get(), "rejected intents must not reach Core");
        delivery.assertNoSyncCalls();
    }

    @Test
    void grantAndCancelDelegateWithBoundTokenAndRejectMismatchLocally() throws Exception {
        FakeDelivery delivery = new FakeDelivery();
        MailboxClaimOrchestrator orchestrator = orchestrator(delivery);
        ClaimReservationToken token = reservationToken(PLAYER, ENTITLEMENT);
        ClaimReservationToken otherToken = reservationToken(PLAYER, new EntitlementId("ent-other"));

        var granted = orchestrator
                .grantClaimStartAsync(PLAYER, ENTITLEMENT, ATTEMPT, SLOT_SHA, CHECKPOINT, DATASET_SHA, token, CTX)
                .get(5, TimeUnit.SECONDS);
        assertEquals(DeliveryService.DeliveryClaimOutcome.START_GRANTED, granted.outcome());
        assertEquals(token, ((DeliveryService.GrantClaimStartRequest) delivery.lastGrant.get()).reservationToken());

        var grantRejected = orchestrator
                .grantClaimStartAsync(PLAYER, ENTITLEMENT, ATTEMPT, SLOT_SHA, CHECKPOINT, DATASET_SHA, otherToken, CTX)
                .get(5, TimeUnit.SECONDS);
        assertEquals(DeliveryService.DeliveryClaimOutcome.VALIDATION_FAILED, grantRejected.outcome());
        assertEquals(FuguErrorCode.VALIDATION_FAILED, grantRejected.errorCode());

        var cancelled = orchestrator
                .cancelUnstartedAttemptAsync(PLAYER, ENTITLEMENT, ATTEMPT, SLOT_SHA, CHECKPOINT, DATASET_SHA, token, CTX)
                .get(5, TimeUnit.SECONDS);
        assertEquals(DeliveryService.DeliveryClaimOutcome.CANCELLED_PRE_START, cancelled.outcome());
        assertEquals(token, ((DeliveryService.CancelUnstartedAttemptRequest) delivery.lastCancel.get()).reservationToken());

        var cancelRejected = orchestrator
                .cancelUnstartedAttemptAsync(
                        PLAYER, ENTITLEMENT, ATTEMPT, SLOT_SHA, CHECKPOINT, DATASET_SHA, otherToken, CTX)
                .get(5, TimeUnit.SECONDS);
        assertEquals(DeliveryService.DeliveryClaimOutcome.VALIDATION_FAILED, cancelRejected.outcome());
        delivery.assertNoSyncCalls();
    }

    @Test
    void completeDelegatesOnlyWithBoundProofToken() throws Exception {
        FakeDelivery delivery = new FakeDelivery();
        MailboxClaimOrchestrator orchestrator = orchestrator(delivery);
        ClaimProofToken proof = proofToken(ATTEMPT);

        var completed = orchestrator
                .completeClaimAsync(PLAYER, ENTITLEMENT, ATTEMPT, CTX, proof)
                .get(5, TimeUnit.SECONDS);
        assertEquals(ClaimStatus.CLAIMED, completed.claimStatus().orElseThrow());
        var captured = (DeliveryService.CompleteClaimRequest) delivery.lastComplete.get();
        assertSame(proof, captured.claimProofToken());
        assertFalse(captured.inventoryAccepted());
        assertFalse(captured.playerdataSaveObserved());

        var wrongAttempt = orchestrator
                .completeClaimAsync(PLAYER, ENTITLEMENT, ATTEMPT, CTX, proofToken(new ClaimAttemptId("att-other")))
                .get(5, TimeUnit.SECONDS);
        assertEquals(FuguErrorCode.VALIDATION_FAILED, wrongAttempt.errorCode());
        assertSame(captured, delivery.lastComplete.get(), "unbound proof token must not reach Core");

        // Legacy token-less request form must also fail closed at this boundary.
        var tokenLess = orchestrator
                .completeClaimAsync(
                        new DeliveryService.CompleteClaimRequest(PLAYER, ENTITLEMENT, ATTEMPT, CTX, true, true))
                .get(5, TimeUnit.SECONDS);
        assertEquals(FuguErrorCode.VALIDATION_FAILED, tokenLess.errorCode());
        assertSame(captured, delivery.lastComplete.get());
        delivery.assertNoSyncCalls();
    }

    @Test
    void quarantineDelegatesWithBoundTokenAndRejectsMismatchOrBlankReasonLocally() throws Exception {
        FakeDelivery delivery = new FakeDelivery();
        MailboxClaimOrchestrator orchestrator = orchestrator(delivery);
        ClaimReservationToken token = reservationToken(PLAYER, ENTITLEMENT);

        var quarantined = orchestrator
                .quarantineClaimAsync(PLAYER, ENTITLEMENT, ATTEMPT, "STATE_C", token, CTX)
                .get(5, TimeUnit.SECONDS);
        assertEquals(ClaimStatus.QUARANTINED, quarantined.claimStatus().orElseThrow());
        var captured = (DeliveryService.QuarantineClaimRequest) delivery.lastQuarantine.get();
        assertEquals("STATE_C", captured.reasonCode());
        assertSame(token, captured.reservationToken());

        var mismatched = orchestrator
                .quarantineClaimAsync(
                        PLAYER,
                        ENTITLEMENT,
                        ATTEMPT,
                        "STATE_C",
                        reservationToken(new PlayerId("other"), ENTITLEMENT),
                        CTX)
                .get(5, TimeUnit.SECONDS);
        assertEquals(FuguErrorCode.VALIDATION_FAILED, mismatched.errorCode());

        var blankReason = orchestrator
                .quarantineClaimAsync(PLAYER, ENTITLEMENT, ATTEMPT, " ", token, CTX)
                .get(5, TimeUnit.SECONDS);
        assertEquals(FuguErrorCode.VALIDATION_FAILED, blankReason.errorCode());
        assertSame(captured, delivery.lastQuarantine.get());
        delivery.assertNoSyncCalls();
    }

    @Test
    void requestObjectFormsDelegateToTheSameAsyncBoundary() throws Exception {
        FakeDelivery delivery = new FakeDelivery();
        MailboxClaimOrchestrator orchestrator = orchestrator(delivery);
        ClaimReservationToken token = reservationToken(PLAYER, ENTITLEMENT);
        ClaimProofToken proof = proofToken(ATTEMPT);

        assertEquals(
                DeliveryService.DeliveryClaimOutcome.STARTED,
                orchestrator
                        .startClaimAsync(
                                new DeliveryService.StartClaimRequest(
                                        PLAYER, ENTITLEMENT, CTX, token, Set.of(), Set.of(), Set.of()))
                        .get(5, TimeUnit.SECONDS)
                        .outcome());
        assertEquals(
                DeliveryService.DeliveryClaimOutcome.INTENT_FIXED,
                orchestrator
                        .recordClaimIntentAsync(
                                new DeliveryService.RecordClaimIntentRequest(
                                        ATTEMPT, token, intent(ClaimAttemptIntent.IntentPhase.FIXED), CTX))
                        .get(5, TimeUnit.SECONDS)
                        .outcome());
        assertEquals(
                DeliveryService.DeliveryClaimOutcome.START_GRANTED,
                orchestrator
                        .grantClaimStartAsync(
                                new DeliveryService.GrantClaimStartRequest(
                                        PLAYER, ENTITLEMENT, ATTEMPT, SLOT_SHA, CHECKPOINT, DATASET_SHA, token, CTX))
                        .get(5, TimeUnit.SECONDS)
                        .outcome());
        assertEquals(
                DeliveryService.DeliveryClaimOutcome.CANCELLED_PRE_START,
                orchestrator
                        .cancelUnstartedAttemptAsync(
                                new DeliveryService.CancelUnstartedAttemptRequest(
                                        PLAYER, ENTITLEMENT, ATTEMPT, SLOT_SHA, CHECKPOINT, DATASET_SHA, token, CTX))
                        .get(5, TimeUnit.SECONDS)
                        .outcome());
        assertEquals(
                ClaimStatus.CLAIMED,
                orchestrator
                        .completeClaimAsync(
                                new DeliveryService.CompleteClaimRequest(PLAYER, ENTITLEMENT, ATTEMPT, CTX, proof))
                        .get(5, TimeUnit.SECONDS)
                        .claimStatus()
                        .orElseThrow());
        assertEquals(
                ClaimStatus.QUARANTINED,
                orchestrator
                        .quarantineClaimAsync(
                                new DeliveryService.QuarantineClaimRequest(
                                        PLAYER, ENTITLEMENT, ATTEMPT, "STATE_C", token, CTX))
                        .get(5, TimeUnit.SECONDS)
                        .claimStatus()
                        .orElseThrow());
        assertTrue(delivery.lastStart.get() != null && delivery.lastIntent.get() != null);
        assertTrue(delivery.lastGrant.get() != null && delivery.lastCancel.get() != null);
        assertTrue(delivery.lastComplete.get() != null && delivery.lastQuarantine.get() != null);
        delivery.assertNoSyncCalls();
    }

    @Test
    void claimStatusHelperIsPreserved() {
        MailboxClaimOrchestrator orchestrator = orchestrator(new FakeDelivery());
        var claimed = DeliveryService.ClaimResult.ok(ATTEMPT, ClaimStatus.CLAIMED, EntitlementStatus.FULFILLED);
        var error = DeliveryService.ClaimResult.error(FuguErrorCode.VALIDATION_FAILED);
        assertEquals(Optional.of(ClaimStatus.CLAIMED), orchestrator.claimStatus(claimed));
        assertEquals(Optional.empty(), orchestrator.claimStatus(error));
    }

    @Test
    void tokenIssuanceDelegatesToAuthorizationServiceAndFailsClosedWhenAbsent() {
        FakeDelivery delivery = new FakeDelivery();
        PrincipalHandle principal = new PrincipalHandle() {};
        ClaimReservationToken issued = reservationToken(PLAYER, ENTITLEMENT);
        ClaimProofToken proof = proofToken(ATTEMPT);
        AtomicReference<Object[]> capturedReservation = new AtomicReference<>();
        AtomicReference<ClaimProofToken.ProofRequest> capturedProof = new AtomicReference<>();
        OperationAuthorizationService auth =
                new OperationAuthorizationService() {
                    @Override
                    public OptionalLong currentConnectionEpoch(UUID playerId) {
                        return OptionalLong.of(7L);
                    }

                    @Override
                    public ClaimReservationToken issueClaimReservationToken(
                            PrincipalHandle p,
                            PlayerId playerId,
                            EntitlementId entitlementId,
                            long connectionEpoch,
                            ControlContext context) {
                        capturedReservation.set(new Object[] {p, playerId, entitlementId, connectionEpoch, context});
                        return issued;
                    }

                    @Override
                    public ClaimProofToken issueClaimProofToken(
                            PrincipalHandle p, ClaimProofToken.ProofRequest request) {
                        capturedProof.set(request);
                        return proof;
                    }
                };
        MailboxClaimOrchestrator orchestrator =
                new MailboxClaimOrchestrator(
                        entitlementService(FuguErrorCode.OK, List.of()), delivery, auth);

        assertEquals(OptionalLong.of(7L), orchestrator.currentConnectionEpoch(UUID.randomUUID()));
        assertSame(issued, orchestrator.issueClaimReservationToken(principal, PLAYER, ENTITLEMENT, 7L, CTX));
        assertSame(principal, capturedReservation.get()[0]);
        assertEquals(7L, capturedReservation.get()[3]);

        var proofRequest =
                new ClaimProofToken.ProofRequest(
                        PLAYER.value(), ENTITLEMENT, ATTEMPT, OPERATION_ID, PAYLOAD_SHA, 6L,
                        "d".repeat(64), CHECKPOINT, DATASET_SHA, CTX);
        assertSame(proof, orchestrator.issueClaimProofToken(principal, proofRequest));
        assertSame(proofRequest, capturedProof.get());
        delivery.assertNoSyncCalls();

        // 2-arg construction stays source-compatible but cannot mint tokens: fail closed.
        MailboxClaimOrchestrator legacy = orchestrator(delivery);
        assertEquals(OptionalLong.empty(), legacy.currentConnectionEpoch(UUID.randomUUID()));
        assertThrows(
                UnsupportedOperationException.class,
                () -> legacy.issueClaimReservationToken(principal, PLAYER, ENTITLEMENT, 7L, CTX));
        assertThrows(
                UnsupportedOperationException.class, () -> legacy.issueClaimProofToken(principal, proofRequest));
        delivery.assertNoSyncCalls();
    }
}
