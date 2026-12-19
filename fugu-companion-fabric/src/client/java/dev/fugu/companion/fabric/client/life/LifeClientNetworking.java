package dev.fugu.companion.fabric.client.life;

import dev.fugu.companion.fabric.client.hub.HubMenuScreen;
import dev.fugu.life.core.LifeConsentClientState;
import dev.fugu.life.core.LifeWireCodec;
import java.util.List;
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
 * Networking for {@code fugu:life_s2c} (FLF1), {@code fugu:life_hud_s2c} (FLH1),
 * {@code fugu:life_vfx_s2c} (FLV1), and {@code fugu:life_c2s} (FLK1), following the
 * {@code FishingNetworking} payload/receiver pattern. Received frames are decoded
 * by {@link LifeWireCodec} inside {@link LifeClientState}; this class only moves
 * bytes and opens/updates {@link FuguLifeScreen} on explicit open requests.
 */
public final class LifeClientNetworking {
    private static final Logger LOG = LoggerFactory.getLogger("fugu-companion");
    public static final Identifier LIFE_S2C_CHANNEL =
            Identifier.fromNamespaceAndPath("fugu", "life_s2c");
    public static final Identifier LIFE_HUD_S2C_CHANNEL =
            Identifier.fromNamespaceAndPath("fugu", "life_hud_s2c");
    public static final Identifier LIFE_VFX_S2C_CHANNEL =
            Identifier.fromNamespaceAndPath("fugu", "life_vfx_s2c");
    public static final Identifier LIFE_C2S_CHANNEL =
            Identifier.fromNamespaceAndPath("fugu", "life_c2s");

    private LifeClientNetworking() {}

    public static void register() {
        PayloadTypeRegistry.clientboundPlay()
                .register(LifeS2CPayload.TYPE, LifeS2CPayload.STREAM_CODEC);
        PayloadTypeRegistry.clientboundPlay()
                .register(LifeHudS2CPayload.TYPE, LifeHudS2CPayload.STREAM_CODEC);
        PayloadTypeRegistry.clientboundPlay()
                .register(LifeVfxS2CPayload.TYPE, LifeVfxS2CPayload.STREAM_CODEC);
        PayloadTypeRegistry.serverboundPlay()
                .register(LifeC2SPayload.TYPE, LifeC2SPayload.STREAM_CODEC);

        ClientPlayNetworking.registerGlobalReceiver(
                LifeS2CPayload.TYPE,
                (payload, context) ->
                        context.client()
                                .execute(
                                        () -> {
                                            try {
                                                LifeClientState.get().handleBytes(payload.data());
                                                // Only explicit triggers (adopted STATE_PAGE,
                                                // valid current-generation resend after a
                                                // manual close, actionable CONSENT_PROMPT)
                                                // set the pending request in the state;
                                                // ACTION_RESULT/CONSENT_STATUS never do.
                                                if (LifeClientState.get().consumeScreenOpenRequest()) {
                                                    onScreenOpenRequested(context.client());
                                                }
                                            } catch (Exception ex) {
                                                LOG.debug("life_s2c decode failed", ex);
                                            }
                                        }));
        ClientPlayNetworking.registerGlobalReceiver(
                LifeHudS2CPayload.TYPE,
                (payload, context) ->
                        context.client()
                                .execute(
                                        () -> {
                                            try {
                                                LifeClientState.get().handleBytes(payload.data());
                                            } catch (Exception ex) {
                                                LOG.debug("life_hud_s2c decode failed", ex);
                                            }
                                        }));
        ClientPlayNetworking.registerGlobalReceiver(
                LifeVfxS2CPayload.TYPE,
                (payload, context) ->
                        context.client()
                                .execute(
                                        () -> {
                                            try {
                                                LifeClientState.get().handleBytes(payload.data());
                                            } catch (Exception ex) {
                                                LOG.debug("life_vfx_s2c decode failed", ex);
                                            }
                                        }));

        LOG.info(
                "Life channels: {}, {}, {}, {}",
                LIFE_S2C_CHANNEL,
                LIFE_HUD_S2C_CHANNEL,
                LIFE_VFX_S2C_CHANNEL,
                LIFE_C2S_CHANNEL);
    }

