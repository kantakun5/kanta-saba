package dev.fugu.companion.client.cooking;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.fugu.companion.client.cooking.CookingProtocolCodec.SnapshotPacket;
import dev.fugu.companion.client.cooking.CookingProtocolCodec.VisualDataPacket;
import dev.fugu.companion.client.cooking.CookingProtocolCodec.VisualDeletePacket;
import dev.fugu.companion.client.cooking.CookingSnapshot.AiDex;
import dev.fugu.companion.client.cooking.CookingSnapshot.AiDexItem;
import dev.fugu.companion.client.cooking.CookingSnapshot.ChefConsult;
import dev.fugu.companion.client.cooking.CookingSnapshot.ChefJournal;
import dev.fugu.companion.client.cooking.CookingSnapshot.ClassicDex;
import dev.fugu.companion.client.cooking.CookingSnapshot.ClassicItem;
import dev.fugu.companion.client.cooking.CookingSnapshot.ConsultIngredient;
import dev.fugu.companion.client.cooking.CookingSnapshot.CustomArt;
import dev.fugu.companion.client.cooking.CookingSnapshot.DailySpecial;
import dev.fugu.companion.client.cooking.CookingSnapshot.FeastEntry;
import dev.fugu.companion.client.cooking.CookingSnapshot.JournalMilestone;
import dev.fugu.companion.client.cooking.CookingSnapshot.PlayerState;
import dev.fugu.companion.client.cooking.CookingSnapshot.Settings;
import dev.fugu.companion.client.cooking.CookingSnapshot.Shop;
import dev.fugu.companion.client.cooking.CookingSnapshot.DailyRequest;
import dev.fugu.companion.client.cooking.CookingSnapshot.Guide;
import dev.fugu.companion.client.cooking.CookingSnapshot.GuideEntry;
import dev.fugu.companion.client.cooking.CookingSnapshot.ShopItem;
import dev.fugu.companion.client.cooking.CookingSnapshot.StationEntry;
import dev.fugu.companion.client.cooking.CookingSnapshot.Studio;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;

class CookingProtocolCodecTest {

    private static CookingSnapshot sampleSnapshot() {
        return new CookingSnapshot(
                true,
                42L,
                CookingSnapshot.TAB_STUDIO,
                "新しい見た目が届いた！ \"星\"\\テスト\n改行",
                CookingSnapshot.TONE_OK,
                new PlayerState(7, "極上料理の匠", 12345L, 20000L, 987_650L, 2, true, false, true, true, "極上料理の匠"),
                new DailySpecial("golden_stew", "黄金シチュー", "donabe", 3, false),
                new ClassicDex(
                        40,
                        12,
                        3,
                        "japanese_seafood",
                        1,
                        2,
                        List.of(
                                new ClassicItem(
                                        "sushi_moriawase",
                                        "寿司盛り合わせ",
                                        "japanese_seafood",
                                        "cutting_board",
                                        "檜まな板",
                                        "COOKED_SALMON",
                                        "dish_sushi_moriawase",
                                        true,
                                        3,
                                        9,
                                        List.of("COOKED_SALMON", "SEAWEED"),
                                        "HP回復★★★",
                                        "COOKED_COD"),
                                new ClassicItem(
                                        "mystery_soup",
                                        "???",
                                        "hearty_meat",
                                        "cauldron",
                                        "大釜",
                                        "MUSHROOM_STEW",
                                        "",
                                        false,
                                        0,
                                        0,
                                        List.of(),
                                        "",
                                        ""))),
                new ChefJournal(
                        List.of(
                                new JournalMilestone("ai_discover_3", "AI_DISCOVERIES", "創作の見習い", "AI創作を3件考案", 3, 3, true, false, "秘伝のダシ×2", "創作の見習い", true),
                                new JournalMilestone("star3_5", "THREE_STAR_COOKS", "丁寧な仕事人", "★★★を5回", 2, 5, false, false, "秘伝のダシ×2", "丁寧な仕事人", false))),
                new AiDex(
                        0,
                        3,
                        25,
                        "hash_abc",
                        List.of(
                                new AiDexItem(
                                        "hash_abc",
                                        "星屑トリュフ雑炊",
                                        "donabe",
                                        "土鍋",
                                        "donabe",
                                        5,
                                        false,
                                        "芳醇な香りが広がる絶品",
                                        "満腹感UP",
                                        List.of("RICE", "TRUFFLE"),
                                        "11111111-2222-3333-4444-555555555555",
                                        "fuugo",
                                        17,
                                        "ai:hash_abc",
                                        true,
                                        false,
                                        true),
                                new AiDexItem("hash_xyz", "珍味スープ", "cauldron", "大釜", "cauldron", 1, true, "誰も食べたがらない…", "", List.of("ROTTEN_FLESH"), "", "名もなき料理人", 1, "ai:hash_xyz", false, true, false))),
                new ChefConsult(
                        List.of(new ConsultIngredient("COOKED_COD", "焼きタラ", 3, true), new ConsultIngredient("RICE", "ご飯", 5, false)),
                        "焼きタラとご飯で和風雑炊がおすすめです。",
                        "和風タラ雑炊",
                        List.of("COOKED_COD", "RICE"),
                        28,
                        0,
                        false),
                new Studio(
                        "ai:hash_abc",
                        "hash_abc",
                        "星屑トリュフ雑炊",
                        "ai",
                        true,
                        "donabe",
                        "#8C4A2F",
                        "#6E3520",
                        "#D98E4A",
                        true,
                        7,
                        10,
                        12,
                        true,
                        false,
                        List.of(new CustomArt("u_0123456789abcdef", "自作ドット", 16, 16, "plate", true, 2, 1_700_000_000_000L)),
                        30),
                new Shop(
                        true,
                        "マロン解放済み",
                        List.of(
                                new ShopItem("seasoning:secret_dashi", "seasoning", "秘伝のダシ", "旨味アップ", 100L, 1000L, "DRIED_KELP", "seasoning_secret_dashi", false, 0, 0),
                                new ShopItem("utensil:iron_skillet", "utensil", "鉄フライパン", "設置型調理器具", 500L, 5000L, "IRON_BLOCK", "utensil_iron_skillet", false, 1, 4))),
                new Settings(
                        true,
                        4,
                        List.of(new FeastEntry("feast-1", "黄金シチュー", 3, 2, 4, "world", 120, 64, -340, "ai:hash_abc")),
                        4,
                        List.of(new StationEntry("st-1", "cauldron", "ポイポイ大釜", "world", 10, 64, 20, true, "調理中"))));
    }

