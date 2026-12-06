package dev.fugu.companion.fabric.client;

import dev.fugu.companion.client.media.MediaGatewayState;
import dev.fugu.companion.fabric.media.MediaConfigDecoder;
import dev.fugu.companion.fabric.media.MediaPreviewClient;
import net.fabricmc.fabric.api.client.networking.v1.ClientPlayNetworking;
import net.fabricmc.fabric.api.networking.v1.PayloadTypeRegistry;
import net.minecraft.network.FriendlyByteBuf;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.network.protocol.common.custom.CustomPacketPayload;
import net.minecraft.resources.Identifier;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/** Receives the public MediaGateway origin from FuguMediaBridge on play join. */
public final class MediaConfigNetworking {
    private static final Logger LOG = LoggerFactory.getLogger("fugu-companion");
    public static final Identifier CHANNEL = Identifier.fromNamespaceAndPath("fugu", "media_config");

    private MediaConfigNetworking() {}

    public static void register() {
        PayloadTypeRegistry.clientboundPlay().register(ConfigPayload.TYPE, ConfigPayload.STREAM_CODEC);
        ClientPlayNetworking.registerGlobalReceiver(
                ConfigPayload.TYPE,
                (payload, context) ->
                        context.client()
                                .execute(
                                        () -> {
                                            try {
                                                LOG.info(
                                                        "media config frame received bytes={}",
                                                        payload.data().length);
                                                MediaConfigDecoder.Config config =
                                                        MediaConfigDecoder.decode(payload.data());
                                                String rejected =
                                                        MediaPreviewClient.rejectGateway(
                                                                config.gatewayUrl());
                                                if (rejected != null) {
                                                    LOG.info(
                                                            "media config rejected: {}", rejected);
                                                    return;
                                                }
                                                MediaGatewayState.accept(
                                                        config.gatewayUrl(),
                                                        config.uploadGrant());
                                                DiscordEmojiTextureCache.get().onMediaConfigUpdated();
                                                LOG.info(
                                                        "media config received gateway={} grantBytes={}",
                                                        MediaGatewayState.serverGateway(),
                                                        config.uploadGrant().length());
                                            } catch (Exception ex) {
                                                LOG.info("media config decode failed", ex);
                                            }
                                        }));
    }

    public record ConfigPayload(byte[] data) implements CustomPacketPayload {
        public static final CustomPacketPayload.Type<ConfigPayload> TYPE =
                new CustomPacketPayload.Type<>(CHANNEL);

        public static final StreamCodec<FriendlyByteBuf, ConfigPayload> STREAM_CODEC =
                StreamCodec.of(
                        (buf, payload) -> buf.writeBytes(payload.data()),
                        buf -> {
                            byte[] out = new byte[buf.readableBytes()];
                            buf.readBytes(out);
                            return new ConfigPayload(out);
                        });

        @Override
        public Type<? extends CustomPacketPayload> type() {
            return TYPE;
        }
    }
}
