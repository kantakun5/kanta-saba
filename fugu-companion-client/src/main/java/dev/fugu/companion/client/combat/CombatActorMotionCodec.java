package dev.fugu.companion.client.combat;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.CharBuffer;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.CodingErrorAction;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Objects;
import java.util.UUID;

/**
 * Binary wire codec for the independent {@code fugu:combat_actor_motion_s2c} ({@code FCA1} v1/v2)
 * multiplayer combat motion synchronization channel.
 *
 * <p>Big-endian v1 layout: {@code 4B magic (FCA1) + 1B version (1) + 1B op + 8B uuidMSB +
 * 8B uuidLSB + 2B uint16 len + motionId UTF-8 + 4B float speed + 2B uint16 hitstopFrames}.
 *
 * <p>Big-endian v2 layout (emitted when {@code op == PLAY} and {@code !targets.isEmpty()}):
 * same header with {@code version = 2}, followed by {@code 1B targetCount (0..6) +
 * targetCount * 12B (float x, float y, float z)}.
 */
public final class CombatActorMotionCodec {
    public static final String CHANNEL_ACTOR_MOTION_S2C = "fugu:combat_actor_motion_s2c";

    public static final int MAGIC = 0x46434131; // FCA1
    public static final byte VERSION = 1;
    public static final byte VERSION_V2 = 2;
    public static final int MAX_TARGETS = 6;
    public static final int TARGET_POINT_BYTES = 12;
    public static final int MAX_PACKET_BYTES = 256;
    public static final int MAX_MOTION_ID_CHARS = 48;
    public static final int MAX_MOTION_ID_UTF8_BYTES = MAX_MOTION_ID_CHARS * 4;
    public static final int MIN_FRAME_BYTES = 4 + 1 + 1 + 8 + 8 + 2 + 4 + 2;

    public static final float MIN_SPEED = 0.25f;
    public static final float MAX_SPEED = 3.0f;
    public static final int MIN_HITSTOP_FRAMES = 0;
    public static final int MAX_HITSTOP_FRAMES = 12;

    private CombatActorMotionCodec() {}

    /** Operation opcodes in exact wire ordinal order. */
    public enum ActorMotionOp {
        PLAY,
        STOP,
        HITSTOP
    }

    /** Finite world-space target/chain coordinate carried in {@code FCA1} v2 frames. */
    public record TargetPoint(float x, float y, float z) {
        public TargetPoint {
            if (!Float.isFinite(x) || !Float.isFinite(y) || !Float.isFinite(z)) {
                throw new IllegalArgumentException(
                        "TargetPoint coordinates must be finite: ("
                                + x
                                + ", "
                                + y
                                + ", "
                                + z
                                + ")");
            }
        }
    }

    public record ActorMotionPacket(
            ActorMotionOp op,
            UUID actorId,
            String motionId,
            float speed,
            int hitstopFrames,
            List<TargetPoint> targets) {
        public ActorMotionPacket {
            Objects.requireNonNull(op, "op");
            Objects.requireNonNull(actorId, "actorId");
            motionId = motionId == null ? "" : motionId;
            validateMotionId(op, motionId);
            speed = clampSpeed(speed);
            hitstopFrames = clampHitstopFrames(hitstopFrames);
            if (targets == null || targets.isEmpty()) {
                targets = List.of();
            } else {
                if (targets.size() > MAX_TARGETS) {
                    throw new IllegalArgumentException(
                            "Too many target points (max " + MAX_TARGETS + "): " + targets.size());
                }
                for (TargetPoint tp : targets) {
                    if (tp == null) {
                        throw new IllegalArgumentException("TargetPoint must not be null");
                    }
                }
                targets = List.copyOf(targets);
            }
        }

        public ActorMotionPacket(
                ActorMotionOp op,
                UUID actorId,
                String motionId,
                float speed,
                int hitstopFrames) {
            this(op, actorId, motionId, speed, hitstopFrames, List.of());
        }

        public static ActorMotionPacket play(
                UUID actorId, String motionId, float speed, int hitstopFrames) {
            return new ActorMotionPacket(
                    ActorMotionOp.PLAY, actorId, motionId, speed, hitstopFrames, List.of());
        }

        public static ActorMotionPacket playTargeted(
                UUID actorId,
                String motionId,
                float speed,
                int hitstopFrames,
                List<TargetPoint> targets) {
            return new ActorMotionPacket(
                    ActorMotionOp.PLAY, actorId, motionId, speed, hitstopFrames, targets);
        }

        public static ActorMotionPacket stop(UUID actorId) {
            return new ActorMotionPacket(ActorMotionOp.STOP, actorId, "", 1.0f, 0, List.of());
        }

        public static ActorMotionPacket hitstop(UUID actorId, int hitstopFrames) {
            return new ActorMotionPacket(
                    ActorMotionOp.HITSTOP, actorId, "", 1.0f, hitstopFrames, List.of());
        }
    }

