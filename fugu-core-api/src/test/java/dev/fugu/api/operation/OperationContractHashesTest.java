package dev.fugu.api.operation;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.fugu.contracts.codec.CanonicalJson;
import dev.fugu.contracts.codec.Sha256;
import java.util.LinkedHashMap;
import java.util.Map;
import org.junit.jupiter.api.Test;

/**
 * Pins the six B-238 contract hash formulas (design §3.1): legacy formulas must reproduce the
 * incumbent {@code CurrencyCore} strings byte-for-byte, new contracts must be canonical-JSON
 * hashes over the unwrapped fields, and every bound field must perturb the result.
 */
class OperationContractHashesTest {

    private static final String PLAYER = "11111111-2222-3333-4444-555555555555";
    private static final String CURRENCY = "fugu_coin";
    private static final String EQ_KEY = "eq-ord-123e4567-e89b-12d3-a456-426614174000";

    @Test
    void legacySinkMatchesCurrencyCoreFormulaExactly() {
        String key = "lng-123e4567-e89b-12d3-a456-426614174000-claim-charge";
        String expected =
                Sha256.hexOfUtf8("sink|" + key + "|" + PLAYER + "|" + CURRENCY + "|" + 50000L + "|claim");
        assertEquals(expected, OperationContractHashes.legacyLoungeSinkHash(key, PLAYER, CURRENCY, 50000L, "claim"));
        // Generic primitive agrees with the contract wrapper.
        assertEquals(
                expected,
                OperationContractHashes.currencyChargeHash(key, PLAYER, CURRENCY, 50000L, "claim"));
    }

    @Test
    void legacyRefundAndSellSourcesMatchCurrencyCoreFormulaExactly() {
        String refundKey = "lng-123e4567-e89b-12d3-a456-426614174000-claim-refund";
        assertEquals(
                Sha256.hexOfUtf8(refundKey + "|" + PLAYER + "|" + CURRENCY + "|" + 7000L + "|refund"),
                OperationContractHashes.legacySourceRefundHash(refundKey, PLAYER, CURRENCY, 7000L, "refund"));

        String traderKey =
                "trader-sell-2026-12-13-123e4567-e89b-12d3-a456-426614174000-shop-1-123e4567-e89b-12d3-a456-426614174001";
        assertEquals(
                Sha256.hexOfUtf8(traderKey + "|" + PLAYER + "|" + CURRENCY + "|" + 9000L + "|trader_sell"),
                OperationContractHashes.traderSellSourceHash(traderKey, PLAYER, CURRENCY, 9000L));

        String minionKey = "minion-sell-123e4567-e89b-12d3-a456-426614174000";
        assertEquals(
                Sha256.hexOfUtf8(minionKey + "|" + PLAYER + "|" + CURRENCY + "|" + 11000L + "|minion_sell"),
                OperationContractHashes.minionSellSourceHash(minionKey, PLAYER, CURRENCY, 11000L));
    }

    @Test
    void equipmentSinkHashIsCanonicalJsonOverAllBoundFields() {
        String json = "{\"count\":1,\"id\":\"minecraft:paper\"}";
        Map<String, Object> expectedFields = new LinkedHashMap<>();
        expectedFields.put("amountMinor", 50000L);
        expectedFields.put("canonicalPayloadJson", json);
        expectedFields.put("currencyId", CURRENCY);
        expectedFields.put("entitlementType", "item");
        expectedFields.put("equipmentKey", "EQ:fugu-cooking:iron_skillet");
        expectedFields.put("idempotencyKey", EQ_KEY);
        expectedFields.put("optionArg", "");
        expectedFields.put("orderId", "123e4567-e89b-12d3-a456-426614174010");
        expectedFields.put("playerId", PLAYER);
        expectedFields.put("payloadSha256", "a".repeat(64));
        expectedFields.put("quoteId", "quote-1");

        String hash =
                OperationContractHashes.equipmentSinkEntitlementHash(
                        EQ_KEY, PLAYER, CURRENCY, 50000L, "item", json, "a".repeat(64),
                        "EQ:fugu-cooking:iron_skillet", "", "123e4567-e89b-12d3-a456-426614174010", "quote-1");
        assertEquals(CanonicalJson.encodeAndHashHex(expectedFields), hash);
        // Reproducible.
        assertEquals(
                hash,
                OperationContractHashes.equipmentSinkEntitlementHash(
                        EQ_KEY, PLAYER, CURRENCY, 50000L, "item", json, "a".repeat(64),
                        "EQ:fugu-cooking:iron_skillet", "", "123e4567-e89b-12d3-a456-426614174010", "quote-1"));
    }

