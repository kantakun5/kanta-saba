package dev.fugu.companion.fabric.client;

import dev.fugu.companion.client.combat.motion.MotionTimeline;
import dev.fugu.companion.client.combat.motion.MotionTimeline.Vec3f;
import dev.fugu.companion.client.combat.motion.MotionTimelineEvaluator.BonePose;
import dev.fugu.companion.client.combat.motion.MotionTimelineEvaluator.EvaluatedFrame;
import dev.fugu.companion.client.combat.motion.RigPoseMapper;
import dev.fugu.companion.client.combat.motion.RigPoseMapper.ModelPartDelta;
import dev.fugu.companion.client.combat.motion.RigPoseMapper.RootTransform;
import dev.fugu.companion.client.combat.motion.RigPoseMapper.WeaponTransform;
import org.joml.Matrix3f;
import org.joml.Matrix4f;
import org.joml.Quaternionf;
import org.joml.Quaternionfc;
import org.joml.Vector3f;

/**
 * Pure-Java + JOML math for V2 combat skeletal rendering: hip-pivoted Torso FK (carrying head,
 * helmet, chestplate, and both shoulders with zero gaps), root somersault/scale pivot transforms,
 * and weapon transform helpers matching Web 3D Studio 1:1.
 */
public final class CombatRigV2Math {
    /** Hip pivot Y in Minecraft {@code ModelPart} pixel space (12px below neck, at top of legs). */
    public static final float HIP_PIVOT_Y = 12.0f;

    /** Actor ground/feet Y in Minecraft {@code ModelPart} block space (24px / 16 = 1.50 blocks). */
    public static final float MODEL_SPACE_FEET_Y = 1.50f;

    /** Vanilla {@code AvatarRenderer.scale} uniform scale ({@code 15 / 16 = 0.9375f}). */
    public static final float AVATAR_RENDER_SCALE = 0.9375f;

    /** Vanilla {@code LivingEntityRenderer.submit} vertical model offset ({@code -1.501f}). */
    public static final float LIVING_MODEL_OFFSET_Y = 1.501f;

    private static final float MIN_FP_WEAPON_SCALE = 0.85f;
    private static final float MAX_FP_WEAPON_SCALE = 1.25f;
    private static final float EPS = 1.0e-4f;

    private CombatRigV2Math() {}

    /** Position (pixels) and ZYX Euler rotation (radians) of a single {@code ModelPart}. */
    public record PartTransform(
            float x, float y, float z, float xRot, float yRot, float zRot) {
        public static final PartTransform ZERO = new PartTransform(0f, 0f, 0f, 0f, 0f, 0f);
    }

    /** Solved V2 upper- and lower-body transforms for one humanoid/player/armor model frame. */
    public record TorsoFkResult(
            PartTransform body,
            PartTransform head,
            PartTransform rightArm,
            PartTransform leftArm,
            PartTransform rightLeg,
            PartTransform leftLeg) {}

    /**
     * Computes hip-pivoted Torso FK transforms for {@code body}, {@code head}, {@code rightArm},
     * {@code leftArm}, {@code rightLeg}, and {@code leftLeg}, smoothly blended by
     * {@code blendWeight} from the vanilla post-{@code setupAnim} poses.
     */
    public static TorsoFkResult computeTorsoFk(
            EvaluatedFrame frame,
            float blendWeight,
            boolean leftHanded,
            PartTransform vanillaBody,
            PartTransform vanillaHead,
            PartTransform vanillaRightArm,
            PartTransform vanillaLeftArm,
            PartTransform vanillaRightLeg,
            PartTransform vanillaLeftLeg,
            Vector3f initBodyPos,
            Vector3f initHeadPos,
            Vector3f initRightArmPos,
            Vector3f initLeftArmPos,
            Vector3f initRightLegPos,
            Vector3f initLeftLegPos) {
        return computeTorsoFk(
                frame,
                blendWeight,
                leftHanded,
                vanillaBody,
                vanillaHead,
                vanillaRightArm,
                vanillaLeftArm,
                vanillaRightLeg,
                vanillaLeftLeg,
                initBodyPos,
                initHeadPos,
                initRightArmPos,
                initLeftArmPos,
                initRightLegPos,
                initLeftLegPos,
                blendWeight,
                false);
    }

