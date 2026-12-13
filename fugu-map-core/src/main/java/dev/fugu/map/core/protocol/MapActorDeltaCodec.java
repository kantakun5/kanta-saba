package dev.fugu.map.core.protocol;

import java.io.ByteArrayOutputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.UUID;

/**
 * FMA2 v1 Web actor-delta codec (Gateway -&gt; Browser {@code /map/ws}, 10 Hz).
 * Header: magic(4) version(1) frameTimeMs(8) worldHash(8) actorCount(4).
 * Per actor (38 bytes): uuid(16) x/y/z float(12) yaw/pitch/headYaw quantized(3)
 * flags(2, big-endian unsigned) motionShortId(2, unsigned) motionProgress(1, 0..255)
 * heldItemShortId(2, unsigned).
 */
public final class MapActorDeltaCodec {
    private MapActorDeltaCodec() {
    }

    public static final int FLAG_SNEAKING = 0x0001;
    public static final int FLAG_DASHING = 0x0002;
    public static final int FLAG_SWIMMING = 0x0004;
    public static final int FLAG_FALL_FLYING = 0x0008;
    public static final int FLAG_RIDING = 0x0010;
    public static final int FLAG_SLIM_SKIN = 0x0020;
    public static final int FLAG_ON_GROUND = 0x0040;
    public static final int FLAG_SPRINTING = 0x0080;

    public static final int ACTOR_BYTES = 38;
    public static final int HEADER_BYTES = 4 + 1 + 8 + 8 + 4;

    public record ActorDelta(UUID uuid, float x, float y, float z, int yawQuantized, int pitchQuantized,
            int headYawQuantized, int flags, int motionShortId, int motionProgress, int heldItemShortId) {
        public ActorDelta {
            Objects.requireNonNull(uuid, "uuid");
            MapProtocolConstants.requireFinite(x, "actor x");
            MapProtocolConstants.requireFinite(y, "actor y");
            MapProtocolConstants.requireFinite(z, "actor z");
            checkByte(yawQuantized, "yawQuantized");
            checkByte(pitchQuantized, "pitchQuantized");
            checkByte(headYawQuantized, "headYawQuantized");
            if (flags < 0 || flags > 0xFFFF) {
                throw new IllegalArgumentException("flags out of unsigned-short range: " + flags);
            }
            if (motionShortId < 0 || motionShortId > 0xFFFF) {
                throw new IllegalArgumentException("motionShortId out of unsigned-short range: " + motionShortId);
            }
            checkByte(motionProgress, "motionProgress");
            if (heldItemShortId < 0 || heldItemShortId > 0xFFFF) {
                throw new IllegalArgumentException("heldItemShortId out of unsigned-short range: " + heldItemShortId);
            }
        }

        private static void checkByte(int v, String label) {
            if (v < 0 || v > 255) {
                throw new IllegalArgumentException(label + " out of range 0..255: " + v);
            }
        }

        public static ActorDelta of(UUID uuid, float x, float y, float z, float yawDegrees, float pitchDegrees,
                float headYawDegrees, int flags, int motionShortId, float motionProgress, int heldItemShortId) {
            MapProtocolConstants.requireFinite(motionProgress, "motionProgress");
            if (motionProgress < 0f || motionProgress > 1f) {
                throw new IllegalArgumentException("motionProgress must be 0..1: " + motionProgress);
            }
            return new ActorDelta(uuid, x, y, z, quantizeAngle(yawDegrees), quantizeAngle(pitchDegrees),
                    quantizeAngle(headYawDegrees), flags, motionShortId,
                    Math.round(motionProgress * 255f), heldItemShortId);
        }
    }

    public record Frame(long frameTimeMs, long worldHash, List<ActorDelta> actors) {
        public Frame {
            Objects.requireNonNull(actors, "actors");
            actors = List.copyOf(actors);
            if (frameTimeMs < 0) {
                throw new IllegalArgumentException("frameTimeMs must be >= 0: " + frameTimeMs);
            }
        }
    }

