package dev.fugu.companion.fabric.client;

import com.mojang.blaze3d.platform.NativeImage;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.client.renderer.RenderPipelines;
import net.minecraft.client.renderer.texture.DynamicTexture;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.Identifier;

/** Still preview. Opened only after the player clicks. Esc or the button closes it. */
public final class ImagePreviewScreen extends Screen {
    private final NativeImage image;
    private final int srcW;
    private final int srcH;
    private final Identifier textureId;
    private boolean uploaded;

    public ImagePreviewScreen(NativeImage image) {
        super(Component.literal("画像"));
        this.image = image;
        this.srcW = Math.max(1, image.getWidth());
        this.srcH = Math.max(1, image.getHeight());
        this.textureId =
                Identifier.fromNamespaceAndPath("fugu", "preview/" + Long.toUnsignedString(System.nanoTime(), 16));
    }

    @Override
    protected void init() {
        if (!uploaded) {
            DynamicTexture texture = new DynamicTexture(() -> "fugu-discord-preview", image);
            texture.upload();
            minecraft.getTextureManager().register(textureId, texture);
            uploaded = true;
        }
        addRenderableWidget(
                Button.builder(Component.literal("閉じる"), button -> minecraft.setScreenAndShow(null))
                        .bounds(width / 2 - 40, height - 28, 80, 20)
                        .build());
    }

    @Override
    public void extractRenderState(GuiGraphicsExtractor graphics, int mouseX, int mouseY, float partialTick) {
        extractBackground(graphics, mouseX, mouseY, partialTick);
        if (uploaded && srcW > 0 && srcH > 0) {
            int maxW = Math.max(1, width - 40);
            int maxH = Math.max(1, height - 70);
            float scale = Math.min(1f, Math.min(maxW / (float) srcW, maxH / (float) srcH));
            int dw = Math.max(1, Math.round(srcW * scale));
            int dh = Math.max(1, Math.round(srcH * scale));
            int x = (width - dw) / 2;
            int y = Math.max(8, (height - 36 - dh) / 2);
            graphics.blit(RenderPipelines.GUI_TEXTURED, textureId, x, y, 0f, 0f, dw, dh, srcW, srcH);
        }
        graphics.centeredText(font, Component.literal("Esc で閉じる"), width / 2, height - 48, 0xFFDDDDDD);
        super.extractRenderState(graphics, mouseX, mouseY, partialTick);
    }

    @Override
    public void removed() {
        if (uploaded) {
            minecraft.getTextureManager().release(textureId);
            uploaded = false;
        }
        super.removed();
    }

    @Override
    public boolean isPauseScreen() {
        return false;
    }
}