    @Test
    void equipmentSinkHashPerturbsWithEveryBoundField() {
        String base =
                OperationContractHashes.equipmentSinkEntitlementHash(
                        EQ_KEY, PLAYER, CURRENCY, 50000L, "item", "{}", "a".repeat(64),
                        "EQ:fugu-market:board_1x1", "", "order-1", "quote-1");
        assertNotEquals(base, OperationContractHashes.equipmentSinkEntitlementHash(
                EQ_KEY, PLAYER, CURRENCY, 50001L, "item", "{}", "a".repeat(64),
                "EQ:fugu-market:board_1x1", "", "order-1", "quote-1"));
        assertNotEquals(base, OperationContractHashes.equipmentSinkEntitlementHash(
                EQ_KEY, PLAYER, CURRENCY, 50000L, "item", "{}", "b".repeat(64),
                "EQ:fugu-market:board_1x1", "", "order-1", "quote-1"));
        // Same size, different instrument => different contract (P1-N01).
        assertNotEquals(base, OperationContractHashes.equipmentSinkEntitlementHash(
                EQ_KEY, PLAYER, CURRENCY, 50000L, "item", "{}", "a".repeat(64),
                "EQ:fugu-market:board_1x1", "FUGU", "order-1", "quote-1"));
        assertNotEquals(base, OperationContractHashes.equipmentSinkEntitlementHash(
                EQ_KEY, PLAYER, CURRENCY, 50000L, "item", "{}", "a".repeat(64),
                "EQ:fugu-market:board_1x1", "", "order-2", "quote-1"));
        assertNotEquals(base, OperationContractHashes.equipmentSinkEntitlementHash(
                EQ_KEY, PLAYER, CURRENCY, 50000L, "item", "{}", "a".repeat(64),
                "EQ:fugu-market:board_1x1", "", "order-1", "quote-2"));
    }

    @Test
    void migrationHashIsCanonicalJsonAndPerturbs() {
        String key = "lng-mig-123e4567-e89b-12d3-a456-426614174000";
        String hash =
                OperationContractHashes.legacyLoungeMigrationEntitlementHash(
                        key, PLAYER, "item", "{}", "c".repeat(64), "legacy-op-1");
        Map<String, Object> expectedFields = new LinkedHashMap<>();
        expectedFields.put("canonicalPayloadJson", "{}");
        expectedFields.put("entitlementType", "item");
        expectedFields.put("idempotencyKey", key);
        expectedFields.put("legacyOpId", "legacy-op-1");
        expectedFields.put("playerId", PLAYER);
        expectedFields.put("payloadSha256", "c".repeat(64));
        assertEquals(CanonicalJson.encodeAndHashHex(expectedFields), hash);
        assertNotEquals(hash, OperationContractHashes.legacyLoungeMigrationEntitlementHash(
                key, PLAYER, "item", "{}", "c".repeat(64), "legacy-op-2"));
    }

    @Test
    void abortHashMatchesCanonicalFormula() {
        String expected =
                Sha256.hexOfUtf8("abort|EQUIPMENT_SINK_ENTITLEMENT|" + EQ_KEY + "|" + PLAYER + "|" + "d".repeat(64));
        assertEquals(
                expected,
                OperationContractHashes.abortHash(
                        "EQUIPMENT_SINK_ENTITLEMENT", EQ_KEY, PLAYER, "d".repeat(64)));
    }