    /** Quantizes degrees (any finite value) to 0..255 over [0,360). */
    public static int quantizeAngle(float degrees) {
        MapProtocolConstants.requireFinite(degrees, "angle degrees");
        double normalized = degrees % 360.0;
        if (normalized < 0) {
            normalized += 360.0;
        }
        int q = (int) Math.floor(normalized / 360.0 * 256.0);
        return Math.min(255, Math.max(0, q));
    }

    public static double dequantizeAngle(int quantized) {
        if (quantized < 0 || quantized > 255) {
            throw new IllegalArgumentException("quantized angle out of range 0..255: " + quantized);
        }
        return quantized * 360.0 / 256.0;
    }

    public static byte[] encode(Frame frame) {
        Objects.requireNonNull(frame, "frame");
        try {
            ByteArrayOutputStream baos = new ByteArrayOutputStream();
            DataOutputStream dos = new DataOutputStream(baos);
            dos.writeInt(MapProtocolConstants.MAGIC_FMA2);
            dos.writeByte(MapProtocolConstants.VERSION_1);
            dos.writeLong(frame.frameTimeMs());
            dos.writeLong(frame.worldHash());
            dos.writeInt(frame.actors().size());
            for (ActorDelta a : frame.actors()) {
                MapProtocolConstants.writeUuid(dos, a.uuid());
                dos.writeFloat(a.x());
                dos.writeFloat(a.y());
                dos.writeFloat(a.z());
                dos.writeByte(a.yawQuantized());
                dos.writeByte(a.pitchQuantized());
                dos.writeByte(a.headYawQuantized());
                dos.writeShort(a.flags());
                dos.writeShort(a.motionShortId());
                dos.writeByte(a.motionProgress());
                dos.writeShort(a.heldItemShortId());
            }
            dos.flush();
            byte[] out = baos.toByteArray();
            MapProtocolConstants.requireFrameWithinLimit(out, MapProtocolConstants.MAX_FMA2_BYTES, "FMA2");
            return out;
        } catch (IOException e) {
            throw new IllegalArgumentException("FMA2 encode failed", e);
        }
    }

    public static Frame decode(byte[] raw) {
        ByteBuffer buf = MapProtocolConstants.wrapChecked(raw, MapProtocolConstants.MAGIC_FMA2,
                MapProtocolConstants.MAX_FMA2_BYTES, "FMA2");
        long frameTimeMs = MapProtocolConstants.readLong(buf, "FMA2 frameTimeMs");
        long worldHash = MapProtocolConstants.readLong(buf, "FMA2 worldHash");
        int count = MapProtocolConstants.readInt(buf, "FMA2 actorCount");
        if (frameTimeMs < 0) {
            throw new IllegalArgumentException("FMA2 frameTimeMs must be >= 0: " + frameTimeMs);
        }
        if (count < 0) {
            throw new IllegalArgumentException("FMA2 actorCount negative: " + count);
        }
        // Exact-size check before allocation loop: prevents huge-count loops over truncated buffers.
        // Cast to long first: int multiplication overflows for counts such as 0x4000_0000.
        if ((long) count * ACTOR_BYTES != buf.remaining()) {
            throw new IllegalArgumentException("FMA2 actorCount " + count + " inconsistent with remaining bytes "
                    + buf.remaining() + " (trailing or truncated)");
        }
        List<ActorDelta> actors = new ArrayList<>(count);
        for (int i = 0; i < count; i++) {
            UUID uuid = MapProtocolConstants.readUuid(buf, "FMA2 actor uuid");
            float x = MapProtocolConstants.readFiniteFloat(buf, "actor x");
            float y = MapProtocolConstants.readFiniteFloat(buf, "actor y");
            float z = MapProtocolConstants.readFiniteFloat(buf, "actor z");
            int yaw = buf.get() & 0xFF;
            int pitch = buf.get() & 0xFF;
            int headYaw = buf.get() & 0xFF;
            int flags = buf.getShort() & 0xFFFF;
            int motionId = buf.getShort() & 0xFFFF;
            int progress = buf.get() & 0xFF;
            int held = buf.getShort() & 0xFFFF;
            actors.add(new ActorDelta(uuid, x, y, z, yaw, pitch, headYaw, flags, motionId, progress, held));
        }
        MapProtocolConstants.requireExhausted(buf, "FMA2 frame");
        return new Frame(frameTimeMs, worldHash, actors);
    }
}
