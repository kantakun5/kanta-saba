package dev.fugu.companion.fabric.client.mixin;

import dev.fugu.companion.client.forge.ForgeTugAnimator.HammerPose;
import dev.fugu.companion.fabric.client.CombatMotionRuntime;
import dev.fugu.companion.fabric.client.forge.ForgeWorldMotionRuntime;
import net.minecraft.client.model.HumanoidModel;
import net.minecraft.client.model.geom.ModelPart;
import net.minecraft.client.model.player.PlayerModel;
import net.minecraft.client.renderer.entity.state.AvatarRenderState;
import net.minecraft.world.entity.HumanoidArm;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * Independent mixin applying 60fps 3D anvil hammering pose to {@link PlayerModel} when no combat
 * motion is playing (isolated from {@code PlayerModelMixin} for zero lane conflicts).
 */
@Mixin(PlayerModel.class)
public abstract class ForgePlayerModelMixin extends HumanoidModel<AvatarRenderState> {
    protected ForgePlayerModelMixin(ModelPart root) {
        super(root);
    }

    @Inject(
            method = "setupAnim(Lnet/minecraft/client/renderer/entity/state/AvatarRenderState;)V",
            at = @At("TAIL"))
    private void fugu$applyForgeHammerPose(AvatarRenderState state, CallbackInfo ci) {
        if (state == null || !CombatMotionRuntime.isNormalStandingPose(state)) {
            return;
        }
        // Combat motion always takes priority if both somehow overlap
        if (state.getData(CombatMotionRuntime.RENDER_POSE_KEY) != null) {
            return;
        }
        HammerPose pose = state.getData(ForgeWorldMotionRuntime.RENDER_POSE_KEY);
        if (pose == null || !pose.active() || pose.blendWeight() <= 0.001f) {
            return;
        }
        float w = pose.blendWeight();
        float inv = 1.0f - w;
        boolean leftHanded = state.mainArm == HumanoidArm.LEFT;
        ModelPart mainArm = leftHanded ? this.leftArm : this.rightArm;
        ModelPart offArm = leftHanded ? this.rightArm : this.leftArm;
        float mirror = leftHanded ? -1.0f : 1.0f;

        mainArm.xRot = mainArm.xRot * inv + pose.rightArmXRot() * w;
        mainArm.yRot = mainArm.yRot * inv + (pose.rightArmYRot() * mirror) * w;
        mainArm.zRot = mainArm.zRot * inv + (pose.rightArmZRot() * mirror) * w;

        offArm.xRot = offArm.xRot * inv + pose.leftArmXRot() * w;
        offArm.yRot = offArm.yRot * inv + (pose.leftArmYRot() * mirror) * w;

        this.body.xRot = this.body.xRot * inv + pose.bodyXRot() * w;
        this.head.xRot = this.head.xRot * inv + pose.headXRot() * w;
    }
}
