package dev.fugu.companion.fabric.client.lounge;

import dev.fugu.companion.client.lounge.LoungeAction;
import dev.fugu.companion.client.lounge.LoungeClientState;
import dev.fugu.companion.client.lounge.LoungeProtocolCodec;
import dev.fugu.companion.client.lounge.LoungeSnapshot;
import dev.fugu.companion.client.lounge.RouletteAction;
import dev.fugu.companion.client.lounge.RouletteClientState;
import dev.fugu.companion.client.lounge.RouletteProtocolCodec;
import dev.fugu.companion.client.lounge.RouletteSnapshot;
import java.util.Locale;
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientLevelEvents;
import net.fabricmc.fabric.api.client.networking.v1.ClientPlayConnectionEvents;
import net.fabricmc.fabric.api.client.networking.v1.ClientPlayNetworking;
import net.fabricmc.fabric.api.networking.v1.PayloadTypeRegistry;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.client.gui.screens.inventory.AbstractContainerScreen;
import net.minecraft.network.FriendlyByteBuf;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.network.protocol.common.custom.CustomPacketPayload;
import net.minecraft.resources.Identifier;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Fabric networking for {@code fugu:lounge_s2c} ({@code FLG1} v1) and {@code fugu:lounge_c2s}
 * ({@code FLA1} v1).
 */
public final class LoungeNetworking {
    private static final Logger LOG = LoggerFactory.getLogger("fugu-companion");
    public static final Identifier LOUNGE_S2C_CHANNEL =
            Identifier.fromNamespaceAndPath("fugu", "lounge_s2c");
    public static final Identifier LOUNGE_C2S_CHANNEL =
            Identifier.fromNamespaceAndPath("fugu", "lounge_c2s");
    public static final Identifier LOUNGE_ROULETTE_S2C_CHANNEL =
            Identifier.fromNamespaceAndPath("fugu", "lounge_roulette_s2c");
    public static final Identifier LOUNGE_ROULETTE_C2S_CHANNEL =
            Identifier.fromNamespaceAndPath("fugu", "lounge_roulette_c2s");

    private LoungeNetworking() {}

    public static void register() {
        PayloadTypeRegistry.clientboundPlay()
                .register(LoungeSnapshotPayload.TYPE, LoungeSnapshotPayload.STREAM_CODEC);
        PayloadTypeRegistry.serverboundPlay()
                .register(LoungeActionPayload.TYPE, LoungeActionPayload.STREAM_CODEC);
        PayloadTypeRegistry.clientboundPlay()
                .register(RouletteSnapshotPayload.TYPE, RouletteSnapshotPayload.STREAM_CODEC);
        PayloadTypeRegistry.serverboundPlay()
                .register(RouletteActionPayload.TYPE, RouletteActionPayload.STREAM_CODEC);

        ClientPlayNetworking.registerGlobalReceiver(
                LoungeSnapshotPayload.TYPE,
                (payload, context) ->
                        context.client()
                                .execute(
                                        () -> {
                                            try {
                                                LoungeSnapshot snap =
                                                        LoungeClientState.get()
                                                                .onSnapshotBytes(payload.data());
                                                handleSnapshot(context.client(), snap);
                                            } catch (Exception ex) {
                                                LOG.debug("lounge_s2c decode failed", ex);
                                            }
                                        }));

        ClientPlayNetworking.registerGlobalReceiver(
                RouletteSnapshotPayload.TYPE,
                (payload, context) ->
                        context.client()
                                .execute(
                                        () -> {
                                            try {
                                                RouletteSnapshot snap =
                                                        RouletteClientState.get()
                                                                .onSnapshotBytes(payload.data());
                                                handleRouletteSnapshot(context.client(), snap);
                                            } catch (Exception ex) {
                                                LOG.debug("lounge_roulette_s2c decode failed", ex);
                                            }
                                        }));

        ClientPlayConnectionEvents.DISCONNECT.register(
                (handler, client) -> {
                    if (client != null) {
                        client.execute(() -> clearRouletteOnLeave(client));
                    } else {
                        RouletteClientState.get().clear();
                    }
                });
        ClientLevelEvents.AFTER_CLIENT_LEVEL_CHANGE.register(
                (client, level) -> clearRouletteOnLeave(client));

        LOG.info(
                "Lounge channels: {}, {}, {}, {}",
                LOUNGE_S2C_CHANNEL,
                LOUNGE_C2S_CHANNEL,
                LOUNGE_ROULETTE_S2C_CHANNEL,
                LOUNGE_ROULETTE_C2S_CHANNEL);
    }

