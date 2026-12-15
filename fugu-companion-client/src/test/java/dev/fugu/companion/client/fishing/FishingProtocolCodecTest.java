package dev.fugu.companion.client.fishing;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.fugu.companion.client.fishing.FishingSnapshot.DexEntry;
import dev.fugu.companion.client.fishing.FishingSnapshot.DisplayEntry;
import dev.fugu.companion.client.fishing.FishingSnapshot.InventoryFishEntry;
import dev.fugu.companion.client.fishing.FishingSnapshot.MilestoneEntry;
import dev.fugu.companion.client.fishing.FishingSnapshot.ShopItemEntry;
import dev.fugu.companion.client.fishing.FishingSnapshot.TourneyState;
import dev.fugu.companion.client.fishing.FishingSnapshot.TourneyTopEntry;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.util.List;
import org.junit.jupiter.api.Test;

class FishingProtocolCodecTest {

    @Test
    void snapshotRoundTripPreservesJapaneseTextEscapesAndAllNestedRecords() {
        DexEntry fugu =
                new DexEntry(
                        "golden_fugu_king",
                        "伝説の黄金フグ王 \"初代\"\\改\n特",
                        FishingSnapshot.FILTER_LEGENDARY,
                        "PUFFERFISH",
                        "WARM_OCEAN/OCEAN",
                        "夜・雨",
                        true,
                        3,
                        312.5,
                        6_500L,
                        "fugubot2",
                        348.2);
        DexEntry starlight =
                new DexEntry(
                        "starlight_whale",
                        "星海のクジラ",
                        FishingSnapshot.FILTER_EPIC,
                        "TROPICAL_FISH",
                        "END_WATER",
                        "常時",
                        false,
                        0,
                        0.0,
                        8_500L,
                        "",
                        0.0);

        InventoryFishEntry inv =
                new InventoryFishEntry(
                        4,
                        "golden_fugu_king",
                        "伝説の黄金フグ王",
                        FishingSnapshot.FILTER_LEGENDARY,
                        "PUFFERFISH",
                        298.4,
                        41.25,
                        8_450L,
                        "fugubot1");

        ShopItemEntry shopItem =
                new ShopItemEntry(
                        "aquarium_kit",
                        "ガラス水槽キット",
                        "DISPLAY",
                        "LIGHT_BLUE_STAINED_GLASS",
                        5_000L,
                        1,
                        "最大5匹が優雅に泳ぐ立体ミニ水槽");

        MilestoneEntry milestone =
                new MilestoneEntry(10, 2_500L, "磯の熟練釣り師", false, true);

        TourneyState tourney =
                new TourneyState(
                        true,
                        "LARGEST",
                        "最大サイズ対決",
                        "クロマグロ",
                        315,
                        142.8,
                        2,
                        600,
                        3,
                        4,
                        List.of(
                                new TourneyTopEntry(1, "fugubot3", "148.9 cm"),
                                new TourneyTopEntry(2, "fugubot1", "142.8 cm")));

        DisplayEntry display =
                new DisplayEntry(
                        "disp-01",
                        "AQUARIUM",
                        "world",
                        120,
                        -12,
                        -340,
                        3,
                        5,
                        "黄金鯉",
                        96.4);

        FishingSnapshot original =
                new FishingSnapshot(
                        true,
                        19L,
                        FishingSnapshot.TAB_TOURNEY,
                        "golden_fugu_king",
                        FishingSnapshot.FILTER_LEGENDARY,
                        "ナブラ発生中！レア率 +10%（\"試験\"）",
                        FishingSnapshot.TONE_OK,
                        42_500L,
                        7_200L,
                        25_000L,
                        18,
                        56,
                        124,
                        true,
                        false,
                        "磯の熟練釣り師",
                        "マグマ餌",
                        14,
                        true,
                        2,
                        6,
                        List.of(fugu, starlight),
                        List.of(inv),
                        List.of(shopItem),
                        List.of(milestone),
                        tourney,
                        List.of(display));

        byte[] wire = FishingProtocolCodec.encodeSnapshotS2C(original);
        FishingSnapshot decoded = FishingProtocolCodec.decodeSnapshotS2C(wire);

        assertEquals(original, decoded);
        assertEquals("golden_fugu_king", decoded.selectedFish().fishId());
        assertNotNull(decoded.findDexEntry("STARLIGHT_WHALE"));
        assertNull(decoded.findDexEntry("missing"));
        assertEquals(1, decoded.filteredDexEntries().size());
        assertEquals(-12, decoded.displays().get(0).y());
    }

