package dev.fugu.companion.fabric.client;

import com.mojang.blaze3d.platform.NativeImage;
import dev.fugu.companion.fabric.media.AnimPayload;
import dev.fugu.companion.fabric.media.PreviewLayout;
import dev.fugu.companion.fabric.media.PreviewMessages;
import java.util.List;
import java.util.function.Consumer;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.client.renderer.RenderPipelines;
import net.minecraft.client.renderer.texture.DynamicTexture;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.Identifier;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/** Click-to-load preview. Pixels are uploaded on a later tick, never while a frame is in progress. */
public final class ImagePreviewScreen extends Screen {
    private static final Logger LOG = LoggerFactory.getLogger("fugu-companion");

    private final Consumer<String> onProblem;
    private final long startedAt = System.currentTimeMillis();
    private List<NativeImage> pending;
    private int[] delays = new int[] {AnimPayload.ZERO_DELAY_MS};
    private int[] srcW = new int[0];
    private int[] srcH = new int[0];
    private Identifier[] textureIds = new Identifier[0];
    private long playFrom;
    private boolean uploaded;
    private boolean failed;
    private boolean closed;
    private boolean renderFailed;
    private boolean problemTold;
    private int shown;
    private String status = PreviewMessages.LOADING;

    public ImagePreviewScreen(Consumer<String> onProblem) {
        super(Component.literal("画像"));
        this.onProblem = onProblem == null ? message -> {} : onProblem;
    }

    public boolean isClosed() {
        return closed;
    }

    /** Render thread. Stores decoded frames; the next tick uploads them. */
    public void offer(List<NativeImage> images, int[] frameDelays) {
        if (closed || failed || uploaded || pending != null) {
            closeAll(images);
            return;
        }
        if (images == null
                || images.isEmpty()
                || frameDelays == null
                || frameDelays.length != images.size()) {
            closeAll(images);
            fail(PreviewMessages.FAILED);
            return;
        }
        pending = List.copyOf(images);
        delays = frameDelays.clone();
    }

    public void fail(String message) {
        if (closed || failed) {
            return;
        }
        failed = true;
        status = message == null || message.isBlank() ? PreviewMessages.FAILED : message;
        discardPending();
        if (!problemTold) {
            problemTold = true;
            onProblem.accept(status);
        }
    }

    @Override
    protected void init() {
        addRenderableWidget(
                Button.builder(Component.literal("閉じる"), button -> onClose())
                        .bounds(width / 2 - 40, height - 28, 80, 20)
                        .build());
    }

    @Override
    public void tick() {
        if (closed || minecraft == null) {
            return;
        }
        if (Thread.currentThread() != minecraft.getRunningThread()) {
            return;
        }
        if (renderFailed && !problemTold) {
            problemTold = true;
            onProblem.accept(status);
        }
        boolean settled = uploaded || failed || pending != null;
        if (PreviewMessages.timedOut(startedAt, System.currentTimeMillis(), settled)) {
            fail(PreviewMessages.TIMEOUT);
            return;
        }
        if (!PreviewMessages.shouldUpload(pending != null, uploaded, failed, false)) {
            return;
        }
        try {
            uploadPending();
        } catch (Throwable t) {
            LOG.warn("preview upload failed: {}", t.getClass().getSimpleName());
            fail(PreviewMessages.FAILED);
        }
    }

    @Override
    public void extractRenderState(GuiGraphicsExtractor graphics, int mouseX, int mouseY, float partialTick) {
        try {
            paint(graphics, mouseX, mouseY, partialTick);
        } catch (Throwable t) {
            if (!renderFailed) {
                renderFailed = true;
                failed = true;
                status = PreviewMessages.FAILED;
                Throwable cause = t.getCause();
                LOG.warn(
                        "preview render failed: {} cause={}",
                        t.getClass().getSimpleName(),
                        cause == null ? "-" : cause.getClass().getSimpleName());
            }
            try {
                graphics.centeredText(
                        font, Component.literal(status), width / 2, height / 2, 0xFFFFCCAA);
            } catch (Throwable ignored) {
                // leaving the frame is what freezes the window
            }
        }
    }

