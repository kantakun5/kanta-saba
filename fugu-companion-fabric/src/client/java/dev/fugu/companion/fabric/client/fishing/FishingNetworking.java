package dev.fugu.companion.fabric.client.fishing;

import dev.fugu.companion.client.fishing.FishingAction;
import dev.fugu.companion.client.fishing.FishingClientState;
import dev.fugu.companion.client.fishing.FishingProtocolCodec;
import dev.fugu.companion.client.fishing.FishingSnapshot;
import dev.fugu.companion.client.fishing.FishingSnapshot.ShopItemEntry;
import java.util.UUID;
import dev.fugu.companion.fabric.client.hub.HubMenuScreen;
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
 * Networking for {@code fugu:fishing_s2c} ({@code FFI1} v1) and {@code fugu:fishing_c2s}
 * ({@code FFA1} v1).
 */
public final class FishingNetworking {
    private static final Logger LOG = LoggerFactory.getLogger("fugu-companion");
    public static final Identifier FISHING_S2C_CHANNEL =
            Identifier.fromNamespaceAndPath("fugu", "fishing_s2c");
    public static final Identifier FISHING_C2S_CHANNEL =
            Identifier.fromNamespaceAndPath("fugu", "fishing_c2s");

    private FishingNetworking() {}

    public static void register() {
        PayloadTypeRegistry.clientboundPlay()
                .register(FishingSnapshotPayload.TYPE, FishingSnapshotPayload.STREAM_CODEC);
        PayloadTypeRegistry.serverboundPlay()
                .register(FishingActionPayload.TYPE, FishingActionPayload.STREAM_CODEC);

        ClientPlayNetworking.registerGlobalReceiver(
                FishingSnapshotPayload.TYPE,
                (payload, context) ->
                        context.client()
                                .execute(
                                        () -> {
                                            try {
                                                FishingSnapshot snap =
                                                        FishingClientState.get()
                                                                .onSnapshotBytes(payload.data());
                                                Minecraft client = context.client();
                                                if (snap.open()) {
                                                    Screen active = client.gui.screen();
                                                    if (active instanceof FishingTerminalScreen screen) {
                                                        screen.onSnapshotUpdated(snap);
                                                    } else if (active == null) {
                                                        client.gui.setScreen(
                                                                new FishingTerminalScreen(null));
                                                    } else if (active instanceof AbstractContainerScreen<?>
                                                            || active instanceof HubMenuScreen) {
                                                        active.onClose();
                                                        client.gui.setScreen(
                                                                new FishingTerminalScreen(null));
                                                    }
                                                } else if (client.gui.screen()
                                                        instanceof FishingTerminalScreen screen) {
                                                    screen.markClosedByServer();
                                                    client.gui.setScreen(null);
                                                }
                                            } catch (Exception ex) {
                                                LOG.debug("fishing_s2c decode failed", ex);
                                            }
                                        }));

        LOG.info("Fishing channels: {}, {}", FISHING_S2C_CHANNEL, FISHING_C2S_CHANNEL);
    }

    public static boolean canSend() {
        Minecraft client = Minecraft.getInstance();
        return client != null
                && client.getConnection() != null
                && ClientPlayNetworking.canSend(FishingActionPayload.TYPE);
    }

    public static boolean sendAction(FishingAction action) {
        if (action == null || !action.isValid()) {
            LOG.debug("Rejecting invalid fishing_c2s action: {}", action);
            return false;
        }
        if (!canSend()) {
            LOG.debug("fishing_c2s not sendable yet; dropping {}", action);
            return false;
        }
        try {
            byte[] encoded = FishingProtocolCodec.encodeActionC2S(action);
            ClientPlayNetworking.send(new FishingActionPayload(encoded));
            return true;
        } catch (Exception ex) {
            LOG.debug("fishing_c2s send failed: {}", action, ex);
            return false;
        }
    }

    public static boolean selectTab(String tab) {
        return sendAction(FishingAction.selectTab(tab));
    }

    public static boolean selectTab(String tab, long generation) {
        return sendAction(FishingAction.selectTab(tab, generation));
    }

    public static boolean selectFish(String fishId) {
        return sendAction(FishingAction.selectFish(fishId));
    }

    public static boolean selectFish(String fishId, long generation) {
        return sendAction(FishingAction.selectFish(fishId, generation));
    }

    public static boolean setFilter(String filter) {
        return sendAction(FishingAction.setFilter(filter));
    }

    public static boolean setFilter(String filter, long generation) {
        return sendAction(FishingAction.setFilter(filter, generation));
    }

