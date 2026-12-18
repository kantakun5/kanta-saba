package dev.fugu.companion.client.shop;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.fugu.companion.client.combat.CombatProtocolCodec;
import dev.fugu.companion.client.combat.CombatStateSnapshot;
import dev.fugu.companion.client.common.EquipmentRejectReason;
import dev.fugu.companion.client.cooking.CookingAction;
import dev.fugu.companion.client.cooking.CookingProtocolCodec;
import dev.fugu.companion.client.cooking.CookingSnapshot;
import dev.fugu.companion.client.cooking.CookingSnapshot.Shop;
import dev.fugu.companion.client.cooking.CookingSnapshot.ShopItem;
import dev.fugu.companion.client.fishing.FishingAction;
import dev.fugu.companion.client.fishing.FishingProtocolCodec;
import dev.fugu.companion.client.fishing.FishingSnapshot;
import dev.fugu.companion.client.fishing.FishingSnapshot.ShopItemEntry;
import dev.fugu.companion.client.market.MarketAction;
import dev.fugu.companion.client.market.MarketProtocolCodec;
import dev.fugu.companion.client.market.MarketSnapshot;
import dev.fugu.companion.client.market.MarketSnapshot.BoardCatalogRow;
import dev.fugu.companion.client.shop.ShopSnapshot.BuyEntry;
import java.nio.charset.StandardCharsets;
import java.util.List;
import org.junit.jupiter.api.Test;

/**
 * B-238 (design §6.1) client wire contracts: strict {@code equipmentContractVersion == 2} plus a
 * non-blank row {@code quoteId} gates every equipment purchase path, and all five C2S payloads
 * round-trip with the server field shapes.
 */
class B238EquipmentWireTest {

    @Test
    void rejectReasonCodesMatchServerExactly() {
        assertEquals(
                List.of(
                        "CONTRACT_VERSION_MISMATCH",
                        "SERVER_CONTRACT_UNSUPPORTED",
                        "QUOTE_REQUIRED_OR_EXPIRED",
                        "PRICE_OR_GENERATION_MISMATCH",
                        "OPTION_ARG_MISMATCH",
                        "TRADER_LOCKED",
                        "PURCHASES_DISABLED",
                        "INELIGIBLE_OWNERSHIP_LIMIT",
                        "INSUFFICIENT_FUNDS",
                        "EXISTING_ORDER_CONFLICT"),
                java.util.Arrays.stream(EquipmentRejectReason.values()).map(Enum::name).toList());
        assertEquals(EquipmentRejectReason.TRADER_LOCKED, EquipmentRejectReason.parseOrNull("trader_locked"));
        assertNull(EquipmentRejectReason.parseOrNull(""));
        assertNull(EquipmentRejectReason.parseOrNull("NOPE"));
        assertTrue(EquipmentRejectReason.isStrictEquipmentContractVersion(2));
        assertFalse(EquipmentRejectReason.isStrictEquipmentContractVersion(3));
        assertFalse(EquipmentRejectReason.isStrictEquipmentContractVersion(0));
        assertFalse(EquipmentRejectReason.isUsableEquipmentQuote(2, " "));
        assertTrue(EquipmentRejectReason.isUsableEquipmentQuote(2, "q-12345678"));
    }

    @Test
    void shopEquipmentRoundTripsAndStrictGuard() {
        BuyEntry equipment =
                new BuyEntry(
                                3,
                                "billiards",
                                "ビリヤード台",
                                "DARK_OAK_SLAB",
                                1,
                                1_500_000L,
                                1_500_000L,
                                "",
                                1,
                                1,
                                0,
                                1,
                                true,
                                1,
                                false,
                                false,
                                List.of(),
                                "blocks",
                                "建築士トビ",
                                true)
                        .asEquipment("EQ:fugu-lounge:billiards", "", "q-shop-0001", 1_500_000L, 7L, 3L, 11L, "", "");
        ShopSnapshot snapshot =
                new ShopSnapshot(
                        true,
                        "BUY",
                        "blocks",
                        "建築士トビ",
                        "",
                        "",
                        1,
                        "T1",
                        0,
                        100,
                        0,
                        0,
                        50,
                        0,
                        4,
                        false,
                        false,
                        "NEUTRAL",
                        "",
                        9_000_000L,
                        2,
                        "",
                        0,
                        1,
                        "",
                        List.of(),
                        List.of(equipment),
                        List.of(),
                        ShopSnapshot.DeliveryCard.EMPTY,
                        List.of(),
                        2);
        ShopSnapshot decoded =
                ShopProtocolCodec.decodeSnapshotS2C(ShopProtocolCodec.encodeSnapshotS2C(snapshot));
        assertEquals(snapshot, decoded);
        assertTrue(decoded.buyItems().get(0).hasUsableEquipmentQuote(2));
        assertFalse(decoded.buyItems().get(0).hasUsableEquipmentQuote(3));
        assertNull(decoded.buyItems().get(0).resolveEquipmentRejectReason(2));
        assertEquals(
                EquipmentRejectReason.SERVER_CONTRACT_UNSUPPORTED,
                decoded.buyItems().get(0).resolveEquipmentRejectReason(1));

        ShopAction action =
                ShopAction.buyEquipment(
                        "blocks", 3, "EQ:fugu-lounge:billiards", "", "q-shop-0001", "op-shop-0001", 1_500_000L, 7L, 11L);
        assertTrue(action.isStrictEquipmentRequest());
        assertEquals(action, ShopProtocolCodec.decodeActionC2S(ShopProtocolCodec.encodeActionC2S(action)));
        String json = new String(ShopProtocolCodec.encodeActionC2S(action), StandardCharsets.UTF_8);
        assertTrue(json.contains("\"contractVersion\":2"));
    }