    private void paint(GuiGraphicsExtractor graphics, int mouseX, int mouseY, float partialTick) {
        if (PreviewMessages.extractsOwnBackground()) {
            extractBackground(graphics, mouseX, mouseY, partialTick);
        }
        if (uploaded && !failed && textureIds.length > 0) {
            shown = AnimPayload.indexAt(delays, System.currentTimeMillis() - playFrom);
            if (shown < 0 || shown >= textureIds.length) {
                shown = 0;
            }
            int frameW = Math.max(1, srcW[shown]);
            int frameH = Math.max(1, srcH[shown]);
            PreviewLayout layout = PreviewLayout.fit(frameW, frameH, width, height);
            // The 10-arg blit uses width/height as both destination and source size. Use the
            // 12-arg overload so the whole texture is sampled and only the destination is fitted.
            graphics.blit(
                    RenderPipelines.GUI_TEXTURED,
                    textureIds[shown],
                    layout.x(),
                    layout.y(),
                    0f,
                    0f,
                    layout.width(),
                    layout.height(),
                    layout.uWidth(),
                    layout.vHeight(),
                    layout.textureWidth(),
                    layout.textureHeight());
            if (delays.length > 1) {
                graphics.centeredText(
                        font,
                        Component.literal("再生中 " + (shown + 1) + "/" + delays.length),
                        width / 2,
                        6,
                        0xFFDDDDDD);
            }
        } else {
            int color = failed || renderFailed ? 0xFFFFCCAA : 0xFFDDDDDD;
            graphics.centeredText(font, Component.literal(status), width / 2, height / 2, color);
        }
        graphics.centeredText(font, Component.literal("Esc で閉じる"), width / 2, height - 48, 0xFFDDDDDD);
        super.extractRenderState(graphics, mouseX, mouseY, partialTick);
    }

    @Override
    public void removed() {
        closed = true;
        releaseTextures();
        discardPending();
        super.removed();
    }

    @Override
    public boolean isPauseScreen() {
        return false;
    }

    private void uploadPending() {
        List<NativeImage> images = pending;
        pending = null;
        if (images == null || images.isEmpty()) {
            throw new IllegalStateException("no frames");
        }
        Identifier[] ids = new Identifier[images.size()];
        int[] widths = new int[images.size()];
        int[] heights = new int[images.size()];
        String stamp = Long.toUnsignedString(System.nanoTime(), 16);
        int done = 0;
        try {
            for (int i = 0; i < images.size(); i++) {
                NativeImage image = images.get(i);
                if (image == null || image.isClosed()) {
                    throw new IllegalStateException("closed");
                }
                widths[i] = Math.max(1, image.getWidth());
                heights[i] = Math.max(1, image.getHeight());
                ids[i] = Identifier.fromNamespaceAndPath("fugu", "preview/" + stamp + "/" + i);
                DynamicTexture texture = new DynamicTexture(() -> "fugu-discord-preview", image);
                try {
                    minecraft.getTextureManager().register(ids[i], texture);
                } catch (Throwable t) {
                    texture.close();
                    throw t;
                }
                done++;
            }
            textureIds = ids;
            srcW = widths;
            srcH = heights;
            playFrom = System.currentTimeMillis();
            uploaded = true;
            status = "";
        } catch (Throwable t) {
            for (int i = 0; i < done; i++) {
                releaseOne(ids[i]);
            }
            for (int i = done; i < images.size(); i++) {
                NativeImage image = images.get(i);
                if (image != null && !image.isClosed()) {
                    image.close();
                }
            }
            throw t;
        }
    }

    private void releaseTextures() {
        if (!uploaded || minecraft == null) {
            uploaded = false;
            return;
        }
        for (Identifier textureId : textureIds) {
            releaseOne(textureId);
        }
        textureIds = new Identifier[0];
        uploaded = false;
    }

    private void releaseOne(Identifier textureId) {
        if (textureId == null || minecraft == null) {
            return;
        }
        try {
            minecraft.getTextureManager().release(textureId);
        } catch (Throwable t) {
            LOG.warn("preview texture release failed: {}", t.getClass().getSimpleName());
        }
    }

    private void discardPending() {
        List<NativeImage> images = pending;
        pending = null;
        closeAll(images);
    }

    private static void closeAll(List<NativeImage> images) {
        if (images == null) {
            return;
        }
        for (NativeImage image : images) {
            if (image != null && !image.isClosed()) {
                image.close();
            }
        }
    }
}
