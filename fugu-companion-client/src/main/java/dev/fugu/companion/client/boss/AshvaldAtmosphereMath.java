package dev.fugu.companion.client.boss;

/**
 * Pure-Java state machine for Ashvald's client-local darkened sky and fog.
 *
 * <p>While the boss is active nearby the space fades into a leaden ash sky
 * (phase 1) and then, in phase 2, into a deep crimson scorched sky. When the
 * fight ends or the player leaves, the blend returns fully to the vanilla sky.
 * All movement is frame-rate independent via the caller supplied {@code dt}.
 */
public final class AshvaldAtmosphereMath {
    public static final float FADE_IN_SECONDS = 1.0f;
    public static final float FADE_OUT_SECONDS = 1.2f;
    public static final float PHASE2_FADE_SECONDS = 1.4f;

    public static final double FULL_DISTANCE_BLOCKS = 48.0;
    public static final double MAX_DISTANCE_BLOCKS = 72.0;

    public static final int PHASE1_SKY_RGB = 0x1D1E26;
    public static final int PHASE1_HORIZON_ARGB = 0x8832282B;
    public static final float PHASE1_FOG_R = 0.14f;
    public static final float PHASE1_FOG_G = 0.14f;
    public static final float PHASE1_FOG_B = 0.18f;
    public static final float PHASE1_FOG_START = 22.0f;
    public static final float PHASE1_FOG_END = 66.0f;
    public static final float PHASE1_SKY_END = 44.0f;
    public static final float PHASE1_CLOUD_END = 34.0f;

    public static final int PHASE2_SKY_RGB = 0x361410;
    public static final int PHASE2_HORIZON_ARGB = 0xCCAA3410;
    public static final float PHASE2_FOG_R = 0.27f;
    public static final float PHASE2_FOG_G = 0.10f;
    public static final float PHASE2_FOG_B = 0.07f;
    public static final float PHASE2_FOG_START = 18.0f;
    public static final float PHASE2_FOG_END = 58.0f;
    public static final float PHASE2_SKY_END = 38.0f;
    public static final float PHASE2_CLOUD_END = 30.0f;

    public static final float ACTIVE_BLEND_EPSILON = 0.001f;

    /** Immutable atmosphere values consumed by the render-thread mixins. */
    public record AtmosphereSnapshot(
            boolean active,
            float blend,
            float phase2Blend,
            int skyRgb,
            int horizonArgb,
            float fogR,
            float fogG,
            float fogB,
            float fogStart,
            float fogEnd,
            float skyEnd,
            float cloudEnd) {
        public static final AtmosphereSnapshot INACTIVE =
                new AtmosphereSnapshot(
                        false,
                        0.0f,
                        0.0f,
                        PHASE1_SKY_RGB,
                        PHASE1_HORIZON_ARGB,
                        PHASE1_FOG_R,
                        PHASE1_FOG_G,
                        PHASE1_FOG_B,
                        PHASE1_FOG_START,
                        PHASE1_FOG_END,
                        PHASE1_SKY_END,
                        PHASE1_CLOUD_END);
    }

    private float blend;
    private float phase2Blend;
    private float lastDistanceFactor;

    public AshvaldAtmosphereMath() {}

