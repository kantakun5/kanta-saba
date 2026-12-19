package dev.fugu.api.operation;

import java.util.Objects;

/**
 * HMAC-sealed, single-contract operation authorization token (B-238 design §3.1).
 *
 * <p>Issued only by Core ({@code OperationAuthorizationCore}) under a per-boot secret. The token
 * binds the scope, contract kind, idempotency key, player, expected payload hash, provider epoch,
 * and control epoch, and carries an expiry so the Core writer re-verifies every binding at the
 * single linearization point (TX begin). {@code sealHex} is the HMAC-SHA256 seal; callers must
 * treat the token as opaque and never construct one themselves.
 */
public record AuthorizedOperationToken(
        OperationAuthScope scope,
        String contractKind,
        String idempotencyKey,
        String playerId,
        String expectedPayloadHash,
        String providerIdOrNull,
        long expectedProviderEpoch,
        long expectedCoreControlEpoch,
        long expiresAtMs,
        String sealHex) {

    public AuthorizedOperationToken {
        Objects.requireNonNull(scope, "scope");
        contractKind = requireText(contractKind, "contractKind");
        idempotencyKey = requireText(idempotencyKey, "idempotencyKey");
        playerId = requireText(playerId, "playerId");
        expectedPayloadHash = requireText(expectedPayloadHash, "expectedPayloadHash");
        if (expectedProviderEpoch < 0L) {
            throw new IllegalArgumentException("expectedProviderEpoch must be >= 0");
        }
        if (expectedCoreControlEpoch < 0L) {
            throw new IllegalArgumentException("expectedCoreControlEpoch must be >= 0");
        }
        if (expiresAtMs <= 0L) {
            throw new IllegalArgumentException("expiresAtMs must be positive");
        }
        sealHex = requireText(sealHex, "sealHex");
    }

    /** A token is valid while {@code nowMs <= expiresAtMs} (design §3.1 TX-begin re-verification). */
    public boolean isExpiredAt(long nowMs) {
        return nowMs > expiresAtMs;
    }

    /** Whether the control/provider epochs bound at issue time still match the Core registry. */
    public boolean epochsMatch(long currentCoreControlEpoch, long currentProviderEpoch) {
        return expectedCoreControlEpoch == currentCoreControlEpoch
                && expectedProviderEpoch == currentProviderEpoch;
    }

    private static String requireText(String value, String field) {
        if (value == null || value.isBlank()) {
            throw new IllegalArgumentException(field + " must not be blank");
        }
        return value;
    }
}
