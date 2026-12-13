package dev.fugu.companion.fabric.client.lounge;

import dev.fugu.companion.client.lounge.LoungeAction;
import dev.fugu.companion.client.lounge.LoungeClientState;
import dev.fugu.companion.client.lounge.LoungeDismissedScreens;
import dev.fugu.companion.client.lounge.LoungePayloadGuard;
import dev.fugu.companion.client.lounge.LoungeProtocolCodec;
import dev.fugu.companion.client.lounge.LoungeScreenCloseGuard;
import dev.fugu.companion.client.lounge.LoungeSnapshot;
import dev.fugu.companion.client.lounge.RouletteAction;
import dev.fugu.companion.client.lounge.RouletteClientState;
import dev.fugu.companion.client.lounge.RouletteProtocolCodec;
import dev.fugu.companion.client.lounge.RouletteSnapshot;
import java.util.List;
import java.util.Locale;
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientLevelEvents;
import net.fabricmc.fabric.api.client.networking.v1.ClientPlayConnectionEvents;
import net.fabricmc.fabric.api.client.networking.v1.ClientPlayNetworking;
import net.fabricmc.fabric.api.networking.v1.PayloadTypeRegistry;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.client.gui.screens.inventory.AbstractContainerScreen;
import net.minecraft.client.gui.screens.inventory.CreativeModeInventoryScreen;
import net.minecraft.client.gui.screens.inventory.InventoryScreen;
import net.minecraft.network.FriendlyByteBuf;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.network.protocol.common.custom.CustomPacketPayload;
import net.minecraft.resources.Identifier;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Fabric networking for {@code fugu:lounge_s2c} ({@code FLG1} v1) and {@code fugu:lounge_c2s}
 * ({@code FLA1} v1).
 */
public final class LoungeNetworking {
    private static final Logger LOG = LoggerFactory.getLogger("fugu-companion");
    public static final Identifier LOUNGE_S2C_CHANNEL =
            Identifier.fromNamespaceAndPath("fugu", "lounge_s2c");
    public static final Identifier LOUNGE_C2S_CHANNEL =
            Identifier.fromNamespaceAndPath("fugu", "lounge_c2s");
    public static final Identifier LOUNGE_ROULETTE_S2C_CHANNEL =
            Identifier.fromNamespaceAndPath("fugu", "lounge_roulette_s2c");
    public static final Identifier LOUNGE_ROULETTE_C2S_CHANNEL =
            Identifier.fromNamespaceAndPath("fugu", "lounge_roulette_c2s");

    /** Locally closed screens remembered to suppress delayed non-OPEN snapshot re-popups. */
    private static final LoungeDismissedScreens DISMISSED_SCREENS = new LoungeDismissedScreens();

    private LoungeNetworking() {}

    /**
     * Whether an incoming snapshot may auto-open a lounge screen over {@code active}: only over
     * no screen or a replaceable container screen (chest menus). The personal inventory screen
     * and overlay screens such as the death screen are never stolen.
     */
    static boolean canAutoOpenOver(Screen active) {
        return active == null
                || (active instanceof AbstractContainerScreen<?>
                        && !(active instanceof InventoryScreen)
                        && !(active instanceof CreativeModeInventoryScreen));
    }

    static LoungeDismissedScreens dismissedScreens() {
        return DISMISSED_SCREENS;
    }

