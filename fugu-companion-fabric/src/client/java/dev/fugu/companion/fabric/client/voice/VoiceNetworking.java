package dev.fugu.companion.fabric.client.voice;

import net.fabricmc.fabric.api.client.networking.v1.ClientPlayNetworking;
import net.fabricmc.fabric.api.networking.v1.PayloadTypeRegistry;
import net.minecraft.network.FriendlyByteBuf;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.network.protocol.common.custom.CustomPacketPayload;
import net.minecraft.resources.Identifier;

/** Receives {@code fugu:voice_offer} (B-261). Audio bytes are fetched from the gateway afterwards. */
public final class VoiceNetworking {
    public static final Identifier CHANNEL = Identifier.fromNamespaceAndPath("fugu", "voice_offer");

    private VoiceNetworking() {}

    public static void register() {
        PayloadTypeRegistry.clientboundPlay().register(VoicePayload.TYPE, VoicePayload.STREAM_CODEC);
        ClientPlayNetworking.registerGlobalReceiver(
                VoicePayload.TYPE,
                (payload, context) ->
                        context.client().execute(() -> VoicePlaybackService.onOffer(context.client(), payload.data())));
    }

    public record VoicePayload(byte[] data) implements CustomPacketPayload {
        public static final CustomPacketPayload.Type<VoicePayload> TYPE = new CustomPacketPayload.Type<>(CHANNEL);

        public static final StreamCodec<FriendlyByteBuf, VoicePayload> STREAM_CODEC =
                StreamCodec.of(
                        (buf, payload) -> buf.writeBytes(payload.data()),
                        buf -> {
                            byte[] out = new byte[buf.readableBytes()];
                            buf.readBytes(out);
                            return new VoicePayload(out);
                        });

        @Override
        public Type<? extends CustomPacketPayload> type() {
            return TYPE;
        }
    }
}
