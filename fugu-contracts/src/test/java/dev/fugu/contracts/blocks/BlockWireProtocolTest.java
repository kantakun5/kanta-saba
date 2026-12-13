package dev.fugu.contracts.blocks;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

class BlockWireProtocolTest {
    private static final String SHA = "a".repeat(64);

    private static BlockWireMessages.CatalogEntry catalogEntry(int seed, int idLen, int nameLen) {
        String id = String.format("%0" + idLen + "d", seed);
        return new BlockWireMessages.CatalogEntry(
                id, "n".repeat(nameLen), SHA, "minecraft:" + "a".repeat(38), 64,
                CustomBlockContract.MAX_PUBLIC_STACK_PRICE_MINOR, 9_999_999_999L);
    }

    @Test
    void channelTableMatchesSpec() {
        assertEquals(BlockWireChannel.STUDIO_S2C,
                BlockWireChannel.fromChannelId("fugu:block_studio_s2c"));
        assertEquals(0x46425331, BlockWireChannel.STUDIO_S2C.magic());
        assertEquals(0x46424131, BlockWireChannel.STUDIO_C2S.magic());
        assertEquals(0x46424D31, BlockWireChannel.META_S2C.magic());
        assertEquals(0x46424331, BlockWireChannel.CHUNK_S2C.magic());
        assertEquals(0x46424431, BlockWireChannel.DELTA_S2C.magic());
        assertEquals(BlockWireChannel.Direction.S2C, BlockWireChannel.STUDIO_S2C.direction());
        assertEquals(BlockWireChannel.Direction.C2S, BlockWireChannel.STUDIO_C2S.direction());
        assertEquals(65_536, BlockWireChannel.STUDIO_S2C.maxBytes());
        assertEquals(8_192, BlockWireChannel.STUDIO_C2S.maxBytes());
        assertEquals(65_536, BlockWireChannel.META_S2C.maxBytes());
        assertEquals(65_536, BlockWireChannel.CHUNK_S2C.maxBytes());
        assertEquals(4_096, BlockWireChannel.DELTA_S2C.maxBytes());
        assertEquals(BlockWireChannel.META_S2C, BlockWireChannel.fromMagic(0x46424D31));
        assertThrows(IllegalArgumentException.class, () -> BlockWireChannel.fromChannelId("fugu:nope"));
    }

    @Test
    void headerIsFiveBytesMagicPlusVersion() {
        BlockWireMessages.CatalogPageMessage page = new BlockWireMessages.CatalogPageMessage(
                0, 1, List.of(catalogEntry(1, 3, 1)), 1_700_000_000L, "tok");
        byte[] frame = BlockWireMessages.encodeCatalogPage(page);
        assertEquals(0x46, frame[0] & 0xFF); // F
        assertEquals(0x42, frame[1] & 0xFF); // B
        assertEquals(0x53, frame[2] & 0xFF); // S
        assertEquals(0x31, frame[3] & 0xFF); // 1
        assertEquals(1, frame[4] & 0xFF);
        assertEquals(page, BlockWireMessages.decodeCatalogPage(frame));
    }

    @Test
    void worstCaseCatalogPageFitsByteCap() {
        List<BlockWireMessages.CatalogEntry> items = new ArrayList<>();
        for (int i = 0; i < BlockWireProtocol.MAX_CATALOG_PAGE_ITEMS; i++) {
            items.add(catalogEntry(i, 48, 64));
        }
        BlockWireMessages.CatalogPageMessage page = new BlockWireMessages.CatalogPageMessage(
                0, 0, items, 9_999_999_999L, "t".repeat(128));
        byte[] frame = BlockWireMessages.encodeCatalogPage(page);
        assertTrue(frame.length <= BlockWireProtocol.MAX_STUDIO_S2C_BYTES, "len=" + frame.length);
        assertEquals(page, BlockWireMessages.decodeCatalogPage(frame));
    }

