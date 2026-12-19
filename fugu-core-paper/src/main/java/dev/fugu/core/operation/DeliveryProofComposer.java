package dev.fugu.core.operation;

import dev.fugu.api.delivery.ClaimProofJournalReader;
import dev.fugu.api.operation.OperationInspectionResult;
import dev.fugu.contracts.ids.ClaimAttemptId;
import dev.fugu.contracts.state.ClaimStatus;
import dev.fugu.contracts.state.EntitlementStatus;
import dev.fugu.core.migration.MigrationRunner;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.CompletableFuture;

/**
 * Shared axis-2 delivery-proof composition (B-302 R5-B3), extracted verbatim from {@code
 * OperationCoordinator.composeDeliveryAxis} so two-axis inspection and {@code
 * EntitlementService.lookupDelivery} share identical semantics. Contradiction/quarantine facts
 * are evaluated before any single normal condition; inconsistent cross-store generations surface
 * as {@code DELIVERY_LOOKUP_UNAVAILABLE} instead of a guessed success.
 *
 * <p>Callers are responsible for axis-1 (ledger) verification and for the preconditions that
 * keep axis 2 not-applicable (lookup failure, unverified ledger, non-entitlement-bearing
 * contract). This composer starts at restore-ledger verification against the operations count.
 */
public final class DeliveryProofComposer {

    /** One claim-attempt row as snapshotted on the Core writer. */
    public record AttemptSnapshot(
            String claimAttemptId, String entitlementId, String playerId, ClaimStatus status) {}

    /**
     * One V15 intent row as snapshotted on the Core writer. {@code payloadSha256OrNull} is
     * {@code null} on the legacy inspection path (the existing semantics are preserved); the
     * reward lookup loads it and the composer then additionally binds it to the journal original.
     */
    public record IntentSnapshot(
            String claimAttemptId,
            long expectedSaveGen,
            String restoreCheckpointIdOrNull,
            String datasetFingerprintSha256OrNull,
            String payloadSha256OrNull) {}

    /**
     * Axis-2 verdict plus, for journal-backed outcomes, the matched journal original so reward
     * lookups can return {@code savedDatSha256}/{@code saveGeneration}/{@code proofStage}.
     */
    public record Outcome(
            OperationInspectionResult.DeliveryProofStatus status,
            String claimAttemptIdOrNull,
            String detailOrNull,
            ClaimProofJournalReader.ClaimProofRecord journalRecordOrNull) {}

    private DeliveryProofComposer() {}

    public static CompletableFuture<Outcome> compose(
            String expectedPlayerId,
            String expectedPayloadSha256OrNull,
            String operationId,
            String entitlementId,
            EntitlementStatus entitlementStatus,
            List<AttemptSnapshot> attempts,
            List<IntentSnapshot> intents,
            long operationsCount,
            String deploymentId,
            ClaimProofJournalReader reader) {
        if (reader == null) {
            return CompletableFuture.completedFuture(new Outcome(
                    OperationInspectionResult.DeliveryProofStatus.DELIVERY_LOOKUP_UNAVAILABLE,
                    null,
                    "claim-proof journal reader is not wired",
                    null));
        }
        ClaimProofJournalReader.RestoreLedgerVerification verification;
        try {
            verification = reader.verifyRestoreLedgerForClaim(
                    deploymentId, MigrationRunner.MAX_SCHEMA_VERSION, operationsCount);
        } catch (RuntimeException ex) {
            return CompletableFuture.completedFuture(new Outcome(
                    OperationInspectionResult.DeliveryProofStatus.DELIVERY_LOOKUP_UNAVAILABLE,
                    null,
                    "restore verification failed: " + ex.getMessage(),
                    null));
        }
        if (verification == null || !verification.ok()) {
            return CompletableFuture.completedFuture(new Outcome(
                    OperationInspectionResult.DeliveryProofStatus.DELIVERY_LOOKUP_UNAVAILABLE,
                    null,
                    "restore ledger verification failed closed",
                    null));
        }

        List<AttemptSnapshot> attemptRows = attempts == null ? List.of() : attempts;
        // Contradiction / quarantine priority before any single normal condition (design §3.1).
        for (AttemptSnapshot attempt : attemptRows) {
            if (!expectedPlayerId.equals(attempt.playerId())
                    || !entitlementId.equals(attempt.entitlementId())) {
                return CompletableFuture.completedFuture(new Outcome(
                        OperationInspectionResult.DeliveryProofStatus.CLAIM_QUARANTINED,
                        attempt.claimAttemptId(),
                        "attempt player/entitlement mismatch",
                        null));
            }
        }
        for (AttemptSnapshot attempt : attemptRows) {
            if (attempt.status() == ClaimStatus.QUARANTINED) {
                return CompletableFuture.completedFuture(new Outcome(
                        OperationInspectionResult.DeliveryProofStatus.CLAIM_QUARANTINED,
                        attempt.claimAttemptId(),
                        null,
                        null));
            }
        }

        return switch (entitlementStatus) {
            case CANCELLED, EXPIRED -> CompletableFuture.completedFuture(new Outcome(
                    OperationInspectionResult.DeliveryProofStatus.CANCELLED_OR_EXPIRED,
                    null,
                    null,
                    null));
            case AVAILABLE -> {
                for (AttemptSnapshot attempt : attemptRows) {
                    if (attempt.status() == ClaimStatus.CLAIMING
                            || attempt.status() == ClaimStatus.PENDING_RETRY
                            || attempt.status() == ClaimStatus.DELIVERED) {
                        yield CompletableFuture.completedFuture(new Outcome(
                                OperationInspectionResult.DeliveryProofStatus.CLAIM_IN_PROGRESS,
                                attempt.claimAttemptId(),
                                null,
                                null));
                    }
                    if (attempt.status() == ClaimStatus.CLAIMED) {
                        // CLAIMED attempt but entitlement still AVAILABLE: inconsistent generations.
                        yield CompletableFuture.completedFuture(new Outcome(
                                OperationInspectionResult.DeliveryProofStatus.DELIVERY_LOOKUP_UNAVAILABLE,
                                null,
                                "claimed attempt with AVAILABLE entitlement",
                                null));
                    }
                }
                yield CompletableFuture.completedFuture(new Outcome(
                        OperationInspectionResult.DeliveryProofStatus.UNCLAIMED_AVAILABLE,
                        null,
                        null,
                        null));
            }
            case FULFILLED -> composeFulfilled(
                    expectedPlayerId,
                    expectedPayloadSha256OrNull,
                    operationId,
                    entitlementId,
                    attemptRows,
                    intents == null ? List.of() : intents,
                    reader);
        };
    }

