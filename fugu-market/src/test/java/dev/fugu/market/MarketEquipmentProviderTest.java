package dev.fugu.market;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.fugu.api.trader.EquipmentRejectReason;
import dev.fugu.api.trader.TraderEquipmentProvider;
import dev.fugu.api.trader.TraderEquipmentService;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.stream.Collectors;
import org.junit.jupiter.api.Test;

class MarketEquipmentProviderTest {

    private static MarketEquipmentProvider provider(boolean enabled) {
        return new MarketEquipmentProvider(
                size -> size.defaultPriceMinor(), () -> enabled, null);
    }

    @Test
    void catalogOffersAreTheFiveBoardSizesAtCanonicalPrices() {
        List<TraderEquipmentProvider.EquipmentOffer> offers =
                MarketEquipmentProvider.catalogOffersFor(
                        MarketBoardSize::defaultPriceMinor, true);

        assertEquals(5, offers.size());
        Map<String, Long> priceByKey =
                offers.stream()
                        .collect(Collectors.toMap(
                                TraderEquipmentProvider.EquipmentOffer::stableKey,
                                TraderEquipmentProvider.EquipmentOffer::priceMinor));
        assertEquals(
                Map.of(
                        "EQ:fugu-market:board_1x1", 100_000L,
                        "EQ:fugu-market:board_2x2", 300_000L,
                        "EQ:fugu-market:board_6x2", 800_000L,
                        "EQ:fugu-market:board_2x6", 800_000L,
                        "EQ:fugu-market:board_4x4", 1_000_000L),
                priceByKey);
        for (TraderEquipmentProvider.EquipmentOffer offer : offers) {
            assertEquals("blocks", offer.traderId());
            assertEquals("fugu-market", offer.providerId());
            assertEquals("minecraft:glow_item_frame", offer.materialKey());
            assertEquals(null, offer.itemModelOrNull());
            assertEquals(1, offer.bundleAmount());
            assertEquals(1, offer.maxOrderQty());
            assertTrue(offer.instrumentOptionRequired());
        }
    }

    @Test
    void catalogOmitsOutOfRangePricesAndStaysEmptyWhenDisabled() {
        assertTrue(MarketEquipmentProvider.catalogOffersFor(MarketBoardSize::defaultPriceMinor, false).isEmpty());
        List<TraderEquipmentProvider.EquipmentOffer> offers =
                MarketEquipmentProvider.catalogOffersFor(
                        size ->
                                size == MarketBoardSize.SIZE_1X1
                                        ? 0L
                                        : size == MarketBoardSize.SIZE_2X2
                                                ? TraderEquipmentService.MAX_EQUIPMENT_PRICE_MINOR + 1L
                                                : size.defaultPriceMinor(),
                        true);
        assertEquals(3, offers.size());
        assertFalse(offers.stream().anyMatch(o -> o.stableKey().endsWith("board_1x1")));
        assertFalse(offers.stream().anyMatch(o -> o.stableKey().endsWith("board_2x2")));
    }

    @Test
    void normalizeOptionArgMapsAutoAliasToEmptyAndCanonicalizesCatalogIds() {
        assertEquals("", MarketEquipmentProvider.normalizeOptionArg(null).orElseThrow());
        assertEquals("", MarketEquipmentProvider.normalizeOptionArg("").orElseThrow());
        assertEquals("", MarketEquipmentProvider.normalizeOptionArg("auto").orElseThrow());
        assertEquals("", MarketEquipmentProvider.normalizeOptionArg("AUTO").orElseThrow());
        assertEquals("", MarketEquipmentProvider.normalizeOptionArg(" Auto ").orElseThrow());
        assertEquals("FUGU", MarketEquipmentProvider.normalizeOptionArg("fugu").orElseThrow());
        assertEquals("USDJPY", MarketEquipmentProvider.normalizeOptionArg("usdjpy").orElseThrow());
        assertTrue(MarketEquipmentProvider.normalizeOptionArg("NOPE").isEmpty());
        assertTrue(MarketEquipmentProvider.normalizeOptionArg("1x1").isEmpty());
    }

    @Test
    void stableKeyRoundTripsEverySizeAndRejectsOthers() {
        for (MarketBoardSize size : MarketBoardSize.values()) {
            assertEquals(size, MarketEquipmentProvider.sizeForStableKey(MarketEquipmentProvider.stableKeyFor(size)).orElseThrow());
        }
        assertTrue(MarketEquipmentProvider.sizeForStableKey("EQ:fugu-market:board_9x9").isEmpty());
        assertTrue(MarketEquipmentProvider.sizeForStableKey("EQ:fugu-combat:training_dummy").isEmpty());
        assertTrue(MarketEquipmentProvider.sizeForStableKey(null).isEmpty());
    }