    @Test
    void snapshotRoundTripPreservesAllNestedRecordsAndJapaneseEscapes() {
        CookingSnapshot original = sampleSnapshot();
        byte[] wire = CookingProtocolCodec.encodeSnapshotS2C(original);

        assertEquals(0x46474353, ByteBuffer.wrap(wire).getInt(0));
        assertEquals(1, ByteBuffer.wrap(wire).getInt(4));
        assertEquals(wire.length - CookingProtocolCodec.HEADER_BYTES, ByteBuffer.wrap(wire).getInt(8));
        String json = new String(wire, CookingProtocolCodec.HEADER_BYTES, wire.length - CookingProtocolCodec.HEADER_BYTES, StandardCharsets.UTF_8);
        assertTrue(json.contains("\"kind\":\"SNAPSHOT\""));
        assertTrue(json.contains("\"settings\":"));
        assertFalse(json.contains("\"stationsAndSettings\""), "SNAPSHOT must not duplicate the settings object");

        CookingSnapshot decoded = CookingProtocolCodec.decodeSnapshotS2C(wire);
        assertEquals(original, decoded);
        assertEquals("寿司盛り合わせ", decoded.findClassicItem("sushi_moriawase").name());
        assertEquals("星屑トリュフ雑炊", decoded.selectedAiItem().dishName());
        assertEquals(1, decoded.chefJournal().completedCount());

        CookingProtocolCodec.S2cPacket packet = CookingProtocolCodec.decodeS2C(wire);
        assertInstanceOf(SnapshotPacket.class, packet);
        assertEquals(original, ((SnapshotPacket) packet).snapshot());
    }

    @Test
    void snapshotEmitsOnlySettingsKeyButDecodeStillAcceptsLegacyAlias() {
        CookingSnapshot original = sampleSnapshot();
        byte[] wire = CookingProtocolCodec.encodeSnapshotS2C(original);
        String json =
                new String(wire, CookingProtocolCodec.HEADER_BYTES, wire.length - CookingProtocolCodec.HEADER_BYTES, StandardCharsets.UTF_8);
        assertTrue(json.contains("\"settings\":"));
        assertFalse(json.contains("\"stationsAndSettings\""));

        // Legacy peers emitted only "stationsAndSettings": decoding must keep accepting it.
        String legacyJson = json.replace("\"settings\":", "\"stationsAndSettings\":");
        assertTrue(legacyJson.contains("\"stationsAndSettings\":"));
        byte[] legacyWire = frameRaw(CookingProtocolCodec.MAGIC_S2C, legacyJson.getBytes(StandardCharsets.UTF_8));
        assertEquals(original, CookingProtocolCodec.decodeSnapshotS2C(legacyWire));
    }

    @Test
    void tightenedActionValidation() {
        // STUDIO_SELECT: selectedComboHash alone is not encoded on the wire, so it cannot
        // make the action valid on its own (comboHash / visualKey are the real selectors).
        CookingAction onlySelected =
                new CookingAction(
                        CookingAction.STUDIO_SELECT, 0L, 0, "", "", 0, "", "hash_only", "", "", "",
                        false, false, "", "", 0, 0, 0, "", "", "", List.of());
        assertFalse(onlySelected.isValid());
        assertFalse(CookingAction.studioSelect("", "", 0L).isValid());
        assertTrue(CookingAction.studioSelect("hash_abc", "", 0L).isValid());
        assertTrue(CookingAction.studioSelect("", "u_0123456789abcdef", 0L).isValid());

        // STUDIO_VOXELIZE_PNG: vessel must be empty or a known vessel id.
        assertFalse(CookingAction.studioVoxelizePng("u_0123456789abcdef", "triangle", 0L).isValid());
        assertTrue(CookingAction.studioVoxelizePng("u_0123456789abcdef", "plate", 0L).isValid());
        assertTrue(CookingAction.studioVoxelizePng("u_0123456789abcdef", "", 0L).isValid());

        // UPLOAD_PNG_CHUNK: indices are 0..MAX_UPLOAD_CHUNKS-1.
        assertEquals(4, CookingAction.MAX_UPLOAD_CHUNKS);
        assertTrue(CookingAction.uploadPngChunk("up-1", 0, new byte[] {1}).isValid());
        assertTrue(CookingAction.uploadPngChunk("up-1", 3, new byte[] {1}).isValid());
        assertFalse(CookingAction.uploadPngChunk("up-1", 4, new byte[] {1}).isValid());
        assertFalse(CookingAction.uploadPngChunk("up-1", 99, new byte[] {1}).isValid());
        assertThrows(
                IllegalArgumentException.class,
                () -> CookingProtocolCodec.encodeActionC2S(CookingAction.uploadPngChunk("up-1", 4, new byte[] {1})));
    }

