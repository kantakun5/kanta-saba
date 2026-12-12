package dev.fugu.companion.client.boss;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.util.Optional;
import java.util.UUID;

/**
 * Strict binary codec for the {@code fugu:boss_render_s2c} ({@code FBR1} v1) channel.
 * Uses big-endian {@link DataInputStream}/{@link DataOutputStream} framing and defensively
 * rejects malformed packets, unknown versions, NaN/Infinity values, and oversized strings.
 */
public final class BossRenderProtocolCodec {
    public static final String CHANNEL_ID = BossRenderSnapshot.CHANNEL_ID;
    public static final byte[] MAGIC_BYTES = {'F', 'B', 'R', '1'};
    public static final int PROTOCOL_VERSION = BossRenderSnapshot.VERSION;
    public static final int KIND_CLEAR = 0;
    public static final int KIND_STATE = 1;
    public static final int HEADER_BYTES = 6;
    public static final int MAX_PAYLOAD_BYTES = 2048;
    public static final int MAX_STRING_LENGTH = 128;
    public static final int MAX_PHASE = 16;
    public static final int MAX_MOTION_ID = 31;

    private BossRenderProtocolCodec() {}

    public static byte[] encodeClear() {
        return encode(BossRenderSnapshot.cleared());
    }

    public static byte[] encode(BossRenderSnapshot snapshot) {
        if (snapshot == null) {
            throw new IllegalArgumentException("snapshot must not be null");
        }
        try {
            ByteArrayOutputStream baos = new ByteArrayOutputStream(snapshot.active() ? 160 : HEADER_BYTES);
            DataOutputStream out = new DataOutputStream(baos);
            out.write(MAGIC_BYTES);
            out.writeByte(PROTOCOL_VERSION);
            if (!snapshot.active()) {
                out.writeByte(KIND_CLEAR);
                out.flush();
                return baos.toByteArray();
            }

            UUID entityUuid = snapshot.entityUuid();
            if (entityUuid == null) {
                throw new IllegalArgumentException("active snapshot requires non-null entityUuid");
            }
            validateString("bossId", snapshot.bossId());
            validateString("displayName", snapshot.displayName());
            validateString("subtitle", snapshot.subtitle());
            validateFinite("x", snapshot.x());
            validateFinite("y", snapshot.y());
            validateFinite("z", snapshot.z());
            validateFinite("yawDeg", snapshot.yawDeg());
            validateFinite("speed", snapshot.speed());
            validateFinite("currentHp", snapshot.currentHp());
            validateFinite("maxHp", snapshot.maxHp());
            validateFinite("targetX", snapshot.targetX());
            validateFinite("targetY", snapshot.targetY());
            validateFinite("targetZ", snapshot.targetZ());
            validateFinite("cameraShake", snapshot.cameraShake());
            if (snapshot.maxHp() <= 0.0 || snapshot.currentHp() < 0.0) {
                throw new IllegalArgumentException("invalid HP bounds");
            }
            if (snapshot.speed() < 0.0f || snapshot.cameraShake() < 0.0f) {
                throw new IllegalArgumentException("speed and cameraShake must be non-negative");
            }
            if (snapshot.phase() < 1 || snapshot.phase() > MAX_PHASE) {
                throw new IllegalArgumentException("phase out of range: " + snapshot.phase());
            }
            if (snapshot.motionId() < 0 || snapshot.motionId() > MAX_MOTION_ID) {
                throw new IllegalArgumentException("motionId out of range: " + snapshot.motionId());
            }
            if (snapshot.motionElapsedMs() < 0 || snapshot.motionDurationMs() < 0) {
                throw new IllegalArgumentException("motion timing must be non-negative");
            }

            out.writeByte(KIND_STATE);
            out.writeLong(entityUuid.getMostSignificantBits());
            out.writeLong(entityUuid.getLeastSignificantBits());
            out.writeUTF(snapshot.bossId());
            out.writeUTF(snapshot.displayName());
            out.writeUTF(snapshot.subtitle());
            out.writeDouble(snapshot.x());
            out.writeDouble(snapshot.y());
            out.writeDouble(snapshot.z());
            out.writeFloat(snapshot.yawDeg());
            out.writeFloat(snapshot.speed());
            out.writeDouble(snapshot.currentHp());
            out.writeDouble(snapshot.maxHp());
            out.writeByte(snapshot.phase());
            out.writeByte(snapshot.motionId());
            out.writeInt(snapshot.motionElapsedMs());
            out.writeInt(snapshot.motionDurationMs());
            out.writeDouble(snapshot.targetX());
            out.writeDouble(snapshot.targetY());
            out.writeDouble(snapshot.targetZ());
            out.writeFloat(snapshot.cameraShake());
            out.writeByte(snapshot.flags() & 0xFF);
            out.writeInt(snapshot.eventSeq());
            out.flush();

            byte[] encoded = baos.toByteArray();
            if (encoded.length > MAX_PAYLOAD_BYTES) {
                throw new IllegalArgumentException("payload exceeds max size: " + encoded.length);
            }
            return encoded;
        } catch (IOException ex) {
            throw new IllegalArgumentException("failed to encode FBR1 packet", ex);
        }
    }

