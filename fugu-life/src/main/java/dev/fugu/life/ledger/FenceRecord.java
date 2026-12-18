package dev.fugu.life.ledger;

/** Full-row read model of one {@code mock_fence_registry} row (spec 3.2.4). */
public record FenceRecord(
        String businessId,
        String entryKind,
        String idempotencyKey,
        String beneficiaryUuid,
        int activeFenceEpoch,
        int activeAttemptNo,
        String dayKey,
        Long expiresAtMs,
        Long expiredObservedAtMs,
        String taxPolicyVersion,
        String deploymentId,
        long controlEpoch,
        long originStateVersion,
        Integer expectedMainJobsVersion,
        String amountSetHash,
        String fingerprintSha256,
        String state) {
}
