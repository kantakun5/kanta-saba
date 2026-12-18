package dev.fugu.companion.fabric.client;

import dev.fugu.companion.client.shop.ShopAction;
import dev.fugu.companion.client.shop.ShopClientState;
import dev.fugu.companion.client.shop.ShopProtocolCodec;
import dev.fugu.companion.client.shop.ShopSnapshot;
import dev.fugu.companion.client.shop.ShopSnapshot.BuyEntry;
import java.util.UUID;
import net.fabricmc.fabric.api.client.networking.v1.ClientPlayNetworking;
import net.fabricmc.fabric.api.networking.v1.PayloadTypeRegistry;
import net.minecraft.client.Minecraft;
import net.minecraft.network.FriendlyByteBuf;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.network.protocol.common.custom.CustomPacketPayload;
import net.minecraft.resources.Identifier;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/** Networking for {@code fugu:shop_s2c} (FSH1 v1) and {@code fugu:shop_c2s} (FSA1 v1). */
public final class ShopNetworking {
    private static final Logger LOG = LoggerFactory.getLogger("fugu-companion");
    public static final Identifier SHOP_S2C_CHANNEL =
            Identifier.fromNamespaceAndPath("fugu", "shop_s2c");
    public static final Identifier SHOP_C2S_CHANNEL =
            Identifier.fromNamespaceAndPath("fugu", "shop_c2s");

    private ShopNetworking() {}

    public static void register() {
        PayloadTypeRegistry.clientboundPlay()
                .register(ShopSnapshotPayload.TYPE, ShopSnapshotPayload.STREAM_CODEC);
        PayloadTypeRegistry.serverboundPlay()
                .register(ShopActionPayload.TYPE, ShopActionPayload.STREAM_CODEC);

        ClientPlayNetworking.registerGlobalReceiver(
                ShopSnapshotPayload.TYPE,
                (payload, context) ->
                        context.client()
                                .execute(
                                        () -> {
                                            try {
                                                ShopSnapshot snap =
                                                        ShopClientState.get()
                                                                .onSnapshotBytes(payload.data());
                                                Minecraft client = context.client();
                                                if (snap.open()) {
                                                    if (client.gui.screen()
                                                            instanceof TraderShopScreen shopScreen) {
                                                        shopScreen.onSnapshotUpdated(snap);
                                                    } else {
                                                        client.gui.setScreen(
                                                                new TraderShopScreen(
                                                                        client.gui.screen()));
                                                    }
                                                } else if (client.gui.screen()
                                                        instanceof TraderShopScreen) {
                                                    client.gui.setScreen(null);
                                                }
                                            } catch (Exception ex) {
                                                LOG.debug("shop_s2c decode failed", ex);
                                            }
                                        }));

        LOG.info("Shop channels: {}, {}", SHOP_S2C_CHANNEL, SHOP_C2S_CHANNEL);
    }

    public static boolean canSend() {
        Minecraft client = Minecraft.getInstance();
        return client != null
                && client.getConnection() != null
                && ClientPlayNetworking.canSend(ShopActionPayload.TYPE);
    }

    public static boolean sendAction(ShopAction action) {
        if (action == null || !action.isValid()) {
            LOG.debug("Rejecting invalid shop_c2s action: {}", action);
            return false;
        }
        if (!canSend()) {
            LOG.debug("shop_c2s not sendable yet; dropping {}", action);
            return false;
        }
        try {
            byte[] encoded = ShopProtocolCodec.encodeActionC2S(action);
            ClientPlayNetworking.send(new ShopActionPayload(encoded));
            return true;
        } catch (Exception ex) {
            LOG.debug("shop_c2s send failed: {}", action, ex);
            return false;
        }
    }

    public static boolean openHub() {
        return sendAction(ShopAction.openHub());
    }

    public static boolean openTrader(String traderId) {
        return sendAction(ShopAction.openTrader(traderId));
    }

    public static boolean switchTab(String traderId, String tab) {
        return sendAction(ShopAction.tab(traderId, tab));
    }

    public static boolean buy(String traderId, int index, int qty) {
        return sendAction(ShopAction.buy(traderId, index, qty));
    }