    /**
     * Computes hip-pivoted Torso FK transforms with separate lower-body {@code legBlendWeight}
     * and optional {@code additiveHead} look preservation for locomotion-aware idle stances.
     */
    public static TorsoFkResult computeTorsoFk(
            EvaluatedFrame frame,
            float blendWeight,
            boolean leftHanded,
            PartTransform vanillaBody,
            PartTransform vanillaHead,
            PartTransform vanillaRightArm,
            PartTransform vanillaLeftArm,
            PartTransform vanillaRightLeg,
            PartTransform vanillaLeftLeg,
            Vector3f initBodyPos,
            Vector3f initHeadPos,
            Vector3f initRightArmPos,
            Vector3f initLeftArmPos,
            Vector3f initRightLegPos,
            Vector3f initLeftLegPos,
            float legBlendWeight,
            boolean additiveHead) {
        float w = clamp01(blendWeight);
        if (frame == null || w <= 0.0f) {
            return new TorsoFkResult(
                    vanillaBody,
                    vanillaHead,
                    vanillaRightArm,
                    vanillaLeftArm,
                    vanillaRightLeg,
                    vanillaLeftLeg);
        }

        ModelPartDelta bodyDelta = RigPoseMapper.toModelPartDelta(frame.bone("body"), 1.0f);
        ModelPartDelta headDelta = RigPoseMapper.toModelPartDelta(frame.bone("head"), 1.0f);
        ModelPartDelta mainArmDelta = RigPoseMapper.toModelPartDelta(frame.bone("rightArm"), 1.0f);
        ModelPartDelta offArmDelta = RigPoseMapper.toModelPartDelta(frame.bone("leftArm"), 1.0f);
        ModelPartDelta rightLegDelta = RigPoseMapper.toModelPartDelta(frame.bone("rightLeg"), 1.0f);
        ModelPartDelta leftLegDelta = RigPoseMapper.toModelPartDelta(frame.bone("leftLeg"), 1.0f);

        ModelPartDelta rightArmDelta = leftHanded ? offArmDelta : mainArmDelta;
        ModelPartDelta leftArmDelta = leftHanded ? mainArmDelta : offArmDelta;
        float armMirrorSign = leftHanded ? -1.0f : 1.0f;

        // Match Web Studio clip-wide hasAnyRootPos: only treat body.pos as V1 root world fallback
        // when the clip has no root.pos animation anywhere (and current root.pos is zero).
        boolean useBodyAsRootFallback =
                !isNonZeroVec(frame.bone("root").pos()) && !frame.hasAnyRootPos();
        float bodyShiftX = useBodyAsRootFallback ? 0.0f : bodyDelta.dx();
        float bodyShiftY = useBodyAsRootFallback ? 0.0f : bodyDelta.dy();
        float bodyShiftZ = useBodyAsRootFallback ? 0.0f : bodyDelta.dz();

        Quaternionf qBodyVanilla = fromModelPartZyx(vanillaBody);
        Quaternionf qBodyTarget = toModelPartQuaternion(bodyDelta, false);
        Quaternionf qBody = slerp(qBodyVanilla, qBodyTarget, w);

        Vector3f hipBase = new Vector3f(0.0f, HIP_PIVOT_Y, 0.0f);
        Vector3f hipBlended =
                new Vector3f(bodyShiftX * w, HIP_PIVOT_Y + bodyShiftY * w, bodyShiftZ * w);

        // Solve body origin around hip pivot so hips stay locked at (0, 12, 0) during forward leans.
        PartTransform solvedBody =
                solveTorsoChild(
                        vanillaBody,
                        initBodyPos,
                        hipBase,
                        hipBlended,
                        qBodyVanilla,
                        qBody,
                        0.0f,
                        0.0f,
                        0.0f,
                        qBody,
                        w);

        // Head is a rigid child of torso at the neck; idle stances keep vanilla look additive.
        Quaternionf qHeadVanilla = fromModelPartZyx(vanillaHead);
        Quaternionf qStanceHead =
                new Quaternionf(qBodyTarget).mul(toModelPartQuaternion(headDelta, false));
        Quaternionf qHeadTarget =
                additiveHead ? new Quaternionf(qHeadVanilla).mul(qStanceHead) : qStanceHead;
        Quaternionf qHead = slerp(qHeadVanilla, qHeadTarget, w);
        PartTransform solvedHead =
                solveTorsoChild(
                        vanillaHead,
                        initHeadPos,
                        hipBase,
                        hipBlended,
                        qBodyVanilla,
                        qBody,
                        headDelta.dx(),
                        headDelta.dy(),
                        headDelta.dz(),
                        qHead,
                        w);

        // Shoulders/arms are rigid children of torso so leaning/twisting carries arms with zero gaps.
        Quaternionf qRightArmTarget =
                new Quaternionf(qBodyTarget).mul(toModelPartQuaternion(rightArmDelta, leftHanded));
        Quaternionf qRightArm = slerp(fromModelPartZyx(vanillaRightArm), qRightArmTarget, w);
        PartTransform solvedRightArm =
                solveTorsoChild(
                        vanillaRightArm,
                        initRightArmPos,
                        hipBase,
                        hipBlended,
                        qBodyVanilla,
                        qBody,
                        rightArmDelta.dx() * armMirrorSign,
                        rightArmDelta.dy(),
                        rightArmDelta.dz(),
                        qRightArm,
                        w);

        Quaternionf qLeftArmTarget =
                new Quaternionf(qBodyTarget).mul(toModelPartQuaternion(leftArmDelta, leftHanded));
        Quaternionf qLeftArm = slerp(fromModelPartZyx(vanillaLeftArm), qLeftArmTarget, w);
        PartTransform solvedLeftArm =
                solveTorsoChild(
                        vanillaLeftArm,
                        initLeftArmPos,
                        hipBase,
                        hipBlended,
                        qBodyVanilla,
                        qBody,
                        leftArmDelta.dx() * armMirrorSign,
                        leftArmDelta.dy(),
                        leftArmDelta.dz(),
                        qLeftArm,
                        w);

        // Legs pivot independently from the hip sockets.
        float wLeg = clamp01(legBlendWeight);
        PartTransform solvedRightLeg =
                solveIndependentPart(vanillaRightLeg, initRightLegPos, rightLegDelta, false, wLeg);
        PartTransform solvedLeftLeg =
                solveIndependentPart(vanillaLeftLeg, initLeftLegPos, leftLegDelta, false, wLeg);

        return new TorsoFkResult(
                solvedBody,
                solvedHead,
                solvedRightArm,
                solvedLeftArm,
                solvedRightLeg,
                solvedLeftLeg);
    }

