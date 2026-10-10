package dev.fugu.companion.protocol;

import java.nio.ByteBuffer;
import java.util.Objects;

public record ActionC2S(
        long sequence,
        String actionId,
        long sessionNonce,
        boolean clientDeclaredCoordsPresent,
        double clientDeclaredX,
        double clientDeclaredY,
        double clientDeclaredZ) {

    public static final String SHARE_COORDINATES = "share_coordinates";

    public ActionC2S {
        Objects.requireNonNull(actionId, "actionId");
        if (sequence < 0) {
            throw new IllegalArgumentException("sequence must be >= 0");
        }
    }

    public static ActionC2S shareCoordinates(long sequence, long sessionNonce) {
        return new ActionC2S(sequence, SHARE_COORDINATES, sessionNonce, false, 0, 0, 0);
    }

    /** Test helper: malformed client that tries to declare coordinates (server must ignore). */
    public static ActionC2S shareCoordinatesWithClientCoords(
            long sequence, long sessionNonce, double x, double y, double z) {
        return new ActionC2S(sequence, SHARE_COORDINATES, sessionNonce, true, x, y, z);
    }

    public byte[] encode() {
        ByteBuffer buffer = ProtocolCodecs.allocate(256);
        ProtocolCodecs.writeHeader(buffer, CompanionChannel.ACTION_C2S);
        buffer.putLong(sequence);
        ProtocolCodecs.writeString(buffer, actionId);
        buffer.putLong(sessionNonce);
        buffer.put((byte) (clientDeclaredCoordsPresent ? 1 : 0));
        buffer.putLong(Double.doubleToLongBits(clientDeclaredX));
        buffer.putLong(Double.doubleToLongBits(clientDeclaredY));
        buffer.putLong(Double.doubleToLongBits(clientDeclaredZ));
        buffer.flip();
        byte[] out = new byte[buffer.remaining()];
        buffer.get(out);
        return out;
    }

    public static ActionC2S decode(byte[] bytes) {
        ByteBuffer buffer = ByteBuffer.wrap(bytes);
        CompanionChannel channel = ProtocolCodecs.readHeader(buffer);
        if (channel != CompanionChannel.ACTION_C2S) {
            throw new IllegalArgumentException("Expected ACTION_C2S, got " + channel);
        }
        long sequence = buffer.getLong();
        String actionId = ProtocolCodecs.readString(buffer);
        long sessionNonce = buffer.getLong();
        boolean present = buffer.get() != 0;
        double x = Double.longBitsToDouble(buffer.getLong());
        double y = Double.longBitsToDouble(buffer.getLong());
        double z = Double.longBitsToDouble(buffer.getLong());
        return new ActionC2S(sequence, actionId, sessionNonce, present, x, y, z);
    }
}
