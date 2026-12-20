package dev.fugu.tv.cmd;

import dev.fugu.tv.FuguTvPlugin;
import dev.fugu.tv.catalog.TvCatalogService;
import dev.fugu.tv.config.DispatchGate;
import dev.fugu.tv.config.LifecycleState;
import dev.fugu.tv.config.RecoveryClassifier;
import dev.fugu.tv.config.TvPluginConfig;
import dev.fugu.tv.core.protocol.TvStateAnchorFrame;
import dev.fugu.tv.core.sync.TvSyncClock;
import dev.fugu.tv.furniture.TvFurnitureManager;
import dev.fugu.tv.net.TvSubscriptionManager;
import dev.fugu.tv.playback.ActorMutationLease;
import dev.fugu.tv.playback.TvActorSessionRegistry;
import dev.fugu.tv.playback.TvPlaybackManager;
import dev.fugu.tv.playback.TvPlaybackPermissions;
import dev.fugu.tv.purchase.TvVerifyExtension;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.function.Consumer;
import org.bukkit.command.Command;
import org.bukkit.command.CommandExecutor;
import org.bukkit.command.CommandSender;
import org.bukkit.command.ConsoleCommandSender;
import org.bukkit.command.RemoteConsoleCommandSender;
import org.bukkit.entity.Player;

/**
 * {@code /tv} command surface with the three-layer permission priority
 * (design section 6.1):
 *
 * <ol>
 *   <li>Layer 1 (highest): console/RCON-only commands — every player is
 *       refused, including OP and {@code fugu.tv.admin} holders.</li>
 *   <li>Layer 2: normal administration via Paper-standard
 *       {@code fugu.tv.admin} (four-quadrant OP x permission semantics are
 *       inherited from {@code hasPermission}).</li>
 *   <li>Layer 3: verify-JAR-only self-service, delegated through
 *       {@link TvVerifyDelegate}; absent in the general JAR (immediate
 *       no-charge refusal).</li>
 * </ol>
 *
 * <p>Player playback/queue commands target the nearest ACTIVE TV within
 * 12 m unless a tvId argument is given (mode/queue subcommands accept an
 * optional leading tvId). Mutations run through the lease pipeline in
 * {@link TvPlaybackManager}; the main thread never waits for the DB.</p>
 */
public final class TvCommand implements CommandExecutor {

    /** FuguCore reward/side-effect config keys surfaced by admin status (design 6.1). */
    public static final List<String> CORE_RUNTIME_FLAG_KEYS = List.of(
            "login-reward-enabled", "online-bonus-enabled", "server-day-enabled",
            "achievement-rewards-enabled", "daily-challenge-enabled", "phase-a-auto-verify",
            "unified-resource-pack.enabled", "companion-hud-enabled");

    /** Bukkit-free command sender (console or player) used by every layer check. */
    public interface TvSender {
        boolean isConsole();
        UUID uuid();
        String name();
        boolean isOp();
        boolean hasPermission(String node);
        boolean online();
        boolean dead();
        String worldName();
        double x();
        double y();
        double z();
        void sendMessage(String message);
        default Set<String> listeningChannels() { return Set.of(); }
        default Player bukkitPlayer() { return null; }
    }

    /** Wiring surface supplied by the plugin follow-up (see {@link #fromPlugin}). */
    public interface Context {
        boolean readyNormal();
        boolean readOnlyDb();
        boolean prepareShutdown(long timeoutMs);
        FuguTvPlugin.AdminStatusSnapshot adminStatusSnapshot();
        TvPlaybackManager playbackManager();
        TvSubscriptionManager subscriptionManager();
        TvActorSessionRegistry actorRegistry();
        TvCatalogService catalogService();
        TvFurnitureManager furnitureManager();
        Optional<TvVerifyExtension> verifyExtension();
        Map<String, String> coreRuntimeFlags();
        default boolean reloadConfig() { return false; }
        default Consumer<Runnable> mainExecutor() { return Runnable::run; }
        default String bootInstanceId() { return ""; }
        /** DRAINING gate: false while lifecycle != RUNNING or mutations are paused. */
        default boolean mutationsAccepting() { return true; }
        /** Cached U_old/I_classified/T_clean counts (empty = UNAVAILABLE in status output). */
        default List<RecoveryClassifier.TableCounts> classificationCounts() { return List.of(); }
        /** Nearby radius (blocks) from TvPluginConfig; builder default until wired. */
        default double nearbyRadiusBlocks() {
            return TvPluginConfig.builder().build().nearbyRadiusBlocks();
        }
        /** Max control radius (blocks) from TvPluginConfig; builder default until wired. */
        default double maxControlRadiusBlocks() {
            return TvPluginConfig.builder().build().interactionMaxControlRadiusBlocks();
        }
    }

    private final Context context;
    private volatile TvVerifyDelegate verifyDelegate;

    public TvCommand(Context context) {
        this(context, null);
    }

    public TvCommand(Context context, TvVerifyDelegate verifyDelegate) {
        this.context = context;
        this.verifyDelegate = verifyDelegate;
    }

    public void setVerifyDelegate(TvVerifyDelegate delegate) {
        this.verifyDelegate = delegate;
    }

