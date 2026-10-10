package dev.fugu.companion.protocol;

import java.nio.ByteBuffer;
import java.util.List;
import java.util.Objects;

public record HelloS2C(
        int protocolMin,
        int protocolMax,
        List<String> requiredFeatures,
        String acceptedClientContractId,
        long nonce,
        int timeoutMillis,
        String deploymentIdDiagnostic) {

    public HelloS2C {
        requiredFeatures = List.copyOf(Objects.requireNonNull(requiredFeatures, "requiredFeatures"));
        Objects.requireNonNull(acceptedClientContractId, "acceptedClientContractId");
        Objects.requireNonNull(deploymentIdDiagnostic, "deploymentIdDiagnostic");
        if (protocolMin < 0 || protocolMax < protocolMin) {
            throw new IllegalArgumentException("Invalid protocol range");
        }
        if (timeoutMillis <= 0) {
            throw new IllegalArgumentException("timeoutMillis must be positive");
        }
    }

    public byte[] encode() {
        ByteBuffer buffer = ProtocolCodecs.allocate(1024);
        ProtocolCodecs.writeHeader(buffer, CompanionChannel.HELLO_S2C);
        buffer.putShort((short) protocolMin);
        buffer.putShort((short) protocolMax);
        ProtocolCodecs.writeStringList(buffer, requiredFeatures);
        ProtocolCodecs.writeString(buffer, acceptedClientContractId);
        buffer.putLong(nonce);
        buffer.putInt(timeoutMillis);
        ProtocolCodecs.writeString(buffer, deploymentIdDiagnostic);
        buffer.flip();
        byte[] out = new byte[buffer.remaining()];
        buffer.get(out);
        return out;
    }

    public static HelloS2C decode(byte[] bytes) {
        ByteBuffer buffer = ByteBuffer.wrap(bytes);
        CompanionChannel channel = ProtocolCodecs.readHeader(buffer);
        if (channel != CompanionChannel.HELLO_S2C) {
            throw new IllegalArgumentException("Expected HELLO_S2C, got " + channel);
        }
        int protocolMin = Short.toUnsignedInt(buffer.getShort());
        int protocolMax = Short.toUnsignedInt(buffer.getShort());
        List<String> requiredFeatures = ProtocolCodecs.readStringList(buffer);
        String acceptedClientContractId = ProtocolCodecs.readString(buffer);
        long nonce = buffer.getLong();
        int timeoutMillis = buffer.getInt();
        String deploymentIdDiagnostic = ProtocolCodecs.readString(buffer);
        return new HelloS2C(
                protocolMin,
                protocolMax,
                requiredFeatures,
                acceptedClientContractId,
                nonce,
                timeoutMillis,
                deploymentIdDiagnostic);
    }
}
