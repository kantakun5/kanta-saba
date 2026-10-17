package dev.fugu.companion.fabric.client;

import com.mojang.blaze3d.platform.NativeImage;
import dev.fugu.companion.fabric.media.AnimPayload;
import java.util.List;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.client.renderer.RenderPipelines;
import net.minecraft.client.renderer.texture.DynamicTexture;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.Identifier;

/** Click-to-load preview. One still, or several PNG frames with per-frame delays. */
public final class ImagePreviewScreen extends Screen {
    private final List<NativeImage> frames;
    private final int[] delays;
    private final int[] srcW;
    private final int[] srcH;
    private final Identifier[] textureIds;
    private final long startedAt = System.currentTimeMillis();
    private boolean uploaded;
    private int shown;

    public ImagePreviewScreen(NativeImage image) {
        this(List.of(image), new int[] {AnimPayload.ZERO_DELAY_MS});
    }

    public ImagePreviewScreen(List<NativeImage> frames, int[] delays) {
        super(Component.literal("画像"));
        if (frames == null || frames.isEmpty()) {
            throw new IllegalArgumentException("no frames");
        }
        if (delays == null || delays.length != frames.size()) {
            throw new IllegalArgumentException("delays");
        }
        this.frames = List.copyOf(frames);
        this.delays = delays.clone();
        this.srcW = new int[frames.size()];
        this.srcH = new int[frames.size()];
        this.textureIds = new Identifier[frames.size()];
        String stamp = Long.toUnsignedString(System.nanoTime(), 16);
        for (int i = 0; i < frames.size(); i++) {
            textureIds[i] = Identifier.fromNamespaceAndPath("fugu", "preview/" + stamp + "/" + i);
        }
    }

    @Override
    protected void init() {
        if (!uploaded) {
            for (int i = 0; i < frames.size(); i++) {
                NativeImage image = frames.get(i);
                srcW[i] = Math.max(1, image.getWidth());
                srcH[i] = Math.max(1, image.getHeight());
                DynamicTexture texture = new DynamicTexture(() -> "fugu-discord-preview", image);
                texture.upload();
                minecraft.getTextureManager().register(textureIds[i], texture);
            }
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
        if (uploaded) {
            shown = AnimPayload.indexAt(delays, System.currentTimeMillis() - startedAt);
            int frameW = srcW[shown];
            int frameH = srcH[shown];
            int maxW = Math.max(1, width - 40);
            int maxH = Math.max(1, height - 70);
            float scale = Math.min(1f, Math.min(maxW / (float) frameW, maxH / (float) frameH));
            int dw = Math.max(1, Math.round(frameW * scale));
            int dh = Math.max(1, Math.round(frameH * scale));
            int x = (width - dw) / 2;
            int y = Math.max(8, (height - 36 - dh) / 2);
            graphics.blit(
                    RenderPipelines.GUI_TEXTURED, textureIds[shown], x, y, 0f, 0f, dw, dh, frameW, frameH);
            if (frames.size() > 1) {
                graphics.centeredText(
                        font,
                        Component.literal("再生中 " + (shown + 1) + "/" + frames.size()),
                        width / 2,
                        6,
                        0xFFDDDDDD);
            }
        }
        graphics.centeredText(font, Component.literal("Esc で閉じる"), width / 2, height - 48, 0xFFDDDDDD);
        super.extractRenderState(graphics, mouseX, mouseY, partialTick);
    }

    @Override
    public void removed() {
        if (uploaded && minecraft != null) {
            for (Identifier textureId : textureIds) {
                minecraft.getTextureManager().release(textureId);
            }
            uploaded = false;
        }
        super.removed();
    }

    @Override
    public boolean isPauseScreen() {
        return false;
    }
}
