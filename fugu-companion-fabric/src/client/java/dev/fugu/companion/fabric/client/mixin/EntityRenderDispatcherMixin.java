package dev.fugu.companion.fabric.client.mixin;

import dev.fugu.companion.client.boss.BossRenderClientState;
import dev.fugu.companion.client.pet.PetBackAccessoryState;
import net.minecraft.client.renderer.culling.Frustum;
import net.minecraft.client.renderer.entity.EntityRenderDispatcher;
import net.minecraft.world.entity.Avatar;
import net.minecraft.world.entity.Entity;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/**
 * Suppresses server-side fallback pet/display world entities when the Companion client renders the
 * body-locked 3D back accessory directly on the wearer's avatar.
 */
@Mixin(EntityRenderDispatcher.class)
public abstract class EntityRenderDispatcherMixin {
    @Inject(
            method =
                    "shouldRender(Lnet/minecraft/world/entity/Entity;Lnet/minecraft/client/renderer/culling/Frustum;DDD)Z",
            at = @At("HEAD"),
            cancellable = true)
    private <E extends Entity> void fugu$suppressFallbackBackPet(
            E entity,
            Frustum frustum,
            double camX,
            double camY,
            double camZ,
            CallbackInfoReturnable<Boolean> cir) {
        if (entity != null
                && !(entity instanceof Avatar)
                && (PetBackAccessoryState.get().shouldSuppressWorldEntity(entity.getUUID())
                        || BossRenderClientState.get().shouldSuppressWorldEntity(entity.getUUID()))) {
            cir.setReturnValue(false);
        }
    }
}
