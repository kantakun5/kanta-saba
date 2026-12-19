package dev.fugu.contracts.blocks;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

/**
 * Regression guard for the untouched legacy contract: the three tokenRef-optional
 * forms, the legacy 11-action decoder, and the existing error-code table must behave
 * exactly as before the V2 extension was added alongside them.
 */
class BlockWireBackwardCompatTest {
    private static final String SHA = "a".repeat(64);

    @Test
    void tokenRefRemainsOptionalInAllThreeLegacyForms() {
        BlockWireMessages.CatalogPageMessage page = new BlockWireMessages.CatalogPageMessage(
                0, 0, List.of(), 1_700_000_000L, null);
        assertNull(BlockWireMessages.decodeCatalogPage(BlockWireMessages.encodeCatalogPage(page)).tokenRef());

        BlockWireMessages.DraftMetaMessage meta = new BlockWireMessages.DraftMetaMessage(
                "draft-1", 0L, null, null, 16, "created", 1_700_000_000L, null, null);
        assertNull(BlockWireMessages.decodeDraftMeta(BlockWireMessages.encodeDraftMeta(meta)).tokenRef());

        BlockWireMessages.MetaBatchMessage batch = new BlockWireMessages.MetaBatchMessage(
                List.of(), 1_700_000_000L, null);
        assertNull(BlockWireMessages.decodeMetaBatch(BlockWireMessages.encodeMetaBatch(batch)).tokenRef());

        // And explicit tokenRef still round-trips.
        BlockWireMessages.CatalogPageMessage withRef = new BlockWireMessages.CatalogPageMessage(
                0, 0, List.of(), 1_700_000_000L, "tok-ref-1");
        assertEquals("tok-ref-1",
                BlockWireMessages.decodeCatalogPage(BlockWireMessages.encodeCatalogPage(withRef)).tokenRef());
    }

    @Test
    void tokenRefMayBeOmittedEntirelyOnTheWire() {
        Map<String, Object> map = new LinkedHashMap<>();
        map.put("kind", "meta_batch");
        map.put("items", List.of());
        map.put("tokenExpiresEpochSec", 1_700_000_000L);
        byte[] frame = BlockWireProtocol.encodeFrame(BlockWireChannel.META_S2C, map);
        assertNull(BlockWireMessages.decodeMetaBatch(frame).tokenRef());
    }

    @Test
    void legacyStudioActionsStillDecode() {
        for (String action : new String[] {"open_studio", "list_catalog", "select_block", "generate",
                "edit_region", "cancel", "buy_block", "list_public", "delist", "next_page", "prev_page"}) {
            BlockWireMessages.StudioActionMessage message = new BlockWireMessages.StudioActionMessage(
                    action, "req-legacy", null, 0L, null, null, null, null, null, null, null, null, 0);
            assertEquals(message, BlockWireMessages.decodeStudioAction(
                    BlockWireMessages.encodeStudioAction(message)), action);
        }
        assertEquals(11, BlockWireMessages.ALLOWED_STUDIO_ACTIONS.size());
    }

    @Test
    void legacyChunkFramesUnchanged() {
        BlockWireMessages.ChunkSnapshotMessage snapshot = new BlockWireMessages.ChunkSnapshotMessage(
                "minecraft:overworld", 0, 0, 1L, 0L, true,
                List.of("block-def-1"),
                List.of(new BlockWireMessages.ChunkBlockEntry(1, 64, 1, 0, 1L, 0)));
        assertEquals(snapshot, BlockWireMessages.decodeChunkSnapshot(BlockWireMessages.encodeChunkSnapshot(snapshot)));

        BlockWireMessages.ChunkDeltaMessage delta = new BlockWireMessages.ChunkDeltaMessage(
                "minecraft:overworld", 0, 0, 1L, 1L, false,
                List.of(new BlockWireMessages.DeltaEntry(1, 64, 1, null, 2L, 0)));
        assertEquals(delta, BlockWireMessages.decodeChunkDelta(BlockWireMessages.encodeChunkDelta(delta)));
    }

    @Test
    void errorCodeTableIsUnchanged() {
        assertEquals(400, CustomBlockErrorCode.WIRE_RESYNC_REQUIRED.httpStatus());
        assertEquals(422, CustomBlockErrorCode.SCRIPT_INVALID.httpStatus());
        assertEquals(403, CustomBlockErrorCode.FORBIDDEN.httpStatus());
        assertEquals(409, CustomBlockErrorCode.BLOCK_UNKNOWN_STATE.httpStatus());
        assertEquals(409, CustomBlockErrorCode.TRANSFER_REVISION_CONFLICT.httpStatus());
        assertEquals(409, CustomBlockErrorCode.DRAFT_REVISION_CONFLICT.httpStatus());
        assertEquals(422, CustomBlockErrorCode.UNSUPPORTED_PHYSICS.httpStatus());
        // Every pre-existing name still resolves.
        for (String name : new String[] {"INVALID_ARGUMENT", "TOKEN_INVALID", "TOKEN_EXPIRED",
                "NOT_PUBLIC", "BLOCK_NOT_FOUND", "DRAFT_NOT_FOUND", "BLOCK_TOMBSTONE",
                "WORKER_BUSY", "STORAGE_QUOTA_EXCEEDED", "WIRE_FRAME_TOO_LARGE",
                "WIRE_UNKNOWN_KEY", "INTERNAL_ERROR"}) {
            assertNotNull(CustomBlockErrorCode.valueOf(name), name);
        }
        assertThrows(IllegalArgumentException.class,
                () -> CustomBlockErrorCode.valueOf("SYNC_SUSPENDED_UNRECOVERABLE"));
        assertTrue(StudioErrorDetail.isAllowedPair(
                CustomBlockErrorCode.WIRE_RESYNC_REQUIRED, "SYNC_SUSPENDED_UNRECOVERABLE"));
    }
}