    public static void register() {
        PayloadTypeRegistry.clientboundPlay()
                .register(LoungeSnapshotPayload.TYPE, LoungeSnapshotPayload.STREAM_CODEC);
        PayloadTypeRegistry.serverboundPlay()
                .register(LoungeActionPayload.TYPE, LoungeActionPayload.STREAM_CODEC);
        PayloadTypeRegistry.clientboundPlay()
                .register(RouletteSnapshotPayload.TYPE, RouletteSnapshotPayload.STREAM_CODEC);
        PayloadTypeRegistry.serverboundPlay()
                .register(RouletteActionPayload.TYPE, RouletteActionPayload.STREAM_CODEC);

        ClientPlayNetworking.registerGlobalReceiver(
                LoungeSnapshotPayload.TYPE,
                (payload, context) ->
                        context.client()
                                .execute(
                                        () -> {
                                            try {
                                                LoungeSnapshot snap =
                                                        LoungeClientState.get()
                                                                .onSnapshotBytes(payload.data());
                                                handleSnapshot(context.client(), snap);
                                            } catch (Exception ex) {
                                                LOG.debug("lounge_s2c decode failed", ex);
                                            }
                                        }));

        ClientPlayNetworking.registerGlobalReceiver(
                RouletteSnapshotPayload.TYPE,
                (payload, context) ->
                        context.client()
                                .execute(
                                        () -> {
                                            try {
                                                RouletteSnapshot snap =
                                                        RouletteClientState.get()
                                                                .onSnapshotBytes(payload.data());
                                                handleRouletteSnapshot(context.client(), snap);
                                            } catch (Exception ex) {
                                                LOG.debug("lounge_roulette_s2c decode failed", ex);
                                            }
                                        }));

        ClientPlayConnectionEvents.DISCONNECT.register(
                (handler, client) -> {
                    if (client != null) {
                        client.execute(() -> clearLoungeOnLeave(client));
                    } else {
                        clearLoungeStates();
                    }
                });
        ClientLevelEvents.AFTER_CLIENT_LEVEL_CHANGE.register(
                (client, level) -> clearLoungeOnLeave(client));

        LOG.info(
                "Lounge channels: {}, {}, {}, {}",
                LOUNGE_S2C_CHANNEL,
                LOUNGE_C2S_CHANNEL,
                LOUNGE_ROULETTE_S2C_CHANNEL,
                LOUNGE_ROULETTE_C2S_CHANNEL);
    }

    /**
     * Disconnect / level-change cleanup for all three lounge screens: clears both client states
     * and, when a lounge screen is active, marks it server-closed <em>before</em> closing it so
     * {@code removed()} cannot emit a stray {@code CLOSE} packet during teardown.
     */
    private static void clearLoungeOnLeave(Minecraft client) {
        clearLoungeStates();
        if (client != null && client.gui != null) {
            Screen active = client.gui.screen();
            LoungeScreenCloseGuard.markAllServerClosed(closeGuardsOf(active));
            if (active instanceof FuguLoungeScreen
                    || active instanceof FuguCardTableScreen
                    || active instanceof FuguRouletteScreen) {
                client.gui.setScreen(null);
            }
        }
    }

    private static void clearLoungeStates() {
        LoungeClientState.get().clear();
        RouletteClientState.get().clear();
        DISMISSED_SCREENS.clear();
    }

    private static List<LoungeScreenCloseGuard> closeGuardsOf(Screen active) {
        if (active instanceof FuguLoungeScreen screen) {
            return List.of(screen.closeGuard());
        }
        if (active instanceof FuguCardTableScreen screen) {
            return List.of(screen.closeGuard());
        }
        if (active instanceof FuguRouletteScreen screen) {
            return List.of(screen.closeGuard());
        }
        return List.of();
    }

    private static void handleSnapshot(Minecraft client, LoungeSnapshot snap) {
        if (client == null || snap == null) {
            return;
        }
        Screen active = client.gui.screen();
        if (!snap.open()) {
            if (active instanceof FuguLoungeScreen loungeScreen) {
                String curId = loungeScreen.currentSnapshot().installId();
                if (snap.installId().isEmpty() || snap.installId().equals(curId)) {
                    loungeScreen.markServerClosed();
                    client.gui.setScreen(null);
                }
            } else if (active instanceof FuguCardTableScreen tableScreen) {
                String curId = tableScreen.currentSnapshot().installId();
                if (snap.installId().isEmpty() || snap.installId().equals(curId)) {
                    tableScreen.markServerClosed();
                    client.gui.setScreen(null);
                }
            }
            return;
        }

        String kind = snap.screenKind().trim().toUpperCase(Locale.ROOT);
        if ("LAUNCHER".equals(kind)) {
            if (active instanceof FuguLoungeScreen loungeScreen) {
                loungeScreen.onSnapshotUpdated(snap);
                DISMISSED_SCREENS.clearDismissedFor(kind, snap.installId());
            } else if (active instanceof FuguCardTableScreen tableScreen) {
                tableScreen.markServerClosed();
                DISMISSED_SCREENS.clearDismissedFor(kind, snap.installId());
                client.gui.setScreen(new FuguLoungeScreen(null));
            } else if (active instanceof FuguRouletteScreen rouletteScreen) {
                rouletteScreen.markServerClosed();
                DISMISSED_SCREENS.clearDismissedFor(kind, snap.installId());
                client.gui.setScreen(new FuguLoungeScreen(null));
            } else if (canAutoOpenOver(active)
                    && !DISMISSED_SCREENS.shouldSuppressAutoOpen(kind, snap.installId(), snap.lastEventKind())) {
                DISMISSED_SCREENS.clearDismissedFor(kind, snap.installId());
                client.gui.setScreen(new FuguLoungeScreen(null));
            }
            return;
        }

        if ("CARD_TABLE".equals(kind) || "POKER_TABLE".equals(kind) || "TABLE".equals(kind)) {
            if (active instanceof FuguCardTableScreen tableScreen) {
                tableScreen.onSnapshotUpdated(snap);
                DISMISSED_SCREENS.clearDismissedFor(kind, snap.installId());
            } else if (active instanceof FuguLoungeScreen loungeScreen) {
                loungeScreen.markServerClosed();
                DISMISSED_SCREENS.clearDismissedFor(kind, snap.installId());
                client.gui.setScreen(new FuguCardTableScreen(null));
            } else if (canAutoOpenOver(active)
                    && !DISMISSED_SCREENS.shouldSuppressAutoOpen(kind, snap.installId(), snap.lastEventKind())) {
                DISMISSED_SCREENS.clearDismissedFor(kind, snap.installId());
                client.gui.setScreen(new FuguCardTableScreen(null));
            }
        }
    }

