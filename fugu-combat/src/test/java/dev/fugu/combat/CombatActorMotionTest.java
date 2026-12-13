package dev.fugu.combat;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.fugu.combat.core.CombatActorMotionCodec;
import dev.fugu.combat.core.CombatActorMotionCodec.ActorMotionOp;
import dev.fugu.combat.core.CombatActorMotionCodec.ActorMotionPacket;
import dev.fugu.combat.core.CombatMotionCodec;
import dev.fugu.combat.core.HunterSkills;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;
import java.util.HexFormat;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import org.junit.jupiter.api.Test;

final class CombatActorMotionTest {
    private static final UUID SAMPLE_ACTOR =
            UUID.fromString("01020304-0506-0708-090a-0b0c0d0e0f10");

    @Test
    void wireHeaderAndGoldenHexVectorMatchFca1V1() {
        assertEquals("fugu:combat_actor_motion_s2c", CombatActorMotionCodec.CHANNEL_ACTOR_MOTION_S2C);
        assertEquals(0x46434131, CombatActorMotionCodec.MAGIC);
        assertEquals((byte) 1, CombatActorMotionCodec.VERSION);
        assertEquals(256, CombatActorMotionCodec.MAX_PACKET_BYTES);
        assertEquals(30, CombatActorMotionCodec.MIN_FRAME_BYTES);
        assertArrayEquals(
                new ActorMotionOp[] {
                    ActorMotionOp.PLAY,
                    ActorMotionOp.STOP,
                    ActorMotionOp.HITSTOP,
                    ActorMotionOp.HIT_FEEDBACK
                },
                ActorMotionOp.values());

        ActorMotionPacket packet = CombatActorMotionCodec.play(SAMPLE_ACTOR, "hunter_ult", 1.25f, 5);
        byte[] encoded = CombatActorMotionCodec.encode(packet);

        String expectedHex =
                "46434131" // FCA1
                        + "01" // version 1
                        + "00" // PLAY
                        + "0102030405060708" // uuidMSB
                        + "090a0b0c0d0e0f10" // uuidLSB
                        + "000a" // utf8Len = 10
                        + "68756e7465725f756c74" // "hunter_ult"
                        + "3fa00000" // speed = 1.25f
                        + "0005"; // hitstopFrames = 5
        assertEquals(expectedHex, HexFormat.of().formatHex(encoded));

        ActorMotionPacket decoded =
                CombatActorMotionCodec.decode(HexFormat.of().parseHex(expectedHex));
        assertEquals(packet, decoded);
    }

    @Test
    void roundTripsAllActorMotionOps() {
        List<ActorMotionPacket> packets =
                List.of(
                        CombatActorMotionCodec.play(SAMPLE_ACTOR, "hunter_basic_1", 1.0f, 3),
                        CombatActorMotionCodec.play(SAMPLE_ACTOR, "a".repeat(48), 2.75f, 12),
                        CombatActorMotionCodec.stop(SAMPLE_ACTOR),
                        CombatActorMotionCodec.hitstop(SAMPLE_ACTOR, 4));

        for (ActorMotionPacket packet : packets) {
            byte[] encoded = CombatActorMotionCodec.encode(packet);
            assertEquals(packet, CombatActorMotionCodec.decode(encoded));
        }
    }

    @Test
    void clampsSpeedAndHitstopOnConstructionEncodeAndRawDecode() {
        ActorMotionPacket high =
                new ActorMotionPacket(ActorMotionOp.PLAY, SAMPLE_ACTOR, "hunter_heavy", 9.5f, 42);
        assertEquals(3.0f, high.speed());
        assertEquals(12, high.hitstopFrames());

        ActorMotionPacket low =
                new ActorMotionPacket(ActorMotionOp.HITSTOP, SAMPLE_ACTOR, "", 0.05f, -7);
        assertEquals(0.25f, low.speed());
        assertEquals(0, low.hitstopFrames());

        assertEquals(
                1.0f,
                new ActorMotionPacket(ActorMotionOp.STOP, SAMPLE_ACTOR, "", Float.NaN, 0).speed());
        assertEquals(
                1.0f,
                new ActorMotionPacket(
                                ActorMotionOp.STOP, SAMPLE_ACTOR, "", Float.POSITIVE_INFINITY, 0)
                        .speed());
        assertEquals(
                1.0f,
                new ActorMotionPacket(
                                ActorMotionOp.STOP, SAMPLE_ACTOR, "", Float.NEGATIVE_INFINITY, 0)
                        .speed());

        byte[] rawOutOfRange =
                ByteBuffer.allocate(CombatActorMotionCodec.MIN_FRAME_BYTES)
                        .order(ByteOrder.BIG_ENDIAN)
                        .putInt(CombatActorMotionCodec.MAGIC)
                        .put((byte) 1)
                        .put((byte) ActorMotionOp.HITSTOP.ordinal())
                        .putLong(SAMPLE_ACTOR.getMostSignificantBits())
                        .putLong(SAMPLE_ACTOR.getLeastSignificantBits())
                        .putShort((short) 0)
                        .putFloat(100.0f)
                        .putShort((short) 65_535)
                        .array();
        ActorMotionPacket decoded = CombatActorMotionCodec.decode(rawOutOfRange);
        assertEquals(3.0f, decoded.speed());
        assertEquals(12, decoded.hitstopFrames());

        byte[] rawNan =
                ByteBuffer.allocate(CombatActorMotionCodec.MIN_FRAME_BYTES)
                        .order(ByteOrder.BIG_ENDIAN)
                        .putInt(CombatActorMotionCodec.MAGIC)
                        .put((byte) 1)
                        .put((byte) ActorMotionOp.STOP.ordinal())
                        .putLong(SAMPLE_ACTOR.getMostSignificantBits())
                        .putLong(SAMPLE_ACTOR.getLeastSignificantBits())
                        .putShort((short) 0)
                        .putFloat(Float.NaN)
                        .putShort((short) 0)
                        .array();
        ActorMotionPacket decodedNan = CombatActorMotionCodec.decode(rawNan);
        assertEquals(1.0f, decodedNan.speed());
        assertEquals(0, decodedNan.hitstopFrames());
    }

