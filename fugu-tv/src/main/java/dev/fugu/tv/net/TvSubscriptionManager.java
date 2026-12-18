package dev.fugu.tv.net;

import dev.fugu.tv.catalog.TvCatalogService;
import dev.fugu.tv.core.protocol.TvActionResultFrame;
import dev.fugu.tv.core.protocol.TvClientAction;
import dev.fugu.tv.core.protocol.TvClockPingFrame;
import dev.fugu.tv.core.protocol.TvClockPongFrame;
import dev.fugu.tv.core.protocol.TvHomePageFrame;
import dev.fugu.tv.core.protocol.TvPageQueryAction;
import dev.fugu.tv.core.protocol.TvPlaybackAction;
import dev.fugu.tv.core.protocol.TvProtocolCodec;
import dev.fugu.tv.core.protocol.TvProtocolConstants;
import dev.fugu.tv.core.protocol.TvPurchaseAction;
import dev.fugu.tv.core.protocol.TvQueueAction;
import dev.fugu.tv.core.protocol.TvQueuePageFrame;
import dev.fugu.tv.core.protocol.TvRejectionCode;
import dev.fugu.tv.core.protocol.TvStateAnchorFrame;
import dev.fugu.tv.core.protocol.TvSubscriptionAction;
import dev.fugu.tv.core.protocol.TvSyncQueryAction;
import dev.fugu.tv.core.protocol.TvSharedMediaView;
import dev.fugu.tv.core.protocol.TvStrictJson;
import dev.fugu.tv.config.DispatchGate;
import dev.fugu.tv.config.LifecycleState;
import dev.fugu.tv.config.TvPluginConfig;
import dev.fugu.tv.playback.ActorMutationLease;
import dev.fugu.tv.playback.TvActorSessionRegistry;
import dev.fugu.tv.playback.TvPlaybackManager;
import dev.fugu.tv.playback.TvPlaybackPermissions;
import dev.fugu.tv.purchase.TvTraderPurchaseBridge;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Consumer;
import java.util.function.LongSupplier;
import org.bukkit.event.EventHandler;
import org.bukkit.event.Listener;
import org.bukkit.event.player.PlayerChangedWorldEvent;
import org.bukkit.event.entity.PlayerDeathEvent;
import org.bukkit.event.player.PlayerJoinEvent;
import org.bukkit.event.player.PlayerKickEvent;
import org.bukkit.event.player.PlayerMoveEvent;
import org.bukkit.event.player.PlayerQuitEvent;
import org.bukkit.event.player.PlayerTeleportEvent;

/**
 * Subscription authority implementing the closed server-side exclusivity
 * table S1-S9 (design section 2.2) plus the v11 fresh-authorization rule:
 * every remote entry, re-presentation, continued broadcast, page read and
 * non-MOD chat state delivery re-checks the player's current connection,
 * {@code fugu.tv.use} permission and target-TV viewing right at send time;
 * unconfirmed or revoked access stops delivery and force-unsubscribes.
 *
 * <p>Two-stage v2 capability proof is the single definition
 * {@code isV2Capable = protocolV2Verified && listening contains both
 * fugu:tv_state_s2c and fugu:tv_action_s2c}; promotion happens only when a
 * valid VERSION=2 C2S frame arrives while both channels are registered
 * (S1b). Non-capable clients receive zero S2C frames.</p>
 */
public final class TvSubscriptionManager implements Listener {

    /** Bukkit-free player snapshot used for every fresh authorization check. */
    public interface PlayerView {
        UUID uuid();
        String name();
        boolean online();
        boolean dead();
        boolean hasPermission(String node);
        Set<String> listeningChannels();
        String worldName();
        double x();
        double y();
        double z();

        default boolean canRemoteWatch() {
            return hasPermission("fugu.tv.use");
        }
    }

    @FunctionalInterface
    public interface OutgoingSender {
        void send(UUID player, String channel, byte[] payload);
    }

    @FunctionalInterface
    public interface PlayerViewProvider {
        PlayerView viewOf(UUID player);
    }

    @FunctionalInterface
    public interface ChatSink {
        void sendChat(UUID player, String message);
    }

    public record SubscribeTuple(String requestId, String tvId, long previousSubscriptionGeneration, boolean watchAlong) {}

    public record PendingCommandWatch(String tvId, boolean watchAlong) {}

    /** Per-connection subscription memory (design section 2.2 S4/S5 split). */
    public static final class Session {
        private final UUID player;
        private final String connectionId;
        private long lastConfirmedSubGen;
        private long activeSubGen;
        private String activeTvId;
        private boolean activeWatchAlong;
        private boolean protocolV2Verified;
        private SubscribeTuple lastConfirmedSubscribe;
        private PendingCommandWatch pendingCommandWatch;
        private String commandWatchTvId;
        private double tokens = 60.0d;
        private long lastRefillMs;
        private int pendingCount;

        private Session(UUID player, String connectionId, long nowMs) {
            this.player = player;
            this.connectionId = connectionId == null ? "" : connectionId;
            this.lastRefillMs = nowMs;
        }

        public UUID player() { return player; }
        public String connectionId() { return connectionId; }
        public long lastConfirmedSubGen() { return lastConfirmedSubGen; }
        public long activeSubGen() { return activeSubGen; }
        public String activeTvId() { return activeTvId; }
        public boolean activeWatchAlong() { return activeWatchAlong; }
        public boolean protocolV2Verified() { return protocolV2Verified; }
        public SubscribeTuple lastConfirmedSubscribe() { return lastConfirmedSubscribe; }
        public PendingCommandWatch pendingCommandWatch() { return pendingCommandWatch; }
        public String commandWatchTvId() { return commandWatchTvId; }
        public int pendingCount() { return pendingCount; }
    }

    public static final int MAX_PENDING = 16;
    public static final double BURST = 60.0d;
    public static final double REFILL_PER_SEC = 20.0d;
    public static final double NEARBY_RADIUS_SQ = squared(TvPluginConfig.builder().build().nearbyRadiusBlocks());
    public static final double CONTROL_RADIUS_SQ =
            squared(TvPluginConfig.builder().build().interactionMaxControlRadiusBlocks());

    private static double squared(double blocks) {
        return blocks * blocks;
    }

    private static final Set<String> V2_REQUIRED_CHANNELS = Set.of(
            TvProtocolConstants.STATE_CHANNEL, TvProtocolConstants.ACTION_S2C_CHANNEL);

    private final TvPlaybackManager playback;
    private final TvActorSessionRegistry registry;
    private final TvCatalogService catalog;
    private final OutgoingSender sender;
    private final PlayerViewProvider views;
    private final ChatSink chat;
    private final LongSupplier clockMs;
    private final Consumer<Runnable> mainExecutor;
    private final Map<UUID, Session> sessions = new ConcurrentHashMap<>();
    private final Map<UUID, PlayerView> lastViews = new ConcurrentHashMap<>();
    /** Optional lifecycle gate (plugin wiring): S8 mutations are refused while draining/paused. */
    private volatile DispatchGate dispatchGate;
    /** Nearby/control radii squared, wired from TvPluginConfig (defaults 36m / 12m). */
    private volatile double nearbyRadiusSq = NEARBY_RADIUS_SQ;
    private volatile double controlRadiusSq = CONTROL_RADIUS_SQ;
    /** Fired when a command-watch registration disappears (12m watch-target cleanup). */
    private volatile Consumer<UUID> commandWatchClearedListener = uuid -> {};
    /** Optional B-238 purchase delegation (Wave 2B S3); null keeps the Wave 2A sealed reply. */
    private volatile TvTraderPurchaseBridge traderPurchaseBridge;
    /** Optional quit cleanup hook wired by the plugin (hub pending/cache removal); exception-safe. */
    private volatile Consumer<UUID> quitCleanup = uuid -> {};

