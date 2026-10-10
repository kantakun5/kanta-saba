package dev.fugu.companion.protocol;

import java.nio.ByteBuffer;
import java.util.List;
import java.util.Objects;

public record HelloC2S(
        int protocolMin,
        int protocolMax,
        String modVersion,
        List<String> features,
        String clientContractId,
        long serverNonce) {

    public HelloC2S {
        Objects.requireNonNull(modVersion, "modVersion");
        features = List.copyOf(Objects.requireNonNull(features, "features"));
        Objects.requireNonNull(clientContractId, "clientContractId");
        if (protocolMin < 0 || protocolMax < protocolMin) {
            throw new IllegalArgumentException("Invalid protocol range");
        }
    }

    public byte[] encode() {
        ByteBuffer buffer = ProtocolCodecs.allocate(1024);
        ProtocolCodecs.writeHeader(buffer, CompanionChannel.HELLO_C2S);
        buffer.putShort((short) protocolMin);
        buffer.putShort((short) protocolMax);
        ProtocolCodecs.writeString(buffer, modVersion);
        ProtocolCodecs.writeStringList(buffer, features);
        ProtocolCodecs.writeString(buffer, clientContractId);
        buffer.putLong(serverNonce);
        buffer.flip();
        byte[] out = new byte[buffer.remaining()];
        buffer.get(out);
        return out;
    }

    public static HelloC2S decode(byte[] bytes) {
        ByteBuffer buffer = ByteBuffer.wrap(bytes);
        CompanionChannel channel = ProtocolCodecs.readHeader(buffer);
        if (channel != CompanionChannel.HELLO_C2S) {
            throw new IllegalArgumentException("Expected HELLO_C2S, got " + channel);
        }
        int protocolMin = Short.toUnsignedInt(buffer.getShort());
        int protocolMax = Short.toUnsignedInt(buffer.getShort());
        String modVersion = ProtocolCodecs.readString(buffer);
        List<String> features = ProtocolCodecs.readStringList(buffer);
        String clientContractId = ProtocolCodecs.readString(buffer);
        long serverNonce = buffer.getLong();
        return new HelloC2S(protocolMin, protocolMax, modVersion, features, clientContractId, serverNonce);
    }
}
