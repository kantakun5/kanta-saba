package dev.fugu.companion.client.combat;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.CharBuffer;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.CodingErrorAction;
import java.nio.charset.StandardCharsets;
import java.util.Objects;
import java.util.regex.Pattern;

/**
 * Binary wire codec for the independent {@code fugu:combat_motion_s2c} ({@code FCM1} v1) channel.
 *
 * <p>Frame layout (big-endian): 4B ASCII magic {@code FCM1} + 1B version ({@code 1}) + 1B {@link MotionOp}
 * ordinal + 2B uint16 len &amp; UTF-8 {@code motionId} + 4B float {@code speed} + 4B int {@code frame} +
 * 2B uint16 len &amp; UTF-8 {@code tag}.
 */
public final class CombatMotionCodec {
    public static final String CHANNEL_MOTION_S2C = "fugu:combat_motion_s2c";

    public static final int MAGIC = 0x46434D31; // FCM1
    public static final byte VERSION = 1;
    public static final int MAX_PACKET_BYTES = 2048;
    public static final int MAX_STRING_CHARS = 64;
    public static final int MAX_STRING_UTF8_BYTES = MAX_STRING_CHARS * 4;
    public static final int MIN_FRAME_BYTES = 4 + 1 + 1 + 2 + 4 + 4 + 2;

    public static final float MIN_SPEED = 0.05f;
    public static final float MAX_SPEED = 4.0f;
    public static final int MIN_FRAME = 0;
    public static final int MAX_FRAME = 10_000;

    private static final Pattern MOTION_ID_PATTERN = Pattern.compile("^[a-z0-9_-]{1,48}$");

    private CombatMotionCodec() {}

    /** Operation opcodes in exact wire ordinal order. */
    public enum MotionOp {
        STUDIO_ON,
        STUDIO_OFF,
        PLAY,
        STOP,
        PAUSE,
        FRAME,
        SPEED,
        RELOAD,
        CAPTURE
    }

    public record MotionCommand(
            MotionOp op, String motionId, float speed, int frame, String tag) {
        public MotionCommand {
            Objects.requireNonNull(op, "op");
            motionId = motionId == null ? "" : motionId;
            tag = tag == null ? "" : tag;
            validateStringLengths(motionId, "motionId");
            validateStringLengths(tag, "tag");
            validateMotionIdForOp(op, motionId);
            speed = clampSpeed(speed);
            frame = clampFrame(frame);
        }

        public static MotionCommand studioOn() {
            return new MotionCommand(MotionOp.STUDIO_ON, "", 1.0f, 0, "");
        }

        public static MotionCommand studioOff() {
            return new MotionCommand(MotionOp.STUDIO_OFF, "", 1.0f, 0, "");
        }

        public static MotionCommand play(String motionId, float speed) {
            return new MotionCommand(MotionOp.PLAY, motionId, speed, 0, "");
        }

        public static MotionCommand stop() {
            return new MotionCommand(MotionOp.STOP, "", 1.0f, 0, "");
        }

        public static MotionCommand pause() {
            return new MotionCommand(MotionOp.PAUSE, "", 1.0f, 0, "");
        }

        public static MotionCommand frame(int frame) {
            return new MotionCommand(MotionOp.FRAME, "", 1.0f, frame, "");
        }

        public static MotionCommand speed(float speed) {
            return new MotionCommand(MotionOp.SPEED, "", speed, 0, "");
        }

        public static MotionCommand reload() {
            return new MotionCommand(MotionOp.RELOAD, "", 1.0f, 0, "");
        }

        public static MotionCommand capture(String motionId, String tag) {
            return new MotionCommand(MotionOp.CAPTURE, motionId, 1.0f, 0, tag);
        }
    }

    public static boolean isValidMotionId(String motionId) {
        return motionId != null && MOTION_ID_PATTERN.matcher(motionId).matches();
    }

    public static float clampSpeed(float speed) {
        if (!Float.isFinite(speed)) {
            return 1.0f;
        }
        return Math.max(MIN_SPEED, Math.min(MAX_SPEED, speed));
    }

    public static int clampFrame(int frame) {
        return Math.max(MIN_FRAME, Math.min(MAX_FRAME, frame));
    }