    /**
     * Builds the JOML quaternion in Minecraft {@code ModelPart} space matching Web Studio's
     * {@code YXZ} Euler order ({@code R_y(ry) * R_x(rx) * R_z(rz)}).
     */
    public static Quaternionf toModelPartQuaternion(ModelPartDelta delta, boolean mirrorX) {
        if (delta == null) {
            return new Quaternionf();
        }
        float mirrorSign = mirrorX ? -1.0f : 1.0f;
        return new Quaternionf()
                .rotationYXZ(delta.ryRad() * mirrorSign, delta.rxRad(), delta.rzRad() * mirrorSign);
    }

    /** Reconstructs the quaternion that {@code ModelPart.translateAndRotate} applies via ZYX. */
    public static Quaternionf fromModelPartZyx(PartTransform part) {
        if (part == null) {
            return new Quaternionf();
        }
        return new Quaternionf().rotationZYX(part.zRot(), part.yRot(), part.xRot());
    }

    /**
     * Extracts ZYX Euler angles {@code (xRot, yRot, zRot)} such that
     * {@code new Quaternionf().rotationZYX(zRot, yRot, xRot)} reproduces {@code q} exactly.
     */
    public static Vector3f quaternionToModelPartZyx(Quaternionfc q) {
        if (q == null) {
            return new Vector3f();
        }
        return new Matrix3f().rotation(q).getEulerAnglesZYX(new Vector3f());
    }