    @Test
    void worstCaseMetaBatchFitsByteCap() {
        List<BlockWireMessages.MetaEntry> items = new ArrayList<>();
        for (int i = 0; i < BlockWireProtocol.MAX_META_ITEMS; i++) {
            items.add(new BlockWireMessages.MetaEntry(
                    String.format("%048d", i), "n".repeat(64), SHA, "minecraft:" + "a".repeat(38),
                    64, 9_999_999_999L, "PUBLIC", "DELETED_TOMBSTONE", 9_999_999_999L));
        }
        BlockWireMessages.MetaBatchMessage batch = new BlockWireMessages.MetaBatchMessage(
                items, 9_999_999_999L, "t".repeat(128));
        byte[] frame = BlockWireMessages.encodeMetaBatch(batch);
        assertTrue(frame.length <= BlockWireProtocol.MAX_META_S2C_BYTES, "len=" + frame.length);
        assertEquals(batch, BlockWireMessages.decodeMetaBatch(frame));
    }

    @Test
    void worstCaseChunkSnapshotFitsByteCap() {
        List<String> palette = new ArrayList<>();
        for (int i = 0; i < BlockWireProtocol.MAX_CHUNK_PALETTE; i++) {
            palette.add(String.format("%048d", i));
        }
        List<BlockWireMessages.ChunkBlockEntry> blocks = new ArrayList<>();
        for (int i = 0; i < BlockWireProtocol.MAX_CHUNK_BLOCKS; i++) {
            blocks.add(new BlockWireMessages.ChunkBlockEntry(
                    15, 320, 15, 511, 9_999_999_999L, 255));
        }
        String worldKey = "minecraft:" + "w".repeat(54);
        BlockWireMessages.ChunkSnapshotMessage chunk = new BlockWireMessages.ChunkSnapshotMessage(
                worldKey, 0, 0, 9_999_999_999L, 9_999_999_999L, true, palette, blocks);
        byte[] frame = BlockWireMessages.encodeChunkSnapshot(chunk);
        assertTrue(frame.length <= BlockWireProtocol.MAX_CHUNK_S2C_BYTES, "len=" + frame.length);
        assertEquals(chunk, BlockWireMessages.decodeChunkSnapshot(frame));
    }

    @Test
    void worstCaseDeltaFitsByteCapAndRemovalRoundTrips() {
        List<BlockWireMessages.DeltaEntry> changes = new ArrayList<>();
        for (int i = 0; i < BlockWireProtocol.MAX_DELTA_CHANGES; i++) {
            changes.add(new BlockWireMessages.DeltaEntry(
                    15, 320, 15, String.format("%048d", i), 9_999_999_999L, 255));
        }
        String worldKey = "minecraft:" + "w".repeat(54);
        BlockWireMessages.ChunkDeltaMessage delta = new BlockWireMessages.ChunkDeltaMessage(
                worldKey, 0, 0, 9_999_999_999L, 9_999_999_999L, false, changes);
        byte[] frame = BlockWireMessages.encodeChunkDelta(delta);
        assertTrue(frame.length <= BlockWireProtocol.MAX_DELTA_S2C_BYTES, "len=" + frame.length);
        assertEquals(delta, BlockWireMessages.decodeChunkDelta(frame));

        BlockWireMessages.ChunkDeltaMessage removal = new BlockWireMessages.ChunkDeltaMessage(
                "minecraft:overworld", 0, 0, 1L, 2L, false,
                List.of(new BlockWireMessages.DeltaEntry(1, 64, 2, null, 0L, 0)));
        assertEquals(removal,
                BlockWireMessages.decodeChunkDelta(BlockWireMessages.encodeChunkDelta(removal)));
    }

