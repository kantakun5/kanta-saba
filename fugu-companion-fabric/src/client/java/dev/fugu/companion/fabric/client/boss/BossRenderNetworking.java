package dev.fugu.companion.fabric.client.boss;

import dev.fugu.companion.client.boss.BossRenderClientState;
import dev.fugu.companion.client.boss.BossRenderProtocolCodec;
import net.fabricmc.fabric.api.client.networking.v1.ClientPlayNetworking;
import net.fabricmc.fabric.api.networking.v1.PayloadTypeRegistry;
import net.minecraft.network.FriendlyByteBuf;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.network.protocol.common.custom.CustomPacketPayload;
import net.minecraft.resources.Identifier;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Clientbound networking receiver for {@code fugu:boss_render_s2c} ({@code FBR1} v1).
 * Drives the 144fps custom boss renderer and Soulslike boss HUD overlay.
 */
public final class BossRenderNetworking {
    private static final Logger LOG = LoggerFactory.getLogger("fugu-companion");
    public static final Identifier BOSS_RENDER_S2C_CHANNEL =
            Identifier.fromNamespaceAndPath("fugu", "boss_render_s2c");

    private BossRenderNetworking() {}

    public static void register() {
        PayloadTypeRegistry.clientboundPlay()
                .register(BossRenderPayload.TYPE, BossRenderPayload.STREAM_CODEC);

        ClientPlayNetworking.registerGlobalReceiver(
                BossRenderPayload.TYPE,
                (payload, context) ->
                        context.client()
                                .execute(
                                        () -> {
                                            try {
                                                byte[] data = payload.data();
                                                boolean accepted =
                                                        BossRenderClientState.get()
                                                                .acceptPacket(
                                                                        data,
                                                                        System.currentTimeMillis());
                                                if (accepted
                                                        && !BossRenderClientState.get().isActive()) {
                                                    AshvaldBossRenderer.resetState();
                                                }
                                            } catch (Exception ex) {
                                                LOG.debug("boss_render_s2c decode failed", ex);
                                            }
                                        }));

        LOG.info(
                "Boss render channel: {} ({})",
                BOSS_RENDER_S2C_CHANNEL,
                BossRenderProtocolCodec.CHANNEL_ID);
    }

    /** Clears active boss render state, cape physics, and slash/debris VFX on disconnect or level change. */
    public static void clearState() {
        BossRenderClientState.get().clear();
        AshvaldBossRenderer.resetState();
    }

    public record BossRenderPayload(byte[] data) implements CustomPacketPayload {
        public static final CustomPacketPayload.Type<BossRenderPayload> TYPE =
                new CustomPacketPayload.Type<>(BOSS_RENDER_S2C_CHANNEL);

        public static final StreamCodec<FriendlyByteBuf, BossRenderPayload> STREAM_CODEC =
                StreamCodec.of(
                        (buf, payload) -> buf.writeBytes(payload.data()),
                        buf -> new BossRenderPayload(readRemainder(buf)));

        @Override
        public Type<? extends CustomPacketPayload> type() {
            return TYPE;
        }
    }

    private static byte[] readRemainder(FriendlyByteBuf buf) {
        int readable = buf.readableBytes();
        if (readable <= 0 || readable > BossRenderProtocolCodec.MAX_PAYLOAD_BYTES) {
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
