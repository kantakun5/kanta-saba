package dev.fugu.companion.bridge;

/**
 * Distinguished configuration-phase rejection reasons (world join must not proceed).
 */
public enum HandshakeRejectReason {
    MISSING_MOD,
    TIMEOUT,
    VERSION_MISMATCH,
    PROTOCOL_MISMATCH,
    FEATURE_MISMATCH,
    CLIENT_CONTRACT_MISMATCH,
    NONCE_MISMATCH,
    MALFORMED_PAYLOAD
}
