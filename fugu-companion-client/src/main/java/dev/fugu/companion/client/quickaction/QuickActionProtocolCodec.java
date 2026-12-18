package dev.fugu.companion.client.quickaction;

import java.nio.ByteBuffer;
import java.nio.CharBuffer;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.CodingErrorAction;
import java.nio.charset.StandardCharsets;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;

/**
 * Binary codec for {@code fugu:quick_action_s2c} ({@code FQS1} v1) and
 * {@code fugu:quick_action_c2s} ({@code FQC1} v1) (B-239 design §3-2).
 *
 * <p>Frame: {@code [4B magic BE][1B version=1][4B bodyLen BE][body]}. The first body byte is the
 * message type. Strings are {@code [2B unsigned BE byte-length][UTF-8 bytes]}; UUIDs are 16 bytes
 * {@code [msb BE][lsb BE]}; longs/ints are big-endian. Decoding is strict: size limits,
 * magic/version/length mismatches, unknown types, out-of-range fields, surplus or truncated bytes
 * and malformed UTF-8 all yield {@link Optional#empty()}; encoding an invalid message throws
 * {@link IllegalArgumentException}. The client never sends command strings or free text: C2S
 * messages carry only entity/session ids, a UUID and a fixed action enum (0..4).
 *
 * <p>S2C bodies: {@code 0x01} OpenSession {@code (sessionId long, targetUuid, targetName string
 * <=32B, capabilities byte)} — capability bits are only bits 0..4 (chinchiro/cointoss/trade/pay/
 * partyInvite); {@code 0x02} Result {@code (sessionId long, code byte 0..6)}.
 *
 * <p>C2S bodies: {@code 0x01} OpenRequest {@code (targetEntityId int, targetUuid)},
 * {@code 0x02} ActionRequest {@code (sessionId long, action byte 0..4)}.
 */
public final class QuickActionProtocolCodec {
    public static final String S2C_CHANNEL = "fugu:quick_action_s2c";
    public static final String C2S_CHANNEL = "fugu:quick_action_c2s";

    public static final int S2C_MAGIC = 0x46515331; // FQS1
    public static final int C2S_MAGIC = 0x46514331; // FQC1
    public static final int VERSION = 1;
    public static final int HEADER_BYTES = 9;

    public static final int MAX_S2C_BYTES = 1024;
    public static final int MAX_C2S_BYTES = 128;

    public static final int MAX_TARGET_NAME_BYTES = 32;

    public static final int CAP_CHINCHIRO = 1;
    public static final int CAP_COINTOSS = 2;
    public static final int CAP_TRADE = 4;
    public static final int CAP_PAY = 8;
    public static final int CAP_PARTY_INVITE = 16;
    public static final int CAPABILITY_MASK = CAP_CHINCHIRO | CAP_COINTOSS | CAP_TRADE | CAP_PAY | CAP_PARTY_INVITE;

    public static final int ACTION_CHINCHIRO = 0;
    public static final int ACTION_COINTOSS = 1;
    public static final int ACTION_TRADE = 2;
    public static final int ACTION_PAY = 3;
    public static final int ACTION_PARTY_INVITE = 4;

    public static final int RESULT_EXECUTED = 0;
    public static final int RESULT_UNAVAILABLE = 1;
    public static final int RESULT_TOO_FAR = 2;
    public static final int RESULT_BLOCKED = 3;
    public static final int RESULT_COMBAT = 4;
    public static final int RESULT_RESTRICTED = 5;
    public static final int RESULT_EXPIRED = 6;

    private static final int TYPE_OPEN_SESSION = 0x01;
    private static final int TYPE_RESULT = 0x02;
    private static final int TYPE_OPEN_REQUEST = 0x01;
    private static final int TYPE_ACTION_REQUEST = 0x02;

    private QuickActionProtocolCodec() {}

    /** Capability bit for an action ordinal, or 0 when the action is unknown. */
    public static int capabilityForAction(int action) {
        return switch (action) {
            case ACTION_CHINCHIRO -> CAP_CHINCHIRO;
            case ACTION_COINTOSS -> CAP_COINTOSS;
            case ACTION_TRADE -> CAP_TRADE;
            case ACTION_PAY -> CAP_PAY;
            case ACTION_PARTY_INVITE -> CAP_PARTY_INVITE;
            default -> 0;
        };
    }

    public static boolean isValidAction(int action) {
        return action >= ACTION_CHINCHIRO && action <= ACTION_PARTY_INVITE;
    }

    public static boolean isValidResultCode(int code) {
        return code >= RESULT_EXECUTED && code <= RESULT_EXPIRED;
    }

