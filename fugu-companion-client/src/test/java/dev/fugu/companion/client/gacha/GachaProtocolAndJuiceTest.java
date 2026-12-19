package dev.fugu.companion.client.gacha;

import static org.junit.jupiter.api.Assertions.*;

import dev.fugu.companion.client.gacha.GachaJuiceEngine.Phase;
import dev.fugu.companion.client.gacha.GachaLayoutMath.Layout;
import dev.fugu.companion.client.gacha.GachaLayoutMath.Rect;
import dev.fugu.companion.client.gacha.GachaSnapshot.BandHint;
import dev.fugu.companion.client.gacha.GachaSnapshot.CodexEntry;
import dev.fugu.companion.client.gacha.GachaSnapshot.HistoryEntry;
import dev.fugu.companion.client.gacha.GachaSnapshot.PullOutcome;
import dev.fugu.companion.client.gacha.GachaSnapshot.TicketStock;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Random;
import org.junit.jupiter.api.Test;

class GachaProtocolAndJuiceTest {

    private static List<TicketStock> allElevenRarities() {
        return List.of(
                new TicketStock("DIRT", "ダート", 12, 0x8B7355),
                new TicketStock("POTETO", "ポテト", 7, 0xE8C84A),
                new TicketStock("COMMON", "コモン", 25, 0xB8C0CC),
                new TicketStock("UNCOMMON", "アンコモン", 10, 0x55FF55),
                new TicketStock("RARE", "レア", 6, 0x55FFFF),
                new TicketStock("EPIC", "エピック", 4, 0xE066FF),
                new TicketStock("ULTIMATE", "アルティメット", 3, 0xAA44FF),
                new TicketStock("LEGENDARY", "レジェンダリー", 2, 0xFFAA00),
                new TicketStock("GODLIKE", "ゴッド", 1, 0x00D4D4),
                new TicketStock("MORIMORI", "かんたもりもり", 1, 0x32CD32),
                new TicketStock("GOKUJO", "極上", 1, 0xFF4455));
    }

    private static List<PullOutcome> tenOutcomesWithFlags() {
        List<PullOutcome> list = new ArrayList<>(10);
        String[] tiers = {
            "COMMON", "UNCOMMON", "RARE", "COMMON", "EPIC",
            "UNCOMMON", "RARE", "LEGENDARY", "EPIC", "MYTHIC"
        };
        for (int i = 0; i < 10; i++) {
            list.add(
                    new PullOutcome(
                            i == 9 ? "NETHERITE_SWORD" : "DIAMOND_PICKAXE",
                            i == 9 ? "ネザライトの剣" : "ダイヤのツルハシ",
                            i == 9 ? "ダメージ増加" : "効率強化",
                            (i + 1) * 160,
                            tiers[i],
                            "LEGENDARY",
                            i == 7,
                            i == 9,
                            false,
                            ""));
        }
        return List.copyOf(list);
    }

    private static List<String> sixteenStripMaterials() {
        List<String> strip = new ArrayList<>(16);
        for (int i = 0; i < 16; i++) {
            strip.add(i == 12 ? "NETHERITE_SWORD" : "DIAMOND_SWORD");
        }
        return List.copyOf(strip);
    }

    @Test
    void s2cSnapshotRoundTripPreservesAllElevenRaritiesTenOutcomesAndJapanese() {
        GachaSnapshot orig =
                new GachaSnapshot(
                        true,
                        42L,
                        9L,
                        1_234_500L,
                        2,
                        10_000L,
                        10_000L,
                        82,
                        90,
                        3,
                        5,
                        2,
                        true,
                        false,
                        allElevenRarities(),
                        "LEGENDARY",
                        "MULTI_REVEAL",
                        "MYTHIC",
                        true,
                        true,
                        true,
                        sixteenStripMaterials(),
                        tenOutcomesWithFlags(),
                        true,
                        50_000L,
                        75_000L,
                        100_000L,
                        "レジェンダリー ×10 開封完了！最高: ネザライトの剣 (ダメージ増加 Lv1600) + 無料スピン！");

        byte[] wire = GachaProtocolCodec.encodeSnapshotS2C(orig);
        assertEquals('F', (char) wire[0]);
        assertEquals('G', (char) wire[1]);
        assertEquals('C', (char) wire[2]);
        assertEquals('1', (char) wire[3]);
        assertEquals(1, Byte.toUnsignedInt(wire[4]));

        GachaSnapshot decoded = GachaProtocolCodec.decodeSnapshotS2C(wire);
        assertEquals(orig, decoded);
        assertEquals(11, decoded.tickets().size());
        assertEquals(10, decoded.outcomes().size());
        assertEquals(16, decoded.reelStripMaterials().size());
        assertTrue(decoded.fakeoutUpgrade());
        assertTrue(decoded.pityTriggered());
        assertTrue(decoded.freeSpinTriggered());
        assertEquals("かんたもりもり", decoded.tickets().get(9).labelJa());
        assertEquals("極上", decoded.tickets().get(10).labelJa());
    }