    @Test
    void worstCaseStudioActionFitsByteCap() {
        BlockWireMessages.StudioActionMessage action = new BlockWireMessages.StudioActionMessage(
                "edit_region", "r".repeat(64), "d".repeat(64), 9_999_999_999L, "UP",
                0, 0, 63, 63, "p".repeat(240), "o".repeat(64), "f".repeat(64), 0);
        byte[] frame = BlockWireMessages.encodeStudioAction(action);
        assertTrue(frame.length <= BlockWireProtocol.MAX_STUDIO_C2S_BYTES, "len=" + frame.length);
        assertEquals(action, BlockWireMessages.decodeStudioAction(frame));

        // 240 multibyte chars fit; 241 chars are rejected.
        String jp = "あ".repeat(240);
        new BlockWireMessages.StudioActionMessage(
                "generate", "req-1", null, 0L, null, null, null, null, null, jp, null, null, 0);
        assertThrows(IllegalArgumentException.class, () -> new BlockWireMessages.StudioActionMessage(
                "generate", "req-1", null, 0L, null, null, null, null, null, jp + "あ", null, null, 0));
    }

    @Test
    void draftMetaRoundTripsViaStudioChannel() {
        BlockWireMessages.DraftMetaMessage meta = new BlockWireMessages.DraftMetaMessage(
                "draft-1", 7L, "my_block", SHA, 32, "ready", 1_700_000_600L, "tok-1", 123_456L);
        byte[] frame = BlockWireMessages.encodeDraftMeta(meta);
        assertEquals(0x46425331, BlockWireChannel.fromMagic(
                ((frame[0] & 0xFF) << 24) | ((frame[1] & 0xFF) << 16) | ((frame[2] & 0xFF) << 8) | (frame[3] & 0xFF)).magic());
        assertEquals(meta, BlockWireMessages.decodeDraftMeta(frame));
        assertEquals(meta, BlockWireMessages.decodeStudioFrame(frame));
    }

    @Test
    void countCapsAreIndependentOfByteCaps() {
        List<BlockWireMessages.CatalogEntry> tooMany = new ArrayList<>();
        for (int i = 0; i <= BlockWireProtocol.MAX_CATALOG_PAGE_ITEMS; i++) {
            tooMany.add(catalogEntry(i, 3, 1));
        }
        assertThrows(IllegalArgumentException.class,
                () -> new BlockWireMessages.CatalogPageMessage(0, 0, tooMany, 1L, null));
        assertThrows(IllegalArgumentException.class, () -> new BlockWireMessages.MetaBatchMessage(
                java.util.Collections.nCopies(65, new BlockWireMessages.MetaEntry(
                        "abc", "n", SHA, "minecraft:stone", 16, 1L, "PUBLIC", "ACTIVE", 1L)),
                1L, null));
        assertThrows(IllegalArgumentException.class, () -> new BlockWireMessages.ChunkDeltaMessage(
                "minecraft:overworld", 0, 0, 1L, 1L, false,
                java.util.Collections.nCopies(33, new BlockWireMessages.DeltaEntry(0, 0, 0, "abc", 1L, 0))));
        // Byte cap enforced even for a structurally valid generic payload.
        String huge = "{\"kind\":\"x\",\"pad\":\"" + "a".repeat(70_000) + "\"}";
        assertThrows(IllegalArgumentException.class,
                () -> BlockWireProtocol.encodeFrameJson(BlockWireChannel.STUDIO_S2C, huge));
        // Delta byte cap is much smaller than the studio cap.
        String deltaHuge = "{\"changes\":\"" + "a".repeat(5_000) + "\"}";
        assertThrows(IllegalArgumentException.class,
                () -> BlockWireProtocol.encodeFrameJson(BlockWireChannel.DELTA_S2C, deltaHuge));
    }