    @Test
    void visualDataAndDeleteRoundTrip() {
        CookingVisualData visual =
                new CookingVisualData(
                        "u_0123456789abcdef",
                        3,
                        "custom",
                        "11111111-2222-3333-4444-555555555555",
                        "自作パフェ",
                        "iVBORw0KGgo=",
                        24,
                        24,
                        "parfait",
                        "#BFE3EA",
                        "#E8F4F7",
                        "#FFC7D9",
                        "{\"parts\":[{\"shape\":\"box\",\"x\":0,\"y\":0.3,\"z\":0,\"w\":0.3,\"h\":0.1,\"d\":0.3,\"ry\":15,\"color\":\"#FF0000\"}]}");
        byte[] wire = CookingProtocolCodec.encodeVisualDataS2C(visual);
        assertEquals(visual, CookingProtocolCodec.decodeVisualDataS2C(wire));
        CookingProtocolCodec.S2cPacket packet = CookingProtocolCodec.decodeS2C(wire);
        assertInstanceOf(VisualDataPacket.class, packet);
        assertEquals(visual, ((VisualDataPacket) packet).visual());
        assertTrue(visual.hasVoxel());
        assertTrue(visual.hasPng());

        CookingVisualDelete deletion = new CookingVisualDelete("u_0123456789abcdef", 4, "moderation");
        byte[] deleteWire = CookingProtocolCodec.encodeVisualDeleteS2C(deletion);
        assertEquals(deletion, CookingProtocolCodec.decodeVisualDeleteS2C(deleteWire));
        assertInstanceOf(VisualDeletePacket.class, CookingProtocolCodec.decodeS2C(deleteWire));

        assertThrows(IllegalArgumentException.class, () -> CookingProtocolCodec.decodeSnapshotS2C(wire));
        assertThrows(IllegalArgumentException.class, () -> CookingProtocolCodec.decodeVisualDataS2C(deleteWire));
    }

    @Test
    void allC2SActionsRoundTrip() {
        List<CookingAction> actions =
                List.of(
                        CookingAction.hello(),
                        CookingAction.open(CookingSnapshot.TAB_AI, 1L),
                        CookingAction.open(),
                        CookingAction.close(2L),
                        CookingAction.selectTab(CookingSnapshot.TAB_SHOP, 3L),
                        CookingAction.classicFilter("japanese_seafood", 2, 4L),
                        CookingAction.claimJournal("ai_discover_3", 5L),
                        CookingAction.aiDexPage(0, "hash_abc", 6L),
                        CookingAction.aiDexPage(3, 7L),
                        CookingAction.chefConsult(8L),
                        CookingAction.studioSelect("hash_abc", "", 9L),
                        CookingAction.studioSelect("", "u_0123456789abcdef", 10L),
                        CookingAction.studioGenerateAi("hash_abc", "donabe", true, 11L),
                        CookingAction.studioGenerateAi("hash_abc", 12L),
                        CookingAction.studioSetVessel("ai:hash_abc", "ramen", 13L),
                        CookingAction.studioApplyCustom("u_0123456789abcdef", "hash_abc", true, 14L),
                        CookingAction.studioVoxelizePng("u_0123456789abcdef", "plate", 15L),
                        CookingAction.studioVoxelizePng("u_0123456789abcdef", 16L),
                        CookingAction.studioDeleteArt("u_0123456789abcdef", 17L),
                        CookingAction.uploadPngBegin("up-1", "my-dish.png", 30_000, 2, "plate", true, "hash_abc"),
                        CookingAction.uploadPngBegin("up-2", "dish.png", 100, 1),
                        CookingAction.uploadPngChunk("up-1", 0, new byte[] {1, 2, 3, 4, 5}),
                        CookingAction.uploadPngChunk("up-1", 1, "aGVsbG8="),
                        CookingAction.uploadPngCommit("up-1"),
                        CookingAction.shopBuy("seasoning:secret_dashi", 18L),
                        CookingAction.openTraderShop("food", 19L),
                        CookingAction.openTraderShop(20L),
                        CookingAction.toggleMinigame(21L),
                        CookingAction.openClassicChest(22L),
                        CookingAction.requestVisual(List.of("ai:hash_abc", "u_0123456789abcdef")));

        for (CookingAction action : actions) {
            assertTrue(action.isValid(), "expected valid: " + action);
            byte[] wire = CookingProtocolCodec.encodeActionC2S(action);
            assertEquals(0x46474343, ByteBuffer.wrap(wire).getInt(0));
            assertEquals(1, ByteBuffer.wrap(wire).getInt(4));
            assertEquals(action, CookingProtocolCodec.decodeActionC2S(wire), "round-trip failed for " + action.action());
        }

        List<String> sixteen = new ArrayList<>();
        for (int i = 0; i < 16; i++) {
            sixteen.add("ai:hash_" + i);
        }
        CookingAction maxRequest = CookingAction.requestVisual(sixteen);
        assertTrue(maxRequest.isValid());
        assertEquals(maxRequest, CookingProtocolCodec.decodeActionC2S(CookingProtocolCodec.encodeActionC2S(maxRequest)));
    }

