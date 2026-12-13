package dev.fugu.companion.fabric.client.mixin;

import dev.fugu.companion.fabric.client.cooking.CookingVisualGpuCache;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.client.renderer.RenderPipelines;
import net.minecraft.resources.Identifier;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.Level;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * GUI item slots: draws the custom dish 2D icon instead of the vanilla model. Every public
 * {@code item(...)}/{@code fakeItem(...)} overload funnels into the private core {@code
 * item(LivingEntity, Level, ItemStack, int, int, int)} in 26.2, so this single HEAD injection
 * covers all 2D slots. Unresolved visuals request the wire data (debounced) and fall through to
 * vanilla rendering for that frame.
 */
@Mixin(GuiGraphicsExtractor.class)
public abstract class CookingGuiItemMixin {
    @Inject(
            method =
                    "item(Lnet/minecraft/world/entity/LivingEntity;Lnet/minecraft/world/level/Level;Lnet/minecraft/world/item/ItemStack;III)V",
            at = @At("HEAD"),
            cancellable = true)
    private void fugu$cookingGuiItem(
            LivingEntity entity, Level level, ItemStack stack, int x, int y, int seed, CallbackInfo ci) {
        try {
            String key = CookingVisualGpuCache.resolveVisualKey(stack);
            if (key == null) {
                return;
            }
            Identifier tex = CookingVisualGpuCache.get().resolve2dTexture(key);
            if (tex != null) {
                ((GuiGraphicsExtractor) (Object) this)
                        .blit(RenderPipelines.GUI_TEXTURED, tex, x, y, 0f, 0f, 16, 16, 16, 16, 16, 16);
                ci.cancel();
            }
        } catch (Throwable ignored) {
            // never break vanilla slot rendering
        }
    }
}
