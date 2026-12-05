package dev.fugu.companion.client.combat;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import dev.fugu.companion.client.combat.CombatActorMotionCodec.ActorMotionOp;
import dev.fugu.companion.client.combat.CombatActorMotionCodec.ActorMotionPacket;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;

final class CombatActorMotionCodecTest {
    @Test
    void wireHeaderAndExactLayoutMatchFca1V1() {
        assertEquals("fugu:combat_actor_motion_s2c", CombatActorMotionCodec.CHANNEL_ACTOR_MOTION_S2C);
        assertEquals(0x46434131, CombatActorMotionCodec.MAGIC);
        assertEquals(1, CombatActorMotionCodec.VERSION);
        assertEquals(256, CombatActorMotionCodec.MAX_PACKET_BYTES);
        assertEquals(0.25f, CombatActorMotionCodec.MIN_SPEED);
        assertEquals(3.0f, CombatActorMotionCodec.MAX_SPEED);
        assertEquals(12, CombatActorMotionCodec.MAX_HITSTOP_FRAMES);
        assertArrayEquals(
                new ActorMotionOp[] {ActorMotionOp.PLAY, ActorMotionOp.STOP, ActorMotionOp.HITSTOP},
                ActorMotionOp.values());

        UUID actorId = UUID.fromString("12345678-9abc-def0-1122-334455667788");
        byte[] encoded =
                CombatActorMotionCodec.encode(
                        ActorMotionPacket.play(actorId, "hunter_ult_evolved", 1.5f, 5));

        ByteBuffer buf = ByteBuffer.wrap(encoded).order(ByteOrder.BIG_ENDIAN);
        assertEquals((byte) 'F', buf.get());
        assertEquals((byte) 'C', buf.get());
        assertEquals((byte) 'A', buf.get());
        assertEquals((byte) '1', buf.get());
        assertEquals((byte) 1, buf.get());
        assertEquals((byte) ActorMotionOp.PLAY.ordinal(), buf.get());
        assertEquals(actorId.getMostSignificantBits(), buf.getLong());
        assertEquals(actorId.getLeastSignificantBits(), buf.getLong());
        int idLen = Short.toUnsignedInt(buf.getShort());
        byte[] idBytes = new byte[idLen];
        buf.get(idBytes);
        assertEquals("hunter_ult_evolved", new String(idBytes, StandardCharsets.UTF_8));
        assertEquals(1.5f, buf.getFloat());
        assertEquals(5, Short.toUnsignedInt(buf.getShort()));
        assertEquals(0, buf.remaining());
    }

    @Test
    void roundTripsAllOpsAndClampsSpeedAndHitstop() {
        UUID actorA = UUID.randomUUID();
        UUID actorB = UUID.randomUUID();
        UUID actorC = UUID.randomUUID();

        List<ActorMotionPacket> packets =
                List.of(
                        ActorMotionPacket.play(actorA, "hunter_basic_1", 1.25f, 3),
                        ActorMotionPacket.stop(actorB),
                        ActorMotionPacket.hitstop(actorC, 8));

        for (ActorMotionPacket packet : packets) {
            byte[] wire = CombatActorMotionCodec.encode(packet);
            assertEquals(packet, CombatActorMotionCodec.decode(wire));
        }

        ActorMotionPacket clampedHigh = ActorMotionPacket.play(actorA, "hunter_ult", 9.0f, 99);
        assertEquals(3.0f, clampedHigh.speed());
        assertEquals(12, clampedHigh.hitstopFrames());

        ActorMotionPacket clampedLow = ActorMotionPacket.play(actorA, "hunter_ult", 0.01f, -5);
        assertEquals(0.25f, clampedLow.speed());
        assertEquals(0, clampedLow.hitstopFrames());

        ActorMotionPacket nanSpeed = ActorMotionPacket.play(actorA, "hunter_ult", Float.NaN, 2);
        assertEquals(1.0f, nanSpeed.speed());
    }

    @Test
    void rejectsMalformedInvalidUtf8TrailingAndBadHeaders() {
        UUID actor = UUID.randomUUID();
        byte[] valid = CombatActorMotionCodec.encode(ActorMotionPacket.stop(actor));

        assertThrows(IllegalArgumentException.class, () -> CombatActorMotionCodec.decode(null));
        assertThrows(IllegalArgumentException.class, () -> CombatActorMotionCodec.decode(new byte[29]));
        assertThrows(
                IllegalArgumentException.class,
                () -> CombatActorMotionCodec.decode(new byte[CombatActorMotionCodec.MAX_PACKET_BYTES + 1]));

        byte[] badMagic = valid.clone();
        badMagic[0] = 'X';
        assertThrows(IllegalArgumentException.class, () -> CombatActorMotionCodec.decode(badMagic));

        byte[] badVersion = valid.clone();
        badVersion[4] = 2;
        assertThrows(IllegalArgumentException.class, () -> CombatActorMotionCodec.decode(badVersion));

        byte[] badOp = valid.clone();
        badOp[5] = 3;
        assertThrows(IllegalArgumentException.class, () -> CombatActorMotionCodec.decode(badOp));

        byte[] trailing = new byte[valid.length + 1];
        System.arraycopy(valid, 0, trailing, 0, valid.length);
        assertThrows(IllegalArgumentException.class, () -> CombatActorMotionCodec.decode(trailing));

        // Invalid UTF-8 byte sequence (0xFF, 0xFE) in motionId
        byte[] badUtf8 =
                ByteBuffer.allocate(CombatActorMotionCodec.MIN_FRAME_BYTES + 2)
                        .order(ByteOrder.BIG_ENDIAN)
                        .putInt(CombatActorMotionCodec.MAGIC)
                        .put((byte) 1)
                        .put((byte) ActorMotionOp.PLAY.ordinal())
                        .putLong(actor.getMostSignificantBits())
                        .putLong(actor.getLeastSignificantBits())
                        .putShort((short) 2)
                        .put((byte) 0xFF)
                        .put((byte) 0xFE)
                        .putFloat(1.0f)
                        .putShort((short) 0)
                        .array();
        assertThrows(IllegalArgumentException.class, () -> CombatActorMotionCodec.decode(badUtf8));

        assertThrows(
                IllegalArgumentException.class,
                () -> ActorMotionPacket.play(actor, "", 1.0f, 0));
        assertThrows(
                IllegalArgumentException.class,
                () -> ActorMotionPacket.play(actor, "../escape", 1.0f, 0));
        assertThrows(
                IllegalArgumentException.class,
                () -> ActorMotionPacket.play(actor, "InvalidCaps", 1.0f, 0));
    }
}
