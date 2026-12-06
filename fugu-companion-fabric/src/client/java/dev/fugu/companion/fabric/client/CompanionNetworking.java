package dev.fugu.companion.fabric.client;

import dev.fugu.companion.client.CompanionHudState;
import dev.fugu.companion.client.combat.CombatHudLayout;
import dev.fugu.companion.protocol.FovS2C;
import dev.fugu.companion.protocol.HelloC2S;
import dev.fugu.companion.protocol.HelloS2C;
import dev.fugu.companion.protocol.NoticeS2C;
import dev.fugu.companion.protocol.ProtocolCodecs;
import java.util.List;
import net.fabricmc.fabric.api.client.networking.v1.ClientConfigurationConnectionEvents;
import net.fabricmc.fabric.api.client.networking.v1.ClientConfigurationNetworking;
import net.fabricmc.fabric.api.client.networking.v1.ClientPlayNetworking;
import net.fabricmc.fabric.api.networking.v1.PayloadTypeRegistry;
import net.minecraft.network.FriendlyByteBuf;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.network.protocol.common.custom.CustomPacketPayload;
import net.minecraft.resources.Identifier;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/** Handles Paper Companion handshake (configuration + play) and HUD plugin messages. */
public final class CompanionNetworking {
    private static final Logger LOG = LoggerFactory.getLogger("fugu-companion");
    // Handshake mod version stays 0.1.0. Changing it refuses join. The jar version is separate.
    public static final String HANDSHAKE_MOD_VERSION = "0.1.0";
    public static final String CLIENT_CONTRACT_ID = "cc-s0-s3-v1";
    public static final List<String> SUPPORTED_FEATURES = List.of("hud", FovS2C.FEATURE, "media");
    public static final int MAX_HELLO_CHALLENGE_BYTES = 4_096;
    public static final Identifier STATE_CHANNEL = Identifier.fromNamespaceAndPath("fugu", "state_s2c");
    public static final Identifier NOTICE_CHANNEL = Identifier.fromNamespaceAndPath("fugu", "notice_s2c");
    public static final Identifier FOV_CHANNEL = Identifier.fromNamespaceAndPath("fugu", "fov_s2c");
    public static final Identifier HELLO_CHANNEL = Identifier.fromNamespaceAndPath("fugu", "hello_c2s");
    public static final Identifier HELLO_CHALLENGE_CHANNEL = Identifier.fromNamespaceAndPath("fugu", "hello_s2c");
    private static int helloRetries;

    private CompanionNetworking() {}

    public static void register() {
        PayloadTypeRegistry.clientboundConfiguration()
                .register(HelloChallengePayload.TYPE, HelloChallengePayload.STREAM_CODEC);
        PayloadTypeRegistry.serverboundConfiguration()
                .register(HelloPayload.TYPE, HelloPayload.STREAM_CODEC);
        PayloadTypeRegistry.clientboundPlay().register(StatePayload.TYPE, StatePayload.STREAM_CODEC);
        PayloadTypeRegistry.clientboundPlay().register(NoticePayload.TYPE, NoticePayload.STREAM_CODEC);
        PayloadTypeRegistry.clientboundPlay().register(FovPayload.TYPE, FovPayload.STREAM_CODEC);
        PayloadTypeRegistry.serverboundPlay().register(HelloPayload.TYPE, HelloPayload.STREAM_CODEC);

        ClientConfigurationNetworking.registerGlobalReceiver(
                HelloChallengePayload.TYPE,
                (payload, context) -> {
                    try {
                        byte[] replyBytes = buildChallengeReplyBytes(payload.data());
                        if (replyBytes != null) {
                            context.responseSender().sendPacket(new HelloPayload(replyBytes));
                            LOG.info("Companion configuration hello challenge reply sent");
                        }
                    } catch (Exception ex) {
                        LOG.warn("Companion configuration hello challenge handling failed", ex);
                    }
                });

        ClientConfigurationConnectionEvents.START.register(
                (handler, client) -> sendConfigurationHello());

        ClientPlayNetworking.registerGlobalReceiver(
                StatePayload.TYPE,
                (payload, context) ->
                        context.client()
                                .execute(
                                        () -> {
                                            try {
                                                CompanionHudState.get().onStateBytes(payload.data());
                                            } catch (Exception ex) {
                                                LOG.debug("companion state decode failed", ex);
                                            }
                                        }));

        ClientPlayNetworking.registerGlobalReceiver(
                NoticePayload.TYPE,
                (payload, context) ->
                        context.client()
                                .execute(
                                        () -> {
                                            try {
                                                NoticeS2C notice = NoticeS2C.decode(payload.data());
                                                if ("hud_layout_open".equals(notice.noticeType())
                                                        || "hud_layout_editor".equals(notice.noticeType())) {
                                                    if (context.client().gui != null) {
                                                        context.client().gui.setScreen(
                                                                new CombatHudLayoutScreen(
                                                                        null, CombatHudLayout.HudPart.JUKEBOX_HUD));
                                                    }
                                                    return;
                                                }
                                                CompanionHudState.get().onNoticeBytes(payload.data());
                                            } catch (Exception ex) {
                                                LOG.debug("companion notice decode failed", ex);
                                            }
                                        }));

        ClientPlayNetworking.registerGlobalReceiver(
                FovPayload.TYPE,
                (payload, context) ->
                        context.client()
                                .execute(
                                        () -> {
                                            try {
                                                FovEffect.onBytes(payload.data());
                                            } catch (Exception ex) {
                                                LOG.debug("companion fov decode failed", ex);
                                            }
                                        }));

        LOG.info(
                "Companion channels: {}, {}, {}, {}, {}",
                STATE_CHANNEL,
                NOTICE_CHANNEL,
                FOV_CHANNEL,
                HELLO_CHANNEL,
                HELLO_CHALLENGE_CHANNEL);
    }

