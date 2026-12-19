package dev.fugu.companion.fabric.client.gacha;

import dev.fugu.companion.client.gacha.GachaAction;
import dev.fugu.companion.client.gacha.GachaClientState;
import dev.fugu.companion.client.gacha.GachaProtocolCodec;
import dev.fugu.companion.client.gacha.GachaSnapshot;
import java.util.UUID;
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientTickEvents;
import net.fabricmc.fabric.api.client.networking.v1.ClientPlayConnectionEvents;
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
 * Networking for {@code fugu:gacha_s2c} ({@code FGC1} v1) and {@code fugu:gacha_c2s} ({@code FGK1}
 * v1), B-248 contract 6 client side:
 *
 * <ul>
 *   <li>Every C2S packet carries {@code clientCaps="companion_reroll_v1"}, the current {@code
 *       screenGen}, a per-press UUID {@code requestId} for durable ops, and the expected
 *       session/cost snapshot the press was based on.
 *   <li>Server-originated opens drive the {@code UNESTABLISHED -> ESTABLISHING -> ESTABLISHED}
 *       bootstrap in {@link GachaClientState}; discarded snapshots (foreign generation, stale seq)
 *       never reach the screen.
 *   <li>Durable presses hold a single in-flight lock released only by a matching {@code lastAck},
 *       a screen (re)open, or disconnect (design contract 4.4). There is no client timeout
 *       release: freeing the lock on elapsed time and pressing again would mint a new UUID and
 *       could double-execute a durable op still in flight server-side.
 *   <li>B-279 B-5 (GUX07): a server-originated open arriving while another custom screen is
 *       showing is deferred ({@code pendingGachaOpen}) and drained on the client tick after that
 *       screen closes; container screens keep the legacy close-then-open behavior.
 *   <li>B-279 B-6 (GUX09): sends report a {@link SendResult} (OK / NOT_ACTIONABLE / LOCKED /
 *       INVALID / ERROR) so the screen can sound only on success and show the failure reason
 *       otherwise.
 * </ul>
 */
public final class GachaNetworking {
    private static final Logger LOG = LoggerFactory.getLogger("fugu-companion");
    public static final Identifier GACHA_S2C_CHANNEL =
            Identifier.fromNamespaceAndPath("fugu", "gacha_s2c");
    public static final Identifier GACHA_C2S_CHANNEL =
            Identifier.fromNamespaceAndPath("fugu", "gacha_c2s");

    /**
     * B-279 B-5 (GUX07): a server-open request that arrived while another custom screen was
     * showing. Drained on the client tick once that screen closes.
     */
    private static volatile boolean pendingGachaOpen;

    private GachaNetworking() {}

