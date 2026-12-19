package dev.fugu.companion.fabric.client.tv;

import dev.fugu.tv.core.protocol.TvActionResultFrame;
import dev.fugu.tv.core.protocol.TvInteractionProtocol;
import dev.fugu.tv.core.protocol.TvProtocolCodec;
import dev.fugu.tv.core.protocol.TvSharedMediaView;
import dev.fugu.tv.core.protocol.TvStateAnchorFrame;
import dev.fugu.tv.core.protocol.TvStateAnchorFrame.PlayState;
import dev.fugu.tv.core.protocol.TvSubscriptionAction;
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientTickEvents;
import net.fabricmc.fabric.api.client.networking.v1.ClientPlayConnectionEvents;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.screens.Screen;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Client-side Fugu TV runtime (B-280): right-click edge detection, subscription
 * lifecycle, {@code FTV1} state adoption and playback reconciliation.
 *
 * <p>All mutable state is touched on the client thread: network receivers hop
 * via {@code context.client().execute(...)} (see {@link TvClientNetworking})
 * and tick/connection events already run there. Volatile fields are published
 * for the world renderer and the clientBot reporter.
 */
public final class TvClientRuntime {
    private static final Logger LOG = LoggerFactory.getLogger("fugu-companion");
    private static final int INTERACT_COOLDOWN_TICKS = 10;
    private static final long INTERACT_PENDING_TIMEOUT_TICKS = 100L;
    private static final long PLAYER_RETRY_COOLDOWN_MS = 3_000L;

    private static volatile TvMediaPlayer activePlayer;
    private static volatile TvStateAnchorFrame activeFrame;
    private static volatile String activeTvId;
    private static volatile long activeSubGen;
    private static volatile String playbackUnavailableReason;

    private static String activeMediaKey;
    private static String pendingSubscribeTvId;
    private static String pendingSubscribeRequestId;
    private static long pendingExpectedGeneration;
    private static long lastAppliedStateRevision = -1L;
    private static long requestSeq;

    private static boolean prevKeyUseDown;
    private static int interactCooldownTicks;
    private static boolean interactPending;
    private static long tickCounter;
    private static long pendingInteractTick;
    private static String lastDeadMediaKey;
    private static long lastDeadAtMs;
    private static boolean registered;

    private TvClientRuntime() {}

    public static void register() {
        synchronized (TvClientRuntime.class) {
            if (registered) {
                return;
            }
            registered = true;
        }
        ClientTickEvents.END_CLIENT_TICK.register(TvClientRuntime::onEndTick);
        // JOIN only initialises local state; it never sends a subscription.
        ClientPlayConnectionEvents.JOIN.register(
                (handler, sender, client) -> client.execute(TvClientRuntime::reset));
        ClientPlayConnectionEvents.DISCONNECT.register(
                (handler, client) -> client.execute(TvClientRuntime::reset));
        LOG.info("TvClientRuntime registered");
    }

    private static void onEndTick(Minecraft client) {
        if (client == null) {
            return;
        }
        tickCounter++;
        if (interactCooldownTicks > 0) {
            interactCooldownTicks--;
        }
        if (interactPending && tickCounter - pendingInteractTick > INTERACT_PENDING_TIMEOUT_TICKS) {
            interactPending = false;
        }
        boolean down = false;
        try {
            down = client.options != null
                    && client.options.keyUse != null
                    && client.options.keyUse.isDown();
        } catch (Throwable ignored) {
            down = false;
        }
        // The previous-key state is refreshed every tick, including while a
        // screen is open, so closing a screen with the key still held down
        // cannot produce a stale edge (and clientBot's setDown(true/false)
        // right-click simulation lands on exactly one edge).
        boolean edge = down && !prevKeyUseDown;
        prevKeyUseDown = down;
        if (!edge) {
            return;
        }
        if (client.player == null || client.level == null || client.gui == null) {
            return;
        }
        if (client.gui.screen() != null) {
            return;
        }
        if (interactCooldownTicks > 0 || interactPending) {
            return;
        }
        interactPending = true;
        pendingInteractTick = tickCounter;
        interactCooldownTicks = INTERACT_COOLDOWN_TICKS;
        if (!TvClientNetworking.sendInteract()) {
            interactPending = false;
        }
    }

