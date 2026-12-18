package dev.fugu.combat.core;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.List;
import org.junit.jupiter.api.Test;

final class CombatProtocolCodecTest {
    @Test
    void s2cFrameEncodesHeaderAndExpectedJsonFields() {
        CombatProtocolCodec.StateSnapshot snapshot =
                new CombatProtocolCodec.StateSnapshot(
                        1,
                        "hunter",
                        "ハンター",
                        "CROSSBOW",
                        "COMBAT",
                        45,
                        150,
                        2,
                        1200L,
                        1800L,
                        7,
                        3,
                        500L,
                        2000L,
                        3200L,
                        List.of(
                                new CombatProtocolCodec.SlotState(
                                        0,
                                        "hunter_rapid",
                                        "連弩",
                                        true,
                                        5,
                                        "legendary",
                                        "雷",
                                        0,
                                        0L,
                                        6000L,
                                        false,
                                        true)),
                        4,
                        1,
                        new CombatProtocolCodec.StatsSnapshot(
                                9, 15, 11.0, 80.0, 29, 15, 6, 9, 30, 15, 3.0, 15, 20, 30),
                        new CombatProtocolCodec.DummySnapshot(
                                true, 123.45, 500.0, 200.0, 5, "BOSS"),
                        "テスト\"通知\"\\OK");

        byte[] encoded = CombatProtocolCodec.encodeStateS2C(snapshot);
        ByteBuffer buf = ByteBuffer.wrap(encoded).order(ByteOrder.BIG_ENDIAN);
        assertEquals(CombatProtocolCodec.MAGIC_S2C, buf.getInt());
        assertEquals(1, Short.toUnsignedInt(buf.getShort()));
        int jsonLen = buf.getInt();
        assertEquals(encoded.length - 10, jsonLen);

        String json = CombatProtocolCodec.decodeStateJsonS2C(encoded);
        assertTrue(json.contains("\"v\":1"));
        assertTrue(json.contains("\"job\":\"hunter\""));
        assertTrue(json.contains("\"mode\":\"COMBAT\""));
        assertTrue(json.contains("\"comboMaxMs\":1800"));
        assertTrue(json.contains("\"soulDamagePct\":30"));
        assertTrue(json.contains("\"ccResistPct\":30"));
        assertTrue(json.contains("\"profile\":\"BOSS\""));
        assertTrue(json.contains("\"notice\":\"テスト\\\"通知\\\"\\\\OK\""));
    }

    @Test
    void c2sFrameRoundTripsAndValidatesBounds() {
        for (String action :
                List.of(
                        "MODE:TOGGLE",
                        "SKILL:0",
                        "SKILL:5",
                        "DODGE",
                        "HEAVY",
                        "MIGRATE_PAPER",
                        "AUTO_EQUIP")) {
            assertTrue(CombatProtocolCodec.isValidAction(action));
            byte[] encoded = CombatProtocolCodec.encodeInputC2S(action);
            assertEquals(action, CombatProtocolCodec.decodeInputC2S(encoded));
        }

        assertFalse(CombatProtocolCodec.isValidAction("SKILL:9"));
        // B-238: legacy free-grant dummy action is blocked at the codec boundary (0 charge).
        assertFalse(CombatProtocolCodec.isValidAction("GIVE_DUMMY"));
        assertThrows(
                IllegalArgumentException.class,
                () -> CombatProtocolCodec.encodeInputC2S("A".repeat(300)));

        byte[] badMagic = CombatProtocolCodec.encodeInputC2S("DODGE");
        badMagic[0] = 0;
        assertThrows(
                IllegalArgumentException.class,
                () -> CombatProtocolCodec.decodeInputC2S(badMagic));
    }

    @Test
    void buyDummyV2ActionRoundTripsAndParses() {
        String action =
                CombatProtocolCodec.encodeBuyDummyAction(
                        "11111111-2222-3333-4444-555555555555", "order-op-12345678", 50_000L, 7L, 3L);
        assertTrue(CombatProtocolCodec.isValidAction(action));
        assertEquals(action, CombatProtocolCodec.decodeInputC2S(CombatProtocolCodec.encodeInputC2S(action)));
        var parsed = CombatProtocolCodec.parseBuyDummyAction(action).orElseThrow();
        assertEquals("11111111-2222-3333-4444-555555555555", parsed.quoteId());
        assertEquals("order-op-12345678", parsed.orderOpId());
        assertEquals(50_000L, parsed.expectedPriceMinor());
        assertEquals(7L, parsed.catalogGeneration());
        assertEquals(3L, parsed.viewEpoch());
    }

