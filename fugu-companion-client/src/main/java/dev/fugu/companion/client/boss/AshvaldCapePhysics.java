package dev.fugu.companion.client.boss;

import dev.fugu.companion.client.boss.AshvaldSkeletonMath.BoneId;
import dev.fugu.companion.client.boss.AshvaldSkeletonMath.BonePose;
import java.util.Map;

/**
 * 144fps spring-damper physics simulation for Ashvald's 4-segment tattered cape (CAPE_0..CAPE_3).
 * Responds to movement speed, yaw turn velocity, vertical leap/dive velocity, and greatsword swing gusts.
 * When {@code reduceMotion} is enabled, oscillation amplitude is capped to 35%.
 */
public final class AshvaldCapePhysics {
    public static final int SEGMENT_COUNT = 4;
    public static final float REDUCE_MOTION_SCALE = 0.35f;
    public static final float MAX_DT_SECONDS = 0.05f;

    private static final BoneId[] CAPE_BONES = {
        BoneId.CAPE_0, BoneId.CAPE_1, BoneId.CAPE_2, BoneId.CAPE_3
    };
    private static final float[] STIFFNESS = {28.0f, 22.0f, 17.0f, 13.0f};
    private static final float[] DAMPING = {7.5f, 6.8f, 6.0f, 5.2f};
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
        float basePitchTarget =
                (0.06f
                                + Math.min(0.68f, safeSpeed * 0.14f)
                                + safeWind * 0.42f
                                + Math.max(0.0f, -safeVertVel) * 0.055f
                                - Math.max(0.0f, safeVertVel) * 0.025f)
                        * ampScale;

        float baseRollTarget = Math.clamp(-safeYawVel * 0.0022f, -0.55f, 0.55f) * ampScale;

        for (int i = 0; i < SEGMENT_COUNT; i++) {
            float wave =
                    (float) Math.sin(phaseTime * (3.4f + safeWind * 4.5f) - i * 0.95f)
                            * (0.045f + safeWind * 0.16f + safeSpeed * 0.02f)
                            * ampScale;
            float sideWave =
                    (float) Math.cos(phaseTime * (2.7f + safeWind * 3.8f) - i * 0.85f)
                            * (0.03f + safeWind * 0.10f)
                            * ampScale;

            float parentInfluencePitch = i == 0 ? 0.0f : pitchRad[i - 1] * 0.25f;
            float parentInfluenceRoll = i == 0 ? 0.0f : rollRad[i - 1] * 0.22f;

            float targetPitch =
                    Math.clamp(basePitchTarget * WEIGHT_MULT[i] + wave + parentInfluencePitch, -0.05f, 1.35f);
            float targetRoll =
                    Math.clamp(baseRollTarget * WEIGHT_MULT[i] + sideWave + parentInfluenceRoll, -0.75f, 0.75f);

            float k = STIFFNESS[i];
            float d = DAMPING[i] * dampScale;

            float pAcc = (targetPitch - pitchRad[i]) * k - pitchVel[i] * d;
            pitchVel[i] += pAcc * dt;
            pitchRad[i] = Math.clamp(pitchRad[i] + pitchVel[i] * dt, -0.05f, 1.35f);

            float rAcc = (targetRoll - rollRad[i]) * k - rollVel[i] * d;
            rollVel[i] += rAcc * dt;
            rollRad[i] = Math.clamp(rollRad[i] + rollVel[i] * dt, -0.75f, 0.75f);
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
        for (int i = 0; i < SEGMENT_COUNT; i++) {
            bonePoses.put(CAPE_BONES[i], BonePose.rot(pitchRad[i], 0.0f, rollRad[i]));
        }
    }
}