    /**
     * Converts Studio {@link RootTransform} Euler angles ({@code +Z} forward, {@code +X} left,
     * {@code +Y} up) into Minecraft {@code AvatarRenderer.setupRotations} space ({@code -Z}
     * forward, {@code -X} left, {@code +Y} up) via exact {@code R_y(pi) = diag(-1, +1, -1)}
     * conjugation: {@code (+ry, -rx, -rz)} in YXZ order.
     *
     * <p>Positive {@code rxDeg} leans/somersaults forward toward {@code -Z}, matching Web Studio 1:1.
     */
    public static Quaternionf rootRotationQuaternion(RootTransform rt) {
        if (rt == null) {
            return new Quaternionf();
        }
        float rxRad = (float) Math.toRadians(rt.rxDeg());
        float ryRad = (float) Math.toRadians(rt.ryDeg());
        float rzRad = (float) Math.toRadians(rt.rzDeg());
        return new Quaternionf().rotationYXZ(ryRad, -rxRad, -rzRad);
    }

    /**
     * Applies full V2 root translation, hip-centered somersault rotation (around
     * {@link RigPoseMapper#ROOT_ROTATION_PIVOT_Y}), and squash/stretch scale to a 4x4 matrix in
     * {@code AvatarRenderer.setupRotations} space.
     */
    public static Matrix4f applyRootTransformMatrix(
            Matrix4f mat, RootTransform rt, float bodyRotDeg, float hitstopJitterX) {
        if (mat == null || rt == null) {
            return mat;
        }
        Vector3f localOffset =
                new Vector3f(rt.wx(), rt.wy(), rt.wz())
                        .rotateY((float) -Math.toRadians(180.0 - bodyRotDeg));
        float tx = localOffset.x + hitstopJitterX;
        float ty = localOffset.y;
        float tz = localOffset.z;
        if (Math.abs(tx) > 1e-6f || Math.abs(ty) > 1e-6f || Math.abs(tz) > 1e-6f) {
            mat.translate(tx, ty, tz);
        }
        boolean hasRot =
                Math.abs(rt.rxDeg()) > EPS
                        || Math.abs(rt.ryDeg()) > EPS
                        || Math.abs(rt.rzDeg()) > EPS;
        boolean hasScale =
                Math.abs(rt.sx() - 1.0f) > EPS
                        || Math.abs(rt.sy() - 1.0f) > EPS
                        || Math.abs(rt.sz() - 1.0f) > EPS;
        if (hasRot || hasScale) {
            float pivotY = RigPoseMapper.ROOT_ROTATION_PIVOT_Y;
            mat.translate(0.0f, pivotY, 0.0f);
            if (hasRot) {
                mat.rotate(rootRotationQuaternion(rt));
            }
            if (hasScale) {
                mat.scale(rt.sx(), rt.sy(), rt.sz());
            }
            mat.translate(0.0f, -pivotY, 0.0f);
        }
        return mat;
    }

    /** Returns true when {@code rt} carries any non-zero root rotation. */
    public static boolean hasRootRotation(RootTransform rt) {
        if (rt == null) {
            return false;
        }
        return Math.abs(rt.rxDeg()) > EPS
                || Math.abs(rt.ryDeg()) > EPS
                || Math.abs(rt.rzDeg()) > EPS;
    }

    /** Returns true when {@code rt} carries any non-identity root scale. */
    public static boolean hasRootScale(RootTransform rt) {
        if (rt == null) {
            return false;
        }
        return Math.abs(rt.sx() - 1.0f) > EPS
                || Math.abs(rt.sy() - 1.0f) > EPS
                || Math.abs(rt.sz() - 1.0f) > EPS;
    }

    /** Safe reciprocal scale for undoing root squash/stretch without division by zero. */
    public static float safeInverseScale(float scale) {
        if (!Float.isFinite(scale) || Math.abs(scale) <= EPS) {
            return 1.0f;
        }
        return 1.0f / scale;
    }

