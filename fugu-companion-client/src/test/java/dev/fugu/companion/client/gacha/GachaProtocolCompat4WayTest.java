package dev.fugu.companion.client.gacha;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.fugu.companion.client.gacha.GachaClientState.BootstrapPhase;
import dev.fugu.companion.client.gacha.GachaSnapshot.DropPity;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.util.List;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/**
 * B-248 contract 6: 4-way (old/new server × old/new client) wire compatibility, tail-field
 * defaults, sentinel/range discards, and the connection bootstrap + in-flight lock machine.
 */
class GachaProtocolCompat4WayTest {

    @BeforeEach
    void resetState() {
        GachaClientState.get().reset();
    }

    private static GachaSnapshot legacySnap(long seq, int pityThreshold) {
        return new GachaSnapshot(
                true, seq, 1L, 50_000L, 2, 10_000L, 10_000L, 3, pityThreshold, 1, 5, 0,
                false, false, List.of(), "COMMON", "IDLE", "COMMON",
                false, false, false, List.of(), List.of(), false, 0L, 0L, 0L, "");
    }

    private static GachaSnapshot newSnap(long seq, long epoch, long gen) {
        return legacySnap(seq, 50)
                .withUpsidePityInclusive(true)
                .withDropPities(
                        true,
                        true,
                        List.of(
                                new DropPity("CHEST", 7, 10),
                                new DropPity("SILK", 3, 10),
                                new DropPity("FISHING", 21, 24),
                                new DropPity("CRAZY_MOB", 9, 10),
                                new DropPity("SLOT", 34, 35)))
                .withConnectionEpochScreenGen(epoch, gen)
                .withRerollFullCostMinor(125_000L);
    }

    /** Established-shape snapshot with {@code open=false} (server cancel / close push). */
    private static GachaSnapshot closedSnap(long seq, long epoch, long gen) {
        return new GachaSnapshot(
                false, seq, 1L, 50_000L, 2, 10_000L, 10_000L, 3, 50, 1, 5, 0,
                false, false, List.of(), "COMMON", "IDLE", "COMMON",
                false, false, false, List.of(), List.of(), false, 0L, 0L, 0L, "",
                true, false, false, List.of(), epoch, gen, "", "", "", -1L, -1L);
    }

    /** Legacy-shaped snapshot carrying non-default server prices (scale 2). */
    private static GachaSnapshot pricedSnap(long seq) {
        return new GachaSnapshot(
                true, seq, 1L, 50_000L, 2, 12_345L, 23_456L, 3, 50, 1, 5, 0,
                false, false, List.of(), "COMMON", "IDLE", "COMMON",
                false, false, false, List.of(), List.of(), false, 0L, 0L, 0L, "");
    }

    private static byte[] frameRaw(int magic, String json) {
        byte[] utf8 = json.getBytes(StandardCharsets.UTF_8);
        ByteBuffer buf = ByteBuffer.allocate(5 + utf8.length);
        buf.putInt(magic);
        buf.put((byte) 1);
        buf.put(utf8);
        return buf.array();
    }

    private static String coreJson(long seq) {
        return "{"
                + "\"open\":true,\"seq\":" + seq + ",\"eventId\":1,\"balanceMinor\":50000,"
                + "\"scale\":2,\"pullCostMinor\":10000,\"ticketCostMinor\":10000,"
                + "\"pityCount\":3,\"pityThreshold\":50,\"dailyBought\":1,\"dailyCap\":5,"
                + "\"pendingCount\":0,\"hasResumeSession\":false,\"inFlight\":false,"
                + "\"tickets\":[],\"selectedRarity\":\"COMMON\",\"animPhase\":\"IDLE\","
                + "\"showcaseTier\":\"COMMON\",\"fakeoutUpgrade\":false,"
                + "\"pityTriggered\":false,\"freeSpinTriggered\":false,"
                + "\"reelStripMaterials\":[],\"outcomes\":[],"
                + "\"canReroll\":false,\"rerollItemCostMinor\":0,\"rerollEnchantCostMinor\":0,"
                + "\"rerollLevelCostMinor\":0,\"notice\":\"\"}";
    }

    // ---------- wire round-trips / old-server fallback ----------