    /**
     * Advances the state machine. {@code blend} (raw) fades toward 1 while the
     * fight is active and inside {@link #MAX_DISTANCE_BLOCKS}, toward 0 otherwise;
     * the effective snapshot blend additionally scales by {@link #distanceFactor}
     * so the effect smoothly disappears between 48m and 72m. While inactive the
     * distance factor is ignored so the 1.2s fade-out stays visible even though
     * no boss sample (hence no distance) remains after the fight ends.
     */
    public synchronized AtmosphereSnapshot step(
            boolean active,
            int phase,
            boolean moltenIgnited,
            double distanceBlocks,
            float dtSeconds) {
        float dt = Float.isFinite(dtSeconds) && dtSeconds > 0.0f ? dtSeconds : 0.0f;
        float factor = active ? distanceFactor(distanceBlocks) : 1.0f;
        this.lastDistanceFactor = factor;

        boolean inRange = active && factor > 0.0f;
        float blendTarget = inRange ? 1.0f : 0.0f;
        float blendRate = blendTarget > blend ? 1.0f / FADE_IN_SECONDS : 1.0f / FADE_OUT_SECONDS;
        this.blend = moveToward(this.blend, blendTarget, dt * blendRate);

        boolean phase2 = phase >= 2 || moltenIgnited;
        float phase2Target = phase2 ? 1.0f : 0.0f;
        float phase2Rate =
                phase2Target > this.phase2Blend
                        ? 1.0f / PHASE2_FADE_SECONDS
                        : 1.0f / FADE_OUT_SECONDS;
        this.phase2Blend = moveToward(this.phase2Blend, phase2Target, dt * phase2Rate);

        return snapshotLocked();
    }

    /** Convenience overload taking the already-resolved phase-2 flag. */
    public AtmosphereSnapshot step(
            boolean active, boolean phase2, double distanceBlocks, float dtSeconds) {
        return step(active, phase2 ? 2 : 1, phase2, distanceBlocks, dtSeconds);
    }

    public synchronized AtmosphereSnapshot snapshot() {
        return snapshotLocked();
    }

    /** Instantly restores the vanilla sky (disconnect / level change). */
    public synchronized void reset() {
        this.blend = 0.0f;
        this.phase2Blend = 0.0f;
        this.lastDistanceFactor = 0.0f;
    }

    private AtmosphereSnapshot snapshotLocked() {
        float effectiveBlend = clamp01(this.blend * this.lastDistanceFactor);
        float p2 = clamp01(this.phase2Blend);
        if (effectiveBlend <= ACTIVE_BLEND_EPSILON && p2 <= 0.0f) {
            return new AtmosphereSnapshot(
                    false,
                    0.0f,
                    p2,
                    blendRgb(PHASE1_SKY_RGB, PHASE2_SKY_RGB, p2),
                    blendSunriseArgb(PHASE1_HORIZON_ARGB, PHASE2_HORIZON_ARGB, p2),
                    lerp(PHASE1_FOG_R, PHASE2_FOG_R, p2),
                    lerp(PHASE1_FOG_G, PHASE2_FOG_G, p2),
                    lerp(PHASE1_FOG_B, PHASE2_FOG_B, p2),
                    lerp(PHASE1_FOG_START, PHASE2_FOG_START, p2),
                    lerp(PHASE1_FOG_END, PHASE2_FOG_END, p2),
                    lerp(PHASE1_SKY_END, PHASE2_SKY_END, p2),
                    lerp(PHASE1_CLOUD_END, PHASE2_CLOUD_END, p2));
        }
        float blend = effectiveBlend <= ACTIVE_BLEND_EPSILON ? 0.0f : effectiveBlend;
        return new AtmosphereSnapshot(
                blend > ACTIVE_BLEND_EPSILON,
                blend,
                p2,
                blendRgb(PHASE1_SKY_RGB, PHASE2_SKY_RGB, p2),
                blendSunriseArgb(PHASE1_HORIZON_ARGB, PHASE2_HORIZON_ARGB, p2),
                lerp(PHASE1_FOG_R, PHASE2_FOG_R, p2),
                lerp(PHASE1_FOG_G, PHASE2_FOG_G, p2),
                lerp(PHASE1_FOG_B, PHASE2_FOG_B, p2),
                lerp(PHASE1_FOG_START, PHASE2_FOG_START, p2),
                lerp(PHASE1_FOG_END, PHASE2_FOG_END, p2),
                lerp(PHASE1_SKY_END, PHASE2_SKY_END, p2),
                lerp(PHASE1_CLOUD_END, PHASE2_CLOUD_END, p2));
    }

