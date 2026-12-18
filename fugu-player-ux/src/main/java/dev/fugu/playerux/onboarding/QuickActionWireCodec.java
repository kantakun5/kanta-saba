package dev.fugu.playerux.onboarding;

import java.nio.ByteBuffer;
import java.util.UUID;

/**
 * Wire codec for {@code fugu:quick_action_s2c} ({@code FQS1}) / {@code fugu:quick_action_c2s}
 * ({@code FQC1}), version 1. Same frame as {@link OnboardingWireCodec}.
 *
 * <pre>
 * OPEN_SESSION   body = 0x01 | sessionId(8B BE) | targetUuid(16B) | name string(&lt;=32B) | capabilities(1B)
 *                capabilities bits: 0 chinchiro, 1 cointoss, 2 trade, 3 payAvailable, 4 partyInvite
 * RESULT         body = 0x02 | sessionId(8B BE) | code(1B: 0 EXECUTED,1 UNAVAILABLE,2 TOO_FAR,
 *                          3 BLOCKED,4 COMBAT,5 RESTRICTED,6 EXPIRED)
 * OPEN_REQUEST   body = 0x01 | targetEntityId(4B BE) | targetUuid(16B)
 * ACTION_REQUEST body = 0x02 | sessionId(8B BE) | action(1B 0..4)
 * </pre>
 * The client never sends command strings or names; the server rebuilds the fixed command from
 * its own stored target name.
 */
public final class QuickActionWireCodec {

    public static final String S2C_CHANNEL = "fugu:quick_action_s2c";
    public static final String C2S_CHANNEL = "fugu:quick_action_c2s";

    public static final int MAGIC_S2C = 0x46515331; // FQS1
    public static final int MAGIC_C2S = 0x46514331; // FQC1

    public static final int MAX_S2C_BYTES = 1024;
    public static final int MAX_C2S_BYTES = 128;
    public static final int MAX_NAME_BYTES = 32;

    public static final int TYPE_OPEN_SESSION = 0x01;
    public static final int TYPE_RESULT = 0x02;

    public static final int TYPE_OPEN_REQUEST = 0x01;
    public static final int TYPE_ACTION_REQUEST = 0x02;

    public static final int CAP_CHINCHIRO = 0x01;
    public static final int CAP_COINTOSS = 0x02;
    public static final int CAP_TRADE = 0x04;
    public static final int CAP_PAY = 0x08;
    public static final int CAP_PARTY_INVITE = 0x10;

    public static final int ACTION_CHINCHIRO = 0;
    public static final int ACTION_COINTOSS = 1;
    public static final int ACTION_TRADE = 2;
    public static final int ACTION_PAY = 3;
    public static final int ACTION_PARTY_INVITE = 4;

    private QuickActionWireCodec() {}

    public enum ResultCode {
        EXECUTED(0),
        UNAVAILABLE(1),
        TOO_FAR(2),
        BLOCKED(3),
        COMBAT(4),
        RESTRICTED(5),
        EXPIRED(6);

        private final int wire;

        ResultCode(int wire) {
            this.wire = wire;
        }

        public int wire() {
            return wire;
        }

        public static ResultCode fromWire(int wire) {
            for (ResultCode code : values()) {
                if (code.wire == wire) {
                    return code;
                }
            }
            throw new IllegalArgumentException("result code out of range: " + wire);
        }
    }

    public record OpenSessionMessage(
            long sessionId, UUID targetUuid, String targetName, int capabilities) {}

    public record ResultMessage(long sessionId, ResultCode code) {}

    public record OpenRequestMessage(int targetEntityId, UUID targetUuid) {}

    public record ActionRequestMessage(long sessionId, int action) {}

    // ------------------------------------------------------------------ encode

    public static byte[] encodeOpenSession(
            long sessionId, UUID targetUuid, String targetName, int capabilities) {
        if (targetUuid == null) {
            throw new IllegalArgumentException("targetUuid must not be null");
        }
        if (capabilities < 0 || capabilities > 0x1F) {
            throw new IllegalArgumentException("capabilities out of range: " + capabilities);
        }
        byte[] name = OnboardingWireCodec.encodeString(targetName, MAX_NAME_BYTES);
        ByteBuffer body = ByteBuffer.allocate(1 + 8 + 16 + name.length + 1);
        body.put((byte) TYPE_OPEN_SESSION);
        body.putLong(sessionId);
        body.putLong(targetUuid.getMostSignificantBits());
        body.putLong(targetUuid.getLeastSignificantBits());
        body.put(name);
        body.put((byte) capabilities);
        return OnboardingWireCodec.frame(
                MAGIC_S2C, body.array(), MAX_S2C_BYTES);
    }