    /**
     * Builds a command bound to the live plugin. Playback/subscription/catalog
     * components are created by the follow-up wiring in {@code FuguTvPlugin}
     * and passed in; this factory only adapts existing plugin getters.
     */
    public static TvCommand fromPlugin(FuguTvPlugin plugin, TvPlaybackManager playback,
            TvSubscriptionManager subscriptions, TvActorSessionRegistry registry,
            TvCatalogService catalog) {
        Context ctx = new Context() {
            @Override public boolean readyNormal() {
                return plugin.startupRecoveryPhase() == dev.fugu.tv.config.StartupRecoveryPhase.READY_NORMAL;
            }
            @Override public boolean readOnlyDb() {
                return plugin.database() != null && plugin.database().isReadOnly();
            }
            @Override public boolean prepareShutdown(long timeoutMs) {
                return plugin.prepareShutdown(timeoutMs);
            }
            @Override public FuguTvPlugin.AdminStatusSnapshot adminStatusSnapshot() {
                return plugin.adminStatusSnapshot();
            }
            @Override public TvPlaybackManager playbackManager() { return playback; }
            @Override public TvSubscriptionManager subscriptionManager() { return subscriptions; }
            @Override public TvActorSessionRegistry actorRegistry() { return registry; }
            @Override public TvCatalogService catalogService() { return catalog; }
            @Override public TvFurnitureManager furnitureManager() { return plugin.furnitureManager(); }
            @Override public Optional<TvVerifyExtension> verifyExtension() { return plugin.verifyExtension(); }
            @Override public Map<String, String> coreRuntimeFlags() { return readCoreRuntimeFlags(); }
            @Override public Consumer<Runnable> mainExecutor() {
                return task -> {
                    try {
                        if (org.bukkit.Bukkit.isPrimaryThread()) {
                            task.run();
                        } else {
                            org.bukkit.Bukkit.getScheduler().runTask(plugin, task);
                        }
                    } catch (Throwable e) {
                        task.run();
                    }
                };
            }
            @Override public String bootInstanceId() { return plugin.bootInstanceId(); }
            @Override public boolean mutationsAccepting() {
                DispatchGate gate = plugin.dispatchGate();
                return gate != null && gate.lifecycleState() == LifecycleState.RUNNING
                        && !gate.mutationsPaused();
            }
            @Override public List<RecoveryClassifier.TableCounts> classificationCounts() {
                return plugin.cachedClassificationCounts();
            }
            @Override public double nearbyRadiusBlocks() {
                TvPluginConfig cfg = plugin.pluginConfig();
                return cfg != null ? cfg.nearbyRadiusBlocks()
                        : TvPluginConfig.builder().build().nearbyRadiusBlocks();
            }
            @Override public double maxControlRadiusBlocks() {
                TvPluginConfig cfg = plugin.pluginConfig();
                return cfg != null ? cfg.interactionMaxControlRadiusBlocks()
                        : TvPluginConfig.builder().build().interactionMaxControlRadiusBlocks();
            }
        };
        return new TvCommand(ctx);
    }

    /**
     * Reads the eight FuguCore reward/side-effect flags plus currency identity
     * from the live FuguCore plugin config (Bukkit API only; the FuguCore
     * implementation type is never referenced). Missing plugin/key is
     * {@code UNAVAILABLE}, never a synthesized {@code false}.
     */
    public static Map<String, String> readCoreRuntimeFlags() {
        Map<String, String> out = new LinkedHashMap<>();
        Object corePlugin = null;
        try {
            corePlugin = org.bukkit.Bukkit.getPluginManager().getPlugin("FuguCore");
        } catch (Throwable ignored) {
            corePlugin = null;
        }
        org.bukkit.configuration.ConfigurationSection cfg = null;
        if (corePlugin instanceof org.bukkit.plugin.Plugin p) {
            try {
                cfg = p.getConfig();
            } catch (Throwable ignored) {
                cfg = null;
            }
        }
        for (String key : CORE_RUNTIME_FLAG_KEYS) {
            out.put(key, cfg != null && cfg.contains(key) ? String.valueOf(cfg.getBoolean(key)) : "UNAVAILABLE");
        }
        out.put("currency-id", cfg != null && cfg.contains("currency-id")
                ? cfg.getString("currency-id", "UNAVAILABLE") : "UNAVAILABLE");
        out.put("currency-scale", cfg != null && cfg.contains("currency-scale")
                ? String.valueOf(cfg.getInt("currency-scale")) : "UNAVAILABLE");
        return out;
    }

    // ---------------- Bukkit entry ----------------

    @Override
    public boolean onCommand(CommandSender sender, Command command, String label, String[] args) {
        return handle(new BukkitSender(sender), args);
    }

    static final class BukkitSender implements TvSender {
        private final CommandSender sender;
        private final Player player;

        BukkitSender(CommandSender sender) {
            this.sender = sender;
            this.player = sender instanceof Player p ? p : null;
        }

        /**
         * Strict console identity: only the server console or an RCON remote
         * console count as layer-1 console senders. Command blocks and every
         * other non-player sender are refused (never consoled by elimination).
         */
        @Override public boolean isConsole() {
            return sender instanceof ConsoleCommandSender
                    || sender instanceof RemoteConsoleCommandSender;
        }
        @Override public UUID uuid() { return player == null ? null : player.getUniqueId(); }
        @Override public String name() { return sender.getName(); }
        @Override public boolean isOp() { return sender.isOp(); }
        @Override public boolean hasPermission(String node) { return sender.hasPermission(node); }
        @Override public boolean online() { return player != null && player.isOnline(); }
        @Override public boolean dead() { return player != null && player.isDead(); }
        @Override public String worldName() {
            return player == null || player.getWorld() == null ? null : player.getWorld().getName();
        }
        @Override public double x() { return player == null ? 0 : player.getLocation().getX(); }
        @Override public double y() { return player == null ? 0 : player.getLocation().getY(); }
        @Override public double z() { return player == null ? 0 : player.getLocation().getZ(); }
        @Override public void sendMessage(String message) { sender.sendMessage(message); }
        @Override public Set<String> listeningChannels() {
            return player == null ? Set.of() : player.getListeningPluginChannels();
        }
        @Override public Player bukkitPlayer() { return player; }
    }