    @Test
    void newServerSnapshotTailRoundTripsByteIdenticalFields() {
        GachaSnapshot orig =
                newSnap(9, 7, 3)
                        .withLastAck("req-abcdef12", "OK")
                        .withActiveSession("session-xyz", 4L);
        GachaSnapshot decoded =
                GachaProtocolCodec.decodeSnapshotS2C(GachaProtocolCodec.encodeSnapshotS2C(orig));
        assertEquals(orig, decoded);
        assertTrue(decoded.upsidePityInclusive());
        assertTrue(decoded.dropPitiesPresent());
        assertTrue(decoded.dropPityEnabled());
        assertEquals(5, decoded.dropPities().size());
        assertEquals(new DropPity("FISHING", 21, 24), decoded.dropPities().get(2));
        assertEquals(7L, decoded.connectionEpoch());
        assertEquals(3L, decoded.screenGen());
        assertEquals("req-abcdef12", decoded.lastAckRequestId());
        assertEquals("OK", decoded.lastAckStatus());
        assertEquals("session-xyz", decoded.activeSessionId());
        assertEquals(4L, decoded.activeSessionVersion());
        assertEquals(125_000L, decoded.rerollFullCostMinor());
        assertTrue(decoded.hasActiveSession());
        assertEquals(50, decoded.pityThreshold());
    }

    @Test
    void oldServerWireWithoutTailDecodesToDefaults() {
        byte[] wire = frameRaw(GachaProtocolCodec.MAGIC_S2C, coreJson(11));
        GachaSnapshot decoded = GachaProtocolCodec.decodeSnapshotS2C(wire);
        assertEquals(11L, decoded.seq());
        assertEquals(50, decoded.pityThreshold());
        assertFalse(decoded.upsidePityInclusive());
        assertFalse(decoded.dropPitiesPresent());
        assertFalse(decoded.dropPityEnabled());
        assertTrue(decoded.dropPities().isEmpty());
        assertEquals(0L, decoded.connectionEpoch());
        assertEquals(0L, decoded.screenGen());
        assertEquals("", decoded.lastAckRequestId());
        assertEquals("", decoded.activeSessionId());
        assertEquals(-1L, decoded.activeSessionVersion());
        assertEquals(-1L, decoded.rerollFullCostMinor());
        assertTrue(decoded.hasLegacyTailDefaults());
        assertFalse(decoded.hasActiveSession());
    }

    // ---------- B-279 tail: old-server defaults / server-shaped raw wire / discards ----------

    private static String b279TailJson() {
        return ",\"historyPresent\":true"
                + ",\"history\":[{\"rarity\":\"RARE\",\"itemNameJa\":\"ダイヤの剣\","
                + "\"enchantNameJa\":\"ダメージ増加\",\"enchantLevel\":95,\"tier\":\"RARE\","
                + "\"source\":\"MULTI\",\"createdMs\":1734000000000,\"upside\":true,\"pity\":false,"
                + "\"freeSpin\":true,\"gokujoPrizeName\":\"\"}]"
                + ",\"codex\":[{\"rarity\":\"RARE\",\"labelJa\":\"レア\",\"mainMin\":28,\"mainMax\":58,"
                + "\"upsideMin\":59,\"upsideMax\":95,\"ownedCount\":2,\"gokujoPrizeId\":\"\",\"won\":false},"
                + "{\"rarity\":\"GOKUJO\",\"labelJa\":\"豪華景品A\",\"mainMin\":0,\"mainMax\":0,"
                + "\"upsideMin\":0,\"upsideMax\":0,\"ownedCount\":0,\"gokujoPrizeId\":\"gokujo-a\","
                + "\"won\":true}]"
                + ",\"balanceOk\":false,\"enchantMaxLevel\":2048"
                + ",\"bandHints\":[{\"rarity\":\"RARE\",\"mainMin\":28,\"mainMax\":58,"
                + "\"upsideMin\":59,\"upsideMax\":95}]"
                + ",\"selectionEchoRequestId\":\"sel-req-4242\"";
    }

    private static String b248DefaultsJson() {
        return ",\"upsidePityInclusive\":false,\"dropPitiesPresent\":false,"
                + "\"dropPityEnabled\":false,\"dropPities\":[],\"connectionEpoch\":0,"
                + "\"screenGen\":0,\"lastAckRequestId\":\"\",\"lastAckStatus\":\"\","
                + "\"activeSessionId\":\"\",\"activeSessionVersion\":-1,\"rerollFullCostMinor\":-1";
    }

