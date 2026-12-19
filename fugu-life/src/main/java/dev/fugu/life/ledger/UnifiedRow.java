package dev.fugu.life.ledger;

import java.util.Objects;

/**
 * Unified {@code row} view of {@code life_pending_switches} / {@code life_payout_outbox}
 * (spec 3.2.4 mapping table), shared by procedures A/B/C and the 6-item checks.
 * {@code entryKind} is {@code PAID_SWITCH_SINK} for switches and {@code PAYOUT} for payouts;
 * amount fields of a switch are all zero with {@code quotedMinor} set (payouts invert this).
 */
public record UnifiedRow(
        String entryKind,
        String businessId,
        String idempotencyKey,
        String playerUuid,
        String dayKey,
        Long expiresAtMs,
        Integer expectedMainJobsVersion,
        Long quotedMinor,
        long grossMinor,
        long netMinor,
        long taxDeltaMinor,
        long treasuryMinor,
        long burnMinor,
        String taxPolicyVersion,
        String deploymentId,
        long controlEpoch,
        long originStateVersion,
        String amountSetHash,
        String fingerprintSha256,
        String status,
        int attemptNo,
        int attemptCount,
        int fenceEpoch,
        Long inFlightRecordedAtMs,
        Long dispatchedAtMs,
        Integer quoteBootEpoch) {

    public UnifiedRow {
        Objects.requireNonNull(entryKind, "entryKind");
        Objects.requireNonNull(businessId, "businessId");
        Objects.requireNonNull(idempotencyKey, "idempotencyKey");
        Objects.requireNonNull(playerUuid, "playerUuid");
        Objects.requireNonNull(dayKey, "dayKey");
        Objects.requireNonNull(taxPolicyVersion, "taxPolicyVersion");
        Objects.requireNonNull(deploymentId, "deploymentId");
        Objects.requireNonNull(amountSetHash, "amountSetHash");
        Objects.requireNonNull(fingerprintSha256, "fingerprintSha256");
        Objects.requireNonNull(status, "status");
    }

    public boolean isPaidSwitchSink() {
        return "PAID_SWITCH_SINK".equals(entryKind);
    }
}
