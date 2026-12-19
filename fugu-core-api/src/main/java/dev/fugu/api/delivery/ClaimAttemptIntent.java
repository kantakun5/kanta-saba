package dev.fugu.api.delivery;

import dev.fugu.contracts.ids.ClaimAttemptId;
import dev.fugu.contracts.ids.EntitlementId;
import dev.fugu.contracts.ids.PlayerId;
import java.util.Objects;

/**
 * Pre-delivery expected before/after image of one claim attempt (B-238 design §3.4, V15 table
 * {@code claim_attempt_intents}).
 *
 * <p>The intent is decided on a side-effect-free virtual inventory copy <em>before</em> any {@code
 * addItems}/{@code saveData} mutation and is durably fixed in Core ({@code FIXED}) before the
 * start grant ({@code START_GRANTED}) permits the physical placement. {@code expectedSaveGen} is
 * always {@code beforeSaveGen + 1} and {@code minAfterCount} is always {@code beforeCount +
 * deltaCount}; both relations are enforced here so a hand-built intent cannot silently disagree
 * with the {@code fugu:claim_receipts} tuple recorded into playerdata.
 */
public record ClaimAttemptIntent(
        ClaimAttemptId claimAttemptId,
        EntitlementId entitlementId,
        PlayerId playerId,
        String operationId,
        String payloadSha256,
        long beforeSaveGen,
        long expectedSaveGen,
        long beforeCount,
        long deltaCount,
        long minAfterCount,
        String expectedSlotDeltasJson,
        String expectedSlotDeltasSha256,
        String restoreCheckpointId,
        String datasetFingerprintSha256,
        IntentPhase intentPhase) {

    /** V15 {@code intent_phase} lifecycle of a claim attempt intent. */
    public enum IntentPhase {
        /** Expected image durably fixed; physical placement not yet granted. The only cancellable phase. */
        FIXED,
        /** Start grant acquired; physical placement may have happened. Never cancellable. */
        START_GRANTED,
        /**
         * Cancelled before any placement: the reservation row is physically deleted in the same Core
         * TX while this audit row persists. Terminal.
         */
        CANCELLED_PRE_START
    }

    public ClaimAttemptIntent {
        Objects.requireNonNull(claimAttemptId, "claimAttemptId");
        Objects.requireNonNull(entitlementId, "entitlementId");
        Objects.requireNonNull(playerId, "playerId");
        operationId = requireText(operationId, "operationId");
        payloadSha256 = requireText(payloadSha256, "payloadSha256");
        if (beforeSaveGen < 0L || expectedSaveGen < 0L) {
            throw new IllegalArgumentException("save generations must be >= 0");
        }
        if (expectedSaveGen != beforeSaveGen + 1L) {
            throw new IllegalArgumentException("expectedSaveGen must equal beforeSaveGen + 1");
        }
        if (beforeCount < 0L || deltaCount < 0L || minAfterCount < 0L) {
            throw new IllegalArgumentException("counts must be >= 0");
        }
        if (minAfterCount != beforeCount + deltaCount) {
            throw new IllegalArgumentException("minAfterCount must equal beforeCount + deltaCount");
        }
        expectedSlotDeltasJson = Objects.requireNonNull(expectedSlotDeltasJson, "expectedSlotDeltasJson");
        expectedSlotDeltasSha256 = requireText(expectedSlotDeltasSha256, "expectedSlotDeltasSha256");
        restoreCheckpointId = requireText(restoreCheckpointId, "restoreCheckpointId");
        datasetFingerprintSha256 = requireText(datasetFingerprintSha256, "datasetFingerprintSha256");
        Objects.requireNonNull(intentPhase, "intentPhase");
    }

    /** Copy of this intent in the {@code FIXED} phase, as submitted to {@code recordClaimIntentAsync}. */
    public ClaimAttemptIntent asFixed() {
        return withPhase(IntentPhase.FIXED);
    }

    public ClaimAttemptIntent withPhase(IntentPhase phase) {
        return new ClaimAttemptIntent(
                claimAttemptId, entitlementId, playerId, operationId, payloadSha256,
                beforeSaveGen, expectedSaveGen, beforeCount, deltaCount, minAfterCount,
                expectedSlotDeltasJson, expectedSlotDeltasSha256, restoreCheckpointId,
                datasetFingerprintSha256, phase);
    }

    private static String requireText(String value, String field) {
        if (value == null || value.isBlank()) {
            throw new IllegalArgumentException(field + " must not be blank");
        }
        return value;
    }
}