    @Test
    void malformedBuyDummyActionsAreRejected() {
        for (String action :
                List.of(
                        "BUY_DUMMY:11111111-2222-3333-4444-555555555555:order-op-12345678:50000:7:3",
                        "BUY_DUMMY:v3:11111111-2222-3333-4444-555555555555:order-op-12345678:50000:7:3",
                        "BUY_DUMMY:v2:short:order-op-12345678:50000:7:3",
                        "BUY_DUMMY:v2:11111111-2222-3333-4444-555555555555:order-op-12345678:0:7:3",
                        "BUY_DUMMY:v2:11111111-2222-3333-4444-555555555555:order-op-12345678:50000:7",
                        "BUY_DUMMY:v2:11111111-2222-3333-4444-555555555555:order-op-12345678:50000:7:3:extra")) {
            assertFalse(CombatProtocolCodec.isValidAction(action), action);
            assertTrue(CombatProtocolCodec.parseBuyDummyAction(action).isEmpty(), action);
        }
    }

    @Test
    void snapshotV2EncodesEquipmentVersionAndDummyShop() {
        CombatProtocolCodec.DummyShop shop =
                new CombatProtocolCodec.DummyShop(
                        true,
                        true,
                        "EQ:fugu-combat:training_dummy",
                        "",
                        50_000L,
                        "11111111-2222-3333-4444-555555555555",
                        7L,
                        2L,
                        3L,
                        1,
                        2,
                        1,
                        2,
                        true,
                        "",
                        "");
        CombatProtocolCodec.StateSnapshot snapshot =
                new CombatProtocolCodec.StateSnapshot(
                        1,
                        "hunter",
                        "ハンター",
                        "CROSSBOW",
                        "COMBAT",
                        45,
                        150,
                        2,
                        1200L,
                        1800L,
                        7,
                        3,
                        500L,
                        2000L,
                        3200L,
                        List.of(),
                        4,
                        1,
                        new CombatProtocolCodec.StatsSnapshot(
                                9, 15, 11.0, 80.0, 29, 15, 6, 9, 30, 15, 3.0, 15, 20, 30),
                        CombatProtocolCodec.DummySnapshot.inactive(),
                        "",
                        CombatProtocolCodec.TargetSnapshot.inactive(),
                        List.of(),
                        2,
                        shop);
        String json = CombatProtocolCodec.decodeStateJsonS2C(CombatProtocolCodec.encodeStateS2C(snapshot));
        assertTrue(json.contains("\"equipmentContractVersion\":2"), json);
        assertTrue(json.contains("\"dummyShop\":{"), json);
        assertTrue(json.contains("\"itemKey\":\"EQ:fugu-combat:training_dummy\""), json);
        assertTrue(json.contains("\"quoteId\":\"11111111-2222-3333-4444-555555555555\""), json);
        assertTrue(json.contains("\"priceMinor\":50000"), json);
        assertTrue(json.contains("\"maxOwned\":2"), json);
    }

    @Test
    void legacySnapshotConstructorEncodesEquipmentZeroAndNullShop() {
        CombatProtocolCodec.StateSnapshot legacy =
                new CombatProtocolCodec.StateSnapshot(
                        1,
                        "hunter",
                        "ハンター",
                        "CROSSBOW",
                        "COMBAT",
                        45,
                        150,
                        2,
                        1200L,
                        1800L,
                        7,
                        3,
                        500L,
                        2000L,
                        3200L,
                        List.of(),
                        4,
                        1,
                        new CombatProtocolCodec.StatsSnapshot(
                                9, 15, 11.0, 80.0, 29, 15, 6, 9, 30, 15, 3.0, 15, 20, 30),
                        CombatProtocolCodec.DummySnapshot.inactive(),
                        "");
        assertEquals(0, legacy.equipmentContractVersion());
        assertEquals(null, legacy.dummyShop());
        String json = CombatProtocolCodec.decodeStateJsonS2C(CombatProtocolCodec.encodeStateS2C(legacy));
        assertTrue(json.contains("\"equipmentContractVersion\":0"), json);
        assertTrue(json.contains("\"dummyShop\":null"), json);
    }
}
