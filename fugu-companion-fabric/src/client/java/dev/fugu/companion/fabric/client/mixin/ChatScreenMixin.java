package dev.fugu.companion.fabric.client.mixin;

import dev.fugu.companion.fabric.client.InlineThumbs;
import net.minecraft.client.gui.screens.ChatScreen;
import net.minecraft.network.chat.Style;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/** A click on the image line or its thumbnail opens the existing viewer, without a second show. */
@Mixin(ChatScreen.class)
public class ChatScreenMixin {
    @Inject(method = "handleComponentClicked", at = @At("HEAD"), cancellable = true)
    private void fugu$thumbClick(Style style, boolean insertion, CallbackInfoReturnable<Boolean> cir) {
        try {
            if (InlineThumbs.interceptClick(style, insertion)) {
                cir.setReturnValue(true);
            }
        } catch (Throwable t) {
            InlineThumbs.logFail("thumb click", t);
        }
    }
}
