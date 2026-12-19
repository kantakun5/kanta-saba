package dev.fugu.companion.fabric.client.mixin;

import net.minecraft.client.gui.components.EditBox;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Accessor;
import org.spongepowered.asm.mixin.gen.Invoker;

/**
 * Accessor for the private {@code EditBox} state B-288 needs to insert a newline without
 * going through {@code insertText} (which filters {@code '\n'} out) or {@code setValue}
 * (which would park the cursor at the end before we can correct it): set the raw value,
 * position cursor/highlight with the public setters, then invoke {@code onValueChange}
 * so the vanilla responder (chat {@code onEdited}) runs with the correct cursor.
 */
@Mixin(EditBox.class)
public interface MultilineChatAccessor {
    @Accessor("value")
    String fugu$value();

    @Accessor("value")
    void fugu$setValue(String value);

    @Accessor("highlightPos")
    int fugu$highlightPos();

    @Accessor("maxLength")
    int fugu$maxLength();

    @Invoker("onValueChange")
    void fugu$onValueChange(String text);
}