    public TvSubscriptionManager(TvPlaybackManager playback, TvActorSessionRegistry registry,
            TvCatalogService catalog, OutgoingSender sender, PlayerViewProvider views, ChatSink chat,
            LongSupplier clockMs, Consumer<Runnable> mainExecutor) {
        this.playback = playback;
        this.registry = registry;
        this.catalog = catalog == null ? new TvCatalogService() : catalog;
        this.sender = sender == null ? (p, c, b) -> {} : sender;
        this.views = views;
        this.chat = chat == null ? (p, m) -> {} : chat;
        this.clockMs = clockMs == null ? System::currentTimeMillis : clockMs;
        this.mainExecutor = mainExecutor == null ? Runnable::run : mainExecutor;
        if (this.playback != null) {
            // Readback-confirmed COMMIT_UNKNOWN outcomes sync-broadcast to subscribers.
            this.playback.setUnknownCommitConfirmedListener(
                    tvId -> this.mainExecutor.accept(() -> broadcastState(tvId)));
        }
    }

    /** Wires the lifecycle gate for the S8 draining check (null disables the check). */
    public void setDispatchGate(DispatchGate gate) {
        this.dispatchGate = gate;
    }

    /** Wires nearby/control radii from TvPluginConfig (blocks). */
    public void setRadii(double nearbyBlocks, double controlBlocks) {
        double n = nearbyBlocks * nearbyBlocks;
        double c = controlBlocks * controlBlocks;
        if (Double.isFinite(n) && n > 0.0d) {
            this.nearbyRadiusSq = n;
        }
        if (Double.isFinite(c) && c > 0.0d) {
            this.controlRadiusSq = c;
        }
    }

    /** Listener notified when a command-watch registration disappears (furniture watch-target cleanup). */
    public void setCommandWatchClearedListener(Consumer<UUID> listener) {
        this.commandWatchClearedListener = listener == null ? uuid -> {} : listener;
    }

    /** Wires the optional B-238 purchase bridge for S3 (null keeps the sealed Wave 2A reply). */
    public void setTraderPurchaseBridge(TvTraderPurchaseBridge bridge) {
        this.traderPurchaseBridge = bridge;
    }

    /** Wires the quit cleanup hook (hub pending/cache removal); null resets to a no-op. */
    public void setQuitCleanup(Consumer<UUID> cleanup) {
        this.quitCleanup = cleanup == null ? uuid -> {} : cleanup;
    }

    /** Every wire send re-proves both S2C registrations plus the v2 verification flag. */
    private boolean stillV2Capable(PlayerView view, Session session) {
        return view != null && session != null
                && isV2Capable(session.protocolV2Verified, view.listeningChannels());
    }

    /** DRAINING gate for S8: lifecycle must be RUNNING and mutations unpaused. */
    private boolean drainingRejected(PlayerView view, Session session, String requestId, String tvId) {
        DispatchGate gate = dispatchGate;
        if (gate == null || (gate.lifecycleState() == LifecycleState.RUNNING && !gate.mutationsPaused())) {
            return false;
        }
        sendResult(view, session, requestId, tvId, snapshotOrNull(tvId),
                TvRejectionCode.INVALID_PLAYBACK_STATE, "draining");
        return true;
    }

    public TvSubscriptionManager(TvPlaybackManager playback, TvActorSessionRegistry registry,
            TvCatalogService catalog, OutgoingSender sender) {
        this(playback, registry, catalog, sender, null, null, null, null);
    }

    // ---------------- capability proof ----------------

    public static boolean isV2Capable(boolean protocolV2Verified, Set<String> listeningChannels) {
        return protocolV2Verified && listeningChannels != null
                && listeningChannels.containsAll(V2_REQUIRED_CHANNELS);
    }

    public boolean isV2Capable(UUID player, Set<String> listeningChannels) {
        if (player == null) {
            return false;
        }
        Session s = sessions.get(player);
        return s != null && isV2Capable(s.protocolV2Verified, listeningChannels);
    }

    public boolean isV2Capable(PlayerView view) {
        return view != null && isV2Capable(view.uuid(), view.listeningChannels());
    }

    // ---------------- session lifecycle ----------------

    public Session onJoin(UUID player) {
        if (player == null) {
            return null;
        }
        var registrySession = registry.initOnJoin(player);
        Session s = new Session(player, registrySession.connectionId(), clockMs.getAsLong());
        sessions.put(player, s);
        return s;
    }

    public void onJoin(PlayerView view) {
        if (view != null && view.uuid() != null) {
            lastViews.put(view.uuid(), view);
            onJoin(view.uuid());
        }
    }

    public Optional<Session> session(UUID player) {
        return player == null ? Optional.empty() : Optional.ofNullable(sessions.get(player));
    }

    private Session ensureSession(PlayerView view) {
        lastViews.put(view.uuid(), view);
        Session s = sessions.get(view.uuid());
        if (s == null) {
            s = onJoin(view.uuid());
        }
        return s;
    }

    public String connectionIdOf(UUID player) {
        return registry.connectionIdOf(player);
    }

    public boolean onQuit(UUID player) {
        if (player == null) {
            return false;
        }
        registry.clearOnQuit(player);
        // Same listener invariant as every other clear path: a command-watch
        // registration must fire its cleanup listener before the session goes.
        Session s = sessions.get(player);
        if (s != null) {
            clearCommandWatchState(s);
        }
        // Purchase state and plugin-wired quit cleanup must never block session removal.
        try {
            TvTraderPurchaseBridge bridge = traderPurchaseBridge;
            if (bridge != null) {
                bridge.clearPlayer(player);
            }
        } catch (Throwable ignored) {
            // fail-safe: quit processing continues below
        }
        try {
            quitCleanup.accept(player);
        } catch (Throwable ignored) {
            // fail-safe: quit processing continues below
        }
        sessions.remove(player);
        lastViews.remove(player);
        return true;
    }

    /** Death revokes the mutation lease only; the subscription itself survives. */
    public boolean onDeath(UUID player) {
        return registry.invalidateLease(player);
    }

    public boolean onChangedWorld(UUID player) {
        return registry.invalidateLease(player);
    }

    public boolean onTeleport(UUID player, String toWorld, double x, double y, double z) {
        return registry.onTeleportEdge(player, toWorld, x, y, z);
    }

    public boolean onMove(UUID player, String fromWorld, double fx, double fy, double fz,
            String toWorld, double tx, double ty, double tz) {
        return registry.onMoveEdge(player, fromWorld, fx, fy, fz, toWorld, tx, ty, tz);
    }

    public boolean isWatchAlong(UUID player) {
        if (player == null) {
            return false;
        }
        Session s = sessions.get(player);
        return (s != null && (s.activeWatchAlong || s.commandWatchTvId != null))
                || registry.isWatchAlong(player);
    }

    /** Server-side forced unsubscribe: clears the confirmed tuple but keeps lastConfirmedSubGen. */
    public void forceUnsubscribe(UUID player) {
        if (player == null) {
            return;
        }
        Session s = sessions.get(player);
        if (s == null) {
            return;
        }
        s.activeTvId = null;
        s.activeSubGen = 0;
        s.activeWatchAlong = false;
        s.lastConfirmedSubscribe = null;
        // Both command-watch slots are always invalidated together (single funnel).
        clearCommandWatchState(s);
        registry.invalidateLease(player);
        registry.setWatchAlong(player, false);
    }

    /**
     * Single funnel for clearing both command-watch slots. Whenever either
     * slot was set, the furniture-side {@code clearWatchTarget} listener fires
     * exactly once — including Subscribe-confirmation and pending-only clears.
     */
    private void clearCommandWatchState(Session s) {
        boolean had = s.commandWatchTvId != null || s.pendingCommandWatch != null;
        s.commandWatchTvId = null;
        s.pendingCommandWatch = null;
        if (had) {
            commandWatchClearedListener.accept(s.player);
        }
    }

    /** Clears command-watch state for one TV (disappearance scan); fires the cleanup listener once if either slot matched. */
    private void clearWatchStateFor(Session s, String tvId) {
        boolean had = false;
        if (tvId != null && tvId.equals(s.commandWatchTvId)) {
            s.commandWatchTvId = null;
            had = true;
        }
        if (s.pendingCommandWatch != null && tvId != null
                && tvId.equals(s.pendingCommandWatch.tvId())) {
            s.pendingCommandWatch = null;
            had = true;
        }
        if (had) {
            commandWatchClearedListener.accept(s.player);
        }
    }

    public List<UUID> subscribersOf(String tvId) {
        List<UUID> out = new ArrayList<>();
        sessions.forEach((uuid, s) -> {
            if (tvId != null && tvId.equals(s.activeTvId)) {
                out.add(uuid);
            }
        });
        return List.copyOf(out);
    }

