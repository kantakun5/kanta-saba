package dev.fugu.contracts.blocks;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayList;
import java.util.EnumSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.junit.jupiter.api.Test;

class BlockWireMessagesV2Test {
    private static final String SHA = "a".repeat(64);
    private static final Set<BlockCapability> BASE = Set.of(BlockCapability.V1_BASE);
    private static final Set<BlockCapability> STUDIO =
            EnumSet.of(BlockCapability.V1_BASE, BlockCapability.V1_STUDIO_V2);
    private static final Set<BlockCapability> TOKEN =
            EnumSet.of(BlockCapability.V1_BASE, BlockCapability.V1_TOKEN_GRANT);
    private static final Set<BlockCapability> SPLIT =
            EnumSet.of(BlockCapability.V1_BASE, BlockCapability.V1_CHUNK_SPLIT);

    private static byte[] studioFrame(Map<String, Object> map) {
        return BlockWireProtocol.encodeFrame(BlockWireChannel.STUDIO_S2C, map);
    }

    // ----- server_hello -----

    @Test
    void serverHelloRoundTripIsTheUnnegotiatedException() {
        BlockWireMessagesV2.ServerHelloMessage message = new BlockWireMessagesV2.ServerHelloMessage(
                "req-1", 5L, 1, EnumSet.of(BlockCapability.V1_BASE, BlockCapability.V1_STUDIO_V2));
        byte[] frame = BlockWireMessagesV2.encodeServerHello(message);
        assertEquals(message, BlockWireMessagesV2.decodeServerHello(frame));
        // Also reachable through the unified V2 dispatch on a bare-base connection.
        assertEquals(message, BlockWireMessagesV2.decodeStudioFrameV2(frame, BASE));
    }

    @Test
    void serverHelloRejectsBadCapsAndVersion() {
        assertThrows(IllegalArgumentException.class, () -> new BlockWireMessagesV2.ServerHelloMessage(
                "r", 1L, 2, Set.of(BlockCapability.V1_BASE)));
        assertThrows(IllegalArgumentException.class, () -> new BlockWireMessagesV2.ServerHelloMessage(
                "r", 0L, 1, Set.of(BlockCapability.V1_BASE)));
        Map<String, Object> dup = new LinkedHashMap<>();
        dup.put("kind", "server_hello");
        dup.put("requestId", "r");
        dup.put("connectionEpoch", 1L);
        dup.put("protocolVersion", 1L);
        dup.put("negotiatedCaps", List.of("v1_base", "v1_base"));
        assertThrows(IllegalArgumentException.class,
                () -> BlockWireMessagesV2.decodeServerHello(studioFrame(dup)));
        Map<String, Object> unknown = new LinkedHashMap<>(dup);
        unknown.put("negotiatedCaps", List.of("v9_future"));
        assertThrows(IllegalArgumentException.class,
                () -> BlockWireMessagesV2.decodeServerHello(studioFrame(unknown)));
    }

    // ----- draft_state / order_quote / order_result / script_validation -----

    @Test
    void draftStateRoundTripRequiresStudioV2() {
        BlockWireMessagesV2.DraftStateMessage message = new BlockWireMessagesV2.DraftStateMessage(
                "req-2", "draft-1", 3L, 4L, "worker-req-9", "running", 1_800_000_000L, 2);
        byte[] frame = BlockWireMessagesV2.encodeDraftState(message);
        assertEquals(message, BlockWireMessagesV2.decodeDraftState(frame, STUDIO));
        assertThrows(IllegalArgumentException.class, () -> BlockWireMessagesV2.decodeDraftState(frame, BASE));
        assertThrows(IllegalArgumentException.class, () -> new BlockWireMessagesV2.DraftStateMessage(
                "r", "d", 0L, 0L, null, "bogus", 0L, 0));
        assertThrows(IllegalArgumentException.class, () -> new BlockWireMessagesV2.DraftStateMessage(
                "r", "d", 0L, 0L, null, "ready", 0L, 33));
    }