    private static GachaClientState state() {
        return GachaClientState.get();
    }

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
                                                        state().onSnapshotBytes(payload.data());
                                                if (snap == null) {
                                                    // Discarded by the bootstrap machine:
                                                    // stale seq or foreign/pending generation.
                                                    return;
                                                }
                                                Minecraft client = context.client();
                                                if (snap.open()) {
                                                    if (state().phase()
                                                            == GachaClientState.BootstrapPhase
                                                                    .ESTABLISHING) {
                                                        sendOpenPending(state().pendingScreenGen());
                                                    }
                                                    Screen active = client.gui.screen();
                                                    if (active instanceof FuguGachaScreen screen) {
                                                        pendingGachaOpen = false;
                                                        screen.onSnapshotUpdated(snap);
                                                    } else if (active == null
                                                            || active instanceof
                                                                    AbstractContainerScreen<?>) {
                                                        // Container screens keep the legacy
                                                        // close-then-open behavior (B-5).
                                                        pendingGachaOpen = false;
                                                        if (active instanceof
                                                                AbstractContainerScreen<?>) {
                                                            active.onClose();
                                                        }
                                                        client.gui.setScreen(
                                                                new FuguGachaScreen(null));
                                                    } else {
                                                        // B-279 B-5 (GUX07): another custom screen
                                                        // is showing; remember the open request
                                                        // and surface it once that screen closes
                                                        // (drained on the client tick below).
                                                        pendingGachaOpen = true;
                                                    }
                                                } else {
                                                    pendingGachaOpen = false;
                                                    if (client.gui.screen()
                                                            instanceof FuguGachaScreen screen) {
                                                        screen.markServerClosed();
                                                        client.gui.setScreen(null);
                                                    }
                                                }
                                            } catch (Exception ex) {
                                                LOG.debug("gacha_s2c decode failed", ex);
                                            }
                                        }));

        // B-279 B-5 (GUX07): drain a deferred server-originated gacha open once the custom
        // screen that was showing at receipt time has closed (or was replaced by a container).
        ClientTickEvents.END_CLIENT_TICK.register(
                client -> {
                    if (!pendingGachaOpen || client == null) {
                        return;
                    }
                    Screen active = client.gui.screen();
                    if (active instanceof FuguGachaScreen) {
                        pendingGachaOpen = false;
                    } else if (active == null
                            || active instanceof AbstractContainerScreen<?>) {
                        if (active instanceof AbstractContainerScreen<?>) {
                            active.onClose();
                        }
                        pendingGachaOpen = false;
                        client.gui.setScreen(new FuguGachaScreen(null));
                    }
                });

        ClientPlayConnectionEvents.DISCONNECT.register(
                (handler, client) ->
                        client.execute(
                                () -> {
                                    state().reset();
                                    pendingGachaOpen = false;
                                }));

        LOG.info("Gacha channels: {}, {}", GACHA_S2C_CHANNEL, GACHA_C2S_CHANNEL);
    }

    public static boolean canSend() {
        Minecraft client = Minecraft.getInstance();
        return client != null
                && client.getConnection() != null
                && ClientPlayNetworking.canSend(GachaActionPayload.TYPE);
    }

    /**
     * B-279 B-6 (GUX09): result of a C2S send attempt. The screen plays the operation sound only
     * on {@link #OK}; every failure carries a short Japanese reason for the notice strip.
     */
    public enum SendResult {
        OK,
        NOT_ACTIONABLE,
        LOCKED,
        INVALID,
        ERROR;

        public boolean isOk() {
            return this == OK;
        }

        /** Short Japanese reason shown in the screen notice on failure (empty on success). */
        public String noticeJa() {
            return switch (this) {
                case OK -> "";
                case NOT_ACTIONABLE -> "応答待ちです";
                case LOCKED -> "応答待ちです（処理中）";
                case INVALID -> "操作できません";
                case ERROR -> "送信に失敗しました";
            };
        }
    }

    public static SendResult sendAction(GachaAction action) {
        if (action == null || !action.isValid()) {
            LOG.debug("Rejecting invalid gacha_c2s action: {}", action);
            return SendResult.INVALID;
        }
        if (!canSend()) {
            LOG.debug("gacha_c2s not sendable yet; dropping {}", action);
            return SendResult.ERROR;
        }
        try {
            byte[] encoded = GachaProtocolCodec.encodeActionC2S(action);
            ClientPlayNetworking.send(new GachaActionPayload(encoded));
            return SendResult.OK;
        } catch (Exception ex) {
            LOG.debug("gacha_c2s send failed: {}", action, ex);
            return SendResult.ERROR;
        }
    }

    // ---- bootstrap OPEN ----

    /** Sends the pending {@code OPEN(pendingGen)} once per generation. */
    public static SendResult sendOpenPending(long gen) {
        if (gen <= 0L) {
            return SendResult.INVALID;
        }
        if (state().openSentGen() == gen) {
            return SendResult.OK;
        }
        SendResult result =
                sendAction(
                        new GachaAction(
                                "OPEN", "", 0, GachaProtocolCodec.CLIENT_CAP_REROLL_V1, gen, "",
                                "", -1L, -1L));
        if (result.isOk()) {
            state().markOpenSent(gen);
        }
        return result;
    }

    /**
     * Called from {@code FuguGachaScreen.init()} on first creation/resize-rebuild of a screen
     * instance: ESTABLISHED screens allocate a fresh generation (reopen), ESTABLISHING screens
     * make sure their pending OPEN went out, LEGACY_SERVER screens send the plain gen-0 OPEN the
     * old server expects. UNESTABLISHED waits for the server-originated push.
     */
    public static SendResult onScreenOpened() {
        GachaClientState st = state();
        if (st.phase() == GachaClientState.BootstrapPhase.LEGACY_SERVER) {
            // Reopen (plain gen-0 OPEN) is a lock-release path (contract 4.4); beginReopen()
            // covers the new-server phases but the legacy branch bypasses it.
            st.clearInFlight();
            return sendAction(
                    new GachaAction(
                            "OPEN", "", 0, GachaProtocolCodec.CLIENT_CAP_REROLL_V1, 0L, "", "",
                            -1L, -1L));
        }
        long gen = st.beginReopen();
        return gen > 0L ? sendOpenPending(gen) : SendResult.NOT_ACTIONABLE;
    }

    // ---- send helpers ----

    private static SendResult sendPlain(GachaAction base) {
        if (!state().isActionable()) {
            return SendResult.NOT_ACTIONABLE;
        }
        return sendAction(
                base.withTail(
                        GachaProtocolCodec.CLIENT_CAP_REROLL_V1,
                        state().actionScreenGen(),
                        "",
                        "",
                        -1L,
                        -1L));
    }

    private static SendResult sendDurable(
            GachaAction base, String expectedSessionId, long expectedSessionVersion,
            long expectedCostMinor) {
        GachaClientState st = state();
        if (!st.isActionable()) {
            return SendResult.NOT_ACTIONABLE;
        }
        // No timeout release (contract 4.4): while a durable press is in flight, every further
        // press is refused instead of minting a new UUID that could double-execute server-side.
        if (st.hasInFlightRequest()) {
            return SendResult.LOCKED;
        }
        String requestId = UUID.randomUUID().toString();
        GachaAction action =
                base.withTail(
                        GachaProtocolCodec.CLIENT_CAP_REROLL_V1,
                        st.actionScreenGen(),
                        requestId,
                        expectedSessionId,
                        expectedSessionVersion,
                        expectedCostMinor);
        if (!action.isValid()) {
            return SendResult.INVALID;
        }
        if (!st.tryBeginInFlight(requestId)) {
            return SendResult.LOCKED;
        }
        SendResult result = sendAction(action);
        if (!result.isOk()) {
            // sendAction failed before the packet was queued/sent, so the server never
            // saw this requestId: rolling back the local lock cannot double-execute anything.
            st.clearInFlight();
        }
        return result;
    }

    // ---- actions used by the screen / bot scenario ----

    public static SendResult open(String rarity) {
        GachaClientState st = state();
        long gen =
                st.phase() == GachaClientState.BootstrapPhase.ESTABLISHING
                        ? st.pendingScreenGen()
                        : st.actionScreenGen();
        return sendAction(
                GachaAction.open(rarity)
                        .withTail(
                                GachaProtocolCodec.CLIENT_CAP_REROLL_V1, gen, "", "", -1L, -1L));
    }

    public static SendResult selectRarity(String rarity) {
        return sendPlain(GachaAction.selectRarity(rarity));
    }

    public static SendResult pullCoin() {
        GachaSnapshot snap = state().snapshot();
        return sendDurable(GachaAction.pullCoin(), "", -1L, snap.pullCostMinor());
    }

    public static SendResult openTicket(String rarity) {
        return sendDurable(GachaAction.openTicket(rarity), "", -1L, -1L);
    }

    public static SendResult openMulti(String rarity, int count) {
        return sendDurable(GachaAction.openMulti(rarity, count), "", -1L, -1L);
    }

    public static SendResult buyTicket(int count) {
        GachaSnapshot snap = state().snapshot();
        int normCount = count <= 0 ? 1 : count;
        long totalCost = snap.ticketCostMinor() * (long) normCount;
        return sendDurable(GachaAction.buyTicket(count), "", -1L, totalCost);
    }

    /** Explicit companion-session confirm; never sent to legacy/classic sessions. */
    public static SendResult confirmSession() {
        GachaSnapshot snap = state().snapshot();
        if (state().isLegacyServer() || !snap.hasActiveSession()) {
            return SendResult.INVALID;
        }
        return sendDurable(
                GachaAction.confirmSession(snap.activeSessionId(), snap.activeSessionVersion()),
                snap.activeSessionId(),
                snap.activeSessionVersion(),
                -1L);
    }

    public static SendResult claim() {
        return sendDurable(GachaAction.claim(), "", -1L, -1L);
    }

    public static SendResult resume() {
        return sendPlain(GachaAction.resume());
    }

    public static SendResult classic() {
        return sendPlain(GachaAction.classic());
    }

    public static SendResult close() {
        GachaClientState st = state();
        long gen =
                switch (st.phase()) {
                    case ESTABLISHED -> st.currentScreenGen();
                    case ESTABLISHING -> st.pendingScreenGen();
                    default -> 0L;
                };
        return sendAction(
                GachaAction.close()
                        .withTail(GachaProtocolCodec.CLIENT_CAP_REROLL_V1, gen, "", "", -1L, -1L));
    }

    public static SendResult reroll(String mode) {
        GachaSnapshot snap = state().snapshot();
        GachaAction base = GachaAction.reroll(mode);
        if (!base.isValid()) {
            return SendResult.INVALID;
        }
        long cost;
        switch (base.type()) {
            case "REROLL_ITEM" -> cost = snap.rerollItemCostMinor();
            case "REROLL_ENCHANT" -> cost = snap.rerollEnchantCostMinor();
            case "REROLL_LEVEL" -> cost = snap.rerollLevelCostMinor();
            case "REROLL_FULL" -> {
                cost = snap.rerollFullCostMinor();
                if (cost < 0L) {
                    // Full reroll is not presented by legacy servers; never send it there.
                    return SendResult.INVALID;
                }
            }
            default -> cost = -1L;
        }
        return sendDurable(
                base, snap.activeSessionId(), snap.activeSessionVersion(), cost);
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
