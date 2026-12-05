package dev.fugu.companion.fabric.client.mixin;

import com.mojang.blaze3d.vertex.PoseStack;
import dev.fugu.companion.client.combat.motion.MotionTimelineEvaluator.BonePose;
import dev.fugu.companion.client.combat.motion.MotionTimelineEvaluator.EvaluatedFrame;
import dev.fugu.companion.client.combat.motion.RigPoseMapper;
import dev.fugu.companion.client.combat.motion.RigPoseMapper.ModelPartDelta;
import dev.fugu.companion.fabric.client.CombatMotionRuntime;
import dev.fugu.companion.fabric.client.CombatMotionRuntime.ActorRenderPose;
import net.minecraft.client.model.HumanoidModel;
import net.minecraft.client.model.geom.ModelPart;
import net.minecraft.client.model.player.PlayerModel;
import net.minecraft.client.renderer.entity.state.AvatarRenderState;
import net.minecraft.world.entity.HumanoidArm;
import org.joml.Quaternionf;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(PlayerModel.class)
public abstract class PlayerModelMixin extends HumanoidModel<AvatarRenderState> {
    protected PlayerModelMixin(ModelPart root) {
        super(root);
    }

    @Inject(
            method = "setupAnim(Lnet/minecraft/client/renderer/entity/state/AvatarRenderState;)V",
            at = @At("TAIL"))
    private void fugu$applySkeletalMotion(AvatarRenderState state, CallbackInfo ci) {
        if (!CombatMotionRuntime.isNormalStandingPose(state)) {
            return;
        }
        ActorRenderPose pose = state.getData(CombatMotionRuntime.RENDER_POSE_KEY);
        if (pose == null || pose.frame() == null || pose.blendWeight() <= 0f) {
            return;
        }
        EvaluatedFrame frame = pose.frame();
        float w = pose.blendWeight();
        boolean leftHanded = state.mainArm == HumanoidArm.LEFT;
        fugu$applyBone(this.head, frame.bone("head"), w, true, false);
        fugu$applyBone(this.body, frame.bone("body"), w, false, false);
        ModelPart mainArmPart = leftHanded ? this.leftArm : this.rightArm;
        ModelPart offArmPart = leftHanded ? this.rightArm : this.leftArm;
        fugu$applyBone(mainArmPart, frame.bone("rightArm"), w, true, leftHanded);
        fugu$applyBone(offArmPart, frame.bone("leftArm"), w, true, leftHanded);
        fugu$applyBone(this.rightLeg, frame.bone("rightLeg"), w, true, false);
        fugu$applyBone(this.leftLeg, frame.bone("leftLeg"), w, true, false);
        CombatMotionRuntime.get().recordSkeletalApply(mainArmPart.xRot);
    }

    @Inject(
            method =
                    "translateToHand(Lnet/minecraft/client/renderer/entity/state/AvatarRenderState;Lnet/minecraft/world/entity/HumanoidArm;Lcom/mojang/blaze3d/vertex/PoseStack;)V",
            at = @At("TAIL"))
    private void fugu$applyWeaponBone(
            AvatarRenderState state, HumanoidArm arm, PoseStack poseStack, CallbackInfo ci) {
        if (!CombatMotionRuntime.isNormalStandingPose(state)) {
            return;
        }
        HumanoidArm mainArm = state.mainArm != null ? state.mainArm : HumanoidArm.RIGHT;
        if (arm != mainArm) {
            return;
        }
        ActorRenderPose pose = state.getData(CombatMotionRuntime.RENDER_POSE_KEY);
        if (pose == null || pose.frame() == null || pose.blendWeight() <= 0f) {
            return;
        }
        ModelPartDelta wd =
                RigPoseMapper.toModelPartDelta(pose.frame().bone("weapon"), pose.blendWeight());
        float mirrorSign = mainArm == HumanoidArm.LEFT ? -1.0f : 1.0f;
        float dx = wd.dx() * mirrorSign;
        float ry = wd.ryRad() * mirrorSign;
        float rz = wd.rzRad() * mirrorSign;
        if (dx != 0f || wd.dy() != 0f || wd.dz() != 0f) {
            poseStack.translate(dx / 16.0f, wd.dy() / 16.0f, wd.dz() / 16.0f);
        }
        if (wd.rxRad() != 0f || ry != 0f || rz != 0f) {
            poseStack.mulPose(new Quaternionf().rotationYXZ(ry, wd.rxRad(), rz));
        }
    }

    @Unique
    private static void fugu$applyBone(
            ModelPart part,
            BonePose bonePose,
            float blendWeight,
            boolean applyPos,
            boolean mirrorX) {
        ModelPartDelta delta = RigPoseMapper.toModelPartDelta(bonePose, blendWeight);
        float mirrorSign = mirrorX ? -1.0f : 1.0f;
        if (applyPos) {
            part.x += delta.dx() * mirrorSign;
            part.y += delta.dy();
            part.z += delta.dz();
        }
        float inv = 1.0f - blendWeight;
        part.xRot = part.xRot * inv + delta.rxRad();
        part.yRot = part.yRot * inv + delta.ryRad() * mirrorSign;
        part.zRot = part.zRot * inv + delta.rzRad() * mirrorSign;
    }
}