    // ---------------- Bukkit listeners (delegate to UUID core) ----------------

    @EventHandler
    public void onPlayerJoin(PlayerJoinEvent event) {
        onJoin(event.getPlayer().getUniqueId());
    }

    @EventHandler
    public void onPlayerQuit(PlayerQuitEvent event) {
        onQuit(event.getPlayer().getUniqueId());
    }

    @EventHandler
    public void onPlayerKick(PlayerKickEvent event) {
        onQuit(event.getPlayer().getUniqueId());
    }

    @EventHandler
    public void onPlayerDeath(PlayerDeathEvent event) {
        onDeath(event.getEntity().getUniqueId());
    }

    @EventHandler
    public void onPlayerChangedWorld(PlayerChangedWorldEvent event) {
        onChangedWorld(event.getPlayer().getUniqueId());
    }

    @EventHandler
    public void onPlayerTeleport(PlayerTeleportEvent event) {
        var to = event.getTo();
        if (to != null) {
            onTeleport(event.getPlayer().getUniqueId(), to.getWorld() == null ? null : to.getWorld().getName(),
                    to.getX(), to.getY(), to.getZ());
        }
    }

    @EventHandler
    public void onPlayerMove(PlayerMoveEvent event) {
        var from = event.getFrom();
        var to = event.getTo();
        if (to != null) {
            onMove(event.getPlayer().getUniqueId(),
                    from.getWorld() == null ? null : from.getWorld().getName(), from.getX(), from.getY(), from.getZ(),
                    to.getWorld() == null ? null : to.getWorld().getName(), to.getX(), to.getY(), to.getZ());
        }
    }

    // ---------------- entry dispatch ----------------

    public void handleMessage(PlayerView view, String channel, byte[] raw) {
        if (view == null || channel == null) {
            return;
        }
        if (TvProtocolConstants.CLOCK_C2S_CHANNEL.equals(channel)) {
            handleClockMessage(view, channel, raw);
        } else if (TvProtocolConstants.ACTION_CHANNEL.equals(channel)) {
            handleActionMessage(view, channel, raw);
        }
        // Any other channel/direction combination: zero sends, zero writes.
    }

    public void handleActionMessage(PlayerView view, String channel, byte[] raw) {
        if (view == null || view.uuid() == null) {
            return;
        }
        Session session = ensureSession(view);
        long now = clockMs.getAsLong();
        if (!TvProtocolConstants.ACTION_CHANNEL.equals(channel)) {
            return;
        }
        // S1 pre-checks on the raw header.
        HeaderCheck header = checkHeader(raw, TvProtocolConstants.actionMagic(),
                TvProtocolConstants.MAX_ACTION_BYTES);
        if (header.mismatch()) {
            return; // channel/magic/direction mismatch: silent discard
        }
        if (header.rejection() != null) {
            replyInvalid(view, session, header.rejection(), raw);
            return;
        }
        TvClientAction action;
        try {
            action = TvProtocolCodec.decodeClientAction(raw);
        } catch (IOException e) {
            TvRejectionCode code = raw != null && raw.length > TvProtocolConstants.MAX_ACTION_BYTES
                    ? TvRejectionCode.FRAME_TOO_LARGE : TvRejectionCode.INVALID_FRAME;
            replyInvalid(view, session, code, raw);
            return;
        }
        // S1b: registration gate before any processing.
        Set<String> listening = view.listeningChannels() == null ? Set.of() : view.listeningChannels();
        if (!listening.containsAll(V2_REQUIRED_CHANNELS)) {
            return;
        }
        session.protocolV2Verified = true;
        // S2: rate / pending.
        if (!tryConsumeToken(session, now) || session.pendingCount >= MAX_PENDING) {
            sendResult(view, session, requestIdOf(action), tvIdOf(action), null,
                    TvRejectionCode.RATE_LIMITED, "rate-limited");
            return;
        }
        // S3: purchase actions. Without a wired bridge the Wave 2A sealed reply stands.
        if (action instanceof TvPurchaseAction purchase) {
            TvTraderPurchaseBridge bridge = traderPurchaseBridge;
            if (bridge == null) {
                sendResult(view, session, purchase.requestId(), "", null,
                        TvRejectionCode.PURCHASE_WIRE_DISABLED_IN_WAVE2A, "purchase-wire-disabled");
                return;
            }
            handlePurchase(view, session, purchase, bridge);
            return;
        }
        if (action instanceof TvSubscriptionAction.Subscribe sub) {
            handleSubscribe(view, session, sub);
        } else if (action instanceof TvSubscriptionAction.Unsubscribe unsub) {
            handleUnsubscribe(view, session, unsub);
        } else if (action instanceof TvSyncQueryAction query) {
            handleSyncQuery(view, session, query);
        } else if (action instanceof TvPageQueryAction page) {
            handlePageQuery(view, session, page);
        } else if (action instanceof TvPlaybackAction playbackAction) {
            handlePlayback(view, session, playbackAction);
        } else if (action instanceof TvQueueAction queueAction) {
            handleQueue(view, session, queueAction);
        }
    }

    public void handleClockMessage(PlayerView view, String channel, byte[] raw) {
        if (view == null || view.uuid() == null || !TvProtocolConstants.CLOCK_C2S_CHANNEL.equals(channel)) {
            return;
        }
        Session session = ensureSession(view);
        HeaderCheck header = checkHeader(raw, TvProtocolConstants.clockMagic(),
                TvProtocolConstants.MAX_CLOCK_BYTES);
        if (header.mismatch() || header.rejection() != null) {
            return; // FTK1 carries no requestId: never a TvActionResultFrame
        }
        TvClockPingFrame ping;
        try {
            ping = TvProtocolCodec.decodeClockPing(raw);
        } catch (IOException e) {
            return;
        }
        Set<String> listening = view.listeningChannels() == null ? Set.of() : view.listeningChannels();
        if (!listening.containsAll(V2_REQUIRED_CHANNELS)) {
            return; // S1b for FTK1 as well
        }
        session.protocolV2Verified = true;
        if (!tryConsumeToken(session, clockMs.getAsLong()) || session.pendingCount >= MAX_PENDING) {
            return; // S2 for FTK1: silent discard
        }
        // S9 — re-read the live registrations immediately before sending: an
        // unregister between entry and send suppresses the pong entirely.
        Set<String> listeningNow = view.listeningChannels() == null ? Set.of() : view.listeningChannels();
        if (listeningNow.containsAll(V2_REQUIRED_CHANNELS)
                && listeningNow.contains(TvProtocolConstants.CLOCK_S2C_CHANNEL)
                && session.activeTvId != null && ping.subscriptionGeneration() == session.activeSubGen) {
            try {
                byte[] pong = TvProtocolCodec.encodeClockPong(TvClockPongFrame.pong(
                        ping.pingId(), ping.subscriptionGeneration(), ping.clientSendMonoMs(),
                        clockMs.getAsLong(), ping.expiresAtEpochMs()));
                sender.send(view.uuid(), TvProtocolConstants.CLOCK_S2C_CHANNEL, pong);
            } catch (IOException ignored) {
                // oversized/unencodable pong: zero sends
            }
        }
    }

    // ---------------- S4 subscribe / unsubscribe ----------------

