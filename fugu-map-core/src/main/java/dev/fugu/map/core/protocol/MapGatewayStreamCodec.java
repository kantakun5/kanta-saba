package dev.fugu.map.core.protocol;

import java.io.ByteArrayOutputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.util.Arrays;
import java.util.Objects;

/**
 * FMG1 v1 internal stream codec (Paper &lt;-&gt; Gateway loopback stream).
 * Layout: magic(4) version(1) op(1) sequence(8) timestampMs(8)
 * deploymentId(string) correlationId(string) nonceLen(4) nonce macLen(4) mac payloadLen(4) payload.
 * AUTH_CHALLENGE requires a 32-byte nonce and no MAC; AUTH_RESPONSE requires both;
 * every other op carries neither (nonce/MAC are channelled through MapGatewayHmacAuth).
 */
public final class MapGatewayStreamCodec {
    private MapGatewayStreamCodec() {
    }

    public enum GatewayOp {
        AUTH_CHALLENGE(1),
        AUTH_RESPONSE(2),
        FULL_SYNC(3),
        FULL_SYNC_ACK(4),
        DELTA_STATE(5),
        MESH_DELTA(6),
        HEARTBEAT(7),
        REVOCATION(8),
        RPC_REQUEST(9),
        RPC_RESPONSE(10);

        private final int code;

        GatewayOp(int code) {
            this.code = code;
        }

        public int code() {
            return code;
        }

        public static GatewayOp fromCode(int code) {
            for (GatewayOp op : values()) {
                if (op.code == code) {
                    return op;
                }
            }
            throw new IllegalArgumentException("Unknown FMG1 op code: " + code);
        }
    }

    public record Frame(GatewayOp op, long sequence, long timestampMs, String deploymentId, String correlationId,
            byte[] nonce, byte[] mac, byte[] payload) {
        public Frame {
            Objects.requireNonNull(op, "op");
            Objects.requireNonNull(deploymentId, "deploymentId");
            Objects.requireNonNull(correlationId, "correlationId");
            Objects.requireNonNull(nonce, "nonce");
            Objects.requireNonNull(mac, "mac");
            Objects.requireNonNull(payload, "payload");
            nonce = nonce.clone();
            mac = mac.clone();
            payload = payload.clone();
            if (sequence < 0) {
                throw new IllegalArgumentException("sequence must be >= 0: " + sequence);
            }
            if (timestampMs < 0) {
                throw new IllegalArgumentException("timestampMs must be >= 0: " + timestampMs);
            }
            MapProtocolConstants.checkStringLength(deploymentId, 128, "deploymentId");
            MapProtocolConstants.checkStringLength(correlationId, 128, "correlationId");
            if (deploymentId.isEmpty()) {
                throw new IllegalArgumentException("deploymentId must not be empty");
            }
            switch (op) {
                case AUTH_CHALLENGE -> {
                    if (nonce.length != 32) {
                        throw new IllegalArgumentException("AUTH_CHALLENGE nonce must be 32 bytes: " + nonce.length);
                    }
                    if (mac.length != 0) {
                        throw new IllegalArgumentException("AUTH_CHALLENGE must not carry a MAC");
                    }
                }
                case AUTH_RESPONSE -> {
                    if (nonce.length != 32) {
                        throw new IllegalArgumentException("AUTH_RESPONSE nonce must be 32 bytes: " + nonce.length);
                    }
                    if (mac.length != 32) {
                        throw new IllegalArgumentException("AUTH_RESPONSE MAC must be 32 bytes: " + mac.length);
                    }
                }
                default -> {
                    if (nonce.length != 0 || mac.length != 0) {
                        throw new IllegalArgumentException(op + " must not carry nonce/MAC (use auth ops)");
                    }
                }
            }
        }

        @Override
        public byte[] nonce() {
            return nonce.clone();
        }

        @Override
        public byte[] mac() {
            return mac.clone();
        }

        @Override
        public byte[] payload() {
            return payload.clone();
        }

        @Override
        public boolean equals(Object o) {
            if (this == o) {
                return true;
            }
            if (!(o instanceof Frame other)) {
                return false;
            }
            return op == other.op && sequence == other.sequence && timestampMs == other.timestampMs
                    && deploymentId.equals(other.deploymentId) && correlationId.equals(other.correlationId)
                    && Arrays.equals(nonce, other.nonce) && Arrays.equals(mac, other.mac)
                    && Arrays.equals(payload, other.payload);
        }

        @Override
        public int hashCode() {
            int h = Objects.hash(op, sequence, timestampMs, deploymentId, correlationId);
            h = 31 * h + Arrays.hashCode(nonce);
            h = 31 * h + Arrays.hashCode(mac);
            h = 31 * h + Arrays.hashCode(payload);
            return h;
        }
    }