    private static void handleRouletteSnapshot(Minecraft client, RouletteSnapshot snap) {
        if (client == null || snap == null) {
            return;
        }
        Screen active = client.gui.screen();
        if (!snap.open()) {
            if (active instanceof FuguRouletteScreen rouletteScreen) {
                String curId = rouletteScreen.currentSnapshot().installId();
                if (snap.installId().isEmpty() || snap.installId().equals(curId)) {
                    rouletteScreen.markServerClosed();
                    client.gui.setScreen(null);
                }
            }
            return;
        }

        if (active instanceof FuguRouletteScreen rouletteScreen) {
            rouletteScreen.onSnapshotUpdated(snap);
            DISMISSED_SCREENS.clearDismissedFor("ROULETTE", snap.installId());
        } else if (active instanceof FuguLoungeScreen loungeScreen) {
            loungeScreen.markServerClosed();
            DISMISSED_SCREENS.clearDismissedFor("ROULETTE", snap.installId());
            client.gui.setScreen(new FuguRouletteScreen(null));
        } else if (canAutoOpenOver(active)
                && LoungeDismissedScreens.shouldAutoOpenRoulette(snap.lastEventKind())
                && !DISMISSED_SCREENS.shouldSuppressAutoOpen("ROULETTE", snap.installId(), snap.lastEventKind())) {
            DISMISSED_SCREENS.clearDismissedFor("ROULETTE", snap.installId());
            client.gui.setScreen(new FuguRouletteScreen(null));
        }
    }

    public static boolean canSend() {
        Minecraft client = Minecraft.getInstance();
        return client != null
                && client.getConnection() != null
                && ClientPlayNetworking.canSend(LoungeActionPayload.TYPE);
    }

    public static boolean sendAction(LoungeAction action) {
        if (action == null || !action.isValid()) {
            LOG.debug("Rejecting invalid lounge_c2s action: {}", action);
            return false;
        }
        if (!canSend()) {
            LOG.debug("lounge_c2s not sendable yet; dropping {}", action);
            return false;
        }
        try {
            byte[] encoded = LoungeProtocolCodec.encodeActionC2S(action);
            ClientPlayNetworking.send(new LoungeActionPayload(encoded));
            if (LoungeAction.ACT_CLOSE.equals(action.actionType())) {
                LoungeSnapshot state = LoungeClientState.get().current();
                String install = action.installId().isEmpty()
                        ? (state == null ? "" : state.installId())
                        : action.installId();
                boolean stateOpen = state != null && state.open();
                String stateInstall = state == null ? "" : state.installId();
                // Borrow the kind only from the matching, still-open state snapshot; an
                // old-generation CLOSE must not pollute the dismissal record.
                String kind = stateOpen && install.equals(stateInstall) ? state.screenKind() : "";
                DISMISSED_SCREENS.recordLocalCloseIfCurrent(
                        kind, install, action.longArg(), stateOpen, stateInstall,
                        state == null ? 0L : state.statusBannerSeq());
            }
            return true;
        } catch (Exception ex) {
            LOG.debug("lounge_c2s send failed: {}", action, ex);
            return false;
        }
    }

    public static boolean canSendRoulette() {
        Minecraft client = Minecraft.getInstance();
        return client != null
                && client.getConnection() != null
                && ClientPlayNetworking.canSend(RouletteActionPayload.TYPE);
    }