    private void handleSubscribe(PlayerView view, Session session, TvSubscriptionAction.Subscribe sub) {
        long now = clockMs.getAsLong();
        var snapshot = snapshotOrNull(sub.tvId());
        // Common entry authorization (every subscribe, including re-presentations).
        if (!freshEntryAuthorized(view, snapshot, sub.watchAlong())) {
            sendResult(view, session, sub.requestId(), sub.tvId(), snapshot,
                    TvRejectionCode.PERMISSION_DENIED, "subscribe-authorization");
            return;
        }
        // 1) Idempotent re-send of the immediately preceding confirmed subscribe.
        SubscribeTuple tuple = new SubscribeTuple(sub.requestId(), sub.tvId(),
                sub.previousSubscriptionGeneration(), sub.watchAlong());
        if (tuple.equals(session.lastConfirmedSubscribe) && session.activeTvId != null
                && sub.tvId().equals(session.activeTvId)
                && session.activeSubGen == sub.previousSubscriptionGeneration() + 1) {
            if (snapshot == null || !"ACTIVE".equals(snapshot.state())) {
                sendResult(view, session, sub.requestId(), sub.tvId(), snapshot,
                        TvRejectionCode.TV_NOT_ACTIVE, "tv-not-active");
                return;
            }
            byte[] frame = encodeInitial(view, session, snapshot, session.activeSubGen,
                    sub.previousSubscriptionGeneration(), sub.requestId());
            if (frame == null) {
                sendResult(view, session, sub.requestId(), sub.tvId(), snapshot,
                        TvRejectionCode.FRAME_TOO_LARGE, "initial-frame-too-large");
                return;
            }
            if (!stillV2Capable(view, session)) {
                return; // unregistered after entry: zero sends
            }
            sender.send(view.uuid(), TvProtocolConstants.STATE_CHANNEL, frame);
            return;
        }
        // 2) TV must be ACTIVE.
        if (snapshot == null || !"ACTIVE".equals(snapshot.state())) {
            sendResult(view, session, sub.requestId(), sub.tvId(), snapshot,
                    TvRejectionCode.TV_NOT_ACTIVE, "tv-not-active");
            return;
        }
        // 3) Nearby subscribes are range-bound; watchAlong is not.
        if (!sub.watchAlong()) {
            boolean otherWorld = view.worldName() == null || !view.worldName().equals(snapshot.world());
            double distSq = TvPlaybackManager.distanceSquaredToTv(view.worldName(), view.x(), view.y(), view.z(), snapshot);
            if (otherWorld || distSq > nearbyRadiusSq) {
                sendResult(view, session, sub.requestId(), sub.tvId(), snapshot,
                        TvRejectionCode.OUT_OF_RANGE, "subscribe-out-of-range");
                return;
            }
        }
        // 4) Strict generation progression.
        if (sub.previousSubscriptionGeneration() != session.lastConfirmedSubGen) {
            sendResult(view, session, sub.requestId(), sub.tvId(), snapshot,
                    TvRejectionCode.SUBSCRIPTION_RESYNC_RECONNECT_REQUIRED, "subscribe-generation-gap");
            return;
        }
        long newGen = sub.previousSubscriptionGeneration() + 1;
        // 5) Initial frame must encode within the limit before any commit.
        byte[] frame = encodeInitial(view, session, snapshot, newGen,
                sub.previousSubscriptionGeneration(), sub.requestId());
        if (frame == null) {
            sendResult(view, session, sub.requestId(), sub.tvId(), snapshot,
                    TvRejectionCode.FRAME_TOO_LARGE, "initial-frame-too-large");
            return;
        }
        // 6) Single-boundary commit. Every determination — first subscribe,
        // watchAlong remote switch, target/attribute/generation change —
        // unconditionally revokes any existing lease exactly once here.
        registry.invalidateLease(view.uuid());
        session.lastConfirmedSubGen = newGen;
        session.activeSubGen = newGen;
        session.activeTvId = sub.tvId();
        session.activeWatchAlong = sub.watchAlong();
        session.lastConfirmedSubscribe = tuple;
        // Subscribe confirmation consumes any command-watch registration through
        // the same funnel: clearing either slot fires the furniture listener.
        clearCommandWatchState(session);
        registry.setWatchAlong(view.uuid(), sub.watchAlong());
        if (!stillV2Capable(view, session)) {
            return; // unregistered after entry: zero sends (commit stands; next broadcast re-checks)
        }
        sender.send(view.uuid(), TvProtocolConstants.STATE_CHANNEL, frame);
    }

    private void handleUnsubscribe(PlayerView view, Session session, TvSubscriptionAction.Unsubscribe unsub) {
        var snapshot = snapshotOrNull(unsub.tvId());
        if (unsub.expectedSubscriptionGeneration() > session.lastConfirmedSubGen) {
            sendResult(view, session, unsub.requestId(), unsub.tvId(), snapshot,
                    TvRejectionCode.SUBSCRIPTION_RESYNC_RECONNECT_REQUIRED, "unsubscribe-ahead");
            return;
        }
        if (session.activeTvId == null || !unsub.tvId().equals(session.activeTvId)
                || unsub.expectedSubscriptionGeneration() != session.activeSubGen) {
            sendResult(view, session, unsub.requestId(), unsub.tvId(), snapshot,
                    TvRejectionCode.STALE_SUBSCRIPTION_GENERATION, "unsubscribe-stale");
            return;
        }
        session.activeTvId = null;
        session.activeSubGen = 0;
        session.activeWatchAlong = false;
        session.lastConfirmedSubscribe = null;
        registry.invalidateLease(view.uuid());
        registry.setWatchAlong(view.uuid(), false);
        sendAccepted(view, session, unsub.requestId(), unsub.tvId(), snapshot, 0L);
    }

    // ---------------- S5 gate ----------------

    private boolean passS5(PlayerView view, Session session, String tvId, String requestId, long expectedSubGen) {
        var snapshot = snapshotOrNull(tvId);
        if (session.activeTvId == null || !tvId.equals(session.activeTvId) || expectedSubGen != session.activeSubGen) {
            TvRejectionCode code = expectedSubGen > session.lastConfirmedSubGen
                    ? TvRejectionCode.SUBSCRIPTION_RESYNC_RECONNECT_REQUIRED
                    : TvRejectionCode.STALE_SUBSCRIPTION_GENERATION;
            sendResult(view, session, requestId, tvId, snapshot, code, "subscription-gate");
            return false;
        }
        return true;
    }

    // ---------------- S6 sync query ----------------

    private void handleSyncQuery(PlayerView view, Session session, TvSyncQueryAction query) {
        String tvId = query.tvId() == null || query.tvId().isBlank() ? session.activeTvId : query.tvId();
        if (tvId == null || tvId.isBlank()) {
            // No target at all: S5 outcome decided by generation comparison alone.
            TvRejectionCode code = query.expectedSubscriptionGeneration() > session.lastConfirmedSubGen
                    ? TvRejectionCode.SUBSCRIPTION_RESYNC_RECONNECT_REQUIRED
                    : TvRejectionCode.STALE_SUBSCRIPTION_GENERATION;
            sendResult(view, session, query.requestId(), "", null, code, "sync-query-no-target");
            return;
        }
        if (!passS5(view, session, tvId, query.requestId(), query.expectedSubscriptionGeneration())) {
            return;
        }
        var snapshot = snapshotOrNull(tvId);
        if (snapshot == null || !"ACTIVE".equals(snapshot.state())) {
            sendResult(view, session, query.requestId(), tvId, snapshot,
                    TvRejectionCode.TV_NOT_ACTIVE, "tv-not-active");
            forceUnsubscribe(view.uuid());
            return;
        }
        if (!freshDeliveryAuthorized(view, session, snapshot) || !stillV2Capable(view, session)) {
            forceUnsubscribe(view.uuid());
            return; // delivery stopped, zero ledger writes
        }
        long clientTimeline = query.lastAppliedTimelineGeneration();
        long clientState = query.lastAppliedStateRevision();
        long clientQueue = query.lastAppliedQueueRevision();
        long serverTimeline = snapshot.timelineGeneration();
        long serverState = snapshot.stateRevision();
        long serverQueue = snapshot.queueRevision();
        boolean ahead = clientTimeline > serverTimeline || clientState > serverState || clientQueue > serverQueue
                || (clientTimeline < serverTimeline && clientState == serverState);
        if (ahead) {
            sendResult(view, session, query.requestId(), tvId, snapshot,
                    TvRejectionCode.SUBSCRIPTION_RESYNC_RECONNECT_REQUIRED, "sync-query-ahead");
            return;
        }
        if (clientTimeline == serverTimeline && clientState == serverState && query.resyncRequired()) {
            sendResult(view, session, query.requestId(), tvId, snapshot,
                    TvRejectionCode.RESYNC_RESUBSCRIBE_REQUIRED, "sync-query-same-version-conflict");
            return;
        }
        // Simple lag: safe re-presentation of the latest ordinary FTV1. Zero writes.
        byte[] frame = encodeOrdinary(view, session, snapshot);
        if (frame != null) {
            sender.send(view.uuid(), TvProtocolConstants.STATE_CHANNEL, frame);
        }
    }

    // ---------------- S7 page queries ----------------