    public static boolean sellSlot(int slot) {
        return sendAction(FishingAction.sellSlot(slot));
    }

    public static boolean sellSlot(int slot, long generation) {
        return sendAction(FishingAction.sellSlot(slot, generation));
    }

    public static boolean sellAll() {
        return sendAction(FishingAction.sellAll());
    }

    public static boolean sellAll(long generation) {
        return sendAction(FishingAction.sellAll(generation));
    }

    public static boolean buyItem(String itemId) {
        return sendAction(FishingAction.buyItem(itemId));
    }

    public static boolean buyItem(String itemId, long generation) {
        return sendAction(FishingAction.buyItem(itemId, generation));
    }

    /**
     * B-238 strict v2 equipment kit purchase (aquarium/gyotaku). Sends nothing (returns {@code
     * false}) unless the latest snapshot passes the strict guard (root {@code
     * equipmentContractVersion == 2} plus a usable row {@code quoteId}) and the row is unlocked
     * with no reject reason. Bait rows must use {@link #buyItem(String, long)} instead.
     */
    public static boolean buyEquipment(ShopItemEntry entry, long generation) {
        if (entry == null || !entry.equipment()) {
            return false;
        }
        FishingClientState state = FishingClientState.get();
        if (!state.isEquipmentPurchasable(entry)) {
            LOG.debug("fishing equipment buy blocked: {}", state.equipmentRejectReason(entry));
            return false;
        }
        return sendAction(
                FishingAction.buyEquipment(
                        entry.itemId(),
                        generation,
                        entry.itemKey(),
                        entry.quoteId(),
                        UUID.randomUUID().toString(),
                        entry.expectedPriceMinor(),
                        entry.catalogGeneration(),
                        entry.viewEpoch()));
    }

    public static boolean claimMilestone(int count) {
        return sendAction(FishingAction.claimMilestone(count));
    }

    public static boolean claimMilestone(int count, long generation) {
        return sendAction(FishingAction.claimMilestone(count, generation));
    }

    public static boolean voteTourney() {
        return sendAction(FishingAction.voteTourney());
    }

    public static boolean voteTourney(long generation) {
        return sendAction(FishingAction.voteTourney(generation));
    }

    public static boolean voteTourney(String mode, long generation) {
        return sendAction(FishingAction.voteTourney(mode, generation));
    }

    public static boolean toggleMinigame() {
        return sendAction(FishingAction.toggleMinigame());
    }

    public static boolean toggleMinigame(long generation) {
        return sendAction(FishingAction.toggleMinigame(generation));
    }

    public static boolean toggleMinigame(boolean enabled) {
        return sendAction(FishingAction.toggleMinigame(enabled));
    }

    public static boolean toggleMinigame(boolean enabled, long generation) {
        return sendAction(FishingAction.toggleMinigame(enabled, generation));
    }

    public static boolean openClassic() {
        return sendAction(FishingAction.openClassic());
    }

    public static boolean openClassic(long generation) {
        return sendAction(FishingAction.openClassic(generation));
    }

    public static boolean notifyClose() {
        return sendAction(FishingAction.close());
    }

    public static boolean notifyClose(long generation) {
        return sendAction(FishingAction.close(generation));
    }

    public static boolean refresh() {
        return sendAction(FishingAction.refresh());
    }

    public static boolean refresh(long generation) {
        return sendAction(FishingAction.refresh(generation));
    }

    public record FishingSnapshotPayload(byte[] data) implements CustomPacketPayload {
        public static final CustomPacketPayload.Type<FishingSnapshotPayload> TYPE =
                new CustomPacketPayload.Type<>(FISHING_S2C_CHANNEL);

        public static final StreamCodec<FriendlyByteBuf, FishingSnapshotPayload> STREAM_CODEC =
                StreamCodec.of(
                        (buf, payload) -> buf.writeBytes(payload.data()),
                        buf -> new FishingSnapshotPayload(readRemainder(buf)));

        @Override
        public Type<? extends CustomPacketPayload> type() {
            return TYPE;
        }
    }

    public record FishingActionPayload(byte[] data) implements CustomPacketPayload {
        public static final CustomPacketPayload.Type<FishingActionPayload> TYPE =
                new CustomPacketPayload.Type<>(FISHING_C2S_CHANNEL);

        public static final StreamCodec<FriendlyByteBuf, FishingActionPayload> STREAM_CODEC =
                StreamCodec.of(
                        (buf, payload) -> buf.writeBytes(payload.data()),
                        buf -> new FishingActionPayload(readRemainder(buf)));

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
