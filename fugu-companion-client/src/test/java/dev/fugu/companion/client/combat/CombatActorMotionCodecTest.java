package dev.fugu.companion.client.combat;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.fugu.companion.client.combat.CombatActorMotionCodec.ActorMotionOp;
import dev.fugu.companion.client.combat.CombatActorMotionCodec.ActorMotionPacket;
import dev.fugu.companion.client.combat.CombatActorMotionCodec.HitFeedback;
import dev.fugu.companion.client.combat.CombatActorMotionCodec.TargetPoint;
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
        assertEquals(2, CombatActorMotionCodec.VERSION_V2);
        assertEquals(6, CombatActorMotionCodec.MAX_TARGETS);
        assertEquals(256, CombatActorMotionCodec.MAX_PACKET_BYTES);
        assertEquals(0.25f, CombatActorMotionCodec.MIN_SPEED);
        assertEquals(3.0f, CombatActorMotionCodec.MAX_SPEED);
        assertEquals(12, CombatActorMotionCodec.MAX_HITSTOP_FRAMES);
        assertArrayEquals(
                new ActorMotionOp[] {
                    ActorMotionOp.PLAY,
                    ActorMotionOp.STOP,
                    ActorMotionOp.HITSTOP,
                    ActorMotionOp.HIT_FEEDBACK
                },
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

        byte[] outOfRangeOp = valid.clone();
        outOfRangeOp[5] = 4;
        assertThrows(IllegalArgumentException.class, () -> CombatActorMotionCodec.decode(outOfRangeOp));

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

        byte[] badVersionV3 = valid.clone();
        badVersionV3[4] = 3;
        assertThrows(IllegalArgumentException.class, () -> CombatActorMotionCodec.decode(badVersionV3));
    }

    @Test
    void roundTripsFca1V2TargetedPlayAndValidatesTargets() {
        UUID actor = UUID.fromString("abcdef01-2345-6789-abcd-ef0123456789");
        List<TargetPoint> targets =
                List.of(
                        new TargetPoint(10.5f, 65.0f, -4.25f),
                        new TargetPoint(13.0f, 65.5f, -2.0f),
                        new TargetPoint(16.25f, 64.0f, 1.75f));
        ActorMotionPacket targeted =
                ActorMotionPacket.playTargeted(actor, "mage_chain_lightning", 1.25f, 3, targets);

        byte[] wire = CombatActorMotionCodec.encode(targeted);
        ByteBuffer buf = ByteBuffer.wrap(wire).order(ByteOrder.BIG_ENDIAN);
        assertEquals(CombatActorMotionCodec.MAGIC, buf.getInt());
        assertEquals(CombatActorMotionCodec.VERSION_V2, buf.get());
        assertEquals((byte) ActorMotionOp.PLAY.ordinal(), buf.get());

        ActorMotionPacket decoded = CombatActorMotionCodec.decode(wire);
        assertEquals(targeted, decoded);
        assertEquals(3, decoded.targets().size());
        assertEquals(10.5f, decoded.targets().get(0).x(), 1e-6f);

        // Empty targets on playTargeted emits compact FCA1 v1
        byte[] emptyTargetsWire =
                CombatActorMotionCodec.encode(
                        ActorMotionPacket.playTargeted(actor, "hunter_rapid", 1.0f, 2, List.of()));
        assertEquals(CombatActorMotionCodec.VERSION, emptyTargetsWire[4]);
        assertEquals(List.of(), CombatActorMotionCodec.decode(emptyTargetsWire).targets());

        // Explicit v2 frame with 0 targets decodes cleanly
        byte[] v2ZeroTargets =
                ByteBuffer.allocate(CombatActorMotionCodec.MIN_FRAME_BYTES + 12 + 1)
                        .order(ByteOrder.BIG_ENDIAN)
                        .putInt(CombatActorMotionCodec.MAGIC)
                        .put(CombatActorMotionCodec.VERSION_V2)
                        .put((byte) ActorMotionOp.PLAY.ordinal())
                        .putLong(actor.getMostSignificantBits())
                        .putLong(actor.getLeastSignificantBits())
                        .putShort((short) 12)
                        .put("hunter_rapid".getBytes(StandardCharsets.UTF_8))
                        .putFloat(1.0f)
                        .putShort((short) 2)
                        .put((byte) 0)
                        .array();
        ActorMotionPacket decodedZero = CombatActorMotionCodec.decode(v2ZeroTargets);
        assertEquals("hunter_rapid", decodedZero.motionId());
        assertEquals(List.of(), decodedZero.targets());

        // Non-finite target coordinates rejected
        assertThrows(IllegalArgumentException.class, () -> new TargetPoint(Float.NaN, 0f, 0f));
        assertThrows(
                IllegalArgumentException.class,
                () -> new TargetPoint(0f, Float.POSITIVE_INFINITY, 0f));
        assertThrows(
                IllegalArgumentException.class,
                () -> new TargetPoint(0f, 0f, Float.NEGATIVE_INFINITY));

        // More than MAX_TARGETS (6) rejected
        List<TargetPoint> seven =
                List.of(
                        new TargetPoint(1, 2, 3),
                        new TargetPoint(2, 2, 3),
                        new TargetPoint(3, 2, 3),
                        new TargetPoint(4, 2, 3),
                        new TargetPoint(5, 2, 3),
                        new TargetPoint(6, 2, 3),
                        new TargetPoint(7, 2, 3));
        assertThrows(
                IllegalArgumentException.class,
                () -> ActorMotionPacket.playTargeted(actor, "mage_chain_lightning", 1f, 0, seven));

        // Truncated v2 & trailing bytes v2 & NaN float on wire rejected
        byte[] truncatedV2 = java.util.Arrays.copyOf(wire, wire.length - 4);
        assertThrows(IllegalArgumentException.class, () -> CombatActorMotionCodec.decode(truncatedV2));
        byte[] trailingV2 = java.util.Arrays.copyOf(wire, wire.length + 1);
        assertThrows(IllegalArgumentException.class, () -> CombatActorMotionCodec.decode(trailingV2));

        byte[] nanWire = wire.clone();
        ByteBuffer.wrap(nanWire)
                .order(ByteOrder.BIG_ENDIAN)
                .putFloat(nanWire.length - 12, Float.NaN);
        assertThrows(IllegalArgumentException.class, () -> CombatActorMotionCodec.decode(nanWire));
    }

    @Test
    void rejectsNonPlayV2FramesWithZeroOrNonZeroTargets() {
        UUID actor = UUID.fromString("abcdef01-2345-6789-abcd-ef0123456789");
        for (ActorMotionOp nonPlay : List.of(ActorMotionOp.STOP, ActorMotionOp.HITSTOP)) {
            byte[] zeroTargetFrame =
                    ByteBuffer.allocate(CombatActorMotionCodec.MIN_FRAME_BYTES + 1)
                            .order(ByteOrder.BIG_ENDIAN)
                            .putInt(CombatActorMotionCodec.MAGIC)
                            .put(CombatActorMotionCodec.VERSION_V2)
                            .put((byte) nonPlay.ordinal())
                            .putLong(actor.getMostSignificantBits())
                            .putLong(actor.getLeastSignificantBits())
                            .putShort((short) 0)
                            .putFloat(1.0f)
                            .putShort((short) 0)
                            .put((byte) 0)
                            .array();
            assertThrows(
                    IllegalArgumentException.class,
                    () -> CombatActorMotionCodec.decode(zeroTargetFrame),
                    nonPlay + " v2 with targetCount=0 must be rejected");

            byte[] oneTargetFrame =
                    ByteBuffer.allocate(
                                    CombatActorMotionCodec.MIN_FRAME_BYTES
                                            + 1
                                            + CombatActorMotionCodec.TARGET_POINT_BYTES)
                            .order(ByteOrder.BIG_ENDIAN)
                            .putInt(CombatActorMotionCodec.MAGIC)
                            .put(CombatActorMotionCodec.VERSION_V2)
                            .put((byte) nonPlay.ordinal())
                            .putLong(actor.getMostSignificantBits())
                            .putLong(actor.getLeastSignificantBits())
                            .putShort((short) 0)
                            .putFloat(1.0f)
                            .putShort((short) 0)
                            .put((byte) 1)
                            .putFloat(1.0f)
                            .putFloat(64.0f)
                            .putFloat(2.0f)
                            .array();
            assertThrows(
                    IllegalArgumentException.class,
                    () -> CombatActorMotionCodec.decode(oneTargetFrame),
                    nonPlay + " v2 with targetCount=1 must be rejected");
        }
    }

    @Test
    void roundTripsFca1V3HitFeedbackExact42BytesAndValidatesMalformed() {
        UUID actor = UUID.fromString("11223344-5566-7788-99aa-bbccddeeff00");
        int flags =
                CombatActorMotionCodec.packFlags(
                        true, true, false, false, "assassin", "shadow");
        ActorMotionPacket packet =
                ActorMotionPacket.hitFeedback(actor, 345.75f, flags, 12.5f, 65.25f, -9.5f);

        byte[] wire = CombatActorMotionCodec.encode(packet);
        assertEquals(42, wire.length);
        assertEquals(CombatActorMotionCodec.HIT_FEEDBACK_FRAME_BYTES, wire.length);

        ByteBuffer buf = ByteBuffer.wrap(wire).order(ByteOrder.BIG_ENDIAN);
        assertEquals(CombatActorMotionCodec.MAGIC, buf.getInt());
        assertEquals(CombatActorMotionCodec.VERSION_V3, buf.get());
        assertEquals((byte) ActorMotionOp.HIT_FEEDBACK.ordinal(), buf.get());
        assertEquals(actor.getMostSignificantBits(), buf.getLong());
        assertEquals(actor.getLeastSignificantBits(), buf.getLong());
        assertEquals(0, Short.toUnsignedInt(buf.getShort()));
        assertEquals(345.75f, buf.getFloat(), 1e-6f);
        assertEquals(flags, Short.toUnsignedInt(buf.getShort()));
        assertEquals(12.5f, buf.getFloat(), 1e-6f);
        assertEquals(65.25f, buf.getFloat(), 1e-6f);
        assertEquals(-9.5f, buf.getFloat(), 1e-6f);
        assertEquals(0, buf.remaining());

        ActorMotionPacket decoded = CombatActorMotionCodec.decode(wire);
        assertEquals(packet, decoded);
        HitFeedback fb = decoded.hitFeedback();
        assertTrue(fb.isCrit());
        assertTrue(fb.isBackstab());
        assertFalse(fb.isReaction());
        assertFalse(fb.isHeal());
        assertEquals(2, fb.jobOrdinal());
        assertEquals("assassin", fb.jobId());
        assertEquals(6, fb.elementOrdinal());
        assertEquals("shadow", fb.elementId());

        // Verify all job and element ordinals pack/unpack cleanly
        String[] jobs = {"none", "warrior", "assassin", "hunter", "mage", "priest", "necromancer"};
        String[] elems = {"none", "fire", "ice", "lightning", "poison", "holy", "shadow", "wind"};
        for (int j = 0; j < jobs.length; j++) {
            for (int e = 0; e < elems.length; e++) {
                int packed = CombatActorMotionCodec.packFlags(false, false, true, true, jobs[j], elems[e]);
                HitFeedback item = new HitFeedback(10f, packed, 0f, 64f, 0f);
                assertFalse(item.isCrit());
                assertFalse(item.isBackstab());
                assertTrue(item.isReaction());
                assertTrue(item.isHeal());
                assertEquals(j, item.jobOrdinal());
                assertEquals(jobs[j], item.jobId());
                assertEquals(e, item.elementOrdinal());
                assertEquals(elems[e], item.elementId());
            }
        }

        // Damage clamping
        assertEquals(0.0f, new HitFeedback(-50f, 0, 0f, 0f, 0f).damage(), 1e-6f);
        assertEquals(999_999.0f, new HitFeedback(2_000_000f, 0, 0f, 0f, 0f).damage(), 1e-6f);
        assertEquals(0.0f, new HitFeedback(Float.NaN, 0, 0f, 0f, 0f).damage(), 1e-6f);

        // Malformed v3 rejections
        byte[] truncated = java.util.Arrays.copyOf(wire, 41);
        assertThrows(IllegalArgumentException.class, () -> CombatActorMotionCodec.decode(truncated));

        byte[] oversized = java.util.Arrays.copyOf(wire, 43);
        assertThrows(IllegalArgumentException.class, () -> CombatActorMotionCodec.decode(oversized));

        byte[] wrongOp = wire.clone();
        wrongOp[5] = (byte) ActorMotionOp.PLAY.ordinal();
        assertThrows(IllegalArgumentException.class, () -> CombatActorMotionCodec.decode(wrongOp));

        byte[] nonZeroMotionLen = wire.clone();
        ByteBuffer.wrap(nonZeroMotionLen).order(ByteOrder.BIG_ENDIAN).putShort(22, (short) 4);
        assertThrows(IllegalArgumentException.class, () -> CombatActorMotionCodec.decode(nonZeroMotionLen));

        byte[] nanDamage = wire.clone();
        ByteBuffer.wrap(nanDamage).order(ByteOrder.BIG_ENDIAN).putFloat(24, Float.NaN);
        assertThrows(IllegalArgumentException.class, () -> CombatActorMotionCodec.decode(nanDamage));

        byte[] infX = wire.clone();
        ByteBuffer.wrap(infX).order(ByteOrder.BIG_ENDIAN).putFloat(30, Float.POSITIVE_INFINITY);
        assertThrows(IllegalArgumentException.class, () -> CombatActorMotionCodec.decode(infX));
    }
}
