package dev.fugu.companion.fabric.client.mixin;

import dev.fugu.companion.fabric.client.jukebox.JukeboxClientMod;
import net.minecraft.client.resources.sounds.SoundInstance;
import net.minecraft.client.sounds.SoundEngine;
import net.minecraft.client.sounds.SoundManager;
import net.minecraft.sounds.SoundSource;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/**
 * Routes vanilla music disc playback into FuguJukebox's 10-band EQ + stereo OpenAL pipeline
 * ONLY when an authoritative server VANILLA_DISC interrupt matches world, coordinate (<= 0.6m),
 * disc sound id, and active interruptEpoch (Requirements 13 & 14, JB-12).
 * Standalone vanilla discs are 100% untouched no-op.
 */
@Mixin(SoundEngine.class)
public abstract class SoundEngineMixin {
    @Shadow
    @Final
    private SoundManager soundManager;

    @Inject(
            method = "play(Lnet/minecraft/client/resources/sounds/SoundInstance;)Lnet/minecraft/client/sounds/SoundEngine$PlayResult;",
            at = @At("HEAD"),
            cancellable = true)
    private void fugu$interceptVanillaDiscInterrupt(
            SoundInstance soundInstance, CallbackInfoReturnable<SoundEngine.PlayResult> cir) {
        if (soundInstance == null || soundInstance.getSource() != SoundSource.RECORDS) {
            return;
        }
        if (JukeboxClientMod.tryInterceptVanillaDisc(soundInstance, this.soundManager)) {
            cir.setReturnValue(SoundEngine.PlayResult.STARTED);
        }
    }
}