    /** Bukkit-free core entry (unit tests drive this directly). */
    public boolean handle(TvSender sender, String[] args) {
        if (sender == null) {
            return false;
        }
        String[] a = args == null ? new String[0] : args;
        if (a.length == 0 || "help".equalsIgnoreCase(a[0])) {
            sendHelp(sender);
            return true;
        }
        String sub = a[0].toLowerCase(java.util.Locale.ROOT);
        return switch (sub) {
            case "verify" -> handleVerify(sender, tail(a));
            case "admin" -> handleAdmin(sender, tail(a));
            case "watch" -> handleWatch(sender, tail(a));
            case "unwatch" -> handleUnwatch(sender);
            case "list" -> handleList(sender);
            case "info" -> handleInfo(sender, tail(a));
            case "play" -> handlePlay(sender, tail(a));
            case "pause" -> handlePlayback(sender, TvPlaybackManager.Operation.PAUSE, tail(a));
            case "resume" -> handlePlayback(sender, TvPlaybackManager.Operation.RESUME_ONLY, tail(a));
            case "stop" -> handlePlayback(sender, TvPlaybackManager.Operation.STOP, tail(a));
            case "seek" -> handleSeek(sender, tail(a));
            case "skip" -> handlePlayback(sender, TvPlaybackManager.Operation.NEXT, tail(a));
            case "rate" -> handleRate(sender, tail(a));
            case "mode" -> handleMode(sender, tail(a));
            case "queue" -> handleQueueCommand(sender, tail(a));
            case "pickup" -> handlePickup(sender, tail(a));
            default -> {
                sender.sendMessage("tv: unknown or unavailable command");
                yield true;
            }
        };
    }

    private static String[] tail(String[] a) {
        String[] out = new String[Math.max(0, a.length - 1)];
        System.arraycopy(a, 1, out, 0, out.length);
        return out;
    }

    // ---------------- layer routing ----------------

    private boolean handleVerify(TvSender sender, String[] args) {
        TvVerifyDelegate delegate = verifyDelegate;
        if (delegate == null) {
            // General JAR (or unwired verify): immediate refusal, zero charge, zero DB writes.
            sender.sendMessage("tv verify: unavailable in this JAR");
            return true;
        }
        return delegate.handle(sender, args);
    }

    private boolean handleAdmin(TvSender sender, String[] args) {
        if (args.length == 0) {
            sender.sendMessage("tv admin: unknown or unavailable command");
            return true;
        }
        String sub = args[0].toLowerCase(java.util.Locale.ROOT);
        // Layer 1 (highest priority): console/RCON only. Every player is refused,
        // including OP and fugu.tv.admin holders.
        if ("prepare-shutdown".equals(sub)) {
            if (!sender.isConsole()) {
                sender.sendMessage("tv admin prepare-shutdown: console-only command");
                return true;
            }
            long timeoutMs = 15_000L;
            if (args.length > 1) {
                try {
                    timeoutMs = Long.parseLong(args[1]);
                } catch (NumberFormatException e) {
                    sender.sendMessage("tv admin prepare-shutdown: invalid timeout");
                    return true;
                }
            }
            timeoutMs = Math.max(1L, Math.min(timeoutMs, 30_000L));
            boolean accepted = context.prepareShutdown(timeoutMs);
            sender.sendMessage("tv admin prepare-shutdown: " + (accepted ? "accepted" : "rejected"));
            return true;
        }
        // Layer 2: normal administration (console or fugu.tv.admin).
        if (!canAdmin(sender)) {
            sender.sendMessage("tv admin: permission denied");
            return true;
        }
        return switch (sub) {
            case "status" -> {
                sendAdminStatus(sender);
                yield true;
            }
            case "reload" -> {
                boolean ok = context.reloadConfig();
                sender.sendMessage("tv admin reload: " + (ok ? "done" : "unavailable"));
                yield true;
            }
            case "remove" -> handleAdminRemove(sender, tail(args));
            default -> {
                sender.sendMessage("tv admin: unknown or unavailable command");
                yield true;
            }
        };
    }

    static boolean canAdmin(TvSender sender) {
        return sender.isConsole() || sender.hasPermission("fugu.tv.admin");
    }

    private void sendAdminStatus(TvSender sender) {
        var snap = context.adminStatusSnapshot();
        if (snap == null) {
            sender.sendMessage("tv admin status: unavailable");
            return;
        }
        sender.sendMessage("tv admin status:"
                + " bootInstanceId=" + nullToEmpty(snap.bootInstanceId())
                + " launchNonce=" + nullToEmpty(snap.launchNonce())
                + " releaseChannel=" + nullToEmpty(snap.releaseChannel())
                + " verifyHarnessCompiled=" + snap.verifyHarnessCompiled()
                + " dbMode=" + nullToEmpty(snap.dbMode())
                + " startupRecoveryPhase=" + snap.startupRecoveryPhase()
                + " shutdownPhase=" + snap.shutdownPhase()
                + " shutdownWinner=" + snap.shutdownWinner()
                + " unresolvedCoreCallsRemaining=" + snap.unresolvedCoreCallsRemaining()
                + " trackedActiveOpsRemaining=" + snap.trackedActiveOpsRemaining());
        sender.sendMessage("tv admin status features=" + snap.effectiveFeatures());
        sender.sendMessage("tv admin status persistedCasReservations=" + snap.persistedCasReservations()
                + " bootApiInvocations=" + snap.bootApiInvocations());
        var counts = context.classificationCounts();
        if (counts == null || counts.isEmpty()) {
            sender.sendMessage("tv admin status classificationCounts=UNAVAILABLE");
        } else {
            for (var c : counts) {
                sender.sendMessage("tv admin status classification table=" + c.table()
                        + " uOld=" + c.uOld() + " iClassified=" + c.iClassified()
                        + " tClean=" + c.tClean());
            }
        }
        Map<String, String> flags = context.coreRuntimeFlags();
        for (String key : CORE_RUNTIME_FLAG_KEYS) {
            sender.sendMessage("tv admin status coreRuntimeConfigFlags." + key + "="
                    + (flags == null ? "UNAVAILABLE" : flags.getOrDefault(key, "UNAVAILABLE")));
        }
        sender.sendMessage("tv admin status coreRuntimeConfigFlags.currency-id="
                + (flags == null ? "UNAVAILABLE" : flags.getOrDefault("currency-id", "UNAVAILABLE"))
                + " currency-scale="
                + (flags == null ? "UNAVAILABLE" : flags.getOrDefault("currency-scale", "UNAVAILABLE")));
        if (snap.frozen() != null) {
            sender.sendMessage("tv admin status frozen winner=" + snap.frozen().winner()
                    + " receiptAPath=" + nullToEmpty(snap.frozen().receiptAPath())
                    + " receiptASha256=" + nullToEmpty(snap.frozen().receiptASha256())
                    + " failureReason=" + nullToEmpty(snap.frozen().drainFailureReason()));
        }
    }