    private void handlePageQuery(PlayerView view, Session session, TvPageQueryAction page) {
        String tvId = page.tvId();
        String requestId = page.requestId();
        long expected = page.expectedSubscriptionGeneration();
        if (!passS5(view, session, tvId, requestId, expected)) {
            return;
        }
        boolean isQueue = page instanceof TvPageQueryAction.QueryQueuePage;
        String neededChannel = isQueue ? TvProtocolConstants.QUEUE_CHANNEL : TvProtocolConstants.HOME_CHANNEL;
        Set<String> listening = view.listeningChannels() == null ? Set.of() : view.listeningChannels();
        var snapshot = snapshotOrNull(tvId);
        if (!listening.contains(neededChannel)) {
            sendResult(view, session, requestId, tvId, snapshot, TvRejectionCode.INVALID_FRAME,
                    "channel_not_registered:" + neededChannel);
            return;
        }
        if (snapshot == null || !"ACTIVE".equals(snapshot.state())) {
            sendResult(view, session, requestId, tvId, snapshot, TvRejectionCode.TV_NOT_ACTIVE, "tv-not-active");
            forceUnsubscribe(view.uuid());
            return;
        }
        if (!freshDeliveryAuthorized(view, session, snapshot)) {
            forceUnsubscribe(view.uuid());
            return; // FTQ1/FTH1 zero sends on authorization failure
        }
        if (!stillV2Capable(view, session)) {
            forceUnsubscribe(view.uuid());
            return; // unregistered: no page frame and no result frame
        }
        try {
            if (page instanceof TvPageQueryAction.QueryQueuePage q) {
                List<TvSharedMediaView> items = playback.loadQueue(tvId).stream().map(TvPlaybackManager.QueueItem::view).toList();
                var pages = TvQueuePageFrame.paginateQueueToFit(session.connectionId(),
                        tvId, session.activeSubGen, snapshot.queueRevision(), items);
                if (q.pageIndex() < 0 || q.pageIndex() >= pages.size()) {
                    sendResult(view, session, requestId, tvId, snapshot, TvRejectionCode.OUT_OF_RANGE, "queue-page-out-of-range");
                    return;
                }
                sender.send(view.uuid(), TvProtocolConstants.QUEUE_CHANNEL,
                        TvProtocolCodec.encodeQueuePage(pages.get(q.pageIndex())));
            } else if (page instanceof TvPageQueryAction.QueryHomePage h) {
                List<TvSharedMediaView> items = catalog.homeViews(h.queryOrEmpty());
                var pages = TvHomePageFrame.paginateHomeToFit(session.connectionId(),
                        tvId, session.activeSubGen, h.shelfId(), "", h.queryOrEmpty(), items);
                if (h.pageIndex() < 0 || h.pageIndex() >= pages.size()) {
                    sendResult(view, session, requestId, tvId, snapshot, TvRejectionCode.OUT_OF_RANGE, "home-page-out-of-range");
                    return;
                }
                sender.send(view.uuid(), TvProtocolConstants.HOME_CHANNEL,
                        TvProtocolCodec.encodeHomePage(pages.get(h.pageIndex())));
            }
        } catch (IllegalArgumentException e) {
            sendResult(view, session, requestId, tvId, snapshot, TvRejectionCode.FRAME_TOO_LARGE, "page-frame-too-large");
        } catch (IOException e) {
            sendResult(view, session, requestId, tvId, snapshot, TvRejectionCode.FRAME_TOO_LARGE, "page-frame-too-large");
        }
    }

    // ---------------- S8 playback / queue mutations ----------------

    private void handlePlayback(PlayerView view, Session session, TvPlaybackAction action) {
        String tvId = action.tvId();
        if (!passS5(view, session, tvId, action.requestId(), action.expectedSubscriptionGeneration())) {
            return;
        }
        if (drainingRejected(view, session, action.requestId(), tvId)) {
            return;
        }
        if (session.activeWatchAlong) {
            sendResult(view, session, action.requestId(), tvId, snapshotOrNull(tvId),
                    TvRejectionCode.REMOTE_WATCH_ALONG_READ_ONLY, "remote-read-only");
            return;
        }
        if (action.command() == TvPlaybackAction.PlaybackCommand.PREVIOUS) {
            sendResult(view, session, action.requestId(), tvId, snapshotOrNull(tvId),
                    TvRejectionCode.UNSUPPORTED_COMMAND, "previous-unsupported");
            return;
        }
        var snapshot = snapshotOrNull(tvId);
        TvRejectionCode pre = mutationPrecheck(view, session, snapshot);
        if (pre == null && !TvPlaybackPermissions.canOperatePlayback(snapshot, view.uuid(), isAdmin(view))) {
            pre = TvRejectionCode.PERMISSION_DENIED;
        }
        if (pre != null) {
            sendResult(view, session, action.requestId(), tvId, snapshot, pre, "playback-precheck");
            return;
        }
        ActorMutationLease lease = issueLease(view, session, snapshot);
        session.pendingCount++;
        boolean isAdmin = isAdmin(view);
        playback.playbackAction(lease, action, view.uuid(), isAdmin, clockMs.getAsLong())
                .whenComplete((outcome, err) -> mainExecutor.accept(() -> {
                    session.pendingCount = Math.max(0, session.pendingCount - 1);
                    completeMutation(view, session, lease, action.requestId(), tvId, outcome, err);
                }));
    }

    private void handleQueue(PlayerView view, Session session, TvQueueAction action) {
        String tvId = action.tvId();
        if (!passS5(view, session, tvId, action.requestId(), action.expectedSubscriptionGeneration())) {
            return;
        }
        if (drainingRejected(view, session, action.requestId(), tvId)) {
            return;
        }
        if (session.activeWatchAlong) {
            sendResult(view, session, action.requestId(), tvId, snapshotOrNull(tvId),
                    TvRejectionCode.REMOTE_WATCH_ALONG_READ_ONLY, "remote-read-only");
            return;
        }
        var snapshot = snapshotOrNull(tvId);
        // Enqueue catalog classification happens before lease issuance (zero writes on refusal).
        TvCatalogService.Classification classification = null;
        if (action instanceof TvQueueAction.Enqueue enq) {
            classification = catalog.classify(enq.serviceCandidate(), enq.normalizedId(), enq.titleHintOrEmpty());
            if (!classification.accepted()) {
                sendResult(view, session, enq.requestId(), tvId, snapshot, classification.rejection(), "enqueue-catalog");
                return;
            }
        }
        TvRejectionCode pre = mutationPrecheck(view, session, snapshot);
        if (pre != null) {
            sendResult(view, session, action.requestId(), tvId, snapshot, pre, "queue-precheck");
            return;
        }
        boolean isAdmin = isAdmin(view);
        boolean allowed;
        if (action instanceof TvQueueAction.Enqueue) {
            allowed = TvPlaybackPermissions.canEnqueue(snapshot, view.uuid(), isAdmin);
        } else if (action instanceof TvQueueAction.RemoveAt r) {
            var q = playback.loadQueue(tvId);
            if (r.queueIndex() < 0 || r.queueIndex() >= q.size()) {
                sendResult(view, session, r.requestId(), tvId, snapshot,
                        TvRejectionCode.QUEUE_EMPTY_OR_BOUNDARY, "remove-out-of-range");
                return;
            }
            var entry = q.get(r.queueIndex());
            boolean played = snapshot.currentMedia() != null && entry.view() != null
                    && entry.view().equals(snapshot.currentMedia());
            allowed = TvPlaybackPermissions.canRemoveAt(snapshot, view.uuid(), isAdmin, entry.addedByUuid(), played);
        } else if (action instanceof TvQueueAction.Clear) {
            allowed = TvPlaybackPermissions.canClear(snapshot, view.uuid(), isAdmin);
        } else {
            allowed = TvPlaybackPermissions.canSetPermissionMode(snapshot, view.uuid(), isAdmin);
        }
        if (!allowed) {
            sendResult(view, session, action.requestId(), tvId, snapshot,
                    TvRejectionCode.PERMISSION_DENIED, "queue-permission");
            return;
        }
        ActorMutationLease lease = issueLease(view, session, snapshot);
        session.pendingCount++;
        long now = clockMs.getAsLong();
        TvSharedMediaView enqueueView = classification == null ? null : classification.view();
        var future = switch (action) {
            case TvQueueAction.Enqueue enq -> playback.enqueue(lease, tvId, enqueueView, view.uuid(), isAdmin,
                    new TvPlaybackManager.ExpectedVersions(null, null, enq.expectedQueueRevision()), now);
            case TvQueueAction.RemoveAt rem -> playback.removeAt(lease, tvId, rem.queueIndex(), view.uuid(), isAdmin,
                    new TvPlaybackManager.ExpectedVersions(null, null, rem.expectedQueueRevision()), now);
            case TvQueueAction.Clear clr -> playback.clearQueue(lease, tvId, view.uuid(), isAdmin,
                    new TvPlaybackManager.ExpectedVersions(null, null, clr.expectedQueueRevision()), now);
            case TvQueueAction.SetPermissionMode spm -> playback.setPermissionMode(lease, tvId, spm.permissionMode(),
                    view.uuid(), isAdmin,
                    new TvPlaybackManager.ExpectedVersions(spm.expectedTimelineGeneration(), spm.expectedStateRevision(), null), now);
        };
        future.whenComplete((outcome, err) -> mainExecutor.accept(() -> {
            session.pendingCount = Math.max(0, session.pendingCount - 1);
            completeMutation(view, session, lease, action.requestId(), tvId, outcome, err);
        }));
    }

