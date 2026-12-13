package dev.fugu.companion.fabric.client;

import com.mojang.blaze3d.vertex.PoseStack;
import dev.fugu.companion.client.combat.motion.MotionTimelineEvaluator.EvaluatedFrame;
import dev.fugu.companion.client.combat.motion.RigPoseMapper;
import dev.fugu.companion.client.combat.motion.RigPoseMapper.ModelPartDelta;
import dev.fugu.companion.fabric.client.SplitLimbGeometry.SplitCubePair;
import dev.fugu.companion.fabric.client.mixin.ModelPartAccessor;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.WeakHashMap;
import net.minecraft.client.model.HumanoidModel;
import net.minecraft.client.model.geom.ModelPart;
import net.minecraft.client.model.geom.PartPose;
import net.minecraft.client.model.player.PlayerModel;
import net.minecraft.world.entity.HumanoidArm;
import org.joml.Quaternionf;
import org.joml.Vector3f;

/**
 * Per-{@link HumanoidModel} (skin, sleeve/pants overlays, AND armor/trim/glint models) split-limb
 * rig for elbow/knee UV bending.
 *
 * <p>Uses {@link ModelPart#skipDraw} + freshly constructed child {@link ModelPart}s ({@value
 * #UPPER_CHILD_KEY} and {@value #LOWER_CHILD_KEY}) so both Vanilla and Sodium/Iris render split
 * upper/lower meshes natively without mutating original cubes or using custom shaders. When idle or
 * unbent, {@link #restoreIdle()} detaches the split children and restores exact vanilla rendering
 * with zero per-frame overhead.
 */
public final class SplitLimbRig {
    public static final String UPPER_CHILD_KEY = "fugu_upper_limb";
    public static final String LOWER_CHILD_KEY = "fugu_lower_limb";

    private static final Map<HumanoidModel<?>, SplitLimbRig> CACHE =
            Collections.synchronizedMap(new WeakHashMap<>());

    private final LimbSlot rightArmSlot;
    private final LimbSlot leftArmSlot;
    private final LimbSlot rightLegSlot;
    private final LimbSlot leftLegSlot;
    private boolean anyActive;

    private SplitLimbRig(
            LimbSlot rightArmSlot,
            LimbSlot leftArmSlot,
            LimbSlot rightLegSlot,
            LimbSlot leftLegSlot) {
        this.rightArmSlot = rightArmSlot;
        this.leftArmSlot = leftArmSlot;
        this.rightLegSlot = rightLegSlot;
        this.leftLegSlot = leftLegSlot;
    }

    /** Returns or lazily creates the split-limb rig for any {@link HumanoidModel} or armor model. */
    public static SplitLimbRig getOrCreate(HumanoidModel<?> model) {
        if (model == null) {
            return null;
        }
        synchronized (CACHE) {
            SplitLimbRig existing = CACHE.get(model);
            if (existing != null) {
                return existing;
            }
            SplitLimbRig created = buildForModel(model);
            CACHE.put(model, created);
            return created;
        }
    }

    /** Restores exact vanilla rendering if a rig was previously created for {@code model}. */
    public static void restoreIdleIfPresent(HumanoidModel<?> model) {
        if (model == null) {
            return;
        }
        SplitLimbRig rig;
        synchronized (CACHE) {
            rig = CACHE.get(model);
        }
        if (rig != null) {
            rig.restoreIdle();
        }
    }

    /**
     * Applies the active forearm elbow pivot transform to {@code poseStack} inside
     * {@code PlayerModel.translateToHand} so held items stay glued to bent wrists.
     */
    public static void applyForearmToHand(
            HumanoidModel<?> model, HumanoidArm arm, PoseStack poseStack) {
        if (model == null || arm == null || poseStack == null) {
            return;
        }
        SplitLimbRig rig;
        synchronized (CACHE) {
            rig = CACHE.get(model);
        }
        if (rig == null || !rig.anyActive) {
            return;
        }
        LimbSlot slot = arm == HumanoidArm.LEFT ? rig.leftArmSlot : rig.rightArmSlot;
        if (slot != null) {
            slot.applyLowerToHand(poseStack);
        }
    }

    /**
     * Activates split upper/lower limb bending for every joint with non-zero forearm/shin motion,
     * and cleanly restores any straight limb back to vanilla.
     */
    public void apply(EvaluatedFrame frame, float blendWeight, boolean leftHanded) {
        apply(frame, blendWeight, blendWeight, leftHanded);
    }

