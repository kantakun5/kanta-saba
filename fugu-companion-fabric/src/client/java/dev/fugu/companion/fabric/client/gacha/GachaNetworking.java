package dev.fugu.companion.fabric.client.gacha;

import dev.fugu.companion.client.gacha.GachaAction;
import dev.fugu.companion.client.gacha.GachaClientState;
import dev.fugu.companion.client.gacha.GachaProtocolCodec;
import dev.fugu.companion.client.gacha.GachaSnapshot;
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
 * Networking for {@code fugu:gacha_s2c} ({@code FGC1} v1) and {@code fugu:gacha_c2s} ({@code FGK1} v1).
 */
public final class GachaNetworking {
    private static final Logger LOG = LoggerFactory.getLogger("fugu-companion");
    public static final Identifier GACHA_S2C_CHANNEL =
            Identifier.fromNamespaceAndPath("fugu", "gacha_s2c");
    public static final Identifier GACHA_C2S_CHANNEL =
            Identifier.fromNamespaceAndPath("fugu", "gacha_c2s");

    private GachaNetworking() {}

    public static void register() {
        PayloadTypeRegistry.clientboundPlay()
                .register(GachaSnapshotPayload.TYPE, GachaSnapshotPayload.STREAM_CODEC);
        PayloadTypeRegistry.serverboundPlay()
                .register(GachaActionPayload.TYPE, GachaActionPayload.STREAM_CODEC);

        ClientPlayNetworking.registerGlobalReceiver(
                GachaSnapshotPayload.TYPE,
                (payload, context) ->
                        context.client()
                                .execute(
                                        () -> {
                                            try {
                                                GachaSnapshot snap =
                                                        GachaClientState.get()
                                                                .onSnapshotBytes(payload.data());
                                                Minecraft client = context.client();
                                                if (snap.open()) {
                                                    Screen active = client.gui.screen();
                                                    if (active instanceof FuguGachaScreen screen) {
                                                        screen.onSnapshotUpdated(snap);
                                                    } else if (active == null
                                                            || active instanceof AbstractContainerScreen<?>) {
                                                        if (active instanceof AbstractContainerScreen<?>) {
                                                            active.onClose();
                                                        }
                                                        client.gui.setScreen(new FuguGachaScreen(null));
                                                    }
                                                } else if (client.gui.screen()
                                                        instanceof FuguGachaScreen screen) {
                                                    screen.markServerClosed();
                                                    client.gui.setScreen(null);
                                                }
                                            } catch (Exception ex) {
                                                LOG.debug("gacha_s2c decode failed", ex);
                                            }
                                        }));

        LOG.info("Gacha channels: {}, {}", GACHA_S2C_CHANNEL, GACHA_C2S_CHANNEL);
    }

    public static boolean canSend() {
        Minecraft client = Minecraft.getInstance();
        return client != null
                && client.getConnection() != null
                && ClientPlayNetworking.canSend(GachaActionPayload.TYPE);
    }

    public static boolean sendAction(GachaAction action) {
        if (action == null || !action.isValid()) {
            LOG.debug("Rejecting invalid gacha_c2s action: {}", action);
            return false;
        }
        if (!canSend()) {
            LOG.debug("gacha_c2s not sendable yet; dropping {}", action);
            return false;
        }
        try {
            byte[] encoded = GachaProtocolCodec.encodeActionC2S(action);
            ClientPlayNetworking.send(new GachaActionPayload(encoded));
            return true;
        } catch (Exception ex) {
            LOG.debug("gacha_c2s send failed: {}", action, ex);
            return false;
        }
    }

    public static boolean open(String rarity) {
        return sendAction(GachaAction.open(rarity));
    }

    public static boolean selectRarity(String rarity) {
        return sendAction(GachaAction.selectRarity(rarity));
    }

    public static boolean pullCoin() {
        return sendAction(GachaAction.pullCoin());
    }

    public static boolean openTicket(String rarity) {
        return sendAction(GachaAction.openTicket(rarity));
    }

    public static boolean openMulti(String rarity, int count) {
        return sendAction(GachaAction.openMulti(rarity, count));
    }

    public static boolean buyTicket(int count) {
        return sendAction(GachaAction.buyTicket(count));
    }

    public static boolean claim() {
        return sendAction(GachaAction.claim());
    }

    public static boolean resume() {
        return sendAction(GachaAction.resume());
    }

    public static boolean classic() {
        return sendAction(GachaAction.classic());
    }

    public static boolean close() {
        return sendAction(GachaAction.close());
    }

    public static boolean reroll(String mode) {
        return sendAction(GachaAction.reroll(mode));
    }

    public record GachaSnapshotPayload(byte[] data) implements CustomPacketPayload {
        public static final CustomPacketPayload.Type<GachaSnapshotPayload> TYPE =
                new CustomPacketPayload.Type<>(GACHA_S2C_CHANNEL);

        public static final StreamCodec<FriendlyByteBuf, GachaSnapshotPayload> STREAM_CODEC =
                StreamCodec.of(
                        (buf, payload) -> buf.writeBytes(payload.data()),
                        buf -> new GachaSnapshotPayload(readRemainder(buf)));

        @Override
        public Type<? extends CustomPacketPayload> type() {
            return TYPE;
        }
    }

    public record GachaActionPayload(byte[] data) implements CustomPacketPayload {
        public static final CustomPacketPayload.Type<GachaActionPayload> TYPE =
                new CustomPacketPayload.Type<>(GACHA_C2S_CHANNEL);

        public static final StreamCodec<FriendlyByteBuf, GachaActionPayload> STREAM_CODEC =
                StreamCodec.of(
                        (buf, payload) -> buf.writeBytes(payload.data()),
                        buf -> new GachaActionPayload(readRemainder(buf)));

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
