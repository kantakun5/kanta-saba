package dev.fugu.companion.fabric.client.boss;

import dev.fugu.companion.client.boss.HuntLobbyClientState;
import dev.fugu.companion.client.boss.HuntLobbyProtocolCodec;
import dev.fugu.companion.client.boss.HuntLobbySnapshot;
import net.fabricmc.fabric.api.client.networking.v1.ClientPlayNetworking;
import net.fabricmc.fabric.api.networking.v1.PayloadTypeRegistry;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.network.FriendlyByteBuf;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.network.protocol.common.custom.CustomPacketPayload;
import net.minecraft.resources.Identifier;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Fabric networking for {@code fugu:hunt_lobby_s2c} ({@code FHL1} v1) and
 * {@code fugu:hunt_lobby_c2s} ({@code FHA1} v1).
 */
public final class HuntLobbyNetworking {
    private static final Logger LOG = LoggerFactory.getLogger("fugu-companion");
    public static final Identifier HUNT_LOBBY_S2C_CHANNEL =
            Identifier.fromNamespaceAndPath("fugu", "hunt_lobby_s2c");
    public static final Identifier HUNT_LOBBY_C2S_CHANNEL =
            Identifier.fromNamespaceAndPath("fugu", "hunt_lobby_c2s");

    private HuntLobbyNetworking() {}

    public static void register() {
        PayloadTypeRegistry.clientboundPlay()
                .register(HuntLobbySnapshotPayload.TYPE, HuntLobbySnapshotPayload.STREAM_CODEC);
        PayloadTypeRegistry.serverboundPlay()
                .register(HuntLobbyActionPayload.TYPE, HuntLobbyActionPayload.STREAM_CODEC);

        ClientPlayNetworking.registerGlobalReceiver(
                HuntLobbySnapshotPayload.TYPE,
                (payload, context) ->
                        context.client()
                                .execute(
                                        () -> {
                                            try {
                                                HuntLobbySnapshot snap =
                                                        HuntLobbyClientState.get()
                                                                .onSnapshotBytes(payload.data());
                                                handleSnapshot(context.client(), snap);
                                            } catch (Exception ex) {
                                                LOG.debug("hunt_lobby_s2c decode failed", ex);
                                            }
                                        }));

        LOG.info(
                "Hunt lobby channels: {}, {}",
                HUNT_LOBBY_S2C_CHANNEL,
                HUNT_LOBBY_C2S_CHANNEL);
    }

    private static void handleSnapshot(Minecraft client, HuntLobbySnapshot snap) {
        if (client == null || client.gui == null || snap == null) {
            return;
        }
        Screen active = client.gui.screen();
        if (snap.open()) {
            if (active instanceof HuntLobbyScreen lobby) {
                lobby.onSnapshotUpdated(snap);
            } else {
                client.gui.setScreen(new HuntLobbyScreen(null));
            }
            return;
        }
        if (active instanceof HuntLobbyScreen lobby) {
            lobby.markServerClosed();
            client.gui.setScreen(null);
        }
    }

    public static boolean canSend() {
        Minecraft client = Minecraft.getInstance();
        return client != null
                && client.getConnection() != null
                && ClientPlayNetworking.canSend(HuntLobbyActionPayload.TYPE);
    }

    public static void sendAction(String action) {
        if (action == null || action.isBlank()) {
            return;
        }
        if (!canSend()) {
            LOG.debug("hunt_lobby_c2s not sendable yet; dropping {}", action);
            return;
        }
        try {
            byte[] encoded = HuntLobbyProtocolCodec.encodeC2s(action);
            ClientPlayNetworking.send(new HuntLobbyActionPayload(encoded));
        } catch (Exception ex) {
            LOG.debug("hunt_lobby_c2s send failed: {}", action, ex);
        }
    }

    public static void clearState(Minecraft client) {
        HuntLobbyClientState.get().clear();
        if (client != null
                && client.gui != null
                && client.gui.screen() instanceof HuntLobbyScreen lobby) {
            lobby.markServerClosed();
            client.gui.setScreen(null);
        }
    }

    public record HuntLobbySnapshotPayload(byte[] data) implements CustomPacketPayload {
        public static final CustomPacketPayload.Type<HuntLobbySnapshotPayload> TYPE =
                new CustomPacketPayload.Type<>(HUNT_LOBBY_S2C_CHANNEL);

        public static final StreamCodec<FriendlyByteBuf, HuntLobbySnapshotPayload> STREAM_CODEC =
                StreamCodec.of(
                        (buf, payload) -> buf.writeBytes(payload.data()),
                        buf -> new HuntLobbySnapshotPayload(readRemainder(buf)));

        @Override
        public Type<? extends CustomPacketPayload> type() {
            return TYPE;
        }
    }

    public record HuntLobbyActionPayload(byte[] data) implements CustomPacketPayload {
        public static final CustomPacketPayload.Type<HuntLobbyActionPayload> TYPE =
                new CustomPacketPayload.Type<>(HUNT_LOBBY_C2S_CHANNEL);

        public static final StreamCodec<FriendlyByteBuf, HuntLobbyActionPayload> STREAM_CODEC =
                StreamCodec.of(
                        (buf, payload) -> buf.writeBytes(payload.data()),
                        buf -> new HuntLobbyActionPayload(readRemainder(buf)));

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