    @Test
    void b279OldServerWireDecodesToTailDefaults() {
        GachaSnapshot decoded =
                GachaProtocolCodec.decodeSnapshotS2C(frameRaw(GachaProtocolCodec.MAGIC_S2C, coreJson(21)));
        assertEquals(21L, decoded.seq());
        assertFalse(decoded.historyPresent());
        assertTrue(decoded.history().isEmpty());
        assertTrue(decoded.codex().isEmpty());
        assertTrue(decoded.balanceOk()); // old server: balance assumed fetched
        assertEquals(0, decoded.enchantMaxLevel()); // old server: unknown
        assertTrue(decoded.bandHints().isEmpty());
        assertEquals("", decoded.selectionEchoRequestId()); // old server: never echoes
        assertTrue(decoded.hasLegacyB279TailDefaults());
        assertTrue(decoded.hasLegacyTailDefaults());
    }

    @Test
    void b279LegacyTailDefaultsRequiresEmptySelectionEcho() {
        // Fix-5 P3: an echo-only non-empty selectionEchoRequestId is not a legacy default
        // tail, even when every other B-279 tail field is at its old-server default.
        GachaSnapshot legacy = legacySnap(26, 50);
        assertTrue(legacy.hasLegacyB279TailDefaults());
        assertEquals("", legacy.selectionEchoRequestId());
        GachaSnapshot echoOnly = legacy.withSelectionEcho("sel-req-echo-only");
        assertEquals("sel-req-echo-only", echoOnly.selectionEchoRequestId());
        assertFalse(echoOnly.hasLegacyB279TailDefaults());
    }

    @Test
    void b279ServerShapedRawWireDecodesAndReencodesByteIdentical() {
        String core = coreJson(22);
        String expectedJson = core.substring(0, core.length() - 1) + b248DefaultsJson() + b279TailJson() + "}";
        GachaSnapshot decoded =
                GachaProtocolCodec.decodeSnapshotS2C(frameRaw(GachaProtocolCodec.MAGIC_S2C, expectedJson));
        assertEquals(22L, decoded.seq());
        assertTrue(decoded.historyPresent());
        assertEquals(1, decoded.history().size());
        assertEquals("ダイヤの剣", decoded.history().get(0).itemNameJa());
        assertEquals(95, decoded.history().get(0).enchantLevel());
        assertTrue(decoded.history().get(0).upside());
        assertTrue(decoded.history().get(0).freeSpin());
        assertEquals(2, decoded.codex().size());
        assertEquals(28, decoded.codex().get(0).mainMin());
        assertEquals(2, decoded.codex().get(0).ownedCount());
        assertTrue(decoded.codex().get(1).won());
        assertFalse(decoded.balanceOk());
        assertEquals(2048, decoded.enchantMaxLevel());
        assertEquals(1, decoded.bandHints().size());
        assertEquals(95, decoded.bandHints().get(0).upsideMax());
        assertEquals("sel-req-4242", decoded.selectionEchoRequestId());
        assertFalse(decoded.hasLegacyB279TailDefaults());

        // Re-encoding reproduces the server-shaped byte order exactly (WC/PC mirror).
        byte[] wire = GachaProtocolCodec.encodeSnapshotS2C(decoded);
        assertEquals(expectedJson, new String(wire, 5, wire.length - 5, StandardCharsets.UTF_8));

        // The tail also flows through the client-state bootstrap untouched.
        GachaClientState st = GachaClientState.get();
        assertTrue(st.acceptSnapshot(newSnap(1, 7, 0).withB279Tail(
                true, decoded.history(), decoded.codex(), false, 2048, decoded.bandHints())));
        assertEquals(BootstrapPhase.ESTABLISHING, st.phase());
        assertEquals(decoded.history(), st.snapshot().history());
        assertFalse(st.snapshot().balanceOk());
    }

    @Test
    void b279NegativeMaxLevelAndOversizeHistoryAreDiscarded() {
        String core = coreJson(23);
        String badLevel =
                core.substring(0, core.length() - 1) + b248DefaultsJson()
                        + ",\"historyPresent\":false,\"history\":[],\"codex\":[],\"balanceOk\":true,"
                        + "\"enchantMaxLevel\":-1,\"bandHints\":[]}";
        assertThrows(
                IllegalArgumentException.class,
                () -> GachaProtocolCodec.decodeSnapshotS2C(frameRaw(GachaProtocolCodec.MAGIC_S2C, badLevel)));

        StringBuilder many = new StringBuilder();
        for (int i = 0; i < GachaSnapshot.MAX_HISTORY_ENTRIES + 1; i++) {
            if (i > 0) many.append(',');
            many.append("{\"rarity\":\"COMMON\",\"itemNameJa\":\"\",\"enchantNameJa\":\"\","
                    + "\"enchantLevel\":1,\"tier\":\"COMMON\",\"source\":\"COIN\",\"createdMs\":1,"
                    + "\"upside\":false,\"pity\":false,\"freeSpin\":false,\"gokujoPrizeName\":\"\"}");
        }
        String oversize =
                core.substring(0, core.length() - 1) + b248DefaultsJson()
                        + ",\"historyPresent\":true,\"history\":[" + many + "],\"codex\":[],"
                        + "\"balanceOk\":true,\"enchantMaxLevel\":0,\"bandHints\":[]}";
        assertThrows(
                IllegalArgumentException.class,
                () -> GachaProtocolCodec.decodeSnapshotS2C(frameRaw(GachaProtocolCodec.MAGIC_S2C, oversize)));
    }

