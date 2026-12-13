package dev.fugu.companion.fabric.client.mixin;

import com.mojang.blaze3d.vertex.PoseStack;
import dev.fugu.companion.client.cooking.DishVoxelMeshBuilder.DishMesh;
import dev.fugu.companion.fabric.client.cooking.CookingVisualGpuCache;
import dev.fugu.companion.fabric.client.cooking.DishWorldMeshRenderer;
import net.minecraft.client.renderer.SubmitNodeCollector;
import net.minecraft.client.renderer.entity.ItemEntityRenderer;
import net.minecraft.client.renderer.entity.state.ItemClusterRenderState;
import net.minecraft.client.renderer.entity.state.ItemEntityRenderState;
import net.minecraft.util.RandomSource;
import net.minecraft.world.entity.item.ItemEntity;
import net.minecraft.world.phys.AABB;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.Redirect;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * Dropped dish items: stamps the dish visual key onto the render state at extract time and
 * swaps only the item-model draw inside {@code ItemEntityRenderer.submit} (the {@code
 * submitMultipleFromCount} call) for the baked 3D mesh when cached. The surrounding vanilla
 * submit keeps running, so its trailing {@code super.submit} name-tag pass is preserved and
 * the pose stack stays balanced; uncached dishes fall through to the untouched vanilla call.
 */
@Mixin(ItemEntityRenderer.class)
public abstract class CookingItemEntityMixin {
    @Inject(
            method =
                    "extractRenderState(Lnet/minecraft/world/entity/item/ItemEntity;Lnet/minecraft/client/renderer/entity/state/ItemEntityRenderState;F)V",
            at = @At("TAIL"))
    private void fugu$cookingExtract(
            ItemEntity entity, ItemEntityRenderState state, float partialTick, CallbackInfo ci) {
        try {
            String key = CookingVisualGpuCache.resolveVisualKey(entity.getItem());
            state.setData(DishWorldMeshRenderer.VISUAL_KEY_DATA, key == null ? "" : key);
        } catch (Throwable ignored) {
            // keep vanilla rendering
        }
    }

    @Redirect(
            method =
                    "submit(Lnet/minecraft/client/renderer/entity/state/ItemEntityRenderState;Lcom/mojang/blaze3d/vertex/PoseStack;Lnet/minecraft/client/renderer/SubmitNodeCollector;Lnet/minecraft/client/renderer/state/level/CameraRenderState;)V",
            at =
                    @At(
                            value = "INVOKE",
                            target =
                                    "Lnet/minecraft/client/renderer/entity/ItemEntityRenderer;submitMultipleFromCount(Lcom/mojang/blaze3d/vertex/PoseStack;Lnet/minecraft/client/renderer/SubmitNodeCollector;ILnet/minecraft/client/renderer/entity/state/ItemClusterRenderState;Lnet/minecraft/util/RandomSource;Lnet/minecraft/world/phys/AABB;)V"))
    private static void fugu$cookingRedirectSubmitMultiple(
            PoseStack poseStack,
            SubmitNodeCollector collector,
            int light,
            ItemClusterRenderState cluster,
            RandomSource random,
            AABB bounds) {
        try {
            String key = cluster == null ? null : cluster.getData(DishWorldMeshRenderer.VISUAL_KEY_DATA);
            if (key != null && !key.isEmpty()) {
                DishMesh mesh = CookingVisualGpuCache.get().resolve3dMesh(key);
                if (mesh != null
                        && !mesh.isEmpty()
                        && DishWorldMeshRenderer.submitDroppedAtCurrentPose(
                                mesh,
                                poseStack,
                                collector,
                                light,
                                bounds == null ? 0f : (float) bounds.minY)) {
                    return;
                }
            }
        } catch (Throwable ignored) {
            // fall through to vanilla below
        }
        ItemEntityRenderer.submitMultipleFromCount(poseStack, collector, light, cluster, random, bounds);
    }
}