    public static byte[] encode(MotionCommand command) {
        if (command == null) {
            throw new IllegalArgumentException("command must not be null");
        }
        String motionId = command.motionId() == null ? "" : command.motionId();
        String tag = command.tag() == null ? "" : command.tag();
        validateStringLengths(motionId, "motionId");
        validateStringLengths(tag, "tag");
        validateMotionIdForOp(command.op(), motionId);

        byte[] motionIdBytes = motionId.getBytes(StandardCharsets.UTF_8);
        byte[] tagBytes = tag.getBytes(StandardCharsets.UTF_8);
        int totalBytes = MIN_FRAME_BYTES + motionIdBytes.length + tagBytes.length;
        if (totalBytes > MAX_PACKET_BYTES) {
            throw new IllegalArgumentException(
                    "Motion frame exceeds max bytes (" + MAX_PACKET_BYTES + "): " + totalBytes);
        }

        ByteBuffer buf = ByteBuffer.allocate(totalBytes).order(ByteOrder.BIG_ENDIAN);
        buf.putInt(MAGIC);
        buf.put(VERSION);
        buf.put((byte) command.op().ordinal());
        buf.putShort((short) motionIdBytes.length);
        buf.put(motionIdBytes);
        buf.putFloat(clampSpeed(command.speed()));
        buf.putInt(clampFrame(command.frame()));
        buf.putShort((short) tagBytes.length);
        buf.put(tagBytes);
        return buf.array();
    }

    public static MotionCommand decode(byte[] payload) {
        if (payload == null || payload.length < MIN_FRAME_BYTES) {
            throw new IllegalArgumentException("Motion payload too short");
        }
        if (payload.length > MAX_PACKET_BYTES) {
            throw new IllegalArgumentException(
                    "Motion payload exceeds max bytes (" + MAX_PACKET_BYTES + "): " + payload.length);
        }
        ByteBuffer buf = ByteBuffer.wrap(payload).order(ByteOrder.BIG_ENDIAN);
        int magic = buf.getInt();
        if (magic != MAGIC) {
            throw new IllegalArgumentException(
                    "Invalid motion magic: 0x" + Integer.toHexString(magic));
        }
        byte version = buf.get();
        if (version != VERSION) {
            throw new IllegalArgumentException("Unsupported motion version: " + Byte.toUnsignedInt(version));
        }
        int opOrdinal = Byte.toUnsignedInt(buf.get());
        MotionOp[] ops = MotionOp.values();
        if (opOrdinal >= ops.length) {
            throw new IllegalArgumentException("Invalid motion op ordinal: " + opOrdinal);
        }
        MotionOp op = ops[opOrdinal];

        String motionId = readUtf(buf, "motionId");
        validateMotionIdForOp(op, motionId);

        if (buf.remaining() < 4 + 4 + 2) {
            throw new IllegalArgumentException("Motion payload truncated before numeric fields");
        }
        float speed = clampSpeed(buf.getFloat());
        int frame = clampFrame(buf.getInt());
        String tag = readUtf(buf, "tag");

        if (buf.hasRemaining()) {
            throw new IllegalArgumentException(
                    "Unexpected trailing bytes in motion payload: " + buf.remaining());
        }
        return new MotionCommand(op, motionId, speed, frame, tag);
    }

    private static String readUtf(ByteBuffer buf, String field) {
        if (buf.remaining() < 2) {
            throw new IllegalArgumentException("Truncated " + field + " length");
        }
        int len = Short.toUnsignedInt(buf.getShort());
        if (len > MAX_STRING_UTF8_BYTES || buf.remaining() < len) {
            throw new IllegalArgumentException("Invalid " + field + " byte length: " + len);
        }
        byte[] bytes = new byte[len];
        buf.get(bytes);
        String value = decodeUtf8Strict(bytes);
        validateStringLengths(value, field);
        return value;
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
            throw new IllegalArgumentException("Invalid UTF-8 in motion frame", ex);
        }
    }

    private static void validateStringLengths(String value, String field) {
        if (value.length() > MAX_STRING_CHARS) {
            throw new IllegalArgumentException(
                    field + " exceeds " + MAX_STRING_CHARS + " chars: " + value.length());
        }
        int utf8Bytes = value.getBytes(StandardCharsets.UTF_8).length;
        if (utf8Bytes > MAX_STRING_UTF8_BYTES) {
            throw new IllegalArgumentException(
                    field + " exceeds " + MAX_STRING_UTF8_BYTES + " UTF-8 bytes: " + utf8Bytes);
        }
    }

    private static void validateMotionIdForOp(MotionOp op, String motionId) {
        if (op == MotionOp.PLAY || op == MotionOp.CAPTURE) {
            if (!isValidMotionId(motionId)) {
                throw new IllegalArgumentException("Invalid motionId for " + op + ": " + motionId);
            }
        } else if (!motionId.isEmpty() && !isValidMotionId(motionId)) {
            throw new IllegalArgumentException("Invalid motionId: " + motionId);
        }
    }
}
