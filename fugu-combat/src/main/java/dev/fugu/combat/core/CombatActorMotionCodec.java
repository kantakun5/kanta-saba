package dev.fugu.combat.core;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.CharBuffer;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.CodingErrorAction;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.UUID;

/**
 * Binary wire codec for the independent {@code fugu:combat_actor_motion_s2c} ({@code FCA1} v1/v2)
 * multiplayer combat motion sync channel.
 *
 * <p>Frame layout (big-endian): 4B ASCII magic {@code FCA1} + 1B version ({@code 1} or {@code 2}) +
 * 1B {@link ActorMotionOp} ordinal + 8B {@code uuidMSB} + 8B {@code uuidLSB} + 2B uint16 {@code
 * utf8Len} + {@code motionId} UTF-8 bytes + 4B float {@code speed} + 2B uint16 {@code
 * hitstopFrames}. For v2 frames, followed by 1B uint8 {@code targetCount} ({@code 0..6}) + {@code
 * targetCount * (4B float x + 4B float y + 4B float z)}.
 */
public final class CombatActorMotionCodec {
    public static final String CHANNEL_ACTOR_MOTION_S2C = "fugu:combat_actor_motion_s2c";

    public static final int MAGIC = 0x46434131; // FCA1
    public static final byte VERSION = 1;
    public static final byte VERSION_V2 = 2;
    public static final int MAX_TARGETS = 6;
    public static final int TARGET_POINT_BYTES = 12;
    public static final int MAX_PACKET_BYTES = 256;
    public static final int MIN_FRAME_BYTES = 4 + 1 + 1 + 8 + 8 + 2 + 4 + 2;
    public static final int MAX_MOTION_ID_BYTES = MAX_PACKET_BYTES - MIN_FRAME_BYTES;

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