    @Test
    void expectedContractComputesSameHashesAsStandaloneFunctions() {
        ExpectedOperationContract equipment =
                ExpectedOperationContract.equipmentSinkEntitlement(
                        EQ_KEY, PLAYER, CURRENCY, 50000L, "item", "{}", "a".repeat(64),
                        "EQ:fugu-market:board_2x2", "FUGU", "order-9", "quote-9");
        assertEquals(
                OperationContractHashes.equipmentSinkEntitlementHash(
                        EQ_KEY, PLAYER, CURRENCY, 50000L, "item", "{}", "a".repeat(64),
                        "EQ:fugu-market:board_2x2", "FUGU", "order-9", "quote-9"),
                equipment.expectedPayloadHash());
        assertEquals(
                OperationContractHashes.abortHash(
                        "EQUIPMENT_SINK_ENTITLEMENT", EQ_KEY, PLAYER, equipment.expectedPayloadHash()),
                equipment.expectedAbortHash());

        ExpectedOperationContract sink =
                ExpectedOperationContract.legacyLoungeSink(
                        "lng-123e4567-e89b-12d3-a456-426614174000-claim-charge", PLAYER, CURRENCY, 50000L, "claim");
        assertEquals(
                OperationContractHashes.legacyLoungeSinkHash(
                        "lng-123e4567-e89b-12d3-a456-426614174000-claim-charge", PLAYER, CURRENCY, 50000L, "claim"),
                sink.expectedPayloadHash());

        ExpectedOperationContract migration =
                ExpectedOperationContract.legacyLoungeMigrationEntitlement(
                        "lng-mig-123e4567-e89b-12d3-a456-426614174000", PLAYER, "item", "{}", "c".repeat(64), "op-1");
        assertEquals(0L, migration.amountMinor());
        assertEquals(
                OperationContractHashes.legacyLoungeMigrationEntitlementHash(
                        "lng-mig-123e4567-e89b-12d3-a456-426614174000", PLAYER, "item", "{}", "c".repeat(64), "op-1"),
                migration.expectedPayloadHash());
    }

    @Test
    void keyFormatsAcceptCanonicalAndRejectForeignShapes() {
        assertTrue(OperationContractHashes.isEquipmentSinkIdempotencyKey(EQ_KEY));
        assertFalse(OperationContractHashes.isEquipmentSinkIdempotencyKey("eq-ord-short"));
        assertFalse(OperationContractHashes.isEquipmentSinkIdempotencyKey(null));
        assertTrue(OperationContractHashes.isMinionSellIdempotencyKey(
                "minion-sell-123e4567-e89b-12d3-a456-426614174000"));
        assertFalse(OperationContractHashes.isMinionSellIdempotencyKey(
                "minion-sell-123e4567e89b12d3a456426614174000"));
        assertTrue(OperationContractHashes.isLegacyMigrationIdempotencyKey(
                "lng-mig-123e4567-e89b-12d3-a456-426614174000"));
        assertFalse(OperationContractHashes.isLegacyMigrationIdempotencyKey(
                "lng-123e4567-e89b-12d3-a456-426614174000-claim-charge"));
    }

    @Test
    void hashEntryPointsRejectMalformedKeysAndBlankFields() {
        assertThrows(
                IllegalArgumentException.class,
                () -> OperationContractHashes.equipmentSinkEntitlementHash(
                        "order-1", PLAYER, CURRENCY, 1L, "item", "{}", "a".repeat(64),
                        "EQ:fugu-market:board_1x1", "", "order-1", "quote-1"));
        assertThrows(
                IllegalArgumentException.class,
                () -> OperationContractHashes.traderSellSourceHash("trader-sell-bad", PLAYER, CURRENCY, 1L));
        assertThrows(
                IllegalArgumentException.class,
                () -> OperationContractHashes.currencySourceHash("", PLAYER, CURRENCY, 1L, "x"));
        assertThrows(
                IllegalArgumentException.class,
                () -> ExpectedOperationContract.minionSellSource("minion-sell-short", PLAYER, CURRENCY, 1L));
        assertThrows(
                IllegalArgumentException.class,
                () -> ExpectedOperationContract.traderSellSource(
                        "trader-sell-2026-12-13-123e4567-e89b-12d3-a456-426614174000-shop-1-123e4567-e89b-12d3-a456-426614174001",
                        PLAYER, CURRENCY, 0L));
    }
}
