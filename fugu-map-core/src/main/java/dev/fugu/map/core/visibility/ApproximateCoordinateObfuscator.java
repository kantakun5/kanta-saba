package dev.fugu.map.core.visibility;

import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.util.Objects;
import java.util.OptionalDouble;
import java.util.UUID;
import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;

/**
 * Daily, per-player/per-world HMAC origin-offset 100m grid obfuscation.
 * Offsets are derived in 0..99 independently for X and Z (domain separation
 * {@code ":x"} / {@code ":z"}), so the grid origin differs per player, world
 * and epoch day. Y is never published.
 */
public final class ApproximateCoordinateObfuscator {
    public static final double CELL_SIZE = 100.0;
    public static final int MIN_SALT_BYTES = 16;

    public record Offsets(int offsetX, int offsetZ) {
        public Offsets {
            if (offsetX < 0 || offsetX > 99) {
                throw new IllegalArgumentException("offsetX out of range 0..99: " + offsetX);
            }
            if (offsetZ < 0 || offsetZ > 99) {
                throw new IllegalArgumentException("offsetZ out of range 0..99: " + offsetZ);
            }
        }
    }

    /** Snapped centre of the 100m cell; Y is intentionally never exposed. */
    public record ApproximatePoint(double snappedX, double snappedZ) {
        /** Y is never published for APPROXIMATE viewers. */
        public OptionalDouble y() {
            return OptionalDouble.empty();
        }

        public double yOrNaN() {
            return Double.NaN;
        }
    }

    private final byte[] dailySalt;

    public ApproximateCoordinateObfuscator(byte[] dailySalt) {
        Objects.requireNonNull(dailySalt, "dailySalt");
        if (dailySalt.length < MIN_SALT_BYTES) {
            throw new IllegalArgumentException("dailySalt must be at least " + MIN_SALT_BYTES + " bytes");
        }
        this.dailySalt = dailySalt.clone();
    }

    public Offsets offsets(UUID playerUuid, String worldName, long epochDay) {
        Objects.requireNonNull(playerUuid, "playerUuid");
        Objects.requireNonNull(worldName, "worldName");
        if (epochDay < 0) {
            throw new IllegalArgumentException("epochDay must be >= 0: " + epochDay);
        }
        int offsetX = deriveOffset(playerUuid, worldName, epochDay, "x");
        int offsetZ = deriveOffset(playerUuid, worldName, epochDay, "z");
        return new Offsets(offsetX, offsetZ);
    }

    private int deriveOffset(UUID playerUuid, String worldName, long epochDay, String axis) {
        String message = playerUuid + ":" + worldName + ":" + epochDay + ":" + axis;
        byte[] digest = hmac(message.getBytes(StandardCharsets.UTF_8));
        long value = 0;
        for (int i = 0; i < 8; i++) {
            value = (value << 8) | (digest[i] & 0xFFL);
        }
        return (int) Long.remainderUnsigned(value, 100L);
    }

    private byte[] hmac(byte[] data) {
        try {
            Mac mac = Mac.getInstance("HmacSHA256");
            mac.init(new SecretKeySpec(dailySalt, "HmacSHA256"));
            return mac.doFinal(data);
        } catch (GeneralSecurityException e) {
            throw new IllegalStateException("HmacSHA256 unavailable", e);
        }
    }

    /** Exact cell-centre formula: {@code floor((c + offset) / 100) * 100 - offset + 50}. */
    public static double snapWithOffset(double coord, int offset) {
        if (!Double.isFinite(coord)) {
            throw new IllegalArgumentException("coordinate must be finite: " + coord);
        }
        if (offset < 0 || offset > 99) {
            throw new IllegalArgumentException("offset out of range 0..99: " + offset);
        }
        return Math.floor((coord + offset) / 100.0) * 100.0 - offset + 50.0;
    }

    public ApproximatePoint snap(UUID playerUuid, String worldName, long epochDay, double x, double z) {
        if (!Double.isFinite(x)) {
            throw new IllegalArgumentException("x must be finite: " + x);
        }
        if (!Double.isFinite(z)) {
            throw new IllegalArgumentException("z must be finite: " + z);
        }
        Offsets offsets = offsets(playerUuid, worldName, epochDay);
        return new ApproximatePoint(snapWithOffset(x, offsets.offsetX()), snapWithOffset(z, offsets.offsetZ()));
    }

    /** Alias used by TAB-coordinate bridges. */
    public ApproximatePoint approximate(UUID playerUuid, String worldName, long epochDay, double x, double z) {
        return snap(playerUuid, worldName, epochDay, x, z);
    }
}