    @Test
    void c2sActionRoundTripAndValidationMatchesServerContract() {
        List<GachaAction> validActions =
                List.of(
                        GachaAction.open("LEGENDARY"),
                        GachaAction.selectRarity("MORIMORI"),
                        GachaAction.pullCoin(),
                        GachaAction.openTicket("EPIC"),
                        GachaAction.openMulti("RARE", 10),
                        GachaAction.buyTicket(5),
                        GachaAction.claim(),
                        GachaAction.resume(),
                        GachaAction.classic(),
                        GachaAction.close(),
                        GachaAction.reroll("ITEM"),
                        GachaAction.reroll("ENCHANT"),
                        GachaAction.reroll("LEVEL"),
                        GachaAction.reroll("FULL"));

        for (GachaAction act : validActions) {
            assertTrue(act.isValid(), () -> "Expected valid: " + act);
            byte[] wire = GachaProtocolCodec.encodeActionC2S(act);
            assertEquals('F', (char) wire[0]);
            assertEquals('G', (char) wire[1]);
            assertEquals('K', (char) wire[2]);
            assertEquals('1', (char) wire[3]);
            assertEquals(1, Byte.toUnsignedInt(wire[4]));
            assertEquals(act, GachaProtocolCodec.decodeActionC2S(wire));
        }

        assertFalse(GachaAction.selectRarity("").isValid());
        assertFalse(GachaAction.openMulti("COMMON", 11).isValid());
        assertFalse(GachaAction.buyTicket(6).isValid());
        assertFalse(GachaAction.reroll("UNKNOWN").isValid());
        assertFalse(new GachaAction("DROP_TABLE", "COMMON", 1).isValid());
        assertThrows(
                IllegalArgumentException.class,
                () -> GachaProtocolCodec.encodeActionC2S(GachaAction.openMulti("COMMON", 11)));
    }

    @Test
    void rejectsBadMagicBadVersionInvalidUtf8OversizeNonStringTypeAndTrailingGarbage() {
        // Bad magic
        assertThrows(
                IllegalArgumentException.class,
                () -> GachaProtocolCodec.decodeSnapshotS2C(frameRaw(0xDEADBEEF, 1, "{}")));
        assertThrows(
                IllegalArgumentException.class,
                () -> GachaProtocolCodec.decodeActionC2S(frameRaw(GachaProtocolCodec.MAGIC_S2C, 1, "{\"type\":\"CLOSE\"}")));

        // Bad version
        assertThrows(
                IllegalArgumentException.class,
                () -> GachaProtocolCodec.decodeSnapshotS2C(frameRaw(GachaProtocolCodec.MAGIC_S2C, 2, "{}")));

        // Invalid UTF-8 bytes
        byte[] badUtf8 = new byte[] {'F', 'G', 'C', '1', 1, '{', '"', (byte) 0xFF, (byte) 0xFE, '"', '}'};
        assertThrows(IllegalArgumentException.class, () -> GachaProtocolCodec.decodeSnapshotS2C(badUtf8));

        // Oversize C2S payload
        byte[] oversizedC2s = new byte[GachaProtocolCodec.MAX_C2S_BYTES + 1];
        ByteBuffer.wrap(oversizedC2s).putInt(GachaProtocolCodec.MAGIC_C2S).put((byte) 1);
        assertThrows(IllegalArgumentException.class, () -> GachaProtocolCodec.decodeActionC2S(oversizedC2s));

        // Non-string type field rejected by strict asString
        byte[] nonStringType =
                frameRaw(GachaProtocolCodec.MAGIC_C2S, 1, "{\"type\":123,\"rarity\":\"\",\"count\":0}");
        assertThrows(IllegalArgumentException.class, () -> GachaProtocolCodec.decodeActionC2S(nonStringType));

        byte[] nonStringSelectedRarity =
                frameRaw(GachaProtocolCodec.MAGIC_S2C, 1, "{\"open\":true,\"selectedRarity\":999}");
        assertThrows(
                IllegalArgumentException.class,
                () -> GachaProtocolCodec.decodeSnapshotS2C(nonStringSelectedRarity));

        // Trailing garbage after root JSON object
        byte[] trailing =
                frameRaw(GachaProtocolCodec.MAGIC_C2S, 1, "{\"type\":\"CLOSE\",\"rarity\":\"\",\"count\":0} junk");
        assertThrows(IllegalArgumentException.class, () -> GachaProtocolCodec.decodeActionC2S(trailing));
    }

