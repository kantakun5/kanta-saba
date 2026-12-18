package dev.fugu.contracts.blocks;

import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.EnumSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Objects;
import java.util.Set;

/**
 * Pure capability negotiation and permission-matrix predicates (B-233b design 5.2 / 5.4).
 *
 * <p>Negotiation is the intersection of the client-declared {@code caps} and the server's
 * tested capabilities, in canonical {@link BlockCapability#ORDER} order. Unknown or
 * duplicated capability names are rejected fail-closed. Whether {@code v1_base} appears
 * in the negotiated set is informational only: baseline frame permissions are governed
 * by the three orthogonal extension capabilities below.
 */
public final class BlockCapabilityNegotiation {
    private BlockCapabilityNegotiation() {}

    /** Negotiates from wire names. Rejects nulls, unknown names and duplicates. */
    public static Set<BlockCapability> negotiateWireNames(
            Collection<String> clientCaps, Collection<String> serverCaps) {
        return negotiate(parseWireNames(clientCaps, "client caps"), parseWireNames(serverCaps, "server caps"));
    }

    /** Negotiates from enum values. Rejects nulls and duplicates. */
    public static Set<BlockCapability> negotiate(
            Collection<BlockCapability> clientCaps, Collection<BlockCapability> serverCaps) {
        Objects.requireNonNull(clientCaps, "clientCaps");
        Objects.requireNonNull(serverCaps, "serverCaps");
        EnumSet<BlockCapability> client = toEnumSet(clientCaps, "clientCaps");
        EnumSet<BlockCapability> server = toEnumSet(serverCaps, "serverCaps");
        client.retainAll(server);
        return Collections.unmodifiableSet(client);
    }

    /** Ordered wire names for a negotiated set (canonical order, at most 8 entries). */
    public static List<String> toWireNames(Collection<BlockCapability> negotiated) {
        Objects.requireNonNull(negotiated, "negotiated");
        List<String> out = new ArrayList<>();
        for (BlockCapability cap : BlockCapability.ORDER) {
            if (negotiated.contains(cap)) {
                out.add(cap.wireName());
            }
        }
        if (out.size() > BlockCapability.MAX_NEGOTIATED_CAPS) {
            throw new IllegalArgumentException("negotiatedCaps exceeds 8 entries");
        }
        return List.copyOf(out);
    }

    /**
     * Parses and validates a wire capability list: at most 8 entries, allow-list names
     * only, no duplicates. Returns an unmodifiable set in canonical order.
     */
    public static Set<BlockCapability> parseWireNames(Collection<String> wireNames, String field) {
        Objects.requireNonNull(wireNames, field);
        if (wireNames.size() > BlockCapability.MAX_NEGOTIATED_CAPS) {
            throw new IllegalArgumentException(field + " exceeds 8 entries: " + wireNames.size());
        }
        Set<String> seen = new LinkedHashSet<>();
        EnumSet<BlockCapability> parsed = EnumSet.noneOf(BlockCapability.class);
        for (String name : wireNames) {
            BlockCapability cap = BlockCapability.fromWireName(name);
            if (!seen.add(name)) {
                throw new IllegalArgumentException(field + " contains duplicate capability: " + name);
            }
            parsed.add(cap);
        }
        return Collections.unmodifiableSet(parsed);
    }

    // ----- Permission matrix (design 5.2 table) -----

    /** {@code FBS1 server_hello} is the single exception: the direct reply to a valid {@code client_hello}. */
    public static boolean allowsServerHello(Set<BlockCapability> negotiated) {
        Objects.requireNonNull(negotiated, "negotiated");
        return true;
    }

    /** New {@code FBS1} studio frames require {@code v1_studio_v2}. */
    public static boolean allowsStudioV2S2cFrame(Set<BlockCapability> negotiated) {
        return has(negotiated, BlockCapability.V1_STUDIO_V2);
    }

    /** {@code FBM1 token_grant} requires {@code v1_token_grant}. */
    public static boolean allowsTokenGrant(Set<BlockCapability> negotiated) {
        return has(negotiated, BlockCapability.V1_TOKEN_GRANT);
    }

    /** {@code FBC1 chunk_snapshot_part} and extended {@code FBD1} require {@code v1_chunk_split}. */
    public static boolean allowsChunkSplitFrames(Set<BlockCapability> negotiated) {
        return has(negotiated, BlockCapability.V1_CHUNK_SPLIT);
    }

    /** Legacy single {@code chunk_snapshot} / {@code chunk_delta} are forbidden once split is negotiated. */
    public static boolean allowsLegacyChunkFrames(Set<BlockCapability> negotiated) {
        return !has(negotiated, BlockCapability.V1_CHUNK_SPLIT);
    }

    /** {@code FBS1 studio_error} may only be sent on a {@code v1_studio_v2} connection. */
    public static boolean allowsStudioError(Set<BlockCapability> negotiated) {
        return has(negotiated, BlockCapability.V1_STUDIO_V2);
    }

    public static boolean isChunkSplitNegotiated(Set<BlockCapability> negotiated) {
        return allowsChunkSplitFrames(negotiated);
    }

    public static boolean isStudioV2Negotiated(Set<BlockCapability> negotiated) {
        return allowsStudioV2S2cFrame(negotiated);
    }

    public static boolean isTokenGrantNegotiated(Set<BlockCapability> negotiated) {
        return allowsTokenGrant(negotiated);
    }

    private static boolean has(Set<BlockCapability> negotiated, BlockCapability cap) {
        Objects.requireNonNull(negotiated, "negotiated");
        return negotiated.contains(cap);
    }

    private static EnumSet<BlockCapability> toEnumSet(Collection<BlockCapability> caps, String field) {
        EnumSet<BlockCapability> set = EnumSet.noneOf(BlockCapability.class);
        for (BlockCapability cap : caps) {
            if (cap == null) {
                throw new IllegalArgumentException(field + " must not contain null");
            }
            if (!set.add(cap)) {
                throw new IllegalArgumentException(field + " contains duplicate capability: " + cap);
            }
        }
        return set;
    }
}
