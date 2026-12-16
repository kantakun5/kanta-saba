package dev.fugu.api.entitlement;

import java.nio.charset.StandardCharsets;
import java.security.InvalidKeyException;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import java.util.Objects;
import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;

/**
 * Core-verified immutable item payload for one equipment unit (B-238 design §3.3).
 *
 * <p>Minted only by {@link MailboxItemPayloadVerifier#verifyItem} after the exact material, item
 * model, mandatory PDC identity (including the board instrument and dummy origin when present),
 * current {@code DataVersion}, and the {@code EntitlementItemPayload} decode/re-encode round trip
 * all match. The {@code itemSeal} is the Core HMAC seal over the canonical payload; quote and
 * order rows persist {@code canonicalPayloadJson}/{@code payloadSha256} so Phase B/C payloads are
 * byte-identical by construction.
 */
public record VerifiedItemPayload(
        int contractVersion,
        int serverDataVersion,
        String equipmentKey,
        String optionArg,
        String canonicalPayloadJson,
        String payloadSha256,
        String itemSeal) {

    /** The only accepted verified-payload contract version (design §3.3). */
    public static final int CONTRACT_VERSION = 1;

    public VerifiedItemPayload {
        if (contractVersion != CONTRACT_VERSION) {
            throw new IllegalArgumentException(
                    "contractVersion must be " + CONTRACT_VERSION + ": " + contractVersion);
        }
        if (serverDataVersion <= 0) {
            throw new IllegalArgumentException("serverDataVersion must be positive");
        }
        equipmentKey = requireText(equipmentKey, "equipmentKey");
        optionArg = Objects.requireNonNull(optionArg, "optionArg");
        canonicalPayloadJson = requireText(canonicalPayloadJson, "canonicalPayloadJson");
        payloadSha256 = requireText(payloadSha256, "payloadSha256");
        itemSeal = requireText(itemSeal, "itemSeal");
    }

    /** Convenience factory for the current contract version. */
    public static VerifiedItemPayload of(
            int serverDataVersion,
            String equipmentKey,
            String optionArg,
            String canonicalPayloadJson,
            String payloadSha256,
            String itemSeal) {
        return new VerifiedItemPayload(
                CONTRACT_VERSION, serverDataVersion, equipmentKey, optionArg,
                canonicalPayloadJson, payloadSha256, itemSeal);
    }

    /**
     * The single canonical HMAC formula for {@code itemSeal} (design §3.3), shared by the Paper
     * verifier that mints the payload and the Core writer paths that re-verify it at TX begin:
     * {@code HMAC-SHA256(secret, "verified-item" | contractVersion | serverDataVersion |
     * equipmentKey | optionArg | payloadSha256 | canonicalPayloadJson)} as lowercase hex.
     */
    public static String computeItemSeal(
            byte[] secret,
            int serverDataVersion,
            String equipmentKey,
            String optionArg,
            String canonicalPayloadJson,
            String payloadSha256) {
        Objects.requireNonNull(secret, "secret");
        if (secret.length == 0) {
            throw new IllegalArgumentException("seal secret must not be empty");
        }
        String input = String.join(
                "|",
                "verified-item",
                String.valueOf(CONTRACT_VERSION),
                String.valueOf(serverDataVersion),
                equipmentKey,
                optionArg,
                payloadSha256,
                canonicalPayloadJson);
        try {
            Mac mac = Mac.getInstance("HmacSHA256");
            mac.init(new SecretKeySpec(secret, "HmacSHA256"));
            return HexFormat.of().formatHex(mac.doFinal(input.getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException | InvalidKeyException ex) {
            throw new IllegalStateException("HMAC-SHA256 unavailable", ex);
        }
    }

    /** Recomputes this payload's seal under {@code secret}; {@code null}/empty secrets never verify. */
    public String computeSeal(byte[] secret) {
        if (secret == null || secret.length == 0) {
            return null;
        }
        return computeItemSeal(
                secret, serverDataVersion, equipmentKey, optionArg, canonicalPayloadJson, payloadSha256);
    }

    /**
     * Constant-time verification of {@code itemSeal} against {@code secret}. A {@code null}/empty
     * secret or a blank/mismatched seal always fails closed; callers that have no secret wired
     * must gate on their own configured-secret check instead of treating {@code false} here as a
     * reason to skip verification.
     */
    public boolean verifySeal(byte[] secret) {
        if (secret == null || secret.length == 0 || itemSeal == null || itemSeal.isBlank()) {
            return false;
        }
        String expected = computeSeal(secret);
        byte[] expectedBytes = expected.getBytes(StandardCharsets.UTF_8);
        byte[] actualBytes = normalizedSealHex().getBytes(StandardCharsets.UTF_8);
        if (expectedBytes.length != actualBytes.length) {
            return false;
        }
        int diff = 0;
        for (int i = 0; i < expectedBytes.length; i++) {
            diff |= expectedBytes[i] ^ actualBytes[i];
        }
        return diff == 0;
    }

    private String normalizedSealHex() {
        return itemSeal.trim().toLowerCase(java.util.Locale.ROOT);
    }

    private static String requireText(String value, String field) {
        if (value == null || value.isBlank()) {
            throw new IllegalArgumentException(field + " must not be blank");
        }
        return value;
    }
}
