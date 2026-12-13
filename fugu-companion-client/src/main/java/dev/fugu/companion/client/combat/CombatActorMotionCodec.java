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
import java.util.Locale;
import java.util.Objects;
import java.util.UUID;

/**
 * Binary wire codec for the independent {@code fugu:combat_actor_motion_s2c} ({@code FCA1} v1/v2/v3)
 * multiplayer combat motion &amp; hit-feedback synchronization channel.
 *
 * <p>Big-endian v1 layout: {@code 4B magic (FCA1) + 1B version (1) + 1B op + 8B uuidMSB +
 * 8B uuidLSB + 2B uint16 len + motionId UTF-8 + 4B float speed + 2B uint16 hitstopFrames}.
 *
 * <p>Big-endian v2 layout (emitted when {@code op == PLAY} and {@code !targets.isEmpty()}):
 * same header with {@code version = 2}, followed by {@code 1B targetCount (0..6) +
 * targetCount * 12B (float x, float y, float z)}.
 *
 * <p>Big-endian v3 layout (emitted exclusively when {@code op == HIT_FEEDBACK}, exact 42 bytes):
 * {@code 4B magic (FCA1) + 1B version (3) + 1B op (3) + 8B uuidMSB + 8B uuidLSB +
 * 2B motionIdLen (0) + 4B float damage + 2B uint16 flags + 4B float hitX + 4B float hitY + 4B float hitZ}.
 */
public final class CombatActorMotionCodec {
    public static final String CHANNEL_ACTOR_MOTION_S2C = "fugu:combat_actor_motion_s2c";

    public static final int MAGIC = 0x46434131; // FCA1
    public static final byte VERSION = 1;
    public static final byte VERSION_V2 = 2;
    public static final byte VERSION_V3 = 3;
    public static final int MAX_TARGETS = 6;
    public static final int TARGET_POINT_BYTES = 12;
    public static final int MAX_PACKET_BYTES = 256;
    public static final int MAX_MOTION_ID_CHARS = 48;
    public static final int MAX_MOTION_ID_UTF8_BYTES = MAX_MOTION_ID_CHARS * 4;
    public static final int MIN_FRAME_BYTES = 4 + 1 + 1 + 8 + 8 + 2 + 4 + 2;
    public static final int HIT_FEEDBACK_FRAME_BYTES = 4 + 1 + 1 + 8 + 8 + 2 + 4 + 2 + 12;

    public static final float MIN_SPEED = 0.25f;
    public static final float MAX_SPEED = 3.0f;
    public static final int MIN_HITSTOP_FRAMES = 0;
    public static final int MAX_HITSTOP_FRAMES = 12;
    public static final float MAX_HIT_DAMAGE = 999_999.0f;

    public static final int FLAG_CRIT = 0x0001;
    public static final int FLAG_BACKSTAB = 0x0002;
    public static final int FLAG_REACTION = 0x0004;
    public static final int FLAG_HEAL = 0x0008;

    private static final String[] JOB_BY_ORDINAL = {
        "none", "warrior", "assassin", "hunter", "mage", "priest", "necromancer"
    };
    private static final String[] ELEMENT_BY_ORDINAL = {
        "none", "fire", "ice", "lightning", "poison", "holy", "shadow", "wind"
    };

    private CombatActorMotionCodec() {}

    /** Operation opcodes in exact wire ordinal order. */
    public enum ActorMotionOp {
        PLAY,
        STOP,
        HITSTOP,
        HIT_FEEDBACK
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

    /** Hit-feedback payload carried in {@code FCA1} v3 frames. */
    public record HitFeedback(float damage, int flags, float hitX, float hitY, float hitZ) {
        public HitFeedback {
            damage = clampDamage(damage);
            flags = flags & 0xFFFF;
            if (!Float.isFinite(hitX) || !Float.isFinite(hitY) || !Float.isFinite(hitZ)) {
                throw new IllegalArgumentException(
                        "HitFeedback coordinates must be finite: ("
                                + hitX
                                + ", "
                                + hitY
                                + ", "
                                + hitZ
                                + ")");
            }
        }

        public boolean isCrit() {
            return (flags & FLAG_CRIT) != 0;
        }

        public boolean isBackstab() {
            return (flags & FLAG_BACKSTAB) != 0;
        }