    /**
     * Opens (or refreshes) the life screen for an explicit open request while no screen
     * (or only the hub/container screen) is showing, mirroring {@code FishingNetworking}.
     * There is deliberately no time-based manual-close suppression here any more: whether
     * a frame may reopen the screen after ESC is decided in {@link LifeClientState} by
     * generation + {@code stateVersion} (valid current-generation resend reopens, stale
     * generations/versions and late ACTION_RESULT/CONSENT_STATUS frames never do).
     */
    private static void onScreenOpenRequested(Minecraft client) {
        if (client == null || client.gui == null) {
            return;
        }
        var active = client.gui.screen();
        if (active instanceof FuguLifeScreen screen) {
            LifeClientState.get().noteScreenOpened();
            screen.onStateUpdated(LifeClientState.get().screenModel());
            return;
        }
        if (active != null
                && !(active instanceof AbstractContainerScreen<?>)
                && !(active instanceof HubMenuScreen)) {
            return;
        }
        // Resolve the return parent before closing the current screen: a hub-owned
        // open keeps the hub as parent (ESC / the not-server-supported back fallback
        // return there), and a later reopen with no active screen reuses that fact
        // with a fresh hub instance instead of losing the hub return path.
        Screen parent = resolveParentForNewLifeScreen(active);
        if (active != null) {
            active.onClose();
        }
        client.gui.setScreen(new FuguLifeScreen(parent));
        LifeClientState.get().noteScreenOpened();
    }

    /**
     * Parent for a newly created life screen. Hub-active opens return the active
     * hub instance itself; container-active opens return {@code null} (closing a
     * container must land back in the game, not on a stale container screen); a
     * no-screen reopen inherits the retained from-hub fact from {@link LifeClientState}
     * as a fresh {@link HubMenuScreen} (its state is the shared hub state, so a new
     * instance is safe across sessions), or {@code null} when never hub-opened.
     * Any other active screen is unreachable here (the caller returns early) and
     * fails safe to {@code null}.
     */
    static Screen resolveParentForNewLifeScreen(Screen active) {
        if (active instanceof HubMenuScreen) {
            LifeClientState.get().noteScreenOpenedFromHub(true);
            return active;
        }
        if (active instanceof AbstractContainerScreen<?>) {
            LifeClientState.get().noteScreenOpenedFromHub(false);
            return null;
        }
        if (active == null) {
            return LifeClientState.get().wasScreenOpenedFromHub() ? new HubMenuScreen() : null;
        }
        LifeClientState.get().noteScreenOpenedFromHub(false);
        return null;
    }

    /**
     * Called by {@link FuguLifeScreen} when the player closes it manually (ESC / back /
     * direct-command close). Delegates to {@link LifeClientState#noteScreenClosed()} so
     * the screen-visibility lifecycle has a single owner.
     */
    public static void noteManualClose() {
        LifeClientState.get().noteScreenClosed();
    }

    public static boolean canSend() {
        Minecraft client = Minecraft.getInstance();
        return client != null
                && client.getConnection() != null
                && ClientPlayNetworking.canSend(LifeC2SPayload.TYPE);
    }

    /** Encodes and sends one FLK1 message; returns {@code false} when it cannot be sent. */
    public static boolean sendWire(LifeWireCodec.WireMessage message) {
        if (message == null || !canSend()) {
            return false;
        }
        try {
            ClientPlayNetworking.send(new LifeC2SPayload(LifeWireCodec.encode(message)));
            return true;
        } catch (Exception ex) {
            LOG.debug("life_c2s send failed: {}", ex.getMessage());
            return false;
        }
    }

    public static boolean sendQuestClaim(int slot) {
        return sendWire(LifeClientState.get().buildQuestClaim(slot));
    }

    public static boolean sendQuestReroll(int slot) {
        return sendWire(LifeClientState.get().buildQuestReroll(slot));
    }

    public static boolean sendMilestoneClaim(int jobId, int milestoneLevel) {
        return sendWire(LifeClientState.get().buildMilestoneClaim(jobId, milestoneLevel));
    }