    /** Handles {@code fugu:tv_interact_s2c} responses (client thread). */
    public static void onInteractResponse(byte[] data) {
        interactPending = false;
        TvInteractionProtocol.Response response;
        try {
            response = TvInteractionProtocol.decodeResponse(data);
        } catch (Exception ex) {
            LOG.warn("tv_interact_s2c decode failed: {}", ex.getMessage());
            return;
        }
        if (response == null) {
            return;
        }
        if (!response.ok()) {
            LOG.info("tv interact rejected code={}", response.errorCodeOrEmpty());
            return;
        }
        String tvId = response.tvIdOrEmpty() == null ? "" : response.tvIdOrEmpty().trim();
        if (tvId.isEmpty()) {
            LOG.warn("tv interact ok without tvId; ignoring");
            return;
        }
        // Already subscribed to this very TV (screen was closed): reopen the
        // control screen locally instead of re-subscribing. The server counts
        // subscriptions by generation, so a redundant Subscribe here would be
        // rejected as a generation gap.
        if (subscribed() && tvId.equals(activeTvId) && activeFrame != null) {
            openOrUpdateScreen(Minecraft.getInstance(), activeFrame);
            return;
        }
        // First subscription declares previous generation 0 (server answers
        // with generation 1). When switching TVs while subscribed, declare
        // the live generation so the server mints the next one.
        long previousGeneration = subscribed() ? activeSubGen : 0L;
        String requestId = "tv-sub-" + (++requestSeq);
        pendingSubscribeTvId = tvId;
        pendingSubscribeRequestId = requestId;
        pendingExpectedGeneration = previousGeneration + 1L;
        try {
            byte[] encoded =
                    TvProtocolCodec.encodeClientAction(
                            new TvSubscriptionAction.Subscribe(
                                    tvId, requestId, previousGeneration, false));
            if (!TvClientNetworking.sendAction(encoded)) {
                clearPendingSubscribe();
                LOG.warn("tv subscribe send dropped tvId={}", tvId);
            }
        } catch (Exception ex) {
            clearPendingSubscribe();
            LOG.warn("tv subscribe encode failed tvId={} err={}", tvId, ex.getMessage());
        }
    }

    /** Handles {@code fugu:tv_state_s2c} FTV1 frames (client thread). */
    public static void onStateFrame(byte[] data) {
        TvStateAnchorFrame frame;
        try {
            frame = TvProtocolCodec.decodeStateAnchor(data);
        } catch (Exception ex) {
            LOG.warn("tv_state_s2c decode failed: {}", ex.getMessage());
            return;
        }
        if (frame == null) {
            return;
        }
        Minecraft client = Minecraft.getInstance();
        if (isInitialResponse(frame)) {
            activeTvId = frame.tvId();
            activeSubGen = frame.subscriptionGeneration();
            activeFrame = frame;
            lastAppliedStateRevision = frame.stateRevision();
            clearPendingSubscribe();
            openOrUpdateScreen(client, frame);
            reconcilePlayback(client, frame);
            return;
        }
        if (!subscribed()) {
            LOG.debug(
                    "tv_state_s2c ignored (not subscribed) tvId={} gen={}",
                    frame.tvId(),
                    frame.subscriptionGeneration());
            return;
        }
        if (!frame.tvId().equals(activeTvId) || frame.subscriptionGeneration() != activeSubGen) {
            LOG.debug(
                    "tv_state_s2c ignored (stale subscription) tvId={} gen={} activeTvId={} activeGen={}",
                    frame.tvId(),
                    frame.subscriptionGeneration(),
                    activeTvId,
                    activeSubGen);
            return;
        }
        if (frame.stateRevision() < lastAppliedStateRevision) {
            LOG.debug(
                    "tv_state_s2c ignored (old revision) rev={} last={}",
                    frame.stateRevision(),
                    lastAppliedStateRevision);
            return;
        }
        activeFrame = frame;
        lastAppliedStateRevision = frame.stateRevision();
        if (client != null
                && client.gui != null
                && client.gui.screen() instanceof TvControlScreen screen) {
            screen.onTvFrame(frame);
        }
        reconcilePlayback(client, frame);
    }

    /** Handles {@code fugu:tv_action_s2c} FTC1 action results (client thread). */
    public static void onActionResult(byte[] data) {
        TvActionResultFrame result;
        try {
            result = TvProtocolCodec.decodeActionResult(data);
        } catch (Exception ex) {
            LOG.warn("tv_action_s2c decode failed: {}", ex.getMessage());
            return;
        }
        if (result != null && !result.accepted()) {
            LOG.info(
                    "tv action rejected requestId={} code={} detail={}",
                    result.requestId(),
                    result.rejectionCode(),
                    result.detailOrEmpty());
        }
    }