    @Test
    void rejectsBadMagicVersionTruncationAndOversize() {
        BlockWireMessages.CatalogPageMessage page = new BlockWireMessages.CatalogPageMessage(
                0, 1, List.of(), 1L, null);
        byte[] frame = BlockWireMessages.encodeCatalogPage(page);

        byte[] badMagic = frame.clone();
        badMagic[0] ^= 0xFF;
        assertThrows(IllegalArgumentException.class, () -> BlockWireMessages.decodeCatalogPage(badMagic));

        byte[] badVersion = frame.clone();
        badVersion[4] = 2;
        assertThrows(IllegalArgumentException.class, () -> BlockWireMessages.decodeCatalogPage(badVersion));

        byte[] truncated = java.util.Arrays.copyOf(frame, 3);
        assertThrows(IllegalArgumentException.class, () -> BlockWireMessages.decodeCatalogPage(truncated));

        // Wrong channel: delta frame decoded as studio must fail on magic.
        BlockWireMessages.ChunkDeltaMessage delta = new BlockWireMessages.ChunkDeltaMessage(
                "minecraft:overworld", 0, 0, 1L, 1L, false, List.of());
        byte[] deltaFrame = BlockWireMessages.encodeChunkDelta(delta);
        assertThrows(IllegalArgumentException.class, () -> BlockWireMessages.decodeCatalogPage(deltaFrame));

        // Oversize frame on the wire (header + padding beyond the cap).
        byte[] body = ("{\"pad\":\"" + "a".repeat(5_000) + "\"}").getBytes(StandardCharsets.UTF_8);
        byte[] oversize = new byte[BlockWireProtocol.HEADER_BYTES + body.length];
        System.arraycopy(BlockWireProtocol.headerFor(BlockWireChannel.DELTA_S2C), 0, oversize, 0, 5);
        System.arraycopy(body, 0, oversize, 5, body.length);
        assertThrows(IllegalArgumentException.class,
                () -> BlockWireProtocol.decodeFrame(BlockWireChannel.DELTA_S2C, oversize));

        // Invalid UTF-8 body.
        byte[] invalidUtf8 = new byte[] {
            0x46, 0x42, 0x53, 0x31, 0x01, (byte) 0xFF, (byte) 0xFE, 0x7B, 0x7D
        };
        assertThrows(IllegalArgumentException.class,
                () -> BlockWireProtocol.decodeFrame(BlockWireChannel.STUDIO_S2C, invalidUtf8));
    }

    @Test
    void rejectsDuplicateUnknownBase64AndFloatJson() {
        assertThrows(IllegalArgumentException.class,
                () -> BlockWireProtocol.encodeFrameJson(BlockWireChannel.STUDIO_S2C, "{\"a\":1,\"a\":2}"));
        assertThrows(IllegalArgumentException.class,
                () -> BlockWireProtocol.encodeFrameJson(BlockWireChannel.STUDIO_S2C, "{\"a\":1.5}"));
        assertThrows(IllegalArgumentException.class,
                () -> BlockWireProtocol.encodeFrameJson(BlockWireChannel.STUDIO_S2C, "{\"a\":1} trailing"));
        assertThrows(IllegalArgumentException.class,
                () -> BlockWireProtocol.encodeFrameJson(BlockWireChannel.STUDIO_S2C, "{\"a\":01}"));
        // Base64 / binary keys and values are forbidden at encode time.
        assertThrows(IllegalArgumentException.class, () -> BlockWireProtocol.encodeFrame(
                BlockWireChannel.STUDIO_S2C, Map.of("pngBase64", "abc")));
        assertThrows(IllegalArgumentException.class, () -> BlockWireProtocol.encodeFrame(
                BlockWireChannel.STUDIO_S2C, Map.of("kind", "data:image/png;base64,AAAA")));
        assertThrows(IllegalArgumentException.class, () -> BlockWireProtocol.encodeFrameJson(
                BlockWireChannel.STUDIO_S2C, "{\"imageBase64\":\"AAAA\"}"));

        // Unknown top-level key (frame itself is well-formed).
        String json = "{\"kind\":\"catalog_page\",\"page\":0,\"totalPages\":0,"
                + "\"tokenExpiresEpochSec\":1,\"items\":[],\"surprise\":1}";
        byte[] frame = BlockWireProtocol.encodeFrameJson(BlockWireChannel.STUDIO_S2C, json);
        assertThrows(IllegalArgumentException.class, () -> BlockWireMessages.decodeCatalogPage(frame));

        // Unknown nested item key.
        String nested = "{\"kind\":\"catalog_page\",\"page\":0,\"totalPages\":0,"
                + "\"tokenExpiresEpochSec\":1,\"items\":[{\"blockDefId\":\"abc\",\"displayName\":\"n\","
                + "\"textureSha256\":\"" + SHA + "\",\"hostMaterialKey\":\"minecraft:stone\","
                + "\"resolutionEdge\":16,\"priceMinor\":0,\"revision\":1,\"evil\":1}]}";
        byte[] nestedFrame = BlockWireProtocol.encodeFrameJson(BlockWireChannel.STUDIO_S2C, nested);
        assertThrows(IllegalArgumentException.class, () -> BlockWireMessages.decodeCatalogPage(nestedFrame));

        // Unknown kind / action fail closed.
        String badKind = "{\"kind\":\"unknown_kind\",\"page\":0}";
        byte[] badKindFrame = BlockWireProtocol.encodeFrameJson(BlockWireChannel.STUDIO_S2C, badKind);
        assertThrows(IllegalArgumentException.class, () -> BlockWireMessages.decodeStudioFrame(badKindFrame));
        assertThrows(IllegalArgumentException.class, () -> new BlockWireMessages.StudioActionMessage(
                "run_command", "req-1", null, 0L, null, null, null, null, null, null, null, null, 0));
    }