    private static BlockWireMessagesV2.OrderQuoteMessage registerQuote() {
        return new BlockWireMessagesV2.OrderQuoteMessage(
                "req-q", "quote-1", BlockOrderKind.REGISTER_PAID, "my-block-1", 0L, 16,
                150_000L, "fugu_coin", null, 0, "EXPLICIT_CLAIM_ONLY", 1_800_000_000L, SHA);
    }

    @Test
    void orderQuoteRoundTripsAndKindRulesHold() {
        BlockWireMessagesV2.OrderQuoteMessage message = registerQuote();
        byte[] frame = BlockWireMessagesV2.encodeOrderQuote(message);
        assertEquals(message, BlockWireMessagesV2.decodeOrderQuote(frame, STUDIO));
        assertThrows(IllegalArgumentException.class, () -> BlockWireMessagesV2.decodeOrderQuote(frame, BASE));

        BlockWireMessagesV2.OrderQuoteMessage material = new BlockWireMessagesV2.OrderQuoteMessage(
                "req-q2", "quote-2", BlockOrderKind.MASS_PRODUCE_MATERIAL, "my-block-1", 2L, 64,
                0L, "fugu_coin", "minecraft:oak_planks", 64, "EXPLICIT_CLAIM_ONLY", 1_800_000_000L, SHA);
        assertEquals(material, BlockWireMessagesV2.decodeOrderQuote(
                BlockWireMessagesV2.encodeOrderQuote(material), STUDIO));

        // Quantity mismatch for the kind.
        assertThrows(IllegalArgumentException.class, () -> new BlockWireMessagesV2.OrderQuoteMessage(
                "r", "q", BlockOrderKind.REGISTER_PAID, "my-block-1", 0L, 64,
                150_000L, "fugu_coin", null, 0, "EXPLICIT_CLAIM_ONLY", 0L, SHA));
        // Amount over the public cap.
        assertThrows(IllegalArgumentException.class, () -> new BlockWireMessagesV2.OrderQuoteMessage(
                "r", "q", BlockOrderKind.CATALOG_BUY_PAID, "my-block-1", 0L, 64,
                10_000_000_001L, "fugu_coin", null, 0, "EXPLICIT_CLAIM_ONLY", 0L, SHA));
        // Wrong currency / delivery mode / pipe in quoteId / material on a coin kind.
        assertThrows(IllegalArgumentException.class, () -> new BlockWireMessagesV2.OrderQuoteMessage(
                "r", "q", BlockOrderKind.REGISTER_PAID, "my-block-1", 0L, 16,
                150_000L, "other_coin", null, 0, "EXPLICIT_CLAIM_ONLY", 0L, SHA));
        assertThrows(IllegalArgumentException.class, () -> new BlockWireMessagesV2.OrderQuoteMessage(
                "r", "q", BlockOrderKind.REGISTER_PAID, "my-block-1", 0L, 16,
                150_000L, "fugu_coin", null, 0, "INSTANT", 0L, SHA));
        assertThrows(IllegalArgumentException.class, () -> new BlockWireMessagesV2.OrderQuoteMessage(
                "r", "q|bad", BlockOrderKind.REGISTER_PAID, "my-block-1", 0L, 16,
                150_000L, "fugu_coin", null, 0, "EXPLICIT_CLAIM_ONLY", 0L, SHA));
        assertThrows(IllegalArgumentException.class, () -> new BlockWireMessagesV2.OrderQuoteMessage(
                "r", "q", BlockOrderKind.MASS_PRODUCE_COIN, "my-block-1", 0L, 64,
                10_000L, "fugu_coin", "minecraft:oak_planks", 64, "EXPLICIT_CLAIM_ONLY", 0L, SHA));

        // Kind-fixed amounts (P2-20, mirroring the block_orders DDL CHECK).
        // REGISTER_PAID tiers: 150000 / 250000 / 350000 only.
        for (long tier : new long[] {150_000L, 250_000L, 350_000L}) {
            BlockWireMessagesV2.OrderQuoteMessage tierQuote = new BlockWireMessagesV2.OrderQuoteMessage(
                    "r", "q-tier", BlockOrderKind.REGISTER_PAID, "my-block-1", 0L, 16,
                    tier, "fugu_coin", null, 0, "EXPLICIT_CLAIM_ONLY", 0L, SHA);
            assertEquals(tier, tierQuote.amountMinor());
        }
        for (long badAmount : new long[] {0L, 100_000L, 150_001L, 200_000L}) {
            assertThrows(IllegalArgumentException.class, () -> new BlockWireMessagesV2.OrderQuoteMessage(
                    "r", "q", BlockOrderKind.REGISTER_PAID, "my-block-1", 0L, 16,
                    badAmount, "fugu_coin", null, 0, "EXPLICIT_CLAIM_ONLY", 0L, SHA));
        }
        // MASS_PRODUCE_COIN fixed at 10000.
        assertThrows(IllegalArgumentException.class, () -> new BlockWireMessagesV2.OrderQuoteMessage(
                "r", "q", BlockOrderKind.MASS_PRODUCE_COIN, "my-block-1", 0L, 64,
                9_999L, "fugu_coin", null, 0, "EXPLICIT_CLAIM_ONLY", 0L, SHA));
        // MASS_PRODUCE_MATERIAL / CATALOG_BUY_FREE fixed at 0.
        assertThrows(IllegalArgumentException.class, () -> new BlockWireMessagesV2.OrderQuoteMessage(
                "r", "q", BlockOrderKind.MASS_PRODUCE_MATERIAL, "my-block-1", 0L, 64,
                1L, "fugu_coin", "minecraft:oak_planks", 64, "EXPLICIT_CLAIM_ONLY", 0L, SHA));
        assertThrows(IllegalArgumentException.class, () -> new BlockWireMessagesV2.OrderQuoteMessage(
                "r", "q", BlockOrderKind.CATALOG_BUY_FREE, "my-block-1", 0L, 64,
                1L, "fugu_coin", null, 0, "EXPLICIT_CLAIM_ONLY", 0L, SHA));
        // CATALOG_BUY_PAID strictly positive; zero rejected, positive accepted.
        assertThrows(IllegalArgumentException.class, () -> new BlockWireMessagesV2.OrderQuoteMessage(
                "r", "q", BlockOrderKind.CATALOG_BUY_PAID, "my-block-1", 0L, 64,
                0L, "fugu_coin", null, 0, "EXPLICIT_CLAIM_ONLY", 0L, SHA));
        BlockWireMessagesV2.OrderQuoteMessage paid = new BlockWireMessagesV2.OrderQuoteMessage(
                "r", "q-paid", BlockOrderKind.CATALOG_BUY_PAID, "my-block-1", 0L, 64,
                1L, "fugu_coin", null, 0, "EXPLICIT_CLAIM_ONLY", 0L, SHA);
        assertEquals(paid, BlockWireMessagesV2.decodeOrderQuote(
                BlockWireMessagesV2.encodeOrderQuote(paid), STUDIO));
    }