    private boolean handleAdminRemove(TvSender sender, String[] args) {
        for (String a : args) {
            if ("--no-return".equals(a)) {
                // Physically sealed in Wave 2A: immediate refusal before any DB access.
                sender.sendMessage("tv admin remove: --no-return is sealed in Wave 2A");
                return true;
            }
        }
        if (args.length == 0) {
            sender.sendMessage("tv admin remove: tvId required");
            return true;
        }
        String tvId = args[0];
        if (sender.isConsole()) {
            // Layer 2 from the console: ADMIN_REMOVE_RETURN with a CONSOLE actor
            // (--no-return was already sealed above, before any access).
            var fm = context.furnitureManager();
            if (fm == null) {
                sender.sendMessage("tv admin remove: unavailable");
                return true;
            }
            boolean ok = fm.tryAdminRemoveByConsole(tvId, false);
            sender.sendMessage("tv admin remove: " + (ok ? "accepted" : "rejected"));
            return true;
        }
        var fm = context.furnitureManager();
        Player player = sender.bukkitPlayer();
        if (fm == null || player == null) {
            sender.sendMessage("tv admin remove: unavailable");
            return true;
        }
        boolean ok = fm.tryPickup(player, tvId, true);
        sender.sendMessage("tv admin remove: " + (ok ? "accepted" : "rejected"));
        return true;
    }

    // ---------------- watch / list / info ----------------

    private boolean handleWatch(TvSender sender, String[] args) {
        if (sender.isConsole()) {
            sender.sendMessage("tv watch: player-only command");
            return true;
        }
        // Non-player senders (command blocks etc.) and offline senders are
        // refused before any subscription lookup (uuid==null must never reach it).
        if (sender.uuid() == null || !sender.online()) {
            sender.sendMessage("tv watch: unavailable");
            return true;
        }
        if (!sender.hasPermission("fugu.tv.use") || args.length == 0) {
            sender.sendMessage("tv watch: unavailable");
            return true;
        }
        String tvId = args[0];
        var subs = context.subscriptionManager();
        if (subs == null) {
            sender.sendMessage("tv watch: unavailable");
            return true;
        }
        var view = playerViewOf(sender);
        boolean capable = subs.isV2Capable(view);
        boolean registered = capable
                ? subs.registerPendingCommandWatch(view, tvId)
                : subs.registerCommandWatch(view, tvId);
        if (!registered) {
            sender.sendMessage("tv watch: unavailable");
            return true;
        }
        // 12m move-invalidation wiring: register the furniture watch target for
        // this command viewing session (pending MOD sessions included).
        Optional<TvPlaybackManager.PlaybackSnapshot> watchSnapshot = context.playbackManager() == null
                ? Optional.empty() : context.playbackManager().loadSnapshot(tvId);
        var fm = context.furnitureManager();
        if (fm != null && sender.uuid() != null) {
            watchSnapshot.ifPresent(snap -> {
                try {
                    var anchor = TvPlaybackManager.anchorOf(snap);
                    fm.registerWatchTarget(sender.uuid(), new TvFurnitureManager.WatchTarget(
                            tvId, UUID.fromString(snap.worldUuid()),
                            anchor.x(), anchor.y(), anchor.z()));
                } catch (RuntimeException ignored) {
                    // malformed snapshot data: watch session stands, target skipped
                }
            });
        }
        if (capable) {
            sender.sendMessage("tv watch: pending - confirm with the companion subscribe");
        } else {
            sender.sendMessage("tv watch: command viewing session started (read-only)");
            watchSnapshot.ifPresent(snap ->
                    sender.sendMessage(TvSubscriptionManager.chatSummary(snap)));
        }
        return true;
    }

    private boolean handleUnwatch(TvSender sender) {
        if (sender.isConsole()) {
            sender.sendMessage("tv unwatch: player-only command");
            return true;
        }
        var subs = context.subscriptionManager();
        if (subs != null) {
            subs.clearCommandWatch(sender.uuid());
        }
        var fm = context.furnitureManager();
        if (fm != null && sender.uuid() != null) {
            fm.clearWatchTarget(sender.uuid());
        }
        sender.sendMessage("tv unwatch: done");
        return true;
    }

    private boolean handleList(TvSender sender) {
        if (!sender.isConsole() && !sender.hasPermission("fugu.tv.use")) {
            sender.sendMessage("tv list: permission denied");
            return true;
        }
        var playback = context.playbackManager();
        if (playback == null) {
            sender.sendMessage("tv list: unavailable");
            return true;
        }
        List<String> lines = new ArrayList<>();
        for (var snap : playback.listActiveSnapshots()) {
            if (!sender.isConsole() && !TvPlaybackPermissions.canView(snap, sender.uuid(), isAdmin(sender))) {
                continue;
            }
            lines.add("tv=" + snap.tvId() + " state=" + snap.playState() + " mode=" + snap.permissionMode());
        }
        if (lines.isEmpty()) {
            sender.sendMessage("tv list: none");
        } else {
            for (String line : lines) {
                sender.sendMessage("tv list: " + line);
            }
        }
        return true;
    }

