package dev.fugu.companion.fabric.client;

import dev.fugu.companion.client.combat.CombatActorMotionCodec;
import dev.fugu.companion.client.combat.CombatActorMotionCodec.ActorMotionPacket;
import dev.fugu.companion.client.combat.CombatMotionCodec;
import dev.fugu.companion.client.combat.CombatMotionCodec.MotionCommand;
import net.fabricmc.fabric.api.client.networking.v1.ClientPlayNetworking;
import net.fabricmc.fabric.api.networking.v1.PayloadTypeRegistry;
import net.minecraft.network.FriendlyByteBuf;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.network.protocol.common.custom.CustomPacketPayload;
import net.minecraft.resources.Identifier;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/** Clientbound networking receivers for {@code fugu:combat_motion_s2c} and {@code fugu:combat_actor_motion_s2c}. */
public final class CombatMotionNetworking {
    private static final Logger LOG = LoggerFactory.getLogger("fugu-companion");
    public static final Identifier MOTION_CHANNEL =
            Identifier.parse(CombatMotionCodec.CHANNEL_MOTION_S2C);
    public static final Identifier ACTOR_MOTION_CHANNEL =
            Identifier.parse(CombatActorMotionCodec.CHANNEL_ACTOR_MOTION_S2C);

    private CombatMotionNetworking() {}

    public static void register() {
        PayloadTypeRegistry.clientboundPlay()
                .register(CombatMotionPayload.TYPE, CombatMotionPayload.STREAM_CODEC);
        PayloadTypeRegistry.clientboundPlay()
                .register(CombatActorMotionPayload.TYPE, CombatActorMotionPayload.STREAM_CODEC);

        ClientPlayNetworking.registerGlobalReceiver(
                CombatMotionPayload.TYPE,
                (payload, context) -> {
                    byte[] raw = payload.data();
                    context.client()
                            .execute(
                                    () -> {
                                        try {
                                            MotionCommand cmd = CombatMotionCodec.decode(raw);
                                            CombatStudioController.get()
                                                    .handleCommand(context.client(), cmd);
                                        } catch (Exception ex) {
                                            LOG.debug("combat motion decode failed", ex);
                                        }
                                    });
                });

        ClientPlayNetworking.registerGlobalReceiver(
                CombatActorMotionPayload.TYPE,
                (payload, context) -> {
                    byte[] raw = payload.data();
                    context.client()
                            .execute(
                                    () -> {
                                        try {
                                            ActorMotionPacket packet =
                                                    CombatActorMotionCodec.decode(raw);
                                            CombatMotionRuntime.get()
                                                    .handleActorPacket(context.client(), packet);
                                        } catch (Exception ex) {
                                            LOG.debug("combat actor motion decode failed", ex);
                                        }
                                    });
                });

        LOG.info("Combat motion channels: {}, {}", MOTION_CHANNEL, ACTOR_MOTION_CHANNEL);
    }

    public record CombatMotionPayload(byte[] data) implements CustomPacketPayload {
        public static final CustomPacketPayload.Type<CombatMotionPayload> TYPE =
                new CustomPacketPayload.Type<>(MOTION_CHANNEL);

        public static final StreamCodec<FriendlyByteBuf, CombatMotionPayload> STREAM_CODEC =
                StreamCodec.of(
                        (buf, payload) -> buf.writeBytes(payload.data()),
                        buf -> new CombatMotionPayload(readRemainder(buf)));

        @Override
        public Type<? extends CustomPacketPayload> type() {
            return TYPE;
        }
    }

    public record CombatActorMotionPayload(byte[] data) implements CustomPacketPayload {
        public static final CustomPacketPayload.Type<CombatActorMotionPayload> TYPE =
                new CustomPacketPayload.Type<>(ACTOR_MOTION_CHANNEL);

        public static final StreamCodec<FriendlyByteBuf, CombatActorMotionPayload> STREAM_CODEC =
                StreamCodec.of(
                        (buf, payload) -> buf.writeBytes(payload.data()),
                        buf -> new CombatActorMotionPayload(readRemainder(buf)));

        @Override
        public Type<? extends CustomPacketPayload> type() {
            return TYPE;
        }
    }

    private static byte[] readRemainder(FriendlyByteBuf buf) {
        byte[] out = new byte[buf.readableBytes()];
        buf.readBytes(out);
        return out;
    }
}