    @Test
    void orderResultAndScriptValidationRoundTrip() {
        BlockWireMessagesV2.OrderResultMessage result = new BlockWireMessagesV2.OrderResultMessage(
                "req-r", "order-1", "quote-1", BlockOrderStatus.PAID_PENDING_DELIVERY, true);
        assertEquals(result, BlockWireMessagesV2.decodeOrderResult(
                BlockWireMessagesV2.encodeOrderResult(result), STUDIO));
        assertThrows(IllegalArgumentException.class, () -> BlockWireMessagesV2.decodeOrderResult(
                BlockWireMessagesV2.encodeOrderResult(result), BASE));

        BlockWireMessagesV2.ScriptValidationMessage validation = new BlockWireMessagesV2.ScriptValidationMessage(
                "req-v", "draft-1", 2L, 3L, false, false, List.of("INVALID_SCRIPT_COMBINATION"));
        assertEquals(validation, BlockWireMessagesV2.decodeScriptValidation(
                BlockWireMessagesV2.encodeScriptValidation(validation), STUDIO));
        assertThrows(IllegalArgumentException.class, () -> new BlockWireMessagesV2.ScriptValidationMessage(
                "r", "d", 0L, 0L, true, true, new ArrayList<>(java.util.Collections.nCopies(33, "reason"))));
    }

