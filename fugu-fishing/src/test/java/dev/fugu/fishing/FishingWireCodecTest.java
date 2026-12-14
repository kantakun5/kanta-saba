package dev.fugu.fishing;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.fugu.fishing.FishingWireCodec.DexEntry;
import dev.fugu.fishing.FishingWireCodec.DisplayEntry;
import dev.fugu.fishing.FishingWireCodec.FishingAction;
import dev.fugu.fishing.FishingWireCodec.FishingSnapshot;
import dev.fugu.fishing.FishingWireCodec.InventoryFishEntry;
import dev.fugu.fishing.FishingWireCodec.MilestoneEntry;
import dev.fugu.fishing.FishingWireCodec.ShopItemEntry;
import dev.fugu.fishing.FishingWireCodec.TourneyState;
import dev.fugu.fishing.FishingWireCodec.TourneyTopEntry;
import java.nio.ByteBuffer;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

class FishingWireCodecTest {
    @Test
    void snapshotEncodingMatchesFfi1ContractAndJsonFields() {
        FishingSnapshot snap =
                new FishingSnapshot(
                        true,
                        42L,
                        FishingSnapshot.TAB_TOURNEY,
                        "golden_fugu_king",
                        FishingSnapshot.FILTER_LEGENDARY,
                        "ナブラ発生 \"試験\"",
                        FishingSnapshot.TONE_OK,
                        42_500L,
                        7_200L,
                        25_000L,
                        18,
                        56,
                        124,
                        true,
                        false,
                        "海神の釣り師",
                        "耐火マグマ餌",
                        10,
                        true,
                        2,
                        6,
                        List.of(
                                new DexEntry(
                                        "golden_fugu_king",
                                        "伝説の黄金フグ王",
                                        "LEGENDARY",
                                        "PUFFERFISH",
                                        "暖かい海・海",
                                        "夜・雨天",
                                        true,
                                        3,
                                        312.5,
                                        6_500L,
                                        "fugubot2",
                                        348.2)),
                        List.of(
                                new InventoryFishEntry(
                                        4,
                                        "golden_fugu_king",
                                        "伝説の黄金フグ王",
                                        "LEGENDARY",
                                        "PUFFERFISH",
                                        298.4,
                                        41.25,
                                        8_450L,
                                        "fugubot1")),
                        List.of(
                                new ShopItemEntry(
                                        "aquarium",
                                        "ガラス水槽キット",
                                        "DISPLAY",
                                        "LIGHT_BLUE_STAINED_GLASS",
                                        5_000L,
                                        1,
                                        "泳ぐ生体水槽")),
                        List.of(new MilestoneEntry(10, 2_000L, "", false, true)),
                        new TourneyState(
                                true,
                                "BIGGEST_SIZE",
                                "最大サイズ部門",
                                "",
                                315,
                                142.8,
                                2,
                                600,
                                1,
                                2,
                                List.of(new TourneyTopEntry(1, "fugubot1", "142.8 cm"))),
                        List.of(
                                new DisplayEntry(
                                        "disp01",
                                        "AQUARIUM",
                                        "world",
                                        10,
                                        65,
                                        -20,
                                        3,
                                        5,
                                        "黄金鯉",
                                        96.4)));

        byte[] wire = FishingWireCodec.encodeSnapshotS2C(snap);
        ByteBuffer buf = ByteBuffer.wrap(wire);
        assertEquals(FishingWireCodec.MAGIC_S2C, buf.getInt());
        assertEquals(FishingWireCodec.PROTOCOL_VERSION, Byte.toUnsignedInt(buf.get()));

        Map<String, Object> raw = FishingWireCodec.decodeSnapshotRawForTest(wire);
        assertEquals(Boolean.TRUE, raw.get("open"));
        assertEquals(42L, raw.get("generation"));
        assertEquals("TOURNEY", raw.get("tab"));
        assertEquals(25_000L, raw.get("dailyLimitMinor"));
        assertEquals(56L, raw.get("totalSpecies"));
        assertTrue(raw.get("dexEntries") instanceof List<?>);
        assertTrue(raw.get("tourney") instanceof Map<?, ?>);
    }

    @Test
    void actionRoundTripAndRateLimiterWorkStrictly() {
        List<FishingAction> actions =
                List.of(
                        new FishingAction(FishingAction.SELECT_TAB, "market", 1L),
                        new FishingAction(FishingAction.SELECT_FISH, "funa", 2L),
                        new FishingAction(FishingAction.SET_FILTER, "rare", 3L),
                        new FishingAction(FishingAction.SELL_SLOT, "7", 4L),
                        new FishingAction(FishingAction.SELL_ALL, "", 5L),
                        new FishingAction(FishingAction.BUY_ITEM, "magma_bait", 6L),
                        new FishingAction(FishingAction.CLAIM_MILESTONE, "10", 7L),
                        new FishingAction(FishingAction.VOTE_TOURNEY, "", 8L),
                        new FishingAction(FishingAction.TOGGLE_MINIGAME, "ON", 9L),
                        new FishingAction(FishingAction.OPEN_CLASSIC, "", 10L),
                        new FishingAction(FishingAction.CLOSE, "", 11L),
                        new FishingAction(FishingAction.REFRESH, "", 12L));
        for (FishingAction a : actions) {
            byte[] wire = FishingWireCodec.encodeActionC2S(a);
            FishingAction decoded = FishingWireCodec.decodeActionC2S(wire);
            assertEquals(a, decoded);
        }

        assertThrows(IllegalArgumentException.class, () -> FishingWireCodec.decodeActionC2S(new byte[3]));
        assertFalse(FishingCompanionBridge.isCompanionCapable(true, false, false));
        assertFalse(FishingCompanionBridge.isCompanionCapable(true, true, true));
        assertTrue(FishingCompanionBridge.isCompanionCapable(true, true, false));

        FishingCompanionBridge.RateBucket bucket = new FishingCompanionBridge.RateBucket();
        for (int i = 0; i < 8; i++) {
            assertTrue(FishingCompanionBridge.allowAction(bucket, FishingAction.SELL_SLOT, 10_000L));
        }
        assertFalse(FishingCompanionBridge.allowAction(bucket, FishingAction.SELL_SLOT, 10_000L));
        assertTrue(FishingCompanionBridge.allowAction(bucket, FishingAction.CLOSE, 10_000L));
        assertTrue(FishingCompanionBridge.allowAction(bucket, FishingAction.SELL_SLOT, 10_200L));
    }
}