    private boolean handleInfo(TvSender sender, String[] args) {
        if (!sender.isConsole() && !sender.hasPermission("fugu.tv.use")) {
            sender.sendMessage("tv info: permission denied");
            return true;
        }
        var playback = context.playbackManager();
        if (playback == null) {
            sender.sendMessage("tv info: unavailable");
            return true;
        }
        Optional<TvPlaybackManager.PlaybackSnapshot> target;
        if (args.length > 0) {
            target = playback.loadSnapshot(args[0]);
        } else {
            target = sender.isConsole() ? Optional.empty() : nearestTv(sender, nearbyRadiusSq());
        }
        if (target.isEmpty()
                || (!sender.isConsole() && !TvPlaybackPermissions.canView(target.get(), sender.uuid(), isAdmin(sender)))) {
            sender.sendMessage("tv info: unavailable");
            return true;
        }
        var snap = target.get();
        sender.sendMessage(TvSubscriptionManager.chatSummary(snap)
                + " permissionMode=" + snap.permissionMode() + " owner=" + snap.ownerName()
                + " queueLength=" + playback.queueLength(snap.tvId()));
        return true;
    }

    // ---------------- playback / queue player commands ----------------

    private boolean handlePlay(TvSender sender, String[] args) {
        if (args.length == 0) {
            return handlePlayback(sender, TvPlaybackManager.Operation.PLAY_OR_RESUME, args);
        }
        // Explicit media is command-only (FTC1 PLAY carries no media selection).
        // Classify before prepareMutation so a rejected source (e.g. an
        // invalid pasted URL) never triggers TV discovery or a lease.
        var classification = context.catalogService().classifyCommandSource(args[0], "");
        if (!classification.accepted()) {
            sender.sendMessage("tv play: rejected " + classification.rejection());
            return true;
        }
        var prepared = prepareMutation(sender, args.length > 1 ? args[1] : null);
        if (prepared == null) {
            return true;
        }
        submitPlayback(sender, prepared, TvPlaybackManager.Operation.PLAY_EXPLICIT, classification.view(), 0L, 1.0d, 0L);
        return true;
    }

    private boolean handlePlayback(TvSender sender, TvPlaybackManager.Operation op, String[] args) {
        var prepared = prepareMutation(sender, args.length > 0 ? args[0] : null);
        if (prepared == null) {
            return true;
        }
        submitPlayback(sender, prepared, op, null, 0L, 1.0d, 0L);
        return true;
    }

    private boolean handleSeek(TvSender sender, String[] args) {
        if (args.length == 0) {
            sender.sendMessage("tv seek: targetMs required");
            return true;
        }
        long target;
        try {
            target = Long.parseLong(args[0]);
        } catch (NumberFormatException e) {
            sender.sendMessage("tv seek: invalid targetMs");
            return true;
        }
        if (target < 0) {
            sender.sendMessage("tv seek: invalid targetMs");
            return true;
        }
        var prepared = prepareMutation(sender, args.length > 1 ? args[1] : null);
        if (prepared == null) {
            return true;
        }
        long seekSeq = nextSeekSeq(prepared.snapshot());
        submitPlayback(sender, prepared, TvPlaybackManager.Operation.SEEK, null, target, 1.0d, seekSeq);
        return true;
    }

    private boolean handleRate(TvSender sender, String[] args) {
        if (args.length == 0) {
            sender.sendMessage("tv rate: rate required");
            return true;
        }
        double rate;
        try {
            rate = Double.parseDouble(args[0]);
        } catch (NumberFormatException e) {
            sender.sendMessage("tv rate: invalid rate");
            return true;
        }
        var prepared = prepareMutation(sender, args.length > 1 ? args[1] : null);
        if (prepared == null) {
            return true;
        }
        submitPlayback(sender, prepared, TvPlaybackManager.Operation.SET_RATE, null, 0L, rate,
                prepared.snapshot().explicitSeekSeq());
        return true;
    }

    private boolean handleMode(TvSender sender, String[] args) {
        if (args.length == 0) {
            sender.sendMessage("tv mode: mode required");
            return true;
        }
        String tvIdArg = null;
        String modeRaw;
        if (args.length >= 2) {
            tvIdArg = args[0];
            modeRaw = args[1];
        } else {
            modeRaw = args[0];
        }
        var mode = TvPlaybackPermissions.parseMode(modeRaw);
        if (mode == null) {
            sender.sendMessage("tv mode: invalid mode");
            return true;
        }
        if (sender.isConsole()) {
            // Console mode changes need no lease, but still need READY_NORMAL + DB CAS.
            if (!context.readyNormal() || context.readOnlyDb()) {
                sender.sendMessage("tv mode: rejected not-ready");
                return true;
            }
            if (!context.mutationsAccepting()) {
                sender.sendMessage("tv mode: rejected draining");
                return true;
            }
            if (tvIdArg == null) {
                sender.sendMessage("tv mode: tvId required for console");
                return true;
            }
            var playback = context.playbackManager();
            var snap = playback.loadSnapshot(tvIdArg).orElse(null);
            if (snap == null || !"ACTIVE".equals(snap.state())) {
                sender.sendMessage("tv mode: unavailable");
                return true;
            }
            String consoleTvId = tvIdArg;
            playback.setPermissionMode(null, consoleTvId, mode, null, true,
                    TvPlaybackManager.ExpectedVersions.of(snap.timelineGeneration(), snap.stateRevision(), null),
                    System.currentTimeMillis())
                    .whenComplete((outcome, err) -> context.mainExecutor().accept(() -> {
                        // Same order as submitPlayback: broadcast on commit first,
                        // then suppress the individual success reply when flagged.
                        if (outcome != null && outcome.committed()) {
                            broadcastIfPresent(consoleTvId);
                        }
                        if (outcome != null && outcome.committed() && outcome.suppressIndividualSuccess()) {
                            return;
                        }
                        sender.sendMessage("tv mode: " + mutationResultText(outcome, err));
                    }));
            return true;
        }
        var prepared = prepareMutation(sender, tvIdArg);
        if (prepared == null) {
            return true;
        }
        if (!TvPlaybackPermissions.canSetPermissionMode(prepared.snapshot(), sender.uuid(), isAdmin(sender))) {
            sender.sendMessage("tv mode: rejected PERMISSION_DENIED");
            return true;
        }
        var playback = context.playbackManager();
        var snap = prepared.snapshot();
        playback.setPermissionMode(prepared.lease(), snap.tvId(), mode, sender.uuid(), isAdmin(sender),
                TvPlaybackManager.ExpectedVersions.of(snap.timelineGeneration(), snap.stateRevision(), null),
                System.currentTimeMillis())
                .whenComplete((outcome, err) -> context.mainExecutor().accept(() -> {
                    if (outcome != null && outcome.committed()) {
                        broadcastIfPresent(snap.tvId());
                    }
                    if (!callbackAuthorized(sender, prepared.lease())) {
                        return;
                    }
                    if (outcome != null && outcome.committed() && outcome.suppressIndividualSuccess()) {
                        return;
                    }
                    sender.sendMessage("tv mode: " + mutationResultText(outcome, err));
                }));
        return true;
    }

