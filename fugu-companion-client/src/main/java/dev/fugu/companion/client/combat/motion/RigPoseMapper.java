package dev.fugu.companion.client.combat.motion;

import dev.fugu.companion.client.combat.motion.MotionTimeline.Vec3f;
import dev.fugu.companion.client.combat.motion.MotionTimelineEvaluator.BonePose;
import dev.fugu.companion.client.combat.motion.MotionTimelineEvaluator.EvaluatedFrame;

/**
 * Maps Web 3D Studio {@link MotionTimeline} bone poses ({@code +Z} forward, {@code +X} left,
 * {@code +Y} up) into Minecraft {@code ModelPart} deltas ({@code -Z} forward, {@code +X} left,
 * {@code +Y} down, 16 units/block), world root offsets, and 1st-person view transforms.
 */
public final class RigPoseMapper {
    public static final float MODEL_UNITS_PER_BLOCK = 16.0f;
    public static final float MAX_ROOT_WORLD_OFFSET = 0.8f;
    public static final float REDUCE_MOTION_SCALE = 0.6f;
    private static final float MAX_FP_TX_MIN = -0.32f;
    private static final float MAX_FP_TX_MAX = 0.28f;
    private static final float MAX_FP_TY_MIN = -0.24f;
    private static final float MAX_FP_TY_MAX = 0.34f;
    private static final float MAX_FP_TZ_MIN = -0.45f;
    private static final float MAX_FP_TZ_MAX = 0.35f;
    private static final float MAX_FP_ROT_DEG = 55.0f;

    private RigPoseMapper() {}

    public record ModelPartDelta(
            float dx, float dy, float dz, float rxRad, float ryRad, float rzRad) {
        public static final ModelPartDelta ZERO = new ModelPartDelta(0f, 0f, 0f, 0f, 0f, 0f);
    }

    public record FirstPersonDelta(
            float tx, float ty, float tz, float rxDeg, float ryDeg, float rzDeg) {
        public static final FirstPersonDelta ZERO = new FirstPersonDelta(0f, 0f, 0f, 0f, 0f, 0f);
    }

    /**
     * Converts a {@link BonePose} using exact SO(3) rotation {@code R_x(pi) = diag(1, -1, -1)}:
     * position {@code (+16px, -16py, -16pz)} and rotation {@code (+rx, -ry, -rz)} in radians.
     */
    public static ModelPartDelta toModelPartDelta(BonePose pose, float blendWeight) {
        float w = clampWeight(blendWeight);
        if (pose == null || w <= 0f) {
            return ModelPartDelta.ZERO;
        }
        Vec3f pos = pose.pos();
        Vec3f rot = pose.rot();
        float dx = pos.x() * MODEL_UNITS_PER_BLOCK * w;
        float dy = -pos.y() * MODEL_UNITS_PER_BLOCK * w;
        float dz = -pos.z() * MODEL_UNITS_PER_BLOCK * w;
        float rxRad = degToRad(rot.x()) * w;
        float ryRad = -degToRad(rot.y()) * w;
        float rzRad = -degToRad(rot.z()) * w;
        return new ModelPartDelta(dx, dy, dz, rxRad, ryRad, rzRad);
    }

    /**
     * Computes the world-space root displacement {@code (wx, wy, wz)} in blocks for
     * {@code AvatarRenderer.setupRotations}, safely clamped to {@code [-0.8, 0.8]} per axis.
     */
    public static Vec3f toRootWorldOffset(BonePose bodyPose, float bodyYawDeg, float blendWeight) {
        float w = clampWeight(blendWeight);
        if (bodyPose == null || w <= 0f) {
            return Vec3f.ZERO;
        }
        Vec3f pos = bodyPose.pos();
        float lx = pos.x() * w;
        float ly = pos.y() * w;
        float lz = pos.z() * w;
        double yawRad = Math.toRadians(Float.isFinite(bodyYawDeg) ? bodyYawDeg : 0.0);
        double cos = Math.cos(yawRad);
        double sin = Math.sin(yawRad);
        float wx = clamp((float) (cos * lx - sin * lz), -MAX_ROOT_WORLD_OFFSET, MAX_ROOT_WORLD_OFFSET);
        float wy = clamp(ly, -MAX_ROOT_WORLD_OFFSET, MAX_ROOT_WORLD_OFFSET);
        float wz = clamp((float) (sin * lx + cos * lz), -MAX_ROOT_WORLD_OFFSET, MAX_ROOT_WORLD_OFFSET);
        return new Vec3f(wx, wy, wz);
    }

