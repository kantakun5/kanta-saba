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
    public static final float MAX_ROOT_WORLD_OFFSET = 3.2f;
    public static final float ROOT_ROTATION_PIVOT_Y = 0.90f;
    public static final float MIN_ROOT_SCALE = 0.55f;
    public static final float MAX_ROOT_SCALE = 1.85f;
    public static final float MIN_WEAPON_SCALE = 0.25f;
    public static final float MAX_WEAPON_SCALE = 3.0f;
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

    public record RootTransform(
            float wx,
            float wy,
            float wz,
            float rxDeg,
            float ryDeg,
            float rzDeg,
            float sx,
            float sy,
            float sz) {
        public static final RootTransform IDENTITY =
                new RootTransform(0f, 0f, 0f, 0f, 0f, 0f, 1f, 1f, 1f);

        public RootTransform {
            wx = cleanFinite(wx, 0f);
            wy = cleanFinite(wy, 0f);
            wz = cleanFinite(wz, 0f);
            rxDeg = cleanFinite(rxDeg, 0f);
            ryDeg = cleanFinite(ryDeg, 0f);
            rzDeg = cleanFinite(rzDeg, 0f);
            sx = cleanFinite(sx, 1f);
            sy = cleanFinite(sy, 1f);
            sz = cleanFinite(sz, 1f);
        }
    }

    public record WeaponTransform(
            float tx,
            float ty,
            float tz,
            float rxDeg,
            float ryDeg,
            float rzDeg,
            float sx,
            float sy,
            float sz,
            boolean rootSpace) {
        public static final WeaponTransform IDENTITY =
                new WeaponTransform(0f, 0f, 0f, 0f, 0f, 0f, 1f, 1f, 1f, false);

        public WeaponTransform {
            tx = cleanFinite(tx, 0f);
            ty = cleanFinite(ty, 0f);
            tz = cleanFinite(tz, 0f);
            rxDeg = cleanFinite(rxDeg, 0f);
            ryDeg = cleanFinite(ryDeg, 0f);
            rzDeg = cleanFinite(rzDeg, 0f);
            sx = cleanFinite(sx, 1f);
            sy = cleanFinite(sy, 1f);
            sz = cleanFinite(sz, 1f);
        }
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
     * {@code AvatarRenderer.setupRotations}, safely clamped to {@code [-3.2, 3.2]} per axis.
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
     * Computes full V2 actor root transform (world translation, unconstrained Euler rotation for
     * somersaults/spins, and squash/stretch scale). Falls back to {@code body.pos} when
     * {@code root.pos} is zero for 100% V1 backward compatibility.
     */
    public static RootTransform toRootTransform(
            EvaluatedFrame frame, float bodyYawDeg, float blendWeight, boolean reduceMotion) {
        float w = clampWeight(blendWeight);
        if (frame == null || w <= 0f) {
            return RootTransform.IDENTITY;
        }
        BonePose root = frame.bone("root");
        BonePose body = frame.bone("body");
        boolean useBodyFallback = !isNonZeroVec(root.pos()) && !frame.hasAnyRootPos();
        Vec3f srcPos = useBodyFallback ? body.pos() : root.pos();
        float transWeight = w * (reduceMotion ? REDUCE_MOTION_SCALE : 1.0f);
        float lx = srcPos.x() * transWeight;
        float ly = srcPos.y() * transWeight;
        float lz = srcPos.z() * transWeight;
        double yawRad = Math.toRadians(Float.isFinite(bodyYawDeg) ? bodyYawDeg : 0.0);
        double cos = Math.cos(yawRad);
        double sin = Math.sin(yawRad);
        float wx = clamp((float) (cos * lx - sin * lz), -MAX_ROOT_WORLD_OFFSET, MAX_ROOT_WORLD_OFFSET);
        float wy = clamp(ly, -MAX_ROOT_WORLD_OFFSET, MAX_ROOT_WORLD_OFFSET);
        float wz = clamp((float) (sin * lx + cos * lz), -MAX_ROOT_WORLD_OFFSET, MAX_ROOT_WORLD_OFFSET);

        float rotScaleWeight = w * (reduceMotion ? 0.5f : 1.0f);
        float rxDeg = cleanFinite(root.rot().x() * rotScaleWeight, 0f);
        float ryDeg = cleanFinite(root.rot().y() * rotScaleWeight, 0f);
        float rzDeg = cleanFinite(root.rot().z() * rotScaleWeight, 0f);

        Vec3f sc = root.scale();
        float sx = clampScale(1.0f + (sc.x() - 1.0f) * rotScaleWeight, MIN_ROOT_SCALE, MAX_ROOT_SCALE);
        float sy = clampScale(1.0f + (sc.y() - 1.0f) * rotScaleWeight, MIN_ROOT_SCALE, MAX_ROOT_SCALE);
        float sz = clampScale(1.0f + (sc.z() - 1.0f) * rotScaleWeight, MIN_ROOT_SCALE, MAX_ROOT_SCALE);
        return new RootTransform(wx, wy, wz, rxDeg, ryDeg, rzDeg, sx, sy, sz);
    }

    /**
     * Maps a {@code weapon} or {@code leftWeapon} {@link BonePose} into V2 weapon transform
     * (translation in blocks, Euler rotation in degrees, clamped smear scale, and root-space flag).
     */
    public static WeaponTransform toWeaponTransform(
            BonePose pose, float blendWeight, boolean reduceMotion) {
        float w = clampWeight(blendWeight);
        if (pose == null || w <= 0f) {
            return WeaponTransform.IDENTITY;
        }
        Vec3f pos = pose.pos();
        Vec3f rot = pose.rot();
        Vec3f sc = pose.scale();
        float tx = cleanFinite(pos.x() * w, 0f);
        float ty = cleanFinite(pos.y() * w, 0f);
        float tz = cleanFinite(pos.z() * w, 0f);
        float rxDeg = cleanFinite(rot.x() * w, 0f);
        float ryDeg = cleanFinite(rot.y() * w, 0f);
        float rzDeg = cleanFinite(rot.z() * w, 0f);
        float minScale = reduceMotion ? 0.65f : MIN_WEAPON_SCALE;
        float maxScale = reduceMotion ? 1.8f : MAX_WEAPON_SCALE;
        float sx = clampScale(1.0f + (sc.x() - 1.0f) * w, minScale, maxScale);
        float sy = clampScale(1.0f + (sc.y() - 1.0f) * w, minScale, maxScale);
        float sz = clampScale(1.0f + (sc.z() - 1.0f) * w, minScale, maxScale);
        boolean rootSpace = MotionTimeline.SPACE_ROOT.equals(pose.space());
        return new WeaponTransform(tx, ty, tz, rxDeg, ryDeg, rzDeg, sx, sy, sz, rootSpace);
    }

    /**
     * Maps arm, forearm, and weapon poses into smooth 1st-person swing/recoil offsets and
     * rotations. Main-hand blends {@code rightArm}, {@code rightForearm} (0.35 rot weight), and
     * {@code weapon}. Off-hand ignores the main {@code weapon} bone and animates {@code leftWeapon}
     * + {@code leftForearm} when {@code leftWeapon} is active, keeping shields/totems stable when
     * {@code leftWeapon} is zero.
     */
    public static FirstPersonDelta toFirstPersonDelta(
            EvaluatedFrame frame, float blendWeight, boolean mainHand, boolean reduceMotion) {
        return toFirstPersonDelta(frame, blendWeight, mainHand, reduceMotion, false);
    }

    /**
     * Maps arm, forearm, and weapon poses into smooth 1st-person swing/recoil offsets and
     * rotations, cleanly mirroring {@code tx}, {@code ryDeg}, and {@code rzDeg} for left-handed
     * players ({@code leftHanded == true}).
     */
    public static FirstPersonDelta toFirstPersonDelta(
            EvaluatedFrame frame,
            float blendWeight,
            boolean mainHand,
            boolean reduceMotion,
            boolean leftHanded) {
        float w = clampWeight(blendWeight);
        if (frame == null || w <= 0f) {
            return FirstPersonDelta.ZERO;
        }
        BonePose arm = frame.bone(mainHand ? "rightArm" : "leftArm");
        BonePose forearm = frame.bone(mainHand ? "rightForearm" : "leftForearm");
        BonePose weapon = mainHand ? frame.bone("weapon") : frame.bone("leftWeapon");
        boolean hasOffhandWeapon = !mainHand && isNonZeroPose(weapon);
        float scale = w * (reduceMotion ? REDUCE_MOTION_SCALE : 1.0f);
        float armPosWeight = mainHand ? 1.05f : (hasOffhandWeapon ? 0.65f : 0.35f);
        float armRotWeight = mainHand ? 0.65f : (hasOffhandWeapon ? 0.45f : 0.35f);
        float forearmRotWeight = mainHand ? 0.35f : (hasOffhandWeapon ? 0.25f : 0.20f);
        float weaponPosWeight = mainHand ? 1.05f : (hasOffhandWeapon ? 0.75f : 0.0f);
        float weaponRotWeight = mainHand ? 0.85f : (hasOffhandWeapon ? 0.65f : 0.0f);
        float swingSweepX =
                mainHand
                        ? -arm.rot().y() * 0.0045f
                        : (hasOffhandWeapon ? -arm.rot().y() * 0.0030f : 0.0f);
        float mirrorSign = leftHanded ? -1.0f : 1.0f;

        float rawTx =
                clamp(
                        (-arm.pos().x() * armPosWeight
                                        - weapon.pos().x() * weaponPosWeight
                                        + swingSweepX)
                                * scale,
                        MAX_FP_TX_MIN,
                        MAX_FP_TX_MAX);
        float tx = cleanFinite(rawTx * mirrorSign, 0f);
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
                        (arm.rot().x() * armRotWeight
                                        + forearm.rot().x() * forearmRotWeight
                                        + weapon.rot().x() * weaponRotWeight)
                                * scale,
                        -MAX_FP_ROT_DEG,
                        MAX_FP_ROT_DEG);
        float ryDeg =
                cleanFinite(
                        clamp(
                                        (-arm.rot().y() * armRotWeight
                                                        - forearm.rot().y() * forearmRotWeight
                                                        - weapon.rot().y() * weaponRotWeight)
                                                * scale,
                                        -MAX_FP_ROT_DEG,
                                        MAX_FP_ROT_DEG)
                                * mirrorSign,
                        0f);
        float rzDeg =
                cleanFinite(
                        clamp(
                                        (-arm.rot().z() * armRotWeight
                                                        - forearm.rot().z() * forearmRotWeight
                                                        - weapon.rot().z() * weaponRotWeight)
                                                * scale,
                                        -MAX_FP_ROT_DEG,
                                        MAX_FP_ROT_DEG)
                                * mirrorSign,
                        0f);
        return new FirstPersonDelta(tx, ty, tz, rxDeg, ryDeg, rzDeg);
    }

    private static boolean isNonZeroVec(Vec3f v) {
        if (v == null) {
            return false;
        }
        return Math.abs(v.x()) + Math.abs(v.y()) + Math.abs(v.z()) > 1e-5f;
    }

    private static boolean isNonZeroPose(BonePose pose) {
        if (pose == null) {
            return false;
        }
        return isNonZeroVec(pose.pos()) || isNonZeroVec(pose.rot());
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

    private static float cleanFinite(float value, float fallback) {
        if (!Float.isFinite(value)) {
            return fallback;
        }
        return value == 0f ? 0f : value;
    }

    private static float clampScale(float value, float min, float max) {
        float v = Float.isFinite(value) ? value : 1.0f;
        return Math.max(min, Math.min(max, v));
    }

    private static float clamp(float value, float min, float max) {
        if (!Float.isFinite(value)) {
            return 0f;
        }
        float clamped = Math.max(min, Math.min(max, value));
        return clamped == 0f ? 0f : clamped;
    }
}