        public boolean isReaction() {
            return (flags & FLAG_REACTION) != 0;
        }

        public boolean isHeal() {
            return (flags & FLAG_HEAL) != 0;
        }

        public int jobOrdinal() {
            return (flags >>> 4) & 0x0F;
        }

        public String jobId() {
            return jobIdFromOrdinal(jobOrdinal());
        }

        public int elementOrdinal() {
            return (flags >>> 8) & 0x0F;
        }

        public String elementId() {
            return elementIdFromOrdinal(elementOrdinal());
        }
    }

    public record ActorMotionPacket(
            ActorMotionOp op,
            UUID actorId,
            String motionId,
            float speed,
            int hitstopFrames,
            List<TargetPoint> targets,
            HitFeedback hitFeedback) {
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
                if (op == ActorMotionOp.HIT_FEEDBACK) {
                    throw new IllegalArgumentException("HIT_FEEDBACK must not carry targets");
                }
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
            if (op == ActorMotionOp.HIT_FEEDBACK) {
                Objects.requireNonNull(hitFeedback, "hitFeedback");
                if (!motionId.isEmpty()) {
                    throw new IllegalArgumentException("HIT_FEEDBACK motionId must be empty");
                }
            } else if (hitFeedback != null) {
                throw new IllegalArgumentException("hitFeedback is only valid for HIT_FEEDBACK op");
            }
        }

        public ActorMotionPacket(
                ActorMotionOp op,
                UUID actorId,
                String motionId,
                float speed,
                int hitstopFrames,
                List<TargetPoint> targets) {
            this(op, actorId, motionId, speed, hitstopFrames, targets, null);
        }

        public ActorMotionPacket(
                ActorMotionOp op,
                UUID actorId,
                String motionId,
                float speed,
                int hitstopFrames) {
            this(op, actorId, motionId, speed, hitstopFrames, List.of(), null);
        }

        public static ActorMotionPacket play(
                UUID actorId, String motionId, float speed, int hitstopFrames) {
            return new ActorMotionPacket(
                    ActorMotionOp.PLAY, actorId, motionId, speed, hitstopFrames, List.of(), null);
        }

        public static ActorMotionPacket playTargeted(
                UUID actorId,
                String motionId,
                float speed,
                int hitstopFrames,
                List<TargetPoint> targets) {
            return new ActorMotionPacket(
                    ActorMotionOp.PLAY, actorId, motionId, speed, hitstopFrames, targets, null);
        }

        public static ActorMotionPacket stop(UUID actorId) {
            return new ActorMotionPacket(ActorMotionOp.STOP, actorId, "", 1.0f, 0, List.of(), null);
        }

        public static ActorMotionPacket hitstop(UUID actorId, int hitstopFrames) {
            return new ActorMotionPacket(
                    ActorMotionOp.HITSTOP, actorId, "", 1.0f, hitstopFrames, List.of(), null);
        }

        public static ActorMotionPacket hitFeedback(UUID actorId, HitFeedback hitFeedback) {
            return new ActorMotionPacket(
                    ActorMotionOp.HIT_FEEDBACK, actorId, "", 1.0f, 0, List.of(), hitFeedback);
        }