    @Test
    void oldClientWireWithoutTailDecodesToDefaults() {
        byte[] wire =
                frameRaw(
                        GachaProtocolCodec.MAGIC_C2S,
                        "{\"type\":\"PULL_COIN\",\"rarity\":\"\",\"count\":0}");
        GachaAction decoded = GachaProtocolCodec.decodeActionC2S(wire);
        assertEquals("PULL_COIN", decoded.type());
        assertEquals("", decoded.clientCaps());
        assertEquals(0L, decoded.screenGen());
        assertEquals("", decoded.requestId());
        assertEquals("", decoded.expectedSessionId());
        assertEquals(-1L, decoded.expectedSessionVersion());
        assertEquals(-1L, decoded.expectedCostMinor());
        assertFalse(decoded.isNewClient());
    }

    @Test
    void inconsistentSentinelAndRangesAreDiscarded() {
        // sentinel contradiction: non-empty id with version -1
        GachaSnapshot badSentinel = newSnap(3, 7, 1).withActiveSession("session-1", -1L);
        assertThrows(
                IllegalArgumentException.class,
                () ->
                        GachaProtocolCodec.decodeSnapshotS2C(
                                GachaProtocolCodec.encodeSnapshotS2C(badSentinel)));
        // empty id with version >= 0
        GachaSnapshot badSentinel2 = newSnap(3, 7, 1).withActiveSession("", 0L);
        assertThrows(
                IllegalArgumentException.class,
                () ->
                        GachaProtocolCodec.decodeSnapshotS2C(
                                GachaProtocolCodec.encodeSnapshotS2C(badSentinel2)));
        // rerollFullCostMinor < -1
        GachaSnapshot badFull = newSnap(3, 7, 1).withRerollFullCostMinor(-2L);
        assertThrows(
                IllegalArgumentException.class,
                () ->
                        GachaProtocolCodec.decodeSnapshotS2C(
                                GachaProtocolCodec.encodeSnapshotS2C(badFull)));
        // unknown drop-pity source
        GachaSnapshot badSource =
                newSnap(3, 7, 1)
                        .withDropPities(true, true, List.of(new DropPity("UNKNOWN", 1, 10)));
        assertThrows(
                IllegalArgumentException.class,
                () ->
                        GachaProtocolCodec.decodeSnapshotS2C(
                                GachaProtocolCodec.encodeSnapshotS2C(badSource)));
        // missing mandatory core field (no pityThreshold)
        String noCore =
                "{\"open\":true,\"seq\":1,\"scale\":2,\"pullCostMinor\":0,\"ticketCostMinor\":0,"
                        + "\"canReroll\":false,\"rerollItemCostMinor\":0,"
                        + "\"rerollEnchantCostMinor\":0,\"rerollLevelCostMinor\":0}";
        assertThrows(
                IllegalArgumentException.class,
                () ->
                        GachaProtocolCodec.decodeSnapshotS2C(
                                frameRaw(GachaProtocolCodec.MAGIC_S2C, noCore)));
    }