    private boolean handleQueueCommand(TvSender sender, String[] args) {
        if (args.length == 0) {
            sender.sendMessage("tv queue: unknown or unavailable command");
            return true;
        }
        String sub = args[0].toLowerCase(java.util.Locale.ROOT);
        String[] rest = tail(args);
        return switch (sub) {
            case "list" -> handleQueueList(sender, rest);
            case "add" -> handleQueueAdd(sender, rest);
            case "remove" -> handleQueueRemove(sender, rest);
            case "clear" -> handleQueueClear(sender, rest);
            default -> {
                sender.sendMessage("tv queue: unknown or unavailable command");
                yield true;
            }
        };
    }

    private boolean handleQueueList(TvSender sender, String[] args) {
        if (!sender.isConsole() && !sender.hasPermission("fugu.tv.use")) {
            sender.sendMessage("tv queue list: permission denied");
            return true;
        }
        var playback = context.playbackManager();
        if (playback == null) {
            sender.sendMessage("tv queue list: unavailable");
            return true;
        }
        Optional<TvPlaybackManager.PlaybackSnapshot> target = args.length > 0
                ? playback.loadSnapshot(args[0])
                : (sender.isConsole() ? Optional.empty() : nearestTv(sender, nearbyRadiusSq()));
        if (target.isEmpty()
                || (!sender.isConsole() && !TvPlaybackPermissions.canView(target.get(), sender.uuid(), isAdmin(sender)))) {
            sender.sendMessage("tv queue list: unavailable");
            return true;
        }
        var queue = playback.loadQueue(target.get().tvId());
        if (queue.isEmpty()) {
            sender.sendMessage("tv queue list: empty");
        } else {
            for (int i = 0; i < queue.size(); i++) {
                var item = queue.get(i);
                sender.sendMessage("tv queue list: " + i + " " + item.view().normalizedId()
                        + " (" + item.view().durationSec() + "s)");
            }
        }
        return true;
    }

    private boolean handleQueueAdd(TvSender sender, String[] rest) {
        if (rest.length == 0) {
            sender.sendMessage("tv queue add: source required");
            return true;
        }
        var classification = context.catalogService().classifyCommandSource(rest[0], "");
        if (!classification.accepted()) {
            sender.sendMessage("tv queue add: rejected " + classification.rejection());
            return true;
        }
        var prepared = prepareMutation(sender, rest.length > 1 ? rest[1] : null);
        if (prepared == null) {
            return true;
        }
        if (!TvPlaybackPermissions.canEnqueue(prepared.snapshot(), sender.uuid(), isAdmin(sender))) {
            sender.sendMessage("tv queue add: rejected PERMISSION_DENIED");
            return true;
        }
        context.playbackManager().enqueue(prepared.lease(), prepared.snapshot().tvId(), classification.view(),
                sender.uuid(), isAdmin(sender), TvPlaybackManager.ExpectedVersions.current(), System.currentTimeMillis())
                .whenComplete((outcome, err) -> context.mainExecutor().accept(() -> {
                    if (outcome != null && outcome.committed()) {
                        broadcastIfPresent(prepared.snapshot().tvId());
                    }
                    if (!callbackAuthorized(sender, prepared.lease())) {
                        return;
                    }
                    if (outcome != null && outcome.committed() && outcome.suppressIndividualSuccess()) {
                        return;
                    }
                    sender.sendMessage("tv queue add: " + mutationResultText(outcome, err));
                }));
        return true;
    }

    private boolean handleQueueRemove(TvSender sender, String[] rest) {
        if (rest.length == 0) {
            sender.sendMessage("tv queue remove: index required");
            return true;
        }
        int index;
        try {
            index = Integer.parseInt(rest[0]);
        } catch (NumberFormatException e) {
            sender.sendMessage("tv queue remove: invalid index");
            return true;
        }
        var prepared = prepareMutation(sender, rest.length > 1 ? rest[1] : null);
        if (prepared == null) {
            return true;
        }
        context.playbackManager().removeAt(prepared.lease(), prepared.snapshot().tvId(), index,
                sender.uuid(), isAdmin(sender), TvPlaybackManager.ExpectedVersions.current(), System.currentTimeMillis())
                .whenComplete((outcome, err) -> context.mainExecutor().accept(() -> {
                    if (outcome != null && outcome.committed()) {
                        broadcastIfPresent(prepared.snapshot().tvId());
                    }
                    if (!callbackAuthorized(sender, prepared.lease())) {
                        return;
                    }
                    if (outcome != null && outcome.committed() && outcome.suppressIndividualSuccess()) {
                        return;
                    }
                    sender.sendMessage("tv queue remove: " + mutationResultText(outcome, err));
                }));
        return true;
    }

    private boolean handleQueueClear(TvSender sender, String[] rest) {
        var prepared = prepareMutation(sender, rest.length > 0 ? rest[0] : null);
        if (prepared == null) {
            return true;
        }
        context.playbackManager().clearQueue(prepared.lease(), prepared.snapshot().tvId(),
                sender.uuid(), isAdmin(sender), TvPlaybackManager.ExpectedVersions.current(), System.currentTimeMillis())
                .whenComplete((outcome, err) -> context.mainExecutor().accept(() -> {
                    if (outcome != null && outcome.committed()) {
                        broadcastIfPresent(prepared.snapshot().tvId());
                    }
                    if (!callbackAuthorized(sender, prepared.lease())) {
                        return;
                    }
                    if (outcome != null && outcome.committed() && outcome.suppressIndividualSuccess()) {
                        return;
                    }
                    sender.sendMessage("tv queue clear: " + mutationResultText(outcome, err));
                }));
        return true;
    }

