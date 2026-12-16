package dev.fugu.life.ledger;

/** Full-row read model of one {@code mock_absent_proofs} row (spec 3.2.4, issuer MockLedgerAuthority). */
public record AbsentProofRecord(
        String proofId,
        String issuer,
        String businessId,
        String entryKind,
        String idempotencyKey,
        String beneficiaryUuid,
        int terminatedAttemptNo,
        int fencedEpoch,
        int nextFenceEpoch,
        String dayKey,
        String taxPolicyVersion,
        String deploymentId,
        long controlEpoch,
        long originStateVersion,
        Integer expectedMainJobsVersion,
        String amountSetHash,
        String fingerprintSha256,
        String proofState,
        boolean consumed) {
}