    @Test
    void chunkAndRequestLimitsAreEnforced() {
        byte[] exactlyMax = new byte[CookingProtocolCodec.MAX_PNG_CHUNK_RAW_BYTES];
        CookingAction ok = CookingAction.uploadPngChunk("up", 0, exactlyMax);
        assertTrue(ok.isValid());
        assertEquals(ok, CookingProtocolCodec.decodeActionC2S(CookingProtocolCodec.encodeActionC2S(ok)));

        byte[] tooBig = new byte[CookingProtocolCodec.MAX_PNG_CHUNK_RAW_BYTES + 1];
        CookingAction bad = CookingAction.uploadPngChunk("up", 0, tooBig);
        assertFalse(bad.isValid());
        assertThrows(IllegalArgumentException.class, () -> CookingProtocolCodec.encodeActionC2S(bad));

        List<String> seventeen = new ArrayList<>();
        for (int i = 0; i < 17; i++) {
            seventeen.add("ai:hash_" + i);
        }
        assertFalse(CookingAction.requestVisual(seventeen).isValid());
        assertFalse(CookingAction.requestVisual(List.of()).isValid());

        assertFalse(CookingAction.uploadPngBegin("up", "n.png", 0, 1).isValid());
        assertFalse(CookingAction.uploadPngBegin("up", "n.png", 65_537, 1).isValid());
        assertTrue(CookingAction.uploadPngBegin("up", "n.png", 65_536, 4).isValid());
        assertFalse(CookingAction.uploadPngBegin("up", "n.png", 100, 5).isValid());
        assertFalse(CookingAction.uploadPngChunk("up", 0, "").isValid());
        assertFalse(CookingAction.uploadPngChunk("up", 0, "!!!not-base64!!!").isValid());
    }

    @Test
    void uploadPngBeginChunkCapacityBoundariesAreEnforced() {
        int maxChunk = CookingAction.MAX_CHUNK_RAW_BYTES;
        assertEquals(16_384, maxChunk);

        // Capacity boundary: totalBytes == totalChunks * MAX_CHUNK_RAW_BYTES is valid,
        // one byte over capacity is not.
        assertTrue(CookingAction.uploadPngBegin("up", "n.png", maxChunk, 1).isValid());
        assertFalse(CookingAction.uploadPngBegin("up", "n.png", maxChunk + 1, 1).isValid());
        assertTrue(CookingAction.uploadPngBegin("up", "n.png", 2 * maxChunk, 2).isValid());
        assertFalse(CookingAction.uploadPngBegin("up", "n.png", 2 * maxChunk + 1, 2).isValid());
        assertTrue(CookingAction.uploadPngBegin("up", "n.png", 4 * maxChunk, 4).isValid());
        assertFalse(CookingAction.uploadPngBegin("up", "n.png", 65_536, 3).isValid());

        // Minimal-chunk boundary: totalBytes == (totalChunks - 1) * MAX_CHUNK_RAW_BYTES
        // needs one fewer chunk, so declaring the extra chunk is invalid; one byte over
        // that floor is the smallest valid size for the declared chunk count.
        assertTrue(CookingAction.uploadPngBegin("up", "n.png", 1, 1).isValid());
        assertFalse(CookingAction.uploadPngBegin("up", "n.png", 1, 2).isValid());
        assertFalse(CookingAction.uploadPngBegin("up", "n.png", maxChunk, 2).isValid());
        assertTrue(CookingAction.uploadPngBegin("up", "n.png", maxChunk + 1, 2).isValid());
        assertFalse(CookingAction.uploadPngBegin("up", "n.png", 2 * maxChunk, 3).isValid());
        assertTrue(CookingAction.uploadPngBegin("up", "n.png", 2 * maxChunk + 1, 3).isValid());
        assertFalse(CookingAction.uploadPngBegin("up", "n.png", 3 * maxChunk, 4).isValid());
        assertTrue(CookingAction.uploadPngBegin("up", "n.png", 3 * maxChunk + 1, 4).isValid());
        assertFalse(CookingAction.uploadPngBegin("up", "n.png", 100, 4).isValid());

        // Capacity/minimal-chunk violations must also be rejected at encode time.
        assertThrows(
                IllegalArgumentException.class,
                () -> CookingProtocolCodec.encodeActionC2S(
                        CookingAction.uploadPngBegin("up", "n.png", maxChunk + 1, 1)));
        assertThrows(
                IllegalArgumentException.class,
                () -> CookingProtocolCodec.encodeActionC2S(
                        CookingAction.uploadPngBegin("up", "n.png", maxChunk, 2)));
    }

    @Test
    void invalidActionsAreRejected() {
        assertFalse(CookingAction.selectTab("unknown-tab", 0L).isValid());
        assertFalse(CookingAction.shopBuy("", 0L).isValid());
        assertFalse(CookingAction.shopBuy("  ", 0L).isValid());
        assertFalse(CookingAction.studioDeleteArt("", 0L).isValid());
        assertFalse(CookingAction.studioGenerateAi("", "plate", false, 0L).isValid());
        assertFalse(CookingAction.studioSetVessel("ai:hash", "triangle", 0L).isValid());
        assertFalse(CookingAction.claimJournal("", 0L).isValid());
        assertFalse(CookingAction.hello(2).isValid());
        assertFalse(new CookingAction("HACK_ACTION", 0L).isValid());
        assertThrows(IllegalArgumentException.class, () -> CookingProtocolCodec.encodeActionC2S(new CookingAction("HACK_ACTION", 0L)));
        assertThrows(IllegalArgumentException.class, () -> CookingProtocolCodec.encodeActionC2S(null));
        assertThrows(IllegalArgumentException.class, () -> CookingProtocolCodec.encodeSnapshotS2C(null));
        assertThrows(IllegalArgumentException.class, () -> CookingProtocolCodec.encodeVisualDataS2C(null));
    }