    /** 1 at/inside 48m, 0 at/beyond 72m, smoothstep in between. Non-finite is 0. */
    public static float distanceFactor(double distanceBlocks) {
        if (!Double.isFinite(distanceBlocks) || distanceBlocks >= MAX_DISTANCE_BLOCKS) {
            return 0.0f;
        }
        if (distanceBlocks <= FULL_DISTANCE_BLOCKS) {
            return 1.0f;
        }
        float t = (float) ((MAX_DISTANCE_BLOCKS - distanceBlocks)
                / (MAX_DISTANCE_BLOCKS - FULL_DISTANCE_BLOCKS));
        t = clamp01(t);
        // Smoothstep so the darkening eases out instead of starting abruptly.
        return t * t * (3.0f - 2.0f * t);
    }

    /**
     * Blends RGB channels of {@code baseArgb} toward {@code targetRgb} while
     * preserving the base alpha byte exactly.
     */
    public static int blendColorRgb(int baseArgb, int targetRgb, float t) {
        float clamped = clamp01(t);
        int alpha = baseArgb & 0xFF000000;
        int r = lerpChannel((baseArgb >>> 16) & 0xFF, (targetRgb >>> 16) & 0xFF, clamped);
        int g = lerpChannel((baseArgb >>> 8) & 0xFF, (targetRgb >>> 8) & 0xFF, clamped);
        int b = lerpChannel(baseArgb & 0xFF, targetRgb & 0xFF, clamped);
        return alpha | (r << 16) | (g << 8) | b;
    }

    /**
     * Blends all four ARGB channels. Unlike {@link #blendColorRgb} a zero base
     * alpha (daytime sunrise color) gains {@code target} alpha proportionally to
     * {@code t}, so the scorched horizon glow can appear at midday.
     */
    public static int blendSunriseArgb(int baseArgb, int targetArgb, float t) {
        float clamped = clamp01(t);
        int a = lerpChannel((baseArgb >>> 24) & 0xFF, (targetArgb >>> 24) & 0xFF, clamped);
        int r = lerpChannel((baseArgb >>> 16) & 0xFF, (targetArgb >>> 16) & 0xFF, clamped);
        int g = lerpChannel((baseArgb >>> 8) & 0xFF, (targetArgb >>> 8) & 0xFF, clamped);
        int b = lerpChannel(baseArgb & 0xFF, targetArgb & 0xFF, clamped);
        return (a << 24) | (r << 16) | (g << 8) | b;
    }

    /**
     * Lerps a fog distance toward {@code target} without ever exceeding the
     * original, so already-short vanilla fog (water, lava) is never pushed out.
     */
    public static float blendCappedDistance(float original, float target, float t) {
        if (!Float.isFinite(original)) {
            return original;
        }
        return lerp(original, Math.min(original, target), t);
    }

    public static float lerp(float from, float to, float t) {
        float clamped = clamp01(t);
        return from + (to - from) * clamped;
    }

    public static float clamp01(float value) {
        if (!Float.isFinite(value) || value <= 0.0f) {
            return 0.0f;
        }
        return Math.min(value, 1.0f);
    }

    private static float moveToward(float current, float target, float maxDelta) {
        if (maxDelta <= 0.0f) {
            return clamp01(current);
        }
        if (current < target) {
            return clamp01(Math.min(target, current + maxDelta));
        }
        return clamp01(Math.max(target, current - maxDelta));
    }

    private static int blendRgb(int fromRgb, int toRgb, float t) {
        float clamped = clamp01(t);
        int r = lerpChannel((fromRgb >>> 16) & 0xFF, (toRgb >>> 16) & 0xFF, clamped);
        int g = lerpChannel((fromRgb >>> 8) & 0xFF, (toRgb >>> 8) & 0xFF, clamped);
        int b = lerpChannel(fromRgb & 0xFF, toRgb & 0xFF, clamped);
        return (r << 16) | (g << 8) | b;
    }

    private static int lerpChannel(int from, int to, float t) {
        int value = Math.round(from + (to - from) * clamp01(t));
        return Math.clamp(value, 0, 255);
    }
}