    @Test
    void allFifteenC2sRoundTripWithNewClientTail() {
        String caps = GachaProtocolCodec.CLIENT_CAP_REROLL_V1;
        String reqId = "12345678-1234-1234-1234-1234567890ab";
        List<GachaAction> actions =
                List.of(
                        new GachaAction("OPEN", "", 0, caps, 5L, "", "", -1L, -1L),
                        new GachaAction("SELECT_RARITY", "EPIC", 0, caps, 5L, "", "", -1L, -1L),
                        new GachaAction("PULL_COIN", "", 0, caps, 5L, reqId, "", -1L, 10_000L),
                        new GachaAction("OPEN_TICKET", "EPIC", 1, caps, 5L, reqId, "", -1L, -1L),
                        new GachaAction("OPEN_MULTI", "EPIC", 10, caps, 5L, reqId, "", -1L, -1L),
                        new GachaAction("BUY_TICKET", "", 3, caps, 5L, reqId, "", -1L, 30_000L),
                        new GachaAction(
                                "CONFIRM_SESSION", "", 0, caps, 5L, reqId, "session-1", 2L, -1L),
                        new GachaAction("CLAIM", "", 0, caps, 5L, reqId, "", -1L, -1L),
                        new GachaAction("RESUME", "", 0, caps, 5L, "", "", -1L, -1L),
                        new GachaAction("CLASSIC", "", 0, caps, 5L, "", "", -1L, -1L),
                        new GachaAction("CLOSE", "", 0, caps, 5L, "", "", -1L, -1L),
                        new GachaAction(
                                "REROLL_ITEM", "", 0, caps, 5L, reqId, "session-1", 2L, 50_000L),
                        new GachaAction(
                                "REROLL_ENCHANT", "", 0, caps, 5L, reqId, "session-1", 2L, 0L),
                        new GachaAction(
                                "REROLL_LEVEL", "", 0, caps, 5L, reqId, "session-1", 2L, 75_000L),
                        new GachaAction(
                                "REROLL_FULL", "", 0, caps, 5L, reqId, "session-1", 2L, 125_000L));
        assertEquals(15, actions.size());
        for (GachaAction act : actions) {
            assertTrue(act.isValid(), () -> "invalid: " + act);
            assertTrue(act.isNewClient(), () -> "caps: " + act);
            byte[] wire = GachaProtocolCodec.encodeActionC2S(act);
            String json = new String(wire, 5, wire.length - 5, StandardCharsets.UTF_8);
            assertTrue(json.contains("\"clientCaps\":\"companion_reroll_v1\""), json);
            assertTrue(json.contains("\"screenGen\":5"), json);
            assertTrue(json.contains("\"expectedSessionVersion\":"), json);
            assertTrue(json.contains("\"expectedCostMinor\":"), json);
            assertEquals(act, GachaProtocolCodec.decodeActionC2S(wire));
        }
        assertEquals(15, GachaAction.VALID_ACTION_TYPES.size());
        // CONFIRM_SESSION requires the versioned session binding.
        assertFalse(GachaAction.confirmSession("", -1L).isValid());
        assertTrue(GachaAction.confirmSession("s1", 0L).isValid());
        assertFalse(new GachaAction("CLAIM", "", 0, caps, 5L, "bad id!", "", -1L, -1L).isValid());
        assertFalse(new GachaAction("CLAIM", "", 0, caps, 5L, "", "s1", -1L, -1L).isValid());
    }

    @Test
    void legacyFactoriesStillProduceValidActions() {
        assertTrue(GachaAction.pullCoin().isValid());
        assertTrue(GachaAction.reroll("FULL").isValid());
        assertEquals("REROLL_FULL", GachaAction.reroll("FULL").type());
        assertFalse(GachaAction.reroll("NOPE").isValid());
    }

    // ---------- Fix-5: selectionEchoRequestId + 4-way compat viewpoints ----------

    @Test
    void selectionEchoNonEmptyRoundTripsAndFlowsThroughClientState() {
        String echoId = "12345678-1234-1234-1234-1234567890ab";
        GachaSnapshot orig = newSnap(9, 7, 1).withSelectionEcho(echoId);
        byte[] wire = GachaProtocolCodec.encodeSnapshotS2C(orig);
        String json = new String(wire, 5, wire.length - 5, StandardCharsets.UTF_8);
        // Fix-5 key is the final S2C key, immediately after bandHints (server mirror order).
        assertTrue(json.contains("\"selectionEchoRequestId\":\"" + echoId + "\""), json);
        assertTrue(json.indexOf("\"bandHints\":[") < json.indexOf("\"selectionEchoRequestId\":"), json);
        assertTrue(json.endsWith(",\"selectionEchoRequestId\":\"" + echoId + "\"}"), json);

        GachaSnapshot decoded = GachaProtocolCodec.decodeSnapshotS2C(wire);
        assertEquals(orig, decoded);
        assertEquals(echoId, decoded.selectionEchoRequestId());

        // Normalization mirrors the request-id cap: null -> "", overlong truncated to 64.
        assertEquals("", orig.withSelectionEcho(null).selectionEchoRequestId());
        assertEquals(64, orig.withSelectionEcho("x".repeat(100)).selectionEchoRequestId().length());

        // The echo reaches the established client snapshot untouched (pending-match premise).
        GachaClientState st = GachaClientState.get();
        assertTrue(st.acceptSnapshot(newSnap(1, 7, 0)));
        assertTrue(st.acceptSnapshot(newSnap(2, 7, 1)));
        assertTrue(st.acceptSnapshot(decoded));
        assertEquals(echoId, st.snapshot().selectionEchoRequestId());
    }

