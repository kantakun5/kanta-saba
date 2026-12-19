package dev.fugu.tv.net;

import dev.fugu.tv.config.DispatchGate;
import dev.fugu.tv.core.furniture.TvFurnitureGeometry;
import dev.fugu.tv.core.furniture.TvScreenRay;
import dev.fugu.tv.core.protocol.TvInteractionProtocol;
import dev.fugu.tv.playback.TvPlaybackManager;
import dev.fugu.tv.playback.TvPlaybackPermissions;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.function.BooleanSupplier;
import java.util.function.Predicate;
import java.util.function.Supplier;
import java.util.logging.Level;
import org.bukkit.entity.Player;
import org.bukkit.plugin.Plugin;
import org.bukkit.plugin.messaging.PluginMessageListener;
import org.jetbrains.annotations.NotNull;

/**
 * B-280 right-click TV interaction endpoint on the two dedicated channels
 * ({@code fugu:tv_interact_c2s} / {@code fugu:tv_interact_s2c}). The seven
 * existing FTV1/FTQ1/FTH1/FTK1/FTC1 channels in {@link TvChannelHandler} are
 * not touched.
 *
 * <p>Decision order (fail-closed at every step): malformed payload →
 * {@code BAD_REQUEST}; plugin not ready (not {@code READY_NORMAL} or the
 * dispatch gate refuses new work) → {@code NOT_READY}; null/offline/dead
 * player, missing {@code fugu.tv.use}, or an active watch-along session →
 * {@code PERMISSION_DENIED}; otherwise the nearest same-world ACTIVE TV whose
 * screen the eye ray hits within {@value #MAX_RANGE_BLOCKS} blocks and which
 * {@link TvPlaybackPermissions#canView} allows → {@code OK <tvId>}. Misses map
 * to {@code PERMISSION_DENIED} (hit but not viewable), {@code OUT_OF_RANGE}
 * (aimed at an ACTIVE TV beyond range), {@code TV_NOT_ACTIVE} (only inactive
 * TVs aimed at) or {@code NO_TV}.</p>
 *
 * <p>The pure decision entry points are {@link #handle(TvSubscriptionManager.PlayerView, byte[])}
 * and {@link #handle(TvSubscriptionManager.PlayerView, double, double, double, double, double, double, byte[])};
 * the Bukkit listener derives eye position/direction from the live player and
 * sends the encoded response back on the S2C channel. No URL or secret is
 * ever logged — only the outcome code and (on success) the tvId.</p>
 */
public final class TvInteractionHandler implements PluginMessageListener {

    public static final double MAX_RANGE_BLOCKS = 6.0d;
    public static final String USE_PERMISSION = "fugu.tv.use";
    public static final String ADMIN_PERMISSION = "fugu.tv.admin";

    private static final double FAR_RANGE_BLOCKS = 1_000_000_000.0d;
    private static final double DEFAULT_EYE_HEIGHT = 1.62d;

    private final Plugin plugin;
    private final Supplier<List<TvPlaybackManager.PlaybackSnapshot>> snapshotsSupplier;
    private final DispatchGate gate;
    private final BooleanSupplier readySupplier;
    private final Predicate<UUID> watchAlongPredicate;
    private volatile boolean registered;

    /** Production wiring used by {@code FuguTvPlugin}. */
    public TvInteractionHandler(Plugin plugin, TvPlaybackManager playback,
            TvSubscriptionManager subscriptionManager, DispatchGate gate, BooleanSupplier readySupplier) {
        this(plugin,
                playback == null ? List::of : playback::listActiveSnapshots,
                gate,
                readySupplier,
                subscriptionManager == null ? uuid -> false : subscriptionManager::isWatchAlong);
    }

    /**
     * Fully injectable wiring (also the form tests use, with fabricated
     * snapshots and no Bukkit objects at all). {@code readySupplier} may be
     * null (the gate check alone then decides) and {@code watchAlongPredicate}
     * may be null (treated as "never watch-along").
     */
    public TvInteractionHandler(Plugin plugin,
            Supplier<List<TvPlaybackManager.PlaybackSnapshot>> snapshotsSupplier,
            DispatchGate gate, BooleanSupplier readySupplier, Predicate<UUID> watchAlongPredicate) {
        this.plugin = plugin;
        this.snapshotsSupplier = snapshotsSupplier == null ? List::of : snapshotsSupplier;
        this.gate = gate;
        this.readySupplier = readySupplier;
        this.watchAlongPredicate = watchAlongPredicate == null ? uuid -> false : watchAlongPredicate;
    }

    /** Registers the outgoing S2C and incoming C2S interaction channels. */
    public boolean registerChannels() {
        if (plugin != null) {
            var messenger = plugin.getServer().getMessenger();
            messenger.registerOutgoingPluginChannel(plugin, TvInteractionProtocol.S2C_CHANNEL);
            messenger.registerIncomingPluginChannel(plugin, TvInteractionProtocol.C2S_CHANNEL, this);
        }
        registered = true;
        return plugin != null;
    }