    @Test
    void codecRejectsLegacyMagicsTrailingGarbageBadLengthBadVersionAndOversize() {
        byte[] snapWire = CookingProtocolCodec.encodeSnapshotS2C(sampleSnapshot());
        byte[] actionWire = CookingProtocolCodec.encodeActionC2S(CookingAction.close(1L));

        // Legacy FCK1 (casino) / FCA1 (combat) magics must never be accepted here.
        for (int legacy : new int[] {0x46434B31, 0x46434131}) {
            byte[] forgedSnap = snapWire.clone();
            ByteBuffer.wrap(forgedSnap).putInt(0, legacy);
            assertThrows(IllegalArgumentException.class, () -> CookingProtocolCodec.decodeS2C(forgedSnap));
            byte[] forgedAction = actionWire.clone();
            ByteBuffer.wrap(forgedAction).putInt(0, legacy);
            assertThrows(IllegalArgumentException.class, () -> CookingProtocolCodec.decodeActionC2S(forgedAction));
        }

        // Cross-direction magic confusion.
        assertThrows(IllegalArgumentException.class, () -> CookingProtocolCodec.decodeActionC2S(snapWire));
        assertThrows(IllegalArgumentException.class, () -> CookingProtocolCodec.decodeSnapshotS2C(actionWire));

        // Unsupported version.
        byte[] badVersion = actionWire.clone();
        ByteBuffer.wrap(badVersion).putInt(4, 2);
        assertThrows(IllegalArgumentException.class, () -> CookingProtocolCodec.decodeActionC2S(badVersion));

        // Trailing garbage byte breaks strict length equality.
        byte[] trailing = java.util.Arrays.copyOf(snapWire, snapWire.length + 1);
        assertThrows(IllegalArgumentException.class, () -> CookingProtocolCodec.decodeS2C(trailing));

        // Declared utf8Len lying in both directions.
        byte[] lyingSmall = snapWire.clone();
        ByteBuffer.wrap(lyingSmall).putInt(8, snapWire.length - CookingProtocolCodec.HEADER_BYTES - 1);
        assertThrows(IllegalArgumentException.class, () -> CookingProtocolCodec.decodeS2C(lyingSmall));
        byte[] lyingBig = snapWire.clone();
        ByteBuffer.wrap(lyingBig).putInt(8, snapWire.length);
        assertThrows(IllegalArgumentException.class, () -> CookingProtocolCodec.decodeS2C(lyingBig));

        // Null / truncated / oversized payloads.
        assertThrows(IllegalArgumentException.class, () -> CookingProtocolCodec.decodeS2C(null));
        assertThrows(IllegalArgumentException.class, () -> CookingProtocolCodec.decodeS2C(new byte[11]));
        assertThrows(
                IllegalArgumentException.class,
                () -> CookingProtocolCodec.decodeS2C(new byte[CookingProtocolCodec.MAX_S2C_BYTES + 1]));
        assertThrows(
                IllegalArgumentException.class,
                () -> CookingProtocolCodec.decodeActionC2S(new byte[CookingProtocolCodec.MAX_C2S_BYTES + 1]));

        // Malformed JSON and invalid UTF-8.
        byte[] malformed = frameRaw(CookingProtocolCodec.MAGIC_S2C, "{not_json".getBytes(StandardCharsets.UTF_8));
        assertThrows(IllegalArgumentException.class, () -> CookingProtocolCodec.decodeS2C(malformed));
        byte[] badUtf8 = frameRaw(CookingProtocolCodec.MAGIC_C2S, new byte[] {'{', (byte) 0xFF, '}'});
        assertThrows(IllegalArgumentException.class, () -> CookingProtocolCodec.decodeActionC2S(badUtf8));

        // Unknown kind.
        byte[] unknownKind = frameRaw(CookingProtocolCodec.MAGIC_S2C, "{\"kind\":\"NOPE\"}".getBytes(StandardCharsets.UTF_8));
        assertThrows(IllegalArgumentException.class, () -> CookingProtocolCodec.decodeS2C(unknownKind));
    }

    @Test
    void constantsAndEmptySnapshotMatchTheContract() {
        assertEquals(0x46474353, CookingProtocolCodec.MAGIC_S2C);
        assertEquals(0x46474343, CookingProtocolCodec.MAGIC_C2S);
        assertEquals(1, CookingProtocolCodec.VERSION);
        assertEquals(131_072, CookingProtocolCodec.MAX_S2C_BYTES);
        assertEquals(28_672, CookingProtocolCodec.MAX_C2S_BYTES);
        assertEquals(16_384, CookingProtocolCodec.MAX_PNG_CHUNK_RAW_BYTES);
        assertEquals(65_536, CookingProtocolCodec.MAX_PNG_TOTAL_BYTES);
        assertEquals(16, CookingProtocolCodec.MAX_REQUEST_VISUAL_KEYS);
        assertEquals("classic", CookingSnapshot.TAB_CLASSIC);
        assertEquals("ai", CookingSnapshot.TAB_AI);
        assertEquals("consult", CookingSnapshot.TAB_CONSULT);
        assertEquals("studio", CookingSnapshot.TAB_STUDIO);
        assertEquals("shop", CookingSnapshot.TAB_SHOP);
        assertEquals("settings", CookingSnapshot.TAB_SETTINGS);

        CookingSnapshot empty = CookingSnapshot.empty();
        assertEquals(empty, CookingProtocolCodec.decodeSnapshotS2C(CookingProtocolCodec.encodeSnapshotS2C(empty)));
        assertEquals(CookingSnapshot.TAB_CLASSIC, empty.tab());
    }

