package dev.fugu.companion.fabric.client;

import dev.fugu.companion.client.emoji.DiscordEmojiCatalog.Catalog;
import dev.fugu.companion.client.emoji.DiscordEmojiClientState;
import dev.fugu.companion.client.emoji.DiscordEmojiProtocolCodec;
import net.fabricmc.fabric.api.client.networking.v1.ClientPlayNetworking;
import net.fabricmc.fabric.api.networking.v1.PayloadTypeRegistry;
import net.minecraft.network.FriendlyByteBuf;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.network.protocol.common.custom.CustomPacketPayload;
import net.minecraft.resources.Identifier;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/** Receives synced guild custom emoji catalog ({@code FDE1} v1) on {@code fugu:discord_emoji_s2c}. */
public final class DiscordEmojiNetworking {
    private static final Logger LOG = LoggerFactory.getLogger("fugu-companion");
    public static final Identifier CHANNEL =
            Identifier.fromNamespaceAndPath("fugu", "discord_emoji_s2c");

    private DiscordEmojiNetworking() {}

    public static void register() {
        PayloadTypeRegistry.clientboundPlay()
                .register(EmojiCatalogPayload.TYPE, EmojiCatalogPayload.STREAM_CODEC);
        ClientPlayNetworking.registerGlobalReceiver(
                EmojiCatalogPayload.TYPE,
                (payload, context) ->
                        context.client()
                                .execute(
                                        () -> {
                                            try {
                                                Catalog catalog =
                                                        DiscordEmojiProtocolCodec.decode(
                                                                payload.data());
                                                DiscordEmojiClientState.get().onCatalog(catalog);
                                                DiscordEmojiTextureCache.get()
                                                        .onCatalogUpdated(context.client(), catalog);
                                                ChatEmojiRenderer.requestRefresh();
                                                LOG.info(
                                                        "discord emoji catalog synced version={} total={} usable={}",
                                                        catalog.version(),
                                                        catalog.emojis().size(),
                                                        catalog.usableEmojis().size());
                                            } catch (Exception ex) {
                                                LOG.warn(
                                                        "discord emoji catalog decode failed: {}",
                                                        ex.getMessage());
                                            }
                                        }));
    }

    public record EmojiCatalogPayload(byte[] data) implements CustomPacketPayload {
        public static final CustomPacketPayload.Type<EmojiCatalogPayload> TYPE =
                new CustomPacketPayload.Type<>(CHANNEL);

        public static final StreamCodec<FriendlyByteBuf, EmojiCatalogPayload> STREAM_CODEC =
                StreamCodec.of(
                        (buf, payload) -> buf.writeBytes(payload.data()),
                        buf -> {
                            byte[] out = new byte[buf.readableBytes()];
                            buf.readBytes(out);
                            return new EmojiCatalogPayload(out);
                        });

        @Override
        public Type<? extends CustomPacketPayload> type() {
            return TYPE;
        }
    }
}
