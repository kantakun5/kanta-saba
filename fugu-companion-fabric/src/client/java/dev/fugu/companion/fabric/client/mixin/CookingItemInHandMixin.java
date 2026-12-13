package dev.fugu.companion.fabric.client.mixin;

import com.mojang.blaze3d.vertex.PoseStack;
import dev.fugu.companion.client.cooking.DishVoxelMeshBuilder.DishMesh;
import dev.fugu.companion.fabric.client.cooking.CookingVisualGpuCache;
import dev.fugu.companion.fabric.client.cooking.DishWorldMeshRenderer;
import net.minecraft.client.renderer.ItemInHandRenderer;
import net.minecraft.client.renderer.SubmitNodeCollector;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.item.ItemDisplayContext;
import net.minecraft.world.item.ItemStack;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * First-person held dish: replaces the vanilla item submit with the baked 3D mesh when the
 * visual data has arrived. The caller has already applied the hand pose, so the renderer only
 * seats the plate in hand space.
 */
@Mixin(ItemInHandRenderer.class)
public abstract class CookingItemInHandMixin {
    @Inject(
            method =
                    "renderItem(Lnet/minecraft/world/entity/LivingEntity;Lnet/minecraft/world/item/ItemStack;Lnet/minecraft/world/item/ItemDisplayContext;Lcom/mojang/blaze3d/vertex/PoseStack;Lnet/minecraft/client/renderer/SubmitNodeCollector;I)V",
            at = @At("HEAD"),
            cancellable = true)
    private void fugu$cookingRenderItem(
            LivingEntity entity,
            ItemStack stack,
            ItemDisplayContext context,
            PoseStack poseStack,
            SubmitNodeCollector collector,
            int light,
            CallbackInfo ci) {
        try {
            String key = CookingVisualGpuCache.resolveVisualKey(stack);
            if (key == null) {
                return;
            }
            DishMesh mesh = CookingVisualGpuCache.get().resolve3dMesh(key);
            if (mesh != null
                    && !mesh.isEmpty()
                    && DishWorldMeshRenderer.submitFirstPersonInHand(
                            mesh, context, poseStack, collector, light)) {
                ci.cancel();
            }
        } catch (Throwable ignored) {
            // fall through to vanilla
        }
    }
}
