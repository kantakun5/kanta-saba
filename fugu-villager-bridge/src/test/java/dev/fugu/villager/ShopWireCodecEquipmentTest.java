package dev.fugu.villager;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.charset.StandardCharsets;
import java.util.List;
import org.junit.jupiter.api.Test;

class ShopWireCodecEquipmentTest {

    @Test
    void strictVersionGuardAcceptsOnlyExactlyTwo() {
        assertTrue(ShopWireCodec.isStrictEquipmentContractVersion(2L));
        assertFalse(ShopWireCodec.isStrictEquipmentContractVersion(1L));
        assertFalse(ShopWireCodec.isStrictEquipmentContractVersion(3L));
        assertFalse(ShopWireCodec.isStrictEquipmentContractVersion(0L));
        assertTrue(ShopWireCodec.isUsableEquipmentQuote(2, "quote-1"));
        assertFalse(ShopWireCodec.isUsableEquipmentQuote(2, ""));
        assertFalse(ShopWireCodec.isUsableEquipmentQuote(2, null));
        assertFalse(ShopWireCodec.isUsableEquipmentQuote(99, "quote-1"));
    }

    @Test
    void snapshotRootCarriesEquipmentContractVersionTwoAndEntryFields() {
        var entry =
                new ShopWireCodec.BuyEntry(
                                0,
                                "EQ:fugu-cooking:stone_oven",
                                "れんが石窯オーブン",
                                "PAPER",
                                1,
                                80_000L,
                                80_000L,
                                "定価固定",
                                9,
                                9,
                                0,
                                3,
                                true,
                                0,
                                false,
                                true,
                                List.of(),
                                "food",
                                "マロン",
                                true)
                        .asEquipment(
                                "EQ:fugu-cooking:stone_oven", "", "quote-abc", 80_000L, 4L, 2L, 9L, "", "");
        var snap =
                new ShopWireCodec.ShopSnapshot(
                        true,
                        "BUY",
                        "food",
                        "マロン",
                        "食料品",
                        "food",
                        1,
                        "常連",
                        0,
                        10,
                        0,
                        0,
                        50,
                        0,
                        4,
                        false,
                        false,
                        "HAPPY",
                        "",
                        100_000L,
                        2,
                        "",
                        0,
                        1,
                        "",
                        List.of(),
                        List.of(entry),
                        List.of(),
                        ShopWireCodec.DeliveryCard.EMPTY,
                        List.of());
        byte[] packet = ShopWireCodec.encodeSnapshotS2C(snap);
        String json =
                new String(
                        packet,
                        ShopWireCodec.HEADER_BYTES,
                        packet.length - ShopWireCodec.HEADER_BYTES,
                        StandardCharsets.UTF_8);
        int rootIdx = json.indexOf("\"equipmentContractVersion\":2");
        int buyIdx = json.indexOf("\"buyItems\"");
        assertTrue(rootIdx >= 0 && (buyIdx < 0 || rootIdx < buyIdx), json);
        assertTrue(json.contains("\"equipment\":true"));
        assertTrue(json.contains("\"itemKey\":\"EQ:fugu-cooking:stone_oven\""));
        assertTrue(json.contains("\"quoteId\":\"quote-abc\""));
        assertTrue(json.contains("\"expectedPriceMinor\":80000"));
    }

    @Test
    void v2EquipmentActionRoundTripsAndLegacyDefaultsToZeroVersion() {
        var action =
                new ShopWireCodec.ShopAction(
                        "BUY", "food", "", 3, 1, 2, "EQ:fugu-cooking:stone_oven", "", "quote-1",
                        "op-1", 80_000L, 4L, 9L);
        assertTrue(action.isStrictEquipmentRequest());
        assertEquals(action, ShopWireCodec.decodeActionC2S(ShopWireCodec.encodeActionC2S(action)));

        var legacy = new ShopWireCodec.ShopAction("BUY", "general", "", 0, 1);
        assertEquals(0, legacy.contractVersion());
        assertFalse(legacy.isStrictEquipmentRequest());
        assertEquals(legacy, ShopWireCodec.decodeActionC2S(ShopWireCodec.encodeActionC2S(legacy)));

        var future =
                new ShopWireCodec.ShopAction(
                        "BUY", "food", "", 3, 1, 3, "EQ:fugu-cooking:stone_oven", "", "quote-1",
                        "op-1", 80_000L, 4L, 9L);
        assertFalse(future.isStrictEquipmentRequest());
        assertTrue(future.isEquipmentAttempt());
    }