    @Test
    void chunkConsistencyValidation() {
        // Block outside the declared chunk.
        assertThrows(IllegalArgumentException.class, () -> new BlockWireMessages.ChunkSnapshotMessage(
                "minecraft:overworld", 0, 0, 1L, 1L, true, List.of("abc"),
                List.of(new BlockWireMessages.ChunkBlockEntry(16, 64, 0, 0, 1L, 0))));
        // Palette index out of bounds.
        assertThrows(IllegalArgumentException.class, () -> new BlockWireMessages.ChunkSnapshotMessage(
                "minecraft:overworld", 0, 0, 1L, 1L, true, List.of("abc"),
                List.of(new BlockWireMessages.ChunkBlockEntry(0, 64, 0, 1, 1L, 0))));
        // Duplicate palette entries.
        assertThrows(IllegalArgumentException.class, () -> new BlockWireMessages.ChunkSnapshotMessage(
                "minecraft:overworld", 0, 0, 1L, 1L, true, List.of("abc", "abc"), List.of()));
        // Negative chunk coordinates use floor division: x=-1 belongs to chunk -1.
        new BlockWireMessages.ChunkSnapshotMessage(
                "minecraft:overworld", -1, -1, 1L, 1L, true, List.of("abc"),
                List.of(new BlockWireMessages.ChunkBlockEntry(-1, 64, -16, 0, 1L, 0)));
        assertArrayEquals(new byte[] {0x46, 0x42, 0x53, 0x31, 0x01},
                BlockWireProtocol.headerFor(BlockWireChannel.STUDIO_S2C));
    }

    @Test
    void studioActionPageOverflowRejected() {
        // 4294967296 (2^32) must be rejected, never truncated to 0 by a narrowing cast.
        String json = "{\"action\":\"open_studio\",\"requestId\":\"r1\",\"baseRev\":0,\"page\":4294967296}";
        byte[] frame = BlockWireProtocol.encodeFrameJson(BlockWireChannel.STUDIO_C2S, json);
        assertThrows(IllegalArgumentException.class, () -> BlockWireMessages.decodeStudioAction(frame));
        String negative = "{\"action\":\"open_studio\",\"requestId\":\"r1\",\"baseRev\":0,\"page\":-1}";
        byte[] negFrame = BlockWireProtocol.encodeFrameJson(BlockWireChannel.STUDIO_C2S, negative);
        assertThrows(IllegalArgumentException.class, () -> BlockWireMessages.decodeStudioAction(negFrame));
        // Absent page defaults to 0; an in-range page round-trips.
        String absent = "{\"action\":\"open_studio\",\"requestId\":\"r1\",\"baseRev\":0}";
        assertEquals(0, BlockWireMessages.decodeStudioAction(
                BlockWireProtocol.encodeFrameJson(BlockWireChannel.STUDIO_C2S, absent)).page());
    }