    /**
     * S3 purchase delegation (Wave 2B): the session-authentic player UUID is the only
     * buyer identity; the wire {@code buyerUuid} must match it exactly before the
     * bridge is called. The async reply reuses the sealed {@code TvActionResultFrame}
     * shape ({@code tvId=""}, zero snapshot generations) on the main executor, with
     * the pending count decremented on completion or failure alike.
     */
    private void handlePurchase(PlayerView view, Session session, TvPurchaseAction purchase,
            TvTraderPurchaseBridge bridge) {
        UUID playerId = view.uuid();
        if (playerId == null || !playerId.toString().equals(purchase.buyerUuid())) {
            sendResult(view, session, purchase.requestId(), "", null,
                    TvRejectionCode.PERMISSION_DENIED, "tv:buyer_mismatch");
            return;
        }
        // Entry prechecks (fail-closed, pending count untouched): draining lifecycle,
        // live online/alive/permission state, and the playback read-only shutdown gate.
        if (drainingRejected(view, session, purchase.requestId(), "")) {
            return;
        }
        if (!view.online() || view.dead() || !view.hasPermission("fugu.tv.use")) {
            sendResult(view, session, purchase.requestId(), "", null,
                    TvRejectionCode.PERMISSION_DENIED, "tv:precheck_failed");
            return;
        }
        boolean readOnly;
        try {
            readOnly = playback != null && playback.isReadOnly();
        } catch (Throwable e) {
            readOnly = true;
        }
        if (readOnly) {
            sendResult(view, session, purchase.requestId(), "", null,
                    TvRejectionCode.UNSUPPORTED_COMMAND, "tv:purchase_disabled");
            return;
        }
        session.pendingCount++;
        CompletableFuture<TvTraderPurchaseBridge.PurchaseReply> future;
        try {
            if (purchase instanceof TvPurchaseAction.RequestQuote q) {
                future = bridge.requestQuote(playerId, q.requestId(), q.skuId(), q.quantity(),
                        q.expectedCurrencyId(), q.expectedCurrencyScale(), q.expectedUnitPriceMinor(), "tv");
            } else if (purchase instanceof TvPurchaseAction.SubmitOrder s) {
                future = bridge.submitOrder(playerId, s.quoteId(), s.stableOrderId(), s.skuId(), s.quantity(),
                        s.currencyId(), s.currencyScale(), s.unitPriceMinor(), "tv");
            } else if (purchase instanceof TvPurchaseAction.QueryOrderStatus qs) {
                future = bridge.queryOrderStatus(playerId, qs.stableOrderId());
            } else {
                future = CompletableFuture.completedFuture(new TvTraderPurchaseBridge.PurchaseReply(
                        false, TvRejectionCode.PERMISSION_DENIED, "tv:internal_error", null));
            }
        } catch (Throwable e) {
            future = CompletableFuture.failedFuture(e);
        }
        if (future == null) {
            future = CompletableFuture.failedFuture(new IllegalStateException("purchase bridge returned null future"));
        }
        future.whenComplete((reply, err) -> mainExecutor.accept(() -> {
            session.pendingCount = Math.max(0, session.pendingCount - 1);
            if (sessions.get(playerId) != session) {
                return; // session replaced/quit while in flight: stale reply suppressed
            }
            PlayerView current = currentView(playerId, session);
            if (current == null || !current.online() || current.dead() || !current.hasPermission("fugu.tv.use")) {
                return; // revocation since entry: no individual reply at all (fail-closed)
            }
            if (err != null || reply == null) {
                sendResult(current, session, purchase.requestId(), "", null,
                        TvRejectionCode.PERMISSION_DENIED, "tv:internal_error");
                return;
            }
            if (!stillV2Capable(current, session)) {
                return; // unregistered after entry: no result frame either
            }
            TvRejectionCode code = reply.accepted() ? null
                    : (reply.rejectionCodeOrNull() == null ? TvRejectionCode.PERMISSION_DENIED : reply.rejectionCodeOrNull());
            String detail = reply.detailOrEmpty() == null ? "" : reply.detailOrEmpty();
            try {
                sendFrame(current, new TvActionResultFrame(session.connectionId(), purchase.requestId(), "",
                        session.activeSubGen, 0L, 0L, 0L, reply.accepted(), code, detail));
            } catch (RuntimeException e) {
                sendResult(current, session, purchase.requestId(), "", null,
                        TvRejectionCode.PERMISSION_DENIED, "tv:internal_error");
            }
        }));
    }

    private ActorMutationLease issueLease(PlayerView view, Session session, TvPlaybackManager.PlaybackSnapshot snapshot) {
        var anchor = TvPlaybackManager.anchorOf(snapshot);
        return registry.activateLease(view.uuid(), snapshot.tvId(), session.activeSubGen,
                anchor.world(), anchor.x(), anchor.y(), anchor.z());
    }

    /** Distance/online/read-only preconditions shared by every mutation. Permission is op-specific. */
    private TvRejectionCode mutationPrecheck(PlayerView view, Session session,
            TvPlaybackManager.PlaybackSnapshot snapshot) {
        if (snapshot == null || !"ACTIVE".equals(snapshot.state())) {
            return TvRejectionCode.TV_NOT_ACTIVE;
        }
        if (playback.isReadOnly()) {
            return TvRejectionCode.INVALID_PLAYBACK_STATE;
        }
        if (!view.online() || view.dead()) {
            return TvRejectionCode.PERMISSION_DENIED;
        }
        boolean sameWorld = view.worldName() != null && view.worldName().equals(snapshot.world());
        double distSq = TvPlaybackManager.distanceSquaredToTv(view.worldName(), view.x(), view.y(), view.z(), snapshot);
        if (!sameWorld || distSq > controlRadiusSq) {
            return TvRejectionCode.OUT_OF_RANGE;
        }
        return null;
    }

    /**
     * Common callback guard (main thread, at completion time): the commit-time
     * flags alone never authorize an individual reply. The current lease must
     * still be the registry-active lease for the same connection/generation/TV,
     * the player must be online with fugu.tv.use and a current viewing right.
     */
    private boolean callbackGuard(PlayerView view, Session session, ActorMutationLease lease, String tvId) {
        if (view == null || session == null || lease == null || tvId == null) {
            return false;
        }
        UUID uuid = view.uuid();
        if (sessions.get(uuid) != session) {
            return false;
        }
        if (!tvId.equals(session.activeTvId) || session.activeSubGen != lease.subscriptionGeneration) {
            return false;
        }
        if (!lease.isActive()) {
            return false;
        }
        var active = registry.activeLease(uuid);
        if (active.isEmpty() || active.get() != lease) {
            return false;
        }
        if (!lease.connectionId.equals(session.connectionId)
                || !lease.connectionId.equals(registry.connectionIdOf(uuid))) {
            return false;
        }
        PlayerView current = currentView(uuid, session);
        if (current == null || !current.online() || current.dead() || !current.hasPermission("fugu.tv.use")) {
            return false;
        }
        var snapshot = snapshotOrNull(tvId);
        if (snapshot == null || !"ACTIVE".equals(snapshot.state())) {
            return false;
        }
        return TvPlaybackPermissions.canView(snapshot, uuid, isAdmin(current));
    }

