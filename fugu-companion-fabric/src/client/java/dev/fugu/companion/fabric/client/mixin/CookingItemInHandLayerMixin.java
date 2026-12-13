package dev.fugu.companion.fabric.client.mixin;

import com.mojang.blaze3d.vertex.PoseStack;
import dev.fugu.companion.client.cooking.DishVoxelMeshBuilder.DishMesh;
import dev.fugu.companion.fabric.client.cooking.CookingVisualGpuCache;
import dev.fugu.companion.fabric.client.cooking.DishWorldMeshRenderer;
import net.minecraft.client.renderer.SubmitNodeCollector;
import net.minecraft.client.renderer.entity.layers.ItemInHandLayer;
import net.minecraft.client.renderer.entity.state.ArmedEntityRenderState;
import net.minecraft.client.renderer.item.ItemStackRenderState;
import net.minecraft.world.entity.HumanoidArm;
import net.minecraft.world.item.ItemStack;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * Third-person held dish: intercepts the {@code ItemStackRenderState.submit} call inside {@code
 * submitArmWithItem} (after the vanilla arm transform + use-item animation have been applied to
 * the pose). When the dish mesh is submitted the pose is popped once to balance vanilla's own
 * {@code pushPose} (its matching pop after the submit is skipped by cancelling) and the rest of
 * the method is cancelled. Non-dish items return immediately, zero-conflict with the existing
 * combat-motion {@code ItemInHandLayerMixin}.
 */
@Mixin(ItemInHandLayer.class)
public abstract class CookingItemInHandLayerMixin<S extends ArmedEntityRenderState> {
    @Inject(
            method =
                    "submitArmWithItem(Lnet/minecraft/client/renderer/entity/state/ArmedEntityRenderState;Lnet/minecraft/client/renderer/item/ItemStackRenderState;Lnet/minecraft/world/item/ItemStack;Lnet/minecraft/world/entity/HumanoidArm;Lcom/mojang/blaze3d/vertex/PoseStack;Lnet/minecraft/client/renderer/SubmitNodeCollector;I)V",
            at =
                    @At(
                            value = "INVOKE",
                            target =
                                    "Lnet/minecraft/client/renderer/item/ItemStackRenderState;submit(Lcom/mojang/blaze3d/vertex/PoseStack;Lnet/minecraft/client/renderer/SubmitNodeCollector;III)V"),
            cancellable = true)
    private void fugu$cookingSubmitArmWithItem(
            S state,
            ItemStackRenderState itemRenderState,
            ItemStack itemStack,
            HumanoidArm arm,
            PoseStack poseStack,
            SubmitNodeCollector collector,
            int light,
            CallbackInfo ci) {
        try {
            String key = CookingVisualGpuCache.resolveVisualKey(itemStack);
            if (key == null) {
                return;
            }
            DishMesh mesh = CookingVisualGpuCache.get().resolve3dMesh(key);
            if (mesh != null
                    && !mesh.isEmpty()
                    && DishWorldMeshRenderer.submitThirdPersonInHand(
                            mesh, arm, poseStack, collector, light)) {
                poseStack.popPose();
                ci.cancel();
            }
        } catch (Throwable ignored) {
            // fall through to vanilla
        }
    }
}