    @Test
    void clientStateStoresDecodedSnapshotAndResetsCleanly() {
        GachaClientState state = GachaClientState.get();
        state.reset();
        assertEquals(GachaSnapshot.EMPTY, state.snapshot());

        GachaSnapshot snap =
                new GachaSnapshot(
                        true, 5L, 1L, 50_000L, 2, 10_000L, 10_000L, 10, 90, 1, 5, 0, false, false,
                        allElevenRarities(), "RARE", "IDLE", "RARE", false, false, false,
                        List.of(), List.of(), false, 0L, 0L, 0L, "テスト通知");
        byte[] bytes = GachaProtocolCodec.encodeSnapshotS2C(snap);
        GachaSnapshot stored = state.onSnapshotBytes(bytes);
        assertEquals(snap, stored);
        assertEquals(snap, state.snapshot());
        state.reset();
        assertEquals(GachaSnapshot.EMPTY, state.snapshot());
    }

    @Test
    void juiceEngineProgressesSpinningToFakeoutHoldToRevealWithParticleCap() {
        GachaJuiceEngine engine = new GachaJuiceEngine(new Random(42L));
        GachaSnapshot snap =
                new GachaSnapshot(
                        true, 2L, 7L, 100_000L, 2, 10_000L, 10_000L, 89, 90, 0, 5, 0, false, false,
                        allElevenRarities(), "LEGENDARY", "REVEAL", "GOKUJO", true, true, false,
                        sixteenStripMaterials(),
                        List.of(
                                new PullOutcome(
                                        "NETHER_STAR", "ネザースター", "実物景品", 0, "GOKUJO",
                                        "GOKUJO", false, false, true, "極上プライズ")),
                        false, 0L, 0L, 0L, "極上当選!");

        assertTrue(engine.triggerEvent(snap, false));
        assertEquals(Phase.SPINNING, engine.phase());
        assertEquals(0f, engine.reelScrollPos(), 0.001f);

        // Duplicate eventId ignored
        assertFalse(engine.triggerEvent(snap, false));

        // Step through SPINNING (~1.4s)
        boolean sawReelTick = false;
        for (int i = 0; i < 35; i++) {
            engine.tick(0.05f, false);
            if (engine.consumeReelTickSound()) {
                sawReelTick = true;
            }
            assertTrue(engine.particles().size() <= GachaJuiceEngine.MAX_PARTICLES);
            if (engine.phase() == Phase.FAKEOUT_HOLD) {
                break;
            }
        }
        assertTrue(sawReelTick, "Expected reel tick sound during SPINNING");
        assertEquals(Phase.FAKEOUT_HOLD, engine.phase());
        assertEquals(GachaJuiceEngine.TARGET_REEL_INDEX, engine.reelScrollPos(), 0.001f);
        assertFalse(engine.isFakeoutCracked());

        // Step through FAKEOUT_HOLD (~0.72s) -> shatter -> REVEAL
        boolean sawShatter = false;
        boolean sawReveal = false;
        for (int i = 0; i < 25; i++) {
            engine.tick(0.05f, false);
            if (engine.consumeFakeoutShatterSound()) {
                sawShatter = true;
            }
            if (engine.consumeRevealSound()) {
                sawReveal = true;
            }
            assertTrue(engine.particles().size() <= GachaJuiceEngine.MAX_PARTICLES);
            if (engine.phase() == Phase.REVEAL) {
                break;
            }
        }
        assertTrue(sawShatter, "Expected fakeout shatter sound");
        assertTrue(sawReveal, "Expected reveal sound");
        assertEquals(Phase.REVEAL, engine.phase());
        assertTrue(engine.particles().size() > 20);
        assertTrue(engine.particles().size() <= GachaJuiceEngine.MAX_PARTICLES);

        // Verify short non-empty reel strips are padded so TARGET_REEL_INDEX (12) is always populated
        GachaJuiceEngine shortEngine = new GachaJuiceEngine(new Random(7L));
        shortEngine.triggerDemo("RARE", false, List.of("DIAMOND", "EMERALD"), tenOutcomesWithFlags(), false);
        assertTrue(shortEngine.reelStripMaterials().size() > GachaJuiceEngine.TARGET_REEL_INDEX + 2);

        // Verify particle cap stays strictly <= 180 even under repeated demo triggers
        for (int k = 0; k < 5; k++) {
            engine.triggerDemo("GOKUJO", true, sixteenStripMaterials(), tenOutcomesWithFlags(), true);
            engine.tick(0.05f, false);
            assertTrue(engine.particles().size() <= GachaJuiceEngine.MAX_PARTICLES);
        }
    }