    private void completeMutation(PlayerView view, Session session, ActorMutationLease lease, String requestId,
            String tvId, TvPlaybackManager.MutationOutcome outcome, Throwable err) {
        if (err != null || outcome == null) {
            return; // unknown: suppress every reply
        }
        if (outcome.linearization() == TvPlaybackManager.Linearization.COMMIT_UNKNOWN) {
            return; // case C: no reply, no broadcast (readback-confirmed commits arrive as COMMITTED)
        }
        boolean authorized = callbackGuard(view, session, lease, tvId);
        if (outcome.committed() && outcome.accepted()) {
            // Case B / guard mismatch: suppress only the individual success
            // reply to the revoked actor; other subscribers still sync.
            if (authorized && !outcome.suppressIndividualSuccess()) {
                sendAccepted(view, session, requestId, tvId, outcome.after(), session.activeSubGen);
            }
            broadcastState(tvId);
            return;
        }
        if (!authorized) {
            return; // revoked/replaced since entry: no individual reply at all
        }
        TvRejectionCode code = outcome.rejectionCode() == null
                ? TvRejectionCode.INVALID_FRAME : outcome.rejectionCode();
        var snapshot = outcome.after() != null ? outcome.after() : snapshotOrNull(tvId);
        sendResult(view, session, requestId, tvId, snapshot, code, outcome.detail());
    }

    /** Trigger 13 driver: the plugin follow-up schedules this on the main thread. */
    public void tickAutoAdvance(long nowMs) {
        java.util.Set<String> targets = java.util.concurrent.ConcurrentHashMap.newKeySet();
        sessions.values().forEach(s -> {
            if (s.activeTvId != null) {
                targets.add(s.activeTvId);
            }
            if (s.commandWatchTvId != null) {
                targets.add(s.commandWatchTvId);
            }
        });
        for (String tvId : targets) {
            playback.autoAdvance(tvId, nowMs).whenComplete((outcome, err) -> {
                if (err == null && outcome != null && outcome.committed()) {
                    mainExecutor.accept(() -> broadcastState(tvId));
                }
            });
        }
    }

    // ---------------- broadcast (fresh authorization per subscriber) ----------------

    public void broadcastState(String tvId) {
        var snapshot = snapshotOrNull(tvId);
        if (snapshot == null || !"ACTIVE".equals(snapshot.state())) {
            // Force-clear subscriptions to a vanished TV.
            for (UUID uuid : subscribersOf(tvId)) {
                forceUnsubscribe(uuid);
            }
            // TV-disappearance scan: command-watch state (both slots) dies too.
            for (Session s : sessions.values()) {
                clearWatchStateFor(s, tvId);
            }
            return;
        }
        int viewers = subscribersOf(tvId).size();
        for (Map.Entry<UUID, Session> e : sessions.entrySet()) {
            Session s = e.getValue();
            UUID uuid = e.getKey();
            if (tvId.equals(s.activeTvId)) {
                PlayerView view = currentView(uuid, s);
                if (view == null || !freshDeliveryAuthorized(view, s, snapshot)
                        || !stillV2Capable(view, s)) {
                    forceUnsubscribe(uuid);
                    continue;
                }
                byte[] frame = encodeOrdinary(view, s, snapshot, viewers);
                if (frame != null) {
                    sender.send(uuid, TvProtocolConstants.STATE_CHANNEL, frame);
                }
            } else if (tvId.equals(s.commandWatchTvId)) {
                PlayerView view = currentView(uuid, s);
                if (view == null || !freshCommandAuthorized(view, snapshot)) {
                    clearWatchStateFor(s, tvId);
                    continue;
                }
                chat.sendChat(uuid, chatSummary(snapshot));
            }
        }
    }

    public static String chatSummary(TvPlaybackManager.PlaybackSnapshot snapshot) {
        String media = snapshot.currentMedia() == null ? "none"
                : snapshot.currentMedia().normalizedId() + " (" + snapshot.currentMedia().durationSec() + "s)";
        return "tv state=" + snapshot.playState().name() + " media=" + media
                + " timeline=" + snapshot.timelineGeneration() + " stateRev=" + snapshot.stateRevision()
                + " queueRev=" + snapshot.queueRevision();
    }

    // ---------------- /tv watch command sessions ----------------

    /**
     * Registers a non-MOD command watch session after fresh checks.
     * Returns false (and registers nothing) when unauthorized/absent.
     */
    public boolean registerCommandWatch(PlayerView view, String tvId) {
        if (view == null || view.uuid() == null) {
            return false;
        }
        Session s = ensureSession(view);
        var snapshot = snapshotOrNull(tvId);
        if (snapshot == null || !"ACTIVE".equals(snapshot.state()) || !freshCommandAuthorized(view, snapshot)) {
            return false;
        }
        s.commandWatchTvId = tvId;
        s.pendingCommandWatch = null;
        return true;
    }

    /** Registers a V2 pending command watch; confirmation still requires FTC1 Subscribe. */
    public boolean registerPendingCommandWatch(PlayerView view, String tvId) {
        if (view == null || view.uuid() == null) {
            return false;
        }
        Session s = ensureSession(view);
        var snapshot = snapshotOrNull(tvId);
        if (snapshot == null || !"ACTIVE".equals(snapshot.state()) || !freshCommandAuthorized(view, snapshot)) {
            return false;
        }
        if (!isV2Capable(view)) {
            return registerCommandWatch(view, tvId);
        }
        s.pendingCommandWatch = new PendingCommandWatch(tvId, true);
        return true;
    }

    public void clearCommandWatch(UUID player) {
        if (player == null) {
            return;
        }
        Session s = sessions.get(player);
        if (s != null) {
            clearCommandWatchState(s);
        }
    }

    public Optional<String> commandWatchTvId(UUID player) {
        if (player == null) {
            return Optional.empty();
        }
        Session s = sessions.get(player);
        return s == null || s.commandWatchTvId == null ? Optional.empty() : Optional.of(s.commandWatchTvId);
    }

    public Optional<PendingCommandWatch> pendingCommandWatch(UUID player) {
        if (player == null) {
            return Optional.empty();
        }
        Session s = sessions.get(player);
        return s == null ? Optional.empty() : Optional.ofNullable(s.pendingCommandWatch);
    }

    // ---------------- authorization helpers ----------------

    private boolean isAdmin(PlayerView view) {
        return view != null && view.hasPermission("fugu.tv.admin");
    }

    private boolean freshEntryAuthorized(PlayerView view, TvPlaybackManager.PlaybackSnapshot snapshot, boolean watchAlong) {
        if (view == null || !view.online() || view.dead()) {
            return false;
        }
        if (!view.hasPermission("fugu.tv.use")) {
            return false;
        }
        if (watchAlong && !view.canRemoteWatch()) {
            return false;
        }
        if (snapshot != null && !TvPlaybackPermissions.canView(snapshot, view.uuid(), isAdmin(view))) {
            return false;
        }
        Session s = sessions.get(view.uuid());
        String conn = registry.connectionIdOf(view.uuid());
        return conn != null && !conn.isBlank() && (s == null || conn.equals(s.connectionId()));
    }

    private boolean freshDeliveryAuthorized(PlayerView view, Session session, TvPlaybackManager.PlaybackSnapshot snapshot) {
        if (view == null || !view.online()) {
            return false;
        }
        if (!registry.connectionIdOf(view.uuid()).equals(session.connectionId())) {
            return false;
        }
        if (!view.hasPermission("fugu.tv.use")) {
            return false;
        }
        if (session.activeWatchAlong && !view.canRemoteWatch()) {
            return false;
        }
        return TvPlaybackPermissions.canView(snapshot, view.uuid(), isAdmin(view));
    }

    private boolean freshCommandAuthorized(PlayerView view, TvPlaybackManager.PlaybackSnapshot snapshot) {
        if (view == null || !view.online() || view.dead() || !view.hasPermission("fugu.tv.use")) {
            return false;
        }
        if (!view.canRemoteWatch()) {
            return false;
        }
        return TvPlaybackPermissions.canView(snapshot, view.uuid(), isAdmin(view));
    }

