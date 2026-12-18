package dev.fugu.companion.fabric.client.onboarding;

import dev.fugu.companion.client.boss.BossRenderClientState;
import dev.fugu.companion.client.combat.CombatHudState;
import dev.fugu.companion.client.market.MarketClientState;
import dev.fugu.companion.client.onboarding.OnboardingClientState;
import dev.fugu.companion.client.onboarding.OnboardingProtocolCodec;
import dev.fugu.companion.client.raid.RaidHudState;
import dev.fugu.companion.fabric.client.CombatStudioOverlay;
import java.util.Optional;
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientTickEvents;
import net.fabricmc.fabric.api.client.networking.v1.ClientPlayNetworking;
import net.fabricmc.fabric.api.networking.v1.PayloadTypeRegistry;
import net.minecraft.client.Minecraft;
import net.minecraft.client.resources.sounds.SimpleSoundInstance;
import net.minecraft.network.FriendlyByteBuf;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.network.protocol.common.custom.CustomPacketPayload;
import net.minecraft.resources.Identifier;
import net.minecraft.sounds.SoundEvents;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Fabric transport for {@code fugu:onboarding_s2c} / {@code fugu:onboarding_c2s}
 * (B-239 ﾂｧ3-2), following the {@code HubNetworking} payload pattern. Decoded messages are
 * applied on the client thread: snapshots/welcome/celebrate also feed the companion-client
 * {@link OnboardingClientState}, while the fabric {@link OnboardingClientController} owns
 * the stable-moment welcome opening, toast suppression decisions and the once-only
 * celebrate sound.
 */
public final class OnboardingNetworking {
    private static final Logger LOG = LoggerFactory.getLogger("fugu-companion");
    public static final Identifier S2C_CHANNEL =
            Identifier.fromNamespaceAndPath("fugu", "onboarding_s2c");
    public static final Identifier C2S_CHANNEL =
            Identifier.fromNamespaceAndPath("fugu", "onboarding_c2s");

    public static final int REASON_AUTO = 0;
    public static final int REASON_REPLAY = 1;

    private static volatile boolean registered;

    private OnboardingNetworking() {}

    public static void register() {
        if (registered) {
            return;
        }
        registered = true;
        PayloadTypeRegistry.clientboundPlay().register(S2cPayload.TYPE, S2cPayload.STREAM_CODEC);
        PayloadTypeRegistry.serverboundPlay().register(C2sPayload.TYPE, C2sPayload.STREAM_CODEC);

        ClientPlayNetworking.registerGlobalReceiver(
                S2cPayload.TYPE,
                (payload, context) -> {
                    byte[] data = payload.data();
                    if (data.length == 0 || data.length > OnboardingProtocolCodec.MAX_S2C_BYTES) {
                        return;
                    }
                    context.client().execute(() -> handleS2cBytes(context.client(), data));
                });

        ClientTickEvents.END_CLIENT_TICK.register(OnboardingNetworking::tick);

        LOG.info("Onboarding channels registered: {}, {}", S2C_CHANNEL, C2S_CHANNEL);
    }

    /** join/disconnect reset: clears both the fabric controller and the companion-client state. */
    public static void resetState() {
        OnboardingClientController.get().reset();
        OnboardingClientState.get().reset();
    }

    public static Optional<OnboardingSnapshotView> snapshotView() {
        return OnboardingClientController.get().snapshot();
    }

    public static Optional<OnboardingClientController.ActiveToast> activeToast(long nowMs) {
        return OnboardingClientController.get().activeToast(nowMs);
    }

    // ------------------------------------------------------------------ receiving

    static void handleS2cBytes(Minecraft client, byte[] bytes) {
        Optional<OnboardingProtocolCodec.S2c> decoded = OnboardingProtocolCodec.decodeS2c(bytes);
        if (decoded.isEmpty()) {
            return;
        }
        OnboardingProtocolCodec.S2c message = decoded.get();
        long nowMs = System.currentTimeMillis();
        if (message instanceof OnboardingProtocolCodec.Snapshot snapshot) {
            OnboardingClientState.get().applySnapshot(snapshot.snapshot());
            OnboardingClientController.get().onSnapshot(
                    OnboardingSnapshotBridge.from(snapshot.snapshot()));
        } else if (message instanceof OnboardingProtocolCodec.WelcomeOffer offer) {
            OnboardingClientState.get().applyWelcomeOffer(offer);
            OnboardingClientController.get().queueWelcome(
                    offer.reason() == REASON_AUTO
                            ? OnboardingClientController.WelcomeKind.AUTO
                            : OnboardingClientController.WelcomeKind.REPLAY);
        } else if (message instanceof OnboardingProtocolCodec.ToastOffer offer) {
            handleToastOffer(client, offer, nowMs);
        } else if (message instanceof OnboardingProtocolCodec.Celebrate celebrate) {
            OnboardingClientState.get().applyCelebrate(celebrate);
            // The once-only latch is consumed only when the sound was really played;
            // a failed playback (no sound manager yet) stays retryable on redelivery.
            if (!OnboardingClientController.get().hasCelebrated() && playCelebrateSound(client)) {
                OnboardingClientController.get().markCelebrateOnce();
                OnboardingClientState.get().takeCelebrate();
            }
        }
    }

