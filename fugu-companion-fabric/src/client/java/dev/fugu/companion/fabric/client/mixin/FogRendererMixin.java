package dev.fugu.companion.fabric.client.mixin;

import dev.fugu.companion.client.boss.AshvaldAtmosphereMath;
import dev.fugu.companion.client.boss.AshvaldAtmosphereMath.AtmosphereSnapshot;
import dev.fugu.companion.fabric.client.boss.AshvaldAtmosphereClient;
import net.minecraft.client.Camera;
import net.minecraft.client.DeltaTracker;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.client.renderer.fog.FogData;
import net.minecraft.client.renderer.fog.FogRenderer;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/**
 * Pulls fog color and distances toward the Ashvald ash fog while the fight is
 * active. Distances are capped with {@code Math.min(original, target)} before
 * lerping so an already-short vanilla fog (underwater, lava, powder snow) is
 * never pushed farther away.
 */
@Mixin(FogRenderer.class)
public abstract class FogRendererMixin {
    @Inject(
            method =
                    "setupFog(Lnet/minecraft/client/Camera;ILnet/minecraft/client/DeltaTracker;"
                            + "FLnet/minecraft/client/multiplayer/ClientLevel;)"
                            + "Lnet/minecraft/client/renderer/fog/FogData;",
            at = @At("RETURN"))
    private void fugu$applyAshvaldFog(
            Camera camera,
            int renderDistance,
            DeltaTracker deltaTracker,
            float partialTick,
            ClientLevel level,
            CallbackInfoReturnable<FogData> cir) {
        try {
            FogData data = cir.getReturnValue();
            if (data == null) {
                return;
            }
            AtmosphereSnapshot snap = AshvaldAtmosphereClient.currentSnapshot();
            if (snap == null || snap.blend() <= AshvaldAtmosphereMath.ACTIVE_BLEND_EPSILON) {
                return;
            }
            float t = snap.blend();
            if (data.color != null) {
                data.color.x = AshvaldAtmosphereMath.lerp(data.color.x, snap.fogR(), t);
                data.color.y = AshvaldAtmosphereMath.lerp(data.color.y, snap.fogG(), t);
                data.color.z = AshvaldAtmosphereMath.lerp(data.color.z, snap.fogB(), t);
            }
            data.environmentalStart =
                    AshvaldAtmosphereMath.blendCappedDistance(
                            data.environmentalStart, snap.fogStart(), t);
            data.environmentalEnd =
                    AshvaldAtmosphereMath.blendCappedDistance(
                            data.environmentalEnd, snap.fogEnd(), t);
            data.skyEnd =
                    AshvaldAtmosphereMath.blendCappedDistance(data.skyEnd, snap.skyEnd(), t);
            data.cloudEnd =
                    AshvaldAtmosphereMath.blendCappedDistance(data.cloudEnd, snap.cloudEnd(), t);
        } catch (Throwable t) {
            AshvaldAtmosphereClient.logFailureOnce("fog", t);
        }
    }
}
