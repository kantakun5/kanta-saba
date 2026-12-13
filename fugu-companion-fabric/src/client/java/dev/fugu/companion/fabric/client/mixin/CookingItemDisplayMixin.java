package dev.fugu.companion.fabric.client.mixin;

import com.mojang.blaze3d.vertex.PoseStack;
import dev.fugu.companion.client.cooking.DishVoxelMeshBuilder.DishMesh;
import dev.fugu.companion.fabric.client.cooking.CookingVisualGpuCache;
import dev.fugu.companion.fabric.client.cooking.DishWorldMeshRenderer;
import net.minecraft.client.renderer.SubmitNodeCollector;
import net.minecraft.client.renderer.entity.DisplayRenderer;
import net.minecraft.client.renderer.entity.state.ItemDisplayEntityRenderState;
import net.minecraft.world.entity.Display;
import net.minecraft.world.item.ItemStack;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * ItemDisplay entities (platters / feast displays): stamps the dish visual key onto the render
 * state from the display's item sub-state at extract time and swaps {@code submitInner} for the
 * baked 3D mesh when cached. HEAD-cancel means vanilla's Y-180 facing correction inside {@code
 * submitInner} is replicated by {@link DishWorldMeshRenderer#submitDisplay}.
 */
@Mixin(DisplayRenderer.ItemDisplayRenderer.class)
public abstract class CookingItemDisplayMixin {
    @Inject(
            method =
                    "extractRenderState(Lnet/minecraft/world/entity/Display$ItemDisplay;Lnet/minecraft/client/renderer/entity/state/ItemDisplayEntityRenderState;F)V",
            at = @At("TAIL"))
    private void fugu$cookingExtract(
            Display.ItemDisplay entity,
            ItemDisplayEntityRenderState state,
            float partialTick,
            CallbackInfo ci) {
        try {
            ItemStack stack =
                    entity.itemRenderState() != null
                            ? entity.itemRenderState().itemStack()
                            : ItemStack.EMPTY;
            String key = CookingVisualGpuCache.resolveVisualKey(stack);
            state.setData(DishWorldMeshRenderer.VISUAL_KEY_DATA, key == null ? "" : key);
        } catch (Throwable ignored) {
            // keep vanilla rendering
        }
    }

    @Inject(
            method =
                    "submitInner(Lnet/minecraft/client/renderer/entity/state/ItemDisplayEntityRenderState;Lcom/mojang/blaze3d/vertex/PoseStack;Lnet/minecraft/client/renderer/SubmitNodeCollector;IF)V",
            at = @At("HEAD"),
            cancellable = true)
    private void fugu$cookingSubmitInner(
            ItemDisplayEntityRenderState state,
            PoseStack poseStack,
            SubmitNodeCollector collector,
            int light,
            float partialTick,
            CallbackInfo ci) {
        try {
            String key = state.getData(DishWorldMeshRenderer.VISUAL_KEY_DATA);
            if (key == null || key.isEmpty()) {
                return;
            }
            DishMesh mesh = CookingVisualGpuCache.get().resolve3dMesh(key);
            if (mesh != null
                    && !mesh.isEmpty()
                    && DishWorldMeshRenderer.submitDisplay(mesh, state, poseStack, collector, light)) {
                ci.cancel();
            }
        } catch (Throwable ignored) {
            // fall through to vanilla
        }
    }
}