    @Test
    void emptySnapshotAndNormalizationDefaultsRoundTrip() {
        byte[] emptyWire = FishingProtocolCodec.encodeSnapshotS2C(FishingSnapshot.empty());
        FishingSnapshot decodedEmpty = FishingProtocolCodec.decodeSnapshotS2C(emptyWire);
        assertEquals(FishingSnapshot.empty(), decodedEmpty);

        FishingSnapshot normalized =
                new FishingSnapshot(
                        true,
                        -5L,
                        "unknown_tab",
                        null,
                        "weird_filter",
                        null,
                        "UNKNOWN_TONE",
                        -10L,
                        -1L,
                        -100L,
                        -2,
                        -3,
                        -4,
                        false,
                        true,
                        null,
                        null,
                        -9,
                        false,
                        -1,
                        -2,
                        null,
                        null,
                        null,
                        null,
                        null,
                        null);
        assertEquals(0L, normalized.generation());
        assertEquals(FishingSnapshot.TAB_DEX, normalized.tab());
        assertEquals(FishingSnapshot.FILTER_ALL, normalized.rarityFilter());
        assertEquals(FishingSnapshot.TONE_INFO, normalized.noticeTone());
        assertEquals(0L, normalized.balanceMinor());
        assertEquals(TourneyState.EMPTY, normalized.tourney());
        assertTrue(normalized.dexEntries().isEmpty());
        assertNull(normalized.selectedFish());
    }

    @Test
    void missingTotalSpeciesDefaultsTo56() {
        byte[] json = "{}".getBytes(StandardCharsets.UTF_8);
        ByteBuffer buf = ByteBuffer.allocate(FishingProtocolCodec.HEADER_BYTES + json.length);
        buf.putInt(FishingProtocolCodec.MAGIC_S2C);
        buf.put((byte) FishingProtocolCodec.PROTOCOL_VERSION);
        buf.put(json);

        FishingSnapshot decoded = FishingProtocolCodec.decodeSnapshotS2C(buf.array());

        assertEquals(56, decoded.totalSpecies());
        assertEquals(FishingSnapshot.EMPTY.totalSpecies(), decoded.totalSpecies());
    }

    @Test
    void allTwelveActionTypesRoundTripAndValidateStrictly() {
        List<FishingAction> actions =
                List.of(
                        FishingAction.selectTab("market", 1L),
                        FishingAction.selectFish("golden_fugu_king", 2L),
                        FishingAction.setFilter("rare", 3L),
                        FishingAction.sellSlot(7, 4L),
                        FishingAction.sellAll(5L),
                        FishingAction.buyItem("magma_bait", 6L),
                        FishingAction.claimMilestone(15, 7L),
                        FishingAction.voteTourney(8L),
                        FishingAction.voteTourney("WEIGHT", 9L),
                        FishingAction.toggleMinigame(10L),
                        FishingAction.toggleMinigame(true, 11L),
                        FishingAction.toggleMinigame(false, 12L),
                        FishingAction.openClassic(13L),
                        FishingAction.close(14L),
                        FishingAction.refresh(15L));

        for (FishingAction action : actions) {
            assertTrue(action.isValid(), "Expected valid action: " + action);
            byte[] wire = FishingProtocolCodec.encodeActionC2S(action);
            FishingAction decoded = FishingProtocolCodec.decodeActionC2S(wire);
            assertEquals(action, decoded);
        }

        assertFalse(new FishingAction("BAD_TYPE", "x", 0L).isValid());
        assertFalse(new FishingAction(FishingAction.SELECT_TAB, "UNKNOWN", 0L).isValid());
        assertFalse(new FishingAction(FishingAction.SET_FILTER, "MYTHIC", 0L).isValid());
        assertFalse(new FishingAction(FishingAction.SELECT_FISH, "", 0L).isValid());
        assertFalse(new FishingAction(FishingAction.BUY_ITEM, "   ", 0L).isValid());
        assertFalse(new FishingAction(FishingAction.SELL_SLOT, "-1", 0L).isValid());
        assertFalse(new FishingAction(FishingAction.SELL_SLOT, "abc", 0L).isValid());
        assertFalse(new FishingAction(FishingAction.CLAIM_MILESTONE, "", 0L).isValid());
        assertFalse(new FishingAction(FishingAction.TOGGLE_MINIGAME, "MAYBE", 0L).isValid());
        assertFalse(new FishingAction(FishingAction.REFRESH, "a".repeat(129), 0L).isValid());
        assertFalse(new FishingAction(FishingAction.CLOSE, "", -1L).isValid());

        assertThrows(
                IllegalArgumentException.class,
                () -> FishingProtocolCodec.encodeActionC2S(new FishingAction("HACK", "", 0L)));
        assertThrows(IllegalArgumentException.class, () -> FishingProtocolCodec.encodeActionC2S(null));
        assertThrows(IllegalArgumentException.class, () -> FishingProtocolCodec.encodeSnapshotS2C(null));
    }

