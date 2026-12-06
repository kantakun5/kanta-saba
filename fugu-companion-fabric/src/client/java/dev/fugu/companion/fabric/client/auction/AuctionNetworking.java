package dev.fugu.companion.fabric.client.auction;

import dev.fugu.companion.client.auction.AuctionAction;
import dev.fugu.companion.client.auction.AuctionClientState;
import dev.fugu.companion.client.auction.AuctionProtocolCodec;
import dev.fugu.companion.client.auction.AuctionSnapshot;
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
 * Fabric client networking for {@code fugu:auction_s2c} ({@code FAH1} v1) and
 * {@code fugu:auction_c2s} ({@code FAA1} v1).
 */
public final class AuctionNetworking {
    private static final Logger LOG = LoggerFactory.getLogger("fugu-companion");
    public static final Identifier AUCTION_S2C_CHANNEL =
            Identifier.fromNamespaceAndPath("fugu", "auction_s2c");
    public static final Identifier AUCTION_C2S_CHANNEL =
            Identifier.fromNamespaceAndPath("fugu", "auction_c2s");

    private AuctionNetworking() {}

    public static void register() {
        PayloadTypeRegistry.clientboundPlay()
                .register(AuctionSnapshotPayload.TYPE, AuctionSnapshotPayload.STREAM_CODEC);
        PayloadTypeRegistry.serverboundPlay()
                .register(AuctionActionPayload.TYPE, AuctionActionPayload.STREAM_CODEC);

        ClientPlayNetworking.registerGlobalReceiver(
                AuctionSnapshotPayload.TYPE,
                (payload, context) ->
                        context.client()
                                .execute(
                                        () -> {
                                            try {
                                                AuctionSnapshot snap =
                                                        AuctionClientState.get()
                                                                .onSnapshotBytes(payload.data());
                                                Minecraft client = context.client();
                                                if (snap.open()) {
                                                    Screen active = client.gui.screen();
                                                    if (active instanceof FuguAuctionScreen screen) {
                                                        screen.onSnapshotUpdated(snap);
                                                    } else if (active == null
                                                            || active instanceof AbstractContainerScreen<?>) {
                                                        if (active instanceof AbstractContainerScreen<?>) {
                                                            active.onClose();
                                                        }
                                                        client.gui.setScreen(new FuguAuctionScreen(null));
                                                    }
                                                } else if (client.gui.screen()
                                                        instanceof FuguAuctionScreen screen) {
                                                    screen.markServerClosed();
                                                    client.gui.setScreen(null);
                                                }
                                            } catch (Exception ex) {
                                                LOG.debug("auction_s2c decode failed", ex);
                                            }
                                        }));

        LOG.info("Auction channels: {}, {}", AUCTION_S2C_CHANNEL, AUCTION_C2S_CHANNEL);
    }

    public static boolean canSend() {
        Minecraft client = Minecraft.getInstance();
        return client != null
                && client.getConnection() != null
                && ClientPlayNetworking.canSend(AuctionActionPayload.TYPE);
    }

    public static boolean sendAction(AuctionAction action) {
        if (action == null || !action.isValid()) {
            LOG.debug("Rejecting invalid auction_c2s action: {}", action);
            return false;
        }
        if (!canSend()) {
            LOG.debug("auction_c2s not sendable yet; dropping {}", action);
            return false;
        }
        try {
            byte[] encoded = AuctionProtocolCodec.encodeActionC2S(action);
            ClientPlayNetworking.send(new AuctionActionPayload(encoded));
            return true;
        } catch (Exception ex) {
            LOG.debug("auction_c2s send failed: {}", action, ex);
            return false;
        }
    }

    public static boolean open() {
        return sendAction(AuctionAction.open());
    }

    public static boolean tab(String tab) {
        return sendAction(AuctionAction.tab(tab));
    }

    public static boolean filter(String category) {
        return sendAction(AuctionAction.filter(category));
    }

    public static boolean sort(String sort) {
        return sendAction(AuctionAction.sort(sort));
    }

    public static boolean search(String query) {
        return sendAction(AuctionAction.search(query));
    }

    public static boolean page(int page) {
        return sendAction(AuctionAction.page(page));
    }

    public static boolean bid(String listingId, long amountMinor) {
        return sendAction(AuctionAction.bid(listingId, amountMinor));
    }

    public static boolean buyNow(String listingId) {
        return sendAction(AuctionAction.buyNow(listingId));
    }

    public static boolean cancel(String listingId) {
        return sendAction(AuctionAction.cancel(listingId));
    }

    public static boolean claim() {
        return sendAction(AuctionAction.claim());
    }

    public static boolean post(long startMinor, long buyoutMinor, int durationHours) {
        return sendAction(AuctionAction.post(startMinor, buyoutMinor, durationHours));
    }

    public static boolean classic() {
        return sendAction(AuctionAction.classic());
    }

    public static boolean close() {
        return sendAction(AuctionAction.close());
    }

    public record AuctionSnapshotPayload(byte[] data) implements CustomPacketPayload {
        public static final CustomPacketPayload.Type<AuctionSnapshotPayload> TYPE =
                new CustomPacketPayload.Type<>(AUCTION_S2C_CHANNEL);

        public static final StreamCodec<FriendlyByteBuf, AuctionSnapshotPayload> STREAM_CODEC =
                StreamCodec.of(
                        (buf, payload) -> buf.writeBytes(payload.data()),
                        buf -> new AuctionSnapshotPayload(readRemainder(buf)));

        @Override
        public Type<? extends CustomPacketPayload> type() {
            return TYPE;
        }
    }

    public record AuctionActionPayload(byte[] data) implements CustomPacketPayload {
        public static final CustomPacketPayload.Type<AuctionActionPayload> TYPE =
                new CustomPacketPayload.Type<>(AUCTION_C2S_CHANNEL);

        public static final StreamCodec<FriendlyByteBuf, AuctionActionPayload> STREAM_CODEC =
                StreamCodec.of(
                        (buf, payload) -> buf.writeBytes(payload.data()),
                        buf -> new AuctionActionPayload(readRemainder(buf)));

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
