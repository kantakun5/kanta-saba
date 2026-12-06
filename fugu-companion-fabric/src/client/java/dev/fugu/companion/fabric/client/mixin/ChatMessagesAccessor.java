package dev.fugu.companion.fabric.client.mixin;

import java.util.List;
import net.minecraft.client.gui.components.ChatComponent;
import net.minecraft.client.multiplayer.chat.GuiMessage;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Accessor;
import org.spongepowered.asm.mixin.gen.Invoker;

@Mixin(ChatComponent.class)
public interface ChatMessagesAccessor {
    @Accessor("allMessages")
    List<GuiMessage> fugu$allMessages();

    @Invoker("refreshTrimmedMessages")
    void fugu$refreshTrimmedMessages();
}