    /**
     * Maps arm and (for main-hand only) {@code weapon} poses into smooth 1st-person swing/recoil
     * offsets and rotations. Off-hand ignores the main {@code weapon} bone and scales {@code leftArm}
     * softly so shields/totems remain stable during main-hand slashes.
     */
    public static FirstPersonDelta toFirstPersonDelta(
            EvaluatedFrame frame, float blendWeight, boolean mainHand, boolean reduceMotion) {
        float w = clampWeight(blendWeight);
        if (frame == null || w <= 0f) {
            return FirstPersonDelta.ZERO;
        }
        BonePose arm = frame.bone(mainHand ? "rightArm" : "leftArm");
        BonePose weapon = mainHand ? frame.bone("weapon") : BonePose.ZERO;
        float scale = w * (reduceMotion ? REDUCE_MOTION_SCALE : 1.0f);
        float armPosWeight = mainHand ? 1.05f : 0.35f;
        float armRotWeight = mainHand ? 0.65f : 0.35f;
        float weaponPosWeight = mainHand ? 1.05f : 0.0f;
        float weaponRotWeight = mainHand ? 0.85f : 0.0f;
        float swingSweepX = mainHand ? -arm.rot().y() * 0.0045f : 0.0f;

        float tx =
                clamp(
                        (-arm.pos().x() * armPosWeight
                                        - weapon.pos().x() * weaponPosWeight
                                        + swingSweepX)
                                * scale,
                        MAX_FP_TX_MIN,
                        MAX_FP_TX_MAX);
        float ty =
                clamp(
                        (arm.pos().y() * armPosWeight + weapon.pos().y() * weaponPosWeight)
                                * scale,
                        MAX_FP_TY_MIN,
                        MAX_FP_TY_MAX);
        float tz =
                clamp(
                        (-arm.pos().z() * armPosWeight - weapon.pos().z() * weaponPosWeight)
                                * scale,
                        MAX_FP_TZ_MIN,
                        MAX_FP_TZ_MAX);

        float rxDeg =
                clamp(
                        (arm.rot().x() * armRotWeight + weapon.rot().x() * weaponRotWeight)
                                * scale,
                        -MAX_FP_ROT_DEG,
                        MAX_FP_ROT_DEG);
        float ryDeg =
                clamp(
                        (-arm.rot().y() * armRotWeight - weapon.rot().y() * weaponRotWeight)
                                * scale,
                        -MAX_FP_ROT_DEG,
                        MAX_FP_ROT_DEG);
        float rzDeg =
                clamp(
                        (-arm.rot().z() * armRotWeight - weapon.rot().z() * weaponRotWeight)
                                * scale,
                        -MAX_FP_ROT_DEG,
                        MAX_FP_ROT_DEG);
        return new FirstPersonDelta(tx, ty, tz, rxDeg, ryDeg, rzDeg);
    }

    private static float clampWeight(float blendWeight) {
        if (!Float.isFinite(blendWeight)) {
            return 0f;
        }
        return Math.max(0f, Math.min(1f, blendWeight));
    }

    private static float degToRad(float deg) {
        if (!Float.isFinite(deg)) {
            return 0f;
        }
        return (float) Math.toRadians(deg);
    }

    private static float clamp(float value, float min, float max) {
        if (!Float.isFinite(value)) {
            return 0f;
        }
        float clamped = Math.max(min, Math.min(max, value));
        return clamped == 0f ? 0f : clamped;
    }
}
