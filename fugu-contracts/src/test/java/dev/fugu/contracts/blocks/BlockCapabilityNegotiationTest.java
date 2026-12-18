package dev.fugu.contracts.blocks;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.EnumSet;
import java.util.List;
import java.util.Set;
import org.junit.jupiter.api.Test;

class BlockCapabilityNegotiationTest {

    @Test
    void intersectionIsOrthogonal() {
        Set<BlockCapability> server = EnumSet.allOf(BlockCapability.class);
        assertEquals(Set.of(BlockCapability.V1_BASE),
                BlockCapabilityNegotiation.negotiateWireNames(List.of("v1_base"), List.of("v1_base", "v1_studio_v2")));
        assertEquals(Set.of(BlockCapability.V1_STUDIO_V2),
                BlockCapabilityNegotiation.negotiateWireNames(
                        List.of("v1_studio_v2"), List.of("v1_base", "v1_studio_v2")));
        assertEquals(Set.of(BlockCapability.V1_TOKEN_GRANT, BlockCapability.V1_STUDIO_V2),
                BlockCapabilityNegotiation.negotiateWireNames(
                        List.of("v1_token_grant", "v1_studio_v2"), List.of("v1_studio_v2", "v1_token_grant")));
        assertEquals(Set.of(), BlockCapabilityNegotiation.negotiateWireNames(List.of(), List.of("v1_base")));
        assertEquals(EnumSet.allOf(BlockCapability.class),
                BlockCapabilityNegotiation.negotiateWireNames(
                        List.of("v1_chunk_split", "v1_token_grant", "v1_studio_v2", "v1_base"),
                        List.of("v1_base", "v1_studio_v2", "v1_token_grant", "v1_chunk_split")));
        assertTrue(server.contains(BlockCapability.V1_CHUNK_SPLIT));
    }

    @Test
    void wireNamesUseCanonicalOrder() {
        Set<BlockCapability> negotiated = BlockCapabilityNegotiation.negotiateWireNames(
                List.of("v1_chunk_split", "v1_token_grant", "v1_base"),
                List.of("v1_base", "v1_token_grant", "v1_chunk_split"));
        assertEquals(List.of("v1_base", "v1_token_grant", "v1_chunk_split"),
                BlockCapabilityNegotiation.toWireNames(negotiated));
    }

    @Test
    void unknownDuplicateAndOversizedCapsAreRejected() {
        assertThrows(IllegalArgumentException.class,
                () -> BlockCapabilityNegotiation.parseWireNames(List.of("v1_nope"), "caps"));
        assertThrows(IllegalArgumentException.class,
                () -> BlockCapabilityNegotiation.parseWireNames(List.of("v1_base", "v1_base"), "caps"));
        assertThrows(IllegalArgumentException.class,
                () -> BlockCapabilityNegotiation.parseWireNames(
                        List.of("v1_base", "v1_base", "v1_base", "v1_base", "v1_base",
                                "v1_base", "v1_base", "v1_base", "v1_base"), "caps"));
        assertThrows(IllegalArgumentException.class,
                () -> BlockCapability.fromWireName("V1_BASE"));
        assertThrows(IllegalArgumentException.class,
                () -> BlockCapabilityNegotiation.negotiate(
                        List.of(BlockCapability.V1_BASE, BlockCapability.V1_BASE),
                        List.of(BlockCapability.V1_BASE)));
    }

    @Test
    void permissionMatrixMatchesDesignTable() {
        Set<BlockCapability> base = Set.of(BlockCapability.V1_BASE);
        Set<BlockCapability> studio = EnumSet.of(BlockCapability.V1_BASE, BlockCapability.V1_STUDIO_V2);
        Set<BlockCapability> token = EnumSet.of(BlockCapability.V1_BASE, BlockCapability.V1_TOKEN_GRANT);
        Set<BlockCapability> split = EnumSet.of(BlockCapability.V1_BASE, BlockCapability.V1_CHUNK_SPLIT);

        assertTrue(BlockCapabilityNegotiation.allowsServerHello(base));
        assertTrue(BlockCapabilityNegotiation.allowsServerHello(Set.of()));

        assertFalse(BlockCapabilityNegotiation.allowsStudioV2S2cFrame(base));
        assertTrue(BlockCapabilityNegotiation.allowsStudioV2S2cFrame(studio));
        assertFalse(BlockCapabilityNegotiation.allowsStudioV2S2cFrame(token));
        assertTrue(BlockCapabilityNegotiation.allowsStudioError(studio));
        assertFalse(BlockCapabilityNegotiation.allowsStudioError(base));

        assertTrue(BlockCapabilityNegotiation.allowsTokenGrant(token));
        assertFalse(BlockCapabilityNegotiation.allowsTokenGrant(studio));

        assertTrue(BlockCapabilityNegotiation.allowsChunkSplitFrames(split));
        assertFalse(BlockCapabilityNegotiation.allowsLegacyChunkFrames(split));
        assertTrue(BlockCapabilityNegotiation.allowsLegacyChunkFrames(studio));
        assertFalse(BlockCapabilityNegotiation.allowsChunkSplitFrames(token));
    }
}
