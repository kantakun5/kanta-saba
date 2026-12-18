package dev.fugu.life.ledger;

/** Full-row read model of one {@code mock_ledger_entries} row (spec 3.2.4). */
public record LedgerEntryRecord(
        String businessId,
        String entryKind,
        String businessConfirmId,
        String playerOperationId,
        boolean zeroNetConfirm,
        int committedAttemptNo,
        int committedFenceEpoch,
        String idempotencyKey,
        String beneficiaryUuid,
        String dayKey,
        String taxPolicyVersion,
        String deploymentId,
        long controlEpoch,
        long originStateVersion,
        Integer expectedMainJobsVersion,
        long grossMinor,
        long netMinor,
        long taxDeltaMinor,
        long treasuryMinor,
        long burnMinor,
        Long quotedMinor,
        String amountSetHash,
        String fingerprintSha256,
        String operationStatus) {
}
