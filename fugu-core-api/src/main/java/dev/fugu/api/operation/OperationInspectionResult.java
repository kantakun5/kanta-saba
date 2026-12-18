package dev.fugu.api.operation;

/**
 * Two-axis read-only inspection result for one idempotency key (B-238 design §3.1, P1-1/P1-9).
 *
 * <p>Axis 1 ({@link #ledgerStatus}) judges only the Core ledger row: committed-and-verified,
 * canonically tombstoned, still possibly absent, contradictory/corrupt, or lookup unavailable.
 * Axis 2 ({@link #deliveryStatus}) judges mail delivery independently, so a verified charge keeps
 * its ledger verdict even when the entitlement has since been claimed, cancelled, or expired.
 * Contradiction and quarantine facts are always evaluated before any single "normal" condition;
 * inconsistent cross-store generations surface as {@link DeliveryProofStatus#DELIVERY_LOOKUP_UNAVAILABLE}
 * instead of a guessed success.
 *
 * <p>When {@code ledgerStatus != COMMITTED_VERIFIED} the compact constructor normalizes {@code
 * deliveryStatus} to {@link DeliveryProofStatus#NOT_APPLICABLE}, matching the design axis-2 table.
 */
public record OperationInspectionResult(
        OperationLedgerStatus ledgerStatus,
        DeliveryProofStatus deliveryStatus,
        String operationIdOrNull,
        String entitlementIdOrNull,
        String claimAttemptIdOrNull,
        String detailOrNull) {

    /** Axis 1: Core ledger verdict for the expected contract. */
    public enum OperationLedgerStatus {
        /** Committed row with exact player, payload hash, legs, and entitlement match. */
        COMMITTED_VERIFIED,
        /** Canonical tombstone: REJECTED row with the abort hash, zero postings/entitlements/attempts. */
        ABORTED_FENCED,
        /**
         * No Core row yet. This is not proof of "never charged"; terminal closure still requires an
         * {@code ABORT_EXISTING_CONTRACT} tombstone.
         */
        ABSENT_STILL_POSSIBLE,
        /**
         * Any stored fact contradicts the expected contract (missing account, currency/amount/sign/
         * leg mismatch, wrong player, wrong entitlement type or payload, non-canonical REJECTED).
         * Callers must quarantine to manual review without overwriting.
         */
        CONTRADICTORY_OR_CORRUPT,
        /** Admission/queue/SQL/timeout failure. Never collapsed into ABSENT; the caller keeps holding. */
        LOOKUP_UNAVAILABLE
    }

    /** Axis 2: delivery proof verdict for entitlement-bearing contracts. */
    public enum DeliveryProofStatus {
        /** No entitlement contract, or axis 1 is not COMMITTED_VERIFIED. */
        NOT_APPLICABLE,
        /** Entitlement AVAILABLE with no non-terminal or quarantined claim attempt. */
        UNCLAIMED_AVAILABLE,
        /** Entitlement AVAILABLE with a CLAIMING/PENDING_RETRY/DELIVERED attempt for this player. */
        CLAIM_IN_PROGRESS,
        /** A QUARANTINED attempt exists, or the claim-proof journal reports an inconsistent quarantine. */
        CLAIM_QUARANTINED,
        /**
         * FULFILLED with exactly one matching CLAIMED attempt and a CORE_CONFIRMED or PRUNED journal
         * original with identical {@code (attempt, entitlement, operation, player, payloadSha, saveGen,
         * savedDatSha)}.
         */
        FULFILLED_PROVEN,
        /**
         * FULFILLED with one matching CLAIMED attempt and a PROVEN_PENDING_CORE journal original:
         * Core confirmed but journal promotion/pruning is still pending. Not an anomaly.
         */
        FULFILLED_AWAITING_JOURNAL_CONFIRM,
        /**
         * FULFILLED without a single matching CLAIMED attempt, or with a missing/mismatched journal
         * original. Delivery success must never be reported for this state.
         */
        FULFILLED_UNPROVEN_ANOMALY,
        /** Entitlement CANCELLED or EXPIRED; does not affect the axis-1 charge verdict. */
        CANCELLED_OR_EXPIRED,
        /** Claim attempts or the claim-proof journal could not be read consistently. */
        DELIVERY_LOOKUP_UNAVAILABLE
    }

    public OperationInspectionResult {
        if (ledgerStatus == null) {
            throw new IllegalArgumentException("ledgerStatus must not be null");
        }
        if (deliveryStatus == null) {
            throw new IllegalArgumentException("deliveryStatus must not be null");
        }
        if (ledgerStatus != OperationLedgerStatus.COMMITTED_VERIFIED) {
            deliveryStatus = DeliveryProofStatus.NOT_APPLICABLE;
        }
    }

    /** Fail-closed hold result used when neither store can be read consistently. */
    public static OperationInspectionResult lookupUnavailable(String detailOrNull) {
        return new OperationInspectionResult(
                OperationLedgerStatus.LOOKUP_UNAVAILABLE,
                DeliveryProofStatus.NOT_APPLICABLE,
                null,
                null,
                null,
                detailOrNull);
    }

    /** Axis-2 lookup failure with a verified axis-1 verdict preserved. */
    public static OperationInspectionResult deliveryLookupUnavailable(
            String operationIdOrNull, String entitlementIdOrNull, String detailOrNull) {
        return new OperationInspectionResult(
                OperationLedgerStatus.COMMITTED_VERIFIED,
                DeliveryProofStatus.DELIVERY_LOOKUP_UNAVAILABLE,
                operationIdOrNull,
                entitlementIdOrNull,
                null,
                detailOrNull);
    }
}