    /** Finite world-space target or chain point attached to an {@code FCA1} v2 PLAY frame. */
    public record TargetPoint(float x, float y, float z) {
        public TargetPoint {
            if (!Float.isFinite(x) || !Float.isFinite(y) || !Float.isFinite(z)) {
                throw new IllegalArgumentException(
                        "TargetPoint coordinates must be finite: (" + x + ", " + y + ", " + z + ")");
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
            validateMotionIdForOp(op, motionId);
            speed = clampSpeed(speed);
            hitstopFrames = clampHitstopFrames(hitstopFrames);
            if (targets == null || targets.isEmpty()) {
                targets = List.of();
            } else {
                if (targets.size() > MAX_TARGETS) {
                    throw new IllegalArgumentException(
                            "Actor motion targets exceed max ("
                                    + MAX_TARGETS
                                    + "): "
                                    + targets.size());
                }
                for (TargetPoint point : targets) {
                    if (point == null) {
                        throw new IllegalArgumentException("TargetPoint must not be null");
                    }
                }
                targets = List.copyOf(targets);
            }
        }

        public ActorMotionPacket(
                ActorMotionOp op, UUID actorId, String motionId, float speed, int hitstopFrames) {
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

    public static ActorMotionPacket play(
            UUID actorId, String motionId, float speed, int hitstopFrames) {
        return ActorMotionPacket.play(actorId, motionId, speed, hitstopFrames);
    }

    public static ActorMotionPacket playTargeted(
            UUID actorId,
            String motionId,
            float speed,
            int hitstopFrames,
            List<TargetPoint> targets) {
        return ActorMotionPacket.playTargeted(actorId, motionId, speed, hitstopFrames, targets);
    }

    public static ActorMotionPacket stop(UUID actorId) {
        return ActorMotionPacket.stop(actorId);
    }

    public static ActorMotionPacket hitstop(UUID actorId, int hitstopFrames) {
        return ActorMotionPacket.hitstop(actorId, hitstopFrames);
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
        Objects.requireNonNull(packet.op(), "op");
        Objects.requireNonNull(packet.actorId(), "actorId");
        String motionId = packet.motionId() == null ? "" : packet.motionId();
        validateMotionIdForOp(packet.op(), motionId);

        List<TargetPoint> targets =
                (packet.op() == ActorMotionOp.PLAY && packet.targets() != null)
                        ? packet.targets()
                        : List.of();
        if (targets.size() > MAX_TARGETS) {
            throw new IllegalArgumentException(
                    "Actor motion targets exceed max (" + MAX_TARGETS + "): " + targets.size());
        }

        byte[] motionIdBytes = motionId.getBytes(StandardCharsets.UTF_8);
        boolean useV2 = !targets.isEmpty();
        int extraBytes = useV2 ? (1 + targets.size() * TARGET_POINT_BYTES) : 0;
        int totalBytes = MIN_FRAME_BYTES + motionIdBytes.length + extraBytes;
        if (totalBytes > MAX_PACKET_BYTES) {
            throw new IllegalArgumentException(
                    "Actor motion frame exceeds max bytes ("
                            + MAX_PACKET_BYTES
                            + "): "
                            + totalBytes);
        }

        ByteBuffer buf = ByteBuffer.allocate(totalBytes).order(ByteOrder.BIG_ENDIAN);
        buf.putInt(MAGIC);
        buf.put(useV2 ? VERSION_V2 : VERSION);
        buf.put((byte) packet.op().ordinal());
        buf.putLong(packet.actorId().getMostSignificantBits());
        buf.putLong(packet.actorId().getLeastSignificantBits());
        buf.putShort((short) motionIdBytes.length);
        buf.put(motionIdBytes);
        buf.putFloat(clampSpeed(packet.speed()));
        buf.putShort((short) clampHitstopFrames(packet.hitstopFrames()));
        if (useV2) {
            buf.put((byte) targets.size());
            for (TargetPoint point : targets) {
                if (point == null) {
                    throw new IllegalArgumentException("TargetPoint must not be null");
                }
                buf.putFloat(point.x());
                buf.putFloat(point.y());
                buf.putFloat(point.z());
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
                    "Actor motion payload exceeds max bytes ("
                            + MAX_PACKET_BYTES
                            + "): "
                            + payload.length);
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
        UUID actorId = new UUID(buf.getLong(), buf.getLong());

        int utf8Len = Short.toUnsignedInt(buf.getShort());
        if (utf8Len > MAX_MOTION_ID_BYTES || buf.remaining() < utf8Len + 4 + 2) {
            throw new IllegalArgumentException(
                    "Invalid motionId byte length in actor motion frame: " + utf8Len);
        }
        byte[] motionBytes = new byte[utf8Len];
        buf.get(motionBytes);
        String motionId = decodeUtf8Strict(motionBytes);
        validateMotionIdForOp(op, motionId);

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
                    "v2 actor motion frame is only valid for PLAY op: " + op);
        }
        if (buf.remaining() < 1) {
            throw new IllegalArgumentException(
                    "Truncated v2 actor motion payload: missing targetCount");
        }
        int targetCount = Byte.toUnsignedInt(buf.get());
        if (targetCount > MAX_TARGETS) {
            throw new IllegalArgumentException(
                    "Actor motion target count exceeds max (" + MAX_TARGETS + "): " + targetCount);
        }
        int expectedTargetBytes = targetCount * TARGET_POINT_BYTES;
        if (buf.remaining() != expectedTargetBytes) {
            throw new IllegalArgumentException(
                    "Invalid v2 actor motion target payload bytes: expected "
                            + expectedTargetBytes
                            + ", got "
                            + buf.remaining());
        }
        List<TargetPoint> targets;
        if (targetCount == 0) {
            targets = List.of();
        } else {
            List<TargetPoint> parsed = new ArrayList<>(targetCount);
            for (int i = 0; i < targetCount; i++) {
                float x = buf.getFloat();
                float y = buf.getFloat();
                float z = buf.getFloat();
                parsed.add(new TargetPoint(x, y, z));
            }
            targets = List.copyOf(parsed);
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
            throw new IllegalArgumentException("Invalid UTF-8 in actor motion frame", ex);
        }
    }

    private static void validateMotionIdForOp(ActorMotionOp op, String motionId) {
        if (op == ActorMotionOp.PLAY) {
            if (!CombatMotionCodec.isValidMotionId(motionId)) {
                throw new IllegalArgumentException("Invalid motionId for PLAY: " + motionId);
            }
        } else if (!motionId.isEmpty() && !CombatMotionCodec.isValidMotionId(motionId)) {
            throw new IllegalArgumentException("Invalid motionId: " + motionId);
        }
    }
}