    /** Server-to-client quick-action messages. */
    public sealed interface S2c permits OpenSession, Result {}

    public record OpenSession(long sessionId, UUID targetUuid, String targetName, int capabilities)
            implements S2c {
        public OpenSession {
            if (targetUuid == null) {
                throw new IllegalArgumentException("targetUuid must not be null");
            }
            if (targetName == null) {
                throw new IllegalArgumentException("targetName must not be null");
            }
            int bytes = targetName.getBytes(StandardCharsets.UTF_8).length;
            if (bytes > MAX_TARGET_NAME_BYTES) {
                throw new IllegalArgumentException(
                        "targetName exceeds " + MAX_TARGET_NAME_BYTES + " UTF-8 bytes: " + bytes);
            }
            if (capabilities < 0 || (capabilities & ~CAPABILITY_MASK) != 0) {
                throw new IllegalArgumentException(
                        "capabilities use bits outside 0..4: " + capabilities);
            }
        }

        public boolean hasCapability(int capabilityBit) {
            return capabilityBit != 0 && (capabilities & capabilityBit) != 0;
        }

        public boolean isPayAvailable() {
            return hasCapability(CAP_PAY);
        }
    }

    public record Result(long sessionId, int code) implements S2c {
        public Result {
            if (!isValidResultCode(code)) {
                throw new IllegalArgumentException("result code out of range 0..6: " + code);
            }
        }
    }

    /** Client-to-server quick-action messages. */
    public sealed interface C2s permits OpenRequest, ActionRequest {}

    public record OpenRequest(int targetEntityId, UUID targetUuid) implements C2s {
        public OpenRequest {
            if (targetUuid == null) {
                throw new IllegalArgumentException("targetUuid must not be null");
            }
        }
    }

    public record ActionRequest(long sessionId, int action) implements C2s {
        public ActionRequest {
            if (!isValidAction(action)) {
                throw new IllegalArgumentException("action out of range 0..4: " + action);
            }
        }
    }

    public static byte[] encodeS2c(S2c msg) {
        if (msg == null) {
            throw new IllegalArgumentException("s2c message must not be null");
        }
        byte[] body;
        if (msg instanceof OpenSession s) {
            byte[] name = s.targetName().getBytes(StandardCharsets.UTF_8);
            if (name.length > MAX_TARGET_NAME_BYTES) {
                throw new IllegalArgumentException(
                        "targetName exceeds " + MAX_TARGET_NAME_BYTES + " UTF-8 bytes: " + name.length);
            }
            ByteBuffer buf = ByteBuffer.allocate(1 + 8 + 16 + 2 + name.length + 1);
            buf.put((byte) TYPE_OPEN_SESSION);
            buf.putLong(s.sessionId());
            putUuid(buf, s.targetUuid());
            buf.putShort((short) name.length);
            buf.put(name);
            buf.put((byte) s.capabilities());
            body = buf.array();
        } else if (msg instanceof Result r) {
            ByteBuffer buf = ByteBuffer.allocate(1 + 8 + 1);
            buf.put((byte) TYPE_RESULT);
            buf.putLong(r.sessionId());
            buf.put((byte) r.code());
            body = buf.array();
        } else {
            throw new IllegalArgumentException("unsupported s2c message: " + msg);
        }
        return frame(S2C_MAGIC, body, MAX_S2C_BYTES, "quick_action_s2c");
    }

    public static Optional<S2c> decodeS2c(byte[] bytes) {
        byte[] body = unframe(bytes, S2C_MAGIC, MAX_S2C_BYTES);
        if (body == null) {
            return Optional.empty();
        }
        try {
            int type = Byte.toUnsignedInt(body[0]);
            if (type == TYPE_OPEN_SESSION) {
                // type + sessionId(8) + uuid(16) + nameLen(2) + name + capabilities(1)
                if (body.length < 1 + 8 + 16 + 2 + 1) {
                    return Optional.empty();
                }
                ByteBuffer buf = ByteBuffer.wrap(body);
                buf.get(); // type
                long sessionId = buf.getLong();
                UUID targetUuid = readUuid(buf);
                int nameLen = Short.toUnsignedInt(buf.getShort());
                if (nameLen > MAX_TARGET_NAME_BYTES || body.length != 1 + 8 + 16 + 2 + nameLen + 1) {
                    return Optional.empty();
                }
                byte[] nameBytes = new byte[nameLen];
                buf.get(nameBytes);
                int capabilities = Byte.toUnsignedInt(buf.get());
                String targetName = decodeUtf8Strict(nameBytes);
                if (targetName == null) {
                    return Optional.empty();
                }
                return Optional.of(new OpenSession(sessionId, targetUuid, targetName, capabilities));
            }
            if (type == TYPE_RESULT) {
                if (body.length != 1 + 8 + 1) {
                    return Optional.empty();
                }
                ByteBuffer buf = ByteBuffer.wrap(body);
                buf.get(); // type
                long sessionId = buf.getLong();
                int code = Byte.toUnsignedInt(buf.get());
                return Optional.of(new Result(sessionId, code));
            }
            return Optional.empty();
        } catch (IllegalArgumentException ex) {
            return Optional.empty();
        }
    }

