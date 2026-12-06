package dev.fugu.companion.fabric.client.casino;

import dev.fugu.companion.client.casino.CasinoAction;
import dev.fugu.companion.client.casino.CasinoClientState;
import dev.fugu.companion.client.casino.CasinoProtocolCodec;
import dev.fugu.companion.client.casino.CasinoSnapshot;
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

/** Networking for {@code fugu:casino_s2c} ({@code FCG1} v1) and {@code fugu:casino_c2s} ({@code FCK1} v1). */
public final class CasinoNetworking {
    private static final Logger LOG = LoggerFactory.getLogger("fugu-companion");
    public static final Identifier CASINO_S2C_CHANNEL =
            Identifier.fromNamespaceAndPath("fugu", "casino_s2c");
    public static final Identifier CASINO_C2S_CHANNEL =
            Identifier.fromNamespaceAndPath("fugu", "casino_c2s");

    private CasinoNetworking() {}

    public static void register() {
        PayloadTypeRegistry.clientboundPlay()
                .register(CasinoSnapshotPayload.TYPE, CasinoSnapshotPayload.STREAM_CODEC);
        PayloadTypeRegistry.serverboundPlay()
                .register(CasinoActionPayload.TYPE, CasinoActionPayload.STREAM_CODEC);

        ClientPlayNetworking.registerGlobalReceiver(
                CasinoSnapshotPayload.TYPE,
                (payload, context) ->
                        context.client()
                                .execute(
                                        () -> {
                                            try {
                                                CasinoSnapshot snap =
                                                        CasinoClientState.get()
                                                                .onSnapshotBytes(payload.data());
                                                Minecraft client = context.client();
                                                if (snap.open()) {
                                                    Screen active = client.gui.screen();
                                                    if (active instanceof FuguCasinoScreen screen) {
                                                        screen.onSnapshotUpdated(snap);
                                                    } else if (active == null
                                                            || active instanceof AbstractContainerScreen<?>) {
                                                        client.gui.setScreen(new FuguCasinoScreen(null));
                                                    }
                                                } else if (client.gui.screen()
                                                        instanceof FuguCasinoScreen screen) {
                                                    screen.markServerClosed();
                                                    client.gui.setScreen(null);
                                                }
                                            } catch (Exception ex) {
                                                LOG.debug("casino_s2c decode failed", ex);
                                            }
                                        }));

        LOG.info("Casino channels: {}, {}", CASINO_S2C_CHANNEL, CASINO_C2S_CHANNEL);
    }

    public static boolean canSend() {
        Minecraft client = Minecraft.getInstance();
        return client != null
                && client.getConnection() != null
                && ClientPlayNetworking.canSend(CasinoActionPayload.TYPE);
    }

    public static boolean sendAction(CasinoAction action) {
        if (action == null || !action.isValid()) {
            LOG.debug("Rejecting invalid casino_c2s action: {}", action);
            return false;
        }
        if (!canSend()) {
            LOG.debug("casino_c2s not sendable yet; dropping {}", action);
            return false;
        }
        try {
            byte[] encoded = CasinoProtocolCodec.encodeActionC2S(action);
            ClientPlayNetworking.send(new CasinoActionPayload(encoded));
            return true;
        } catch (Exception ex) {
            LOG.debug("casino_c2s send failed: {}", action, ex);
            return false;
        }
    }

    public static boolean openGame(String game) {
        return sendAction(CasinoAction.openGame(game));
    }

    public static boolean setBetAmount(long minor) {
        return sendAction(CasinoAction.setBetAmount(minor));
    }

    public static boolean adjustBet(String mode) {
        return sendAction(CasinoAction.adjustBet(mode));
    }

    public static boolean crashStart(long betMinor, int autoCashoutBps) {
        return sendAction(CasinoAction.crashStart(betMinor, autoCashoutBps));
    }

    public static boolean crashCashout() {
        return sendAction(CasinoAction.crashCashout());
    }

    public static boolean crashAuto(int autoCashoutBps) {
        return sendAction(CasinoAction.crashAuto(autoCashoutBps));
    }

    public static boolean rouletteSpin(String betType, long betMinor, int targetNumber) {
        return sendAction(CasinoAction.rouletteSpin(betType, betMinor, targetNumber));
    }

    public static boolean bjDeal(long betMinor) {
        return sendAction(CasinoAction.bjDeal(betMinor));
    }

    public static boolean bjAction(String verb) {
        return sendAction(CasinoAction.bjAction(verb));
    }

    public static boolean slotSpin(long betMinor) {
        return sendAction(CasinoAction.slotSpin(betMinor));
    }

    public static boolean coinflipSolo(long betMinor, int side) {
        return sendAction(CasinoAction.coinflipSolo(betMinor, side));
    }

    public static boolean coinflipPvp(boolean accept) {
        return sendAction(CasinoAction.coinflipPvp(accept));
    }

    public static boolean classic() {
        return sendAction(CasinoAction.classic());
    }

    public static boolean close() {
        return sendAction(CasinoAction.close());
    }

    public record CasinoSnapshotPayload(byte[] data) implements CustomPacketPayload {
        public static final CustomPacketPayload.Type<CasinoSnapshotPayload> TYPE =
                new CustomPacketPayload.Type<>(CASINO_S2C_CHANNEL);

        public static final StreamCodec<FriendlyByteBuf, CasinoSnapshotPayload> STREAM_CODEC =
                StreamCodec.of(
                        (buf, payload) -> buf.writeBytes(payload.data()),
                        buf -> new CasinoSnapshotPayload(readRemainder(buf)));

        @Override
        public Type<? extends CustomPacketPayload> type() {
            return TYPE;
        }
    }

    public record CasinoActionPayload(byte[] data) implements CustomPacketPayload {
        public static final CustomPacketPayload.Type<CasinoActionPayload> TYPE =
                new CustomPacketPayload.Type<>(CASINO_C2S_CHANNEL);

        public static final StreamCodec<FriendlyByteBuf, CasinoActionPayload> STREAM_CODEC =
                StreamCodec.of(
                        (buf, payload) -> buf.writeBytes(payload.data()),
                        buf -> new CasinoActionPayload(readRemainder(buf)));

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
