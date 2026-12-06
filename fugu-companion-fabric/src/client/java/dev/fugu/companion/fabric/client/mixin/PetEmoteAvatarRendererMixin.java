package dev.fugu.companion.fabric.client.mixin;

import com.mojang.blaze3d.vertex.PoseStack;
import dev.fugu.companion.client.pet.PetEmoteMotionMath.PlayerPose;
import dev.fugu.companion.fabric.client.CombatMotionRuntime;
import dev.fugu.companion.fabric.client.PetEmoteRuntime;
import net.minecraft.client.entity.ClientAvatarEntity;
import net.minecraft.client.model.player.PlayerModel;
import net.minecraft.client.renderer.entity.EntityRendererProvider;
import net.minecraft.client.renderer.entity.LivingEntityRenderer;
import net.minecraft.client.renderer.entity.player.AvatarRenderer;
import net.minecraft.client.renderer.entity.state.AvatarRenderState;
import net.minecraft.world.entity.Avatar;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/** Dedicated zero-conflict B-201 mixin extracting 3P player petting/washi-washi poses and crouch offset. */
@Mixin(AvatarRenderer.class)
public abstract class PetEmoteAvatarRendererMixin<AvatarlikeEntity extends Avatar & ClientAvatarEntity>
        extends LivingEntityRenderer<AvatarlikeEntity, AvatarRenderState, PlayerModel> {
    protected PetEmoteAvatarRendererMixin(
            EntityRendererProvider.Context context, PlayerModel model, float shadowRadius) {
        super(context, model, shadowRadius);
    }

    @Inject(
            method =
                    "extractRenderState(Lnet/minecraft/world/entity/Avatar;Lnet/minecraft/client/renderer/entity/state/AvatarRenderState;F)V",
            at = @At("TAIL"))
    private void fugu$extractPetEmotePlayerPose(
            Avatar entity, AvatarRenderState state, float partialTick, CallbackInfo ci) {
        if (entity == null || !CombatMotionRuntime.isNormalStandingPose(state)) {
            state.setData(PetEmoteRuntime.PLAYER_POSE_KEY, null);
            return;
        }
        state.setData(PetEmoteRuntime.PLAYER_POSE_KEY, PetEmoteRuntime.samplePlayerPose(entity.getUUID()));
    }

    @Inject(
            method =
                    "setupRotations(Lnet/minecraft/client/renderer/entity/state/AvatarRenderState;Lcom/mojang/blaze3d/vertex/PoseStack;FF)V",
            at = @At("TAIL"))
    private void fugu$applyPetEmotePlayerCrouch(
            AvatarRenderState state,
            PoseStack poseStack,
            float bodyRot,
            float scale,
            CallbackInfo ci) {
        if (!CombatMotionRuntime.isNormalStandingPose(state)) {
            return;
        }
        if (state.getData(CombatMotionRuntime.RENDER_POSE_KEY) != null) {
            return;
        }
        PlayerPose pose = state.getData(PetEmoteRuntime.PLAYER_POSE_KEY);
        if (pose != null && pose.blend() > 0.001f && pose.bodyTranslateY() != 0f) {
            poseStack.translate(0f, pose.bodyTranslateY(), 0f);
        }
    }
}