    @Test
    void rejectsInvalidInputsMalformedUtf8AndTrailingBytes() {
        assertThrows(IllegalArgumentException.class, () -> CombatActorMotionCodec.encode(null));
        assertThrows(
                NullPointerException.class,
                () -> CombatActorMotionCodec.play(null, "hunter_basic_1", 1.0f, 0));
        assertThrows(
                NullPointerException.class,
                () -> new ActorMotionPacket(null, SAMPLE_ACTOR, "", 1.0f, 0));
        assertThrows(
                IllegalArgumentException.class,
                () -> CombatActorMotionCodec.play(SAMPLE_ACTOR, "", 1.0f, 0));
        assertThrows(
                IllegalArgumentException.class,
                () -> CombatActorMotionCodec.play(SAMPLE_ACTOR, null, 1.0f, 0));
        assertThrows(
                IllegalArgumentException.class,
                () -> CombatActorMotionCodec.play(SAMPLE_ACTOR, "../escape", 1.0f, 0));
        assertThrows(
                IllegalArgumentException.class,
                () -> CombatActorMotionCodec.play(SAMPLE_ACTOR, "Uppercase", 1.0f, 0));
        assertThrows(
                IllegalArgumentException.class,
                () -> CombatActorMotionCodec.play(SAMPLE_ACTOR, "a".repeat(49), 1.0f, 0));
        assertThrows(
                IllegalArgumentException.class,
                () -> new ActorMotionPacket(ActorMotionOp.STOP, SAMPLE_ACTOR, "BAD", 1.0f, 0));
        assertThrows(
                IllegalArgumentException.class,
                () -> new ActorMotionPacket(ActorMotionOp.HITSTOP, SAMPLE_ACTOR, "../x", 1.0f, 2));

        assertThrows(IllegalArgumentException.class, () -> CombatActorMotionCodec.decode(null));
        assertThrows(
                IllegalArgumentException.class,
                () -> CombatActorMotionCodec.decode(new byte[CombatActorMotionCodec.MIN_FRAME_BYTES - 1]));
        assertThrows(
                IllegalArgumentException.class,
                () -> CombatActorMotionCodec.decode(new byte[CombatActorMotionCodec.MAX_PACKET_BYTES + 1]));

        byte[] valid = CombatActorMotionCodec.encode(CombatActorMotionCodec.stop(SAMPLE_ACTOR));

        byte[] badMagic = valid.clone();
        badMagic[0] = 'X';
        assertThrows(IllegalArgumentException.class, () -> CombatActorMotionCodec.decode(badMagic));

        byte[] badVersion = valid.clone();
        badVersion[4] = 2;
        assertThrows(IllegalArgumentException.class, () -> CombatActorMotionCodec.decode(badVersion));

        byte[] badOp = valid.clone();
        badOp[5] = 9;
        assertThrows(IllegalArgumentException.class, () -> CombatActorMotionCodec.decode(badOp));

        byte[] trailing = new byte[valid.length + 1];
        System.arraycopy(valid, 0, trailing, 0, valid.length);
        assertThrows(IllegalArgumentException.class, () -> CombatActorMotionCodec.decode(trailing));

        byte[] truncated = new byte[valid.length - 1];
        System.arraycopy(valid, 0, truncated, 0, truncated.length);
        assertThrows(IllegalArgumentException.class, () -> CombatActorMotionCodec.decode(truncated));

        byte[] badUtf8 =
                ByteBuffer.allocate(CombatActorMotionCodec.MIN_FRAME_BYTES + 2)
                        .order(ByteOrder.BIG_ENDIAN)
                        .putInt(CombatActorMotionCodec.MAGIC)
                        .put((byte) 1)
                        .put((byte) ActorMotionOp.PLAY.ordinal())
                        .putLong(SAMPLE_ACTOR.getMostSignificantBits())
                        .putLong(SAMPLE_ACTOR.getLeastSignificantBits())
                        .putShort((short) 2)
                        .put((byte) 0xFF)
                        .put((byte) 0xFE)
                        .putFloat(1.0f)
                        .putShort((short) 0)
                        .array();
        assertThrows(IllegalArgumentException.class, () -> CombatActorMotionCodec.decode(badUtf8));

        byte[] badIdBytes = "../evil".getBytes(StandardCharsets.UTF_8);
        byte[] rawBadId =
                ByteBuffer.allocate(CombatActorMotionCodec.MIN_FRAME_BYTES + badIdBytes.length)
                        .order(ByteOrder.BIG_ENDIAN)
                        .putInt(CombatActorMotionCodec.MAGIC)
                        .put((byte) 1)
                        .put((byte) ActorMotionOp.PLAY.ordinal())
                        .putLong(SAMPLE_ACTOR.getMostSignificantBits())
                        .putLong(SAMPLE_ACTOR.getLeastSignificantBits())
                        .putShort((short) badIdBytes.length)
                        .put(badIdBytes)
                        .putFloat(1.0f)
                        .putShort((short) 0)
                        .array();
        assertThrows(IllegalArgumentException.class, () -> CombatActorMotionCodec.decode(rawBadId));
    }

