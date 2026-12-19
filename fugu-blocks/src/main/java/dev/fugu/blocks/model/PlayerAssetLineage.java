package dev.fugu.blocks.model;

import dev.fugu.contracts.blocks.CustomBlockContract;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;

/**
 * Player asset lineage encoding (B-233b design 3.3): the genesis fingerprint constant
 * and the versioned {@code asset_gen_v1} tracked-state string
 * ({@code v1|<gen>|<prevCommittedGen>|<lineageFingerprint64hex>}).
 *
 * <p>{@code GENESIS_LINEAGE_FINGERPRINT(actorUuid) =
 * SHA256("fugu_blocks:asset_gen_v1:genesis|" + canonicalLowerUuid)} — used for every
 * reservation created while the committed generation is still 0, including after
 * NO_EFFECT gaps, so a burned generation number never changes the lineage root.
 */
public final class PlayerAssetLineage {
    private PlayerAssetLineage() {}

    public static final String GENESIS_FINGERPRINT_DOMAIN = "fugu_blocks:asset_gen_v1:genesis|";
    public static final String ASSET_GEN_PREFIX = "v1|";

    /** Decoded {@code asset_gen_v1} tracked state. */
    public record AssetGenV1(long gen, long prevCommittedGen, String lineageFingerprint) {
        public AssetGenV1 {
            if (gen < 1) {
                throw new IllegalArgumentException("gen must be >= 1");
            }
            if (prevCommittedGen < 0 || prevCommittedGen >= gen) {
                throw new IllegalArgumentException("prevCommittedGen must be in 0..gen-1");
            }
            if (!CustomBlockContract.isValidSha256(lineageFingerprint)) {
                throw new IllegalArgumentException("lineageFingerprint must be 64 lowercase hex");
            }
        }
    }

    /** Actor-specific immutable genesis lineage fingerprint (lowercase hex SHA-256). */
    public static String genesisFingerprint(String canonicalLowerUuid) {
        if (!CustomBlockContract.isValidCanonicalUuid(canonicalLowerUuid)) {
            throw new IllegalArgumentException("actorUuid must be a canonical lowercase UUID");
        }
        return sha256Hex((GENESIS_FINGERPRINT_DOMAIN + canonicalLowerUuid).getBytes(StandardCharsets.UTF_8));
    }

    /** Fixed {@code asset_gen_v1} encoding: {@code v1|<gen>|<prevCommittedGen>|<fingerprint>}. */
    public static String encodeAssetGenV1(long gen, long prevCommittedGen, String lineageFingerprint) {
        AssetGenV1 parsed = new AssetGenV1(gen, prevCommittedGen, lineageFingerprint);
        return ASSET_GEN_PREFIX + parsed.gen() + "|" + parsed.prevCommittedGen()
                + "|" + parsed.lineageFingerprint();
    }

    /** Strict parse of the fixed encoding; any deviation is rejected. */
    public static AssetGenV1 parseAssetGenV1(String encoded) {
        if (encoded == null || !encoded.startsWith(ASSET_GEN_PREFIX)) {
            throw new IllegalArgumentException("asset_gen_v1 must start with v1|");
        }
        String[] parts = encoded.split("\\|", -1);
        if (parts.length != 4 || !"v1".equals(parts[0])) {
            throw new IllegalArgumentException("asset_gen_v1 must have 4 pipe-separated fields");
        }
        long gen = parseCanonicalNonNegative(parts[1], "gen");
        long prev = parseCanonicalNonNegative(parts[2], "prevCommittedGen");
        return new AssetGenV1(gen, prev, parts[3]);
    }

    public static String sha256Hex(byte[] bytes) {
        try {
            byte[] digest = MessageDigest.getInstance("SHA-256").digest(bytes);
            return HexFormat.of().formatHex(digest);
        } catch (NoSuchAlgorithmException ex) {
            throw new IllegalStateException(ex);
        }
    }

    private static long parseCanonicalNonNegative(String text, String field) {
        if (text == null || text.isEmpty()) {
            throw new IllegalArgumentException(field + " must be a canonical decimal");
        }
        for (int i = 0; i < text.length(); i++) {
            char c = text.charAt(i);
            if (c < '0' || c > '9') {
                throw new IllegalArgumentException(field + " must be ASCII digits only: " + text);
            }
        }
        if (text.length() > 1 && text.charAt(0) == '0') {
            throw new IllegalArgumentException(field + " must not have leading zeroes: " + text);
        }
        try {
            return Long.parseLong(text);
        } catch (NumberFormatException ex) {
            throw new IllegalArgumentException(field + " out of range: " + text);
        }
    }
}