    public static Optional<BossRenderSnapshot> decode(byte[] payload) {
        if (payload == null || payload.length < HEADER_BYTES || payload.length > MAX_PAYLOAD_BYTES) {
            return Optional.empty();
        }
        for (int i = 0; i < MAGIC_BYTES.length; i++) {
            if (payload[i] != MAGIC_BYTES[i]) {
                return Optional.empty();
            }
        }
        int version = Byte.toUnsignedInt(payload[4]);
        if (version != PROTOCOL_VERSION) {
            return Optional.empty();
        }
        int kind = Byte.toUnsignedInt(payload[5]);
        if (kind == KIND_CLEAR) {
            return payload.length == HEADER_BYTES
                    ? Optional.of(BossRenderSnapshot.cleared())
                    : Optional.empty();
        }
        if (kind != KIND_STATE) {
            return Optional.empty();
        }

        try (DataInputStream in =
                new DataInputStream(
                        new ByteArrayInputStream(payload, HEADER_BYTES, payload.length - HEADER_BYTES))) {
            long uuidMost = in.readLong();
            long uuidLeast = in.readLong();
            String bossId = readBoundedUtf(in);
            String displayName = readBoundedUtf(in);
            String subtitle = readBoundedUtf(in);
            if (bossId == null || displayName == null || subtitle == null) {
                return Optional.empty();
            }

            double x = in.readDouble();
            double y = in.readDouble();
            double z = in.readDouble();
            float yawDeg = in.readFloat();
            float speed = in.readFloat();
            double currentHp = in.readDouble();
            double maxHp = in.readDouble();
            int phase = in.readUnsignedByte();
            int motionId = in.readUnsignedByte();
            int motionElapsedMs = in.readInt();
            int motionDurationMs = in.readInt();
            double targetX = in.readDouble();
            double targetY = in.readDouble();
            double targetZ = in.readDouble();
            float cameraShake = in.readFloat();
            int flags = in.readUnsignedByte();
            int eventSeq = in.readInt();

            if (in.available() != 0) {
                return Optional.empty();
            }

            if (!isFinite(x) || !isFinite(y) || !isFinite(z)
                    || !isFinite(yawDeg) || !isFinite(speed)
                    || !isFinite(currentHp) || !isFinite(maxHp)
                    || !isFinite(targetX) || !isFinite(targetY) || !isFinite(targetZ)
                    || !isFinite(cameraShake)) {
                return Optional.empty();
            }
            if (maxHp <= 0.0 || currentHp < 0.0 || speed < 0.0f || cameraShake < 0.0f) {
                return Optional.empty();
            }
            if (phase < 1 || phase > MAX_PHASE || motionId < 0 || motionId > MAX_MOTION_ID) {
                return Optional.empty();
            }
            if (motionElapsedMs < 0 || motionDurationMs < 0) {
                return Optional.empty();
            }

            return Optional.of(
                    new BossRenderSnapshot(
                            true,
                            new UUID(uuidMost, uuidLeast),
                            bossId,
                            displayName,
                            subtitle,
                            x,
                            y,
                            z,
                            yawDeg,
                            speed,
                            currentHp,
                            maxHp,
                            phase,
                            motionId,
                            motionElapsedMs,
                            motionDurationMs,
                            targetX,
                            targetY,
                            targetZ,
                            cameraShake,
                            flags,
                            eventSeq));
        } catch (IOException ex) {
            return Optional.empty();
        }
    }

    private static String readBoundedUtf(DataInputStream in) throws IOException {
        String value = in.readUTF();
        if (value.length() > MAX_STRING_LENGTH) {
            return null;
        }
        return value;
    }

    private static void validateString(String field, String value) {
        if (value != null && value.length() > MAX_STRING_LENGTH) {
            throw new IllegalArgumentException(field + " exceeds max length " + MAX_STRING_LENGTH);
        }
    }

    private static void validateFinite(String field, double value) {
        if (!Double.isFinite(value)) {
            throw new IllegalArgumentException(field + " must be finite");
        }
    }

    private static boolean isFinite(double value) {
        return Double.isFinite(value);
    }

    private static boolean isFinite(float value) {
        return Float.isFinite(value);
    }
}