    private static void handleToastOffer(
            Minecraft client, OnboardingProtocolCodec.ToastOffer offer, long nowMs) {
        OnboardingToastGate.Inputs inputs =
                new OnboardingToastGate.Inputs(
                        isRaidActive(),
                        isBossPresent(nowMs),
                        CombatStudioOverlay.isCutinHidingOtherHud(),
                        isScreenOpen(client),
                        isHudHidden(client),
                        false,
                        false,
                        isMarketToastActive(nowMs));
        OnboardingToastGate.Decision decision =
                OnboardingClientController.get().offerToast(offer.toastId(), offer.text(), nowMs, inputs);
        if (OnboardingToastGate.isShow(decision)) {
            // Display has started; mirror into the companion-client state and ack with
            // TOAST_SHOWN. If the ack cannot be sent, roll the local display back so
            // the toast stays unconfirmed and the server redelivery displays it afresh.
            OnboardingClientState.get().applyToastOffer(offer, nowMs);
            if (!sendToastShown(offer.toastId())) {
                OnboardingClientController.get().rollbackToast(offer.toastId());
                OnboardingClientState.get().clearToast();
            }
        } else if (OnboardingToastGate.isResendShown(decision)) {
            // Already displayed (or finished displaying): re-ack TOAST_SHOWN so the
            // server confirms its pending bit, without ever re-displaying the toast.
            sendToastShown(offer.toastId());
        } else {
            sendToastSuppressed(offer.toastId());
        }
    }

    private static boolean isMarketToastActive(long nowMs) {
        try {
            return !MarketClientState.get().activeToasts(nowMs).isEmpty();
        } catch (Throwable t) {
            return false;
        }
    }

    /** Returns true only when the celebrate sound was actually handed to the sound manager. */
    private static boolean playCelebrateSound(Minecraft client) {
        try {
            if (client == null || client.getSoundManager() == null) {
                return false;
            }
            client.getSoundManager().play(
                    SimpleSoundInstance.forUI(
                            SoundEvents.UI_TOAST_CHALLENGE_COMPLETE, 1.0f, 0.7f));
            return true;
        } catch (Exception ex) {
            LOG.debug("onboarding celebrate sound failed: {}", ex.getClass().getSimpleName());
            return false;
        }
    }

    // ------------------------------------------------------------------ tick / welcome

    static void tick(Minecraft client) {
        if (client == null) {
            return;
        }
        if (OnboardingClientController.get().pendingWelcome().isEmpty()) {
            // Drop a stale companion-client mirror left behind by a latched AUTO offer.
            if (OnboardingClientController.get().hasConsumedAutoWelcome()) {
                OnboardingClientState.get().consumeWelcomeOffer();
            }
            return;
        }
        // Never consume the offer before the screen can actually be installed.
        if (client.gui == null) {
            return;
        }
        long nowMs = System.currentTimeMillis();
        boolean stable =
                OnboardingWelcomeGate.isStable(
                        new OnboardingWelcomeGate.Inputs(
                                client.player != null,
                                client.level != null,
                                isScreenOpen(client),
                                isOverlayPresent(client),
                                isRaidActive(),
                                isBossPresent(nowMs),
                                CombatStudioOverlay.isCutinHidingOtherHud(),
                                client.player != null && client.player.isDeadOrDying(),
                                client.player != null && client.player.isPassenger(),
                                client.player != null && client.player.isSpectator(),
                                CombatHudState.get().hasState(),
                                CombatHudState.get().isCombatMode()));
        Optional<OnboardingClientController.WelcomeKind> kind =
                OnboardingClientController.get().pollWelcomeToOpen(stable);
        if (kind.isEmpty()) {
            return;
        }
        // Consume the companion-client mirror too so its pending offer never goes stale.
        OnboardingClientState.get().consumeWelcomeOffer();
        OnboardingSnapshotView view =
                OnboardingClientController.get().snapshot().orElse(OnboardingSnapshotView.empty());
        WelcomeGuideScreen screen =
                new WelcomeGuideScreen(
                        kind.get() == OnboardingClientController.WelcomeKind.AUTO,
                        view.tradersAvailable(),
                        view.leftAltAvailable());
        client.gui.setScreen(screen);
    }

