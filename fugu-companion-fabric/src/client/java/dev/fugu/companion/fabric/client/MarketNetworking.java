package dev.fugu.companion.fabric.client;

import dev.fugu.companion.client.market.MarketAction;
import dev.fugu.companion.client.market.MarketClientState;
import dev.fugu.companion.client.market.MarketProtocolCodec;
import dev.fugu.companion.client.market.MarketSnapshot;
import dev.fugu.companion.client.market.MarketSnapshot.BoardCatalogRow;
import java.util.UUID;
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
 * Networking for {@code fugu:market_s2c} ({@code FMK1} v1), {@code fugu:market_c2s} ({@code FMA1} v1),
 * and {@code fugu:market_toast_s2c} ({@code FMN1} v1).
 */
public final class MarketNetworking {
    private static final Logger LOG = LoggerFactory.getLogger("fugu-companion");
    public static final Identifier MARKET_S2C_CHANNEL =
            Identifier.fromNamespaceAndPath("fugu", "market_s2c");
    public static final Identifier MARKET_C2S_CHANNEL =
            Identifier.fromNamespaceAndPath("fugu", "market_c2s");
    public static final Identifier MARKET_TOAST_S2C_CHANNEL =
            Identifier.fromNamespaceAndPath("fugu", "market_toast_s2c");

    private MarketNetworking() {}

    public static void register() {
        PayloadTypeRegistry.clientboundPlay()
                .register(MarketSnapshotPayload.TYPE, MarketSnapshotPayload.STREAM_CODEC);
        PayloadTypeRegistry.clientboundPlay()
                .register(MarketToastPayload.TYPE, MarketToastPayload.STREAM_CODEC);
        PayloadTypeRegistry.serverboundPlay()
                .register(MarketActionPayload.TYPE, MarketActionPayload.STREAM_CODEC);

        ClientPlayNetworking.registerGlobalReceiver(
                MarketSnapshotPayload.TYPE,
                (payload, context) ->
                        context.client()
                                .execute(
                                        () -> {
                                            try {
                                                MarketSnapshot snap =
                                                        MarketClientState.get()
                                                                .onSnapshotBytes(payload.data());
                                                Minecraft client = context.client();
                                                if (snap.open()) {
                                                    Screen active = client.gui.screen();
                                                    if (active instanceof MarketTerminalScreen screen) {
                                                        screen.onSnapshotUpdated(snap);
                                                    } else if (active == null
                                                            || active instanceof AbstractContainerScreen<?>) {
                                                        client.gui.setScreen(new MarketTerminalScreen(null));
                                                    }
                                                } else if (client.gui.screen()
                                                        instanceof MarketTerminalScreen) {
                                                    client.gui.setScreen(null);
                                                }
                                            } catch (Exception ex) {
                                                LOG.debug("market_s2c decode failed", ex);
                                            }
                                        }));

        ClientPlayNetworking.registerGlobalReceiver(
                MarketToastPayload.TYPE,
                (payload, context) ->
                        context.client()
                                .execute(
                                        () -> {
                                            try {
                                                MarketClientState.get()
                                                        .onToastBytes(
                                                                payload.data(),
                                                                System.currentTimeMillis());
                                            } catch (Exception ex) {
                                                LOG.debug("market_toast_s2c decode failed", ex);
                                            }
                                        }));

        LOG.info(
                "Market channels: {}, {}, {}",
                MARKET_S2C_CHANNEL,
                MARKET_C2S_CHANNEL,
                MARKET_TOAST_S2C_CHANNEL);
    }

    public static boolean canSend() {
        Minecraft client = Minecraft.getInstance();
        return client != null
                && client.getConnection() != null
                && ClientPlayNetworking.canSend(MarketActionPayload.TYPE);
    }

    public static boolean sendAction(MarketAction action) {
        if (action == null || !action.isValid()) {
            LOG.debug("Rejecting invalid market_c2s action: {}", action);
            return false;
        }
        if (!canSend()) {
            LOG.debug("market_c2s not sendable yet; dropping {}", action);
            return false;
        }
        try {
            byte[] encoded = MarketProtocolCodec.encodeActionC2S(action);
            ClientPlayNetworking.send(new MarketActionPayload(encoded));
            return true;
        } catch (Exception ex) {
            LOG.debug("market_c2s send failed: {}", action, ex);
            return false;
        }
    }

    public static boolean select(String instrumentId) {
        return sendAction(MarketAction.select(instrumentId));
    }

    public static boolean switchTab(String tab) {
        return sendAction(MarketAction.tab(tab));
    }

    public static boolean switchTimeframe(String tf) {
        return sendAction(MarketAction.timeframe(tf));
    }

    public static boolean buy(String instrumentId, long amountCoins, long generation) {
        return sendAction(MarketAction.buy(instrumentId, amountCoins, generation));
    }

    public static boolean sell(String instrumentId, long amountCoins, long generation) {
        return sendAction(MarketAction.sell(instrumentId, amountCoins, generation));
    }

