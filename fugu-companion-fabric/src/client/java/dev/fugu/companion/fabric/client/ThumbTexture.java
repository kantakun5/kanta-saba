package dev.fugu.companion.fabric.client;

import com.mojang.blaze3d.platform.NativeImage;
import com.mojang.blaze3d.systems.RenderSystem;
import com.mojang.blaze3d.textures.FilterMode;
import net.minecraft.client.renderer.texture.DynamicTexture;

/** Chat thumbnail whose sampler can switch between nearest and linear while it is on screen. */
final class ThumbTexture extends DynamicTexture {
    ThumbTexture(NativeImage image) {
        super(() -> "fugu-chat-thumb", image);
    }

    void filter(boolean linear) {
        this.sampler =
                RenderSystem.getSamplerCache().getClampToEdge(linear ? FilterMode.LINEAR : FilterMode.NEAREST);
    }
}
