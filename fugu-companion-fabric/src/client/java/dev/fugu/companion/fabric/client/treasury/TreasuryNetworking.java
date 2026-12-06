package dev.fugu.companion.fabric.client.treasury;

import dev.fugu.companion.client.treasury.TreasuryAction;
import dev.fugu.companion.client.treasury.TreasuryClientState;
import dev.fugu.companion.client.treasury.TreasuryProtocolCodec;
import dev.fugu.companion.client.treasury.TreasurySnapshot;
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

/** Networking for {@code fugu:treasury_s2c} ({@code FTR1} v1) and {@code fugu:treasury_c2s} ({@code FTA1} v1). */
public final class TreasuryNetworking {
    private static final Logger LOG = LoggerFactory.getLogger("fugu-companion");
    public static final Identifier S2C_CHANNEL =
            Identifier.fromNamespaceAndPath("fugu", "treasury_s2c");
    public static final Identifier C2S_CHANNEL =
            Identifier.fromNamespaceAndPath("fugu", "treasury_c2s");

    private TreasuryNetworking() {}

    public static void register() {
        PayloadTypeRegistry.clientboundPlay()
                .register(TreasurySnapshotPayload.TYPE, TreasurySnapshotPayload.STREAM_CODEC);
        PayloadTypeRegistry.serverboundPlay()
                .register(TreasuryActionPayload.TYPE, TreasuryActionPayload.STREAM_CODEC);

        ClientPlayNetworking.registerGlobalReceiver(
                TreasurySnapshotPayload.TYPE,
                (payload, context) ->
                        context.client()
                                .execute(
                                        () -> {
                                            try {
                                                TreasurySnapshot snap =
                                                        TreasuryClientState.get()
                                                                .onSnapshotBytes(payload.data());
                                                Minecraft client = context.client();
                                                Screen active = client.gui.screen();
                                                if (snap.open()) {
                                                    if (client.level == null || client.player == null) {
                                                        return;
                                                    }
                                                    if (active instanceof TreasuryTaxScreen screen) {
                                                        screen.onSnapshotUpdated(snap);
                                                    } else if (active == null
                                                            || active instanceof AbstractContainerScreen<?>
                                                            || active.getClass().getName().contains("Hub")) {
                                                        if (active instanceof AbstractContainerScreen<?>) {
                                                            active.onClose();
                                                        }
                                                        client.gui.setScreen(new TreasuryTaxScreen(null));
                                                    }
                                                } else if (active instanceof TreasuryTaxScreen screen) {
                                                    screen.markServerClosed();
                                                    client.gui.setScreen(null);
                                                }
                                            } catch (Exception ex) {
                                                LOG.debug("treasury_s2c decode failed", ex);
                                            }
                                        }));

        LOG.info("Treasury channels: {}, {}", S2C_CHANNEL, C2S_CHANNEL);
    }

    public static boolean canSend() {
        Minecraft client = Minecraft.getInstance();
        return client != null
                && client.getConnection() != null
                && ClientPlayNetworking.canSend(TreasuryActionPayload.TYPE);
    }

    public static boolean sendAction(TreasuryAction action) {
        if (action == null || !action.isValid()) {
            LOG.debug("Rejecting invalid treasury_c2s action: {}", action);
            return false;
        }
        if (!canSend()) {
            LOG.debug("treasury_c2s not sendable yet; dropping {}", action.action());
            return false;
        }
        try {
            byte[] encoded = TreasuryProtocolCodec.encodeActionC2S(action);
            ClientPlayNetworking.send(new TreasuryActionPayload(encoded));
            return true;
        } catch (Exception ex) {
            LOG.debug("treasury_c2s send failed: {}", action.action(), ex);
            return false;
        }
    }

    public static boolean openTab(String tab) {
        return sendAction(TreasuryAction.openTab(tab));
    }

    public static boolean refresh() {
        return sendAction(TreasuryAction.refresh());
    }

    public static boolean adminDividend(long amountMinor) {
        return sendAction(TreasuryAction.adminDividend(amountMinor));
    }

    public static boolean adminBoostStart(long budgetMinor, int bonusBps, int durationMinutes) {
        return sendAction(TreasuryAction.adminBoostStart(budgetMinor, bonusBps, durationMinutes));
    }

    public static boolean adminBoostStop() {
        return sendAction(TreasuryAction.adminBoostStop());
    }

    public static boolean adminGrant(String targetName, long amountMinor, String note) {
        return sendAction(TreasuryAction.adminGrant(targetName, amountMinor, note));
    }

    public static boolean adminBurn(long amountMinor, String note) {
        return sendAction(TreasuryAction.adminBurn(amountMinor, note));
    }

    public static boolean adminAutoSet(boolean enabled, String mode, long thresholdMinor) {
        return sendAction(TreasuryAction.adminAutoSet(enabled, mode, thresholdMinor));
    }

    public static boolean openClassic() {
        return sendAction(TreasuryAction.openClassic());
    }

    public static boolean close() {
        return sendAction(TreasuryAction.close());
    }

    public record TreasurySnapshotPayload(byte[] data) implements CustomPacketPayload {
        public static final CustomPacketPayload.Type<TreasurySnapshotPayload> TYPE =
                new CustomPacketPayload.Type<>(S2C_CHANNEL);

        public static final StreamCodec<FriendlyByteBuf, TreasurySnapshotPayload> STREAM_CODEC =
                StreamCodec.of(
                        (buf, payload) -> buf.writeBytes(payload.data()),
                        buf -> new TreasurySnapshotPayload(readRemainder(buf)));

        @Override
        public Type<? extends CustomPacketPayload> type() {
            return TYPE;
        }
    }

    public record TreasuryActionPayload(byte[] data) implements CustomPacketPayload {
        public static final CustomPacketPayload.Type<TreasuryActionPayload> TYPE =
                new CustomPacketPayload.Type<>(C2S_CHANNEL);

        public static final StreamCodec<FriendlyByteBuf, TreasuryActionPayload> STREAM_CODEC =
                StreamCodec.of(
                        (buf, payload) -> buf.writeBytes(payload.data()),
                        buf -> new TreasuryActionPayload(readRemainder(buf)));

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
