package dev.fugu.companion.fabric.client.mixin;

import dev.fugu.companion.fabric.client.jukebox.JukeboxVolumeSync;
import net.minecraft.client.Options;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.client.gui.screens.options.OptionsSubScreen;
import net.minecraft.client.gui.screens.options.SoundOptionsScreen;
import net.minecraft.network.chat.Component;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * Injects Own / Others Jukebox bidirectional volume sliders into Minecraft's native Audio Settings screen.
 */
@Mixin(SoundOptionsScreen.class)
public abstract class SoundOptionsScreenMixin extends OptionsSubScreen {
    protected SoundOptionsScreenMixin(Screen lastScreen, Options options, Component title) {
        super(lastScreen, options, title);
    }

    @Inject(method = "addOptions", at = @At("TAIL"))
    private void fugu$addJukeboxVolumeOptions(CallbackInfo ci) {
        if (this.list == null) {
            return;
        }
        this.list.addHeader(Component.translatable("options.fugu.jukebox.header"));
        this.list.addSmall(JukeboxVolumeSync.ownVolumeOption(), JukeboxVolumeSync.othersVolumeOption());
    }
}
