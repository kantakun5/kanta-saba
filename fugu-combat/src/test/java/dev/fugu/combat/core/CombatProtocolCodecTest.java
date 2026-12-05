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
                        "AUTO_EQUIP",
                        "GIVE_DUMMY")) {
            assertTrue(CombatProtocolCodec.isValidAction(action));
            byte[] encoded = CombatProtocolCodec.encodeInputC2S(action);
            assertEquals(action, CombatProtocolCodec.decodeInputC2S(encoded));
        }

        assertFalse(CombatProtocolCodec.isValidAction("SKILL:9"));
        assertThrows(
                IllegalArgumentException.class,
                () -> CombatProtocolCodec.encodeInputC2S("A".repeat(300)));

        byte[] badMagic = CombatProtocolCodec.encodeInputC2S("DODGE");
        badMagic[0] = 0;
        assertThrows(
                IllegalArgumentException.class,
                () -> CombatProtocolCodec.decodeInputC2S(badMagic));
    }
}