    @Test
    void preFix5WireWithoutSelectionEchoDecodesToEmptyDefault() {
        // Immediate predecessor server: full B-248/B-279 tail present, Fix-5 key absent.
        String core = coreJson(24);
        String preFix5Json =
                core.substring(0, core.length() - 1) + b248DefaultsJson()
                        + ",\"historyPresent\":false,\"history\":[],\"codex\":[],"
                        + "\"balanceOk\":true,\"enchantMaxLevel\":0,\"bandHints\":[]}";
        GachaSnapshot decoded =
                GachaProtocolCodec.decodeSnapshotS2C(frameRaw(GachaProtocolCodec.MAGIC_S2C, preFix5Json));
        assertEquals(24L, decoded.seq());
        assertEquals("", decoded.selectionEchoRequestId());
        // An empty echo can never equal a pending non-empty requestId: old servers never
        // confirm a rarity selection (the screen side must stay pending / revert on timeout).
        assertFalse("sel-req-pending-1".equals(decoded.selectionEchoRequestId()));

        // Earliest old-server wire (core fields only) takes the same default.
        GachaSnapshot coreOnly =
                GachaProtocolCodec.decodeSnapshotS2C(frameRaw(GachaProtocolCodec.MAGIC_S2C, coreJson(25)));
        assertEquals("", coreOnly.selectionEchoRequestId());
    }

    @Test
    void openFalseCancelSnapshotAcceptedForPendingOpenDiscard() {
        GachaClientState st = GachaClientState.get();
        assertTrue(st.acceptSnapshot(newSnap(1, 7, 0)));
        assertTrue(st.acceptSnapshot(newSnap(2, 7, 1)));
        assertEquals(BootstrapPhase.ESTABLISHED, st.phase());

        // The cancel push survives the wire with its identity tuple (epoch/screenGen/seq) intact.
        GachaSnapshot closed = closedSnap(3, 7, 1);
        GachaSnapshot decodedClosed =
                GachaProtocolCodec.decodeSnapshotS2C(GachaProtocolCodec.encodeSnapshotS2C(closed));
        assertEquals(closed, decodedClosed);
        assertFalse(decodedClosed.open());

        // ClientState accepts it, so the pending-open side can observe open=false + the newer
        // seq and discard its pending entry (screen-side discard itself is the fabric lane).
        assertTrue(st.acceptSnapshot(decodedClosed));
        assertFalse(st.snapshot().open());
        assertEquals(3L, st.snapshot().seq());
        assertEquals(7L, st.snapshot().connectionEpoch());
        assertEquals(1L, st.snapshot().screenGen());
    }

    @Test
    void outOfOrderSeqAtOrBelowLastAppliedIsDiscarded() {
        GachaClientState st = GachaClientState.get();
        assertTrue(st.acceptSnapshot(newSnap(1, 7, 0)));
        assertTrue(st.acceptSnapshot(newSnap(2, 7, 1)));
        assertEquals(BootstrapPhase.ESTABLISHED, st.phase());

        // Equal and lower seq are out-of-order deliveries: discarded, state retained.
        assertFalse(st.acceptSnapshot(newSnap(2, 7, 1)));
        assertFalse(st.acceptSnapshot(newSnap(1, 7, 1)));
        assertEquals(2L, st.lastAppliedSeq());

        assertTrue(st.acceptSnapshot(newSnap(3, 7, 1)));
        // A late echo carrying an already-applied seq must not overwrite the current snapshot.
        assertFalse(st.acceptSnapshot(newSnap(3, 7, 1).withSelectionEcho("late-req-0001")));
        assertEquals(3L, st.lastAppliedSeq());
        assertEquals("", st.snapshot().selectionEchoRequestId());
    }

