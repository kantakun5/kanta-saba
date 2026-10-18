package dev.fugu.companion.fabric.client.mixin;

import dev.fugu.companion.fabric.client.FovEffect;
import net.minecraft.client.Camera;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

@Mixin(Camera.class)
public class CameraFovMixin {
    /**
     * After vanilla FOV, including the FOV Effects slider on sprint and water. The potion
     * multiplier is a separate factor and is not scaled by that slider.
     */
    @Inject(method = "calculateFov(F)F", at = @At("RETURN"), cancellable = true)
    private void fugu$scaleFov(float partialTick, CallbackInfoReturnable<Float> cir) {
        cir.setReturnValue(FovEffect.scaleDegrees(cir.getReturnValueF(), partialTick));
    }
}