    @Test
    void b262GuideDailySeedAndIngredientSourcesRoundTrip() {
        ClassicItem classic =
                new ClassicItem(
                        "sushi_moriawase",
                        "寿司盛り合わせ",
                        "japanese_seafood",
                        "cutting_board",
                        "檜まな板",
                        "COOKED_SALMON",
                        "dish_sushi_moriawase",
                        true,
                        3,
                        9,
                        List.of("COOKED_SALMON", "SEAWEED"),
                        "HP回復★★★",
                        "COOKED_COD",
                        List.of("釣りで入手", "海で採取"));
        ShopItem seed =
                new ShopItem(
                        "seed:rice", "seed", "稲の種", "マロン解放後に100Cで購入可", 100L, 10_000L,
                        "WHEAT_SEEDS", "seed_rice", false, 0, 0, false, "", true, "", 10_000L, 0L, 0L, 0L,
                        "マロン商店で購入可", "");
        DailyRequest daily =
                new DailyRequest(
                        "2026-12-19", "truffle", "トリュフ", 3, 3, false, 250L, 1,
                        "森の奥で採取", "ing_truffle", "あと3個で完了");
        Guide guide =
                new Guide(
                        List.of(
                                new GuideEntry("crop", "rice", "稲の種", "草 8% / マロン 100C", "seed_rice", "WHEAT_SEEDS"),
                                new GuideEntry("ingredient", "truffle", "トリュフ", "森の奥で採取", "ing_truffle", "PAPER")),
                        2);
        CookingSnapshot original =
                new CookingSnapshot(
                        true, 77L, CookingSnapshot.TAB_SHOP, "", CookingSnapshot.TONE_INFO,
                        PlayerState.EMPTY, DailySpecial.EMPTY,
                        new ClassicDex(40, 1, 0, "", 0, 1, List.of(classic)),
                        ChefJournal.EMPTY, AiDex.EMPTY, ChefConsult.EMPTY, Studio.EMPTY,
                        new Shop(true, "マロン解放済み", List.of(seed), daily),
                        Settings.EMPTY, 2, guide);

        byte[] wire = CookingProtocolCodec.encodeSnapshotS2C(original);
        String json = new String(wire, CookingProtocolCodec.HEADER_BYTES, wire.length - CookingProtocolCodec.HEADER_BYTES, StandardCharsets.UTF_8);
        assertTrue(json.contains("\"guide\":"));
        assertTrue(json.contains("\"dailyRequest\":"));
        assertTrue(json.contains("\"ingredientSources\":[\"釣りで入手\",\"海で採取\"]"));
        assertTrue(json.contains("\"sku\":\"seed:rice\""));
        assertTrue(json.contains("\"kind\":\"seed\""));

        CookingSnapshot decoded = CookingProtocolCodec.decodeSnapshotS2C(wire);
        assertEquals(original, decoded);
        assertEquals(2, decoded.guide().count());
        assertEquals("crop", decoded.guide().entries().get(0).kind());
        assertEquals("WHEAT_SEEDS", decoded.guide().entries().get(0).materialId());
        assertEquals("ing_truffle", decoded.guide().entries().get(1).modelId());
        assertEquals(1, decoded.shop().seedItems().size());
        assertEquals("seed:rice", decoded.shop().seedItems().get(0).sku());
        assertEquals(100L, decoded.shop().seedItems().get(0).priceCoins());
        assertTrue(decoded.shop().dailyRequest().canDeliver());
        assertEquals("トリュフ", decoded.shop().dailyRequest().ingredientName());
        assertEquals(List.of("釣りで入手", "海で採取"), decoded.classicDex().items().get(0).ingredientSources());
        assertEquals("釣りで入手", decoded.classicDex().items().get(0).ingredientSourceAt(0));
        assertEquals("", decoded.classicDex().items().get(0).ingredientSourceAt(9));

        // Seed purchase and daily delivery reuse the existing shop_buy action/sku channel.
        CookingAction seedBuy = CookingAction.shopBuy("seed:rice", 77L);
        assertTrue(seedBuy.isValid());
        assertEquals(seedBuy, CookingProtocolCodec.decodeActionC2S(CookingProtocolCodec.encodeActionC2S(seedBuy)));
        CookingAction delivery = CookingAction.shopBuy("daily_request", 77L);
        assertEquals(delivery, CookingProtocolCodec.decodeActionC2S(CookingProtocolCodec.encodeActionC2S(delivery)));
    }

