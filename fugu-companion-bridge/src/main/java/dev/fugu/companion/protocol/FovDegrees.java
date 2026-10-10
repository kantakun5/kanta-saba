package dev.fugu.companion.protocol;

/** Absolute rendered-FOV bounds applied when a Companion multiplier is active. */
public final class FovDegrees {
    public static final float MIN_DEGREES = 30f;
    public static final float MAX_DEGREES = 110f;

    private FovDegrees() {}

    public static float scale(float baseDegrees, double multiplier) {
        if (multiplier == 1.0d || !Float.isFinite(baseDegrees)) {
            return baseDegrees;
        }
        float scaled = (float) (baseDegrees * multiplier);
        if (!Float.isFinite(scaled)) {
            return baseDegrees;
        }
        return Math.max(MIN_DEGREES, Math.min(MAX_DEGREES, scaled));
    }
}
