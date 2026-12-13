package dev.fugu.companion.client.combat;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import org.junit.jupiter.api.Test;

class CombatProtocolCodecTest {
    @Test
    void decodesFullStateSnapshot() {
        String json =
                """
                {
                  "v": 1,
                  "job": "hunter",
                  "jobDisplay": "ハンター",
                  "weaponIcon": "CROSSBOW",
                  "mode": "COMBAT",
                  "souls": 65,
                  "soulCap": 100,
                  "comboIndex": 3,
                  "comboRemainMs": 1450,
                  "comboMaxMs": 1800,
                  "proofs": 12,
                  "passivePoints": 4,
                  "dodgeCdMs": 1200,
                  "dodgeMaxMs": 3000,
                  "justDodgeMs": 350,
                  "slots": [
                    {
                      "slot": 0,
                      "id": "rapid_shot",
                      "name": "連射",
                      "evolved": true,
                      "level": 5,
                      "rarity": "LEGENDARY",
                      "element": "WIND",
                      "soulCost": 10,
                      "cdMs": 2400,
                      "cdMaxMs": 6000,
                      "ult": false,
                      "ready": false
                    },
                    {
                      "slot": 5,
                      "id": "arrow_tempest",
                      "name": "矢嵐\\\"改\\"",
                      "evolved": false,
                      "level": 3,
                      "rarity": "EPIC",
                      "element": "LIGHTNING",
                      "soulCost": 50,
                      "cdMs": 0,
                      "cdMaxMs": 20000,
                      "ult": true,
                      "ready": true
                    }
                  ],
                  "storageCount": 18,
                  "paperSkillsCount": 2,
                  "stats": {
                    "damagePct": 22.5,
                    "skillDamagePct": 35.0,
                    "critChancePct": 18.5,
                    "critDamagePct": 75.0,
                    "cooldownPct": 12.0,
                    "maxHealthPct": 15.0,
                    "moveSpeedPct": 10.0,
                    "damageReductionPct": 8.5,
                    "soulDamagePct": 14.0,
                    "elementDamagePct": 20.0,
                    "skillRange": 3.5,
                    "castSpeedPct": 15.0,
                    "healingPct": 5.0,
                    "ccResistPct": 25.0
                  },
                  "dummy": {
                    "active": true,
                    "dps5s": 1234.56,
                    "total": 9876.5,
                    "maxHit": 888.0,
                    "hits": 14,
                    "profile": "ボス"
                  },
                  "notice": "スキル準備完了"
                }
                """;
        byte[] wire = CombatProtocolCodec.encodeStateJson(json);
        CombatStateSnapshot snap = CombatProtocolCodec.decodeState(wire);

        assertEquals(1, snap.v());
        assertEquals("hunter", snap.job());
        assertEquals("ハンター", snap.jobDisplay());
        assertEquals("CROSSBOW", snap.weaponIcon());
        assertTrue(snap.isCombatMode());
        assertEquals(65, snap.souls());
        assertEquals(100, snap.soulCap());
        assertEquals(3, snap.comboIndex());
        assertEquals(1450L, snap.comboRemainMs());
        assertEquals(1800L, snap.comboMaxMs());
        assertEquals(12, snap.proofs());
        assertEquals(4, snap.passivePoints());
        assertEquals(1200L, snap.dodgeCdMs());
        assertEquals(3000L, snap.dodgeMaxMs());
        assertEquals(350L, snap.justDodgeMs());
        assertEquals(2, snap.slots().size());

        CombatStateSnapshot.SkillSlotState s0 = snap.slot(0).orElseThrow();
        assertEquals("rapid_shot", s0.id());
        assertEquals("連射", s0.name());
        assertTrue(s0.evolved());
        assertEquals(5, s0.level());
        assertEquals("LEGENDARY", s0.rarity());
        assertEquals("WIND", s0.element());
        assertEquals(10, s0.soulCost());
        assertEquals(2400L, s0.cdMs());
        assertEquals(6000L, s0.cdMaxMs());
        assertFalse(s0.ult());
        assertFalse(s0.ready());

        CombatStateSnapshot.SkillSlotState s5 = snap.slot(5).orElseThrow();
        assertEquals("矢嵐\"改\"", s5.name());
        assertTrue(s5.ult());
        assertTrue(s5.ready());

        assertEquals(18, snap.storageCount());
        assertEquals(2, snap.paperSkillsCount());
        assertEquals(22.5, snap.stats().damagePct(), 1e-6);
        assertEquals(14.0, snap.stats().soulDamagePct(), 1e-6);
        assertEquals(25.0, snap.stats().ccResistPct(), 1e-6);
        assertTrue(snap.dummy().active());
        assertEquals(1234.56, snap.dummy().dps5s(), 1e-6);
        assertEquals(14, snap.dummy().hits());
        assertEquals("ボス", snap.dummy().profile());
        assertEquals("スキル準備完了", snap.notice());
        assertEquals(CombatStateSnapshot.TargetSnapshot.EMPTY, snap.target());
        assertTrue(snap.peers().isEmpty());
    }

