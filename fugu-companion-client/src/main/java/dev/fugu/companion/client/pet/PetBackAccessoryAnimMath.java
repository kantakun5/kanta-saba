package dev.fugu.companion.client.pet;

import java.util.Locale;

/**
 * Pure-Java deterministic animation math for B-183 3D pet back accessories (land carriers, perch
 * cage, fairy lantern, and aquatic mini tank).
 */
public final class PetBackAccessoryAnimMath {

    public static final float MAX_SWIM_X_PIXELS = 1.25f;
    public static final float MAX_SWIM_Y_PIXELS = 0.75f;
    public static final float MAX_SWIM_Z_PIXELS = 0.65f;

    private static final double BLINK_PERIOD_TICKS = 90.0;
    private static final double BLINK_START_TICK = 42.0;
    private static final double BLINK_DURATION_TICKS = 3.0;
    private static final double EAR_PERIOD_TICKS = 70.0;
    private static final double EAR_START_TICK = 15.0;
    private static final double EAR_DURATION_TICKS = 6.0;
    private static final double[] BUBBLE_PHASES = {0.0, 0.27, 0.54, 0.81};

    private PetBackAccessoryAnimMath() {}

    public record PetMotionSample(
            float headYawRad,
            float headPitchRad,
            float earTwitchRad,
            float tailWagRad,
            float blinkScaleY,
            float swimX,
            float swimY,
            float swimZ,
            float swimYawRad,
            float finFlutterRad,
            float kelpSwayRad,
            float hoverY,
            float strapBounceY,
            float[] bubbleProgress) {

        public PetMotionSample {
            bubbleProgress = bubbleProgress == null ? new float[4] : bubbleProgress.clone();
        }
    }

    public static PetMotionSample sample(
            String carrierStyle,
            float ageTicks,
            float walkSpeed,
            boolean sneaking,
            boolean reduceMotion) {
        double ticks = Float.isFinite(ageTicks) ? ageTicks : 0.0;
        float safeWalk = Float.isFinite(walkSpeed) ? Math.max(0.0f, Math.min(1.5f, walkSpeed)) : 0.0f;
        float motionScale = reduceMotion ? 0.18f : 1.0f;
        String style = carrierStyle == null ? "" : carrierStyle.trim().toUpperCase(Locale.ROOT);

        float headYawRad = (float) (Math.sin(ticks * 0.045) * 0.16 * motionScale);
        float sneakPitch = sneaking ? 0.12f : 0.0f;
        float headPitchRad = (float) (Math.sin(ticks * 0.07 + 0.6) * 0.08 * motionScale + sneakPitch);

        float earTwitchRad = 0.0f;
        if (!reduceMotion) {
            double earPhase = positiveMod(ticks, EAR_PERIOD_TICKS);
            if (earPhase >= EAR_START_TICK && earPhase <= EAR_START_TICK + EAR_DURATION_TICKS) {
                double u = (earPhase - EAR_START_TICK) / EAR_DURATION_TICKS;
                earTwitchRad = (float) (Math.sin(u * Math.PI * 2.0) * 0.14);
            }
        }

        double tailFreq = reduceMotion ? 0.15 : (0.28 + safeWalk * 0.45);
        double tailAmp = (0.35 + safeWalk * 0.25) * motionScale;
        float tailWagRad = (float) (Math.sin(ticks * tailFreq) * tailAmp);

        float blinkScaleY = 1.0f;
        double blinkPhase = positiveMod(ticks, BLINK_PERIOD_TICKS);
        if (blinkPhase >= BLINK_START_TICK && blinkPhase <= BLINK_START_TICK + BLINK_DURATION_TICKS) {
            double u = (blinkPhase - BLINK_START_TICK) / BLINK_DURATION_TICKS;
            double dip = Math.sin(u * Math.PI);
            blinkScaleY = (float) (1.0 - 0.85 * dip);
        }

        double swimT = ticks * (reduceMotion ? 0.025 : 0.06);
        float swimX = (float) (Math.sin(swimT) * 1.15 * motionScale);
        float swimY = (float) (Math.sin(swimT * 2.0 + 0.4) * 0.55 * motionScale);
        float swimZ = (float) (Math.sin(swimT * 2.0) * 0.55 * motionScale);
        float swimYawRad =
                reduceMotion
                        ? (float) (Math.sin(swimT) * 0.35 * motionScale)
                        : (float) Math.atan2(1.15 * Math.cos(swimT), 1.10 * Math.cos(2.0 * swimT));

        double finFreq = reduceMotion ? 0.15 : (0.35 + safeWalk * 0.25);
        float finFlutterRad = (float) (Math.sin(ticks * finFreq) * 0.32 * motionScale);
        float kelpSwayRad = (float) (Math.sin(ticks * 0.05) * 0.18 * motionScale);

        double hoverAmp = PetBackAccessorySnapshot.STYLE_FAIRY_LANTERN.equals(style) ? 0.65 : 0.20;
        float hoverY = (float) (Math.sin(ticks * 0.11) * hoverAmp * motionScale);
        float strapBounceY = (float) (Math.abs(Math.sin(ticks * 0.55)) * safeWalk * 0.45 * motionScale);

        float[] bubbleProgress = new float[BUBBLE_PHASES.length];
        double bubbleRate = reduceMotion ? 0.008 : 0.022;
        for (int i = 0; i < BUBBLE_PHASES.length; i++) {
            double phase = positiveMod(ticks * bubbleRate + BUBBLE_PHASES[i], 1.0);
            float p = (float) phase;
            if (p >= 1.0f || p < 0.0f || !Float.isFinite(p)) {
                p = 0.0f;
            }
            bubbleProgress[i] = p;
        }

        return new PetMotionSample(
                headYawRad,
                headPitchRad,
                earTwitchRad,
                tailWagRad,
                blinkScaleY,
                swimX,
                swimY,
                swimZ,
                swimYawRad,
                finFlutterRad,
                kelpSwayRad,
                hoverY,
                strapBounceY,
                bubbleProgress);
    }

    private static double positiveMod(double value, double modulus) {
        double r = value % modulus;
        return r < 0.0 ? r + modulus : r;
    }
}