    // ----- studio_error -----

    @Test
    void studioErrorDetailAllowListPairing() {
        Object[][] valid = {
            {CustomBlockErrorCode.SCRIPT_INVALID, "INVALID_SCRIPT_COMBINATION"},
            {CustomBlockErrorCode.UNSUPPORTED_PHYSICS, "INCOMPATIBLE_SCRIPT_PHYSICS"},
            {CustomBlockErrorCode.WIRE_RESYNC_REQUIRED, "CAPABILITY_REQUIRED"},
            {CustomBlockErrorCode.WIRE_RESYNC_REQUIRED, "SYNC_SUSPENDED_UNRECOVERABLE"},
            {CustomBlockErrorCode.FORBIDDEN, "PAID_CATALOG_HOLD_DISABLED_UNPROVED"},
            {CustomBlockErrorCode.FORBIDDEN, "SELF_PURCHASE_USE_MASS_PRODUCE"},
            {CustomBlockErrorCode.TRANSFER_REVISION_CONFLICT, "REQUOTE_REQUIRED"},
            {CustomBlockErrorCode.DRAFT_REVISION_CONFLICT, "REQUOTE_REQUIRED"},
            {CustomBlockErrorCode.BLOCK_UNKNOWN_STATE, "WORLD_ASSET_UNPROVED"},
            {CustomBlockErrorCode.FORBIDDEN, "OPERATION_CLOSED_FAIL_CLOSED"},
        };
        for (Object[] pair : valid) {
            BlockWireMessagesV2.StudioErrorMessage message = new BlockWireMessagesV2.StudioErrorMessage(
                    "req-e", (CustomBlockErrorCode) pair[0], (String) pair[1]);
            assertEquals(message, BlockWireMessagesV2.decodeStudioError(
                    BlockWireMessagesV2.encodeStudioError(message), STUDIO));
        }
        // No detail is always allowed with an existing error code.
        BlockWireMessagesV2.StudioErrorMessage bare = new BlockWireMessagesV2.StudioErrorMessage(
                "req-e", CustomBlockErrorCode.TIMEOUT, null);
        assertEquals(bare, BlockWireMessagesV2.decodeStudioError(
                BlockWireMessagesV2.encodeStudioError(bare), STUDIO));
        // Cross-paired and unknown details are rejected at construction.
        assertThrows(IllegalArgumentException.class, () -> new BlockWireMessagesV2.StudioErrorMessage(
                "r", CustomBlockErrorCode.SCRIPT_INVALID, "CAPABILITY_REQUIRED"));
        assertThrows(IllegalArgumentException.class, () -> new BlockWireMessagesV2.StudioErrorMessage(
                "r", CustomBlockErrorCode.FORBIDDEN, "SOME_FREE_TEXT"));
        // Unknown error names are rejected at decode.
        Map<String, Object> forged = new LinkedHashMap<>();
        forged.put("kind", "studio_error");
        forged.put("requestId", "r");
        forged.put("error", "NOT_A_CODE");
        assertThrows(IllegalArgumentException.class,
                () -> BlockWireMessagesV2.decodeStudioError(studioFrame(forged), STUDIO));
        // Without v1_studio_v2 the frame must never be sent/accepted.
        assertThrows(IllegalArgumentException.class, () -> BlockWireMessagesV2.decodeStudioError(
                BlockWireMessagesV2.encodeStudioError(bare), TOKEN));
    }

