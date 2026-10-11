package dev.fugu.soundboard;

/**
 * Instrument swapped onto an assigned goat horn so the client does not play the vanilla horn.
 *
 * <p>Minecraft 26.2's instrument codec requires a positive range and use duration
 * ({@code ExtraCodecs.POSITIVE_FLOAT}). {@link InstrumentItem}-equivalent playback uses
 * {@code volume = range / 16}. {@link Float#MIN_VALUE} divided by 16 underflows to {@code 0},
 * and the client sound engine skips a sound whose volume is exactly 0. The same tiny duration
 * floors to 0 cooldown ticks ({@code floor(duration * 20) == 0}).
 */
public final class SilentHorn {
    public static final String NAMESPACE = "fugu";
    public static final String PATH = "silent_horn";
    public static final String KEY = NAMESPACE + ":" + PATH;
    public static final float RANGE = Float.MIN_VALUE;
    public static final float DURATION = Float.MIN_VALUE;

    private SilentHorn() {}

    public static boolean clientVolumeUnderflowsToZero() {
        return RANGE / 16.0f == 0.0f;
    }

    public static boolean cooldownTicksFloorToZero() {
        return Math.floor(DURATION * 20.0f) == 0.0d;
    }

    public static boolean isSilentKey(String instrumentKey) {
        return KEY.equals(instrumentKey);
    }
}