    @Test
    void marketBoardRoundTripsAndBuyBoardAction() {
        BoardCatalogRow row =
                new BoardCatalogRow(
                        "2x2", "", "EQ:fugu-market:board_2x2", "", 300_000L, 300_000L,
                        "q-board-01", 5L, 2L, 9L, true, true, "", "");
        MarketSnapshot base = MarketSnapshot.EMPTY;
        MarketSnapshot snapshot =
                new MarketSnapshot(
                        true,
                        MarketSnapshot.TAB_BOARD,
                        base.selectedId(),
                        base.timeframe(),
                        base.regime(),
                        base.regimeLabel(),
                        base.balanceMinor(),
                        base.currencyScale(),
                        base.profitCapMinor(),
                        base.baseUnitMinor(),
                        base.feeBps(),
                        base.newsNotifyEnabled(),
                        base.notice(),
                        base.serverTimeMs(),
                        base.instruments(),
                        base.candles(),
                        base.holdings(),
                        base.pendings(),
                        base.trades(),
                        base.news(),
                        base.dividend(),
                        2,
                        List.of(row));
        assertEquals(MarketSnapshot.TAB_BOARD, snapshot.tab());
        MarketSnapshot decoded =
                MarketProtocolCodec.decodeSnapshotS2C(MarketProtocolCodec.encodeSnapshotS2C(snapshot));
        assertEquals(snapshot, decoded);
        assertTrue(decoded.boardCatalog().get(0).hasUsableEquipmentQuote(2));
        assertEquals(
                EquipmentRejectReason.QUOTE_REQUIRED_OR_EXPIRED,
                decoded.boardCatalog().get(0).withQuote("", 0L, 0L, 0L).resolveRejectReason(2));

        MarketAction action =
                MarketAction.buyBoard("2x2", "auto", "EQ:fugu-market:board_2x2", "q-board-01", "op-board-01", 300_000L, 5L, 9L);
        assertEquals("", action.optionArg());
        assertEquals(2, action.contractVersion());
        assertTrue(action.isStrictBoardPurchase());
        assertEquals(action, MarketProtocolCodec.decodeActionC2S(MarketProtocolCodec.encodeActionC2S(action)));
        String json = new String(MarketProtocolCodec.encodeActionC2S(action), StandardCharsets.UTF_8);
        assertTrue(json.contains("\"type\":\"BUY_BOARD\""));
        assertTrue(json.contains("\"contractVersion\":2"));
    }