    @Test
    void unifiedDispatchKeepsLegacyKindsWorking() {
        BlockWireMessages.CatalogPageMessage page = new BlockWireMessages.CatalogPageMessage(
                0, 1, List.of(), 1_700_000_000L, null);
        Object decoded = BlockWireMessagesV2.decodeStudioFrameV2(
                BlockWireMessages.encodeCatalogPage(page), BASE);
        assertEquals(page, decoded);

        BlockWireMessages.DraftMetaMessage meta = new BlockWireMessages.DraftMetaMessage(
                "draft-1", 1L, null, null, 16, "created", 1_700_000_000L, null, null);
        assertEquals(meta, BlockWireMessagesV2.decodeStudioFrameV2(
                BlockWireMessages.encodeDraftMeta(meta), BASE));

        Map<String, Object> unknown = new LinkedHashMap<>();
        unknown.put("kind", "future_kind");
        assertThrows(IllegalArgumentException.class,
                () -> BlockWireMessagesV2.decodeStudioFrameV2(studioFrame(unknown), STUDIO));
    }

    // ----- token_grant -----

    @Test
    void tokenGrantRoundTripAndLimits() {
        BlockWireMessagesV2.TokenGrantMessage message = new BlockWireMessagesV2.TokenGrantMessage(List.of(
                new BlockWireMessagesV2.TokenGrantEntry("world", null, SHA, "tok-world-1", 1_800_000_000L),
                new BlockWireMessagesV2.TokenGrantEntry("draft", "draft-1", SHA, "tok-draft-1", 1_800_000_000L)));
        byte[] frame = BlockWireMessagesV2.encodeTokenGrant(message);
        assertEquals(message, BlockWireMessagesV2.decodeTokenGrant(frame, TOKEN));
        assertThrows(IllegalArgumentException.class, () -> BlockWireMessagesV2.decodeTokenGrant(frame, STUDIO));

        assertThrows(IllegalArgumentException.class, () -> new BlockWireMessagesV2.TokenGrantMessage(List.of()));
        List<BlockWireMessagesV2.TokenGrantEntry> seventeen = new ArrayList<>();
        for (int i = 0; i < 17; i++) {
            seventeen.add(new BlockWireMessagesV2.TokenGrantEntry("world", null, SHA, "t" + i, 9L));
        }
        assertThrows(IllegalArgumentException.class, () -> new BlockWireMessagesV2.TokenGrantMessage(seventeen));
        assertThrows(IllegalArgumentException.class, () -> new BlockWireMessagesV2.TokenGrantEntry(
                "world", "draft-1", SHA, "tok", 9L));
        assertThrows(IllegalArgumentException.class, () -> new BlockWireMessagesV2.TokenGrantEntry(
                "draft", null, SHA, "tok", 9L));
        assertThrows(IllegalArgumentException.class, () -> new BlockWireMessagesV2.TokenGrantEntry(
                "world", null, SHA, "t".repeat(641), 9L));
        assertThrows(IllegalArgumentException.class, () -> new BlockWireMessagesV2.TokenGrantEntry(
                "world", null, SHA, "tok", 0L));

        // Worst-case 16 x 640-byte tokens still fit the FBM1 frame cap.
        List<BlockWireMessagesV2.TokenGrantEntry> maxGrants = new ArrayList<>();
        for (int i = 0; i < 16; i++) {
            maxGrants.add(new BlockWireMessagesV2.TokenGrantEntry(
                    "world", null, SHA, "t".repeat(640), 1_800_000_000L));
        }
        BlockWireMessagesV2.TokenGrantMessage maxed = new BlockWireMessagesV2.TokenGrantMessage(maxGrants);
        byte[] maxFrame = BlockWireMessagesV2.encodeTokenGrant(maxed);
        assertTrue(maxFrame.length <= BlockWireProtocol.MAX_META_S2C_BYTES, "len=" + maxFrame.length);
        assertEquals(maxed, BlockWireMessagesV2.decodeTokenGrant(maxFrame, TOKEN));
    }

    // ----- chunk_snapshot_part / extended delta -----

