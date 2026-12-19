package dev.fugu.gacha;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;

/**
 * B-279 C-02: server-side {@link GachaWireCodec} tail contract (design §3.4/§6). The S2C tail
 * keys ({@code historyPresent, history, codex, balanceOk, enchantMaxLevel, bandHints}) sit after
 * {@code rerollFullCostMinor} in exactly that order, round-trip through the real encoder/decoder,
 * default correctly for old-server shapes, and enforce the history/codex caps plus the
 * non-negative {@code enchantMaxLevel} rule on decode.
 */
class B279WireCodecTailTest {

    /** Minimal core JSON satisfying {@code requireCore}; tail keys are appended per test. */
    private static final String CORE_JSON =
            "{\"open\":true,\"seq\":1,\"scale\":2,\"pullCostMinor\":10000,"
                    + "\"ticketCostMinor\":10000,\"pityThreshold\":50,\"canReroll\":false,"
                    + "\"rerollItemCostMinor\":-1,\"rerollEnchantCostMinor\":-1,"
                    + "\"rerollLevelCostMinor\":-1";

    private static byte[] rawFrame(int magic, String json) {
        byte[] utf = json.getBytes(StandardCharsets.UTF_8);
        ByteBuffer buf = ByteBuffer.allocate(5 + utf.length);
        buf.putInt(magic);
        buf.put((byte) 1);
        buf.put(utf);
        return buf.array();
    }

    private static GachaWireCodec.HistoryEntry historyEntry(int index) {
        return new GachaWireCodec.HistoryEntry(
                "COMMON",
                "item-" + index,
                "鋭利",
                5,
                "COMMON",
                "TICKET",
                1_700_000_000_000L + index,
                index % 2 == 0,
                false,
                false,
                "");
    }

    private static GachaWireCodec.CodexEntry codexEntry(int index) {
        return new GachaWireCodec.CodexEntry(
                "COMMON", "コモン", 1, 9, 10, 10, index, "", false);
    }

    private static GachaWireCodec.GachaSnapshot snapshotWithTail(
            List<GachaWireCodec.HistoryEntry> history,
            List<GachaWireCodec.CodexEntry> codex,
            int enchantMaxLevel) {
        return new GachaWireCodec.GachaSnapshot(
                        true, 7L, 3L, 500L, 2, 10000L, 10000L, 1, 50, 0, 5, 0, false, false,
                        List.of(), "COMMON", "", "", false, false, false, List.of(), List.of(),
                        false, -1L, -1L, -1L, "")
                .withRerollFullCostMinor(350_000L)
                .withB279Tail(
                        true,
                        history,
                        codex,
                        false,
                        enchantMaxLevel,
                        List.of(
                                new GachaWireCodec.BandHint("COMMON", 1, 9, 10, 10),
                                new GachaWireCodec.BandHint("MORIMORI", 1500, 1850, 1851, 2048)));
    }

    @Test
    void b279TailRoundTripsAndKeyOrderIsFixed() {
        GachaWireCodec.GachaSnapshot snapshot =
                snapshotWithTail(
                        List.of(historyEntry(0), historyEntry(1)),
                        List.of(
                                codexEntry(3),
                                new GachaWireCodec.CodexEntry(
                                        "GOKUJO", "Prize A", 0, 0, 0, 0, 0, "prize-a", true)),
                        2048);
        byte[] encoded = GachaWireCodec.encodeSnapshotS2C(snapshot);
        String json = new String(encoded, 5, encoded.length - 5, StandardCharsets.UTF_8);

        // Key order: rerollFullCostMinor, then the six B-279 tail keys in contract order.
        int rerollFull = json.indexOf("\"rerollFullCostMinor\":");
        int historyPresent = json.indexOf("\"historyPresent\":");
        int history = json.indexOf("\"history\":[");
        int codex = json.indexOf("\"codex\":[");
        int balanceOk = json.indexOf("\"balanceOk\":");
        int enchantMax = json.indexOf("\"enchantMaxLevel\":");
        int bandHints = json.indexOf("\"bandHints\":[");
        assertTrue(rerollFull >= 0, json);
        assertTrue(rerollFull < historyPresent, json);
        assertTrue(historyPresent < history, json);
        assertTrue(history < codex, json);
        assertTrue(codex < balanceOk, json);
        assertTrue(balanceOk < enchantMax, json);
        assertTrue(enchantMax < bandHints, json);

        var decoded = GachaWireCodec.decodeSnapshotS2C(encoded);
        assertEquals(snapshot, decoded);
        assertTrue(decoded.historyPresent());
        assertEquals(2, decoded.history().size());
        assertEquals("item-1", decoded.history().get(1).itemNameJa());
        assertEquals(5, decoded.history().get(1).enchantLevel());
        assertEquals(2, decoded.codex().size());
        assertEquals(3, decoded.codex().get(0).ownedCount());
        assertTrue(decoded.codex().get(1).won());
        assertEquals("prize-a", decoded.codex().get(1).gokujoPrizeId());
        assertFalse(decoded.balanceOk());
        assertEquals(2048, decoded.enchantMaxLevel());
        assertEquals(2, decoded.bandHints().size());
        assertEquals(1851, decoded.bandHints().get(1).upsideMin());
        assertEquals(350_000L, decoded.rerollFullCostMinor());
    }

