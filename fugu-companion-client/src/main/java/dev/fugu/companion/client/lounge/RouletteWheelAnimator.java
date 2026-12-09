package dev.fugu.companion.client.lounge;

import java.util.Locale;

/**
 * Pure-Java 60fps European Roulette wheel &amp; counter-rotating ball physics animator with
 * {@code reduceMotion} accessibility compliance.
 */
public final class RouletteWheelAnimator {
    public static final double OUTER_TRACK_RADIUS = 0.90;
    public static final double POCKET_RADIUS = 0.62;
    private static final double WHEEL_SPIN_DEGREES = 360.0 * 3.0;
    private static final double BALL_ORBIT_DEGREES = 360.0 * 5.0;
    private static final double LOCK_T = 0.85;
    private static final double DROP_START_T = 0.55;

    private RouletteWheelAnimator() {}

    public record FrameState(
            double wheelAngleDeg,
            double ballAngleDeg,
            double ballRadiusNorm,
            boolean ballVisible,
            boolean settled,
            double winGlowPulse) {}

    public static FrameState compute(
            String phase,
            int winningNumber,
            long spinSeed,
            int elapsedTicks,
            float partialTick,
            int totalTicks,
            boolean reduceMotion,
            long nowMs) {
        String normalizedPhase =
                phase == null ? "BETTING" : phase.trim().toUpperCase(Locale.ROOT);
        double seedOffset = Math.floorMod(spinSeed, 3600L) / 10.0;
        boolean validPocket =
                winningNumber >= 0 && winningNumber < RouletteSpotCatalog.POCKET_COUNT;
        double pocketOffset =
                validPocket ? RouletteSpotCatalog.pocketAngleDeg(winningNumber) : 0.0;

        switch (normalizedPhase) {
            case "SPINNING": {
                int safeTotal = Math.max(1, totalTicks);
                double safePartial =
                        Float.isFinite(partialTick) ? Math.max(0.0, partialTick) : 0.0;
                double rawT = (elapsedTicks + safePartial) / (double) safeTotal;
                double t = clamp01(rawT);
                double finalWheelAngle = normalizeDeg(seedOffset + WHEEL_SPIN_DEGREES);
                double finalBallAngle = normalizeDeg(finalWheelAngle + pocketOffset);

                if (reduceMotion) {
                    return new FrameState(
                            finalWheelAngle, finalBallAngle, POCKET_RADIUS, true, true, 1.0);
                }

                double easeWheel = easeOutCubic(t);
                double wheelAngle = normalizeDeg(seedOffset + WHEEL_SPIN_DEGREES * easeWheel);
                double currentPocketAngle = normalizeDeg(wheelAngle + pocketOffset);

                double ballAngle;
                if (t < LOCK_T) {
                    double wheelAtLock =
                            normalizeDeg(seedOffset + WHEEL_SPIN_DEGREES * easeOutCubic(LOCK_T));
                    double lockTarget = normalizeDeg(wheelAtLock + pocketOffset);
                    double u = t / LOCK_T;
                    double easeBall = 1.0 - Math.pow(1.0 - u, 2.4);
                    ballAngle = normalizeDeg(lockTarget + BALL_ORBIT_DEGREES * (1.0 - easeBall));
                } else {
                    ballAngle = currentPocketAngle;
                }

                double ballRadius;
                if (t <= DROP_START_T) {
                    ballRadius = OUTER_TRACK_RADIUS;
                } else if (t < LOCK_T) {
                    double v = (t - DROP_START_T) / (LOCK_T - DROP_START_T);
                    double smoothDrop = v * v * (3.0 - 2.0 * v);
                    double baseRadius =
                            OUTER_TRACK_RADIUS - (OUTER_TRACK_RADIUS - POCKET_RADIUS) * smoothDrop;
                    double bounce =
                            Math.sin(v * Math.PI * 5.0)
                                    * (1.0 - v)
                                    * 0.032
                                    * Math.min(1.0, v * 4.0);
                    ballRadius = clamp(baseRadius + bounce, POCKET_RADIUS, OUTER_TRACK_RADIUS + 0.02);
                } else {
                    ballRadius = POCKET_RADIUS;
                }

                boolean settled = t >= 1.0;
                double winGlow = t >= 0.92 ? clamp01((t - 0.92) / 0.08) : 0.0;
                return new FrameState(
                        wheelAngle, ballAngle, ballRadius, true, settled, winGlow);
            }
            case "RESULT": {
                double finalWheelAngle = normalizeDeg(seedOffset);
                double ballAngle = normalizeDeg(finalWheelAngle + pocketOffset);
                double pulse =
                        reduceMotion
                                ? 1.0
                                : 0.5
                                        + 0.5
                                                * Math.sin(
                                                        ((Math.floorMod(nowMs, 2000L)) / 2000.0)
                                                                * Math.PI
                                                                * 2.0);
                return new FrameState(
                        finalWheelAngle, ballAngle, POCKET_RADIUS, validPocket, true, pulse);
            }
            default: {
                double wheelAngle =
                        reduceMotion
                                ? 0.0
                                : normalizeDeg((Math.floorMod(nowMs, 36_000L)) * 0.01);
                if (validPocket) {
                    double ballAngle = normalizeDeg(wheelAngle + pocketOffset);
                    return new FrameState(
                            wheelAngle, ballAngle, POCKET_RADIUS, true, true, 0.0);
                }
                return new FrameState(wheelAngle, 0.0, OUTER_TRACK_RADIUS, false, false, 0.0);
            }
        }
    }

    public static double normalizeDeg(double deg) {
        double mod = deg % 360.0;
        return mod < 0.0 ? mod + 360.0 : mod;
    }

    public static double angularDiffDeg(double a, double b) {
        double diff = Math.abs(normalizeDeg(a) - normalizeDeg(b));
        return Math.min(diff, 360.0 - diff);
    }

    private static double easeOutCubic(double t) {
        double inv = 1.0 - t;
        return 1.0 - inv * inv * inv;
    }

    private static double clamp01(double value) {
        return clamp(value, 0.0, 1.0);
    }

    private static double clamp(double value, double min, double max) {
        return Math.max(min, Math.min(max, value));
    }
}