    @Test
    void eligibilityRejectsUnknownInstrumentAndDisabledBoards() {
        UUID player = UUID.randomUUID();
        TraderEquipmentProvider.EligibilityResult ok =
                provider(true)
                        .checkEligibility(
                                new TraderEquipmentProvider.EligibilityRequest(
                                        player, "fugu-market", "EQ:fugu-market:board_2x2", "FUGU", "market"));
        assertTrue(ok.eligible());

        TraderEquipmentProvider.EligibilityResult badInstrument =
                provider(true)
                        .checkEligibility(
                                new TraderEquipmentProvider.EligibilityRequest(
                                        player, "fugu-market", "EQ:fugu-market:board_2x2", "NOPE", "market"));
        assertFalse(badInstrument.eligible());
        assertEquals(EquipmentRejectReason.OPTION_ARG_MISMATCH, badInstrument.rejectReasonOrNull());

        TraderEquipmentProvider.EligibilityResult disabled =
                provider(false)
                        .checkEligibility(
                                new TraderEquipmentProvider.EligibilityRequest(
                                        player, "fugu-market", "EQ:fugu-market:board_2x2", "", "market"));
        assertFalse(disabled.eligible());
        assertEquals(EquipmentRejectReason.PURCHASES_DISABLED, disabled.rejectReasonOrNull());

        TraderEquipmentProvider.EligibilityResult unknownKey =
                provider(true)
                        .checkEligibility(
                                new TraderEquipmentProvider.EligibilityRequest(
                                        player, "fugu-market", "EQ:fugu-market:board_9x9", "", "market"));
        assertFalse(unknownKey.eligible());
        assertEquals(
                EquipmentRejectReason.CONTRACT_VERSION_MISMATCH, unknownKey.rejectReasonOrNull());

        // Price re-evaluation: a live price outside 1..MAX rejects even for a known SKU.
        TraderEquipmentProvider.EligibilityResult zeroPrice =
                new MarketEquipmentProvider(size -> 0L, () -> true, null)
                        .checkEligibility(
                                new TraderEquipmentProvider.EligibilityRequest(
                                        player, "fugu-market", "EQ:fugu-market:board_2x2", "", "market"));
        assertFalse(zeroPrice.eligible());
        assertEquals(
                EquipmentRejectReason.PRICE_OR_GENERATION_MISMATCH, zeroPrice.rejectReasonOrNull());

        TraderEquipmentProvider.EligibilityResult overPrice =
                new MarketEquipmentProvider(
                                size -> TraderEquipmentService.MAX_EQUIPMENT_PRICE_MINOR + 1L,
                                () -> true,
                                null)
                        .checkEligibility(
                                new TraderEquipmentProvider.EligibilityRequest(
                                        player, "fugu-market", "EQ:fugu-market:board_2x2", "", "market"));
        assertFalse(overPrice.eligible());
        assertEquals(
                EquipmentRejectReason.PRICE_OR_GENERATION_MISMATCH, overPrice.rejectReasonOrNull());
    }

    @Test
    void buyBoardWireRoundTripsEquipmentFields() {
        MarketWireCodec.MarketAction action =
                new MarketWireCodec.MarketAction(
                        "BUY_BOARD",
                        "",
                        "2x2",
                        0L,
                        0L,
                        2,
                        "FUGU",
                        "EQ:fugu-market:board_2x2",
                        "11111111-2222-3333-4444-555555555555",
                        "order-op-1",
                        300_000L,
                        7L,
                        3L);
        assertTrue(action.isValid());
        MarketWireCodec.MarketAction decoded =
                MarketWireCodec.decodeActionC2S(MarketWireCodec.encodeActionC2S(action));
        assertEquals(action, decoded);

        // Codec level accepts a legacy BUY_BOARD frame so the bridge can answer with an explicit
        // CONTRACT_VERSION_MISMATCH notice instead of a silent drop.
        MarketWireCodec.MarketAction legacy =
                new MarketWireCodec.MarketAction("BUY_BOARD", "", "1x1", 0L, 0L);
        assertEquals(0, legacy.contractVersion());
        assertTrue(legacy.isValid());
        assertEquals(
                legacy,
                MarketWireCodec.decodeActionC2S(MarketWireCodec.encodeActionC2S(legacy)));
        assertFalse(new MarketWireCodec.MarketAction("BUY_BOARD", "", "", 0L, 0L).isValid());
    }

