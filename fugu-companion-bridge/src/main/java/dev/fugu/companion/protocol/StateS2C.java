package dev.fugu.companion.protocol;

import java.nio.ByteBuffer;
import java.util.Objects;

public record StateS2C(
        long sequence,
        double tps,
        double mspt,
        String currencyId,
        long balanceMinor,
        int amountContractVersion,
        int displayMetadataVersion) {

    public StateS2C {
        Objects.requireNonNull(currencyId, "currencyId");
        if (sequence < 0) {
            throw new IllegalArgumentException("sequence must be >= 0");
        }
        if (amountContractVersion < 1 || displayMetadataVersion < 1) {
            throw new IllegalArgumentException("metadata versions must be >= 1");
        }
    }

    public byte[] encode() {
        ByteBuffer buffer = ProtocolCodecs.allocate(256);
        ProtocolCodecs.writeHeader(buffer, CompanionChannel.STATE_S2C);
        buffer.putLong(sequence);
        buffer.putLong(Double.doubleToLongBits(tps));
        buffer.putLong(Double.doubleToLongBits(mspt));
        ProtocolCodecs.writeString(buffer, currencyId);
        buffer.putLong(balanceMinor);
        buffer.putInt(amountContractVersion);
        buffer.putInt(displayMetadataVersion);
        buffer.flip();
        byte[] out = new byte[buffer.remaining()];
        buffer.get(out);
        return out;
    }

    public static StateS2C decode(byte[] bytes) {
        ByteBuffer buffer = ByteBuffer.wrap(bytes);
        CompanionChannel channel = ProtocolCodecs.readHeader(buffer);
        if (channel != CompanionChannel.STATE_S2C) {
            throw new IllegalArgumentException("Expected STATE_S2C, got " + channel);
        }
        long sequence = buffer.getLong();
        double tps = Double.longBitsToDouble(buffer.getLong());
        double mspt = Double.longBitsToDouble(buffer.getLong());
        String currencyId = ProtocolCodecs.readString(buffer);
        long balanceMinor = buffer.getLong();
        int amountContractVersion = buffer.getInt();
        int displayMetadataVersion = buffer.getInt();
        return new StateS2C(
                sequence, tps, mspt, currencyId, balanceMinor, amountContractVersion, displayMetadataVersion);
    }
}