    @Test
    void nonDefaultPricesRoundTripThroughWireStateAndFormat() {
        GachaSnapshot orig = pricedSnap(6);
        GachaSnapshot decoded =
                GachaProtocolCodec.decodeSnapshotS2C(GachaProtocolCodec.encodeSnapshotS2C(orig));
        assertEquals(orig, decoded);
        assertEquals(12_345L, decoded.pullCostMinor());
        assertEquals(23_456L, decoded.ticketCostMinor());
        // Display material: the server's effective prices format from the snapshot values.
        assertEquals("¥123.45", GachaSnapshot.formatYen(decoded.pullCostMinor(), decoded.scale()));
        assertEquals("¥234.56", GachaSnapshot.formatYen(decoded.ticketCostMinor(), decoded.scale()));

        GachaClientState st = GachaClientState.get();
        assertTrue(st.acceptSnapshot(decoded));
        assertEquals(BootstrapPhase.LEGACY_SERVER, st.phase());
        assertEquals(12_345L, st.snapshot().pullCostMinor());
        assertEquals(23_456L, st.snapshot().ticketCostMinor());
    }

    // ---------- bootstrap state machine ----------

    @Test
    void newServerBootstrapEstablishesOnlyOnPendingGeneration() {
        GachaClientState st = GachaClientState.get();
        assertEquals(BootstrapPhase.UNESTABLISHED, st.phase());

        // Initial server push (E>0, gen=0) accepted -> ESTABLISHING with pending gen 1.
        assertTrue(st.acceptSnapshot(newSnap(1, 7, 0)));
        assertEquals(BootstrapPhase.ESTABLISHING, st.phase());
        assertEquals(7L, st.activeConnectionEpoch());
        assertEquals(1L, st.pendingScreenGen());

        // Foreign/future generation and stale seq are discarded while establishing.
        assertFalse(st.acceptSnapshot(newSnap(2, 7, 99)));
        assertFalse(st.acceptSnapshot(newSnap(1, 7, 1)));
        assertEquals(BootstrapPhase.ESTABLISHING, st.phase());

        // Adopted generation establishes; subsequent pushes need strict gen + newer seq.
        assertTrue(st.acceptSnapshot(newSnap(2, 7, 1)));
        assertEquals(BootstrapPhase.ESTABLISHED, st.phase());
        assertEquals(1L, st.currentScreenGen());
        assertTrue(st.isActionable());
        assertFalse(st.acceptSnapshot(newSnap(2, 7, 1))); // seq not monotonic
        assertFalse(st.acceptSnapshot(newSnap(3, 7, 2))); // future gen
        assertFalse(st.acceptSnapshot(newSnap(3, 0, 0))); // tail dropped: never downgrade
        assertFalse(st.acceptSnapshot(newSnap(3, 8, 1))); // foreign epoch
        assertTrue(st.acceptSnapshot(newSnap(3, 7, 1)));
        assertEquals(3L, st.lastAppliedSeq());

        // Reopen allocates the next pending generation and rejects the old one.
        assertEquals(2L, st.beginReopen());
        assertEquals(BootstrapPhase.ESTABLISHING, st.phase());
        assertFalse(st.acceptSnapshot(newSnap(4, 7, 1)));
        assertTrue(st.acceptSnapshot(newSnap(4, 7, 2)));
        assertEquals(BootstrapPhase.ESTABLISHED, st.phase());
        assertEquals(2L, st.currentScreenGen());
    }

    @Test
    void legacyServerFixesAndRejectsAnomalousMixIns() {
        GachaClientState st = GachaClientState.get();
        assertTrue(st.acceptSnapshot(legacySnap(1, 75)));
        assertEquals(BootstrapPhase.LEGACY_SERVER, st.phase());
        assertTrue(st.isActionable());
        assertEquals(75, st.snapshot().pityThreshold()); // custom threshold preserved

        assertTrue(st.acceptSnapshot(legacySnap(2, 75)));
        assertFalse(st.acceptSnapshot(legacySnap(2, 75))); // stale seq
        // Anomalous epoch>0 mix-in is discarded, not adopted.
        assertFalse(st.acceptSnapshot(newSnap(3, 7, 0)));
        assertEquals(BootstrapPhase.LEGACY_SERVER, st.phase());
        assertEquals(2L, st.lastAppliedSeq());
    }