    /**
     * Maps {@link RigPoseMapper#ROOT_ROTATION_PIVOT_Y} ({@code 0.90f}) from
     * {@code AvatarRenderer.setupRotations} space into post-{@code LivingEntityRenderer} model
     * space (after {@code scale(-1,-1,1)}, {@code scale(avatarScale)}, {@code translate(0,-1.501,0)}).
     */
    public static float modelSpaceRootPivotY(float avatarScale) {
        float s = (Float.isFinite(avatarScale) && Math.abs(avatarScale) > EPS)
                ? avatarScale
                : AVATAR_RENDER_SCALE;
        return LIVING_MODEL_OFFSET_Y - (RigPoseMapper.ROOT_ROTATION_PIVOT_Y / s);
    }

    /**
     * Returns the exact inverse root rotation conjugated into post-{@code scale(-1,-1,1)} model
     * space: {@code S_flip * R_root^-1 * S_flip}, where {@code S_flip = diag(-1, -1, +1) = R_z(pi)}.
     */
    public static Quaternionf inverseRootRotationInModelSpace(RootTransform rt) {
        Quaternionf q = rootRotationQuaternion(rt);
        // q^-1 = (-x, -y, -z, w); conjugating by R_z(pi) negates x and y -> (+x, +y, -z, w).
        return new Quaternionf(q.x, q.y, -q.z, q.w);
    }

    /**
     * Applies {@code M_post^-1 * M_rootRotScale^-1 * M_post} inside {@code ItemInHandLayer}'s
     * model space so detached {@code space="root"} weapons follow {@code root.pos} ONLY and stay
     * upright &amp; unscaled even mid-somersault (matching Web Studio {@code viewer3d.js} 1:1).
     */
    public static Matrix4f applyInverseRootRotationScaleInModelSpace(
            Matrix4f mat, RootTransform rt, float avatarScale) {
        if (mat == null || rt == null) {
            return mat;
        }
        boolean hasRot = hasRootRotation(rt);
        boolean hasScale = hasRootScale(rt);
        if (!hasRot && !hasScale) {
            return mat;
        }
        float pivotModelY = modelSpaceRootPivotY(avatarScale);
        mat.translate(0.0f, pivotModelY, 0.0f);
        if (hasScale) {
            mat.scale(
                    safeInverseScale(rt.sx()),
                    safeInverseScale(rt.sy()),
                    safeInverseScale(rt.sz()));
        }
        if (hasRot) {
            mat.rotate(inverseRootRotationInModelSpace(rt));
        }
        mat.translate(0.0f, -pivotModelY, 0.0f);
        return mat;
    }

    /** Returns true when a {@code weapon} or {@code leftWeapon} bone carries any V2 animation. */
    public static boolean isWeaponBoneActive(BonePose pose) {
        if (pose == null) {
            return false;
        }
        if (MotionTimeline.SPACE_ROOT.equals(pose.space())) {
            return true;
        }
        return isNonZeroVec(pose.pos())
                || isNonZeroVec(pose.rot())
                || Math.abs(pose.scale().x() - 1.0f) > EPS
                || Math.abs(pose.scale().y() - 1.0f) > EPS
                || Math.abs(pose.scale().z() - 1.0f) > EPS;
    }

    /** Returns true when a {@link WeaponTransform} has any non-identity translation/rot/scale. */
    public static boolean isWeaponTransformActive(WeaponTransform wt) {
        if (wt == null) {
            return false;
        }
        return wt.rootSpace()
                || Math.abs(wt.tx()) > EPS
                || Math.abs(wt.ty()) > EPS
                || Math.abs(wt.tz()) > EPS
                || Math.abs(wt.rxDeg()) > EPS
                || Math.abs(wt.ryDeg()) > EPS
                || Math.abs(wt.rzDeg()) > EPS
                || Math.abs(wt.sx() - 1.0f) > EPS
                || Math.abs(wt.sy() - 1.0f) > EPS
                || Math.abs(wt.sz() - 1.0f) > EPS;
    }