    public void unregisterChannels() {
        if (plugin != null) {
            var messenger = plugin.getServer().getMessenger();
            messenger.unregisterIncomingPluginChannel(plugin, TvInteractionProtocol.C2S_CHANNEL);
            messenger.unregisterOutgoingPluginChannel(plugin, TvInteractionProtocol.S2C_CHANNEL);
        }
        registered = false;
    }

    public boolean isRegistered() {
        return registered;
    }

    @Override
    public void onPluginMessageReceived(@NotNull String channel, @NotNull Player player,
            @NotNull byte[] message) {
        if (!registered || !TvInteractionProtocol.C2S_CHANNEL.equals(channel)) {
            return;
        }
        var eye = player.getEyeLocation();
        var dir = eye.getDirection();
        TvInteractionProtocol.Response response = handle(
                new TvChannelHandler.BukkitPlayerView(player),
                eye.getX(), eye.getY(), eye.getZ(),
                dir.getX(), dir.getY(), dir.getZ(),
                message);
        byte[] payload = response.ok()
                ? TvInteractionProtocol.encodeOk(response.tvIdOrEmpty())
                : TvInteractionProtocol.encodeError(response.errorCodeOrEmpty());
        if (plugin != null) {
            try {
                plugin.getLogger().log(Level.FINE, "tv_interact ok={0} tvId={1} error={2}",
                        new Object[] {response.ok(), response.tvIdOrEmpty(), response.errorCodeOrEmpty()});
            } catch (Throwable ignored) {
                // logging must never break the response path
            }
            if (player.isOnline()) {
                player.sendPluginMessage(plugin, TvInteractionProtocol.S2C_CHANNEL, payload);
            }
        }
    }

    /**
     * Decision entry point without explicit eye/look: a live
     * {@link TvChannelHandler.BukkitPlayerView} supplies the player's real
     * eye location and direction; any other view has no look direction, so
     * after the payload/ready/permission checks it fails closed with
     * {@code BAD_REQUEST} (use the eye/dir overload in tests).
     */
    public TvInteractionProtocol.Response handle(TvSubscriptionManager.PlayerView view, byte[] raw) {
        if (view instanceof TvChannelHandler.BukkitPlayerView bukkitView && bukkitView.player() != null) {
            Player player = bukkitView.player();
            var eye = player.getEyeLocation();
            var dir = eye.getDirection();
            return handle(view, eye.getX(), eye.getY(), eye.getZ(),
                    dir.getX(), dir.getY(), dir.getZ(), raw);
        }
        if (view == null) {
            return handle(view, 0.0d, DEFAULT_EYE_HEIGHT, 0.0d, 0.0d, 0.0d, 0.0d, raw);
        }
        return handle(view, view.x(), view.y() + DEFAULT_EYE_HEIGHT, view.z(),
                0.0d, 0.0d, 0.0d, raw);
    }

