package dev.fugu.companion.fabric.client;

import com.mojang.blaze3d.platform.NativeImage;
import dev.fugu.companion.client.media.MediaGatewayState;
import dev.fugu.companion.fabric.media.MediaOfferDecoder;
import dev.fugu.companion.fabric.media.MediaPreviewClient;
import dev.fugu.companion.fabric.media.PreviewDecode;
import dev.fugu.companion.fabric.media.PreviewMessages;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicBoolean;
import net.minecraft.client.Minecraft;
import net.minecraft.network.chat.Component;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/** Click-to-load. Download and PNG decode stay off the render thread. The screen opens without an extra frame. */
public final class MediaPreviewController {
    private static final Logger LOG = LoggerFactory.getLogger("fugu-companion");
    private static final AtomicBoolean BUSY = new AtomicBoolean();
    private static final ExecutorService LOADER =
            Executors.newSingleThreadExecutor(
                    runnable -> {
                        Thread thread = new Thread(runnable, "fugu-media-preview");
                        thread.setDaemon(true);
                        return thread;
                    });

    private MediaPreviewController() {}

    public static void onFrame(Minecraft client, byte[] data) {
        MediaOfferDecoder.Offer offer;
        try {
            offer = MediaOfferDecoder.decode(data);
        } catch (RuntimeException ex) {
            tell(client, "画像の受信データが不正です");
            return;
        }
        if (MediaPreviewClient.rejectGateway(offer.gatewayUrl()) != null
                || MediaPreviewClient.rejectAssetId(offer.assetId()) != null) {
            tell(client, "画像の取得先が不正です");
            return;
        }
        if (!BUSY.compareAndSet(false, true)) {
            tell(client, PreviewMessages.LOADING);
            return;
        }
        String selectedGateway = MediaGatewayState.fetchGateway(offer.gatewayUrl());
        if (MediaPreviewClient.rejectGateway(selectedGateway) != null) {
            selectedGateway = offer.gatewayUrl();
        }
        final String gateway = selectedGateway;
        LOG.info("media preview fetch gateway={}", gateway);
        ImagePreviewScreen screen = new ImagePreviewScreen(message -> tell(client, message));
        try {
            // setScreen only. setScreenAndShow calls renderFrame from this task; if that render
            // throws, the window surface stays acquired and later frames are never presented.
            client.gui.setScreen(screen);
        } catch (Throwable t) {
            BUSY.set(false);
            LOG.warn("preview screen failed: {}", t.getClass().getSimpleName());
            tell(client, PreviewMessages.FAILED);
            try {
                client.gui.setScreen(null);
            } catch (Throwable ignored) {
                // the failed open must not loop
            }
            return;
        }
        tell(client, PreviewMessages.LOADING);
        LOADER.execute(
                () -> {
                    try {
                        load(client, screen, offer, gateway);
                    } catch (Throwable t) {
                        LOG.warn("preview load failed: {}", t.getClass().getSimpleName());
                        client.execute(
                                () -> {
                                    if (!screen.isClosed()) {
                                        screen.fail(PreviewMessages.FAILED);
                                    }
                                });
                    } finally {
                        BUSY.set(false);
                    }
                });
    }

    private static void load(
            Minecraft client, ImagePreviewScreen screen, MediaOfferDecoder.Offer offer, String gateway) {
        List<String> gateways = MediaGatewayState.fetchOrder(offer.gatewayUrl());
        MediaPreviewClient.Fetch fetch =
                MediaPreviewClient.fetchWithFallback(
                        gateways,
                        offer.assetId(),
                        offer.readToken(),
                        3000,
                        20_000,
                        true,
                        0,
                        next -> LOG.info("media preview fetch fallback next={}", next));
        PreviewDecode.Plan plan = PreviewDecode.from(fetch);
        if (!plan.ok()) {
            client.execute(
                    () -> {
                        if (!screen.isClosed()) {
                            screen.fail(plan.message());
                        }
                    });
            return;
        }
        List<NativeImage> images = decode(plan.pngs());
        if (images == null) {
            client.execute(
                    () -> {
                        if (!screen.isClosed()) {
                            screen.fail(PreviewMessages.FAILED);
                        }
                    });
            return;
        }
        int[] delays = plan.delays();
        client.execute(
                () -> {
                    try {
                        if (screen.isClosed()) {
                            closeAll(images);
                            return;
                        }
                        screen.offer(images, delays);
                    } catch (Throwable t) {
                        LOG.warn("preview handoff failed: {}", t.getClass().getSimpleName());
                        closeAll(images);
                        if (!screen.isClosed()) {
                            screen.fail(PreviewMessages.FAILED);
                        }
                    }
                });
    }

    /** Background thread. Returns null when a frame cannot be decoded. */
    private static List<NativeImage> decode(List<byte[]> pngs) {
        List<NativeImage> images = new ArrayList<>(pngs.size());
        try {
            for (byte[] png : pngs) {
                images.add(NativeImage.read(png));
            }
            return images;
        } catch (Exception ex) {
            LOG.warn("preview decode failed: {}", ex.getClass().getSimpleName());
            closeAll(images);
            return null;
        }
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

    private static void tell(Minecraft client, String msg) {
        if (client.player != null && msg != null && !msg.isBlank()) {
            client.player.sendSystemMessage(Component.literal("[fugu] " + msg));
        }
    }
}
