package dev.fugu.companion.protocol;

import java.nio.ByteBuffer;

/**
 * Server to client FOV signal. Multiplier is relative to 1.0 and clamped to [0.6, 1.4].
 * {@code multiplier == 1.0} or {@code holdTicks == 0} means return to normal.
 */
public record FovS2C(double multiplier, int fadeInTicks, int holdTicks, int fadeOutTicks) {
    public static final String FEATURE = "fov";
    public static final double MIN_MULTIPLIER = 0.6d;
    public static final double MAX_MULTIPLIER = 1.4d;
    public static final int MAX_FADE_TICKS = 100;
    public static final int MAX_HOLD_TICKS = 20 * 600;
    public static final int DEFAULT_FADE_TICKS = 10;

    public FovS2C {
        multiplier = clampMultiplier(multiplier);
        fadeInTicks = clampFade(fadeInTicks);
        holdTicks = clampHold(holdTicks);
        fadeOutTicks = clampFade(fadeOutTicks);
    }

    public boolean reset() {
        return multiplier == 1.0d || holdTicks == 0;
    }

    public byte[] encode() {
        ByteBuffer buffer = ProtocolCodecs.allocate(64);
        ProtocolCodecs.writeHeader(buffer, CompanionChannel.FOV_S2C);
        buffer.putLong(Double.doubleToLongBits(multiplier));
        buffer.putInt(fadeInTicks);
        buffer.putInt(holdTicks);
        buffer.putInt(fadeOutTicks);
        buffer.flip();
        byte[] out = new byte[buffer.remaining()];
        buffer.get(out);
        return out;
    }

    public static FovS2C decode(byte[] bytes) {
        ByteBuffer buffer = ByteBuffer.wrap(bytes);
        CompanionChannel channel = ProtocolCodecs.readHeader(buffer);
        if (channel != CompanionChannel.FOV_S2C) {
            throw new IllegalArgumentException("Expected FOV_S2C, got " + channel);
        }
        double multiplier = Double.longBitsToDouble(buffer.getLong());
        int fadeInTicks = buffer.getInt();
        int holdTicks = buffer.getInt();
        int fadeOutTicks = buffer.getInt();
        return new FovS2C(multiplier, fadeInTicks, holdTicks, fadeOutTicks);
    }

    public static double clampMultiplier(double multiplier) {
        if (!Double.isFinite(multiplier)) {
            return 1.0d;
        }
        return Math.max(MIN_MULTIPLIER, Math.min(MAX_MULTIPLIER, multiplier));
    }

    public static int clampFade(int ticks) {
        if (ticks < 0) {
            return 0;
        }
        return Math.min(MAX_FADE_TICKS, ticks);
    }

    public static int clampHold(int ticks) {
        if (ticks < 0) {
            return 0;
        }
        return Math.min(MAX_HOLD_TICKS, ticks);
    }
}