    private boolean handlePickup(TvSender sender, String[] args) {
        if (sender.isConsole()) {
            sender.sendMessage("tv pickup: player-only command");
            return true;
        }
        // Non-player senders (command blocks etc.) and offline senders are
        // refused before any subscription lookup (uuid==null must never reach it).
        if (sender.uuid() == null || !sender.online()) {
            sender.sendMessage("tv pickup: unavailable");
            return true;
        }
        var subs = context.subscriptionManager();
        if (subs != null && subs.isWatchAlong(sender.uuid())) {
            sender.sendMessage("tv pickup: rejected REMOTE_WATCH_ALONG_READ_ONLY");
            return true;
        }
        String tvId = args.length > 0 ? args[0] : null;
        if (tvId == null) {
            var nearest = nearestTv(sender, controlRadiusSq());
            if (nearest.isEmpty()) {
                sender.sendMessage("tv pickup: unavailable");
                return true;
            }
            tvId = nearest.get().tvId();
        }
        var fm = context.furnitureManager();
        Player player = sender.bukkitPlayer();
        if (fm == null || player == null) {
            sender.sendMessage("tv pickup: unavailable");
            return true;
        }
        boolean ok = fm.tryPickup(player, tvId, false);
        sender.sendMessage("tv pickup: " + (ok ? "accepted" : "rejected"));
        return true;
    }

    // ---------------- mutation pipeline helpers ----------------

    private record Prepared(ActorMutationLease lease, TvPlaybackManager.PlaybackSnapshot snapshot) {}

    /**
     * Main-thread entry pipeline for player mutations: ready/read-only, online,
     * not remote-watching, target ACTIVE, same world within 12 m, use
     * permission. Returns null after sending the rejection message.
     */
    private Prepared prepareMutation(TvSender sender, String tvIdArg) {
        if (sender.isConsole()) {
            sender.sendMessage("tv: player-only command");
            return null;
        }
        if (!sender.hasPermission("fugu.tv.use")) {
            sender.sendMessage("tv: permission denied");
            return null;
        }
        if (!context.readyNormal() || context.readOnlyDb()) {
            sender.sendMessage("tv: rejected not-ready");
            return null;
        }
        if (!context.mutationsAccepting()) {
            sender.sendMessage("tv: rejected draining");
            return null;
        }
        if (!sender.online() || sender.dead()) {
            sender.sendMessage("tv: rejected");
            return null;
        }
        var subs = context.subscriptionManager();
        if (subs != null && subs.isWatchAlong(sender.uuid())) {
            sender.sendMessage("tv: rejected REMOTE_WATCH_ALONG_READ_ONLY");
            return null;
        }
        var playback = context.playbackManager();
        if (playback == null) {
            sender.sendMessage("tv: unavailable");
            return null;
        }
        Optional<TvPlaybackManager.PlaybackSnapshot> target = tvIdArg != null && !tvIdArg.isBlank()
                ? playback.loadSnapshot(tvIdArg)
                : nearestTv(sender, controlRadiusSq());
        if (target.isEmpty() || !"ACTIVE".equals(target.get().state())) {
            sender.sendMessage("tv: unavailable");
            return null;
        }
        var snap = target.get();
        boolean sameWorld = sender.worldName() != null && sender.worldName().equals(snap.world());
        double distSq = TvPlaybackManager.distanceSquaredToTv(sender.worldName(), sender.x(), sender.y(), sender.z(), snap);
        if (!sameWorld || distSq > controlRadiusSq()) {
            sender.sendMessage("tv: rejected OUT_OF_RANGE");
            return null;
        }
        long subGen = subs == null ? 0L : subs.session(sender.uuid()).map(TvSubscriptionManager.Session::activeSubGen).orElse(0L);
        var anchor = TvPlaybackManager.anchorOf(snap);
        var lease = context.actorRegistry().activateLease(sender.uuid(), snap.tvId(), subGen,
                anchor.world(), anchor.x(), anchor.y(), anchor.z());
        return new Prepared(lease, snap);
    }

    private void submitPlayback(TvSender sender, Prepared prepared, TvPlaybackManager.Operation op,
            dev.fugu.tv.core.protocol.TvSharedMediaView explicitMedia, long targetMs, double rate, long seekSeq) {
        var playback = context.playbackManager();
        var future = op == TvPlaybackManager.Operation.PLAY_EXPLICIT
                ? playback.playExplicit(prepared.lease(), prepared.snapshot().tvId(), sender.uuid(), isAdmin(sender),
                        explicitMedia, TvPlaybackManager.ExpectedVersions.current(), System.currentTimeMillis())
                : playback.playbackCommand(prepared.lease(), prepared.snapshot().tvId(), sender.uuid(), isAdmin(sender),
                        op, targetMs, rate, seekSeq, System.currentTimeMillis());
        future.whenComplete((outcome, err) -> context.mainExecutor().accept(() -> {
            if (outcome != null && outcome.committed()) {
                broadcastIfPresent(prepared.snapshot().tvId());
            }
            // Callback re-match: a lease revoked/replaced after linearization (or
            // a lost connection/permission) suppresses the individual reply —
            // success cases included — while the broadcast above still stands.
            if (!callbackAuthorized(sender, prepared.lease())) {
                return;
            }
            if (outcome != null && outcome.committed() && outcome.suppressIndividualSuccess()) {
                return;
            }
            sender.sendMessage("tv: " + mutationResultText(outcome, err));
        }));
    }