    /** B-283 weekly-trial action: 0=deliver boss item, 1=select JOB_XP, 2=claim. */
    public static boolean sendWeeklyTrialAction(int jobId, int action) {
        return sendWire(LifeClientState.get().buildWeeklyTrialAction(jobId, action));
    }

    public static boolean sendToggleSetting(int settingKey, int desiredValue) {
        return sendWire(LifeClientState.get().buildToggleSetting(settingKey, desiredValue));
    }

    public static boolean sendAssignSkill(int jobId, int slot, int skillOrdinal) {
        return sendWire(LifeClientState.get().buildAssignSkill(jobId, slot, skillOrdinal));
    }

    public static boolean sendSwitchMainJobs(List<Integer> jobIds) {
        return sendWire(LifeClientState.get().buildSwitchMainJobs(jobIds));
    }

    public static boolean sendConsentResponse(LifeConsentClientState.BindingKey key, int decision) {
        LifeWireCodec.ConsentResponse message = LifeClientState.get().buildConsentResponse(key, decision);
        boolean sent = sendWire(message);
        if (sent) {
            // Record only after a successful send: the matching ACTION_RESULT
            // resolves this consent locally on the beneficiary client.
            LifeClientState.get().noteConsentResponseSent(message.requestId(), message.consentId());
        }
        return sent;
    }

    /** FLK1 {@code 0x0A} read-only resync; scope {@code 1}=full UI+consent, {@code 2}=HUD only. */
    public static boolean requestSyncState(int syncScope) {
        return sendWire(LifeClientState.get().buildSyncStateRequest(syncScope));
    }

    public record LifeS2CPayload(byte[] data) implements CustomPacketPayload {
        public static final CustomPacketPayload.Type<LifeS2CPayload> TYPE =
                new CustomPacketPayload.Type<>(LIFE_S2C_CHANNEL);

        public static final StreamCodec<FriendlyByteBuf, LifeS2CPayload> STREAM_CODEC =
                StreamCodec.of(
                        (buf, payload) -> buf.writeBytes(payload.data()),
                        buf -> new LifeS2CPayload(readRemainder(buf)));

        @Override
        public Type<? extends CustomPacketPayload> type() {
            return TYPE;
        }
    }

    public record LifeHudS2CPayload(byte[] data) implements CustomPacketPayload {
        public static final CustomPacketPayload.Type<LifeHudS2CPayload> TYPE =
                new CustomPacketPayload.Type<>(LIFE_HUD_S2C_CHANNEL);

        public static final StreamCodec<FriendlyByteBuf, LifeHudS2CPayload> STREAM_CODEC =
                StreamCodec.of(
                        (buf, payload) -> buf.writeBytes(payload.data()),
                        buf -> new LifeHudS2CPayload(readRemainder(buf)));

        @Override
        public Type<? extends CustomPacketPayload> type() {
            return TYPE;
        }
    }

    public record LifeVfxS2CPayload(byte[] data) implements CustomPacketPayload {
        public static final CustomPacketPayload.Type<LifeVfxS2CPayload> TYPE =
                new CustomPacketPayload.Type<>(LIFE_VFX_S2C_CHANNEL);

        public static final StreamCodec<FriendlyByteBuf, LifeVfxS2CPayload> STREAM_CODEC =
                StreamCodec.of(
                        (buf, payload) -> buf.writeBytes(payload.data()),
                        buf -> new LifeVfxS2CPayload(readRemainder(buf)));

        @Override
        public Type<? extends CustomPacketPayload> type() {
            return TYPE;
        }
    }

    public record LifeC2SPayload(byte[] data) implements CustomPacketPayload {
        public static final CustomPacketPayload.Type<LifeC2SPayload> TYPE =
                new CustomPacketPayload.Type<>(LIFE_C2S_CHANNEL);

        public static final StreamCodec<FriendlyByteBuf, LifeC2SPayload> STREAM_CODEC =
                StreamCodec.of(
                        (buf, payload) -> buf.writeBytes(payload.data()),
                        buf -> new LifeC2SPayload(readRemainder(buf)));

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