    public static byte[] encodeC2s(C2s msg) {
        if (msg == null) {
            throw new IllegalArgumentException("c2s message must not be null");
        }
        byte[] body;
        if (msg instanceof OpenRequest r) {
            ByteBuffer buf = ByteBuffer.allocate(1 + 4 + 16);
            buf.put((byte) TYPE_OPEN_REQUEST);
            buf.putInt(r.targetEntityId());
            putUuid(buf, r.targetUuid());
            body = buf.array();
        } else if (msg instanceof ActionRequest r) {
            ByteBuffer buf = ByteBuffer.allocate(1 + 8 + 1);
            buf.put((byte) TYPE_ACTION_REQUEST);
            buf.putLong(r.sessionId());
            buf.put((byte) r.action());
            body = buf.array();
        } else {
            throw new IllegalArgumentException("unsupported c2s message: " + msg);
        }
        return frame(C2S_MAGIC, body, MAX_C2S_BYTES, "quick_action_c2s");
    }

    public static Optional<C2s> decodeC2s(byte[] bytes) {
        byte[] body = unframe(bytes, C2S_MAGIC, MAX_C2S_BYTES);
        if (body == null) {
            return Optional.empty();
        }
        try {
            int type = Byte.toUnsignedInt(body[0]);
            if (type == TYPE_OPEN_REQUEST) {
                if (body.length != 1 + 4 + 16) {
                    return Optional.empty();
                }
                ByteBuffer buf = ByteBuffer.wrap(body);
                buf.get(); // type
                int entityId = buf.getInt();
                UUID targetUuid = readUuid(buf);
                return Optional.of(new OpenRequest(entityId, targetUuid));
            }
            if (type == TYPE_ACTION_REQUEST) {
                if (body.length != 1 + 8 + 1) {
                    return Optional.empty();
                }
                ByteBuffer buf = ByteBuffer.wrap(body);
                buf.get(); // type
                long sessionId = buf.getLong();
                int action = Byte.toUnsignedInt(buf.get());
                return Optional.of(new ActionRequest(sessionId, action));
            }
            return Optional.empty();
        } catch (IllegalArgumentException ex) {
            return Optional.empty();
        }
    }

    private static void putUuid(ByteBuffer buf, UUID uuid) {
        Objects.requireNonNull(uuid, "uuid");
        buf.putLong(uuid.getMostSignificantBits());
        buf.putLong(uuid.getLeastSignificantBits());
    }

    private static UUID readUuid(ByteBuffer buf) {
        return new UUID(buf.getLong(), buf.getLong());
    }

    private static byte[] frame(int magic, byte[] body, int maxBytes, String label) {
        int total = HEADER_BYTES + body.length;
        if (total > maxBytes) {
            throw new IllegalArgumentException(label + " payload exceeds " + maxBytes + " bytes: " + total);
        }
        ByteBuffer buf = ByteBuffer.allocate(total);
        buf.putInt(magic);
        buf.put((byte) VERSION);
        buf.putInt(body.length);
        buf.put(body);
        return buf.array();
    }

    /** Returns the body, or {@code null} when the frame is invalid in any way. */
    private static byte[] unframe(byte[] bytes, int expectedMagic, int maxBytes) {
        if (bytes == null || bytes.length < HEADER_BYTES + 1 || bytes.length > maxBytes) {
            return null;
        }
        ByteBuffer buf = ByteBuffer.wrap(bytes);
        if (buf.getInt() != expectedMagic) {
            return null;
        }
        if (Byte.toUnsignedInt(buf.get()) != VERSION) {
            return null;
        }
        int bodyLen = buf.getInt();
        if (bodyLen <= 0 || bodyLen != bytes.length - HEADER_BYTES) {
            return null;
        }
        byte[] body = new byte[bodyLen];
        System.arraycopy(bytes, HEADER_BYTES, body, 0, bodyLen);
        return body;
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
            return null;
        }
    }
}