        public static ActorMotionPacket hitFeedback(
                UUID actorId, float damage, int flags, float hitX, float hitY, float hitZ) {
            return hitFeedback(actorId, new HitFeedback(damage, flags, hitX, hitY, hitZ));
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

    public static float clampDamage(float damage) {
        if (!Float.isFinite(damage)) {
            return 0.0f;
        }
        return Math.max(0.0f, Math.min(MAX_HIT_DAMAGE, damage));
    }

    public static int packFlags(
            boolean crit,
            boolean backstab,
            boolean reaction,
            boolean heal,
            String jobId,
            String elementId) {
        int flags = 0;
        if (crit) {
            flags |= FLAG_CRIT;
        }
        if (backstab) {
            flags |= FLAG_BACKSTAB;
        }
        if (reaction) {
            flags |= FLAG_REACTION;
        }
        if (heal) {
            flags |= FLAG_HEAL;
        }
        flags |= (jobOrdinal(jobId) & 0x0F) << 4;
        flags |= (elementOrdinal(elementId) & 0x0F) << 8;
        return flags;
    }

    public static int jobOrdinal(String jobId) {
        if (jobId == null) {
            return 0;
        }
        return switch (jobId.trim().toLowerCase(Locale.ROOT)) {
            case "warrior" -> 1;
            case "assassin" -> 2;
            case "hunter" -> 3;
            case "mage" -> 4;
            case "priest" -> 5;
            case "necromancer" -> 6;
            default -> 0;
        };
    }

    public static String jobIdFromOrdinal(int ordinal) {
        if (ordinal < 0 || ordinal >= JOB_BY_ORDINAL.length) {
            return JOB_BY_ORDINAL[0];
        }
        return JOB_BY_ORDINAL[ordinal];
    }

    public static int elementOrdinal(String elementId) {
        if (elementId == null) {
            return 0;
        }
        return switch (elementId.trim().toLowerCase(Locale.ROOT)) {
            case "fire", "火" -> 1;
            case "ice", "frost", "氷" -> 2;
            case "lightning", "shock", "雷" -> 3;
            case "poison", "nature", "毒", "自然" -> 4;
            case "holy", "light", "光" -> 5;
            case "shadow", "dark", "闇" -> 6;
            case "wind", "風" -> 7;
            default -> 0;
        };
    }

    public static String elementIdFromOrdinal(int ordinal) {
        if (ordinal < 0 || ordinal >= ELEMENT_BY_ORDINAL.length) {
            return ELEMENT_BY_ORDINAL[0];
        }
        return ELEMENT_BY_ORDINAL[ordinal];
    }

    public static byte[] encode(ActorMotionPacket packet) {
        if (packet == null) {
            throw new IllegalArgumentException("packet must not be null");
        }
        if (packet.op() == ActorMotionOp.HIT_FEEDBACK) {
            HitFeedback fb = packet.hitFeedback();
            if (fb == null) {
                throw new IllegalArgumentException("HIT_FEEDBACK packet requires non-null hitFeedback");
            }
            ByteBuffer buf = ByteBuffer.allocate(HIT_FEEDBACK_FRAME_BYTES).order(ByteOrder.BIG_ENDIAN);
            buf.putInt(MAGIC);
            buf.put(VERSION_V3);
            buf.put((byte) ActorMotionOp.HIT_FEEDBACK.ordinal());
            buf.putLong(packet.actorId().getMostSignificantBits());
            buf.putLong(packet.actorId().getLeastSignificantBits());
            buf.putShort((short) 0);
            buf.putFloat(clampDamage(fb.damage()));
            buf.putShort((short) (fb.flags() & 0xFFFF));
            buf.putFloat(fb.hitX());
            buf.putFloat(fb.hitY());
            buf.putFloat(fb.hitZ());
            return buf.array();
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
        if (version != VERSION && version != VERSION_V2 && version != VERSION_V3) {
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
        if (version == VERSION_V3) {
            if (op != ActorMotionOp.HIT_FEEDBACK) {
                throw new IllegalArgumentException(
                        "v3 actor motion payload is only valid for HIT_FEEDBACK op: " + op);
            }
            if (payload.length != HIT_FEEDBACK_FRAME_BYTES) {
                throw new IllegalArgumentException(
                        "Invalid v3 HIT_FEEDBACK payload length: "
                                + payload.length
                                + " (expected "
                                + HIT_FEEDBACK_FRAME_BYTES
                                + ")");
            }
            if (motionIdLen != 0) {
                throw new IllegalArgumentException(
                        "v3 HIT_FEEDBACK motionIdLen must be 0: " + motionIdLen);
            }
            float damage = buf.getFloat();
            if (!Float.isFinite(damage)) {
                throw new IllegalArgumentException("v3 HIT_FEEDBACK damage must be finite: " + damage);
            }
            int flags = Short.toUnsignedInt(buf.getShort());
            float hitX = buf.getFloat();
            float hitY = buf.getFloat();
            float hitZ = buf.getFloat();
            if (buf.hasRemaining()) {
                throw new IllegalArgumentException(
                        "Unexpected trailing bytes in v3 actor motion payload: " + buf.remaining());
            }
            return ActorMotionPacket.hitFeedback(
                    actorId, new HitFeedback(damage, flags, hitX, hitY, hitZ));
        }
        if (op == ActorMotionOp.HIT_FEEDBACK) {
            throw new IllegalArgumentException("HIT_FEEDBACK op requires FCA1 v3");
        }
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