    /**
     * Activates split upper/lower limb bending using {@code blendWeight} for forearms and
     * {@code legBlendWeight} for shins, restoring straight/unblended limbs back to vanilla.
     */
    public void apply(
            EvaluatedFrame frame, float blendWeight, float legBlendWeight, boolean leftHanded) {
        float wArm = Float.isFinite(blendWeight) ? Math.max(0.0f, Math.min(1.0f, blendWeight)) : 0.0f;
        float wLeg =
                Float.isFinite(legBlendWeight)
                        ? Math.max(0.0f, Math.min(1.0f, legBlendWeight))
                        : 0.0f;
        if (frame == null || (wArm <= 1.0e-4f && wLeg <= 1.0e-4f)) {
            restoreIdle();
            return;
        }
        ModelPartDelta mainForearm =
                RigPoseMapper.toModelPartDelta(frame.bone("rightForearm"), wArm);
        ModelPartDelta offForearm =
                RigPoseMapper.toModelPartDelta(frame.bone("leftForearm"), wArm);
        ModelPartDelta rightShin =
                RigPoseMapper.toModelPartDelta(frame.bone("rightShin"), wLeg);
        ModelPartDelta leftShin =
                RigPoseMapper.toModelPartDelta(frame.bone("leftShin"), wLeg);

        ModelPartDelta rightArmLower = leftHanded ? offForearm : mainForearm;
        ModelPartDelta leftArmLower = leftHanded ? mainForearm : offForearm;

        boolean active = false;
        active |= applySlot(rightArmSlot, rightArmLower, leftHanded);
        active |= applySlot(leftArmSlot, leftArmLower, leftHanded);
        active |= applySlot(rightLegSlot, rightShin, false);
        active |= applySlot(leftLegSlot, leftShin, false);
        this.anyActive = active;
    }

    /** Restores exact vanilla cubes/children across all 4 limbs (fast O(1) no-op when already idle). */
    public void restoreIdle() {
        if (!this.anyActive) {
            return;
        }
        if (rightArmSlot != null) rightArmSlot.restore();
        if (leftArmSlot != null) leftArmSlot.restore();
        if (rightLegSlot != null) rightLegSlot.restore();
        if (leftLegSlot != null) leftLegSlot.restore();
        this.anyActive = false;
    }

    private static boolean applySlot(LimbSlot slot, ModelPartDelta delta, boolean mirrorX) {
        if (slot == null) {
            return false;
        }
        if (!CombatRigV2Math.isNonZeroDelta(delta)) {
            slot.restore();
            return false;
        }
        slot.activate(delta, mirrorX);
        return true;
    }

    private static SplitLimbRig buildForModel(HumanoidModel<?> model) {
        ModelPart rightSleeve = null;
        ModelPart leftSleeve = null;
        ModelPart rightPants = null;
        ModelPart leftPants = null;
        if (model instanceof PlayerModel pm) {
            rightSleeve = pm.rightSleeve;
            leftSleeve = pm.leftSleeve;
            rightPants = pm.rightPants;
            leftPants = pm.leftPants;
        }
        LimbSlot rightArm = LimbSlot.create(model.rightArm, rightSleeve);
        LimbSlot leftArm = LimbSlot.create(model.leftArm, leftSleeve);
        LimbSlot rightLeg = LimbSlot.create(model.rightLeg, rightPants);
        LimbSlot leftLeg = LimbSlot.create(model.leftLeg, leftPants);
        return new SplitLimbRig(rightArm, leftArm, rightLeg, leftLeg);
    }

    private static final class PartSplit {
        private final ModelPart target;
        private final ModelPart upperPart;
        private final ModelPart lowerPart;
        private final float jointPivotY;
        private boolean active;
        private boolean savedSkipDraw;

        private PartSplit(
                ModelPart target, ModelPart upperPart, ModelPart lowerPart, float jointPivotY) {
            this.target = target;
            this.upperPart = upperPart;
            this.lowerPart = lowerPart;
            this.jointPivotY = jointPivotY;
        }

        private static ModelPartAccessor asAccessor(ModelPart part) {
            return ((Object) part) instanceof ModelPartAccessor acc ? acc : null;
        }

        static PartSplit tryCreate(ModelPart part, Float forcedPivotY) {
            ModelPartAccessor acc = asAccessor(part);
            if (acc == null) {
                return null;
            }
            List<ModelPart.Cube> origCubes = acc.fugu$getCubes();
            if (origCubes == null || origCubes.isEmpty()) {
                return null;
            }
            float pivotY;
            if (forcedPivotY != null) {
                pivotY = forcedPivotY;
            } else {
                ModelPart.Cube first = origCubes.get(0);
                pivotY = (first.minY + first.maxY) * 0.5f;
            }
            List<ModelPart.Cube> upperCubes = new ArrayList<>(origCubes.size());
            List<ModelPart.Cube> lowerCubes = new ArrayList<>(origCubes.size());
            for (ModelPart.Cube cube : origCubes) {
                if (cube == null) {
                    continue;
                }
                SplitCubePair pair = SplitLimbGeometry.splitCubeVertically(cube, pivotY);
                upperCubes.add(pair.upper());
                lowerCubes.add(pair.lower());
            }
            if (upperCubes.isEmpty() || lowerCubes.isEmpty()) {
                return null;
            }
            ModelPart upper = new ModelPart(List.copyOf(upperCubes), Map.of());
            upper.setInitialPose(PartPose.ZERO);
            upper.loadPose(PartPose.ZERO);

            ModelPart lower = new ModelPart(List.copyOf(lowerCubes), Map.of());
            PartPose lowerPose = PartPose.offset(0.0f, pivotY, 0.0f);
            lower.setInitialPose(lowerPose);
            lower.loadPose(lowerPose);
            return new PartSplit(part, upper, lower, pivotY);
        }

