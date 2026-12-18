package dev.fugu.api.delivery;

import dev.fugu.contracts.control.ControlContext;
import dev.fugu.contracts.error.FuguErrorCode;
import dev.fugu.contracts.ids.ClaimAttemptId;
import dev.fugu.contracts.ids.EntitlementId;
import dev.fugu.contracts.ids.PlayerId;
import dev.fugu.contracts.state.ClaimStatus;
import dev.fugu.contracts.state.EntitlementStatus;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.CompletableFuture;

/**
 * Common mail ({@code /fugu claim}) delivery boundary (B-238 design §3.4).
 *
 * <p>The synchronous {@link #startClaim}/{@link #completeClaim}/{@link #claim} paths are closed:
 * their defaults are {@code @Deprecated} and throw {@link UnsupportedOperationException}, and the
 * production Core implementation must throw as well. Delivery now runs the six-step async protocol
 * — reservation, intent fixation, start grant, pre-start cancellation, proof-token completion,
 * proof-less quarantine — with no synchronous SQLite waits on the main thread. {@code
 * fugu-contracts} {@link ClaimStatus} values are unchanged.
 */
public interface DeliveryService {

    /**
     * Closed legacy entry point. Production implementations must throw; use {@link
     * #startClaimAsync} through the full reservation/intent/grant protocol instead.
     */
    @Deprecated
    default ClaimResult startClaim(StartClaimRequest request) {
        throw new UnsupportedOperationException("startClaim is closed; use startClaimAsync");
    }

    /** Closed legacy entry point. Use {@link #completeClaimAsync} with a Core-sealed proof token. */
    @Deprecated
    default ClaimResult completeClaim(CompleteClaimRequest request) {
        throw new UnsupportedOperationException("completeClaim is closed; use completeClaimAsync");
    }

    /** Closed legacy convenience path; the default no longer chains the (closed) sync steps. */
    @Deprecated
    default ClaimResult claim(ClaimRequest request) {
        throw new UnsupportedOperationException("claim is closed; use the async six-step protocol");
    }

    /**
     * Step 0 — reservation. Before inserting a new attempt row, the Core TX atomically verifies
     * restore-ledger integrity, the ECO-C10 quarantine/intent guard, absence of the entitlement in
     * the live {@code fugu:claim_receipts} set, and that every presented live receipt/inventory
     * attempt id is already known to Core. Any violation rejects without creating a row ({@code
     * PARTIAL_RESTORE_SUSPECTED}, or {@code QUARANTINED_ENTITLEMENT} for the ECO-C10 case).
     */
    default CompletableFuture<StartClaimResult> startClaimAsync(StartClaimRequest request) {
        throw new UnsupportedOperationException("startClaimAsync");
    }

    /**
     * Step 1a — durably fixes the pre-delivery expected image ({@code FIXED}) in the V15 intent
     * table, verifying {@code intent.operation_id == entitlement.operation_id} and restore
     * integrity inside the same Core TX.
     */
    default CompletableFuture<ClaimIntentResult> recordClaimIntentAsync(RecordClaimIntentRequest request) {
        throw new UnsupportedOperationException("recordClaimIntentAsync");
    }

    /**
     * Step 1b — acquires the physical-placement start right via the one-row {@code FIXED ->
     * START_GRANTED} CAS. Player, entitlement, attempt, planned-slot-delta hash, restore checkpoint,
     * and dataset fingerprint must all match exactly.
     */
    default CompletableFuture<ClaimStartGrantResult> grantClaimStartAsync(GrantClaimStartRequest request) {
        throw new UnsupportedOperationException("grantClaimStartAsync");
    }

    /**
     * Pre-start cancellation ({@code FIXED} only, before any inventory/PDC mutation): one-row CAS
     * to {@code CANCELLED_PRE_START} plus physical deletion of the unstarted reservation row in the
     * same TX, keeping the entitlement AVAILABLE. Never available after a start grant, an unknown
     * outcome, or a crash resume.
     */
    default CompletableFuture<CancelAttemptResult> cancelUnstartedAttemptAsync(
            CancelUnstartedAttemptRequest request) {
        throw new UnsupportedOperationException("cancelUnstartedAttemptAsync");
    }

