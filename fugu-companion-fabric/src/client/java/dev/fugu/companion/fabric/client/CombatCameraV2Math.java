package dev.fugu.companion.fabric.client;

import java.util.Locale;
import org.joml.Quaternionf;
import org.joml.Vector3f;
import org.joml.Vector3fc;

/**
 * Pure-Java + JOML camera math for V2 Dutch roll ({@code rollDelta}) and cinematic cut-in camera
 * modes ({@code dramatic_front}, {@code low_hero}, {@code orbit_slash}, {@code overhead_drop},
 * {@code side_dash}, {@code hero_closeup}), matching Web 3D Studio 1:1.
 */
public final class CombatCameraV2Math {
    public static final float MAX_ROLL_DEG = 45.0f;
    private static final double DEFAULT_EYE_Y = 1.62;
    private static final Vector3fc BASE_FORWARDS = new Vector3f(0.0f, 0.0f, -1.0f);
    private static final Vector3fc BASE_UP = new Vector3f(0.0f, 1.0f, 0.0f);
    private static final Vector3fc BASE_LEFT = new Vector3f(-1.0f, 0.0f, 0.0f);

    private CombatCameraV2Math() {}

    /**
     * Cut-in camera framing expressed in actor horizontal eye-relative coordinates:
     * {@code +right}, {@code +upFromEye}, {@code +forward} (blocks).
     */
    public record CutinCameraFrame(
            double right,
            double upFromEye,
            double forward,
            double targetRight,
            double targetUpFromEye,
            double targetForward) {}

    /** Look rotation angles in Minecraft degrees ({@code yRot} yaw, {@code xRot} pitch). */
    public record LookAngles(float yawDeg, float pitchDeg) {}

    /**
     * Resolves a {@code CutinEvent.cameraMode} string into player-relative camera position and
     * look target matching {@code viewer3d.js}. Returns {@code null} for empty/unknown modes.
     */
    public static CutinCameraFrame resolveCutinMode(String cameraMode, double progress) {
        if (cameraMode == null || cameraMode.isBlank()) {
            return null;
        }
        double p = clamp01(progress);
        String key = cameraMode.trim().toLowerCase(Locale.ROOT);
        return switch (key) {
            case "dramatic_front" ->
                    new CutinCameraFrame(
                            -0.85, 1.28 - DEFAULT_EYE_Y, 2.75, 0.0, 1.22 - DEFAULT_EYE_Y, 0.05);
            case "hero_closeup" ->
                    new CutinCameraFrame(
                            2.25, 1.55 - DEFAULT_EYE_Y, 3.55, 0.0, 1.28 - DEFAULT_EYE_Y, 0.10);
            case "low_hero" ->
                    new CutinCameraFrame(
                            1.45, 0.42 - DEFAULT_EYE_Y, 2.35, 0.0, 1.38 - DEFAULT_EYE_Y, 0.0);
            case "orbit_slash" -> {
                double az = Math.toRadians(-55.0 + p * 125.0);
                double radius = 3.15;
                double right = -Math.sin(az) * radius;
                double upFromEye = (1.35 + Math.sin(p * Math.PI) * 0.35) - DEFAULT_EYE_Y;
                double forward = Math.cos(az) * radius;
                yield new CutinCameraFrame(
                        right, upFromEye, forward, 0.0, 1.15 - DEFAULT_EYE_Y, 0.35);
            }
            case "overhead_drop" ->
                    new CutinCameraFrame(
                            1.15, 4.35 - DEFAULT_EYE_Y, -1.65, 0.0, 0.85 - DEFAULT_EYE_Y, 1.15);
            case "side_dash" ->
                    new CutinCameraFrame(
                            3.35,
                            1.22 - DEFAULT_EYE_Y,
                            0.45 + p * 1.15,
                            0.0,
                            1.10 - DEFAULT_EYE_Y,
                            0.85 + p * 0.95);
            default -> null;
        };
    }

    /**
     * Smooth ease-in/ease-out blend envelope over cut-in progress {@code [0, 1]} so cinematic
     * camera framing transitions smoothly into and out of the shoulder camera.
     */
    public static float cutinEnvelope(double progress, float blendWeight) {
        float w = Float.isFinite(blendWeight) ? Math.max(0.0f, Math.min(1.0f, blendWeight)) : 0.0f;
        if (w <= 0.0f) {
            return 0.0f;
        }
        double p = clamp01(progress);
        double fadeIn = smoothstep01(p / 0.18);
        double fadeOut = smoothstep01((1.0 - p) / 0.22);
        return (float) (fadeIn * fadeOut * w);
    }

    /**
     * Computes Minecraft camera yaw ({@code yRot}) and pitch ({@code xRot}) in degrees to look
     * along world vector {@code (dx, dy, dz)}.
     */
    public static LookAngles computeLookYawPitch(double dx, double dy, double dz) {
        double horiz = Math.hypot(dx, dz);
        if (!Double.isFinite(horiz) || (horiz < 1.0e-6 && Math.abs(dy) < 1.0e-6)) {
            return new LookAngles(0.0f, 0.0f);
        }
        float yaw = (float) Math.toDegrees(Math.atan2(-dx, dz));
        float pitch = (float) Math.toDegrees(Math.atan2(-dy, horiz));
        pitch = Math.max(-89.9f, Math.min(89.9f, pitch));
        return new LookAngles(yaw, pitch);
    }

    /** Shortest-arc angular interpolation in degrees (identical to {@code Mth.rotLerp}). */
    public static float lerpAngleDegrees(float t, float startDeg, float endDeg) {
        float delta = wrapDegrees(endDeg - startDeg);
        return startDeg + t * delta;
    }

    /**
     * Applies a local-Z Dutch roll ({@code rollDeg}, clamped to {@code [-45, +45]}) to a
     * Minecraft {@code Camera} orientation quaternion and recomputes orthonormal
     * {@code forwards}/{@code up}/{@code left} basis vectors.
     */
    public static void applyDutchRoll(
            Quaternionf rotation,
            float rollDeg,
            Vector3f forwardsOut,
            Vector3f upOut,
            Vector3f leftOut) {
        if (rotation == null) {
            return;
        }
        float clamped =
                Float.isFinite(rollDeg)
                        ? Math.max(-MAX_ROLL_DEG, Math.min(MAX_ROLL_DEG, rollDeg))
                        : 0.0f;
        if (Math.abs(clamped) > 1.0e-4f) {
            rotation.rotateZ((float) Math.toRadians(clamped));
        }
        if (forwardsOut != null) {
            BASE_FORWARDS.rotate(rotation, forwardsOut);
        }
        if (upOut != null) {
            BASE_UP.rotate(rotation, upOut);
        }
        if (leftOut != null) {
            BASE_LEFT.rotate(rotation, leftOut);
        }
    }

    /** Sanitizes and clamps Dutch roll degrees to {@code [-45, +45]}. */
    public static float clampRollDegrees(float rollDeg) {
        if (!Float.isFinite(rollDeg)) {
            return 0.0f;
        }
        return Math.max(-MAX_ROLL_DEG, Math.min(MAX_ROLL_DEG, rollDeg));
    }

    private static float wrapDegrees(float deg) {
        float d = deg % 360.0f;
        if (d >= 180.0f) d -= 360.0f;
        if (d < -180.0f) d += 360.0f;
        return d;
    }

    private static double clamp01(double v) {
        if (!Double.isFinite(v)) {
            return 0.0;
        }
        return Math.max(0.0, Math.min(1.0, v));
    }

    private static double smoothstep01(double x) {
        double t = clamp01(x);
        return t * t * (3.0 - 2.0 * t);
    }
}
