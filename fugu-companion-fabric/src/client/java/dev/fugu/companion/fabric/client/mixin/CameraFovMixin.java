package dev.fugu.companion.fabric.client.mixin;

import dev.fugu.companion.fabric.client.FovEffect;
import net.minecraft.client.Camera;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

@Mixin(Camera.class)
public class CameraFovMixin {
    @Inject(method = "calculateFov(F)F", at = @At("RETURN"), cancellable = true)
    private void fugu$scaleFov(float partialTick, CallbackInfoReturnable<Float> cir) {
        cir.setReturnValue(FovEffect.scaleDegrees(cir.getReturnValueF(), partialTick));
    }
}