    private static BlockWireMessages.ChunkBlockEntry block(int x, int y, int z, int pal) {
        return new BlockWireMessages.ChunkBlockEntry(x, y, z, pal, 1L, 0);
    }

    @Test
    void chunkSnapshotPartRoundTripAndBounds() {
        BlockWireMessagesV2.ChunkSnapshotPartMessage message = new BlockWireMessagesV2.ChunkSnapshotPartMessage(
                "minecraft:overworld", 0, 0, 3L, 9L, 44L, 2L, true, 0, 2,
                List.of("block-def-1"), List.of(block(1, 64, 2, 0)));
        byte[] frame = BlockWireMessagesV2.encodeChunkSnapshotPart(message);
        assertEquals(message, BlockWireMessagesV2.decodeChunkSnapshotPart(frame, SPLIT));
        assertThrows(IllegalArgumentException.class,
                () -> BlockWireMessagesV2.decodeChunkSnapshotPart(frame, STUDIO));

        // Empty chunk still uses the part form with totalParts=1 (design 5.4).
        BlockWireMessagesV2.ChunkSnapshotPartMessage empty = new BlockWireMessagesV2.ChunkSnapshotPartMessage(
                "minecraft:overworld", -1, 2, 0L, 0L, 0L, 1L, true, 0, 1, List.of(), List.of());
        assertEquals(empty, BlockWireMessagesV2.decodeChunkSnapshotPart(
                BlockWireMessagesV2.encodeChunkSnapshotPart(empty), SPLIT));

        // totalParts boundaries.
        assertEquals(512, new BlockWireMessagesV2.ChunkSnapshotPartMessage(
                "minecraft:overworld", 0, 0, 0L, 0L, 0L, 1L, true, 0, 512, List.of(), List.of()).totalParts());
        assertThrows(IllegalArgumentException.class, () -> new BlockWireMessagesV2.ChunkSnapshotPartMessage(
                "minecraft:overworld", 0, 0, 0L, 0L, 0L, 1L, true, 0, 513, List.of(), List.of()));
        assertThrows(IllegalArgumentException.class, () -> new BlockWireMessagesV2.ChunkSnapshotPartMessage(
                "minecraft:overworld", 0, 0, 0L, 0L, 0L, 1L, true, 0, 0, List.of(), List.of()));
        // partIndex / fullReset coupling.
        assertThrows(IllegalArgumentException.class, () -> new BlockWireMessagesV2.ChunkSnapshotPartMessage(
                "minecraft:overworld", 0, 0, 0L, 0L, 0L, 1L, false, 0, 1, List.of(), List.of()));
        assertThrows(IllegalArgumentException.class, () -> new BlockWireMessagesV2.ChunkSnapshotPartMessage(
                "minecraft:overworld", 0, 0, 0L, 0L, 0L, 1L, true, 1, 2, List.of(), List.of()));
        assertThrows(IllegalArgumentException.class, () -> new BlockWireMessagesV2.ChunkSnapshotPartMessage(
                "minecraft:overworld", 0, 0, 0L, 0L, 0L, 1L, false, 2, 2, List.of(), List.of()));
        // subscriptionEpoch always explicit and >= 1.
        assertThrows(IllegalArgumentException.class, () -> new BlockWireMessagesV2.ChunkSnapshotPartMessage(
                "minecraft:overworld", 0, 0, 0L, 0L, 0L, 0L, true, 0, 1, List.of(), List.of()));
        // Duplicate palette entry / duplicate coordinate / palette index out of bounds.
        assertThrows(IllegalArgumentException.class, () -> new BlockWireMessagesV2.ChunkSnapshotPartMessage(
                "minecraft:overworld", 0, 0, 0L, 0L, 0L, 1L, true, 0, 1,
                List.of("block-def-1", "block-def-1"), List.of()));
        assertThrows(IllegalArgumentException.class, () -> new BlockWireMessagesV2.ChunkSnapshotPartMessage(
                "minecraft:overworld", 0, 0, 0L, 0L, 0L, 1L, true, 0, 1,
                List.of("block-def-1"), List.of(block(1, 64, 1, 0), block(1, 64, 1, 0))));
        assertThrows(IllegalArgumentException.class, () -> new BlockWireMessagesV2.ChunkSnapshotPartMessage(
                "minecraft:overworld", 0, 0, 0L, 0L, 0L, 1L, true, 0, 1,
                List.of("block-def-1"), List.of(block(1, 64, 1, 5))));
    }