    public static float clampSpeed(float speed) {
        if (!Float.isFinite(speed)) {
            return 1.0f;
        }
        return Math.max(MIN_SPEED, Math.min(MAX_SPEED, speed));
    }

    public static int clampHitstopFrames(int hitstopFrames) {
        return Math.max(MIN_HITSTOP_FRAMES, Math.min(MAX_HITSTOP_FRAMES, hitstopFrames));
    }

    public static byte[] encode(ActorMotionPacket packet) {
        if (packet == null) {
            throw new IllegalArgumentException("packet must not be null");
        }
        String motionId = packet.motionId() == null ? "" : packet.motionId();
        validateMotionId(packet.op(), motionId);
        byte[] motionIdBytes = motionId.getBytes(StandardCharsets.UTF_8);
        List<TargetPoint> targets = packet.targets() == null ? List.of() : packet.targets();
        boolean emitV2 = packet.op() == ActorMotionOp.PLAY && !targets.isEmpty();
        if (emitV2 && targets.size() > MAX_TARGETS) {
            throw new IllegalArgumentException(
                    "Too many target points (max " + MAX_TARGETS + "): " + targets.size());
        }
        int extraBytes = emitV2 ? (1 + targets.size() * TARGET_POINT_BYTES) : 0;
        int totalBytes = MIN_FRAME_BYTES + motionIdBytes.length + extraBytes;
        if (totalBytes > MAX_PACKET_BYTES) {
            throw new IllegalArgumentException(
                    "Actor motion packet exceeds max bytes (" + MAX_PACKET_BYTES + "): " + totalBytes);
        }

        ByteBuffer buf = ByteBuffer.allocate(totalBytes).order(ByteOrder.BIG_ENDIAN);
        buf.putInt(MAGIC);
        buf.put(emitV2 ? VERSION_V2 : VERSION);
        buf.put((byte) packet.op().ordinal());
        buf.putLong(packet.actorId().getMostSignificantBits());
        buf.putLong(packet.actorId().getLeastSignificantBits());
        buf.putShort((short) motionIdBytes.length);
        buf.put(motionIdBytes);
        buf.putFloat(clampSpeed(packet.speed()));
        buf.putShort((short) clampHitstopFrames(packet.hitstopFrames()));
        if (emitV2) {
            buf.put((byte) targets.size());
            for (TargetPoint tp : targets) {
                buf.putFloat(tp.x());
                buf.putFloat(tp.y());
                buf.putFloat(tp.z());
            }
        }
        return buf.array();
    }

