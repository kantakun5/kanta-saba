package dev.fugu.api.delivery;

import dev.fugu.contracts.control.ControlContext;
import dev.fugu.contracts.ids.ClaimAttemptId;
import dev.fugu.contracts.ids.EntitlementId;
import java.util.Objects;

/**
 * HMAC-sealed Core confirmation token for one physically proven claim (B-238 design §3.4.5).
 *
 * <p>Only Core's internal {@code OperationAuthorizationCore.issueClaimProofToken} may mint this
 * token, and only after the claim-proof journal holds a {@code PROVEN_PENDING_CORE} original whose
 * saved {@code .dat} image satisfies all four read-back conditions for the current restore
 * generation. {@code DeliveryService.completeClaimAsync} verifies the seal inside the Core writer
 * TX; a reservation token or a caller-fabricated record can never substitute for it.
 */
public record ClaimProofToken(
        String playerUuid,
        EntitlementId entitlementId,
        ClaimAttemptId claimAttemptId,
        String operationId,
        String payloadSha256,
        long saveGeneration,
        String savedDatSha256,
        String restoreCheckpointId,
        String datasetFingerprintSha256,
        long expiresAtMs,
        String sealHex) {

    /**
     * Evidence request handed to Core for token issuance. Carries the read-back facts observed on
     * the authoritative {@code .dat} image; Core re-verifies them against the journal original and
     * the current restore ledger before sealing.
     */
    public record ProofRequest(
            String playerUuid,
            EntitlementId entitlementId,
            ClaimAttemptId claimAttemptId,
            String operationId,
            String payloadSha256,
            long saveGeneration,
            String savedDatSha256,
            String restoreCheckpointId,
            String datasetFingerprintSha256,
            ControlContext controlContext) {

        public ProofRequest {
            playerUuid = requireText(playerUuid, "playerUuid");
            Objects.requireNonNull(entitlementId, "entitlementId");
            Objects.requireNonNull(claimAttemptId, "claimAttemptId");
            operationId = requireText(operationId, "operationId");
            payloadSha256 = requireText(payloadSha256, "payloadSha256");
            if (saveGeneration < 0L) {
                throw new IllegalArgumentException("saveGeneration must be >= 0");
            }
            savedDatSha256 = requireText(savedDatSha256, "savedDatSha256");
            restoreCheckpointId = requireText(restoreCheckpointId, "restoreCheckpointId");
            datasetFingerprintSha256 = requireText(datasetFingerprintSha256, "datasetFingerprintSha256");
            Objects.requireNonNull(controlContext, "controlContext");
        }
    }

    public ClaimProofToken {
        playerUuid = requireText(playerUuid, "playerUuid");
        Objects.requireNonNull(entitlementId, "entitlementId");
        Objects.requireNonNull(claimAttemptId, "claimAttemptId");
        operationId = requireText(operationId, "operationId");
        payloadSha256 = requireText(payloadSha256, "payloadSha256");
        if (saveGeneration < 0L) {
            throw new IllegalArgumentException("saveGeneration must be >= 0");
        }
        savedDatSha256 = requireText(savedDatSha256, "savedDatSha256");
        restoreCheckpointId = requireText(restoreCheckpointId, "restoreCheckpointId");
        datasetFingerprintSha256 = requireText(datasetFingerprintSha256, "datasetFingerprintSha256");
        if (expiresAtMs <= 0L) {
            throw new IllegalArgumentException("expiresAtMs must be positive");
        }
        sealHex = requireText(sealHex, "sealHex");
    }

    /** A proof token is valid while {@code nowMs <= expiresAtMs}. */
    public boolean isExpiredAt(long nowMs) {
        return nowMs > expiresAtMs;
    }

    /** Whether this token binds exactly the given attempt/entitlement/operation triple. */
    public boolean binds(EntitlementId entitlementId, ClaimAttemptId claimAttemptId, String operationId) {
        return this.entitlementId.equals(entitlementId)
                && this.claimAttemptId.equals(claimAttemptId)
                && this.operationId.equals(operationId);
    }

    private static String requireText(String value, String field) {
        if (value == null || value.isBlank()) {
            throw new IllegalArgumentException(field + " must not be blank");
        }
        return value;
    }
}