    @Test
    void legacyPositionBuyAllowanceIsStrict() {
        assertFalse(ShopCompanionBridge.isVariableShelfTrader(null));
        assertTrue(ShopCompanionBridge.isVariableShelfTrader("blocks"));
        assertTrue(ShopCompanionBridge.isVariableShelfTrader("weapons"));
        assertFalse(ShopCompanionBridge.isVariableShelfTrader("general"));

        // Variable shelves never allow legacy position buys.
        assertFalse(
                ShopCompanionBridge.isLegacyPositionBuyAllowed("food", false, true, 0, 27));
        assertFalse(
                ShopCompanionBridge.isLegacyPositionBuyAllowed("potion", false, true, 0, 5));
        // Fixed shelf requires every proof element.
        assertTrue(
                ShopCompanionBridge.isLegacyPositionBuyAllowed("general", false, true, 0, 3));
        assertFalse(
                ShopCompanionBridge.isLegacyPositionBuyAllowed("general", true, true, 0, 3));
        assertFalse(
                ShopCompanionBridge.isLegacyPositionBuyAllowed("general", false, false, 0, 3));
        assertFalse(
                ShopCompanionBridge.isLegacyPositionBuyAllowed("general", false, true, 3, 3));
    }

    @Test
    void normalV2ActionShapeIsStrictAndNotAnEquipmentAttempt() {
        // Gate-3 P1 wire form for ordinary rows: contractVersion=2 + itemKey + viewEpoch, no quote.
        var normal =
                new ShopWireCodec.ShopAction(
                        "BUY", "blocks", "", 2, 1, 2, "STONE:1", "", "", "", 0L, 0L, 7L);
        assertTrue(normal.isStrictNormalV2Request());
        assertFalse(normal.isEquipmentAttempt());
        assertFalse(normal.isStrictEquipmentRequest());
        assertEquals(normal, ShopWireCodec.decodeActionC2S(ShopWireCodec.encodeActionC2S(normal)));

        // Legacy position framing (contractVersion=0) is never a strict normal v2 request.
        var legacy = new ShopWireCodec.ShopAction("BUY", "blocks", "", 2, 1);
        assertFalse(legacy.isStrictNormalV2Request());

        // A quote id on a non-EQ key is an equipment-shaped attempt, not a normal v2 buy.
        var quotedNormal =
                new ShopWireCodec.ShopAction(
                        "BUY", "blocks", "", 2, 1, 2, "STONE:1", "", "quote-1", "", 0L, 0L, 7L);
        assertFalse(quotedNormal.isStrictNormalV2Request());
        assertTrue(quotedNormal.isEquipmentAttempt());

        // Equipment framing stays an equipment attempt and never a normal v2 request.
        var equipment =
                new ShopWireCodec.ShopAction(
                        "BUY", "weapons", "", 3, 1, 2, "EQ:fugu-combat:training_dummy", "", "q", "op",
                        50_000L, 1L, 7L);
        assertFalse(equipment.isStrictNormalV2Request());
        assertTrue(equipment.isEquipmentAttempt());

        // Blank itemKey under v2 fails closed as an (invalid) equipment attempt.
        var blankKey =
                new ShopWireCodec.ShopAction("BUY", "food", "", 0, 1, 2, "", "", "", "", 0L, 0L, 7L);
        assertFalse(blankKey.isStrictNormalV2Request());
        assertTrue(blankKey.isEquipmentAttempt());
    }

    @Test
    void normalBuyEntryBindsStableKeyAndViewEpochIntoSnapshotJson() {
        var entry =
                new ShopWireCodec.BuyEntry(
                                2,
                                "STONE:8",
                                "STONE",
                                "STONE",
                                8,
                                1000L,
                                900L,
                                "Oracle",
                                64,
                                64,
                                0,
                                8,
                                true,
                                0,
                                false,
                                false,
                                List.of(),
                                "blocks",
                                "建材",
                                true)
                        .asNormalV2(9L);
        assertFalse(entry.equipment());
        assertEquals("STONE:8", entry.itemKey());
        assertEquals("STONE:8", entry.key());
        assertEquals(9L, entry.viewEpoch());
        assertEquals("", entry.quoteId());

        var snap =
                new ShopWireCodec.ShopSnapshot(
                        true,
                        "BUY",
                        "blocks",
                        "建材",
                        "建築",
                        "blocks",
                        1,
                        "常連",
                        0,
                        10,
                        0,
                        0,
                        50,
                        0,
                        4,
                        false,
                        false,
                        "HAPPY",
                        "",
                        100_000L,
                        2,
                        "",
                        0,
                        1,
                        "",
                        List.of(),
                        List.of(entry),
                        List.of(),
                        ShopWireCodec.DeliveryCard.EMPTY,
                        List.of());
        byte[] normalPacket = ShopWireCodec.encodeSnapshotS2C(snap);
        String json =
                new String(
                        normalPacket,
                        ShopWireCodec.HEADER_BYTES,
                        normalPacket.length - ShopWireCodec.HEADER_BYTES,
                        StandardCharsets.UTF_8);
        assertTrue(json.contains("\"equipmentContractVersion\":2"), json);
        assertTrue(json.contains("\"equipment\":false"), json);
        assertTrue(json.contains("\"itemKey\":\"STONE:8\""), json);
        assertTrue(json.contains("\"viewEpoch\":9"), json);
    }
}