    @Test
    void chunkSnapshotPartMissingExplicitFieldsAreRejected() {
        // Forge a part frame without contentVersion: exact-key decode must fail.
        Map<String, Object> map = new LinkedHashMap<>();
        map.put("kind", "chunk_snapshot_part");
        map.put("worldKey", "minecraft:overworld");
        map.put("chunkX", 0L);
        map.put("chunkZ", 0L);
        map.put("chunkGen", 0L);
        map.put("seq", 0L);
        map.put("subscriptionEpoch", 1L);
        map.put("fullReset", true);
        map.put("partIndex", 0L);
        map.put("totalParts", 1L);
        map.put("palette", List.of());
        map.put("blocks", List.of());
        byte[] frame = BlockWireProtocol.encodeFrame(BlockWireChannel.CHUNK_S2C, map);
        assertThrows(IllegalArgumentException.class,
                () -> BlockWireMessagesV2.decodeChunkSnapshotPart(frame, SPLIT));
    }

    @Test
    void extendedDeltaRoundTripAndLegacySeparation() {
        BlockWireMessagesV2.ExtendedChunkDeltaMessage extended =
                new BlockWireMessagesV2.ExtendedChunkDeltaMessage(
                        "minecraft:overworld", 0, 0, 3L, 10L, false, 2L, 44L, 45L,
                        List.of(new BlockWireMessages.DeltaEntry(1, 64, 1, "block-def-1", 2L, 0)));
        byte[] extFrame = BlockWireMessagesV2.encodeExtendedChunkDelta(extended);
        Object decoded = BlockWireMessagesV2.decodeChunkDelta(extFrame, SPLIT);
        assertInstanceOf(BlockWireMessagesV2.ExtendedChunkDeltaMessage.class, decoded);
        assertEquals(extended, decoded);

        // Legacy schema on a split connection is rejected...
        BlockWireMessages.ChunkDeltaMessage legacy = new BlockWireMessages.ChunkDeltaMessage(
                "minecraft:overworld", 0, 0, 3L, 10L, false,
                List.of(new BlockWireMessages.DeltaEntry(1, 64, 1, "block-def-1", 2L, 0)));
        byte[] legacyFrame = BlockWireMessages.encodeChunkDelta(legacy);
        assertThrows(IllegalArgumentException.class,
                () -> BlockWireMessagesV2.decodeChunkDelta(legacyFrame, SPLIT));
        // ...and the extended schema on a non-split connection is rejected.
        assertThrows(IllegalArgumentException.class,
                () -> BlockWireMessagesV2.decodeChunkDelta(extFrame, STUDIO));
        // Legacy still works untouched without split.
        assertEquals(legacy, BlockWireMessagesV2.decodeChunkDelta(legacyFrame, STUDIO));

        // Version coupling: contentVersion must exceed baseContentVersion.
        assertThrows(IllegalArgumentException.class, () -> new BlockWireMessagesV2.ExtendedChunkDeltaMessage(
                "minecraft:overworld", 0, 0, 3L, 10L, false, 2L, 45L, 45L, List.of()));
        assertThrows(IllegalArgumentException.class, () -> new BlockWireMessagesV2.ExtendedChunkDeltaMessage(
                "minecraft:overworld", 0, 0, 3L, 10L, false, 2L, 46L, 45L, List.of()));
        assertThrows(IllegalArgumentException.class, () -> new BlockWireMessagesV2.ExtendedChunkDeltaMessage(
                "minecraft:overworld", 0, 0, 3L, 10L, true, 2L, 44L, 45L, List.of()));
    }
}