    /**
     * Step 3 — completion. Only a {@code START_GRANTED} intent with matching operation id, a
     * non-terminal attempt, restore integrity, and a Core-sealed {@link ClaimProofToken} over a
     * {@code PROVEN_PENDING_CORE} original may transition to {@code CLAIMED + FULFILLED}.
     */
    default CompletableFuture<ClaimResult> completeClaimAsync(CompleteClaimRequest request) {
        throw new UnsupportedOperationException("completeClaimAsync");
    }

    /**
     * Proof-less quarantine for post-placement anomalies, state-A-abnormal resumes, and state-C
     * resumes. Terminal {@code CLAIMED} attempts and {@code CANCELLED_PRE_START} intents are
     * guarded and can never be overwritten.
     */
    default CompletableFuture<ClaimResult> quarantineClaimAsync(QuarantineClaimRequest request) {
        throw new UnsupportedOperationException("quarantineClaimAsync");
    }

    /** B-238 async claim outcomes (design §3.1); {@code fugu-contracts} verdicts stay untouched. */
    enum DeliveryClaimOutcome {
        /** New reservation row created. */
        STARTED,
        /** An existing non-terminal attempt was resumed; re-placement is forbidden. */
        RESUMED_EXISTING,
        /**
         * Live receipts/inventory reference unknown attempt ids, the entitlement already appears in
         * live receipts, or a presented set exceeds its 256-entry bound. No row was created.
         */
        PARTIAL_RESTORE_SUSPECTED,
        /** ECO-C10: the entitlement already has a quarantined attempt or an uncancelled intent. */
        QUARANTINED_ENTITLEMENT,
        /** Expected-image intent durably fixed ({@code FIXED}). */
        INTENT_FIXED,
        /** Start right acquired ({@code FIXED -> START_GRANTED}). */
        START_GRANTED,
        /** Unstarted attempt cancelled before any placement ({@code CANCELLED_PRE_START}). */
        CANCELLED_PRE_START,
        /** Intents/attempts exist but do not match this request; caller must hold, never re-place. */
        CONFLICT,
        /** Journal/restore state could not be determined; caller must hold. */
        LOOKUP_UNAVAILABLE,
        /** Request shape failed validation (unknown entitlement, token mismatch, …). */
        VALIDATION_FAILED
    }

    /**
     * Reservation request. The three live-evidence sets snapshot the player's {@code
     * fugu:claim_receipts} entitlement/attempt ids and in-inventory {@code fugu:claim_attempt_id}
     * values at call time (each bounded to 256 by the Core TX, not by this record). The 3-arg
     * constructor preserves the pre-B-238 sync call shape for source compatibility.
     */
    record StartClaimRequest(
            PlayerId playerId,
            EntitlementId entitlementId,
            ControlContext controlContext,
            ClaimReservationToken reservationToken,
            Set<String> liveReceiptEntitlementIds,
            Set<String> liveReceiptAttemptIds,
            Set<String> liveInventoryClaimAttemptIds) {

        public StartClaimRequest {
            Objects.requireNonNull(playerId, "playerId");
            Objects.requireNonNull(entitlementId, "entitlementId");
            liveReceiptEntitlementIds =
                    liveReceiptEntitlementIds == null ? Set.of() : Set.copyOf(liveReceiptEntitlementIds);
            liveReceiptAttemptIds =
                    liveReceiptAttemptIds == null ? Set.of() : Set.copyOf(liveReceiptAttemptIds);
            liveInventoryClaimAttemptIds =
                    liveInventoryClaimAttemptIds == null
                            ? Set.of()
                            : Set.copyOf(liveInventoryClaimAttemptIds);
        }

        public StartClaimRequest(PlayerId playerId, EntitlementId entitlementId, ControlContext controlContext) {
            this(playerId, entitlementId, controlContext, null, Set.of(), Set.of(), Set.of());
        }
    }