    /** Pure decision core: eye position and look direction are supplied by the caller. */
    public TvInteractionProtocol.Response handle(TvSubscriptionManager.PlayerView view,
            double eyeX, double eyeY, double eyeZ, double dirX, double dirY, double dirZ, byte[] raw) {
        if (!TvInteractionProtocol.isInteractRequest(raw)) {
            return error(TvInteractionProtocol.ERROR_BAD_REQUEST);
        }
        if (!isReady()) {
            return error(TvInteractionProtocol.ERROR_NOT_READY);
        }
        UUID uuid = safeUuid(view);
        if (uuid == null || !safeOnline(view) || safeDead(view) || !safeHasPermission(view, USE_PERMISSION)) {
            return error(TvInteractionProtocol.ERROR_PERMISSION_DENIED);
        }
        boolean watchAlong;
        try {
            watchAlong = watchAlongPredicate.test(uuid);
        } catch (Throwable e) {
            return error(TvInteractionProtocol.ERROR_PERMISSION_DENIED);
        }
        if (watchAlong) {
            return error(TvInteractionProtocol.ERROR_PERMISSION_DENIED);
        }
        if (!Double.isFinite(eyeX) || !Double.isFinite(eyeY) || !Double.isFinite(eyeZ)
                || !Double.isFinite(dirX) || !Double.isFinite(dirY) || !Double.isFinite(dirZ)
                || (dirX == 0.0d && dirY == 0.0d && dirZ == 0.0d)) {
            return error(TvInteractionProtocol.ERROR_BAD_REQUEST);
        }

        List<TvPlaybackManager.PlaybackSnapshot> snapshots;
        try {
            snapshots = snapshotsSupplier.get();
        } catch (Throwable e) {
            return error(TvInteractionProtocol.ERROR_NOT_READY);
        }
        if (snapshots == null || snapshots.isEmpty()) {
            return error(TvInteractionProtocol.ERROR_NO_TV);
        }
        String world = safeWorld(view);
        if (world == null) {
            return error(TvInteractionProtocol.ERROR_NO_TV);
        }
        boolean admin = safeHasPermission(view, ADMIN_PERMISSION);

        TvPlaybackManager.PlaybackSnapshot best = null;
        double bestDistance = Double.POSITIVE_INFINITY;
        boolean permissionDeniedHit = false;
        boolean activeBeyondRange = false;
        boolean inactiveHit = false;
        boolean inactiveBeyondRange = false;

        for (TvPlaybackManager.PlaybackSnapshot snap : new ArrayList<>(snapshots)) {
            if (snap == null || snap.world() == null || !snap.world().equals(world)
                    || snap.facing() == null || snap.sizeType() == null || snap.mountType() == null
                    || !TvInteractionProtocol.isValidTvId(snap.tvId())) {
                continue;
            }
            var origin = new TvFurnitureGeometry.BlockPos(snap.x(), snap.y(), snap.z());
            double distance = TvScreenRay.rayHitDistance(origin, snap.facing(), snap.sizeType(),
                    snap.mountType(), eyeX, eyeY, eyeZ, dirX, dirY, dirZ, MAX_RANGE_BLOCKS);
            boolean active = "ACTIVE".equals(snap.state());
            if (active) {
                boolean canView = snap.permissionMode() != null
                        && TvPlaybackPermissions.canView(snap, uuid, admin);
                if (distance >= 0.0d) {
                    if (canView) {
                        if (distance < bestDistance - 1e-9d
                                || (Math.abs(distance - bestDistance) <= 1e-9d && best != null
                                        && snap.tvId().compareTo(best.tvId()) < 0)) {
                            best = snap;
                            bestDistance = distance;
                        }
                    } else {
                        permissionDeniedHit = true;
                    }
                } else if (TvScreenRay.rayHitDistance(origin, snap.facing(), snap.sizeType(),
                        snap.mountType(), eyeX, eyeY, eyeZ, dirX, dirY, dirZ,
                        FAR_RANGE_BLOCKS) >= 0.0d) {
                    activeBeyondRange = true;
                }
            } else if (distance >= 0.0d) {
                inactiveHit = true;
            } else if (TvScreenRay.rayHitDistance(origin, snap.facing(), snap.sizeType(),
                    snap.mountType(), eyeX, eyeY, eyeZ, dirX, dirY, dirZ,
                    FAR_RANGE_BLOCKS) >= 0.0d) {
                inactiveBeyondRange = true;
            }
        }

        if (best != null) {
            return new TvInteractionProtocol.Response(true, best.tvId(), "");
        }
        if (permissionDeniedHit) {
            return error(TvInteractionProtocol.ERROR_PERMISSION_DENIED);
        }
        if (activeBeyondRange) {
            return error(TvInteractionProtocol.ERROR_OUT_OF_RANGE);
        }
        if (inactiveHit || inactiveBeyondRange) {
            return error(TvInteractionProtocol.ERROR_TV_NOT_ACTIVE);
        }
        return error(TvInteractionProtocol.ERROR_NO_TV);
    }

    private boolean isReady() {
        if (readySupplier != null) {
            try {
                if (!readySupplier.getAsBoolean()) {
                    return false;
                }
            } catch (Throwable e) {
                return false;
            }
        }
        if (gate != null) {
            try {
                return gate.canAcceptNewWork(gate.bootInstanceId());
            } catch (Throwable e) {
                return false;
            }
        }
        return true;
    }

    private static TvInteractionProtocol.Response error(String code) {
        return new TvInteractionProtocol.Response(false, "", code);
    }

    private static UUID safeUuid(TvSubscriptionManager.PlayerView view) {
        if (view == null) {
            return null;
        }
        try {
            return view.uuid();
        } catch (Throwable e) {
            return null;
        }
    }

    private static boolean safeOnline(TvSubscriptionManager.PlayerView view) {
        try {
            return view != null && view.online();
        } catch (Throwable e) {
            return false;
        }
    }

    private static boolean safeDead(TvSubscriptionManager.PlayerView view) {
        try {
            return view != null && view.dead();
        } catch (Throwable e) {
            return true;
        }
    }

    private static boolean safeHasPermission(TvSubscriptionManager.PlayerView view, String node) {
        try {
            return view != null && view.hasPermission(node);
        } catch (Throwable e) {
            return false;
        }
    }

    private static String safeWorld(TvSubscriptionManager.PlayerView view) {
        try {
            return view == null ? null : view.worldName();
        } catch (Throwable e) {
            return null;
        }
    }
}