    /** Returns true when a {@link ModelPartDelta} has any non-zero translation or rotation. */
    public static boolean isNonZeroDelta(ModelPartDelta delta) {
        if (delta == null) {
            return false;
        }
        return Math.abs(delta.dx()) > EPS
                || Math.abs(delta.dy()) > EPS
                || Math.abs(delta.dz()) > EPS
                || Math.abs(delta.rxRad()) > EPS
                || Math.abs(delta.ryRad()) > EPS
                || Math.abs(delta.rzRad()) > EPS;
    }

    /** Conservative 1st-person weapon smear scale clamp to guarantee zero near-plane clipping. */
    public static float clampFirstPersonWeaponScale(float scale) {
        if (!Float.isFinite(scale)) {
            return 1.0f;
        }
        return Math.max(MIN_FP_WEAPON_SCALE, Math.min(MAX_FP_WEAPON_SCALE, scale));
    }

    private static PartTransform solveTorsoChild(
            PartTransform vanilla,
            Vector3f initPos,
            Vector3f hipBase,
            Vector3f hipBlended,
            Quaternionf qBodyVanilla,
            Quaternionf qBodyBlended,
            float localDx,
            float localDy,
            float localDz,
            Quaternionf qSolved,
            float w) {
        float inv = 1.0f - w;
        Vector3f baseFromHip =
                new Vector3f(initPos.x - hipBase.x, initPos.y - hipBase.y, initPos.z - hipBase.z);
        Vector3f vanillaExpected = qBodyVanilla.transform(new Vector3f(baseFromHip)).add(hipBase);
        float resX = vanilla.x() - vanillaExpected.x;
        float resY = vanilla.y() - vanillaExpected.y;
        float resZ = vanilla.z() - vanillaExpected.z;

        Vector3f blendedLocalFromHip =
                new Vector3f(
                        baseFromHip.x + localDx * w,
                        baseFromHip.y + localDy * w,
                        baseFromHip.z + localDz * w);
        Vector3f rotated = qBodyBlended.transform(blendedLocalFromHip);
        float px = hipBlended.x + rotated.x + resX * inv;
        float py = hipBlended.y + rotated.y + resY * inv;
        float pz = hipBlended.z + rotated.z + resZ * inv;

        Vector3f euler = quaternionToModelPartZyx(qSolved);
        return new PartTransform(px, py, pz, euler.x, euler.y, euler.z);
    }

    private static PartTransform solveIndependentPart(
            PartTransform vanilla,
            Vector3f initPos,
            ModelPartDelta fullDelta,
            boolean mirrorX,
            float w) {
        if (w <= 0.0f) {
            return vanilla;
        }
        float inv = 1.0f - w;
        float mirrorSign = mirrorX ? -1.0f : 1.0f;
        float tx = initPos.x + fullDelta.dx() * mirrorSign;
        float ty = initPos.y + fullDelta.dy();
        float tz = initPos.z + fullDelta.dz();
        float px = vanilla.x() * inv + tx * w;
        float py = vanilla.y() * inv + ty * w;
        float pz = vanilla.z() * inv + tz * w;
        Quaternionf qTarget = toModelPartQuaternion(fullDelta, mirrorX);
        Quaternionf qSolved = slerp(fromModelPartZyx(vanilla), qTarget, w);
        Vector3f euler = quaternionToModelPartZyx(qSolved);
        return new PartTransform(px, py, pz, euler.x, euler.y, euler.z);
    }

    private static Quaternionf slerp(Quaternionf a, Quaternionf b, float t) {
        if (t <= 0.0f) {
            return new Quaternionf(a);
        }
        if (t >= 1.0f) {
            return new Quaternionf(b);
        }
        return new Quaternionf(a).slerp(b, t);
    }

    private static boolean isNonZeroVec(Vec3f v) {
        if (v == null) {
            return false;
        }
        return Math.abs(v.x()) + Math.abs(v.y()) + Math.abs(v.z()) > 1.0e-5f;
    }

    private static float clamp01(float v) {
        if (!Float.isFinite(v)) {
            return 0.0f;
        }
        return Math.max(0.0f, Math.min(1.0f, v));
    }
}
