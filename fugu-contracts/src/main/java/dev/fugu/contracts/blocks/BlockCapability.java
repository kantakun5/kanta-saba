package dev.fugu.contracts.blocks;

import java.util.List;
import java.util.Set;

/**
 * Block Studio wire capabilities for the bidirectional {@code client_hello} &harr;
 * {@code server_hello} negotiation (B-233b design section 5.2).
 *
 * <p>The matrix is orthogonal: {@code v1_base} is the always-available baseline and the
 * three extension capabilities ({@code v1_studio_v2}, {@code v1_token_grant},
 * {@code v1_chunk_split}) can be negotiated independently, alone or in any combination.
 * A capability that was not negotiated must never cause a single frame to be sent.
 */
public enum BlockCapability {
    V1_BASE("v1_base"),
    V1_STUDIO_V2("v1_studio_v2"),
    V1_TOKEN_GRANT("v1_token_grant"),
    V1_CHUNK_SPLIT("v1_chunk_split");

    /** Canonical negotiation order used on the wire (enum declaration order). */
    public static final List<BlockCapability> ORDER = List.of(values());

    /** Wire names accepted in {@code caps} / {@code negotiatedCaps} lists. */
    public static final Set<String> ALLOWED_WIRE_NAMES =
            Set.of("v1_base", "v1_studio_v2", "v1_token_grant", "v1_chunk_split");

    /** Maximum {@code negotiatedCaps} entries on the wire (design 5.2 table). */
    public static final int MAX_NEGOTIATED_CAPS = 8;

    private final String wireName;

    BlockCapability(String wireName) {
        this.wireName = wireName;
    }

    public String wireName() {
        return wireName;
    }

    public static BlockCapability fromWireName(String wireName) {
        if (wireName == null) {
            throw new IllegalArgumentException("capability wire name must not be null");
        }
        for (BlockCapability cap : values()) {
            if (cap.wireName.equals(wireName)) {
                return cap;
            }
        }
        throw new IllegalArgumentException("unknown block capability: " + wireName);
    }

    public static boolean isAllowedWireName(String wireName) {
        return wireName != null && ALLOWED_WIRE_NAMES.contains(wireName);
    }
}
