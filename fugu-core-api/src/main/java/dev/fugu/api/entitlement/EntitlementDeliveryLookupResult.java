package dev.fugu.api.entitlement;

import dev.fugu.api.operation.OperationInspectionResult;
import dev.fugu.contracts.error.FuguErrorCode;
import dev.fugu.contracts.state.EntitlementStatus;
import java.util.Objects;

/**
 * Two-axis read-only lookup result for one {@code minion_reward} entitlement (B-302 R5-B3).
 *
 * <p>Axis 1 ({@link #ledgerStatus}) judges the stored reward operation: committed-and-verified
 * only when the row is {@code COMMITTED}, carries zero postings (source amount 0), binds the
 * owner in both {@code operations} and {@code entitlements}, has entitlement type {@code
 * minion_reward} with exactly one entitlement row, and the recomputed {@code executeReward}
 * payload hash (amount 0, any registered currency) matches. Axis 2 ({@link #proofStatus}) reuses
 * {@link OperationInspectionResult.DeliveryProofStatus} and the exact shared composition used by
 * {@code inspectOperationByIdempotencyKeyAsync}; when axis 1 is not {@code COMMITTED_VERIFIED}
 * the proof status is normalized to {@code NOT_APPLICABLE}.
 *
 * <p>{@code FULFILLED_PROVEN} is only reported with the journal original fields populated
 * ({@link #payloadSha256OrNull}, {@link #savedDatSha256OrNull}, {@link #saveGenerationOrNull},
 * {@link #proofStageOrNull}) so the caller can bind the proof to the same entitlement, operation,
 * payload hash and save generation. {@link #proofStageOrNull} is {@code CORE_CONFIRMED} or
 * {@code PRUNED} for proven deliveries and {@code null} otherwise.
 */
public record EntitlementDeliveryLookupResult(
        OperationInspectionResult.OperationLedgerStatus ledgerStatus,
        OperationInspectionResult.DeliveryProofStatus proofStatus,
        FuguErrorCode errorCode,
        EntitlementStatus entitlementStatusOrNull,
        String claimAttemptIdOrNull,
        String operationIdOrNull,
        String payloadSha256OrNull,
        String savedDatSha256OrNull,
        Long saveGenerationOrNull,
        ProofStage proofStageOrNull,
        String detailOrNull) {

    /** Journal-original stage for a proven delivery (B-302 proofStage). */
    public enum ProofStage {
        CORE_CONFIRMED,
        PRUNED
    }

    public EntitlementDeliveryLookupResult {
        Objects.requireNonNull(ledgerStatus, "ledgerStatus");
        Objects.requireNonNull(proofStatus, "proofStatus");
        Objects.requireNonNull(errorCode, "errorCode");
        if (ledgerStatus != OperationInspectionResult.OperationLedgerStatus.COMMITTED_VERIFIED) {
            proofStatus = OperationInspectionResult.DeliveryProofStatus.NOT_APPLICABLE;
        }
    }

    /** Fail-closed hold: neither axis could be read consistently. */
    public static EntitlementDeliveryLookupResult lookupUnavailable(String detailOrNull) {
        return new EntitlementDeliveryLookupResult(
                OperationInspectionResult.OperationLedgerStatus.LOOKUP_UNAVAILABLE,
                OperationInspectionResult.DeliveryProofStatus.NOT_APPLICABLE,
                FuguErrorCode.INTERNAL,
                null,
                null,
                null,
                null,
                null,
                null,
                null,
                detailOrNull);
    }
}
