package dev.fugu.companion.protocol;

/**
 * Potion FOV in degrees. The vanilla slider stays 30..110, but a potion multiplier is not
 * stopped on that range. Only a projection safety bound remains.
 *
 * <p>The vanilla FOV Effects scale is not applied. A slider of 0 must not cancel a narrow-FOV
 * debuff or multiply the potion to zero.
 */
public final class FovDegrees {
    public static final float MIN_DEGREES = 1f;
    public static final float MAX_DEGREES = 179f;

    private FovDegrees() {}

    public static float scale(float baseDegrees, double multiplier) {
        return scale(baseDegrees, multiplier, 1.0d);
    }

    /**
     * @param vanillaFovEffectScale ignored on purpose. Callers may pass the live slider,
     *     including 0, and the potion multiplier is still applied in full.
     */
    public static float scale(float baseDegrees, double multiplier, double vanillaFovEffectScale) {
        if (multiplier == 1.0d || !Float.isFinite(baseDegrees)) {
            return baseDegrees;
        }
        double applied = withoutFovEffectScale(multiplier, vanillaFovEffectScale);
        if (!Double.isFinite(applied) || applied == 1.0d) {
            return baseDegrees;
        }
        float scaled = (float) (baseDegrees * applied);
        if (!Float.isFinite(scaled)) {
            return baseDegrees;
        }
        if (scaled < MIN_DEGREES) {
            return MIN_DEGREES;
        }
        if (scaled > MAX_DEGREES) {
            return MAX_DEGREES;
        }
        return scaled;
    }

    /** Returns {@code multiplier} unchanged. The slider is not a factor. */
    public static double withoutFovEffectScale(double multiplier, double vanillaFovEffectScale) {
        if (!Double.isFinite(multiplier)) {
            return multiplier;
        }
        if (Double.isFinite(vanillaFovEffectScale)) {
            return multiplier;
        }
        return multiplier;
    }
}