    @Test
    void skipAnimationJumpsCleanlyToReveal() {
        GachaJuiceEngine engine = new GachaJuiceEngine(new Random(11L));
        engine.triggerDemo("EPIC", true, sixteenStripMaterials(), tenOutcomesWithFlags(), false);
        assertEquals(Phase.SPINNING, engine.phase());
        engine.tick(0.25f, false);
        assertTrue(engine.reelScrollPos() > 0f && engine.reelScrollPos() < GachaJuiceEngine.TARGET_REEL_INDEX);

        engine.skipAnimation();
        assertEquals(Phase.REVEAL, engine.phase());
        assertEquals(GachaJuiceEngine.TARGET_REEL_INDEX, engine.reelScrollPos(), 0.001f);
        assertTrue(engine.consumeRevealSound());
    }

    @Test
    void reduceMotionEliminatesShakeAndJumpsInstantlyToReveal() {
        GachaJuiceEngine engine = new GachaJuiceEngine(new Random(99L));
        GachaSnapshot snap =
                new GachaSnapshot(
                        true, 3L, 12L, 50_000L, 2, 10_000L, 10_000L, 50, 90, 0, 5, 0, false, false,
                        allElevenRarities(), "MYTHIC", "REVEAL", "MYTHIC", true, true, true,
                        sixteenStripMaterials(), tenOutcomesWithFlags(), false, 0L, 0L, 0L, "神話!");

        assertTrue(engine.triggerEvent(snap, true));
        assertEquals(Phase.REVEAL, engine.phase());
        assertEquals(0f, engine.shakeX(), 0.0001f);
        assertEquals(0f, engine.shakeY(), 0.0001f);
        assertEquals(0f, engine.flashAlpha(), 0.0001f);
        assertEquals(1.0f, engine.revealScale(), 0.0001f);
        assertTrue(engine.particles().isEmpty());

        engine.tick(0.05f, true);
        assertEquals(0f, engine.shakeX(), 0.0001f);
        assertEquals(0f, engine.shakeY(), 0.0001f);
        assertEquals(0f, engine.flashAlpha(), 0.0001f);
        assertTrue(engine.particles().isEmpty());
    }

    @Test
    void dropPityProgressLabelShowsOffWhenThresholdDisabled() {
        assertEquals("7/OFF", new GachaSnapshot.DropPity("CHEST", 7, 0).progressLabel());
        assertEquals("6/10", new GachaSnapshot.DropPity("CHEST", 6, 10).progressLabel());
        assertEquals("7/OFF", new GachaSnapshot.DropPity("CHEST", 7, -1).progressLabel());
    }