    private static final int MAX_STRING_BYTES = 512;

    public static byte[] encode(Frame frame) {
        Objects.requireNonNull(frame, "frame");
        if (frame.payload().length > MapProtocolConstants.MAX_FMG1_BYTES) {
            throw new IllegalArgumentException("FMG1 payload exceeds limit: " + frame.payload().length);
        }
        try {
            ByteArrayOutputStream baos = new ByteArrayOutputStream();
            DataOutputStream dos = new DataOutputStream(baos);
            dos.writeInt(MapProtocolConstants.MAGIC_FMG1);
            dos.writeByte(MapProtocolConstants.VERSION_1);
            dos.writeByte(frame.op().code());
            dos.writeLong(frame.sequence());
            dos.writeLong(frame.timestampMs());
            MapProtocolConstants.writeString(dos, frame.deploymentId(), MAX_STRING_BYTES, 128, "deploymentId");
            MapProtocolConstants.writeString(dos, frame.correlationId(), MAX_STRING_BYTES, 128, "correlationId");
            dos.writeInt(frame.nonce().length);
            dos.write(frame.nonce());
            dos.writeInt(frame.mac().length);
            dos.write(frame.mac());
            dos.writeInt(frame.payload().length);
            dos.write(frame.payload());
            dos.flush();
            byte[] out = baos.toByteArray();
            MapProtocolConstants.requireFrameWithinLimit(out, MapProtocolConstants.MAX_FMG1_BYTES, "FMG1");
            return out;
        } catch (IOException e) {
            throw new IllegalArgumentException("FMG1 encode failed", e);
        }
    }

    public static Frame decode(byte[] raw) {
        ByteBuffer buf = MapProtocolConstants.wrapChecked(raw, MapProtocolConstants.MAGIC_FMG1,
                MapProtocolConstants.MAX_FMG1_BYTES, "FMG1");
        MapProtocolConstants.requireRemaining(buf, 1 + 8 + 8, "FMG1 header");
        GatewayOp op = GatewayOp.fromCode(buf.get() & 0xFF);
        long seq = MapProtocolConstants.readLong(buf, "FMG1 sequence");
        long ts = MapProtocolConstants.readLong(buf, "FMG1 timestampMs");
        String deploymentId = MapProtocolConstants.readString(buf, MAX_STRING_BYTES, "FMG1 deploymentId");
        String correlationId = MapProtocolConstants.readString(buf, MAX_STRING_BYTES, "FMG1 correlationId");
        int nonceLen = MapProtocolConstants.readInt(buf, "FMG1 nonceLen");
        if (nonceLen < 0 || nonceLen > 32) {
            throw new IllegalArgumentException("FMG1 nonceLen out of range 0..32: " + nonceLen);
        }
        byte[] nonce = MapProtocolConstants.readBytes(buf, nonceLen, "FMG1 nonce");
        int macLen = MapProtocolConstants.readInt(buf, "FMG1 macLen");
        if (macLen < 0 || macLen > 32) {
            throw new IllegalArgumentException("FMG1 macLen out of range 0..32: " + macLen);
        }
        byte[] mac = MapProtocolConstants.readBytes(buf, macLen, "FMG1 mac");
        int payloadLen = MapProtocolConstants.readInt(buf, "FMG1 payloadLen");
        if (payloadLen < 0) {
            throw new IllegalArgumentException("FMG1 payloadLen negative: " + payloadLen);
        }
        byte[] payload = MapProtocolConstants.readBytes(buf, payloadLen, "FMG1 payload");
        MapProtocolConstants.requireExhausted(buf, "FMG1 frame");
        return new Frame(op, seq, ts, deploymentId, correlationId, nonce, mac, payload);
    }
}