    private void broadcastIfPresent(String tvId) {
        var subs = context.subscriptionManager();
        if (subs != null) {
            subs.broadcastState(tvId);
        }
    }

    private static String mutationResultText(TvPlaybackManager.MutationOutcome outcome, Throwable err) {
        if (err != null || outcome == null) {
            return "rejected COMMIT_UNKNOWN";
        }
        if (outcome.committed()) {
            return "accepted";
        }
        if (outcome.linearization() == TvPlaybackManager.Linearization.COMMIT_UNKNOWN) {
            return "rejected COMMIT_UNKNOWN";
        }
        return "rejected " + (outcome.rejectionCode() == null ? "INVALID_FRAME" : outcome.rejectionCode().name());
    }

    private double nearbyRadiusSq() {
        var defaults = TvPluginConfig.builder().build();
        double blocks = context == null ? defaults.nearbyRadiusBlocks() : context.nearbyRadiusBlocks();
        double sq = blocks * blocks;
        return Double.isFinite(sq) && sq > 0.0d ? sq : defaults.nearbyRadiusBlocks() * defaults.nearbyRadiusBlocks();
    }

    private double controlRadiusSq() {
        var defaults = TvPluginConfig.builder().build();
        double blocks = context == null ? defaults.interactionMaxControlRadiusBlocks()
                : context.maxControlRadiusBlocks();
        double sq = blocks * blocks;
        return Double.isFinite(sq) && sq > 0.0d ? sq
                : defaults.interactionMaxControlRadiusBlocks()
                        * defaults.interactionMaxControlRadiusBlocks();
    }

    /**
     * Callback guard (main thread at completion): the issuing lease must still
     * be the registry-active lease for this connection, its subscription
     * generation must still be the player's current subscription generation,
     * and the player must still hold a current viewing right (canView) on the
     * target TV's latest snapshot, online with fugu.tv.use. Any mismatch
     * suppresses the individual reply (broadcast to other subscribers still
     * happens on commit).
     */
    private boolean callbackAuthorized(TvSender sender, ActorMutationLease lease) {
        if (context == null || sender == null || lease == null || sender.uuid() == null
                || sender.isConsole()) {
            return false;
        }
        if (!sender.online() || sender.dead() || !sender.hasPermission("fugu.tv.use")) {
            return false;
        }
        if (!lease.isActive()) {
            return false;
        }
        var registry = context.actorRegistry();
        if (registry == null) {
            return false;
        }
        var active = registry.activeLease(sender.uuid());
        if (active.isEmpty() || active.get() != lease) {
            return false;
        }
        if (!lease.connectionId.equals(registry.connectionIdOf(sender.uuid()))) {
            return false;
        }
        // Lease generation must equal the current subscription generation.
        var subs = context.subscriptionManager();
        if (subs != null) {
            long currentSubGen = subs.session(sender.uuid())
                    .map(TvSubscriptionManager.Session::activeSubGen).orElse(0L);
            if (currentSubGen != lease.subscriptionGeneration) {
                return false;
            }
        }
        // Fresh viewing-right re-check against the target TV's latest snapshot.
        var playback = context.playbackManager();
        if (playback == null || lease.targetTvId == null) {
            return false;
        }
        var latest = playback.loadSnapshot(lease.targetTvId);
        if (latest.isEmpty()) {
            return false;
        }
        return TvPlaybackPermissions.canView(latest.get(), sender.uuid(), isAdmin(sender));
    }

    private Optional<TvPlaybackManager.PlaybackSnapshot> nearestTv(TvSender sender, double maxDistSq) {
        var playback = context.playbackManager();
        if (playback == null) {
            return Optional.empty();
        }
        TvPlaybackManager.PlaybackSnapshot best = null;
        double bestDist = Double.MAX_VALUE;
        for (var snap : playback.listActiveSnapshots()) {
            double d = TvPlaybackManager.distanceSquaredToTv(sender.worldName(), sender.x(), sender.y(), sender.z(), snap);
            if (d <= maxDistSq && d < bestDist) {
                best = snap;
                bestDist = d;
            }
        }
        return Optional.ofNullable(best);
    }

    private boolean isAdmin(TvSender sender) {
        return sender.hasPermission("fugu.tv.admin");
    }

    private long nextSeekSeq(TvPlaybackManager.PlaybackSnapshot snapshot) {
        // Monotonic per-TV seek sequence derived from the snapshot read on the
        // main thread; the writer transaction re-checks monotonicity against
        // the in-transaction current value.
        return snapshot.explicitSeekSeq() + 1L;
    }

    private TvSubscriptionManager.PlayerView playerViewOf(TvSender sender) {
        UUID uuid = sender.uuid();
        Set<String> listening = sender.listeningChannels() == null ? Set.of() : sender.listeningChannels();
        return new TvSubscriptionManager.PlayerView() {
            @Override public UUID uuid() { return uuid; }
            @Override public String name() { return sender.name(); }
            @Override public boolean online() { return sender.online(); }
            @Override public boolean dead() { return sender.dead(); }
            @Override public boolean hasPermission(String node) { return sender.hasPermission(node); }
            @Override public Set<String> listeningChannels() { return listening; }
            @Override public String worldName() { return sender.worldName(); }
            @Override public double x() { return sender.x(); }
            @Override public double y() { return sender.y(); }
            @Override public double z() { return sender.z(); }
        };
    }

    private void sendHelp(TvSender sender) {
        sender.sendMessage("tv: watch|unwatch|list|info|play|pause|resume|stop|seek|skip|rate|mode|queue|pickup|admin|verify");
    }

    private static String nullToEmpty(String s) {
        return s == null ? "" : s;
    }

    // TvSyncClock is referenced so command-layer known-duration hints stay aligned
    // with the shared client predicate (SEEK/SET_RATE rejections are decided in-tx).
    @SuppressWarnings("unused")
    private static boolean knownDurationHint(dev.fugu.tv.core.protocol.TvSharedMediaView media) {
        return TvSyncClock.isKnownDurationSeekableNonLive(media);
    }
}