    private static boolean isRaidActive() {
        try {
            return RaidHudState.get().snapshot().active();
        } catch (Throwable t) {
            return false;
        }
    }

    private static boolean isBossPresent(long nowMs) {
        try {
            return BossRenderClientState.get().sample(nowMs).isPresent();
        } catch (Throwable t) {
            return false;
        }
    }

    private static boolean isScreenOpen(Minecraft client) {
        return client == null || client.gui == null || client.gui.screen() != null;
    }

    private static boolean isHudHidden(Minecraft client) {
        return client == null || client.gui == null || client.gui.hud.isHidden();
    }

    private static boolean isOverlayPresent(Minecraft client) {
        try {
            return client != null && client.gui != null && client.gui.overlay() != null;
        } catch (Throwable t) {
            return false;
        }
    }

    // ------------------------------------------------------------------ sending

    public static boolean canSend() {
        try {
            return ClientPlayNetworking.canSend(C2sPayload.TYPE);
        } catch (Exception ex) {
            return false;
        }
    }

    public static boolean sendHubShown() {
        return sendC2s(new OnboardingProtocolCodec.HubShown());
    }

    public static boolean sendWelcomeShown() {
        return sendC2s(new OnboardingProtocolCodec.WelcomeShown());
    }

    public static boolean sendToastShown(int toastId) {
        try {
            return sendC2s(new OnboardingProtocolCodec.ToastShown(toastId));
        } catch (IllegalArgumentException ex) {
            return false;
        }
    }

    public static boolean sendToastSuppressed(int toastId) {
        try {
            return sendC2s(new OnboardingProtocolCodec.ToastSuppressed(toastId));
        } catch (IllegalArgumentException ex) {
            return false;
        }
    }

    private static boolean sendC2s(OnboardingProtocolCodec.C2s message) {
        try {
            byte[] data = OnboardingProtocolCodec.encodeC2s(message);
            if (data.length == 0 || data.length > OnboardingProtocolCodec.MAX_C2S_BYTES) {
                return false;
            }
            if (!ClientPlayNetworking.canSend(C2sPayload.TYPE)) {
                return false;
            }
            ClientPlayNetworking.send(new C2sPayload(data));
            return true;
        } catch (Exception ex) {
            LOG.debug("onboarding c2s send failed err={}", ex.getClass().getSimpleName());
            return false;
        }
    }

    // ------------------------------------------------------------------ payloads

    public record S2cPayload(byte[] data) implements CustomPacketPayload {
        public static final CustomPacketPayload.Type<S2cPayload> TYPE =
                new CustomPacketPayload.Type<>(S2C_CHANNEL);

        public static final StreamCodec<FriendlyByteBuf, S2cPayload> STREAM_CODEC =
                StreamCodec.of(
                        (buf, payload) -> buf.writeBytes(payload.data()),
                        buf -> new S2cPayload(readBoundedRemainder(buf, OnboardingProtocolCodec.MAX_S2C_BYTES)));

        @Override
        public Type<? extends CustomPacketPayload> type() {
            return TYPE;
        }
    }

    public record C2sPayload(byte[] data) implements CustomPacketPayload {
        public static final CustomPacketPayload.Type<C2sPayload> TYPE =
                new CustomPacketPayload.Type<>(C2S_CHANNEL);

        public static final StreamCodec<FriendlyByteBuf, C2sPayload> STREAM_CODEC =
                StreamCodec.of(
                        (buf, payload) -> buf.writeBytes(payload.data()),
                        buf -> new C2sPayload(readBoundedRemainder(buf, OnboardingProtocolCodec.MAX_C2S_BYTES)));

        @Override
        public Type<? extends CustomPacketPayload> type() {
            return TYPE;
        }
    }

    private static byte[] readBoundedRemainder(FriendlyByteBuf buf, int maxBytes) {
        int readable = buf.readableBytes();
        if (readable <= 0) {
            return new byte[0];
        }
        if (readable > maxBytes) {
            buf.skipBytes(readable);
            return new byte[0];
        }
        byte[] out = new byte[readable];
        buf.readBytes(out);
        return out;
    }
}