    /**
     * B-238 non-equipment (normal shelf) purchase for a BUY-view row. When the latest snapshot
     * root is strict v2 ({@code equipmentContractVersion == 2}) this sends {@code
     * contractVersion=2} plus the row's {@code itemKey} ({@code itemKey} field, falling back to
     * the stable shelf {@code key}) and {@code viewEpoch} — field-for-field with the server {@code
     * ShopWireCodec.ShopAction} / {@code ShopCompanionBridge} v2 normal-shelf gate — instead of
     * the legacy position-only {@link #buy} framing (which that gate rejects). Pre-B-238 roots
     * keep the legacy framing. Equipment rows are refused here; use {@link #buyEquipment}.
     */
    public static boolean buyNormal(BuyEntry entry, int qty) {
        if (entry == null || entry.equipment()) {
            return false;
        }
        ShopClientState state = ShopClientState.get();
        String traderId =
                entry.traderId() != null && !entry.traderId().isBlank()
                        ? entry.traderId()
                        : state.snapshot().traderId();
        if (state.hasStrictEquipmentContract()) {
            String itemKey =
                    entry.itemKey() != null && !entry.itemKey().isBlank()
                            ? entry.itemKey()
                            : entry.key();
            return sendAction(
                    ShopAction.buyV2(traderId, entry.index(), qty, itemKey, entry.viewEpoch()));
        }
        return buy(traderId, entry.index(), qty);
    }

    /**
     * B-238 strict v2 equipment purchase for a BUY-view row. Sends nothing (returns {@code false})
     * unless the latest snapshot passes the strict guard (root {@code equipmentContractVersion ==
     * 2} plus a usable row {@code quoteId}) and the row carries no reject reason.
     */
    public static boolean buyEquipment(BuyEntry entry) {
        if (entry == null || !entry.equipment()) {
            return false;
        }
        ShopClientState state = ShopClientState.get();
        if (!state.isEquipmentPurchasable(entry)) {
            LOG.debug("shop equipment buy blocked: {}", state.equipmentRejectReason(entry));
            return false;
        }
        return sendAction(
                ShopAction.buyEquipment(
                        entry.traderId(),
                        entry.index(),
                        entry.itemKey(),
                        entry.optionArg(),
                        entry.quoteId(),
                        UUID.randomUUID().toString(),
                        entry.expectedPriceMinor(),
                        entry.catalogGeneration(),
                        entry.viewEpoch()));
    }

    public static boolean sell(String traderId, int slot, int qty) {
        return sendAction(ShopAction.sell(traderId, slot, qty));
    }

    public static boolean deliver(String traderId) {
        return sendAction(ShopAction.delivery(traderId));
    }

    public static boolean talk(String traderId, String text) {
        if (text == null || text.isBlank()) {
            return false;
        }
        String trimmed = text.trim();
        if (trimmed.length() > ShopAction.MAX_ARG_CHARS) {
            trimmed = trimmed.substring(0, ShopAction.MAX_ARG_CHARS);
        }
        ShopClientState.get().setPendingAiThinking(true);
        boolean sent = sendAction(ShopAction.talk(traderId, trimmed));
        if (!sent) {
            ShopClientState.get().setPendingAiThinking(false);
        }
        return sent;
    }

    public static boolean search(String query) {
        String q = query == null ? "" : query.trim();
        if (q.length() > ShopAction.MAX_ARG_CHARS) {
            q = q.substring(0, ShopAction.MAX_ARG_CHARS);
        }
        return sendAction(ShopAction.search(q));
    }

    public static boolean page(String traderId, int page) {
        return sendAction(ShopAction.page(traderId, Math.max(0, page)));
    }

    public static boolean classic() {
        return sendAction(ShopAction.classic());
    }

    public static boolean close() {
        return sendAction(ShopAction.close());
    }

    public record ShopSnapshotPayload(byte[] data) implements CustomPacketPayload {
        public static final CustomPacketPayload.Type<ShopSnapshotPayload> TYPE =
                new CustomPacketPayload.Type<>(SHOP_S2C_CHANNEL);

        public static final StreamCodec<FriendlyByteBuf, ShopSnapshotPayload> STREAM_CODEC =
                StreamCodec.of(
                        (buf, payload) -> buf.writeBytes(payload.data()),
                        buf -> new ShopSnapshotPayload(readRemainder(buf)));

        @Override
        public Type<? extends CustomPacketPayload> type() {
            return TYPE;
        }
    }

    public record ShopActionPayload(byte[] data) implements CustomPacketPayload {
        public static final CustomPacketPayload.Type<ShopActionPayload> TYPE =
                new CustomPacketPayload.Type<>(SHOP_C2S_CHANNEL);

        public static final StreamCodec<FriendlyByteBuf, ShopActionPayload> STREAM_CODEC =
                StreamCodec.of(
                        (buf, payload) -> buf.writeBytes(payload.data()),
                        buf -> new ShopActionPayload(readRemainder(buf)));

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
