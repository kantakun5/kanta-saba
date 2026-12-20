package dev.fugu.companion.fabric.client.alchemy;

import dev.fugu.companion.client.alchemy.AlchemyAction;
import dev.fugu.companion.client.alchemy.AlchemyClientState;
import dev.fugu.companion.client.alchemy.AlchemyProtocolCodec;
import dev.fugu.companion.client.alchemy.AlchemySnapshot;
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
 * Networking for {@code fugu:alchemy_s2c} ({@code FAL1} v1) and {@code fugu:alchemy_c2s} ({@code FAK1} v1).
 */
public final class AlchemyNetworking {
    private static final Logger LOG = LoggerFactory.getLogger("fugu-companion");
    public static final Identifier ALCHEMY_S2C_CHANNEL =
            Identifier.fromNamespaceAndPath("fugu", "alchemy_s2c");
    public static final Identifier ALCHEMY_C2S_CHANNEL =
            Identifier.fromNamespaceAndPath("fugu", "alchemy_c2s");

    private AlchemyNetworking() {}

    public static void register() {
        PayloadTypeRegistry.clientboundPlay()
                .register(AlchemySnapshotPayload.TYPE, AlchemySnapshotPayload.STREAM_CODEC);
        PayloadTypeRegistry.serverboundPlay()
                .register(AlchemyActionPayload.TYPE, AlchemyActionPayload.STREAM_CODEC);

        ClientPlayNetworking.registerGlobalReceiver(
                AlchemySnapshotPayload.TYPE,
                (payload, context) ->
                        context.client()
                                .execute(
                                        () -> {
                                            try {
                                                AlchemySnapshot snap =
                                                        AlchemyClientState.get()
                                                                .onSnapshotBytes(payload.data());
                                                Minecraft client = context.client();
                                                if (snap.open()) {
                                                    Screen active = client.gui.screen();
                                                    if (active instanceof FuguAlchemyScreen screen) {
                                                        screen.onSnapshotUpdated(snap);
                                                    } else if (active == null
                                                            || active instanceof AbstractContainerScreen<?>) {
                                                        if (AlchemyClientState.get()
                                                                .isAutoOpenSuppressed(System.nanoTime())) {
                                                            LOG.debug(
                                                                    "Ignoring in-flight alchemy_s2c(open=true) during local close cooldown seq={}",
                                                                    snap.seq());
                                                            return;
                                                        }
                                                        if (active instanceof AbstractContainerScreen<?> containerScreen) {
                                                            if (client.player != null
                                                                    && client.player.containerMenu == containerScreen.getMenu()) {
                                                                client.player.closeContainer();
                                                                client.gui.setScreen(new FuguAlchemyScreen(null));
                                                            }
                                                        } else {
                                                            client.gui.setScreen(new FuguAlchemyScreen(null));
                                                        }
                                                    }
                                                } else if (client.gui.screen()
                                                        instanceof FuguAlchemyScreen screen) {
                                                    screen.markServerClosed();
                                                    client.gui.setScreen(null);
                                                }
                                            } catch (Exception ex) {
                                                LOG.debug("alchemy_s2c decode failed", ex);
                                            }
                                        }));

        LOG.info("Alchemy channels: {}, {}", ALCHEMY_S2C_CHANNEL, ALCHEMY_C2S_CHANNEL);
    }

    public static boolean canSend() {
        Minecraft client = Minecraft.getInstance();
        return client != null
                && client.getConnection() != null
                && ClientPlayNetworking.canSend(AlchemyActionPayload.TYPE);
    }

    public static boolean sendAction(AlchemyAction action) {
        if (action == null || !action.isValid()) {
            LOG.debug("Rejecting invalid alchemy_c2s action: {}", action);
            return false;
        }
        if (!canSend()) {
            LOG.debug("alchemy_c2s not sendable yet; dropping {}", action);
            return false;
        }
        try {
            byte[] encoded = AlchemyProtocolCodec.encodeActionC2S(action);
            ClientPlayNetworking.send(new AlchemyActionPayload(encoded));
            return true;
        } catch (Exception ex) {
            LOG.debug("alchemy_c2s send failed: {}", action, ex);
            return false;
        }
    }

    public static boolean open(String tab) {
        AlchemyClientState.get().clearCloseSuppression();
        return sendAction(AlchemyAction.open(tab));
    }

    public static boolean switchTab(String tab) {
        return sendAction(AlchemyAction.switchTab(tab));
    }

    public static boolean select(String targetId) {
        return sendAction(AlchemyAction.select(targetId));
    }

    public static boolean brewFugu(String targetId) {
        return sendAction(AlchemyAction.brewFugu(targetId));
    }

    public static boolean brewVanilla(String targetId, String modifier) {
        return sendAction(AlchemyAction.brewVanilla(targetId, modifier));
    }

    public static boolean clearEffect(String targetId) {
        return sendAction(AlchemyAction.clearEffect(targetId));
    }

    public static boolean clearAll() {
        return sendAction(AlchemyAction.clearAll());
    }

    public static boolean toggleMinigame() {
        return sendAction(AlchemyAction.toggleMinigame());
    }

    public static boolean stirNearby() {
        return sendAction(AlchemyAction.stirNearby());
    }

    public static boolean refundNearby() {
        return sendAction(AlchemyAction.refundNearby());
    }

    public static boolean close() {
        return sendAction(AlchemyAction.close());
    }

    public record AlchemySnapshotPayload(byte[] data) implements CustomPacketPayload {
        public static final CustomPacketPayload.Type<AlchemySnapshotPayload> TYPE =
                new CustomPacketPayload.Type<>(ALCHEMY_S2C_CHANNEL);

        public static final StreamCodec<FriendlyByteBuf, AlchemySnapshotPayload> STREAM_CODEC =
                StreamCodec.of(
                        (buf, payload) -> buf.writeBytes(payload.data()),
                        buf -> new AlchemySnapshotPayload(readRemainder(buf)));

        @Override
        public Type<? extends CustomPacketPayload> type() {
            return TYPE;
        }
    }

    public record AlchemyActionPayload(byte[] data) implements CustomPacketPayload {
        public static final CustomPacketPayload.Type<AlchemyActionPayload> TYPE =
                new CustomPacketPayload.Type<>(ALCHEMY_C2S_CHANNEL);

        public static final StreamCodec<FriendlyByteBuf, AlchemyActionPayload> STREAM_CODEC =
                StreamCodec.of(
                        (buf, payload) -> buf.writeBytes(payload.data()),
                        buf -> new AlchemyActionPayload(readRemainder(buf)));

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