    /**
     * Completion request. {@code claimProofToken} is the Core-sealed step-2 proof; {@code
     * inventoryAccepted}/{@code playerdataSaveObserved} are retained only so pre-B-238 sync
     * constructions (and their accessors) keep compiling — the async protocol ignores them.
     */
    record CompleteClaimRequest(
            PlayerId playerId,
            EntitlementId entitlementId,
            ClaimAttemptId claimAttemptId,
            ControlContext controlContext,
            ClaimProofToken claimProofToken,
            boolean inventoryAccepted,
            boolean playerdataSaveObserved) {

        /** Design §3.4.5 five-field async form. */
        public CompleteClaimRequest(
                PlayerId playerId,
                EntitlementId entitlementId,
                ClaimAttemptId claimAttemptId,
                ControlContext controlContext,
                ClaimProofToken claimProofToken) {
            this(playerId, entitlementId, claimAttemptId, controlContext, claimProofToken, false, false);
        }

        /** Pre-B-238 six-field sync form (legacy booleans only; token stays null). */
        public CompleteClaimRequest(
                PlayerId playerId,
                EntitlementId entitlementId,
                ClaimAttemptId claimAttemptId,
                ControlContext controlContext,
                boolean inventoryAccepted,
                boolean playerdataSaveObserved) {
            this(
                    playerId,
                    entitlementId,
                    claimAttemptId,
                    controlContext,
                    null,
                    inventoryAccepted,
                    playerdataSaveObserved);
        }
    }

    record ClaimRequest(
            PlayerId playerId,
            EntitlementId entitlementId,
            ControlContext controlContext,
            boolean inventoryAccepted,
            boolean playerdataSaveObserved) {}

    /** Intent fixation request (design §3.4.2). */
    record RecordClaimIntentRequest(
            ClaimAttemptId attemptId,
            ClaimReservationToken reservationToken,
            ClaimAttemptIntent intent,
            ControlContext controlContext) {

        public RecordClaimIntentRequest {
            Objects.requireNonNull(attemptId, "attemptId");
            Objects.requireNonNull(reservationToken, "reservationToken");
            Objects.requireNonNull(intent, "intent");
        }
    }

    /** Start-grant request; every bound field must match the fixed intent exactly (design §3.4.3). */
    record GrantClaimStartRequest(
            PlayerId playerId,
            EntitlementId entitlementId,
            ClaimAttemptId attemptId,
            String expectedSlotDeltasSha256,
            String restoreCheckpointId,
            String datasetFingerprintSha256,
            ClaimReservationToken reservationToken,
            ControlContext controlContext) {

        public GrantClaimStartRequest {
            Objects.requireNonNull(playerId, "playerId");
            Objects.requireNonNull(entitlementId, "entitlementId");
            Objects.requireNonNull(attemptId, "attemptId");
            Objects.requireNonNull(expectedSlotDeltasSha256, "expectedSlotDeltasSha256");
            Objects.requireNonNull(restoreCheckpointId, "restoreCheckpointId");
            Objects.requireNonNull(datasetFingerprintSha256, "datasetFingerprintSha256");
            Objects.requireNonNull(reservationToken, "reservationToken");
        }
    }

    /** Pre-start cancellation request; same exact binding as the start grant (design §3.4.4). */
    record CancelUnstartedAttemptRequest(
            PlayerId playerId,
            EntitlementId entitlementId,
            ClaimAttemptId attemptId,
            String expectedSlotDeltasSha256,
            String restoreCheckpointId,
            String datasetFingerprintSha256,
            ClaimReservationToken reservationToken,
            ControlContext controlContext) {

        public CancelUnstartedAttemptRequest {
            Objects.requireNonNull(playerId, "playerId");
            Objects.requireNonNull(entitlementId, "entitlementId");
            Objects.requireNonNull(attemptId, "attemptId");
            Objects.requireNonNull(expectedSlotDeltasSha256, "expectedSlotDeltasSha256");
            Objects.requireNonNull(restoreCheckpointId, "restoreCheckpointId");
            Objects.requireNonNull(datasetFingerprintSha256, "datasetFingerprintSha256");
            Objects.requireNonNull(reservationToken, "reservationToken");
        }
    }

    /** Proof-less quarantine request (design §3.4.6). */
    record QuarantineClaimRequest(
            PlayerId playerId,
            EntitlementId entitlementId,
            ClaimAttemptId attemptId,
            String reasonCode,
            ClaimReservationToken reservationToken,
            ControlContext controlContext) {

        public QuarantineClaimRequest {
            Objects.requireNonNull(playerId, "playerId");
            Objects.requireNonNull(entitlementId, "entitlementId");
            Objects.requireNonNull(attemptId, "attemptId");
            if (reasonCode == null || reasonCode.isBlank()) {
                throw new IllegalArgumentException("reasonCode must not be blank");
            }
            Objects.requireNonNull(reservationToken, "reservationToken");
        }
    }