    @Test
    void b262MissingNewFieldsDecodeToSafeDefaults() {
        // Old snapshot: no guide, no shop.dailyRequest, no classic ingredientSources.
        String json =
                "{\"kind\":\"SNAPSHOT\",\"open\":true,\"generation\":9,\"tab\":\"shop\","
                        + "\"classicDex\":{\"totalCount\":40,\"items\":[{\"dishId\":\"d1\",\"name\":\"料理\",\"ingredients\":[\"RICE\"]}]},"
                        + "\"shop\":{\"foodTraderUnlocked\":true,\"foodTraderHint\":\"\",\"items\":[]}}";
        CookingSnapshot decoded =
                CookingProtocolCodec.decodeSnapshotS2C(
                        frameRaw(CookingProtocolCodec.MAGIC_S2C, json.getBytes(StandardCharsets.UTF_8)));
        assertEquals(Guide.EMPTY, decoded.guide());
        assertTrue(decoded.guide().entries().isEmpty());
        assertEquals(0, decoded.guide().count());
        assertEquals(DailyRequest.EMPTY, decoded.shop().dailyRequest());
        assertFalse(decoded.shop().dailyRequest().isPresent());
        assertFalse(decoded.shop().dailyRequest().canDeliver());
        assertTrue(decoded.classicDex().items().get(0).ingredientSources().isEmpty());
        assertEquals("", decoded.classicDex().items().get(0).ingredientSourceAt(0));
        assertTrue(decoded.shop().seedItems().isEmpty());

        // Legacy constructors keep working and default the new fields.
        ClassicItem legacy =
                new ClassicItem("d1", "料理", "", "", "", "", "", true, 0, 0, List.of("RICE"), "", "");
        assertTrue(legacy.ingredientSources().isEmpty());
        Shop legacyShop = new Shop(true, "", List.of());
        assertEquals(DailyRequest.EMPTY, legacyShop.dailyRequest());

        // Null-tolerant canonical construction.
        CookingSnapshot nulled =
                new CookingSnapshot(
                        false, 0L, "classic", "", "info", PlayerState.EMPTY, DailySpecial.EMPTY,
                        ClassicDex.EMPTY, ChefJournal.EMPTY, AiDex.EMPTY, ChefConsult.EMPTY,
                        Studio.EMPTY, new Shop(false, "", List.of(), null), Settings.EMPTY, 0, null);
        assertEquals(DailyRequest.EMPTY, nulled.shop().dailyRequest());
        assertEquals(Guide.EMPTY, nulled.guide());
    }

    @Test
    void b262ShopNestedGuideEntriesFallbackStillParses() {
        String json =
                "{\"kind\":\"SNAPSHOT\",\"open\":true,\"generation\":3,\"tab\":\"shop\","
                        + "\"shop\":{\"foodTraderUnlocked\":false,\"items\":[],"
                        + "\"guideEntries\":[{\"kind\":\"crop\",\"id\":\"rice\",\"name\":\"稲の種\","
                        + "\"sourceText\":\"草8%\",\"modelId\":\"seed_rice\",\"materialId\":\"WHEAT_SEEDS\"}]}}";
        CookingSnapshot decoded =
                CookingProtocolCodec.decodeSnapshotS2C(
                        frameRaw(CookingProtocolCodec.MAGIC_S2C, json.getBytes(StandardCharsets.UTF_8)));
        assertEquals(1, decoded.guide().entries().size());
        assertEquals("稲の種", decoded.guide().entries().get(0).name());
        assertEquals(1, decoded.guide().count());
    }

    @Test
    void b262LockedSeedRawJsonDecodesAsLockedNonEquipment() {
        String json =
                "{\"kind\":\"SNAPSHOT\",\"open\":true,\"generation\":5,\"tab\":\"shop\","
                        + "\"shop\":{\"foodTraderUnlocked\":false,\"foodTraderHint\":\"マロンと話してください\","
                        + "\"items\":[{\"sku\":\"seed:rice\",\"kind\":\"seed\",\"name\":\"稲の種\","
                        + "\"description\":\"雑草 (8%) / 成熟バニラ作物 (15%)\","
                        + "\"priceCoins\":100,\"priceMinor\":10000,\"materialId\":\"WHEAT_SEEDS\","
                        + "\"modelId\":\"seed_rice\",\"lockedByTrader\":true,\"ownedPlacedCount\":0,"
                        + "\"maxPlacedCount\":0,\"equipment\":false,\"itemKey\":\"\",\"unlocked\":false,"
                        + "\"quoteId\":\"\",\"expectedPriceMinor\":10000,\"catalogGeneration\":0,"
                        + "\"providerRegEpoch\":0,\"viewEpoch\":0,"
                        + "\"traderLocationHint\":\"初期スポーンのマロンに話しかけると解放\",\"lockedReason\":\"\"},"
                        + "{\"sku\":\"seed:tomato\",\"kind\":\"seed\",\"name\":\"トマトの種\",\"description\":\"\","
                        + "\"priceCoins\":100,\"priceMinor\":10000,\"materialId\":\"WHEAT_SEEDS\","
                        + "\"modelId\":\"seed_tomato\",\"lockedByTrader\":false,\"ownedPlacedCount\":0,"
                        + "\"maxPlacedCount\":0,\"equipment\":false,\"itemKey\":\"\",\"unlocked\":true,"
                        + "\"quoteId\":\"\",\"expectedPriceMinor\":10000,\"catalogGeneration\":0,"
                        + "\"providerRegEpoch\":0,\"viewEpoch\":0,\"traderLocationHint\":\"\",\"lockedReason\":\"\"}]}}";
        CookingSnapshot decoded =
                CookingProtocolCodec.decodeSnapshotS2C(
                        frameRaw(CookingProtocolCodec.MAGIC_S2C, json.getBytes(StandardCharsets.UTF_8)));
        assertEquals(2, decoded.shop().seedItems().size());
        ShopItem locked = decoded.shop().seedItems().get(0);
        assertTrue(locked.lockedByTrader());
        assertFalse(locked.unlocked());
        assertFalse(locked.equipment());
        assertEquals(100L, locked.priceCoins());
        assertEquals(10_000L, locked.priceMinor());
        ShopItem open = decoded.shop().seedItems().get(1);
        assertFalse(open.lockedByTrader(), "gate-open seed rows arrive unlocked (server contract)");
        assertTrue(open.unlocked());
        assertFalse(open.equipment());
    }

