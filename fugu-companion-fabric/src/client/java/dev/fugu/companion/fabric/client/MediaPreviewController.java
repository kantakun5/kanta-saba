package dev.fugu.companion.fabric.client;

import com.mojang.blaze3d.platform.NativeImage;
import dev.fugu.companion.fabric.media.AnimPayload;
import dev.fugu.companion.fabric.media.MediaOfferDecoder;
import dev.fugu.companion.fabric.media.MediaPreviewClient;
import java.io.ByteArrayInputStream;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicBoolean;
import net.minecraft.client.Minecraft;
import net.minecraft.network.chat.Component;

/** Click-to-load: decode the offer, download a preview from the gateway, then open the screen. */
public final class MediaPreviewController {
    private static final AtomicBoolean BUSY = new AtomicBoolean();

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
            tell(client, "画像を読み込んでいます…");
            return;
        }
        tell(client, "画像を読み込んでいます…");
        Thread thread =
                new Thread(
                        () -> {
                            try {
                                MediaPreviewClient.Fetch fetch =
                                        MediaPreviewClient.fetch(
                                                offer.gatewayUrl(), offer.assetId(), offer.readToken(), 3000, 20_000);
                                client.execute(
                                        () -> {
                                            if (!fetch.ok()) {
                                                tell(client, "画像を表示できません（" + fetch.code() + "）");
                                                return;
                                            }
                                            if (fetch.animation()) {
                                                openAnim(client, fetch.body());
                                            } else {
                                                openStill(client, fetch.body());
                                            }
                                        });
                            } catch (RuntimeException ex) {
                                client.execute(() -> tell(client, "画像を表示できません（IO）"));
                            } finally {
                                BUSY.set(false);
                            }
                        },
                        "fugu-media-preview");
        thread.setDaemon(true);
        thread.start();
    }

    private static void openStill(Minecraft client, byte[] png) {
        NativeImage image = null;
        try {
            image = NativeImage.read(new ByteArrayInputStream(png));
            client.setScreenAndShow(new ImagePreviewScreen(image));
            image = null;
        } catch (Exception ex) {
            tell(client, "この画像は表示できません");
        } finally {
            if (image != null) {
                image.close();
            }
        }
    }

    private static void openAnim(Minecraft client, byte[] body) {
        AnimPayload.Parsed parsed = AnimPayload.parse(body);
        if (!parsed.ok()) {
            tell(client, "画像を表示できません（" + parsed.code() + "）");
            return;
        }
        List<NativeImage> images = new ArrayList<>();
        try {
            int[] delays = new int[parsed.frames().size()];
            for (int i = 0; i < parsed.frames().size(); i++) {
                AnimPayload.Frame frame = parsed.frames().get(i);
                images.add(NativeImage.read(new ByteArrayInputStream(frame.png())));
                delays[i] = frame.delayMs();
            }
            client.setScreenAndShow(new ImagePreviewScreen(images, delays));
            images = null;
        } catch (Exception ex) {
            tell(client, "この画像は表示できません");
        } finally {
            if (images != null) {
                for (NativeImage image : images) {
                    image.close();
                }
            }
        }
    }

    private static void tell(Minecraft client, String msg) {
        if (client.player != null) {
            client.player.sendSystemMessage(Component.literal("[fugu] " + msg));
        }
    }
}