    public static ActorMotionPacket decode(byte[] payload) {
        if (payload == null || payload.length < MIN_FRAME_BYTES) {
            throw new IllegalArgumentException("Actor motion payload too short");
        }
        if (payload.length > MAX_PACKET_BYTES) {
            throw new IllegalArgumentException(
                    "Actor motion payload exceeds max bytes (" + MAX_PACKET_BYTES + "): " + payload.length);
        }
        ByteBuffer buf = ByteBuffer.wrap(payload).order(ByteOrder.BIG_ENDIAN);
        int magic = buf.getInt();
        if (magic != MAGIC) {
            throw new IllegalArgumentException(
                    "Invalid actor motion magic: 0x" + Integer.toHexString(magic));
        }
        byte version = buf.get();
        if (version != VERSION && version != VERSION_V2) {
            throw new IllegalArgumentException(
                    "Unsupported actor motion version: " + Byte.toUnsignedInt(version));
        }
        int opOrdinal = Byte.toUnsignedInt(buf.get());
        ActorMotionOp[] ops = ActorMotionOp.values();
        if (opOrdinal >= ops.length) {
            throw new IllegalArgumentException("Invalid actor motion op ordinal: " + opOrdinal);
        }
        ActorMotionOp op = ops[opOrdinal];

        long msb = buf.getLong();
        long lsb = buf.getLong();
        UUID actorId = new UUID(msb, lsb);

        int motionIdLen = Short.toUnsignedInt(buf.getShort());
        if (motionIdLen > MAX_MOTION_ID_UTF8_BYTES || buf.remaining() < motionIdLen + 4 + 2) {
            throw new IllegalArgumentException("Invalid motionId byte length: " + motionIdLen);
        }
        byte[] motionIdBytes = new byte[motionIdLen];
        buf.get(motionIdBytes);
        String motionId = decodeUtf8Strict(motionIdBytes);
        validateMotionId(op, motionId);

        float speed = clampSpeed(buf.getFloat());
        int hitstopFrames = clampHitstopFrames(Short.toUnsignedInt(buf.getShort()));

        if (version == VERSION) {
            if (buf.hasRemaining()) {
                throw new IllegalArgumentException(
                        "Unexpected trailing bytes in actor motion payload: " + buf.remaining());
            }
            return new ActorMotionPacket(op, actorId, motionId, speed, hitstopFrames, List.of());
        }

        if (op != ActorMotionOp.PLAY) {
            throw new IllegalArgumentException(
                    "v2 actor motion payload is only valid for PLAY op: " + op);
        }
        if (buf.remaining() < 1) {
            throw new IllegalArgumentException(
                    "Truncated v2 actor motion payload: missing targetCount");
        }
        int targetCount = Byte.toUnsignedInt(buf.get());
        if (targetCount > MAX_TARGETS) {
            throw new IllegalArgumentException(
                    "Too many target points in actor motion payload: " + targetCount);
        }
        int expectedBytes = targetCount * TARGET_POINT_BYTES;
        if (buf.remaining() != expectedBytes) {
            throw new IllegalArgumentException(
                    "Invalid v2 target payload bytes: expected "
                            + expectedBytes
                            + ", remaining "
                            + buf.remaining());
        }
        List<TargetPoint> targets;
        if (targetCount == 0) {
            targets = List.of();
        } else {
            List<TargetPoint> parsed = new ArrayList<>(targetCount);
            for (int i = 0; i < targetCount; i++) {
                float tx = buf.getFloat();
                float ty = buf.getFloat();
                float tz = buf.getFloat();
                parsed.add(new TargetPoint(tx, ty, tz));
            }
            targets = Collections.unmodifiableList(parsed);
        }
        return new ActorMotionPacket(op, actorId, motionId, speed, hitstopFrames, targets);
    }

    private static String decodeUtf8Strict(byte[] bytes) {
        try {
            CharBuffer decoded =
                    StandardCharsets.UTF_8
                            .newDecoder()
                            .onMalformedInput(CodingErrorAction.REPORT)
                            .onUnmappableCharacter(CodingErrorAction.REPORT)
                            .decode(ByteBuffer.wrap(bytes));
            return decoded.toString();
        } catch (CharacterCodingException ex) {
            throw new IllegalArgumentException("Invalid UTF-8 in actor motion packet", ex);
        }
    }

    private static void validateMotionId(ActorMotionOp op, String motionId) {
        if (op == ActorMotionOp.PLAY) {
            if (!CombatMotionCodec.isValidMotionId(motionId)) {
                throw new IllegalArgumentException("Invalid motionId for PLAY: " + motionId);
            }
        } else if (!motionId.isEmpty() && !CombatMotionCodec.isValidMotionId(motionId)) {
            throw new IllegalArgumentException("Invalid motionId for " + op + ": " + motionId);
        }
    }
}
