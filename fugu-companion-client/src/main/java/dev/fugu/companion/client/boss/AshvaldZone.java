package dev.fugu.companion.client.boss;

import java.nio.ByteBuffer;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

/** One server-anchored FAZ1 danger area. Only interpolate the charge; impact is server-driven. */
public record AshvaldZone(
        Shape shape, double x, double y, double z, double dirX, double dirZ,
        double size, double secondary, int elapsedTicks, int durationTicks) {
    public enum Shape { CIRCLE, CONE, LINE, DONUT }

    public record Frame(UUID bossId, List<AshvaldZone> zones, long receivedMs) {}

    public float progress(long sincePacketMs) {
        return Math.clamp((elapsedTicks + Math.max(0L, sincePacketMs) / 50f) / durationTicks, 0f, 1f);
    }

    public static Optional<Frame> decode(byte[] bytes, long nowMs) {
        if (bytes == null || bytes.length < 21) {
            return Optional.empty();
        }
        ByteBuffer in = ByteBuffer.wrap(bytes);
        if (in.getInt() != 0x46415A31) {
            return Optional.empty();
        }
        UUID id = new UUID(in.getLong(), in.getLong());
        int count = Byte.toUnsignedInt(in.get());
        if (count > 32 || in.remaining() != count * 61) {
            return Optional.empty();
        }
        List<AshvaldZone> zones = new ArrayList<>(count);
        for (int i = 0; i < count; i++) {
            int kind = Byte.toUnsignedInt(in.get());
            double x = in.getDouble(), y = in.getDouble(), z = in.getDouble();
            double dx = in.getDouble(), dz = in.getDouble();
            double length = Math.hypot(dx, dz);
            double size = in.getDouble(), secondary = in.getDouble();
            int elapsed = Short.toUnsignedInt(in.getShort());
            int duration = Short.toUnsignedInt(in.getShort());
            if (kind >= Shape.values().length || !Double.isFinite(length) || length < 1e-6
                    || !(Math.abs(x) <= 30_000_000 && Math.abs(z) <= 30_000_000 && Math.abs(y) <= 32_768)
                    || !(size > 0 && size <= 64) || duration == 0 || elapsed > duration) {
                return Optional.empty();
            }
            Shape shape = Shape.values()[kind];
            boolean valid = switch (shape) {
                case CIRCLE -> secondary == 0;
                case CONE -> secondary > 0 && secondary <= 180;
                case LINE -> secondary > 0 && secondary <= 64;
                case DONUT -> secondary > 0 && secondary < size;
            };
            if (!valid) {
                return Optional.empty();
            }
            zones.add(new AshvaldZone(shape, x, y, z, dx / length, dz / length, size, secondary, elapsed, duration));
        }
        return Optional.of(new Frame(id, List.copyOf(zones), nowMs));
    }
}
