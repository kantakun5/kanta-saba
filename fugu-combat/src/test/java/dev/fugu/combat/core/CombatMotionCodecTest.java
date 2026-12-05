package dev.fugu.combat.core;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.fugu.combat.core.CombatMotionCodec.MotionCommand;
import dev.fugu.combat.core.CombatMotionCodec.MotionOp;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;
import java.util.List;
import org.junit.jupiter.api.Test;

final class CombatMotionCodecTest {
    @Test
    void wireHeaderMatchesFcm1V1AndExactOpOrdinals() {
        assertEquals("fugu:combat_motion_s2c", CombatMotionCodec.CHANNEL_MOTION_S2C);
        assertArrayEquals(
                new MotionOp[] {
                    MotionOp.STUDIO_ON,
                    MotionOp.STUDIO_OFF,
                    MotionOp.PLAY,
                    MotionOp.STOP,
                    MotionOp.PAUSE,
                    MotionOp.FRAME,
                    MotionOp.SPEED,
                    MotionOp.RELOAD,
                    MotionOp.CAPTURE
                },
                MotionOp.values());

        byte[] encoded = CombatMotionCodec.encode(MotionCommand.play("hunter_basic_1", 0.5f));
        assertEquals((byte) 'F', encoded[0]);
        assertEquals((byte) 'C', encoded[1]);
        assertEquals((byte) 'M', encoded[2]);
        assertEquals((byte) '1', encoded[3]);
        assertEquals((byte) 1, encoded[4]);
        assertEquals((byte) MotionOp.PLAY.ordinal(), encoded[5]);
    }

    @Test
    void roundTripsAllNineMotionOps() {
        List<MotionCommand> commands =
                List.of(
                        MotionCommand.studioOn(),
                        MotionCommand.studioOff(),
                        MotionCommand.play("hunter_basic_1", 0.25f),
                        MotionCommand.stop(),
                        MotionCommand.pause(),
                        MotionCommand.frame(42),
                        MotionCommand.speed(2.5f),
                        MotionCommand.reload(),
                        MotionCommand.capture("hunter_ult", "cutin_peak"));

        for (MotionCommand command : commands) {
            byte[] bytes = CombatMotionCodec.encode(command);
            MotionCommand decoded = CombatMotionCodec.decode(bytes);
            assertEquals(command, decoded);
        }
    }

    @Test
    void clampsSpeedAndFrameOnBothEncodeAndRawDecode() {
        MotionCommand clamped =
                new MotionCommand(MotionOp.FRAME, "hunter_heavy", 9.5f, 99_999, "ok");
        assertEquals(4.0f, clamped.speed());
        assertEquals(10_000, clamped.frame());

        MotionCommand low = new MotionCommand(MotionOp.SPEED, "", 0.001f, -50, "");
        assertEquals(0.05f, low.speed());
        assertEquals(0, low.frame());

        MotionCommand nonFinite = new MotionCommand(MotionOp.SPEED, "", Float.NaN, 0, "");
        assertEquals(1.0f, nonFinite.speed());

        // Raw wire bytes with out-of-range speed and frame should clamp safely on decode.
        byte[] raw = ByteBuffer.allocate(18).order(ByteOrder.BIG_ENDIAN)
                .putInt(CombatMotionCodec.MAGIC)
                .put((byte) 1)
                .put((byte) MotionOp.FRAME.ordinal())
                .putShort((short) 0)
                .putFloat(100.0f)
                .putInt(-123)
                .putShort((short) 0)
                .array();
        MotionCommand decoded = CombatMotionCodec.decode(raw);
        assertEquals(4.0f, decoded.speed());
        assertEquals(0, decoded.frame());
    }

    @Test
    void rejectsBadMagicVersionOpOversizedAndBadIds() {
        assertTrue(CombatMotionCodec.isValidMotionId("hunter_basic_1"));
        assertTrue(CombatMotionCodec.isValidMotionId("custom-clip_09"));
        assertFalse(CombatMotionCodec.isValidMotionId(null));
        assertFalse(CombatMotionCodec.isValidMotionId(""));
        assertFalse(CombatMotionCodec.isValidMotionId("../escape"));
        assertFalse(CombatMotionCodec.isValidMotionId("Uppercase"));
        assertFalse(CombatMotionCodec.isValidMotionId("a".repeat(49)));

        assertThrows(
                IllegalArgumentException.class,
                () -> CombatMotionCodec.encode(MotionCommand.play("../bad", 1.0f)));
        assertThrows(
                IllegalArgumentException.class,
                () -> CombatMotionCodec.encode(MotionCommand.capture("", "tag")));
        assertThrows(
                IllegalArgumentException.class,
                () -> CombatMotionCodec.encode(new MotionCommand(MotionOp.RELOAD, "BAD", 1.0f, 0, "")));
        assertThrows(
                IllegalArgumentException.class,
                () ->
                        CombatMotionCodec.encode(
                                new MotionCommand(MotionOp.CAPTURE, "hunter_ult", 1.0f, 0, "t".repeat(65))));

        byte[] valid = CombatMotionCodec.encode(MotionCommand.reload());
        byte[] badMagic = valid.clone();
        badMagic[0] = 'X';
        assertThrows(IllegalArgumentException.class, () -> CombatMotionCodec.decode(badMagic));

        byte[] badVersion = valid.clone();
        badVersion[4] = 2;
        assertThrows(IllegalArgumentException.class, () -> CombatMotionCodec.decode(badVersion));

        byte[] badOp = valid.clone();
        badOp[5] = 99;
        assertThrows(IllegalArgumentException.class, () -> CombatMotionCodec.decode(badOp));

        byte[] trailing = new byte[valid.length + 1];
        System.arraycopy(valid, 0, trailing, 0, valid.length);
        assertThrows(IllegalArgumentException.class, () -> CombatMotionCodec.decode(trailing));

        byte[] truncated = new byte[valid.length - 1];
        System.arraycopy(valid, 0, truncated, 0, truncated.length);
        assertThrows(IllegalArgumentException.class, () -> CombatMotionCodec.decode(truncated));

        byte[] oversized = new byte[CombatMotionCodec.MAX_PACKET_BYTES + 1];
        assertThrows(IllegalArgumentException.class, () -> CombatMotionCodec.decode(oversized));

        // Bad motionId injected directly into raw bytes for PLAY.
        byte[] badIdBytes = "../evil".getBytes(StandardCharsets.UTF_8);
        byte[] rawBadId = ByteBuffer.allocate(18 + badIdBytes.length).order(ByteOrder.BIG_ENDIAN)
                .putInt(CombatMotionCodec.MAGIC)
                .put((byte) 1)
                .put((byte) MotionOp.PLAY.ordinal())
                .putShort((short) badIdBytes.length)
                .put(badIdBytes)
                .putFloat(1.0f)
                .putInt(0)
                .putShort((short) 0)
                .array();
        assertThrows(IllegalArgumentException.class, () -> CombatMotionCodec.decode(rawBadId));
    }
}