    @Test
    void chunkDeltaFullResetForbidden() {
        assertThrows(IllegalArgumentException.class, () -> new BlockWireMessages.ChunkDeltaMessage(
                "minecraft:overworld", 0, 0, 1L, 1L, true, List.of()));
        String json = "{\"kind\":\"chunk_delta\",\"worldKey\":\"minecraft:overworld\",\"chunkX\":0,"
                + "\"chunkZ\":0,\"chunkGen\":1,\"seq\":1,\"fullReset\":true,\"changes\":[]}";
        byte[] frame = BlockWireProtocol.encodeFrameJson(BlockWireChannel.DELTA_S2C, json);
        assertThrows(IllegalArgumentException.class, () -> BlockWireMessages.decodeChunkDelta(frame));
        // fullReset=false remains valid.
        String okJson = "{\"kind\":\"chunk_delta\",\"worldKey\":\"minecraft:overworld\",\"chunkX\":0,"
                + "\"chunkZ\":0,\"chunkGen\":1,\"seq\":1,\"fullReset\":false,\"changes\":[]}";
        BlockWireMessages.ChunkDeltaMessage decoded = BlockWireMessages.decodeChunkDelta(
                BlockWireProtocol.encodeFrameJson(BlockWireChannel.DELTA_S2C, okJson));
        assertTrue(!decoded.fullReset());
    }

    @Test
    void strictJsonRejectsNonAsciiDigits() {
        // Full-width and Arabic-Indic digits are not JSON digits here.
        assertThrows(IllegalArgumentException.class,
                () -> BlockWireProtocol.parseStrictJson("１２３"));
        assertThrows(IllegalArgumentException.class,
                () -> BlockWireProtocol.parseStrictJson("{\"a\":١٢}"));
        assertThrows(IllegalArgumentException.class,
                () -> BlockWireProtocol.parseStrictJson("{\"a\":1２}"));
        // Non-ASCII hex digits inside a unicode escape are rejected too.
        assertThrows(IllegalArgumentException.class,
                () -> BlockWireProtocol.parseStrictJson("\"\\u00１1\""));
        // Pure ASCII digits/hex still parse.
        assertEquals(123L, BlockWireProtocol.parseStrictJson("123"));
        assertEquals("é", BlockWireProtocol.parseStrictJson("\"\\u00e9\""));
        assertEquals("É", BlockWireProtocol.parseStrictJson("\"\\u00C9\""));
    }

    @Test
    void forbiddenPayloadLeadingWhitespaceRejected() {
        assertThrows(IllegalArgumentException.class, () -> BlockWireProtocol.encodeFrame(
                BlockWireChannel.STUDIO_S2C, Map.of("kind", "  data:image/png;base64,AAAA")));
        assertThrows(IllegalArgumentException.class, () -> BlockWireProtocol.encodeFrameJson(
                BlockWireChannel.STUDIO_S2C, "{\"kind\":\"  iVBORw0KGgo=\"}"));
    }

    @Test
    void draftMetaExplicitNullBalanceDecodesAsAbsent() {
        String json = "{\"kind\":\"draft_meta\",\"draftId\":\"d1\",\"draftRev\":1,"
                + "\"resolutionEdge\":16,\"status\":\"ready\",\"tokenExpiresEpochSec\":99,"
                + "\"balanceMinor\":null}";
        byte[] frame = BlockWireProtocol.encodeFrameJson(BlockWireChannel.STUDIO_S2C, json);
        BlockWireMessages.DraftMetaMessage decoded = BlockWireMessages.decodeDraftMeta(frame);
        assertEquals(null, decoded.balanceMinor());
        assertEquals("d1", decoded.draftId());
    }