    /**
     * B-238 Gate 3 (patrol P1-1): board instrument selection for the fifth「ボード」tab. Sends
     * {@code SELECT_BOARD_INSTRUMENT} with the normalized symbol ("" = auto-cycle); the server
     * re-issues quotes for that instrument and pushes a fresh snapshot. The caller must keep the
     * purchase buttons disabled until that snapshot arrives (see {@code MarketTerminalScreen}).
     */
    public static boolean selectBoardInstrument(String instrument) {
        return sendAction(MarketAction.selectBoardInstrument(instrument));
    }

    /** Canonical board-selection comparison value ("" = auto-cycle, otherwise upper case id). */
    static String normalizeBoardSelection(String raw) {
        return MarketAction.normalizeOptionArg(raw).toUpperCase(java.util.Locale.ROOT);
    }

    /**
     * B-238 strict v2 board purchase for the fifth「ボード」tab. Sends nothing (returns {@code
     * false}) unless the latest snapshot passes the strict guard (root {@code
     * equipmentContractVersion == 2} plus a usable row {@code quoteId}) and the row is unlocked
     * with no reject reason. {@code selectedInstrumentId} is normalized ({@code "auto"} -&gt;
     * {@code ""} auto-cycle) before sending. Gate 3 (P1-1): the row's {@code optionArg} must
     * match the selected instrument, so a stale quote issued for the previous instrument can
     * never be spent after a switch.
     */
    public static boolean buyBoard(BoardCatalogRow row, String selectedInstrumentId) {
        if (row == null) {
            return false;
        }
        MarketClientState state = MarketClientState.get();
        if (!state.isBoardPurchasable(row)) {
            LOG.debug("market board buy blocked: {}", state.boardRejectReason(row));
            return false;
        }
        if (!normalizeBoardSelection(selectedInstrumentId)
                .equals(normalizeBoardSelection(row.optionArg()))) {
            LOG.debug(
                    "market board buy blocked: optionArg mismatch row={} selected={}",
                    row.optionArg(),
                    selectedInstrumentId);
            return false;
        }
        return sendAction(
                MarketAction.buyBoard(
                        row.size(),
                        selectedInstrumentId,
                        row.itemKey(),
                        row.quoteId(),
                        UUID.randomUUID().toString(),
                        row.expectedPriceMinor(),
                        row.catalogGeneration(),
                        row.viewEpoch()));
    }

    public static boolean limitBuy(String instrumentId, long amountCoins, String targetPrice) {
        return sendAction(MarketAction.limitBuy(instrumentId, amountCoins, targetPrice));
    }

    public static boolean limitSell(String instrumentId, long amountCoins, String targetPrice) {
        return sendAction(MarketAction.limitSell(instrumentId, amountCoins, targetPrice));
    }

    public static boolean stopSell(String instrumentId, long amountCoins, String targetPrice) {
        return sendAction(MarketAction.stopSell(instrumentId, amountCoins, targetPrice));
    }

    public static boolean cancelFx(String orderId) {
        return sendAction(MarketAction.cancelFx(orderId));
    }

    public static boolean cancelLimit(String orderId) {
        return sendAction(MarketAction.cancelLimit(orderId));
    }

    public static boolean toggleNewsNotify() {
        return sendAction(MarketAction.toggleNewsNotify());
    }

    public static boolean classic() {
        return sendAction(MarketAction.classic());
    }

    public static boolean close() {
        return sendAction(MarketAction.close());
    }

    public static boolean refresh() {
        return sendAction(MarketAction.refresh());
    }

    public record MarketSnapshotPayload(byte[] data) implements CustomPacketPayload {
        public static final CustomPacketPayload.Type<MarketSnapshotPayload> TYPE =
                new CustomPacketPayload.Type<>(MARKET_S2C_CHANNEL);

        public static final StreamCodec<FriendlyByteBuf, MarketSnapshotPayload> STREAM_CODEC =
                StreamCodec.of(
                        (buf, payload) -> buf.writeBytes(payload.data()),
                        buf -> new MarketSnapshotPayload(readRemainder(buf)));

        @Override
        public Type<? extends CustomPacketPayload> type() {
            return TYPE;
        }
    }

    public record MarketToastPayload(byte[] data) implements CustomPacketPayload {
        public static final CustomPacketPayload.Type<MarketToastPayload> TYPE =
                new CustomPacketPayload.Type<>(MARKET_TOAST_S2C_CHANNEL);

        public static final StreamCodec<FriendlyByteBuf, MarketToastPayload> STREAM_CODEC =
                StreamCodec.of(
                        (buf, payload) -> buf.writeBytes(payload.data()),
                        buf -> new MarketToastPayload(readRemainder(buf)));

        @Override
        public Type<? extends CustomPacketPayload> type() {
            return TYPE;
        }
    }

    public record MarketActionPayload(byte[] data) implements CustomPacketPayload {
        public static final CustomPacketPayload.Type<MarketActionPayload> TYPE =
                new CustomPacketPayload.Type<>(MARKET_C2S_CHANNEL);

        public static final StreamCodec<FriendlyByteBuf, MarketActionPayload> STREAM_CODEC =
                StreamCodec.of(
                        (buf, payload) -> buf.writeBytes(payload.data()),
                        buf -> new MarketActionPayload(readRemainder(buf)));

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
