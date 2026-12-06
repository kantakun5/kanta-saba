package dev.fugu.companion.fabric.client.mixin;

import dev.fugu.companion.client.forge.ForgeTugAnimator.HammerPose;
import dev.fugu.companion.fabric.client.CombatMotionRuntime;
import dev.fugu.companion.fabric.client.forge.ForgeHammerLayer;
import dev.fugu.companion.fabric.client.forge.ForgeWorldMotionRuntime;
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

/**
 * Independent mixin for Enchant Forge 3D anvil hammering (isolated from {@code AvatarRendererMixin}
 * so parallel combat-motion lanes never conflict).
 */
@Mixin(AvatarRenderer.class)
public abstract class ForgeAvatarRendererMixin<AvatarlikeEntity extends Avatar & ClientAvatarEntity>
        extends LivingEntityRenderer<AvatarlikeEntity, AvatarRenderState, PlayerModel> {
    protected ForgeAvatarRendererMixin(
            EntityRendererProvider.Context context, PlayerModel model, float shadowRadius) {
        super(context, model, shadowRadius);
    }

    @Inject(method = "<init>", at = @At("TAIL"))
    private void fugu$addForgeHammerLayer(
            EntityRendererProvider.Context context, boolean slim, CallbackInfo ci) {
        this.addLayer(new ForgeHammerLayer(this));
    }

    @Inject(
            method =
                    "extractRenderState(Lnet/minecraft/world/entity/Avatar;Lnet/minecraft/client/renderer/entity/state/AvatarRenderState;F)V",
            at = @At("TAIL"))
    private void fugu$extractForgeHammerPose(
            Avatar entity, AvatarRenderState state, float partialTick, CallbackInfo ci) {
        if (state == null) {
            return;
        }
        if (entity == null || !CombatMotionRuntime.isNormalStandingPose(state)) {
            state.setData(ForgeWorldMotionRuntime.RENDER_POSE_KEY, null);
            return;
        }
        HammerPose pose = ForgeWorldMotionRuntime.sampleForActor(entity.getUUID());
        state.setData(ForgeWorldMotionRuntime.RENDER_POSE_KEY, pose);
    }
}