    public static boolean sendRouletteAction(RouletteAction action) {
        if (action == null || !action.isValid()) {
            LOG.debug("Rejecting invalid lounge_roulette_c2s action: {}", action);
            return false;
        }
        if (!canSendRoulette()) {
            LOG.debug("lounge_roulette_c2s not sendable yet; dropping {}", action);
            return false;
        }
        try {
            byte[] encoded = RouletteProtocolCodec.encodeActionC2S(action);
            ClientPlayNetworking.send(new RouletteActionPayload(encoded));
            if (RouletteAction.ACT_CLOSE.equals(action.actionType())) {
                RouletteSnapshot state = RouletteClientState.get().current();
                String install = action.installId().isEmpty()
                        ? (state == null ? "" : state.installId())
                        : action.installId();
                DISMISSED_SCREENS.recordLocalCloseIfCurrent(
                        "ROULETTE", install, action.longArg(),
                        state != null && state.open(),
                        state == null ? "" : state.installId(),
                        state == null ? 0L : state.statusBannerSeq());
            }
            return true;
        } catch (Exception ex) {
            LOG.debug("lounge_roulette_c2s send failed: {}", action, ex);
            return false;
        }
    }

    public record RouletteSnapshotPayload(byte[] data) implements CustomPacketPayload {
        public static final CustomPacketPayload.Type<RouletteSnapshotPayload> TYPE =
                new CustomPacketPayload.Type<>(LOUNGE_ROULETTE_S2C_CHANNEL);

        public static final StreamCodec<FriendlyByteBuf, RouletteSnapshotPayload> STREAM_CODEC =
                StreamCodec.of(
                        (buf, payload) -> buf.writeBytes(payload.data()),
                        buf -> new RouletteSnapshotPayload(readRemainder(buf)));

        @Override
        public Type<? extends CustomPacketPayload> type() {
            return TYPE;
        }
    }

    public record RouletteActionPayload(byte[] data) implements CustomPacketPayload {
        public static final CustomPacketPayload.Type<RouletteActionPayload> TYPE =
                new CustomPacketPayload.Type<>(LOUNGE_ROULETTE_C2S_CHANNEL);

        public static final StreamCodec<FriendlyByteBuf, RouletteActionPayload> STREAM_CODEC =
                StreamCodec.of(
                        (buf, payload) -> buf.writeBytes(payload.data()),
                        buf -> new RouletteActionPayload(readRemainder(buf)));

        @Override
        public Type<? extends CustomPacketPayload> type() {
            return TYPE;
        }
    }

    public record LoungeSnapshotPayload(byte[] data) implements CustomPacketPayload {
        public static final CustomPacketPayload.Type<LoungeSnapshotPayload> TYPE =
                new CustomPacketPayload.Type<>(LOUNGE_S2C_CHANNEL);

        public static final StreamCodec<FriendlyByteBuf, LoungeSnapshotPayload> STREAM_CODEC =
                StreamCodec.of(
                        (buf, payload) -> buf.writeBytes(payload.data()),
                        buf -> new LoungeSnapshotPayload(readRemainder(buf)));

        @Override
        public Type<? extends CustomPacketPayload> type() {
            return TYPE;
        }
    }

    public record LoungeActionPayload(byte[] data) implements CustomPacketPayload {
        public static final CustomPacketPayload.Type<LoungeActionPayload> TYPE =
                new CustomPacketPayload.Type<>(LOUNGE_C2S_CHANNEL);

        public static final StreamCodec<FriendlyByteBuf, LoungeActionPayload> STREAM_CODEC =
                StreamCodec.of(
                        (buf, payload) -> buf.writeBytes(payload.data()),
                        buf -> new LoungeActionPayload(readRemainder(buf)));

        @Override
        public Type<? extends CustomPacketPayload> type() {
            return TYPE;
        }
    }

    /**
     * Reads the remaining payload bytes, but checks the size limit <em>before</em> allocating:
     * oversized or negative sizes are skipped without allocation and yield an empty payload
     * (which the codecs then reject), preventing OOM from a hostile/corrupt peer.
     */
    private static byte[] readRemainder(FriendlyByteBuf buf) {
        int readableBytes = buf.readableBytes();
        if (!LoungePayloadGuard.isAcceptableSize(readableBytes)) {
            if (readableBytes > 0) {
                buf.skipBytes(readableBytes);
            }
            LOG.debug("Rejecting oversized lounge payload: {} bytes", readableBytes);
            return new byte[0];
        }
        byte[] out = new byte[readableBytes];
        buf.readBytes(out);
        return out;
    }
}