    private static CompletableFuture<Outcome> composeFulfilled(
            String expectedPlayerId,
            String expectedPayloadSha256OrNull,
            String operationId,
            String entitlementId,
            List<AttemptSnapshot> attempts,
            List<IntentSnapshot> intents,
            ClaimProofJournalReader reader) {
        List<AttemptSnapshot> claimed = attempts.stream()
                .filter(a -> a.status() == ClaimStatus.CLAIMED)
                .toList();
        if (claimed.size() != 1) {
            return CompletableFuture.completedFuture(new Outcome(
                    OperationInspectionResult.DeliveryProofStatus.FULFILLED_UNPROVEN_ANOMALY,
                    claimed.isEmpty() ? null : claimed.get(0).claimAttemptId(),
                    "expected exactly one CLAIMED attempt",
                    null));
        }
        AttemptSnapshot attempt = claimed.get(0);
        ClaimAttemptId attemptId = new ClaimAttemptId(attempt.claimAttemptId());
        CompletableFuture<Optional<ClaimProofJournalReader.ClaimProofRecord>> lookup;
        try {
            lookup = reader.lookupProofAsync(attemptId);
        } catch (RuntimeException ex) {
            return CompletableFuture.completedFuture(new Outcome(
                    OperationInspectionResult.DeliveryProofStatus.DELIVERY_LOOKUP_UNAVAILABLE,
                    null,
                    "journal lookup failed: " + ex.getMessage(),
                    null));
        }
        return lookup.handle((found, error) -> {
            if (error != null || found == null || found.isEmpty()) {
                if (error != null) {
                    return new Outcome(
                            OperationInspectionResult.DeliveryProofStatus.DELIVERY_LOOKUP_UNAVAILABLE,
                            null,
                            "journal lookup unavailable",
                            null);
                }
                return new Outcome(
                        OperationInspectionResult.DeliveryProofStatus.FULFILLED_UNPROVEN_ANOMALY,
                        attempt.claimAttemptId(),
                        "claim-proof journal original missing",
                        null);
            }
            ClaimProofJournalReader.ClaimProofRecord record = found.get();
            IntentSnapshot intent = intents.stream()
                    .filter(i -> i.claimAttemptId().equals(attempt.claimAttemptId()))
                    .findFirst()
                    .orElse(null);
            boolean matches = record.claimAttemptId().equals(attemptId)
                    && record.entitlementId().value().equals(entitlementId)
                    && record.operationId().equals(operationId)
                    && record.playerUuid().equals(expectedPlayerId)
                    && record.payloadSha256().equals(expectedPayloadSha256OrNull)
                    && intent != null
                    && (intent.payloadSha256OrNull() == null
                            || intent.payloadSha256OrNull().equals(record.payloadSha256()))
                    && record.saveGeneration() == intent.expectedSaveGen()
                    && record.restoreCheckpointIdOrNull() != null
                    && intent.restoreCheckpointIdOrNull() != null
                    && record.restoreCheckpointIdOrNull().equals(intent.restoreCheckpointIdOrNull());
            if (!matches) {
                return new Outcome(
                        OperationInspectionResult.DeliveryProofStatus.FULFILLED_UNPROVEN_ANOMALY,
                        attempt.claimAttemptId(),
                        "claim-proof journal original mismatch",
                        null);
            }
            if (record.isProvenPendingCore()) {
                return new Outcome(
                        OperationInspectionResult.DeliveryProofStatus.FULFILLED_AWAITING_JOURNAL_CONFIRM,
                        attempt.claimAttemptId(),
                        null,
                        record);
            }
            if (record.isCoreConfirmed()) {
                return new Outcome(
                        OperationInspectionResult.DeliveryProofStatus.FULFILLED_PROVEN,
                        attempt.claimAttemptId(),
                        null,
                        record);
            }
            return new Outcome(
                    OperationInspectionResult.DeliveryProofStatus.FULFILLED_UNPROVEN_ANOMALY,
                    attempt.claimAttemptId(),
                    "unknown journal stage: " + record.stage(),
                    null);
        });
    }
}
