package dev.fugu.map.gateway;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

class GatewayPayloadCodecTest {

    private static GatewayPayloadCodec.EmojiEntry emoji(int index, boolean animated) {
        String id = String.format("%017d", 1_000_000_000_000_000L + index);
        String name = "emoji" + index;
        return new GatewayPayloadCodec.EmojiEntry(id, name, name, animated);
    }

    @Test
    void chatBroadcastRoundTripsWithChatKind() {
        byte[] encoded = GatewayPayloadCodec.encodeChatBroadcast("DISCORD", "Alice", "hi <:smile:123>", 4242L);
        Map<String, String> fields = GatewayPayloadCodec.decodeFields(encoded);
        assertEquals("chat", fields.get("_kind"));
        assertEquals("DISCORD", fields.get("source"));
        assertEquals("Alice", fields.get("senderName"));
        assertEquals("hi <:smile:123>", fields.get("message"));
        assertEquals("4242", fields.get("timestampMs"));
    }

    @Test
    void chatBroadcastDefaultsBlankSourceToMcAndNullsToEmpty() {
        Map<String, String> fields = GatewayPayloadCodec.decodeFields(
                GatewayPayloadCodec.encodeChatBroadcast(null, null, null, 0L));
        assertEquals("MC", fields.get("source"));
        assertEquals("", fields.get("senderName"));
        assertEquals("", fields.get("message"));
        assertEquals("0", fields.get("timestampMs"));
    }

    @Test
    void emojiCatalogSyncSingleChunkFormatAndRoundTrip() {
        List<GatewayPayloadCodec.EmojiEntry> entries = List.of(
                new GatewayPayloadCodec.EmojiEntry("12345678901234567", "smile", "smile", false),
                new GatewayPayloadCodec.EmojiEntry("123456789012345678", "wave", "handwave", true));
        Map<String, String> fields = GatewayPayloadCodec.decodeFields(
                GatewayPayloadCodec.encodeEmojiCatalogSync("ver-9", entries));
        assertEquals("emoji_catalog", fields.get("_kind"));
        assertEquals("ver-9", fields.get("version"));
        assertEquals("1", fields.get("chunkCount"));
        assertEquals("12345678901234567:smile:smile:0;123456789012345678:wave:handwave:1",
                fields.get("chunk.0"));
    }

    @Test
    void emojiCatalogSyncEmptyHasZeroChunks() {
        Map<String, String> fromEmpty = GatewayPayloadCodec.decodeFields(
                GatewayPayloadCodec.encodeEmojiCatalogSync("empty", List.of()));
        assertEquals("empty", fromEmpty.get("version"));
        assertEquals("0", fromEmpty.get("chunkCount"));
        assertFalse(fromEmpty.containsKey("chunk.0"));

        Map<String, String> fromNull = GatewayPayloadCodec.decodeFields(
                GatewayPayloadCodec.encodeEmojiCatalogSync(null, null));
        assertEquals("", fromNull.get("version"));
        assertEquals("0", fromNull.get("chunkCount"));
    }

    @Test
    void emojiCatalogSyncChunksStayWithinByteAndCountBudgetsAndReconstruct() {
        List<GatewayPayloadCodec.EmojiEntry> entries = new ArrayList<>();
        for (int i = 0; i < 2_000; i++) {
            entries.add(emoji(i, i % 2 == 0));
        }
        Map<String, String> fields = GatewayPayloadCodec.decodeFields(
                GatewayPayloadCodec.encodeEmojiCatalogSync("big", entries));
        int chunkCount = Integer.parseInt(fields.get("chunkCount"));
        assertTrue(chunkCount > 1, "2000 entries must span multiple chunks");
        assertTrue(chunkCount <= GatewayPayloadCodec.MAX_EMOJI_CATALOG_CHUNKS);
        assertTrue(fields.size() <= GatewayPayloadCodec.MAX_FIELDS);
        StringBuilder joined = new StringBuilder();
        for (int i = 0; i < chunkCount; i++) {
            String chunk = fields.get("chunk." + i);
            assertTrue(chunk.getBytes(StandardCharsets.UTF_8).length
                    <= GatewayPayloadCodec.MAX_EMOJI_CATALOG_CHUNK_BYTES, "chunk " + i + " over byte budget");
            assertTrue(chunk.getBytes(StandardCharsets.UTF_8).length
                    <= GatewayPayloadCodec.MAX_FIELD_BYTES);
            if (!joined.isEmpty()) {
                joined.append(';');
            }
            joined.append(chunk);
        }
        String[] reconstructed = joined.toString().split(";");
        assertEquals(entries.size(), reconstructed.length);
        for (int i = 0; i < entries.size(); i++) {
            GatewayPayloadCodec.EmojiEntry e = entries.get(i);
            assertEquals(e.id() + ":" + e.name() + ":" + e.alias() + ":" + (e.animated() ? "1" : "0"),
                    reconstructed[i]);
        }
    }

