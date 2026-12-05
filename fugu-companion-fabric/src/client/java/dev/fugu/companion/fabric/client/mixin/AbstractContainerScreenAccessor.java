package dev.fugu.companion.fabric.client.mixin;

import net.minecraft.client.gui.screens.inventory.AbstractContainerScreen;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Accessor;

@Mixin(AbstractContainerScreen.class)
public interface AbstractContainerScreenAccessor {
    @Accessor("leftPos")
    int fugu$leftPos();

    @Accessor("topPos")
    int fugu$topPos();

    @Accessor("imageWidth")
    int fugu$imageWidth();

    @Accessor("imageHeight")
    int fugu$imageHeight();
}