    private static boolean isInitialResponse(TvStateAnchorFrame frame) {
        // First subscribe: pendingExpectedGeneration is 1, which is exactly
        // the server-minted initial generation. A TV switch mints the next
        // generation after the declared previous one.
        return pendingSubscribeRequestId != null
                && !pendingSubscribeRequestId.isEmpty()
                && pendingSubscribeRequestId.equals(frame.subscribeRequestIdOrEmpty())
                && pendingSubscribeTvId != null
                && pendingSubscribeTvId.equals(frame.tvId())
                && frame.subscriptionGeneration() == pendingExpectedGeneration;
    }

    private static void openOrUpdateScreen(Minecraft client, TvStateAnchorFrame frame) {
        if (client == null || client.gui == null || frame == null) {
            return;
        }
        Screen current = client.gui.screen();
        if (current instanceof TvControlScreen screen) {
            screen.onTvFrame(frame);
        } else {
            client.gui.setScreen(new TvControlScreen(frame.tvId(), frame));
        }
    }

    private static void reconcilePlayback(Minecraft client, TvStateAnchorFrame frame) {
        if (frame == null) {
            stopActivePlayer();
            return;
        }
        TvSharedMediaView media = frame.currentMedia();
        if (frame.playState() != PlayState.PLAYING || media == null) {
            // IDLE / PAUSED / BUFFERING / ERROR (or nothing loaded): stop.
            stopActivePlayer();
            return;
        }
        String url;
        try {
            url = TvMediaSourceResolver.resolve(media);
        } catch (Throwable ex) {
            LOG.warn(
                    "tv media resolve failed tvId={} err={}",
                    frame.tvId(),
                    ex.getMessage());
            url = null;
        }
        if (url == null || url.isBlank()) {
            playbackUnavailableReason = "unsupported-media";
            LOG.info(
                    "tv playback unavailable tvId={} candidate={}",
                    frame.tvId(),
                    media.serviceCandidate());
            stopActivePlayer();
            return;
        }
        String key = mediaKey(frame, media);
        if (activePlayer != null && key.equals(activeMediaKey)) {
            boolean alive;
            try {
                alive = activePlayer.isActive();
            } catch (Throwable ignored) {
                alive = false;
            }
            if (alive) {
                return;
            }
            // Same media, but the player died on its own: avoid respawning
            // yt-dlp/ffmpeg on every state frame; retry after a cooldown.
            long nowMs = System.currentTimeMillis();
            if (key.equals(lastDeadMediaKey) && nowMs - lastDeadAtMs < PLAYER_RETRY_COOLDOWN_MS) {
                playbackUnavailableReason = safeLastError(activePlayer);
                return;
            }
            lastDeadMediaKey = key;
            lastDeadAtMs = nowMs;
        }
        stopActivePlayer();
        long startPosMs = computeStartPositionMs(frame, System.currentTimeMillis());
        try {
            TvMediaPlayer player =
                    new TvMediaPlayer(frame.tvId(), url, startPosMs, frame.playbackRate());
            player.start();
            activePlayer = player;
            activeMediaKey = key;
            playbackUnavailableReason = null;
        } catch (Throwable ex) {
            activePlayer = null;
            activeMediaKey = null;
            playbackUnavailableReason = ex.getMessage();
            LOG.warn("tv playback start failed tvId={} err={}", frame.tvId(), ex.getMessage());
        }
    }

    private static void stopActivePlayer() {
        TvMediaPlayer player = activePlayer;
        activePlayer = null;
        activeMediaKey = null;
        if (player != null) {
            try {
                player.stop();
            } catch (Throwable ex) {
                LOG.debug("tv player stop failed: {}", ex.getMessage());
            }
            try {
                TvWorldScreenRenderer.releaseAll();
            } catch (Throwable ex) {
                LOG.debug("tv renderer release failed: {}", ex.getMessage());
            }
        }
    }

    private static String mediaKey(TvStateAnchorFrame frame, TvSharedMediaView media) {
        return frame.tvId()
                + "|"
                + media.serviceCandidate()
                + "|"
                + media.normalizedId()
                + "|"
                + frame.explicitSeekSeq();
    }

    /**
     * Start position for a freshly started player, derived from the server
     * anchor and clamped into the media duration (lower bound 0 only when the
     * duration is unknown).
     */
    static long computeStartPositionMs(TvStateAnchorFrame frame, long nowMs) {
        if (frame == null) {
            return 0L;
        }
        double rate = frame.playbackRate();
        if (!Double.isFinite(rate) || rate <= 0.0d) {
            rate = 1.0d;
        }
        long pos = frame.anchorVideoPosMs();
        if (frame.anchorServerEpochMs() > 0L) {
            pos += (long) ((nowMs - frame.anchorServerEpochMs()) * rate);
        }
        if (pos < 0L) {
            pos = 0L;
        }
        TvSharedMediaView media = frame.currentMedia();
        long durationSec = media == null ? 0L : media.durationSec();
        if (durationSec > 0L) {
            long maxMs = durationSec > Long.MAX_VALUE / 1000L ? Long.MAX_VALUE : durationSec * 1000L;
            if (pos > maxMs) {
                pos = maxMs;
            }
        }
        return pos;
    }