    @Test
    void mapsSwordCombosSkillsAndCastSpeed() {
        assertEquals("hunter_basic_1", CombatMotionBroadcaster.motionIdForSwordCombo(0));
        assertEquals("hunter_basic_2", CombatMotionBroadcaster.motionIdForSwordCombo(1));
        assertEquals("hunter_basic_3", CombatMotionBroadcaster.motionIdForSwordCombo(2));
        assertEquals("hunter_basic_1", CombatMotionBroadcaster.motionIdForSwordCombo(-1));
        assertEquals("hunter_basic_1", CombatMotionBroadcaster.motionIdForSwordCombo(99));

        assertEquals(
                "hunter_ult_evolved",
                CombatMotionBroadcaster.motionIdForSkill(HunterSkills.ULT, true));
        assertEquals(
                "hunter_ult", CombatMotionBroadcaster.motionIdForSkill(HunterSkills.ULT, false));
        assertEquals(
                "hunter_rapid", CombatMotionBroadcaster.motionIdForSkill(HunterSkills.RAPID, true));
        assertEquals(
                "hunter_blast",
                CombatMotionBroadcaster.motionIdForSkill(HunterSkills.BLAST, false));

        assertEquals(1.0f, CombatMotionBroadcaster.speedForCastSpeed(-10), 0.0001f);
        assertEquals(1.0f, CombatMotionBroadcaster.speedForCastSpeed(0), 0.0001f);
        assertEquals(1.2f, CombatMotionBroadcaster.speedForCastSpeed(25), 0.0001f);
        assertEquals(1.4f, CombatMotionBroadcaster.speedForCastSpeed(50), 0.0001f);
        assertEquals(1.4f, CombatMotionBroadcaster.speedForCastSpeed(99), 0.0001f);
    }

    @Test
    void evaluatesBroadcastRadius48Blocks() {
        assertEquals(48.0, CombatMotionBroadcaster.BROADCAST_RADIUS, 0.0001);
        assertEquals(2304.0, CombatMotionBroadcaster.BROADCAST_RADIUS_SQUARED, 0.0001);

        assertTrue(CombatMotionBroadcaster.withinBroadcastRange(0.0, 0.0, 0.0));
        assertTrue(CombatMotionBroadcaster.withinBroadcastRange(48.0, 0.0, 0.0));
        assertTrue(CombatMotionBroadcaster.withinBroadcastRange(0.0, 48.0, 0.0));
        assertTrue(CombatMotionBroadcaster.withinBroadcastRange(27.0, 27.0, 27.0));
        assertFalse(CombatMotionBroadcaster.withinBroadcastRange(28.0, 28.0, 28.0));
        assertFalse(CombatMotionBroadcaster.withinBroadcastRange(48.01, 0.0, 0.0));
        assertFalse(CombatMotionBroadcaster.withinBroadcastRange(Double.NaN, 0.0, 0.0));
        assertFalse(CombatMotionBroadcaster.withinBroadcastRange(0.0, Double.POSITIVE_INFINITY, 0.0));
    }

    @Test
    void studioCanonicalClipsContainsAll18HunterMotions() {
        List<String> expectedHunter =
                List.of(
                        "hunter_basic_1",
                        "hunter_basic_2",
                        "hunter_basic_3",
                        "hunter_heavy",
                        "hunter_heavy_combo",
                        "hunter_dodge",
                        "hunter_just_dodge",
                        "hunter_dash_attack",
                        "hunter_plunge",
                        "hunter_rapid",
                        "hunter_trap",
                        "hunter_mark",
                        "hunter_backstep",
                        "hunter_rain",
                        "hunter_net",
                        "hunter_blast",
                        "hunter_ult",
                        "hunter_ult_evolved");
        List<String> actual = CombatStudioService.canonicalClips();
        assertEquals(108, actual.size());
        assertEquals(expectedHunter, actual.subList(0, 18));
        assertEquals(108, Set.copyOf(actual).size());
        for (String id : actual) {
            assertTrue(CombatMotionCodec.isValidMotionId(id));
        }
    }
}
