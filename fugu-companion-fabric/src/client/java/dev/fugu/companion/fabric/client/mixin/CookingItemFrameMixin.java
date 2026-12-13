package dev.fugu.companion.fabric.client.mixin;

import com.mojang.blaze3d.vertex.PoseStack;
import dev.fugu.companion.client.cooking.DishVoxelMeshBuilder.DishMesh;
import dev.fugu.companion.fabric.client.cooking.CookingVisualGpuCache;
import dev.fugu.companion.fabric.client.cooking.DishWorldMeshRenderer;
import net.minecraft.client.renderer.SubmitNodeCollector;
import net.minecraft.client.renderer.entity.ItemFrameRenderer;
import net.minecraft.client.renderer.entity.state.ItemFrameRenderState;
import net.minecraft.client.renderer.state.level.CameraRenderState;
import net.minecraft.util.LightCoordsUtil;
import net.minecraft.world.entity.decoration.ItemFrame;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * Item frames: the wooden frame model keeps rendering as-is; only the framed item's submit is
 * swapped for the baked 3D dish mesh. Intercepts the {@code ItemStackRenderState.submit} call
 * (frame facing + mount offset already applied to the pose); on submit the pose is popped once
 * to balance vanilla's outer {@code pushPose} before cancelling the remainder.
 */
@Mixin(ItemFrameRenderer.class)
public abstract class CookingItemFrameMixin {
    @Inject(
            method =
                    "extractRenderState(Lnet/minecraft/world/entity/decoration/ItemFrame;Lnet/minecraft/client/renderer/entity/state/ItemFrameRenderState;F)V",
            at = @At("TAIL"))
    private void fugu$cookingExtract(
            ItemFrame entity, ItemFrameRenderState state, float partialTick, CallbackInfo ci) {
        try {
            String key = CookingVisualGpuCache.resolveVisualKey(entity.getItem());
            state.setData(DishWorldMeshRenderer.VISUAL_KEY_DATA, key == null ? "" : key);
        } catch (Throwable ignored) {
            // keep vanilla rendering
        }
    }

    @Inject(
            method =
                    "submit(Lnet/minecraft/client/renderer/entity/state/ItemFrameRenderState;Lcom/mojang/blaze3d/vertex/PoseStack;Lnet/minecraft/client/renderer/SubmitNodeCollector;Lnet/minecraft/client/renderer/state/level/CameraRenderState;)V",
            at =
                    @At(
                            value = "INVOKE",
                            target =
                                    "Lnet/minecraft/client/renderer/item/ItemStackRenderState;submit(Lcom/mojang/blaze3d/vertex/PoseStack;Lnet/minecraft/client/renderer/SubmitNodeCollector;III)V"),
            cancellable = true)
    private void fugu$cookingSubmit(
            ItemFrameRenderState state,
            PoseStack poseStack,
            SubmitNodeCollector collector,
            CameraRenderState camera,
            CallbackInfo ci) {
        try {
            String key = state.getData(DishWorldMeshRenderer.VISUAL_KEY_DATA);
            if (key == null || key.isEmpty()) {
                return;
            }
            DishMesh mesh = CookingVisualGpuCache.get().resolve3dMesh(key);
            // Glow frames render full-bright (LightTexture.FULL_BRIGHT equivalent in 26.2:
            // LightCoordsUtil.FULL_BRIGHT), matching vanilla's getLightCoords behaviour.
            int light = state.isGlowFrame ? LightCoordsUtil.FULL_BRIGHT : state.lightCoords;
            if (mesh != null
                    && !mesh.isEmpty()
                    && DishWorldMeshRenderer.submitItemFrame(mesh, state, poseStack, collector, light)) {
                poseStack.popPose();
                ci.cancel();
            }
        } catch (Throwable ignored) {
            // fall through to vanilla
        }
    }
}
