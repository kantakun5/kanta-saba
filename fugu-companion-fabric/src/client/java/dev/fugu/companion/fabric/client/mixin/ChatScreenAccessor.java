package dev.fugu.companion.fabric.client.mixin;

import net.minecraft.client.gui.components.CommandSuggestions;
import net.minecraft.client.gui.screens.ChatScreen;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Accessor;

/**
 * B-296 accessor for the vanilla chat command suggestions. {@code ChatEmojiUi} reads
 * {@code isVisible()} through this to decide vanilla key priority; any failure (null,
 * exception) is treated conservatively as "visibility unavailable" by the caller.
 */
@Mixin(ChatScreen.class)
public interface ChatScreenAccessor {
    @Accessor("commandSuggestions")
    CommandSuggestions fugu$commandSuggestions();
}