    public static HelloC2S buildHello(long serverNonce) {
        return new HelloC2S(
                ProtocolCodecs.PROTOCOL_VERSION,
                ProtocolCodecs.PROTOCOL_VERSION,
                HANDSHAKE_MOD_VERSION,
                SUPPORTED_FEATURES,
                CLIENT_CONTRACT_ID,
                serverNonce);
    }

    public static byte[] buildChallengeReplyBytes(byte[] challengeBytes) {
        if (challengeBytes == null
                || challengeBytes.length == 0
                || challengeBytes.length > MAX_HELLO_CHALLENGE_BYTES) {
            return null;
        }
        HelloS2C challenge = HelloS2C.decode(challengeBytes);
        return buildHello(challenge.nonce()).encode();
    }

    public static void sendConfigurationHello() {
        try {
            ClientConfigurationNetworking.send(new HelloPayload(buildHello(0L).encode()));
            LOG.info(
                    "Companion configuration hello sent (modVersion={}, contract={})",
                    HANDSHAKE_MOD_VERSION,
                    CLIENT_CONTRACT_ID);
        } catch (Exception ex) {
            LOG.warn("Companion configuration hello send failed", ex);
        }
    }

    public static void onPlayJoin() {
        helloRetries = 12;
        sendHello();
    }

    public static void clientTick() {
        if (helloRetries <= 0) {
            return;
        }
        helloRetries--;
        sendHello();
    }

    public static void sendHello() {
        try {
            ClientPlayNetworking.send(new HelloPayload(buildHello(0L).encode()));
        } catch (Exception ex) {
            LOG.debug("companion hello send failed", ex);
        }
    }

    public record StatePayload(byte[] data) implements CustomPacketPayload {
        public static final CustomPacketPayload.Type<StatePayload> TYPE =
                new CustomPacketPayload.Type<>(STATE_CHANNEL);

        public static final StreamCodec<FriendlyByteBuf, StatePayload> STREAM_CODEC =
                StreamCodec.of(
                        (buf, payload) -> buf.writeBytes(payload.data()),
                        buf -> new StatePayload(readRemainder(buf)));

        @Override
        public Type<? extends CustomPacketPayload> type() {
            return TYPE;
        }
    }

    public record NoticePayload(byte[] data) implements CustomPacketPayload {
        public static final CustomPacketPayload.Type<NoticePayload> TYPE =
                new CustomPacketPayload.Type<>(NOTICE_CHANNEL);

        public static final StreamCodec<FriendlyByteBuf, NoticePayload> STREAM_CODEC =
                StreamCodec.of(
                        (buf, payload) -> buf.writeBytes(payload.data()),
                        buf -> new NoticePayload(readRemainder(buf)));

        @Override
        public Type<? extends CustomPacketPayload> type() {
            return TYPE;
        }
    }

    public record FovPayload(byte[] data) implements CustomPacketPayload {
        public static final CustomPacketPayload.Type<FovPayload> TYPE =
                new CustomPacketPayload.Type<>(FOV_CHANNEL);

        public static final StreamCodec<FriendlyByteBuf, FovPayload> STREAM_CODEC =
                StreamCodec.of(
                        (buf, payload) -> buf.writeBytes(payload.data()),
                        buf -> new FovPayload(readRemainder(buf)));

        @Override
        public Type<? extends CustomPacketPayload> type() {
            return TYPE;
        }
    }

    public record HelloPayload(byte[] data) implements CustomPacketPayload {
        public static final CustomPacketPayload.Type<HelloPayload> TYPE =
                new CustomPacketPayload.Type<>(HELLO_CHANNEL);

        public static final StreamCodec<FriendlyByteBuf, HelloPayload> STREAM_CODEC =
                StreamCodec.of(
                        (buf, payload) -> buf.writeBytes(payload.data()),
                        buf -> new HelloPayload(readBounded(buf, MAX_HELLO_CHALLENGE_BYTES)));

        @Override
        public Type<? extends CustomPacketPayload> type() {
            return TYPE;
        }
    }

    public record HelloChallengePayload(byte[] data) implements CustomPacketPayload {
        public static final CustomPacketPayload.Type<HelloChallengePayload> TYPE =
                new CustomPacketPayload.Type<>(HELLO_CHALLENGE_CHANNEL);

        public static final StreamCodec<FriendlyByteBuf, HelloChallengePayload> STREAM_CODEC =
                StreamCodec.of(
                        (buf, payload) -> buf.writeBytes(payload.data()),
                        buf -> new HelloChallengePayload(readBounded(buf, MAX_HELLO_CHALLENGE_BYTES)));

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

    private static byte[] readBounded(FriendlyByteBuf buf, int maxBytes) {
        int readable = buf.readableBytes();
        if (readable <= 0) {
            return new byte[0];
        }
        if (readable > maxBytes) {
            buf.skipBytes(readable);
            return new byte[0];
        }
        byte[] out = new byte[readable];
        buf.readBytes(out);
        return out;
    }
}