    @Test
    void emojiCatalogSyncNeverExceedsSixteenChunks() {
        List<GatewayPayloadCodec.EmojiEntry> entries = new ArrayList<>();
        for (int i = 0; i < 20_000; i++) {
            entries.add(emoji(i, false));
        }
        Map<String, String> fields = GatewayPayloadCodec.decodeFields(
                GatewayPayloadCodec.encodeEmojiCatalogSync("huge", entries));
        assertEquals("16", fields.get("chunkCount"), "chunk count is capped at 16 (fail-closed truncation)");
        assertTrue(fields.size() <= GatewayPayloadCodec.MAX_FIELDS);
        for (int i = 0; i < 16; i++) {
            assertTrue(fields.get("chunk." + i).getBytes(StandardCharsets.UTF_8).length
                    <= GatewayPayloadCodec.MAX_EMOJI_CATALOG_CHUNK_BYTES);
        }
    }

    @Test
    void emojiCatalogChunksWithPrefixWritesPrefixedKeys() {
        Map<String, String> out = new LinkedHashMap<>();
        out.put("ok", "true");
        List<GatewayPayloadCodec.EmojiEntry> withNull = new ArrayList<>();
        withNull.add(emoji(3, true));
        withNull.add(null);
        withNull.add(emoji(4, false));
        int written = GatewayPayloadCodec.encodeEmojiCatalogChunks("all", withNull, out);
        assertEquals(1, written);
        assertEquals("1", out.get("all.chunkCount"));
        assertTrue(out.get("all.chunk.0").contains(":emoji3:emoji3:1"));
        assertTrue(out.get("all.chunk.0").contains(":emoji4:emoji4:0"));

        Map<String, String> bare = new LinkedHashMap<>();
        assertEquals(0, GatewayPayloadCodec.encodeEmojiCatalogChunks("usable", List.of(), bare));
        assertEquals("0", bare.get("usable.chunkCount"));
        assertFalse(bare.containsKey("usable.chunk.0"));

        Map<String, String> unprefixed = new LinkedHashMap<>();
        GatewayPayloadCodec.encodeEmojiCatalogChunks("", List.of(emoji(1, false)), unprefixed);
        assertEquals("1", unprefixed.get("chunkCount"));
        assertTrue(unprefixed.containsKey("chunk.0"));
    }

    @Test
    void emojiCatalogChunksHonoursExplicitMaxChunksCap() {
        // E-P1-04: the maxChunks overload structurally bounds a caller (e.g. chat.emojis RPC
        // caps each set at 10 so all+usable stays inside the FMG1 budget).
        List<GatewayPayloadCodec.EmojiEntry> many = new ArrayList<>();
        for (int i = 0; i < 1_000; i++) {
            many.add(emoji(i, false));
        }
        Map<String, String> capped = new LinkedHashMap<>();
        assertEquals(2, GatewayPayloadCodec.encodeEmojiCatalogChunks("all", many, capped, 2));
        assertEquals("2", capped.get("all.chunkCount"));
        assertFalse(capped.containsKey("all.chunk.2"));

        Map<String, String> zero = new LinkedHashMap<>();
        assertEquals(0, GatewayPayloadCodec.encodeEmojiCatalogChunks("all", many, zero, 0));
        assertEquals("0", zero.get("all.chunkCount"));
        Map<String, String> negative = new LinkedHashMap<>();
        assertEquals(0, GatewayPayloadCodec.encodeEmojiCatalogChunks("all", many, negative, -3));
        assertEquals("0", negative.get("all.chunkCount"));

        List<GatewayPayloadCodec.EmojiEntry> huge = new ArrayList<>();
        for (int i = 0; i < 6_000; i++) {
            huge.add(emoji(i, false));
        }
        Map<String, String> clamped = new LinkedHashMap<>();
        assertEquals(GatewayPayloadCodec.MAX_EMOJI_CATALOG_CHUNKS,
                GatewayPayloadCodec.encodeEmojiCatalogChunks("all", huge, clamped, 99),
                "maxChunks is clamped to the hard 16-chunk ceiling");
    }

    @Test
    void emojiEntryLocalRecordNormalizesNullsAndBlankAlias() {
        GatewayPayloadCodec.EmojiEntry entry = new GatewayPayloadCodec.EmojiEntry("12345678901234567", "smile", null, false);
        assertEquals("smile", entry.alias());
        GatewayPayloadCodec.EmojiEntry blank = new GatewayPayloadCodec.EmojiEntry(null, null, "  ", true);
        assertEquals("", blank.id());
        assertEquals("", blank.name());
        assertEquals("", blank.alias());
    }
}