        void activate(float dx, float dy, float dz, float rx, float ry, float rz) {
            if (!active) {
                savedSkipDraw = target.skipDraw;
                target.skipDraw = true;
                putSplitChildren(target, upperPart, lowerPart);
                active = true;
            }
            upperPart.visible = true;
            lowerPart.visible = true;
            lowerPart.setPos(dx, jointPivotY + dy, dz);
            lowerPart.setRotation(rx, ry, rz);
        }

        void restore() {
            if (!active) {
                return;
            }
            target.skipDraw = savedSkipDraw;
            ModelPartAccessor acc = asAccessor(target);
            if (acc != null) {
                Map<String, ModelPart> children = acc.fugu$getChildren();
                if (children != null) {
                    children.remove(UPPER_CHILD_KEY);
                    children.remove(LOWER_CHILD_KEY);
                }
            }
            lowerPart.setPos(0.0f, jointPivotY, 0.0f);
            lowerPart.setRotation(0.0f, 0.0f, 0.0f);
            active = false;
        }

        void applyLowerToHand(PoseStack poseStack) {
            if (!active) {
                return;
            }
            lowerPart.translateAndRotate(poseStack);
            // Undo the elbow offset along Y so ItemInHandLayer's -10/16 grip offset lands at the
            // exact bent wrist (6px below the elbow = 10px total from shoulder).
            poseStack.translate(0.0f, -jointPivotY / 16.0f, 0.0f);
        }

        private static void putSplitChildren(
                ModelPart part, ModelPart upper, ModelPart lower) {
            ModelPartAccessor acc = asAccessor(part);
            if (acc == null) {
                return;
            }
            Map<String, ModelPart> map = acc.fugu$getChildren();
            if (map == null) {
                Map<String, ModelPart> fresh = new LinkedHashMap<>();
                fresh.put(UPPER_CHILD_KEY, upper);
                fresh.put(LOWER_CHILD_KEY, lower);
                acc.fugu$setChildren(fresh);
                return;
            }
            try {
                map.put(UPPER_CHILD_KEY, upper);
                map.put(LOWER_CHILD_KEY, lower);
            } catch (UnsupportedOperationException ex) {
                Map<String, ModelPart> mutable = new LinkedHashMap<>(map);
                mutable.put(UPPER_CHILD_KEY, upper);
                mutable.put(LOWER_CHILD_KEY, lower);
                acc.fugu$setChildren(mutable);
            }
        }
    }

    private static final class LimbSlot {
        private final PartSplit base;
        private final PartSplit overlay;

        private LimbSlot(PartSplit base, PartSplit overlay) {
            this.base = base;
            this.overlay = overlay;
        }

        static LimbSlot create(ModelPart basePart, ModelPart overlayPart) {
            PartSplit baseSplit = PartSplit.tryCreate(basePart, null);
            Float sharedPivot = baseSplit != null ? baseSplit.jointPivotY : null;
            PartSplit overlaySplit = PartSplit.tryCreate(overlayPart, sharedPivot);
            if (baseSplit == null && overlaySplit == null) {
                return null;
            }
            return new LimbSlot(baseSplit, overlaySplit);
        }

        void activate(ModelPartDelta delta, boolean mirrorX) {
            float mirrorSign = mirrorX ? -1.0f : 1.0f;
            float dx = delta.dx() * mirrorSign;
            float dy = delta.dy();
            float dz = delta.dz();
            Quaternionf q = CombatRigV2Math.toModelPartQuaternion(delta, mirrorX);
            Vector3f zyx = CombatRigV2Math.quaternionToModelPartZyx(q);
            if (base != null) {
                base.activate(dx, dy, dz, zyx.x, zyx.y, zyx.z);
            }
            if (overlay != null) {
                overlay.activate(dx, dy, dz, zyx.x, zyx.y, zyx.z);
            }
        }

        void restore() {
            if (base != null) {
                base.restore();
            }
            if (overlay != null) {
                overlay.restore();
            }
        }

        void applyLowerToHand(PoseStack poseStack) {
            if (base != null) {
                base.applyLowerToHand(poseStack);
            }
        }
    }
}