    @Test
    void snapshotFormattingAndTierHelpersWorkCleanly() {
        assertEquals("1,234", GachaSnapshot.formatCoins(123_400L, 2));
        assertEquals("1,234.50", GachaSnapshot.formatCoins(123_450L, 2));
        assertEquals("¥100", GachaSnapshot.formatYen(10_000L, 2));
        assertEquals("レジェンド", GachaSnapshot.tierLabelJa("LEGENDARY"));
        assertEquals("極上", GachaSnapshot.tierLabelJa("GOKUJO"));
        assertEquals("ミシック", GachaSnapshot.tierLabelJa("MYTHIC"));
        assertEquals(0xFFFFB830, GachaSnapshot.tierColorArgb("LEGENDARY"));
        assertEquals(0xFFBA78FF, GachaSnapshot.tierColorArgb("EPIC"));
        assertEquals(0xFFE866FF, GachaSnapshot.tierColorArgb("MYTHIC"));
        assertEquals(0xFFFF5555, GachaSnapshot.tierColorArgb("GOKUJO"));
        assertEquals(0xFF5CC8FF, GachaSnapshot.tierColorArgb("RARE"));
        assertEquals(0xFF55E070, GachaSnapshot.tierColorArgb("UNCOMMON"));
        assertEquals(0xFFD4D8E0, GachaSnapshot.tierColorArgb("COMMON"));
    }

    @Test
    void b279TailRoundTripsHistoryCodexBalanceAndBandHints() {
        GachaSnapshot orig =
                new GachaSnapshot(
                                true, 77L, 3L, 0L, 2, 10_000L, 10_000L, 10, 50, 1, 5, 0,
                                false, false, allElevenRarities(), "EPIC", "IDLE", "EPIC",
                                false, false, false, List.of(), List.of(), false, 0L, 0L, 0L, "")
                        .withB279Tail(
                                true,
                                List.of(
                                        new HistoryEntry(
                                                "EPIC", "ダイヤのツルハシ", "効率強化", 231, "EPIC",
                                                "TICKET", 1734000000000L, true, false, false, ""),
                                        new HistoryEntry(
                                                "GOKUJO", "", "", 0, "GOKUJO", "GOKUJO",
                                                1734000060000L, false, false, false, "豪華景品A")),
                                List.of(
                                        new CodexEntry(
                                                "EPIC", "エピック", 70, 150, 151, 280, 3, "", false),
                                        new CodexEntry(
                                                "GOKUJO", "豪華景品A", 0, 0, 0, 0, 0,
                                                "gokujo-a", true)),
                                false,
                                2048,
                                List.of(
                                        new BandHint("EPIC", 70, 150, 151, 280),
                                        new BandHint("COMMON", 1, 9, 10, 10)))
                        .withSelectionEcho("sel-req-0001");

        byte[] wire = GachaProtocolCodec.encodeSnapshotS2C(orig);
        String json = new String(wire, 5, wire.length - 5, StandardCharsets.UTF_8);
        // B-279 keys are appended after rerollFullCostMinor, in contract order.
        int iHistoryPresent = json.indexOf("\"historyPresent\":true");
        int iHistory = json.indexOf("\"history\":[");
        int iCodex = json.indexOf("\"codex\":[");
        int iBalanceOk = json.indexOf("\"balanceOk\":false");
        int iMaxLevel = json.indexOf("\"enchantMaxLevel\":2048");
        int iBandHints = json.indexOf("\"bandHints\":[");
        int iSelectionEcho = json.indexOf("\"selectionEchoRequestId\":\"sel-req-0001\"");
        assertTrue(iHistoryPresent > json.indexOf("\"rerollFullCostMinor\":"));
        assertTrue(iHistoryPresent < iHistory && iHistory < iCodex && iCodex < iBalanceOk
                && iBalanceOk < iMaxLevel && iMaxLevel < iBandHints && iBandHints < iSelectionEcho, json);
        assertTrue(json.endsWith(",\"selectionEchoRequestId\":\"sel-req-0001\"}"), json);

        GachaSnapshot decoded = GachaProtocolCodec.decodeSnapshotS2C(wire);
        assertEquals(orig, decoded);
        assertTrue(decoded.historyPresent());
        assertEquals(2, decoded.history().size());
        assertEquals("効率強化", decoded.history().get(0).enchantNameJa());
        assertEquals(231, decoded.history().get(0).enchantLevel());
        assertTrue(decoded.history().get(0).upside());
        assertEquals("豪華景品A", decoded.history().get(1).gokujoPrizeName());
        assertEquals(2, decoded.codex().size());
        assertEquals(3, decoded.codex().get(0).ownedCount());
        assertTrue(decoded.codex().get(1).won());
        assertEquals("gokujo-a", decoded.codex().get(1).gokujoPrizeId());
        assertFalse(decoded.balanceOk());
        assertEquals(2048, decoded.enchantMaxLevel());
        assertEquals(2, decoded.bandHints().size());
        assertEquals(new BandHint("EPIC", 70, 150, 151, 280), decoded.bandHints().get(0));
        assertEquals("sel-req-0001", decoded.selectionEchoRequestId());
        assertFalse(decoded.hasLegacyB279TailDefaults());
    }