    @Test
    void fourWayWireAcceptanceThroughClientState() {
        GachaClientState st = GachaClientState.get();
        // old x old: 3-field action + 28-field snapshot both still work.
        assertNotNull(st.onSnapshotBytes(frameRaw(GachaProtocolCodec.MAGIC_S2C, coreJson(1))));
        assertEquals(BootstrapPhase.LEGACY_SERVER, st.phase());

        st.reset();
        // new x new through actual wire bytes.
        GachaSnapshot accepted =
                st.onSnapshotBytes(GachaProtocolCodec.encodeSnapshotS2C(newSnap(1, 3, 0)));
        assertNotNull(accepted);
        assertEquals(BootstrapPhase.ESTABLISHING, st.phase());
        GachaSnapshot established =
                st.onSnapshotBytes(GachaProtocolCodec.encodeSnapshotS2C(newSnap(2, 3, 1)));
        assertNotNull(established);
        assertEquals(BootstrapPhase.ESTABLISHED, st.phase());
        // Discarded wire still decodes but is not applied (null return, snapshot retained).
        GachaSnapshot discarded =
                st.onSnapshotBytes(GachaProtocolCodec.encodeSnapshotS2C(newSnap(3, 3, 9)));
        assertNull(discarded);
        assertEquals(established, st.snapshot());
    }

    @Test
    void inFlightLockReleasesOnlyOnMatchingAckReopenAndDisconnect() {
        GachaClientState st = GachaClientState.get();
        assertTrue(st.acceptSnapshot(newSnap(1, 7, 0)));
        assertTrue(st.acceptSnapshot(newSnap(2, 7, 1)));
        assertTrue(st.tryBeginInFlight("req-12345678"));
        assertFalse(st.tryBeginInFlight("req-87654321")); // one press one lock

        // Non-matching ack does not release.
        assertTrue(st.acceptSnapshot(newSnap(3, 7, 1).withLastAck("req-other999", "OK")));
        assertTrue(st.hasInFlightRequest());

        // Contract 4.4 (P1-5): there is no elapsed-time release. Accepted pushes carrying no (or
        // a foreign) lastAck keep the lock, and a second press with a fresh UUID stays refused —
        // no timeout may free the lock for a new-UUID re-send that could double-execute.
        assertTrue(st.acceptSnapshot(newSnap(4, 7, 1).withLastAck("", "")));
        assertTrue(st.hasInFlightRequest());
        assertFalse(st.tryBeginInFlight("req-87654321"));
        assertEquals("req-12345678", st.inFlightRequestId());

        // Matching ack releases and records status.
        assertTrue(st.acceptSnapshot(newSnap(5, 7, 1).withLastAck("req-12345678", "OK")));
        assertFalse(st.hasInFlightRequest());
        assertEquals("OK", st.lastAckStatus());

        // Reopen (screen recreation) releases.
        assertTrue(st.tryBeginInFlight("req-12345678"));
        st.beginReopen();
        assertFalse(st.hasInFlightRequest());

        // Disconnect (reset) releases. (Reopen above allocated pending gen 2.)
        assertTrue(st.acceptSnapshot(newSnap(6, 7, 2)));
        assertTrue(st.tryBeginInFlight("req-12345678"));
        st.reset();
        assertFalse(st.hasInFlightRequest());
    }

    @Test
    void displayPityRemainingInclusiveVsLegacy() {
        GachaSnapshot inclusive =
                newSnap(1, 7, 1)
                        .withUpsidePityInclusive(true);
        // threshold 50: 49 streaks -> next pull guaranteed (remaining 1); 0 -> 50.
        GachaSnapshot at49 =
                new GachaSnapshot(
                        true, 1L, 1L, 0L, 2, 0L, 0L, 49, 50, 0, 5, 0, false, false,
                        List.of(), "COMMON", "IDLE", "COMMON", false, false, false,
                        List.of(), List.of(), false, 0L, 0L, 0L, "",
                        true, false, false, List.of(), 0L, 0L, "", "", "", -1L, -1L);
        assertEquals(1, at49.displayPityRemaining());
        GachaSnapshot legacyAt49 =
                new GachaSnapshot(
                        true, 1L, 1L, 0L, 2, 0L, 0L, 49, 50, 0, 5, 0, false, false,
                        List.of(), "COMMON", "IDLE", "COMMON", false, false, false,
                        List.of(), List.of(), false, 0L, 0L, 0L, "");
        assertEquals(1, legacyAt49.displayPityRemaining());
        GachaSnapshot legacyAt50 =
                new GachaSnapshot(
                        true, 1L, 1L, 0L, 2, 0L, 0L, 50, 50, 0, 5, 0, false, false,
                        List.of(), "COMMON", "IDLE", "COMMON", false, false, false,
                        List.of(), List.of(), false, 0L, 0L, 0L, "");
        assertEquals(0, legacyAt50.displayPityRemaining());
        assertEquals(50, inclusive.pityThreshold());
    }
}
