package dev.fugu.companion.fabric.client.signshop;

import dev.fugu.companion.client.signshop.SignShopAction;
import dev.fugu.companion.client.signshop.SignShopClientState;
import dev.fugu.companion.client.signshop.SignShopProtocolCodec;
import dev.fugu.companion.client.signshop.SignShopSnapshot;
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

/** Networking for {@code fugu:signshop_s2c} ({@code FSS1} v1) and {@code fugu:signshop_c2s} ({@code FSA1} v1). */
public final class SignShopNetworking {
    private static final Logger LOG = LoggerFactory.getLogger("fugu-companion");
    public static final Identifier S2C_CHANNEL =
            Identifier.fromNamespaceAndPath("fugu", "signshop_s2c");
    public static final Identifier C2S_CHANNEL =
            Identifier.fromNamespaceAndPath("fugu", "signshop_c2s");

    private SignShopNetworking() {}

    public static void register() {
        PayloadTypeRegistry.clientboundPlay()
                .register(SignShopSnapshotPayload.TYPE, SignShopSnapshotPayload.STREAM_CODEC);
        PayloadTypeRegistry.serverboundPlay()
                .register(SignShopActionPayload.TYPE, SignShopActionPayload.STREAM_CODEC);

        ClientPlayNetworking.registerGlobalReceiver(
                SignShopSnapshotPayload.TYPE,
                (payload, context) ->
                        context.client()
                                .execute(
                                        () -> {
                                            try {
                                                SignShopSnapshot snap =
                                                        SignShopClientState.get()
                                                                .onSnapshotBytes(payload.data());
                                                Minecraft client = context.client();
                                                Screen active = client.gui.screen();
                                                if (snap.open()) {
                                                    if (client.level == null || client.player == null) {
                                                        return;
                                                    }
                                                    if (active instanceof SignShopScreen screen) {
                                                        screen.onSnapshotUpdated(snap);
                                                    } else if (active == null
                                                            || active instanceof AbstractContainerScreen<?>
                                                            || active.getClass().getName().contains("Hub")) {
                                                        if (active instanceof AbstractContainerScreen<?>) {
                                                            active.onClose();
                                                        }
                                                        client.gui.setScreen(new SignShopScreen(null));
                                                    }
                                                } else if (active instanceof SignShopScreen screen) {
                                                    screen.markServerClosed();
                                                    client.gui.setScreen(null);
                                                }
                                            } catch (Exception ex) {
                                                LOG.debug("signshop_s2c decode failed", ex);
                                            }
                                        }));

        LOG.info("SignShop channels: {}, {}", S2C_CHANNEL, C2S_CHANNEL);
    }

    public static boolean canSend() {
        Minecraft client = Minecraft.getInstance();
        return client != null
                && client.getConnection() != null
                && ClientPlayNetworking.canSend(SignShopActionPayload.TYPE);
    }

    public static boolean sendAction(SignShopAction action) {
        if (action == null || !action.isValid()) {
            LOG.debug("Rejecting invalid signshop_c2s action: {}", action);
            return false;
        }
        if (!canSend()) {
            LOG.debug("signshop_c2s not sendable yet; dropping {}", action.action());
            return false;
        }
        try {
            byte[] encoded = SignShopProtocolCodec.encodeActionC2S(action);
            ClientPlayNetworking.send(new SignShopActionPayload(encoded));
            return true;
        } catch (Exception ex) {
            LOG.debug("signshop_c2s send failed: {}", action.action(), ex);
            return false;
        }
    }

    public static boolean openTab(String tab) {
        return sendAction(SignShopAction.openTab(tab));
    }

    public static boolean queryUpdate(String filter, String sort, String query, int page) {
        return sendAction(SignShopAction.queryUpdate(filter, sort, query, page));
    }

    public static boolean tradeRemote(
            String shopId, int quantity, String expectedTermsToken, boolean confirmed) {
        return sendAction(
                SignShopAction.tradeRemote(shopId, quantity, expectedTermsToken, confirmed));
    }

    public static boolean locateShop(String shopId) {
        return sendAction(SignShopAction.locateShop(shopId));
    }

    public static boolean manageSelect(String shopId) {
        return sendAction(SignShopAction.manageSelect(shopId));
    }

    public static boolean manageSave(
            String shopId, String shopMode, String pricingMode, long priceMinor) {
        return sendAction(SignShopAction.manageSave(shopId, shopMode, pricingMode, priceMinor));
    }

    public static boolean manageSwapHand(String shopId) {
        return sendAction(SignShopAction.manageSwapHand(shopId));
    }

    public static boolean manageDelete(String shopId, boolean confirmed) {
        return sendAction(SignShopAction.manageDelete(shopId, confirmed));
    }

    public static boolean createConfirm(
            String worldName,
            int cx,
            int cy,
            int cz,
            String shopMode,
            String pricingMode,
            long priceMinor) {
        return sendAction(
                SignShopAction.createConfirm(worldName, cx, cy, cz, shopMode, pricingMode, priceMinor));
    }

    public static boolean openClassic() {
        return sendAction(SignShopAction.openClassic());
    }

    public static boolean close() {
        return sendAction(SignShopAction.close());
    }

    public record SignShopSnapshotPayload(byte[] data) implements CustomPacketPayload {
        public static final CustomPacketPayload.Type<SignShopSnapshotPayload> TYPE =
                new CustomPacketPayload.Type<>(S2C_CHANNEL);

        public static final StreamCodec<FriendlyByteBuf, SignShopSnapshotPayload> STREAM_CODEC =
                StreamCodec.of(
                        (buf, payload) -> buf.writeBytes(payload.data()),
                        buf -> new SignShopSnapshotPayload(readRemainder(buf)));

        @Override
        public Type<? extends CustomPacketPayload> type() {
            return TYPE;
        }
    }

    public record SignShopActionPayload(byte[] data) implements CustomPacketPayload {
        public static final CustomPacketPayload.Type<SignShopActionPayload> TYPE =
                new CustomPacketPayload.Type<>(C2S_CHANNEL);

        public static final StreamCodec<FriendlyByteBuf, SignShopActionPayload> STREAM_CODEC =
                StreamCodec.of(
                        (buf, payload) -> buf.writeBytes(payload.data()),
                        buf -> new SignShopActionPayload(readRemainder(buf)));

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
