package dev.fugu.jukebox.core.dsp;

/**
 * 48m smooth distance attenuation and listener head-yaw stereo panning/crossfeed
 * preserving full stereo width instead of collapsing to mono.
 */
public final class StereoSpatializer {
    public static final double DEFAULT_MAX_DISTANCE_METERS = 48.0;
    private static final double FULL_VOLUME_RADIUS_METERS = 2.0;
    private static final double PAN_NEAR_DEADZONE_METERS = 0.5;
    private static final double PAN_FULL_DISTANCE_METERS = 3.0;
    private static final double MAX_OPPOSITE_ATTEN = 0.65;
    private static final double MAX_CROSSFEED = 0.25;

    public record StereoGains(
            float lToL,
            float rToL,
            float lToR,
            float rToR,
            float distanceAtten
    ) {
        public static final StereoGains SILENT = new StereoGains(0.0f, 0.0f, 0.0f, 0.0f, 0.0f);
    }

    private StereoSpatializer() {
    }

    /**
     * Computes a 2x2 stereo panning/crossfeed gain matrix and smooth distance attenuation.
     * Uses Minecraft yaw convention (0 = +Z South, 90 = -X West, 180 = -Z North, -90 = +X East).
     */
    public static StereoGains computeGains(
            double srcX,
            double srcY,
            double srcZ,
            double listenerX,
            double listenerY,
            double listenerZ,
            double listenerYawDeg,
            double maxDistMeters
    ) {
        if (!Double.isFinite(srcX) || !Double.isFinite(srcY) || !Double.isFinite(srcZ)
                || !Double.isFinite(listenerX) || !Double.isFinite(listenerY) || !Double.isFinite(listenerZ)
                || !Double.isFinite(listenerYawDeg) || !Double.isFinite(maxDistMeters)
                || maxDistMeters <= 0.0) {
            return StereoGains.SILENT;
        }
        double dx = srcX - listenerX;
        double dy = srcY - listenerY;
        double dz = srcZ - listenerZ;
        double dist = Math.sqrt(dx * dx + dy * dy + dz * dz);
        if (!Double.isFinite(dist) || dist >= maxDistMeters) {
            return StereoGains.SILENT;
        }

        double atten;
        if (dist <= FULL_VOLUME_RADIUS_METERS || maxDistMeters <= FULL_VOLUME_RADIUS_METERS) {
            atten = 1.0;
        } else {
            double t = clamp01((dist - FULL_VOLUME_RADIUS_METERS) / (maxDistMeters - FULL_VOLUME_RADIUS_METERS));
            // C1-smooth raised-cosine rolloff reaching exact 0 at maxDistMeters
            atten = Math.pow(0.5 * (1.0 + Math.cos(Math.PI * t)), 1.5);
        }

        // Minecraft right-ear unit vector in XZ plane: rx = -cos(yaw), rz = -sin(yaw)
        double yawRad = Math.toRadians(listenerYawDeg);
        double rx = -Math.cos(yawRad);
        double rz = -Math.sin(yawRad);

        double horizDist = Math.hypot(dx, dz);
        double pan = 0.0;
        if (horizDist > 1e-6 && dist > PAN_NEAR_DEADZONE_METERS) {
            double nearScale = clamp01((dist - PAN_NEAR_DEADZONE_METERS) / (PAN_FULL_DISTANCE_METERS - PAN_NEAR_DEADZONE_METERS));
            pan = clamp(((dx * rx + dz * rz) / horizDist) * nearScale, -1.0, 1.0);
        }

        double absPan = Math.abs(pan);
        double cross = MAX_CROSSFEED * absPan;
        double lToL, rToL, lToR, rToR;
        if (pan >= 0.0) {
            // Source is to listener's right
            lToL = atten * (1.0 - MAX_OPPOSITE_ATTEN * absPan);
            rToL = 0.0;
            lToR = atten * cross;
            rToR = atten * (1.0 - cross);
        } else {
            // Source is to listener's left
            lToL = atten * (1.0 - cross);
            rToL = atten * cross;
            lToR = 0.0;
            rToR = atten * (1.0 - MAX_OPPOSITE_ATTEN * absPan);
        }

        return new StereoGains((float) lToL, (float) rToL, (float) lToR, (float) rToR, (float) atten);
    }

    /**
     * Applies the 2x2 stereo spatialization matrix in-place to interleaved stereo floats.
     */
    public static void apply(
            StereoGains gains,
            float[] interleavedStereo,
            int floatOffset,
            int stereoFrameCount
    ) {
        float ll = gains.lToL();
        float rl = gains.rToL();
        float lr = gains.lToR();
        float rr = gains.rToR();
        for (int i = 0; i < stereoFrameCount; i++) {
            int idx = floatOffset + i * 2;
            float l = interleavedStereo[idx];
            float r = interleavedStereo[idx + 1];
            float outL = l * ll + r * rl;
            float outR = l * lr + r * rr;
            interleavedStereo[idx] = clampFinite(outL);
            interleavedStereo[idx + 1] = clampFinite(outR);
        }
    }

    private static float clampFinite(float v) {
        if (!Float.isFinite(v)) return 0.0f;
        if (v > 1.0f) return 1.0f;
        if (v < -1.0f) return -1.0f;
        return v;
    }

    private static double clamp01(double v) {
        return clamp(v, 0.0, 1.0);
    }

    private static double clamp(double v, double min, double max) {
        return Math.max(min, Math.min(max, v));
    }
}
