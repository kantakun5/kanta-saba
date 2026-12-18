package dev.fugu.companion.fabric.client.mixin;

import dev.fugu.companion.client.boss.AshvaldAtmosphereMath;
import dev.fugu.companion.client.boss.AshvaldAtmosphereMath.AtmosphereSnapshot;
import dev.fugu.companion.fabric.client.boss.AshvaldAtmosphereClient;
import net.minecraft.client.Camera;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.client.renderer.SkyRenderer;
import net.minecraft.client.renderer.state.level.SkyRenderState;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * Darkens the vanilla sky toward the Ashvald ash sky while the boss fight is
 * active. {@code rainBrightness} is intentionally left untouched: its direction
 * was not verified, and darkening {@code skyColor} /
 * {@code sunriseAndSunsetColor} plus the dark disc is sufficient and safe in
 * every weather state.
 */
@Mixin(SkyRenderer.class)
public abstract class SkyRendererMixin {
    @Inject(
            method =
                    "extractRenderState(Lnet/minecraft/client/multiplayer/ClientLevel;"
                            + "FLnet/minecraft/client/Camera;"
                            + "Lnet/minecraft/client/renderer/state/level/SkyRenderState;)V",
            at = @At("TAIL"))
    private void fugu$applyAshvaldSky(
            ClientLevel level,
            float partialTick,
            Camera camera,
            SkyRenderState state,
            CallbackInfo ci) {
        try {
            if (state == null) {
                return;
            }
            AtmosphereSnapshot snap = AshvaldAtmosphereClient.currentSnapshot();
            if (snap == null || snap.blend() <= AshvaldAtmosphereMath.ACTIVE_BLEND_EPSILON) {
                return;
            }
            float t = snap.blend();
            state.skyColor = AshvaldAtmosphereMath.blendColorRgb(state.skyColor, snap.skyRgb(), t);
            state.sunriseAndSunsetColor =
                    AshvaldAtmosphereMath.blendSunriseArgb(
                            state.sunriseAndSunsetColor, snap.horizonArgb(), t);
            state.shouldRenderDarkDisc = true;
        } catch (Throwable t) {
            AshvaldAtmosphereClient.logFailureOnce("sky", t);
        }
    }
}