    @Test
    void legacyConstructedSnapshotCarriesB279OldServerDefaults() {
        GachaSnapshot legacy =
                new GachaSnapshot(
                        true, 5L, 1L, 50_000L, 2, 10_000L, 10_000L, 10, 90, 1, 5, 0, false, false,
                        allElevenRarities(), "RARE", "IDLE", "RARE", false, false, false,
                        List.of(), List.of(), false, 0L, 0L, 0L, "テスト通知");
        assertFalse(legacy.historyPresent());
        assertTrue(legacy.history().isEmpty());
        assertTrue(legacy.codex().isEmpty());
        assertTrue(legacy.balanceOk());
        assertEquals(0, legacy.enchantMaxLevel());
        assertTrue(legacy.bandHints().isEmpty());
        assertEquals("", legacy.selectionEchoRequestId());
        assertTrue(legacy.hasLegacyB279TailDefaults());

        GachaSnapshot decoded = GachaProtocolCodec.decodeSnapshotS2C(
                GachaProtocolCodec.encodeSnapshotS2C(legacy));
        assertEquals(legacy, decoded);
    }

    @Test
    void tabRectNDivisionPreservesLegacyTwoTabRects() {
        Layout layout = GachaLayoutMath.compute(896, 512, true);
        // Legacy 2-tab geometry (pinned by FuguGachaLayoutTest) is unchanged.
        assertEquals(new Rect(layout.rx(), layout.tabY(), 138, 14), layout.gachaTabRect());
        assertEquals(new Rect(layout.rx() + 142, layout.tabY(), 138, 14), layout.dropPityTabRect());
        assertEquals(layout.gachaTabRect(), layout.tabRect(0, 2));
        assertEquals(layout.dropPityTabRect(), layout.tabRect(1, 2));

        // 3-tab row: contiguous with TAB_GAP, no overlap, last tab ends exactly at rx+rw.
        java.util.List<Rect> tabs = layout.tabRects(3);
        assertEquals(3, tabs.size());
        assertEquals(layout.rx(), tabs.get(0).x());
        assertEquals(layout.rx() + layout.rw(), tabs.get(2).right());
        assertEquals(GachaLayoutMath.TAB_GAP, tabs.get(1).x() - tabs.get(0).right());
        assertEquals(GachaLayoutMath.TAB_GAP, tabs.get(2).x() - tabs.get(1).right());
        assertEquals(0, tabs.get(0).overlapArea(tabs.get(1)));
        assertEquals(0, tabs.get(1).overlapArea(tabs.get(2)));
        assertEquals(tabs.get(2), layout.historyTabRect());
        assertEquals(tabs.get(2), layout.tabRect(2, 3));
        for (Rect tab : tabs) {
            assertEquals(layout.tabY(), tab.y());
            assertEquals(GachaLayoutMath.TAB_H, tab.h());
        }

        Layout compact = GachaLayoutMath.compute(360, 226, true);
        java.util.List<Rect> compactTabs = compact.tabRects(3);
        assertEquals(compact.rx() + compact.rw(), compactTabs.get(2).right());
        assertEquals(compact.gachaTabRect(), compact.tabRect(0, 2));

        assertThrows(IllegalArgumentException.class, () -> layout.tabRect(0, 0));
        assertThrows(IllegalArgumentException.class, () -> layout.tabRect(2, 2));
        assertThrows(IllegalArgumentException.class, () -> layout.tabRect(-1, 3));
    }

    private static byte[] frameRaw(int magic, int version, String json) {
        byte[] utf8 = json.getBytes(StandardCharsets.UTF_8);
        ByteBuffer buf = ByteBuffer.allocate(5 + utf8.length);
        buf.putInt(magic);
        buf.put((byte) version);
        buf.put(utf8);
        return buf.array();
    }
}