    private static void clearPendingSubscribe() {
        pendingSubscribeTvId = null;
        pendingSubscribeRequestId = null;
        pendingExpectedGeneration = 0L;
    }

    private static String safeLastError(TvMediaPlayer player) {
        if (player == null) {
            return null;
        }
        try {
            return player.lastError();
        } catch (Throwable ignored) {
            return null;
        }
    }

    /** Stops playback, releases textures and clears all subscription state. */
    public static void reset() {
        stopActivePlayer();
        try {
            TvWorldScreenRenderer.releaseAll();
        } catch (Throwable ex) {
            LOG.debug("tv renderer release failed: {}", ex.getMessage());
        }
        activeFrame = null;
        activeTvId = null;
        activeSubGen = 0L;
        lastAppliedStateRevision = -1L;
        clearPendingSubscribe();
        playbackUnavailableReason = null;
        lastDeadMediaKey = null;
        lastDeadAtMs = 0L;
        prevKeyUseDown = false;
        interactCooldownTicks = 0;
        interactPending = false;
        tickCounter = 0L;
        pendingInteractTick = 0L;
        Minecraft client = Minecraft.getInstance();
        if (client != null
                && client.gui != null
                && client.gui.screen() instanceof TvControlScreen) {
            client.gui.setScreen(null);
        }
    }

    // ---- public accessors (world renderer / clientBot) ----

    public static TvStateAnchorFrame activeFrame() {
        return activeFrame;
    }

    /** Alias of {@link #activeFrame()} used by the playback reporting path. */
    public static TvStateAnchorFrame currentFrame() {
        return activeFrame;
    }

    public static TvMediaPlayer mediaPlayer() {
        return activePlayer;
    }

    public static String activeTvId() {
        return activeTvId;
    }

    public static boolean subscribed() {
        return activeTvId != null && !activeTvId.isEmpty() && activeSubGen > 0L;
    }

    public static boolean screenOpened() {
        try {
            Minecraft client = Minecraft.getInstance();
            return client != null
                    && client.gui != null
                    && client.gui.screen() instanceof TvControlScreen;
        } catch (Throwable ignored) {
            return false;
        }
    }

    public static boolean playbackActive() {
        TvMediaPlayer player = activePlayer;
        if (player == null) {
            return false;
        }
        try {
            return player.isActive();
        } catch (Throwable ignored) {
            return false;
        }
    }

    public static long playbackFramesDecoded() {
        TvMediaPlayer player = activePlayer;
        if (player == null) {
            return 0L;
        }
        try {
            return player.framesDecoded();
        } catch (Throwable ignored) {
            return 0L;
        }
    }

    public static long playbackFrameSeq() {
        TvMediaPlayer player = activePlayer;
        if (player == null) {
            return 0L;
        }
        try {
            return player.frameSeq();
        } catch (Throwable ignored) {
            return 0L;
        }
    }

    public static boolean playbackAudioStarted() {
        TvMediaPlayer player = activePlayer;
        if (player == null) {
            return false;
        }
        try {
            return player.audioStarted();
        } catch (Throwable ignored) {
            return false;
        }
    }

    public static String playbackStatusDetail() {
        TvMediaPlayer player = activePlayer;
        if (player != null) {
            String detail = null;
            String error = null;
            try {
                detail = player.statusDetail();
            } catch (Throwable ignored) {
                detail = null;
            }
            try {
                error = player.lastError();
            } catch (Throwable ignored) {
                error = null;
            }
            if (detail != null && !detail.isBlank()) {
                return detail;
            }
            if (error != null && !error.isBlank()) {
                return error;
            }
            return playbackActive() ? "playing" : "stopped";
        }
        if (playbackUnavailableReason != null && !playbackUnavailableReason.isBlank()) {
            return playbackUnavailableReason;
        }
        return subscribed() ? "idle" : "not-subscribed";
    }

    public static String playbackLastError() {
        TvMediaPlayer player = activePlayer;
        if (player != null) {
            String error = safeLastError(player);
            return error == null ? "" : error;
        }
        return playbackUnavailableReason == null ? "" : playbackUnavailableReason;
    }
}
