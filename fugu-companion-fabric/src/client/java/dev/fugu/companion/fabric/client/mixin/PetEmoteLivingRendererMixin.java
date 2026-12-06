package dev.fugu.companion.fabric.client.mixin;

import com.mojang.blaze3d.vertex.PoseStack;
import com.mojang.math.Axis;
import dev.fugu.companion.client.pet.PetEmoteMotionMath.PetPose;
import dev.fugu.companion.client.pet.PetEmoteState;
import dev.fugu.companion.client.pet.PetEmoteState.ActiveEmoteSample;
import dev.fugu.companion.fabric.client.PetEmoteRuntime;
import dev.fugu.companion.fabric.client.PetEmoteRuntime.PetRenderData;
import net.minecraft.client.CameraType;
import net.minecraft.client.Minecraft;
import net.minecraft.client.model.EntityModel;
import net.minecraft.client.renderer.entity.LivingEntityRenderer;
import net.minecraft.client.renderer.entity.state.LivingEntityRenderState;
import net.minecraft.world.entity.LivingEntity;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * Dedicated zero-conflict B-201 mixin applying 144 FPS body roll, spin, bounce, figure-8 swim, and
 * squash/stretch across all 7 pet species during petting / washi-washi / climax.
 */
@Mixin(LivingEntityRenderer.class)
public abstract class PetEmoteLivingRendererMixin<
        T extends LivingEntity,
        S extends LivingEntityRenderState,
        M extends EntityModel<? super S>> {

    @Inject(
            method =
                    "extractRenderState(Lnet/minecraft/world/entity/LivingEntity;Lnet/minecraft/client/renderer/entity/state/LivingEntityRenderState;F)V",
            at = @At("TAIL"))
    private void fugu$extractPetEmoteData(T entity, S state, float partialTick, CallbackInfo ci) {
        if (entity == null || !entity.isAlive()) {
            state.setData(PetEmoteRuntime.PET_DATA_KEY, null);
            return;
        }
        PetRenderData data = PetEmoteRuntime.samplePetData(entity.getUUID());
        state.setData(PetEmoteRuntime.PET_DATA_KEY, data);
        if (data != null) {
            Minecraft mc = Minecraft.getInstance();
            if (mc != null
                    && mc.player != null
                    && mc.options != null
                    && mc.options.getCameraType() == CameraType.FIRST_PERSON) {
                ActiveEmoteSample sample = PetEmoteState.get().forPet(entity.getUUID().toString());
                if (sample != null
                        && sample.isActive()
                        && mc.player.getUUID().toString().equalsIgnoreCase(sample.playerUuid())) {
                    // Hide oversized close-up nameplate during 1st-person petting for clear framing
                    state.nameTag = null;
                }
            }
        }
    }

    @Inject(
            method =
                    "setupRotations(Lnet/minecraft/client/renderer/entity/state/LivingEntityRenderState;Lcom/mojang/blaze3d/vertex/PoseStack;FF)V",
            at = @At("TAIL"))
    private void fugu$applyPetEmoteTransforms(
            S state, PoseStack poseStack, float bodyRot, float scale, CallbackInfo ci) {
        PetRenderData data = state.getData(PetEmoteRuntime.PET_DATA_KEY);
        if (data == null || data.pose() == null || data.pose().blend() <= 0.001f) {
            return;
        }
        PetPose p = data.pose();
        float b = p.blend();
        float invScale = scale > 0.01f ? 1.0f / scale : 1.0f;
        float pivotY = Math.max(0.18f, state.boundingBoxHeight * 0.5f) * invScale;
        poseStack.translate(
                p.translateX() * b * invScale,
                p.translateY() * b * invScale + pivotY,
                p.translateZ() * b * invScale);
        if (p.yawDeg() != 0f) {
            poseStack.mulPose(Axis.YP.rotationDegrees(p.yawDeg() * b));
        }
        if (p.pitchDeg() != 0f) {
            poseStack.mulPose(Axis.XP.rotationDegrees(p.pitchDeg() * b));
        }
        if (p.rollDeg() != 0f) {
            poseStack.mulPose(Axis.ZP.rotationDegrees(p.rollDeg() * b));
        }
        float sx = 1f + (p.scaleX() - 1f) * b;
        float sy = 1f + (p.scaleY() - 1f) * b;
        float sz = 1f + (p.scaleZ() - 1f) * b;
        if (sx != 1f || sy != 1f || sz != 1f) {
            poseStack.scale(sx, sy, sz);
        }
        poseStack.translate(0f, -pivotY, 0f);
    }
}