    @Test
    void decodesTargetAndPeersAndCapsBounds() {
        StringBuilder peersJson = new StringBuilder("[");
        for (int i = 0; i < 30; i++) {
            if (i > 0) {
                peersJson.append(',');
            }
            peersJson.append("{\"u\":\"peer-")
                    .append(i)
                    .append("\",\"j\":\"")
                    .append(i % 2 == 0 ? "mage" : "warrior")
                    .append("\",\"m\":\"")
                    .append(i % 2 == 0 ? "COMBAT" : "LIFE")
                    .append("\"}");
        }
        peersJson.append(']');
        String json = """
                {
                  "v": 1,
                  "job": "warrior",
                  "mode": "COMBAT",
                  "target": {
                    "active": true,
                    "name": "古代ドラゴン",
                    "hp": 420.5,
                    "maxHp": 1000.0,
                    "dist": 8.25,
                    "boss": true,
                    "debuffs": ["BURN", "FROST", "SHOCK", "POISON", "MARK", "CURSE", "SLOW", "STUN"]
                  },
                  "peers": %s
                }
                """.formatted(peersJson.toString());

        CombatStateSnapshot snap = CombatProtocolCodec.decodeState(CombatProtocolCodec.encodeStateJson(json));
        assertTrue(snap.target().active());
        assertEquals("古代ドラゴン", snap.target().name());
        assertEquals(420.5, snap.target().hp(), 1e-6);
        assertEquals(1000.0, snap.target().maxHp(), 1e-6);
        assertEquals(8.25, snap.target().dist(), 1e-6);
        assertTrue(snap.target().boss());
        assertEquals(6, snap.target().debuffs().size());
        assertEquals(java.util.List.of("BURN", "FROST", "SHOCK", "POISON", "MARK", "CURSE"), snap.target().debuffs());

        assertEquals(24, snap.peers().size());
        assertEquals("peer-0", snap.peers().get(0).uuid());
        assertEquals("mage", snap.peers().get(0).job());
        assertTrue(snap.peers().get(0).isCombatMode());
        assertEquals("peer-1", snap.peers().get(1).uuid());
        assertEquals("warrior", snap.peers().get(1).job());
        assertFalse(snap.peers().get(1).isCombatMode());

        CombatStateSnapshot.TargetSnapshot sanitized =
                new CombatStateSnapshot.TargetSnapshot(
                        true, null, Double.NaN, -5.0, Double.POSITIVE_INFINITY, false, null);
        assertEquals("", sanitized.name());
        assertEquals(0.0, sanitized.hp(), 1e-6);
        assertEquals(0.0, sanitized.maxHp(), 1e-6);
        assertEquals(0.0, sanitized.dist(), 1e-6);
        assertTrue(sanitized.debuffs().isEmpty());

        CombatStateSnapshot legacy21 =
                new CombatStateSnapshot(
                        1, "hunter", "ハンター", "CROSSBOW", "LIFE", 0, 100, 0, 0L, 0L,
                        0, 0, 0L, 0L, 0L, java.util.List.of(), 0, 0,
                        CombatStateSnapshot.CombatStatsSnapshot.EMPTY,
                        CombatStateSnapshot.DummySnapshot.EMPTY,
                        "");
        assertEquals(CombatStateSnapshot.TargetSnapshot.EMPTY, legacy21.target());
        assertTrue(legacy21.peers().isEmpty());
    }

    @Test
    void rejectsInvalidStateFramingAndMalformedJson() {
        assertThrows(IllegalArgumentException.class, () -> CombatProtocolCodec.decodeState(null));
        assertThrows(IllegalArgumentException.class, () -> CombatProtocolCodec.decodeState(new byte[4]));

        byte[] badMagic = CombatProtocolCodec.encodeStateJson("{}");
        badMagic[0] = 0x00;
        assertThrows(IllegalArgumentException.class, () -> CombatProtocolCodec.decodeState(badMagic));

        byte[] badVersion = ByteBuffer.allocate(12).putInt(CombatProtocolCodec.STATE_MAGIC).putShort((short) 2).putInt(2).put("{}".getBytes(StandardCharsets.UTF_8)).array();
        assertThrows(IllegalArgumentException.class, () -> CombatProtocolCodec.decodeState(badVersion));

        byte[] tooLong = ByteBuffer.allocate(10).putInt(CombatProtocolCodec.STATE_MAGIC).putShort((short) 1).putInt(CombatProtocolCodec.MAX_STATE_JSON_BYTES + 1).array();
        assertThrows(IllegalArgumentException.class, () -> CombatProtocolCodec.decodeState(tooLong));

        byte[] notObject = CombatProtocolCodec.encodeStateJson("[]");
        assertThrows(IllegalArgumentException.class, () -> CombatProtocolCodec.decodeState(notObject));
    }

    @Test
    void encodesAndDecodesInputWireFormat() {
        byte[] encoded = CombatProtocolCodec.encodeInput("SKILL:0");
        ByteBuffer buf = ByteBuffer.wrap(encoded);
        assertEquals(CombatProtocolCodec.INPUT_MAGIC, buf.getInt());
        assertEquals(1, Short.toUnsignedInt(buf.getShort()));
        assertEquals(7, Short.toUnsignedInt(buf.getShort()));
        assertEquals("SKILL:0", CombatProtocolCodec.decodeInput(encoded));
        assertEquals(
                "OPEN:MACRO",
                CombatProtocolCodec.decodeInput(CombatProtocolCodec.encodeInput("OPEN:MACRO")));

        assertThrows(IllegalArgumentException.class, () -> CombatProtocolCodec.encodeInput("  "));
        assertThrows(
                IllegalArgumentException.class,
                () -> CombatProtocolCodec.encodeInput("A".repeat(CombatProtocolCodec.MAX_INPUT_ACTION_BYTES + 1)));
    }
}
