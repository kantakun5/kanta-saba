package dev.fugu.companion.fabric.client.mixin;

import dev.fugu.companion.fabric.client.PetPettingInputController;
import net.minecraft.client.Minecraft;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/** Dedicated zero-conflict B-201 mixin intercepting bare-hand non-Shift right-click on pets for short-vs-hold petting. */
@Mixin(Minecraft.class)
public abstract class PetPettingInputMixin {
    @Inject(method = "startUseItem()V", at = @At("HEAD"), cancellable = true)
    private void fugu$capturePetRightClick(CallbackInfo ci) {
        if (PetPettingInputController.get().onStartUseItem((Minecraft) (Object) this)) {
            ci.cancel();
        }
    }
}
