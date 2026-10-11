package dev.fugu.companion.fabric.client;

import net.fabricmc.fabric.api.client.networking.v1.ClientPlayNetworking;
import net.fabricmc.fabric.api.networking.v1.PayloadTypeRegistry;
import net.minecraft.network.FriendlyByteBuf;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.network.protocol.common.custom.CustomPacketPayload;
import net.minecraft.resources.Identifier;

/** Receives click-to-load metadata. The image bytes are fetched from the gateway afterwards. */
public final class MediaPreviewNetworking {
    public static final Identifier CHANNEL = Identifier.fromNamespaceAndPath("fugu", "media_offer");

    private MediaPreviewNetworking() {}

    public static void register() {
        PayloadTypeRegistry.clientboundPlay().register(OfferPayload.TYPE, OfferPayload.STREAM_CODEC);
        ClientPlayNetworking.registerGlobalReceiver(
                OfferPayload.TYPE,
                (payload, context) ->
                        context.client().execute(() -> MediaPreviewController.onFrame(context.client(), payload.data())));
    }

    public record OfferPayload(byte[] data) implements CustomPacketPayload {
        public static final CustomPacketPayload.Type<OfferPayload> TYPE = new CustomPacketPayload.Type<>(CHANNEL);

        public static final StreamCodec<FriendlyByteBuf, OfferPayload> STREAM_CODEC =
                StreamCodec.of(
                        (buf, payload) -> buf.writeBytes(payload.data()),
                        buf -> {
                            byte[] out = new byte[buf.readableBytes()];
                            buf.readBytes(out);
                            return new OfferPayload(out);
                        });

        @Override
        public Type<? extends CustomPacketPayload> type() {
            return TYPE;
        }
    }
}