    private PlayerView currentView(UUID uuid, Session session) {
        PlayerView view = views == null ? null : views.viewOf(uuid);
        if (view != null) {
            lastViews.put(uuid, view);
            return view;
        }
        return lastViews.get(uuid);
    }

    // ---------------- frame helpers ----------------

    private TvPlaybackManager.PlaybackSnapshot snapshotOrNull(String tvId) {
        if (tvId == null || tvId.isBlank() || playback == null) {
            return null;
        }
        return playback.loadSnapshot(tvId).orElse(null);
    }

    private byte[] encodeInitial(PlayerView view, Session session, TvPlaybackManager.PlaybackSnapshot snapshot,
            long subGen, long previousGen, String requestId) {
        try {
            var frame = snapshot.toAnchorFrame(session.connectionId(), subGen, requestId, previousGen,
                    playback.queueLength(snapshot.tvId()), subscribersOf(snapshot.tvId()).size());
            byte[] bytes = TvProtocolCodec.encodeStateAnchor(frame);
            return bytes.length <= TvProtocolConstants.MAX_STATE_BYTES ? bytes : null;
        } catch (IOException | RuntimeException e) {
            return null;
        }
    }

    private byte[] encodeOrdinary(PlayerView view, Session session, TvPlaybackManager.PlaybackSnapshot snapshot) {
        return encodeOrdinary(view, session, snapshot, subscribersOf(snapshot.tvId()).size());
    }

    private byte[] encodeOrdinary(PlayerView view, Session session, TvPlaybackManager.PlaybackSnapshot snapshot, int viewers) {
        try {
            var frame = snapshot.toAnchorFrame(session.connectionId(), session.activeSubGen, "", 0L,
                    playback.queueLength(snapshot.tvId()), viewers);
            byte[] bytes = TvProtocolCodec.encodeStateAnchor(frame);
            return bytes.length <= TvProtocolConstants.MAX_STATE_BYTES ? bytes : null;
        } catch (IOException | RuntimeException e) {
            return null;
        }
    }

    private void sendAccepted(PlayerView view, Session session, String requestId, String tvId,
            TvPlaybackManager.PlaybackSnapshot snapshot, long activeSubGenOverride) {
        if (!stillV2Capable(view, session)) {
            return; // unregistered after entry: no result frame either
        }
        long subGen = activeSubGenOverride;
        long timeline = snapshot == null ? 0L : snapshot.timelineGeneration();
        long stateRev = snapshot == null ? 0L : snapshot.stateRevision();
        long queueRev = snapshot == null ? 0L : snapshot.queueRevision();
        sendFrame(view, TvActionResultFrame.accepted(session.connectionId(), requestId,
                tvId == null ? "" : tvId, subGen, timeline, stateRev, queueRev));
    }

    private void sendResult(PlayerView view, Session session, String requestId, String tvId,
            TvPlaybackManager.PlaybackSnapshot snapshot, TvRejectionCode code, String detail) {
        if (session != null && !stillV2Capable(view, session)) {
            return; // unregistered after entry: no result frame either
        }
        long subGen = session == null ? 0L : session.activeSubGen;
        long timeline = snapshot == null ? 0L : snapshot.timelineGeneration();
        long stateRev = snapshot == null ? 0L : snapshot.stateRevision();
        long queueRev = snapshot == null ? 0L : snapshot.queueRevision();
        sendFrame(view, TvActionResultFrame.rejected(session.connectionId(),
                requestId == null || requestId.isBlank() ? "unknown" : requestId,
                tvId == null ? "" : tvId, subGen, timeline, stateRev, queueRev, code, detail == null ? "" : detail));
    }

    private void sendFrame(PlayerView view, TvActionResultFrame frame) {
        try {
            byte[] bytes = TvProtocolCodec.encodeActionResult(frame);
            if (bytes.length <= TvProtocolConstants.MAX_ACTION_RESULT_BYTES) {
                sender.send(view.uuid(), TvProtocolConstants.ACTION_S2C_CHANNEL, bytes);
            }
        } catch (IOException | RuntimeException ignored) {
            // unencodable result frames are dropped, never partially sent
        }
    }

    private void replyInvalid(PlayerView view, Session session, TvRejectionCode code, byte[] raw) {
        // S1 reply gate: matching channel/magic/direction already verified by the
        // caller path, plus pre-existing v2 capability and an extractable requestId.
        if (session == null || !isV2Capable(session.protocolV2Verified, view.listeningChannels())) {
            return;
        }
        String[] extracted = extractRequestAndTv(raw);
        if (extracted == null || extracted[0] == null || extracted[0].isBlank()
                || extracted[0].getBytes(StandardCharsets.UTF_8).length > 64) {
            return;
        }
        var snapshot = extracted[1] == null || extracted[1].isBlank() ? null : snapshotOrNull(extracted[1]);
        sendResult(view, session, extracted[0], extracted[1] == null ? "" : extracted[1], snapshot, code, "invalid-frame");
    }

    private String[] extractRequestAndTv(byte[] raw) {
        if (raw == null || raw.length < TvProtocolConstants.HEADER_BYTES) {
            return null;
        }
        try {
            byte[] payload = java.util.Arrays.copyOfRange(raw, TvProtocolConstants.HEADER_BYTES, raw.length);
            Map<String, Object> map = TvStrictJson.parseObjectUtf8(payload);
            Object req = map.get("requestId");
            Object tv = map.get("tvId");
            return new String[]{req == null ? null : String.valueOf(req), tv == null ? "" : String.valueOf(tv)};
        } catch (Throwable e) {
            return null;
        }
    }

    private record HeaderCheck(boolean mismatch, TvRejectionCode rejection) {
        static HeaderCheck ok() { return new HeaderCheck(false, null); }
        static HeaderCheck mismatchCheck() { return new HeaderCheck(true, null); }
        static HeaderCheck reject(TvRejectionCode code) { return new HeaderCheck(false, code); }
    }

    private HeaderCheck checkHeader(byte[] raw, byte[] expectedMagic, int maxBytes) {
        if (raw == null || raw.length < TvProtocolConstants.HEADER_BYTES) {
            return HeaderCheck.mismatchCheck();
        }
        if (!TvProtocolConstants.matchesMagic(raw, 0, expectedMagic)) {
            return HeaderCheck.mismatchCheck();
        }
        if (raw[5] != TvProtocolConstants.DIRECTION_C2S) {
            return HeaderCheck.mismatchCheck();
        }
        if (raw.length > maxBytes) {
            return HeaderCheck.reject(TvRejectionCode.FRAME_TOO_LARGE);
        }
        if (raw[4] != (byte) TvProtocolConstants.VERSION) {
            return HeaderCheck.reject(TvRejectionCode.UNSUPPORTED_VERSION);
        }
        return HeaderCheck.ok();
    }

    private boolean tryConsumeToken(Session session, long nowMs) {
        synchronized (session) {
            long elapsed = Math.max(0L, nowMs - session.lastRefillMs);
            session.tokens = Math.min(BURST, session.tokens + elapsed / 1000.0d * REFILL_PER_SEC);
            session.lastRefillMs = nowMs;
            if (session.tokens >= 1.0d) {
                session.tokens -= 1.0d;
                return true;
            }
            return false;
        }
    }

    private static String requestIdOf(TvClientAction action) {
        if (action instanceof TvPlaybackAction a) return a.requestId();
        if (action instanceof TvSyncQueryAction a) return a.requestId();
        if (action instanceof TvSubscriptionAction.Subscribe a) return a.requestId();
        if (action instanceof TvSubscriptionAction.Unsubscribe a) return a.requestId();
        if (action instanceof TvQueueAction a) return a.requestId();
        if (action instanceof TvPageQueryAction a) return a.requestId();
        if (action instanceof dev.fugu.tv.core.protocol.TvPurchaseAction a) return a.requestId();
        return "unknown";
    }

    private static String tvIdOf(TvClientAction action) {
        if (action instanceof TvPlaybackAction a) return a.tvId();
        if (action instanceof TvSyncQueryAction a) return a.tvId();
        if (action instanceof TvSubscriptionAction.Subscribe a) return a.tvId();
        if (action instanceof TvSubscriptionAction.Unsubscribe a) return a.tvId();
        if (action instanceof TvQueueAction a) return a.tvId();
        if (action instanceof TvPageQueryAction a) return a.tvId();
        return "";
    }

}
