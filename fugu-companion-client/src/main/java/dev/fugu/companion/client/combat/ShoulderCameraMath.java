package dev.fugu.companion.client.combat;

/** Pure math helpers for over-the-shoulder third-person camera offset, parallax, and shake. */
public final class ShoulderCameraMath {
    public static final double MIN_CONVERGENCE_DISTANCE = 3.0;
    public static final double MAX_CONVERGENCE_DISTANCE = 32.0;
    public static final double SIDE_SMOOTH_RATE = 14.0;
    public static final double CONVERGENCE_SMOOTH_RATE = 16.0;
    private static final double SHAKE_GAIN = 0.18;

    private ShoulderCameraMath() {}

    /** Camera-local offset relative to player eyes: +right, +up, +back. */
    public record LocalOffset(double right, double up, double back) {
        public static final LocalOffset ZERO = new LocalOffset(0.0, 0.0, 0.0);
    }

    /** Aim parallax convergence rotation deltas in degrees (+right -> -yaw, +up -> +pitch). */
    public record ConvergenceAngles(double yawDelta, double pitchDelta) {
        public static final ConvergenceAngles ZERO = new ConvergenceAngles(0.0, 0.0);
    }

    /** Smoothly interpolates the horizontal shoulder side sign toward right (+1) or left (-1). */
    public static double smoothSideSign(double currentSign, boolean rightShoulder, double dtSeconds) {
        return smoothSideSign(currentSign, rightShoulder ? 1.0 : -1.0, dtSeconds);
    }

    /** Smoothly interpolates the shoulder side sign toward {@code targetSign} clamped to [-1, 1]. */
    public static double smoothSideSign(double currentSign, double targetSign, double dtSeconds) {
        double current = clamp(sanitize(currentSign, 1.0), -1.0, 1.0);
        double target = clamp(sanitize(targetSign, 1.0), -1.0, 1.0);
        return smoothToward(current, target, SIDE_SMOOTH_RATE, dtSeconds);
    }

    /** Computes camera-local shoulder offset (+right, +up, +back). */
    public static LocalOffset computeLocalOffset(
            double sideSign, double shoulderOffset, double shoulderHeight, double shoulderDistance) {
        return computeLocalOffset(sideSign, shoulderOffset, shoulderHeight, shoulderDistance, 0.0, 0.0, 0.0);
    }

    /** Computes camera-local shoulder offset combined with motion camera FX offsets. */
    public static LocalOffset computeLocalOffset(
            double sideSign,
            double shoulderOffset,
            double shoulderHeight,
            double shoulderDistance,
            double fxRight,
            double fxUp,
            double fxBack) {
        double sign = clamp(sanitize(sideSign, 1.0), -1.0, 1.0);
        double right = sign * Math.max(0.0, sanitize(shoulderOffset, 0.0)) + sanitize(fxRight, 0.0);
        double up = sanitize(shoulderHeight, 0.0) + sanitize(fxUp, 0.0);
        double back = Math.max(0.0, sanitize(shoulderDistance, 0.0) + sanitize(fxBack, 0.0));
        return new LocalOffset(right, up, back);
    }

    /**
     * Computes yaw/pitch convergence deltas (degrees) so an offset camera aims at a ray point
     * clamped to [{@value #MIN_CONVERGENCE_DISTANCE}, {@value #MAX_CONVERGENCE_DISTANCE}] meters.
     * Positive right offset turns left (-yaw); positive up offset looks down (+pitch).
     */
    public static ConvergenceAngles computeConvergenceAngles(
            double rightOffset, double upOffset, double rayDistance) {
        return computeConvergenceAngles(rightOffset, upOffset, 0.0, rayDistance);
    }

    /** Computes yaw/pitch convergence deltas accounting for camera back distance behind eye. */
    public static ConvergenceAngles computeConvergenceAngles(
            double rightOffset, double upOffset, double backDistance, double rayDistance) {
        double r = sanitize(rightOffset, 0.0);
        double u = sanitize(upOffset, 0.0);
        double back = Math.max(0.0, sanitize(backDistance, 0.0));
        double clampedDist = clampConvergenceDistance(rayDistance);
        double forward = clampedDist + back;
        double yawDelta = -Math.toDegrees(Math.atan2(r, forward));
        double pitchDelta = Math.toDegrees(Math.atan2(u, Math.hypot(forward, r)));
        return new ConvergenceAngles(yawDelta, pitchDelta);
    }

    /** Clamps convergence distance to [3.0, 32.0], defaulting non-finite values to 32.0. */
    public static double clampConvergenceDistance(double distance) {
        if (!Double.isFinite(distance)) {
            return MAX_CONVERGENCE_DISTANCE;
        }
        return clamp(distance, MIN_CONVERGENCE_DISTANCE, MAX_CONVERGENCE_DISTANCE);
    }

    /** Smoothly interpolates convergence distance within [3.0, 32.0]. */
    public static double smoothConvergenceDistance(
            double currentDistance, double targetDistance, double dtSeconds) {
        double target = clampConvergenceDistance(targetDistance);
        if (!Double.isFinite(currentDistance)) {
            return target;
        }
        double current = clampConvergenceDistance(currentDistance);
        return smoothToward(current, target, CONVERGENCE_SMOOTH_RATE, dtSeconds);
    }

    /** Computes deterministic multi-frequency camera shake offset in local coordinates. */
    public static LocalOffset shakeOffset(double amplitude, double timeSeconds) {
        if (!Double.isFinite(amplitude) || amplitude <= 0.0) {
            return LocalOffset.ZERO;
        }
        double t = sanitize(timeSeconds, 0.0);
        double mag = amplitude * SHAKE_GAIN;
        double rx = Math.sin(t * 47.0) * mag;
        double ry = Math.cos(t * 63.0) * mag;
        double rz = Math.sin(t * 37.0 + 1.1) * mag * 0.5;
        return new LocalOffset(rx, ry, rz);
    }

    private static double smoothToward(double current, double target, double rate, double dtSeconds) {
        double dt = Math.max(0.0, sanitize(dtSeconds, 0.0));
        if (dt == 0.0) {
            return current;
        }
        double alpha = 1.0 - Math.exp(-rate * dt);
        return current + (target - current) * alpha;
    }

    private static double sanitize(double value, double fallback) {
        return Double.isFinite(value) ? value : fallback;
    }

    private static double clamp(double value, double min, double max) {
        return Math.max(min, Math.min(max, value));
    }
}