    @Test
    void oldServerShapeDecodeDefaults() {
        // No B-279 tail keys at all (and no B-248 tail beyond rerollFullCostMinor).
        String json = CORE_JSON + "}";
        var decoded = GachaWireCodec.decodeSnapshotS2C(rawFrame(GachaWireCodec.MAGIC_S2C, json));
        assertFalse(decoded.historyPresent());
        assertTrue(decoded.history().isEmpty());
        assertTrue(decoded.codex().isEmpty());
        assertTrue(decoded.balanceOk(), "old servers keep the legacy assumed-ok balance");
        assertEquals(0, decoded.enchantMaxLevel());
        assertTrue(decoded.bandHints().isEmpty());
        assertEquals(-1L, decoded.rerollFullCostMinor());
    }

    @Test
    void encodeCapsHistoryCodexAndClampsNegativeEnchantMax() {
        List<GachaWireCodec.HistoryEntry> history = new ArrayList<>();
        for (int i = 0; i < 31; i++) {
            history.add(historyEntry(i));
        }
        List<GachaWireCodec.CodexEntry> codex = new ArrayList<>();
        for (int i = 0; i < 65; i++) {
            codex.add(codexEntry(i));
        }
        GachaWireCodec.GachaSnapshot snapshot = snapshotWithTail(history, codex, -5);
        assertEquals(30, snapshot.history().size(), "first 30 history entries are kept");
        assertEquals(64, snapshot.codex().size(), "first 64 codex entries are kept");
        assertEquals(0, snapshot.enchantMaxLevel(), "negative enchantMaxLevel clamps to 0");

        var decoded =
                GachaWireCodec.decodeSnapshotS2C(GachaWireCodec.encodeSnapshotS2C(snapshot));
        assertEquals(30, decoded.history().size());
        assertEquals("item-29", decoded.history().get(29).itemNameJa());
        assertEquals(64, decoded.codex().size());
        assertEquals(0, decoded.enchantMaxLevel());
    }

    @Test
    void decodeRejectsHistory31Codex65AndNegativeEnchantMax() {
        String history31 =
                ",\"history\":["
                        + "{\"rarity\":\"COMMON\"},".repeat(30)
                        + "{\"rarity\":\"COMMON\"}]}";
        assertThrows(
                IllegalArgumentException.class,
                () ->
                        GachaWireCodec.decodeSnapshotS2C(
                                rawFrame(GachaWireCodec.MAGIC_S2C, CORE_JSON + history31)));

        String codex65 =
                ",\"codex\":["
                        + "{\"rarity\":\"COMMON\"},".repeat(64)
                        + "{\"rarity\":\"COMMON\"}]}";
        assertThrows(
                IllegalArgumentException.class,
                () ->
                        GachaWireCodec.decodeSnapshotS2C(
                                rawFrame(GachaWireCodec.MAGIC_S2C, CORE_JSON + codex65)));

        String negativeEnchant = ",\"enchantMaxLevel\":-1}";
        assertThrows(
                IllegalArgumentException.class,
                () ->
                        GachaWireCodec.decodeSnapshotS2C(
                                rawFrame(GachaWireCodec.MAGIC_S2C, CORE_JSON + negativeEnchant)));
    }
}