    @Test
    void selectBoardInstrumentRoundTripsCanonicalAndAliasPayloads() {
        // Canonical framing: the symbol rides in instrumentId (blank = auto-cycle).
        MarketWireCodec.MarketAction select =
                new MarketWireCodec.MarketAction(
                        MarketWireCodec.ACTION_SELECT_BOARD_INSTRUMENT, "FUGU", "", 0L, 0L);
        assertTrue(select.isValid());
        assertEquals(
                select, MarketWireCodec.decodeActionC2S(MarketWireCodec.encodeActionC2S(select)));

        MarketWireCodec.MarketAction autoSelect =
                new MarketWireCodec.MarketAction(
                        MarketWireCodec.ACTION_SELECT_BOARD_INSTRUMENT, "", "", 0L, 0L);
        assertTrue(autoSelect.isValid());
        assertEquals(
                autoSelect,
                MarketWireCodec.decodeActionC2S(MarketWireCodec.encodeActionC2S(autoSelect)));

        // Alias framing {"action":"SELECT_BOARD_INSTRUMENT","instrument":"<symbol>"} framed as C2S.
        String aliasJson =
                "{\"action\":\"SELECT_BOARD_INSTRUMENT\",\"instrument\":\"usdjpy\"}";
        byte[] aliasBytes = aliasJson.getBytes(StandardCharsets.UTF_8);
        byte[] framed = new byte[5 + aliasBytes.length];
        java.nio.ByteBuffer buf = java.nio.ByteBuffer.wrap(framed);
        buf.putInt(MarketWireCodec.MAGIC_C2S);
        buf.put((byte) MarketWireCodec.PROTOCOL_VERSION);
        buf.put(aliasBytes);
        MarketWireCodec.MarketAction decodedAlias = MarketWireCodec.decodeActionC2S(framed);
        assertEquals(MarketWireCodec.ACTION_SELECT_BOARD_INSTRUMENT, decodedAlias.type());
        assertEquals("USDJPY", decodedAlias.instrumentId());
    }

    @Test
    void snapshotEncodesEquipmentVersionAndBoardCatalogAtRoot() {
        MarketWireCodec.BoardCatalogRow row =
                new MarketWireCodec.BoardCatalogRow(
                        "1x1",
                        "",
                        "EQ:fugu-market:board_1x1",
                        "",
                        100_000L,
                        100_000L,
                        "quote-abc-123",
                        4L,
                        2L,
                        9L,
                        true,
                        true,
                        "",
                        "");
        MarketWireCodec.MarketSnapshot snapshot =
                new MarketWireCodec.MarketSnapshot(
                        true,
                        "BOARD",
                        "FUGU",
                        "10m",
                        "CALM",
                        "calm",
                        0L,
                        2,
                        0L,
                        10_000L,
                        10,
                        false,
                        "",
                        123L,
                        List.of(),
                        List.of(),
                        List.of(),
                        List.of(),
                        List.of(),
                        List.of(),
                        null,
                        2,
                        List.of(row));
        byte[] framed = MarketWireCodec.encodeSnapshotS2C(snapshot);
        String json = new String(framed, 5, framed.length - 5, StandardCharsets.UTF_8);
        assertTrue(json.contains("\"equipmentContractVersion\":2"), json);
        assertTrue(json.contains("\"boardCatalog\""), json);
        assertTrue(json.contains("\"quoteId\":\"quote-abc-123\""), json);
        assertTrue(json.contains("\"itemKey\":\"EQ:fugu-market:board_1x1\""), json);
        assertTrue(json.contains("\"expectedPriceMinor\":100000"), json);
    }

    @Test
    void legacySnapshotConstructorDefaultsEquipmentVersionZero() {
        MarketWireCodec.MarketSnapshot legacy =
                new MarketWireCodec.MarketSnapshot(
                        true,
                        "CHART",
                        "FUGU",
                        "10m",
                        "CALM",
                        "calm",
                        0L,
                        2,
                        0L,
                        10_000L,
                        10,
                        false,
                        "",
                        123L,
                        List.of(),
                        List.of(),
                        List.of(),
                        List.of(),
                        List.of(),
                        List.of(),
                        null);
        assertEquals(0, legacy.equipmentContractVersion());
        assertTrue(legacy.boardCatalog().isEmpty());
    }

    @Test
    void boardManagerNoLongerHasLegacyBillingState() {
        for (String fieldName :
                List.of("pendingPurchases", "pendingRefunds", "inFlightPurchases", "economy")) {
            assertTrue(
                    java.util.Arrays.stream(MarketBoardManager.class.getDeclaredFields())
                            .noneMatch(field -> field.getName().equals(fieldName)),
                    "legacy field still present: " + fieldName);
        }
        assertTrue(
                java.util.Arrays.stream(MarketBoardManager.class.getDeclaredMethods())
                        .noneMatch(method -> method.getName().equals("buyBoard")));
    }

    @Test
    void purchaseResultMessagesCarryRejectCodes() {
        var rejected =
                TraderEquipmentService.EquipmentPurchaseResult.rejected(
                        EquipmentRejectReason.TRADER_LOCKED, "TRADER_LOCKED");
        assertTrue(MarketBoardManager.purchaseResultMessage(rejected).contains("TRADER_LOCKED"));
        var ok =
                TraderEquipmentService.EquipmentPurchaseResult.ok(
                        "order-1", "core-op-1", "ent-1", "COMPLETED");
        String message = MarketBoardManager.purchaseResultMessage(ok);
        assertTrue(message.contains("order-1"));
        assertTrue(message.contains("/fugu claim"));
        assertTrue(MarketBoardManager.quoteRejectMessage(null).contains("SERVER_CONTRACT_UNSUPPORTED"));
    }
}