    @Test
    void marketSelectBoardInstrumentUsesActionInstrumentContractShape() throws Exception {
        // Gate 3 (P1-1): {"action":"SELECT_BOARD_INSTRUMENT","instrument":"<symbol or empty>"}
        MarketAction selected = MarketAction.selectBoardInstrument("fugu");
        assertEquals(MarketAction.TYPE_SELECT_BOARD_INSTRUMENT, selected.type());
        assertEquals("FUGU", selected.boardInstrumentSelection());
        assertTrue(selected.isValid());
        byte[] encoded = MarketProtocolCodec.encodeActionC2S(selected);
        String json = new String(encoded, StandardCharsets.UTF_8);
        assertTrue(json.contains("\"action\":\"SELECT_BOARD_INSTRUMENT\""), json);
        assertTrue(json.contains("\"instrument\":\"FUGU\""), json);
        assertEquals(selected, MarketProtocolCodec.decodeActionC2S(encoded));

        // Empty symbol = auto-cycle, and "auto" normalizes to it.
        MarketAction auto = MarketAction.selectBoardInstrument("auto");
        assertEquals("", auto.boardInstrumentSelection());
        assertTrue(auto.isValid());
        String autoJson =
                new String(MarketProtocolCodec.encodeActionC2S(auto), StandardCharsets.UTF_8);
        assertTrue(autoJson.contains("\"instrument\":\"\""), autoJson);
        assertEquals(auto, MarketProtocolCodec.decodeActionC2S(MarketProtocolCodec.encodeActionC2S(auto)));

        // A payload carrying only the contract keys decodes to the same action.
        byte[] framed = frameMarketC2S("{\"action\":\"SELECT_BOARD_INSTRUMENT\",\"instrument\":\"SAKURA\"}");
        MarketAction decoded = MarketProtocolCodec.decodeActionC2S(framed);
        assertEquals(MarketAction.TYPE_SELECT_BOARD_INSTRUMENT, decoded.type());
        assertEquals("SAKURA", decoded.boardInstrumentSelection());
    }

    private static byte[] frameMarketC2S(String json) throws Exception {
        byte[] utf8 = json.getBytes(StandardCharsets.UTF_8);
        byte[] payload = new byte[5 + utf8.length];
        java.nio.ByteBuffer buf = java.nio.ByteBuffer.wrap(payload);
        buf.putInt(MarketProtocolCodec.MAGIC_C2S);
        buf.put((byte) MarketProtocolCodec.PROTOCOL_VERSION);
        buf.put(utf8);
        return payload;
    }

    @Test
    void combatDummyShopDecodesAndBuyDummyActionMatchesServerPattern() {
        String json =
                "{\"v\":1,\"equipmentContractVersion\":2,\"job\":\"WARRIOR\",\"jobDisplay\":\"戦士\","
                        + "\"weaponIcon\":\"\","
                        + "\"mode\":\"LIFE\",\"souls\":0,\"soulCap\":0,\"comboIndex\":0,\"comboRemainMs\":0,"
                        + "\"comboMaxMs\":0,\"proofs\":0,\"passivePoints\":0,\"dodgeCdMs\":0,\"dodgeMaxMs\":0,"
                        + "\"justDodgeMs\":0,\"slots\":[],\"storageCount\":0,\"paperSkillsCount\":0,"
                        + "\"stats\":null,\"dummy\":null,\"notice\":\"\",\"target\":null,\"peers\":[],"
                        + "\"dummyShop\":{\"enabled\":true,\"unlocked\":true,"
                        + "\"itemKey\":\"EQ:fugu-combat:training_dummy\",\"optionArg\":\"\",\"priceMinor\":50000,"
                        + "\"quoteId\":\"q-dummy-01\",\"catalogGeneration\":4,\"providerRegEpoch\":1,"
                        + "\"viewEpoch\":6,\"placedCount\":0,\"maxPlaced\":2,\"ownedCount\":0,\"maxOwned\":2,"
                        + "\"eligible\":true,\"reason\":\"\",\"traderLocationHint\":\"\"}}";
        CombatStateSnapshot decoded =
                CombatProtocolCodec.decodeState(CombatProtocolCodec.encodeStateJson(json));
        assertEquals(2, decoded.equipmentContractVersion());
        assertTrue(decoded.hasStrictEquipmentContract());
        assertTrue(decoded.dummyShop() != null);
        assertEquals("EQ:fugu-combat:training_dummy", decoded.dummyShop().itemKey());
        assertTrue(decoded.dummyShop().hasUsableEquipmentQuote(2));
        assertNull(decoded.dummyShop().resolveRejectReason(2));

        String action =
                CombatProtocolCodec.encodeBuyDummyAction("q-dummy-01", "op-dummy-01", 50_000L, 4L, 6L);
        assertEquals("BUY_DUMMY:v2:q-dummy-01:op-dummy-01:50000:4:6", action);
        assertTrue(CombatProtocolCodec.parseBuyDummyAction(action).isPresent());
        assertTrue(CombatProtocolCodec.parseBuyDummyAction("GIVE_DUMMY").isEmpty());

        // Legacy 23-arg secondary construction still works with equipment defaults.
        CombatStateSnapshot legacy =
                new CombatStateSnapshot(
                        1, "", "", "", "LIFE", 0, 0, 0, 0L, 0L, 0, 0, 0L, 0L, 0L,
                        List.of(), 0, 0, null, null, "", null, List.of());
        assertEquals(0, legacy.equipmentContractVersion());
        assertNull(legacy.dummyShop());
        assertFalse(legacy.hasStrictEquipmentContract());
    }