    @Test
    void syncRules() {
        var uninit = BlockWireSyncRules.SyncState.uninitialized();
        assertEquals(BlockWireSyncRules.Decision.REQUIRE_FULL_RESYNC,
                BlockWireSyncRules.evaluate(uninit, 5L, 1L, false));
        assertEquals(BlockWireSyncRules.Decision.ACCEPT,
                BlockWireSyncRules.evaluate(uninit, 5L, 1L, true));

        var current = new BlockWireSyncRules.SyncState(5L, 10L, true);
        assertEquals(BlockWireSyncRules.Decision.REJECT_STALE_CHUNK_GEN,
                BlockWireSyncRules.evaluate(current, 4L, 99L, true));
        assertEquals(BlockWireSyncRules.Decision.REQUIRE_FULL_RESYNC,
                BlockWireSyncRules.evaluate(current, 6L, 0L, false));
        assertEquals(BlockWireSyncRules.Decision.ACCEPT,
                BlockWireSyncRules.evaluate(current, 6L, 0L, true));
        assertEquals(BlockWireSyncRules.Decision.REJECT_STALE_SEQ,
                BlockWireSyncRules.evaluate(current, 5L, 10L, false));
        assertEquals(BlockWireSyncRules.Decision.REJECT_STALE_SEQ,
                BlockWireSyncRules.evaluate(current, 5L, 9L, false));
        assertEquals(BlockWireSyncRules.Decision.ACCEPT,
                BlockWireSyncRules.evaluate(current, 5L, 11L, false));
        assertEquals(BlockWireSyncRules.Decision.REQUIRE_RESYNC_GAP,
                BlockWireSyncRules.evaluate(current, 5L, 13L, false));
        // Same generation + fullReset: seq never rolls back within a chunkGen.
        //   incomingSeq < current -> REJECT_STALE_SEQ (delayed snapshot)
        //   incomingSeq == current -> ACCEPT (idempotent rebuild)
        //   incomingSeq > current -> ACCEPT (gap catch-up via full snapshot)
        assertEquals(BlockWireSyncRules.Decision.REJECT_STALE_SEQ,
                BlockWireSyncRules.evaluate(current, 5L, 0L, true));
        assertEquals(BlockWireSyncRules.Decision.REJECT_STALE_SEQ,
                BlockWireSyncRules.evaluate(current, 5L, 9L, true));
        assertEquals(BlockWireSyncRules.Decision.ACCEPT,
                BlockWireSyncRules.evaluate(current, 5L, 10L, true));
        assertEquals(BlockWireSyncRules.Decision.ACCEPT,
                BlockWireSyncRules.evaluate(current, 5L, 13L, true));
        // A new generation may restart seq at 0 with a full snapshot.
        assertEquals(BlockWireSyncRules.Decision.ACCEPT,
                BlockWireSyncRules.evaluate(current, 6L, 0L, true));
        assertEquals(11L, BlockWireSyncRules.nextExpectedSeq(current));

        assertEquals(BlockWireSyncRules.Decision.REQUIRE_FULL_RESYNC,
                BlockWireSyncRules.evaluateDelta(current, 6L, 11L));

        assertTrue(BlockWireSyncRules.isTokenExpired(100L, 100L));
        assertTrue(BlockWireSyncRules.isTokenExpired(100L, 101L));
        assertTrue(!BlockWireSyncRules.isTokenExpired(100L, 99L));
        assertTrue(BlockWireSyncRules.isStaleDraftResponse(3L, 5L));
        assertTrue(!BlockWireSyncRules.isStaleDraftResponse(5L, 5L));
        assertTrue(BlockWireSyncRules.isStaleChunkGen(4L, 5L));
    }
}
