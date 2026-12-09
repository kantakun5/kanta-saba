package dev.fugu.companion.fabric.client.raid;

import dev.fugu.companion.client.raid.RaidUiAction;
import dev.fugu.companion.client.raid.RaidUiClientState;
import dev.fugu.companion.client.raid.RaidUiProtocolCodec;
import dev.fugu.companion.client.raid.RaidUiSnapshot;
import dev.fugu.companion.fabric.client.hub.HubMenuScreen;
import java.util.concurrent.atomic.AtomicBoolean;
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
 * Client networking for {@code fugu:raid_ui_s2c} ({@code FRU1} v1) and
 * {@code fugu:raid_ui_c2s} ({@code FRA1} v1).
 */
public final class RaidUiNetworking {
    private static final Logger LOG = LoggerFactory.getLogger("fugu-companion");
    public static final Identifier RAID_UI_S2C_CHANNEL =
            Identifier.fromNamespaceAndPath("fugu", "raid_ui_s2c");
    public static final Identifier RAID_UI_C2S_CHANNEL =
            Identifier.fromNamespaceAndPath("fugu", "raid_ui_c2s");
    private static final AtomicBoolean REGISTERED = new AtomicBoolean(false);

    private RaidUiNetworking() {}

    public static void register() {
        if (!REGISTERED.compareAndSet(false, true)) {
            return;
        }
        PayloadTypeRegistry.clientboundPlay()
                .register(RaidUiSnapshotPayload.TYPE, RaidUiSnapshotPayload.STREAM_CODEC);
        PayloadTypeRegistry.serverboundPlay()
                .register(RaidUiActionPayload.TYPE, RaidUiActionPayload.STREAM_CODEC);

        ClientPlayNetworking.registerGlobalReceiver(
                RaidUiSnapshotPayload.TYPE,
                (payload, context) ->
                        context.client()
                                .execute(
                                        () -> {
                                            if (payload.data().length == 0) {
                                                return;
                                            }
                                            try {
                                                RaidUiSnapshot snap =
                                                        RaidUiClientState.get().onSnapshotBytes(payload.data());
                                                Minecraft client = context.client();
                                                if (client == null || client.gui == null) {
                                                    return;
                                                }
                                                if (snap.open()) {
                                                    Screen active = client.gui.screen();
                                                    if (active instanceof FuguRaidScreen screen) {
                                                        screen.onSnapshotUpdated(snap);
                                                    } else if (active == null
                                                            || active instanceof AbstractContainerScreen<?>
                                                            || active instanceof HubMenuScreen) {
                                                        if (active instanceof AbstractContainerScreen<?>) {
                                                            active.onClose();
                                                        }
                                                        client.gui.setScreen(new FuguRaidScreen(null));
                                                    }
                                                } else if (client.gui.screen() instanceof FuguRaidScreen screen) {
                                                    screen.markServerClosed();
                                                    client.gui.setScreen(null);
                                                }
                                            } catch (Exception ex) {
                                                LOG.debug("raid_ui_s2c decode failed", ex);
                                            }
                                        }));

        LOG.info("Raid UI channels: {}, {}", RAID_UI_S2C_CHANNEL, RAID_UI_C2S_CHANNEL);
    }

    public static boolean canSend() {
        Minecraft client = Minecraft.getInstance();
        return client != null
                && client.getConnection() != null
                && ClientPlayNetworking.canSend(RaidUiActionPayload.TYPE);
    }

    public static boolean sendAction(RaidUiAction action) {
        if (action == null || !action.isValid()) {
            LOG.debug("Rejecting invalid raid_ui_c2s action: {}", action);
            return false;
        }
        if (!canSend()) {
            LOG.debug("raid_ui_c2s not sendable yet; dropping {}", action);
            return false;
        }
        try {
            byte[] encoded = RaidUiProtocolCodec.encodeActionC2S(action);
            ClientPlayNetworking.send(new RaidUiActionPayload(encoded));
            return true;
        } catch (Exception ex) {
            LOG.debug("raid_ui_c2s send failed: {}", action, ex);
            return false;
        }
    }

    public static boolean refresh() {
        return sendAction(RaidUiAction.refresh());
    }

    public static boolean close() {
        return sendAction(RaidUiAction.close());
    }

    public static boolean selectTier(String tierId) {
        return sendAction(RaidUiAction.selectTier(tierId));
    }

    public static boolean startRun() {
        return sendAction(RaidUiAction.startRun());
    }

    public static boolean joinRun() {
        return sendAction(RaidUiAction.joinRun());
    }

    public static boolean cancelWait() {
        return sendAction(RaidUiAction.cancelWait());
    }

    public static boolean partyCreate() {
        return sendAction(RaidUiAction.partyCreate());
    }

    public static boolean partyLeave() {
        return sendAction(RaidUiAction.partyLeave());
    }

    public static boolean partyReady() {
        return sendAction(RaidUiAction.partyReady());
    }

    public static boolean partyInvite(String target) {
        return sendAction(RaidUiAction.partyInvite(target));
    }

    public static boolean partyAccept(String leaderUuid) {
        return sendAction(RaidUiAction.partyAccept(leaderUuid));
    }

    public static boolean partyKick(String targetUuid) {
        return sendAction(RaidUiAction.partyKick(targetUuid));
    }

    public static boolean sellArtifacts() {
        return sendAction(RaidUiAction.sellArtifacts());
    }

    public static boolean openClassic() {
        return sendAction(RaidUiAction.openClassic());
    }

    public static boolean opEnd() {
        return sendAction(RaidUiAction.opEnd());
    }

    public static boolean opRebuild(String seedArg) {
        return sendAction(RaidUiAction.opRebuild(seedArg));
    }

    public static boolean opResetCooldown(String playerArg) {
        return sendAction(RaidUiAction.opResetCooldown(playerArg));
    }

    public static boolean opGiveSamples() {
        return sendAction(RaidUiAction.opGiveSamples());
    }

    public record RaidUiSnapshotPayload(byte[] data) implements CustomPacketPayload {
        public static final Type<RaidUiSnapshotPayload> TYPE = new Type<>(RAID_UI_S2C_CHANNEL);
        public static final StreamCodec<FriendlyByteBuf, RaidUiSnapshotPayload> STREAM_CODEC =
                StreamCodec.of(
                        (buf, payload) -> buf.writeBytes(payload.data()),
                        buf -> new RaidUiSnapshotPayload(
                                readRemainder(buf, RaidUiProtocolCodec.MAX_S2C_BYTES)));

        @Override
        public Type<? extends CustomPacketPayload> type() {
            return TYPE;
        }
    }

    public record RaidUiActionPayload(byte[] data) implements CustomPacketPayload {
        public static final Type<RaidUiActionPayload> TYPE = new Type<>(RAID_UI_C2S_CHANNEL);
        public static final StreamCodec<FriendlyByteBuf, RaidUiActionPayload> STREAM_CODEC =
                StreamCodec.of(
                        (buf, payload) -> buf.writeBytes(payload.data()),
                        buf -> new RaidUiActionPayload(
                                readRemainder(buf, RaidUiProtocolCodec.MAX_C2S_BYTES)));

        @Override
        public Type<? extends CustomPacketPayload> type() {
            return TYPE;
        }
    }

    private static byte[] readRemainder(FriendlyByteBuf buf, int maxBytes) {
        int readable = buf.readableBytes();
        if (readable <= 0 || readable > maxBytes) {
            if (readable > 0) {
                buf.skipBytes(readable);
            }
            return new byte[0];
        }
        byte[] out = new byte[readable];
        buf.readBytes(out);
        return out;
    }
}