    @Test
    void codecRejectsMalformedOversizedWrongMagicWrongVersionAndInvalidUtf8() {
        byte[] snapWire = FishingProtocolCodec.encodeSnapshotS2C(FishingSnapshot.empty());
        byte[] actionWire = FishingProtocolCodec.encodeActionC2S(FishingAction.close());

        byte[] badMagic = snapWire.clone();
        badMagic[0] = 'X';
        assertThrows(
                IllegalArgumentException.class, () -> FishingProtocolCodec.decodeSnapshotS2C(badMagic));
        assertThrows(
                IllegalArgumentException.class, () -> FishingProtocolCodec.decodeActionC2S(snapWire));
        assertThrows(
                IllegalArgumentException.class,
                () -> FishingProtocolCodec.decodeSnapshotS2C(actionWire));

        byte[] badVersion = actionWire.clone();
        badVersion[4] = 2;
        assertThrows(
                IllegalArgumentException.class, () -> FishingProtocolCodec.decodeActionC2S(badVersion));

        assertThrows(IllegalArgumentException.class, () -> FishingProtocolCodec.decodeSnapshotS2C(null));
        assertThrows(
                IllegalArgumentException.class, () -> FishingProtocolCodec.decodeSnapshotS2C(new byte[5]));

        byte[] oversizedAction = new byte[FishingProtocolCodec.MAX_C2S_BYTES + 1];
        ByteBuffer.wrap(oversizedAction).putInt(FishingProtocolCodec.MAGIC_C2S).put((byte) 1);
        assertThrows(
                IllegalArgumentException.class,
                () -> FishingProtocolCodec.decodeActionC2S(oversizedAction));

        byte[] oversizedSnap = new byte[FishingProtocolCodec.MAX_S2C_BYTES + 1];
        ByteBuffer.wrap(oversizedSnap).putInt(FishingProtocolCodec.MAGIC_S2C).put((byte) 1);
        assertThrows(
                IllegalArgumentException.class,
                () -> FishingProtocolCodec.decodeSnapshotS2C(oversizedSnap));

        byte[] badUtf8Prefix = "{\"type\":\"CLOSE\",\"arg\":\"".getBytes(StandardCharsets.UTF_8);
        ByteBuffer badUtf8Buf = ByteBuffer.allocate(5 + badUtf8Prefix.length + 3);
        badUtf8Buf.putInt(FishingProtocolCodec.MAGIC_C2S);
        badUtf8Buf.put((byte) 1);
        badUtf8Buf.put(badUtf8Prefix);
        badUtf8Buf.put((byte) 0xFF);
        badUtf8Buf.put((byte) '"');
        badUtf8Buf.put((byte) '}');
        assertThrows(
                IllegalArgumentException.class,
                () -> FishingProtocolCodec.decodeActionC2S(badUtf8Buf.array()));

        byte[] malformedJson = "{not_json".getBytes(StandardCharsets.UTF_8);
        ByteBuffer malformedBuf = ByteBuffer.allocate(5 + malformedJson.length);
        malformedBuf.putInt(FishingProtocolCodec.MAGIC_S2C);
        malformedBuf.put((byte) 1);
        malformedBuf.put(malformedJson);
        assertThrows(
                IllegalArgumentException.class,
                () -> FishingProtocolCodec.decodeSnapshotS2C(malformedBuf.array()));
    }
}