    private static void clearRouletteOnLeave(Minecraft client) {
        RouletteClientState.get().clear();
        if (client != null
                && client.gui != null
                && client.gui.screen() instanceof FuguRouletteScreen screen) {
            screen.markServerClosed();
            client.gui.setScreen(null);
        }
    }

    private static void handleSnapshot(Minecraft client, LoungeSnapshot snap) {
        if (client == null || snap == null) {
            return;
        }
        Screen active = client.gui.screen();
        if (!snap.open()) {
            if (active instanceof FuguLoungeScreen loungeScreen) {
                String curId = loungeScreen.currentSnapshot().installId();
                if (snap.installId().isEmpty() || snap.installId().equals(curId)) {
                    loungeScreen.markServerClosed();
                    client.gui.setScreen(null);
                }
            } else if (active instanceof FuguCardTableScreen tableScreen) {
                String curId = tableScreen.currentSnapshot().installId();
                if (snap.installId().isEmpty() || snap.installId().equals(curId)) {
                    tableScreen.markServerClosed();
                    client.gui.setScreen(null);
                }
            }
            return;
        }

        String kind = snap.screenKind().trim().toUpperCase(Locale.ROOT);
        if ("LAUNCHER".equals(kind)) {
            if (active instanceof FuguLoungeScreen loungeScreen) {
                loungeScreen.onSnapshotUpdated(snap);
            } else if (active instanceof FuguCardTableScreen tableScreen) {
                tableScreen.markServerClosed();
                client.gui.setScreen(new FuguLoungeScreen(null));
            } else if (active instanceof FuguRouletteScreen rouletteScreen) {
                rouletteScreen.markServerClosed();
                client.gui.setScreen(new FuguLoungeScreen(null));
            } else if (active == null || active instanceof AbstractContainerScreen<?>) {
                client.gui.setScreen(new FuguLoungeScreen(null));
            }
            return;
        }

        if ("CARD_TABLE".equals(kind) || "POKER_TABLE".equals(kind) || "TABLE".equals(kind)) {
            if (active instanceof FuguCardTableScreen tableScreen) {
                tableScreen.onSnapshotUpdated(snap);
            } else if (active instanceof FuguLoungeScreen loungeScreen) {
                loungeScreen.markServerClosed();
                client.gui.setScreen(new FuguCardTableScreen(null));
            } else if (active == null || active instanceof AbstractContainerScreen<?>) {
                client.gui.setScreen(new FuguCardTableScreen(null));
            }
        }
    }

    private static void handleRouletteSnapshot(Minecraft client, RouletteSnapshot snap) {
        if (client == null || snap == null) {
            return;
        }
        Screen active = client.gui.screen();
        if (!snap.open()) {
            if (active instanceof FuguRouletteScreen rouletteScreen) {
                String curId = rouletteScreen.currentSnapshot().installId();
                if (snap.installId().isEmpty() || snap.installId().equals(curId)) {
                    rouletteScreen.markServerClosed();
                    client.gui.setScreen(null);
                }
            }
            return;
        }

        if (active instanceof FuguRouletteScreen rouletteScreen) {
            rouletteScreen.onSnapshotUpdated(snap);
        } else if (active instanceof FuguLoungeScreen loungeScreen) {
            loungeScreen.markServerClosed();
            client.gui.setScreen(new FuguRouletteScreen(null));
        } else if (active == null || active instanceof AbstractContainerScreen<?>) {
            client.gui.setScreen(new FuguRouletteScreen(null));
        }
    }

    public static boolean canSend() {
        Minecraft client = Minecraft.getInstance();
        return client != null
                && client.getConnection() != null
                && ClientPlayNetworking.canSend(LoungeActionPayload.TYPE);
    }

