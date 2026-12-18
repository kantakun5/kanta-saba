package dev.fugu.companion.fabric.client.boss;

import dev.fugu.companion.client.boss.AshvaldZone;
import dev.fugu.companion.client.boss.BossRenderClientState;
import dev.fugu.companion.client.boss.BossRenderProtocolCodec;
import net.fabricmc.fabric.api.client.rendering.v1.level.LevelRenderEvents;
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
    private static volatile AshvaldZone.Frame zoneFrame;

    private BossRenderNetworking() {}

    public static void register() {
        PayloadTypeRegistry.clientboundPlay()
                .register(BossRenderPayload.TYPE, BossRenderPayload.STREAM_CODEC);
        PayloadTypeRegistry.clientboundPlay().register(ZonePayload.TYPE, ZonePayload.CODEC);
        ClientPlayNetworking.registerGlobalReceiver(ZonePayload.TYPE, (payload, context) ->
                context.client().execute(() -> AshvaldZone.decode(payload.data(), System.currentTimeMillis())
                        .filter(frame -> BossRenderClientState.get().shouldSuppressWorldEntity(frame.bossId()))
                        .ifPresent(frame -> {
                            if (frame.zones().isEmpty()) {
                                zoneFrame = null;
                                AshvaldZoneRenderer.clear();
                            } else {
                                zoneFrame = frame;
                            }
                        })));
        LevelRenderEvents.COLLECT_SUBMITS.register(ctx -> {
            var frame = zoneFrame;
            if (frame == null || !BossRenderClientState.get().shouldSuppressWorldEntity(frame.bossId())) {
                return;
            }
            long age = System.currentTimeMillis() - frame.receivedMs();
            if (age >= 0 && age <= 1000) {
                AshvaldZoneRenderer.submit(ctx, frame.zones(), age);
            }
        });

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
                                                    clearState();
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
        zoneFrame = null;
        AshvaldZoneRenderer.clear();
        BossRenderClientState.get().clear();
        AshvaldBossRenderer.resetState();
        AshvaldAtmosphereClient.reset();
    }

    private record ZonePayload(byte[] data) implements CustomPacketPayload {
        static final Type<ZonePayload> TYPE = new Type<>(Identifier.fromNamespaceAndPath("fugu", "ashvald_zones"));
        static final StreamCodec<FriendlyByteBuf, ZonePayload> CODEC =
                StreamCodec.of((buf, payload) -> buf.writeBytes(payload.data()), buf -> new ZonePayload(readRemainder(buf)));

        @Override
        public Type<ZonePayload> type() {
            return TYPE;
        }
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