    public static byte[] encodeResult(long sessionId, ResultCode code) {
        if (code == null) {
            throw new IllegalArgumentException("code must not be null");
        }
        ByteBuffer body = ByteBuffer.allocate(1 + 8 + 1);
        body.put((byte) TYPE_RESULT);
        body.putLong(sessionId);
        body.put((byte) code.wire());
        return OnboardingWireCodec.frame(MAGIC_S2C, body.array(), MAX_S2C_BYTES);
    }

    public static byte[] encodeOpenRequest(int targetEntityId, UUID targetUuid) {
        if (targetUuid == null) {
            throw new IllegalArgumentException("targetUuid must not be null");
        }
        ByteBuffer body = ByteBuffer.allocate(1 + 4 + 16);
        body.put((byte) TYPE_OPEN_REQUEST);
        body.putInt(targetEntityId);
        body.putLong(targetUuid.getMostSignificantBits());
        body.putLong(targetUuid.getLeastSignificantBits());
        return OnboardingWireCodec.frame(MAGIC_C2S, body.array(), MAX_C2S_BYTES);
    }

    public static byte[] encodeActionRequest(long sessionId, int action) {
        if (action < 0 || action > 4) {
            throw new IllegalArgumentException("action out of range: " + action);
        }
        ByteBuffer body = ByteBuffer.allocate(1 + 8 + 1);
        body.put((byte) TYPE_ACTION_REQUEST);
        body.putLong(sessionId);
        body.put((byte) action);
        return OnboardingWireCodec.frame(MAGIC_C2S, body.array(), MAX_C2S_BYTES);
    }

    // ------------------------------------------------------------------ decode

    public static OpenSessionMessage decodeOpenSession(byte[] frameBytes) {
        OnboardingWireCodec.Cursor cursor =
                new OnboardingWireCodec.Cursor(
                        OnboardingWireCodec.body(frameBytes, MAGIC_S2C, MAX_S2C_BYTES));
        if (cursor.u8() != TYPE_OPEN_SESSION) {
            throw new IllegalArgumentException("not an OPEN_SESSION");
        }
        long sessionId = cursor.u64();
        UUID targetUuid = readUuid(cursor);
        String name = cursor.string(MAX_NAME_BYTES);
        int capabilities = cursor.u8();
        if (capabilities > 0x1F) {
            throw new IllegalArgumentException("capabilities out of range: " + capabilities);
        }
        cursor.requireEnd();
        return new OpenSessionMessage(sessionId, targetUuid, name, capabilities);
    }

    public static ResultMessage decodeResult(byte[] frameBytes) {
        OnboardingWireCodec.Cursor cursor =
                new OnboardingWireCodec.Cursor(
                        OnboardingWireCodec.body(frameBytes, MAGIC_S2C, MAX_S2C_BYTES));
        if (cursor.u8() != TYPE_RESULT) {
            throw new IllegalArgumentException("not a RESULT");
        }
        long sessionId = cursor.u64();
        ResultCode code = ResultCode.fromWire(cursor.u8());
        cursor.requireEnd();
        return new ResultMessage(sessionId, code);
    }

    /** Returns an {@link OpenRequestMessage} or {@link ActionRequestMessage}. */
    public static Object decodeC2S(byte[] frameBytes) {
        OnboardingWireCodec.Cursor cursor =
                new OnboardingWireCodec.Cursor(
                        OnboardingWireCodec.body(frameBytes, MAGIC_C2S, MAX_C2S_BYTES));
        int type = cursor.u8();
        if (type == TYPE_OPEN_REQUEST) {
            int entityId = cursor.u32();
            UUID uuid = readUuid(cursor);
            cursor.requireEnd();
            return new OpenRequestMessage(entityId, uuid);
        }
        if (type == TYPE_ACTION_REQUEST) {
            long sessionId = cursor.u64();
            int action = cursor.u8();
            if (action < 0 || action > 4) {
                throw new IllegalArgumentException("action out of range: " + action);
            }
            cursor.requireEnd();
            return new ActionRequestMessage(sessionId, action);
        }
        throw new IllegalArgumentException("unknown quick_action c2s type: " + type);
    }

    private static UUID readUuid(OnboardingWireCodec.Cursor cursor) {
        long msb = cursor.u64();
        long lsb = cursor.u64();
        return new UUID(msb, lsb);
    }
}