    public static boolean sendAction(LoungeAction action) {
        if (action == null || !action.isValid()) {
            LOG.debug("Rejecting invalid lounge_c2s action: {}", action);
            return false;
        }
        if (!canSend()) {
            LOG.debug("lounge_c2s not sendable yet; dropping {}", action);
            return false;
        }
        try {
            byte[] encoded = LoungeProtocolCodec.encodeActionC2S(action);
            ClientPlayNetworking.send(new LoungeActionPayload(encoded));
            return true;
        } catch (Exception ex) {
            LOG.debug("lounge_c2s send failed: {}", action, ex);
            return false;
        }
    }

    public static boolean canSendRoulette() {
        Minecraft client = Minecraft.getInstance();
        return client != null
                && client.getConnection() != null
                && ClientPlayNetworking.canSend(RouletteActionPayload.TYPE);
    }

    public static boolean sendRouletteAction(RouletteAction action) {
        if (action == null || !action.isValid()) {
            LOG.debug("Rejecting invalid lounge_roulette_c2s action: {}", action);
            return false;
        }
        if (!canSendRoulette()) {
            LOG.debug("lounge_roulette_c2s not sendable yet; dropping {}", action);
            return false;
        }
        try {
            byte[] encoded = RouletteProtocolCodec.encodeActionC2S(action);
            ClientPlayNetworking.send(new RouletteActionPayload(encoded));
            return true;
        } catch (Exception ex) {
            LOG.debug("lounge_roulette_c2s send failed: {}", action, ex);
            return false;
        }
    }

    public record RouletteSnapshotPayload(byte[] data) implements CustomPacketPayload {
        public static final CustomPacketPayload.Type<RouletteSnapshotPayload> TYPE =
                new CustomPacketPayload.Type<>(LOUNGE_ROULETTE_S2C_CHANNEL);

        public static final StreamCodec<FriendlyByteBuf, RouletteSnapshotPayload> STREAM_CODEC =
                StreamCodec.of(
                        (buf, payload) -> buf.writeBytes(payload.data()),
                        buf -> new RouletteSnapshotPayload(readRemainder(buf)));

        @Override
        public Type<? extends CustomPacketPayload> type() {
            return TYPE;
        }
    }

    public record RouletteActionPayload(byte[] data) implements CustomPacketPayload {
        public static final CustomPacketPayload.Type<RouletteActionPayload> TYPE =
                new CustomPacketPayload.Type<>(LOUNGE_ROULETTE_C2S_CHANNEL);

        public static final StreamCodec<FriendlyByteBuf, RouletteActionPayload> STREAM_CODEC =
                StreamCodec.of(
                        (buf, payload) -> buf.writeBytes(payload.data()),
                        buf -> new RouletteActionPayload(readRemainder(buf)));

        @Override
        public Type<? extends CustomPacketPayload> type() {
            return TYPE;
        }
    }

    public record LoungeSnapshotPayload(byte[] data) implements CustomPacketPayload {
        public static final CustomPacketPayload.Type<LoungeSnapshotPayload> TYPE =
                new CustomPacketPayload.Type<>(LOUNGE_S2C_CHANNEL);

        public static final StreamCodec<FriendlyByteBuf, LoungeSnapshotPayload> STREAM_CODEC =
                StreamCodec.of(
                        (buf, payload) -> buf.writeBytes(payload.data()),
                        buf -> new LoungeSnapshotPayload(readRemainder(buf)));

        @Override
        public Type<? extends CustomPacketPayload> type() {
            return TYPE;
        }
    }

    public record LoungeActionPayload(byte[] data) implements CustomPacketPayload {
        public static final CustomPacketPayload.Type<LoungeActionPayload> TYPE =
                new CustomPacketPayload.Type<>(LOUNGE_C2S_CHANNEL);

        public static final StreamCodec<FriendlyByteBuf, LoungeActionPayload> STREAM_CODEC =
                StreamCodec.of(
                        (buf, payload) -> buf.writeBytes(payload.data()),
                        buf -> new LoungeActionPayload(readRemainder(buf)));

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