    @Test
    void fishingEquipmentRoundTripsAndStrictPurchase() {
        ShopItemEntry kit =
                new ShopItemEntry("aquarium", "ガラス水槽キット", "display", "LIGHT_BLUE_STAINED_GLASS", 500_000L, 1, "")
                        .asEquipment("EQ:fugu-fishing:aquarium", true, "q-fish-001", 500_000L, 3L, 1L, 5L, "", "");
        FishingSnapshot base = FishingSnapshot.EMPTY;
        FishingSnapshot snapshot =
                new FishingSnapshot(
                        true,
                        base.generation(),
                        base.tab(),
                        base.selectedFishId(),
                        base.rarityFilter(),
                        base.notice(),
                        base.noticeTone(),
                        base.balanceMinor(),
                        base.dailySoldMinor(),
                        base.dailyLimitMinor(),
                        base.discoveredCount(),
                        base.totalSpecies(),
                        base.totalCaught(),
                        base.minigameEnabled(),
                        base.classicUi(),
                        base.titleLabel(),
                        base.activeBaitName(),
                        base.activeBaitCount(),
                        base.inNabura(),
                        base.displayCount(),
                        base.displayLimit(),
                        base.dexEntries(),
                        base.inventoryFish(),
                        List.of(kit),
                        base.milestones(),
                        base.tourney(),
                        base.displays(),
                        2);
        FishingSnapshot decoded =
                FishingProtocolCodec.decodeSnapshotS2C(FishingProtocolCodec.encodeSnapshotS2C(snapshot));
        assertEquals(snapshot, decoded);
        assertTrue(decoded.shopItems().get(0).hasUsableEquipmentQuote(2));
        assertNull(decoded.shopItems().get(0).resolveEquipmentRejectReason(2));

        FishingAction action =
                FishingAction.buyEquipment("aquarium", 7L, "EQ:fugu-fishing:aquarium", "q-fish-001", "op-fish-001", 500_000L, 3L, 5L);
        assertTrue(action.isStrictEquipmentPurchase());
        assertEquals(action, FishingProtocolCodec.decodeActionC2S(FishingProtocolCodec.encodeActionC2S(action)));
    }

    @Test
    void cookingUtensilRoundTripsAndStrictPurchase() {
        ShopItem utensil =
                new ShopItem("utensil:iron_skillet", "utensil", "鉄フライパン", "", 500L, 50_000L, "PAPER", "iron_skillet", false, 0, 4)
                        .asEquipment("EQ:fugu-cooking:iron_skillet", true, "q-cook-001", 50_000L, 2L, 1L, 8L, "", "");
        CookingSnapshot base = CookingSnapshot.EMPTY;
        CookingSnapshot snapshot =
                new CookingSnapshot(
                        true,
                        base.generation(),
                        base.tab(),
                        base.notice(),
                        base.noticeTone(),
                        base.player(),
                        base.dailySpecial(),
                        base.classicDex(),
                        base.chefJournal(),
                        base.aiDex(),
                        base.chefConsult(),
                        base.studio(),
                        new Shop(true, "", List.of(utensil)),
                        base.settings(),
                        2);
        CookingSnapshot decoded =
                CookingProtocolCodec.decodeSnapshotS2C(CookingProtocolCodec.encodeSnapshotS2C(snapshot));
        assertEquals(snapshot, decoded);
        assertTrue(decoded.shop().items().get(0).hasUsableEquipmentQuote(2));
        assertNull(decoded.shop().items().get(0).resolveEquipmentRejectReason(2));

        CookingAction action =
                CookingAction.buyUtensilEquipment(
                        "utensil:iron_skillet", 3L, "EQ:fugu-cooking:iron_skillet", "q-cook-001", "op-cook-001", 50_000L, 2L, 8L);
        assertTrue(action.isStrictEquipmentPurchase());
        assertEquals(action, CookingProtocolCodec.decodeActionC2S(CookingProtocolCodec.encodeActionC2S(action)));
        String json = new String(CookingProtocolCodec.encodeActionC2S(action), StandardCharsets.UTF_8);
        assertTrue(json.contains("\"contractVersion\":2"));
        assertTrue(json.contains("\"itemKey\":\"EQ:fugu-cooking:iron_skillet\""));
    }
}
