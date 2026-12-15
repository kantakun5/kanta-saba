package dev.fugu.companion.client.boss;

import dev.fugu.companion.client.boss.AshvaldSkeletonMath.BoneId;
import dev.fugu.companion.client.boss.AshvaldSkeletonMath.BonePose;
import java.util.Map;

/**
 * 144fps spring-damper physics simulation for Ashvald's 4-segment tattered cape (CAPE_0..CAPE_3).
 * Responds to movement speed, yaw turn velocity, vertical leap/dive velocity, and greatsword swing gusts.
 * A faint always-on ash-wind breeze keeps the hem swaying even at rest.
 * When {@code reduceMotion} is enabled, oscillation amplitude is capped to 35%.
 */
public final class AshvaldCapePhysics {
    public static final int SEGMENT_COUNT = 4;
    public static final float REDUCE_MOTION_SCALE = 0.35f;
    public static final float MAX_DT_SECONDS = 0.05f;

    private static final BoneId[] CAPE_BONES = {
        BoneId.CAPE_0, BoneId.CAPE_1, BoneId.CAPE_2, BoneId.CAPE_3
    };
    private static final float[] STIFFNESS = {26.0f, 20.0f, 15.0f, 11.0f};
    private static final float[] DAMPING = {6.8f, 6.2f, 5.5f, 4.8f};
    private static final float[] WEIGHT_MULT = {0.42f, 0.72f, 0.96f, 1.18f};

    private final float[] pitchRad = new float[SEGMENT_COUNT];
    private final float[] pitchVel = new float[SEGMENT_COUNT];
    private final float[] rollRad = new float[SEGMENT_COUNT];
    private final float[] rollVel = new float[SEGMENT_COUNT];
    private float phaseTime;

    public AshvaldCapePhysics() {}

    public void reset() {
        for (int i = 0; i < SEGMENT_COUNT; i++) {
            pitchRad[i] = 0.0f;
            pitchVel[i] = 0.0f;
            rollRad[i] = 0.0f;
            rollVel[i] = 0.0f;
        }
        phaseTime = 0.0f;
    }

    public void step(
            float dtSeconds,
            float moveSpeed,
            float yawVelocityDegPerSec,
            float verticalVelocity,
            float swordWindForce,
            boolean reduceMotion) {
        if (!Float.isFinite(dtSeconds) || dtSeconds <= 0.0f) {
            return;
        }
        float dt = Math.min(dtSeconds, MAX_DT_SECONDS);
        phaseTime += dt;

        float safeSpeed = Float.isFinite(moveSpeed) ? Math.clamp(moveSpeed, 0.0f, 20.0f) : 0.0f;
        float safeYawVel = Float.isFinite(yawVelocityDegPerSec) ? Math.clamp(yawVelocityDegPerSec, -720.0f, 720.0f) : 0.0f;
        float safeVertVel = Float.isFinite(verticalVelocity) ? Math.clamp(verticalVelocity, -30.0f, 30.0f) : 0.0f;
        float safeWind = Float.isFinite(swordWindForce) ? Math.clamp(swordWindForce, 0.0f, 2.0f) : 0.0f;

        float ampScale = reduceMotion ? REDUCE_MOTION_SCALE : 1.0f;
        float dampScale = reduceMotion ? 1.35f : 1.0f;

        // Positive pitch lifts the cape backward away from the armor back.
        // Heavier responses: speed / swing wind / dive billow the cape much harder.
        float basePitchTarget =
                (0.08f
                                + Math.min(0.72f, safeSpeed * 0.15f)
                                + safeWind * 0.50f
                                + Math.max(0.0f, -safeVertVel) * 0.065f
                                - Math.max(0.0f, safeVertVel) * 0.028f)
                        * ampScale;

        float baseRollTarget = Math.clamp(-safeYawVel * 0.0026f, -0.65f, 0.65f) * ampScale;

        for (int i = 0; i < SEGMENT_COUNT; i++) {
            float wave =
                    (float) Math.sin(phaseTime * (3.4f + safeWind * 4.5f) - i * 0.95f)
                            * (0.06f + safeWind * 0.22f + safeSpeed * 0.025f)
                            * ampScale;
            float sideWave =
                    (float) Math.cos(phaseTime * (2.7f + safeWind * 3.8f) - i * 0.85f)
                            * (0.045f + safeWind * 0.14f)
                            * ampScale;
            // Always-on ash wind: slow traveling gusts keep the hem swaying even
            // at rest, growing toward the tail. Still capped by ampScale (35%).
            float tailFactor = 0.55f + 0.18f * i;
            float idleBreeze =
                    ((float) Math.sin(phaseTime * 1.7f - i * 1.25f) * 0.045f
                                    + (float) Math.sin(phaseTime * 4.3f - i * 2.1f) * 0.018f)
                            * tailFactor
                            * ampScale;

            float parentInfluencePitch = i == 0 ? 0.0f : pitchRad[i - 1] * 0.25f;
            float parentInfluenceRoll = i == 0 ? 0.0f : rollRad[i - 1] * 0.22f;

            float targetPitch =
                    Math.clamp(
                            basePitchTarget * WEIGHT_MULT[i] + wave + idleBreeze + parentInfluencePitch,
                            -0.05f,
                            1.55f);
            float targetRoll =
                    Math.clamp(
                            baseRollTarget * WEIGHT_MULT[i]
                                    + sideWave
                                    + idleBreeze * 0.45f
                                    + parentInfluenceRoll,
                            -0.9f,
                            0.9f);

            float k = STIFFNESS[i];
            float d = DAMPING[i] * dampScale;

            float pAcc = (targetPitch - pitchRad[i]) * k - pitchVel[i] * d;
            pitchVel[i] += pAcc * dt;
            pitchRad[i] = Math.clamp(pitchRad[i] + pitchVel[i] * dt, -0.05f, 1.55f);

            float rAcc = (targetRoll - rollRad[i]) * k - rollVel[i] * d;
            rollVel[i] += rAcc * dt;
            rollRad[i] = Math.clamp(rollRad[i] + rollVel[i] * dt, -0.9f, 0.9f);
        }
    }

    public float pitchRad(int segmentIndex) {
        return pitchRad[segmentIndex];
    }

    public float rollRad(int segmentIndex) {
        return rollRad[segmentIndex];
    }

    public void applyTo(Map<BoneId, BonePose> bonePoses) {
        if (bonePoses == null) {
            return;
        }
        // Springs target the drape relative to the torso. FK bones are chained:
        // adding all four absolute angles used to fold the hem over the head.
        float pitch = 0.0f;
        float roll = 0.0f;
        for (int i = 0; i < SEGMENT_COUNT; i++) {
            bonePoses.put(CAPE_BONES[i], BonePose.rot(pitchRad[i] - pitch, 0.0f, rollRad[i] - roll));
            pitch = pitchRad[i];
            roll = rollRad[i];
        }
    }
}
