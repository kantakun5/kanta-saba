package dev.fugu.companion.fabric.client.raid;

import dev.fugu.companion.client.raid.RaidHudProtocolCodec;
import dev.fugu.companion.client.raid.RaidHudState;
import net.fabricmc.fabric.api.client.networking.v1.ClientPlayNetworking;
import net.fabricmc.fabric.api.networking.v1.PayloadTypeRegistry;
import net.minecraft.network.FriendlyByteBuf;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.network.protocol.common.custom.CustomPacketPayload;
import net.minecraft.resources.Identifier;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/** Clientbound networking receiver for {@code fugu:raid_hud_s2c} ({@code FRH1} v1). */
public final class RaidHudNetworking {
    private static final Logger LOG = LoggerFactory.getLogger("fugu-companion");
    public static final Identifier RAID_HUD_S2C_CHANNEL =
            Identifier.fromNamespaceAndPath("fugu", "raid_hud_s2c");

    private RaidHudNetworking() {}

    public static void register() {
        PayloadTypeRegistry.clientboundPlay()
                .register(RaidHudPayload.TYPE, RaidHudPayload.STREAM_CODEC);

        ClientPlayNetworking.registerGlobalReceiver(
                RaidHudPayload.TYPE,
                (payload, context) ->
                        context.client()
                                .execute(
                                        () -> {
                                            try {
                                                RaidHudState.get().onPayloadBytes(payload.data());
                                            } catch (Exception ex) {
                                                LOG.debug("raid_hud_s2c decode failed", ex);
                                            }
                                        }));

        LOG.info("Raid HUD channel: {} ({})", RAID_HUD_S2C_CHANNEL, RaidHudProtocolCodec.S2C_CHANNEL);
    }

    public record RaidHudPayload(byte[] data) implements CustomPacketPayload {
        public static final CustomPacketPayload.Type<RaidHudPayload> TYPE =
                new CustomPacketPayload.Type<>(RAID_HUD_S2C_CHANNEL);

        public static final StreamCodec<FriendlyByteBuf, RaidHudPayload> STREAM_CODEC =
                StreamCodec.of(
                        (buf, payload) -> buf.writeBytes(payload.data()),
                        buf -> new RaidHudPayload(readRemainder(buf)));

        @Override
        public Type<? extends CustomPacketPayload> type() {
            return TYPE;
        }
    }

    private static byte[] readRemainder(FriendlyByteBuf buf) {
        int readable = buf.readableBytes();
        if (readable <= 0 || readable > RaidHudProtocolCodec.MAX_S2C_BYTES) {
            if (readable > 0) {
                buf.skipBytes(readable);
            }
            return new byte[0];
        }
        byte[] out = new byte[readable];
        buf.readBytes(out);
        return out;
    }
}