    @Test
    void b262FullSizeSnapshotEncodesUnderWireLimit() {
        // Full-size kit: guide 48 (12 long seed texts + 36 ingredient texts), classic dex 40
        // items each with 3 ingredients + 3 paired sources, 12 seed shop rows + dailyRequest.
        String seedText = "入手: 雑草 (8%) / 成熟バニラ作物 (15%)、マロンの種ショップ 100C（解放後）";
        String[] cropNames = {
            "稲の種", "トマトの種", "たまねぎの種", "唐辛子の種", "茶葉の種", "香りハーブの種",
            "ねぎの種", "だいこんの種", "キャベツの種", "さつまいもの種", "大豆の種", "にんにくの種"
        };
        String[] cropIds = {
            "rice", "tomato", "onion", "pepper", "tea", "herb", "negi", "daikon", "cabbage",
            "sweet_potato", "soybean", "garlic"
        };
        String[] ingredientTexts = {
            "入手: 石・深層岩・銅鉱石の採掘（シルクタッチ除く）",
            "入手: 大釜へ「牛乳バケツ + 岩塩」を投入（空バケツ返却）",
            "入手: キノコ / ポドゾルの採取（シルクタッチ除く）",
            "入手: ウシ / ムーシュルーム討伐ドロップ"
        };
        List<GuideEntry> guideEntries = new ArrayList<>();
        for (int i = 0; i < 12; i++) {
            guideEntries.add(
                    new GuideEntry("crop", cropIds[i], cropNames[i], seedText, "seed_" + cropIds[i], "WHEAT_SEEDS"));
        }
        for (int i = 0; i < 36; i++) {
            guideEntries.add(
                    new GuideEntry(
                            "ingredient",
                            "ing_" + i,
                            "食材" + i,
                            ingredientTexts[i % ingredientTexts.length],
                            "ing_" + i,
                            "PAPER"));
        }
        List<ClassicItem> classics = new ArrayList<>();
        String[] sources = {
            "入手: 釣りで入手", "入手: 海のコンブ採取", "入手: ウシ / ムーシュルーム討伐ドロップ"
        };
        for (int i = 0; i < 40; i++) {
            classics.add(
                    new ClassicItem(
                            "dish_" + i,
                            "料理" + i,
                            "japanese_seafood",
                            "cauldron",
                            "大釜",
                            "COOKED_BEEF",
                            "dish_" + i,
                            true,
                            3,
                            i,
                            List.of("ご飯", "焼きタラ", "牛肉"),
                            "満腹感UP / 幸運 II",
                            "焼きタラ",
                            List.of(sources[0], sources[1], sources[2])));
        }
        List<ShopItem> items = new ArrayList<>();
        items.add(new ShopItem("seasoning:secret_dashi", "seasoning", "秘伝のダシ", "旨味アップ", 100L, 1000L, "DRIED_KELP", "seasoning_secret_dashi", false, 0, 0));
        items.add(new ShopItem("utensil:iron_skillet", "utensil", "鉄フライパン", "設置型調理器具", 500L, 5000L, "IRON_BLOCK", "utensil_iron_skillet", false, 1, 4));
        for (int i = 0; i < 12; i++) {
            items.add(
                    new ShopItem(
                            "seed:" + cropIds[i], "seed", cropNames[i], seedText, 100L, 10_000L,
                            "WHEAT_SEEDS", "seed_" + cropIds[i], false, 0, 0, false, "", true, "",
                            10_000L, 0L, 0L, 0L, "初期スポーンのマロンで購入可", ""));
        }
        DailyRequest daily =
                new DailyRequest(
                        "2026-12-19", "rock_salt", "岩塩", 3, 1, false, 250L, 1,
                        "入手: 石・深層岩・銅鉱石の採掘（シルクタッチ除く）", "ing_rock_salt", "あと2個で完了");
        CookingSnapshot base = sampleSnapshot();
        CookingSnapshot full =
                new CookingSnapshot(
                        true, base.generation() + 100L, CookingSnapshot.TAB_SHOP, "", CookingSnapshot.TONE_INFO,
                        base.player(), base.dailySpecial(),
                        new ClassicDex(40, 40, 3, "", 0, 2, classics),
                        base.chefJournal(), base.aiDex(), base.chefConsult(), base.studio(),
                        new Shop(true, "マロン解放済み", items, daily),
                        base.settings(), 2, new Guide(guideEntries, 48));

        byte[] wire = CookingProtocolCodec.encodeSnapshotS2C(full);
        assertTrue(
                wire.length < CookingProtocolCodec.MAX_S2C_BYTES,
                "full-size snapshot must stay under the S2C wire limit: " + wire.length);
        assertEquals(full, CookingProtocolCodec.decodeSnapshotS2C(wire));
    }

    private static byte[] frameRaw(int magic, byte[] utf8) {
        ByteBuffer buf = ByteBuffer.allocate(CookingProtocolCodec.HEADER_BYTES + utf8.length);
        buf.putInt(magic);
        buf.putInt(CookingProtocolCodec.VERSION);
        buf.putInt(utf8.length);
        buf.put(utf8);
        return buf.array();
    }
}