    /**
     * Reservation verdict (design §3.4.1). On success {@code attemptIdOrNull} carries the new or
     * resumed attempt; {@code existingIntentOrNull} is non-null only for resumes that already have
     * a fixed intent.
     */
    record StartClaimResult(
            DeliveryClaimOutcome outcome,
            ClaimAttemptId attemptIdOrNull,
            boolean resumedExisting,
            ClaimAttemptIntent existingIntentOrNull,
            ClaimReservationToken reservationToken) {

        public StartClaimResult {
            Objects.requireNonNull(outcome, "outcome");
        }

        public static StartClaimResult started(ClaimAttemptId attemptId, ClaimReservationToken token) {
            Objects.requireNonNull(attemptId, "attemptId");
            return new StartClaimResult(
                    DeliveryClaimOutcome.STARTED, attemptId, false, null, token);
        }

        public static StartClaimResult resumed(
                ClaimAttemptId attemptId,
                ClaimAttemptIntent existingIntentOrNull,
                ClaimReservationToken token) {
            Objects.requireNonNull(attemptId, "attemptId");
            return new StartClaimResult(
                    DeliveryClaimOutcome.RESUMED_EXISTING, attemptId, true, existingIntentOrNull, token);
        }

        public static StartClaimResult rejected(
                DeliveryClaimOutcome outcome, ClaimReservationToken tokenOrNull) {
            Objects.requireNonNull(outcome, "outcome");
            if (outcome == DeliveryClaimOutcome.STARTED || outcome == DeliveryClaimOutcome.RESUMED_EXISTING) {
                throw new IllegalArgumentException("success outcomes must use started()/resumed()");
            }
            return new StartClaimResult(outcome, null, false, null, tokenOrNull);
        }
    }

    /** Intent-fixation verdict. */
    record ClaimIntentResult(DeliveryClaimOutcome outcome, FuguErrorCode errorCode) {

        public ClaimIntentResult {
            Objects.requireNonNull(outcome, "outcome");
            Objects.requireNonNull(errorCode, "errorCode");
        }

        public static ClaimIntentResult fixed() {
            return new ClaimIntentResult(DeliveryClaimOutcome.INTENT_FIXED, FuguErrorCode.OK);
        }

        public static ClaimIntentResult error(DeliveryClaimOutcome outcome, FuguErrorCode errorCode) {
            return new ClaimIntentResult(outcome, errorCode);
        }
    }

    /** Start-grant verdict. */
    record ClaimStartGrantResult(DeliveryClaimOutcome outcome, FuguErrorCode errorCode) {

        public ClaimStartGrantResult {
            Objects.requireNonNull(outcome, "outcome");
            Objects.requireNonNull(errorCode, "errorCode");
        }

        public static ClaimStartGrantResult granted() {
            return new ClaimStartGrantResult(DeliveryClaimOutcome.START_GRANTED, FuguErrorCode.OK);
        }

        public static ClaimStartGrantResult error(DeliveryClaimOutcome outcome, FuguErrorCode errorCode) {
            return new ClaimStartGrantResult(outcome, errorCode);
        }
    }

    /** Pre-start cancellation verdict. */
    record CancelAttemptResult(DeliveryClaimOutcome outcome, FuguErrorCode errorCode) {

        public CancelAttemptResult {
            Objects.requireNonNull(outcome, "outcome");
            Objects.requireNonNull(errorCode, "errorCode");
        }

        public static CancelAttemptResult cancelled() {
            return new CancelAttemptResult(DeliveryClaimOutcome.CANCELLED_PRE_START, FuguErrorCode.OK);
        }

        public static CancelAttemptResult error(DeliveryClaimOutcome outcome, FuguErrorCode errorCode) {
            return new CancelAttemptResult(outcome, errorCode);
        }
    }

    record ClaimResult(
            FuguErrorCode errorCode,
            Optional<ClaimAttemptId> claimAttemptId,
            Optional<ClaimStatus> claimStatus,
            Optional<EntitlementStatus> entitlementStatus) {
        public static ClaimResult ok(
                ClaimAttemptId claimAttemptId, ClaimStatus claimStatus, EntitlementStatus entitlementStatus) {
            return new ClaimResult(
                    FuguErrorCode.OK,
                    Optional.of(claimAttemptId),
                    Optional.of(claimStatus),
                    Optional.of(entitlementStatus));
        }

        public static ClaimResult error(FuguErrorCode code) {
            return new ClaimResult(code, Optional.empty(), Optional.empty(), Optional.empty());
        }
    }
}
