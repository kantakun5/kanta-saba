package dev.fugu.jukebox.net;

import dev.fugu.jukebox.config.JukeboxConfig;
import dev.fugu.jukebox.core.model.Album;
import dev.fugu.jukebox.core.model.DefaultEqProfiles;
import dev.fugu.jukebox.core.model.EqBand;
import dev.fugu.jukebox.core.model.PlayerEqState;
import dev.fugu.jukebox.core.model.PlayerJukeboxSettings;
import dev.fugu.jukebox.core.model.TrackMeta;
import dev.fugu.jukebox.core.policy.EqPolicy;
import dev.fugu.jukebox.core.policy.VolumeSyncModel;
import dev.fugu.jukebox.core.protocol.JukeboxProtocol;
import dev.fugu.jukebox.core.protocol.StrictJson;
import dev.fugu.jukebox.core.security.JukeboxToken;
import dev.fugu.jukebox.core.ingest.CatalogSearchModels;
import dev.fugu.jukebox.cover.CoverArtService;
import dev.fugu.jukebox.ingest.CatalogSearchService;
import dev.fugu.jukebox.ingest.YtDlpIngestService;
import dev.fugu.jukebox.service.BackpackService;
import dev.fugu.jukebox.service.PlaybackManager;
import dev.fugu.jukebox.store.JukeboxRegistry;
import dev.fugu.jukebox.store.JukeboxRegistry.BlockKey;
import dev.fugu.jukebox.store.JukeboxRegistry.JukeboxInstance;
import dev.fugu.jukebox.store.LibraryStore;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.NamedTextColor;
import org.bukkit.Bukkit;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.NamespacedKey;
import org.bukkit.World;
import org.bukkit.block.Block;
import org.bukkit.entity.Player;
import org.bukkit.plugin.Plugin;
import org.bukkit.plugin.messaging.PluginMessageListener;

import java.io.IOException;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.Function;
import java.util.function.IntSupplier;
import java.util.logging.Logger;
import java.util.regex.Pattern;

/**
 * Registers fugu:jb_s2c & fugu:jb_c2s on Paper Messenger and dispatches all 15 C2S ops
 * through a Netty-thread inbound guard (JB-31) and ProtocolAuthRouter onto the main server thread
 * (JB-05 / JB-13 / JB-26 / JB-30 / JB-32).
 */
public final class JukeboxChannelHandler implements PluginMessageListener, JukeboxPacketSender {
    private static final int LIBRARY_PAGE_SIZE = 20;
    private static final double INTERACT_MAX_DIST_SQ = 42.25; // 6.5 blocks
    private static final int COVER_REFETCH_THREADS = 4;
    private static final int COVER_REFETCH_QUEUE_CAP = 16;
    private static final long COVER_REFETCH_TIMEOUT_MS = 20_000L;
    private static final long PERM_DENIAL_NOTICE_INTERVAL_MS = 2_000L;
    public static final String NO_PERMISSION_MESSAGE =
            "ジュークボックスの操作権限がありません（fugujukebox.use）";
    private static final Pattern SAFE_CUSTOM_PROFILE_ID = Pattern.compile("^[a-z0-9_-]{3,40}$");

    /**
     * Lightweight Netty-thread per-player inbound guard (JB-31):
     * Enforces pending queue cap (max 16) + lightweight token bucket BEFORE cloning 28 KiB frames
     * or scheduling Bukkit main-thread tasks.
     */
    public static final class InboundNettyGuard {
        public static final int DEFAULT_MAX_PENDING = 16;
        public static final double DEFAULT_BURST_TOKENS = 120.0;
        public static final double DEFAULT_REFILL_PER_SEC = 30.0;

        private static final class PlayerState {
            final AtomicInteger pending = new AtomicInteger(0);
            double tokens;
            long lastRefillMs;

            PlayerState(double burst, long nowMs) {
                this.tokens = burst;
                this.lastRefillMs = nowMs;
            }
        }

        private final int maxPending;
        private final double burstTokens;
        private final double refillPerMs;
        private final ConcurrentHashMap<UUID, PlayerState> states = new ConcurrentHashMap<>();

        public InboundNettyGuard() {
            this(DEFAULT_MAX_PENDING, DEFAULT_BURST_TOKENS, DEFAULT_REFILL_PER_SEC);
        }

        public InboundNettyGuard(int maxPending, double burstTokens, double refillPerSec) {
            this.maxPending = Math.max(1, maxPending);
            this.burstTokens = Math.max(1.0, burstTokens);
            this.refillPerMs = Math.max(0.001, refillPerSec / 1000.0);
        }

        public boolean tryAcquire(UUID playerUuid, long nowMs) {
            if (playerUuid == null) {
                return false;
            }
            PlayerState state = states.computeIfAbsent(playerUuid, k -> new PlayerState(burstTokens, nowMs));
            synchronized (state) {
                long elapsed = Math.max(0L, nowMs - state.lastRefillMs);
                if (elapsed > 0L) {
                    state.tokens = Math.min(burstTokens, state.tokens + elapsed * refillPerMs);
                    state.lastRefillMs = nowMs;
                }
                if (state.tokens < 1.0) {
                    return false;
                }
                if (!incrementPendingBounded(state.pending)) {
                    return false;
                }
                state.tokens -= 1.0;
                return true;
            }
        }

        private boolean incrementPendingBounded(AtomicInteger pending) {
            while (true) {
                int cur = pending.get();
                if (cur >= maxPending) {
                    return false;
                }
                if (pending.compareAndSet(cur, cur + 1)) {
                    return true;
                }
            }
        }

        public void releasePending(UUID playerUuid) {
            if (playerUuid == null) return;
            PlayerState state = states.get(playerUuid);
            if (state != null) {
                state.pending.updateAndGet(v -> Math.max(0, v - 1));
            }
        }

        public int pendingCount(UUID playerUuid) {
            PlayerState state = states.get(playerUuid);
            return state == null ? 0 : state.pending.get();
        }

        public void clearPlayer(UUID playerUuid) {
            if (playerUuid != null) {
                states.remove(playerUuid);
            }
        }

        public void clearAll() {
            states.clear();
        }
    }

    private final Plugin plugin;
    private final JukeboxConfig config;
    private final LibraryStore libraryStore;
    private final JukeboxRegistry registry;
    private final PlaybackManager playbackManager;
    private final BackpackService backpackService;
    private final YtDlpIngestService ingestService;
    private final CoverArtService coverArtService;
    private final CatalogSearchService catalogSearchService;
    private final IntSupplier standalonePortSupplier;
    private final Logger logger;

    private final ProtocolAuthRouter router;
    private final InboundNettyGuard inboundGuard = new InboundNettyGuard();
    private final AtomicLong epochGenerator = new AtomicLong(1L);
    private final ConcurrentHashMap<UUID, Long> playerEpochs = new ConcurrentHashMap<>();
    private final ConcurrentHashMap<UUID, Long> lastPermDenialNoticeMs = new ConcurrentHashMap<>();
    private Function<UUID, Player> playerLookup =
            id -> Bukkit.getServer() == null ? null : Bukkit.getPlayer(id);
    private final ConcurrentHashMap<UUID, Set<AtomicBoolean>> activeCoverRefetches = new ConcurrentHashMap<>();
    private final AtomicInteger coverThreadCounter = new AtomicInteger(1);
    // JB-26: Bounded cover refetch pool (4 threads, queue 16) rejecting overflow cleanly
    private final ExecutorService coverRefetchPool = new ThreadPoolExecutor(
            COVER_REFETCH_THREADS,
            COVER_REFETCH_THREADS,
            30L,
            TimeUnit.SECONDS,
            new ArrayBlockingQueue<>(COVER_REFETCH_QUEUE_CAP),
            r -> {
                Thread t = new Thread(r, "fugu-jb-cover-" + coverThreadCounter.getAndIncrement());
                t.setDaemon(true);
                return t;
            },
            new ThreadPoolExecutor.AbortPolicy()
    );

    public JukeboxChannelHandler(
            Plugin plugin,
            JukeboxConfig config,
            LibraryStore libraryStore,
            JukeboxRegistry registry,
            PlaybackManager playbackManager,
            BackpackService backpackService,
            YtDlpIngestService ingestService,
            CoverArtService coverArtService,
            IntSupplier standalonePortSupplier,
            Logger logger
    ) {
        this(plugin, config, libraryStore, registry, playbackManager, backpackService,
                ingestService, coverArtService, null, standalonePortSupplier, logger);
    }

    public JukeboxChannelHandler(
            Plugin plugin,
            JukeboxConfig config,
            LibraryStore libraryStore,
            JukeboxRegistry registry,
            PlaybackManager playbackManager,
            BackpackService backpackService,
            YtDlpIngestService ingestService,
            CoverArtService coverArtService,
            CatalogSearchService catalogSearchService,
            IntSupplier standalonePortSupplier,
            Logger logger
    ) {
        this.plugin = Objects.requireNonNull(plugin, "plugin");
        this.config = Objects.requireNonNull(config, "config");
        this.libraryStore = Objects.requireNonNull(libraryStore, "libraryStore");
        this.registry = Objects.requireNonNull(registry, "registry");
        this.playbackManager = Objects.requireNonNull(playbackManager, "playbackManager");
        this.backpackService = Objects.requireNonNull(backpackService, "backpackService");
        this.ingestService = Objects.requireNonNull(ingestService, "ingestService");
        this.coverArtService = Objects.requireNonNull(coverArtService, "coverArtService");
        this.catalogSearchService = catalogSearchService;
        this.standalonePortSupplier = standalonePortSupplier != null ? standalonePortSupplier : () -> 0;
        this.logger = logger;
        this.router = new ProtocolAuthRouter(new ServerAuthOracle(), this::dispatchAuthorized);
    }

    public void register() {
        plugin.getServer().getMessenger().registerOutgoingPluginChannel(plugin, JukeboxProtocol.CHANNEL_S2C);
        plugin.getServer().getMessenger().registerIncomingPluginChannel(plugin, JukeboxProtocol.CHANNEL_C2S, this);
    }

    public void unregister() {
        plugin.getServer().getMessenger().unregisterOutgoingPluginChannel(plugin, JukeboxProtocol.CHANNEL_S2C);
        plugin.getServer().getMessenger().unregisterIncomingPluginChannel(plugin, JukeboxProtocol.CHANNEL_C2S, this);
        playerEpochs.clear();
        lastPermDenialNoticeMs.clear();
        inboundGuard.clearAll();
        for (Set<AtomicBoolean> flags : activeCoverRefetches.values()) {
            for (AtomicBoolean flag : flags) {
                flag.set(true);
            }
        }
        activeCoverRefetches.clear();
        coverRefetchPool.shutdownNow();
    }

    public void onPlayerDisconnect(UUID playerUuid) {
        if (playerUuid != null) {
            playerEpochs.remove(playerUuid);
            lastPermDenialNoticeMs.remove(playerUuid);
        }
        cancelActiveCoverRefetches(playerUuid);
        if (catalogSearchService != null) {
            catalogSearchService.clearPlayer(playerUuid);
        }
        inboundGuard.clearPlayer(playerUuid);
        router.clearPlayer(playerUuid);
        playbackManager.onPlayerQuit(playerUuid);
    }

    private void cancelActiveCoverRefetches(UUID playerUuid) {
        if (playerUuid == null) return;
        Set<AtomicBoolean> flags = activeCoverRefetches.remove(playerUuid);
        if (flags != null) {
            for (AtomicBoolean flag : flags) {
                flag.set(true);
            }
        }
    }

    @Override
    public boolean hasCompletedHello(UUID playerUuid) {
        return playerUuid != null && playerEpochs.containsKey(playerUuid);
    }

    @Override
    public void onPluginMessageReceived(String channel, Player player, byte[] message) {
        if (!JukeboxProtocol.CHANNEL_C2S.equals(channel) || player == null) {
            return;
        }
        // Pre-check max frame bytes immediately before copying/scheduling (JB-13)
        if (message == null || message.length == 0 || message.length > JukeboxProtocol.MAX_FRAME_BYTES) {
            return;
        }
        if (!player.hasPermission("fugujukebox.use")) {
            notifyNoPermission(player, System.currentTimeMillis());
            return;
        }
        UUID actorId = player.getUniqueId();
        long nowMs = System.currentTimeMillis();
        // JB-31: Enforce Netty-thread pending cap (16) + lightweight rate bucket BEFORE cloning 28 KiB & runTask!
        if (!inboundGuard.tryAcquire(actorId, nowMs)) {
            return;
        }
        byte[] copy = message.clone();
        boolean isAdmin = player.hasPermission("fugujukebox.admin");
        if (Bukkit.isPrimaryThread()) {
            try {
                handleInbound(actorId, isAdmin, copy, nowMs);
            } finally {
                inboundGuard.releasePending(actorId);
            }
        } else {
            try {
                Bukkit.getScheduler().runTask(plugin, () -> {
                    try {
                        handleInbound(actorId, isAdmin, copy, nowMs);
                    } finally {
                        inboundGuard.releasePending(actorId);
                    }
                });
            } catch (RuntimeException ex) {
                inboundGuard.releasePending(actorId);
            }
        }
    }

    record ToastSpec(String level, String message) {}

    static Optional<ToastSpec> rejectionToastFor(ProtocolAuthRouter.RouteResult res) {
        if (res == null || res.accepted()) {
            return Optional.empty();
        }
        return switch (res.rejectCode()) {
            case RATE_LIMITED -> Optional.of(new ToastSpec("warning", "操作が速すぎます。少し待ってください"));
            case UNAUTHORIZED -> {
                String detail = res.detail() == null ? "" : res.detail();
                if ("cover_not_visible".equals(detail)) {
                    yield Optional.empty();
                }
                if ("grab_not_in_range".equals(detail)) {
                    yield Optional.of(new ToastSpec("warning", "聴取範囲外の曲は取得できません"));
                }
                yield Optional.of(new ToastSpec("warning", "このジュークボックスは聴取専用です"));
            }
            case INVALID_ARGS -> Optional.of(new ToastSpec("warning", "操作を実行できませんでした（不正な状態または入力です）"));
            default -> Optional.empty();
        };
    }

    void setPlayerLookupForTesting(Function<UUID, Player> lookup) {
        this.playerLookup = lookup != null
                ? lookup
                : (id -> Bukkit.getServer() == null ? null : Bukkit.getPlayer(id));
    }

    boolean notifyNoPermission(Player player, long nowMs) {
        if (player == null) {
            return false;
        }
        UUID uid = player.getUniqueId();
        if (uid == null) {
            return false;
        }
        boolean[] allowed = {false};
        lastPermDenialNoticeMs.compute(uid, (k, prev) -> {
            if (prev == null || (nowMs - prev) >= PERM_DENIAL_NOTICE_INTERVAL_MS) {
                allowed[0] = true;
                return nowMs;
            }
            return prev;
        });
        if (!allowed[0]) {
            return false;
        }
        Runnable send = () -> {
            if (player.isOnline()) {
                player.sendMessage(Component.text(NO_PERMISSION_MESSAGE, NamedTextColor.RED));
            }
        };
        if (Bukkit.getServer() == null || Bukkit.isPrimaryThread()) {
            send.run();
        } else {
            Bukkit.getScheduler().runTask(plugin, send);
        }
        return true;
    }

    void handleInbound(UUID actorId, boolean isAdmin, byte[] raw, long nowMs) {
        ProtocolAuthRouter.RouteResult res = router.route(actorId, isAdmin, raw, nowMs);
        if (!res.accepted()) {
            Optional<ToastSpec> toast = rejectionToastFor(res);
            if (toast.isPresent()) {
                Player p = playerLookup.apply(actorId);
                if (p != null && p.isOnline()) {
                    sendToast(p, toast.get().level(), toast.get().message());
                }
            }
        }
    }

    private void dispatchAuthorized(UUID actorId, boolean isAdmin, JukeboxProtocol.Envelope env) {
        Player player = playerLookup.apply(actorId);
        if (player == null || !player.isOnline()) {
            return;
        }
        Map<String, Object> p = env.payload();
        switch (env.op()) {
            case "HELLO" -> handleHello(player);
            case "INTERACT_JUKEBOX" -> handleInteractJukebox(player, isAdmin, p);
            case "KEY_ACTION" -> handleKeyAction(player, p);
            case "INGEST_URL" -> handleIngestUrl(player, p);
            case "PLAY_TRACK" -> handlePlayTrack(player, p);
            case "PLAY_ALBUM" -> handlePlayAlbum(player, p);
            case "CONTROL" -> handleControl(player, p);
            case "ALBUM_MUTATE" -> handleAlbumMutate(player, p);
            case "EQ_UPDATE" -> handleEqUpdate(player, p);
            case "VOLUME_UPDATE" -> handleVolumeUpdate(player, p);
            case "HEADBANG_TOGGLE" -> handleHeadbangToggle(player, p);
            case "COVER_REFETCH" -> handleCoverRefetch(player, p);
            case "GRAB_TRACK" -> handleGrabTrack(player, p);
            case "REQUEST_LIBRARY" -> handleRequestLibrary(player, p);
            case "REQUEST_COVER_TOKEN" -> handleRequestCoverToken(player, p);
            case "SYNC_LISTEN" -> handleSyncListen(player, p);
            case "SYNC_STOP" -> handleSyncStop(player);
            case "SYNC_ALLOW_TOGGLE" -> handleSyncAllowToggle(player, p);
            case JukeboxProtocol.OP_CATALOG_SEARCH -> handleCatalogSearch(player, p);
            case JukeboxProtocol.OP_INGEST_SEARCH -> handleIngestSearch(player, p);
            default -> {}
        }
    }

    private void handleHello(Player player) {
        cancelActiveCoverRefetches(player.getUniqueId());
        if (catalogSearchService != null) {
            catalogSearchService.cancelPlayerSearches(player.getUniqueId());
        }
        long epoch = epochGenerator.incrementAndGet();
        playerEpochs.put(player.getUniqueId(), epoch);
        boolean loopback = isLoopbackPlayer(player);
        String baseUrl = config.resolveMediaBaseUrlForClient(loopback, standalonePortSupplier.getAsInt());
        PlayerJukeboxSettings settings = libraryStore.getSettings(player.getUniqueId());
        Map<String, Object> fields = new LinkedHashMap<>();
        fields.put("epoch", epoch);
        fields.put("mediaBaseUrl", baseUrl);
        fields.put("gatewayMode", config.mediaMode().name());
        fields.put("settings", JukeboxProtocol.settingsToMap(settings));
        sendEnvelope(player, "HELLO_ACK", fields);
        sendLibraryPage(player, 0);
        playbackManager.onPlayerHello(player);
    }

    private void handleInteractJukebox(Player player, boolean isAdmin, Map<String, Object> p) {
        String action = StrictJson.requireString(p, "action");
        String worldName = StrictJson.requireString(p, "world");
        int x = StrictJson.requireInt(p, "x");
        int y = StrictJson.requireInt(p, "y");
        int z = StrictJson.requireInt(p, "z");
        World world = resolveWorldForPlayer(player, worldName);
        if (world == null || !world.equals(player.getWorld())) {
            return;
        }
        Block block = world.getBlockAt(x, y, z);
        if (block.getType() != Material.JUKEBOX) {
            return;
        }
        if (player.getLocation().distanceSquared(block.getLocation().add(0.5, 0.5, 0.5)) > INTERACT_MAX_DIST_SQ) {
            sendToast(player, "warning", "ジュークボックスに近づいてください");
            return;
        }
        if ("TOGGLE_BACKPACK".equals(action)) {
            backpackService.pickupPlacedJukebox(player, block);
            return;
        }
        if ("OPEN_UI".equals(action)) {
            BlockKey key = new BlockKey(world.getUID(), x, y, z);
            JukeboxInstance inst = registry.findByBlock(key).orElseGet(() -> {
                try {
                    return registry.registerPlaced(player.getUniqueId(), key);
                } catch (IOException e) {
                    sendToast(player, "error", "ジュークボックス登録の保存に失敗しました");
                    return null;
                }
            });
            if (inst == null) return;
            boolean owner = registry.canModify(inst, player.getUniqueId(), isAdmin);
            sendOpenUi(player, inst.instanceId(), inst.ownerUuid(), owner, "library");
            sendLibraryPage(player, 0);
            playbackManager.sendNearbyPlaying(player);
            playbackManager.sendSyncTargets(player);
            playbackManager.sendCurrentSyncState(player);
        }
    }

    private void handleKeyAction(Player player, Map<String, Object> p) {
        String action = StrictJson.requireString(p, "action").toUpperCase(Locale.ROOT);
        switch (action) {
            case "PLAY_PAUSE" -> {
                String err = playbackManager.control(player, null, "PLAY_PAUSE", 0L);
                if (!err.isEmpty()) sendToast(player, "info", err);
            }
            case "NEXT" -> {
                String err = playbackManager.control(player, null, "NEXT", 0L);
                if (!err.isEmpty()) sendToast(player, "info", err);
            }
            case "PREV" -> {
                String err = playbackManager.control(player, null, "PREV", 0L);
                if (!err.isEmpty()) sendToast(player, "info", err);
            }
            case "VOL_UP", "VOL_DOWN" -> {
                double delta = "VOL_UP".equals(action) ? 0.05 : -0.05;
                PlayerJukeboxSettings cur = libraryStore.getSettings(player.getUniqueId());
                double nextOwn = VolumeSyncModel.clamp01(cur.ownVolume() + delta);
                PlayerJukeboxSettings updated = new PlayerJukeboxSettings(
                        nextOwn, cur.othersVolume(), cur.volumeRevision() + 1L, cur.eq(), cur.mobHeadbangEnabled(), cur.allowSyncListen()
                );
                libraryStore.updateSettings(player.getUniqueId(), updated);
                sendSettingsSync(player, 0L);
            }
            default -> {}
        }
    }

    private void handleIngestUrl(Player player, Map<String, Object> p) {
        String url = StrictJson.requireString(p, "url");
        boolean playlist = p.containsKey("playlist") && Boolean.TRUE.equals(p.get("playlist"));
        boolean autoPlay = p.containsKey("autoPlay") && Boolean.TRUE.equals(p.get("autoPlay"));
        UUID instanceId = parseUuidOrNull(StrictJson.optString(p, "instanceId", ""));
        YtDlpIngestService.SubmitResult res = ingestService.submit(
                player.getUniqueId(), url, playlist, autoPlay, instanceId
        );
        if (!res.accepted()) {
            sendToast(player, "error", res.error());
        } else {
            sendToast(player, "info", (autoPlay ? "取り込み後に即再生します (" : "取り込みを開始しました (") + res.jobId() + ")");
        }
    }

    private void handleCatalogSearch(Player player, Map<String, Object> p) {
        String requestId = StrictJson.optString(p, "requestId", "");
        String query = StrictJson.requireString(p, "query");
        CatalogSearchModels.SearchSource source = CatalogSearchModels.SearchSource.parse(
                StrictJson.optString(p, "source", "APPLE")
        );
        int limit = (p.containsKey("limit") && p.get("limit") != null)
                ? StrictJson.requireInt(p, "limit")
                : CatalogSearchService.DEFAULT_LIMIT;
        if (catalogSearchService == null) {
            sendSearchResults(player, requestId, source, query, List.of(), "検索サービスが利用できません");
            return;
        }
        UUID uid = player.getUniqueId();
        Long submitEpoch = playerEpochs.get(uid);
        if (submitEpoch == null) {
            return;
        }
        catalogSearchService.searchAsync(uid, source, query, limit, resp -> {
            Runnable deliver = () -> {
                if (!Objects.equals(submitEpoch, playerEpochs.get(uid))) {
                    return;
                }
                Player online = playerLookup.apply(uid);
                if (online == null || !online.isOnline()) {
                    return;
                }
                sendSearchResults(online, requestId, resp.source(), resp.query(), resp.items(), resp.error());
            };
            if (Bukkit.getServer() == null || Bukkit.isPrimaryThread()) {
                deliver.run();
            } else if (plugin != null && plugin.isEnabled()) {
                try {
                    Bukkit.getScheduler().runTask(plugin, deliver);
                } catch (org.bukkit.plugin.IllegalPluginAccessException ignored) {
                }
            }
        });
    }

    public void sendSearchResults(
            Player player,
            String requestId,
            CatalogSearchModels.SearchSource source,
            String query,
            List<CatalogSearchModels.CatalogSearchItem> items,
            String error
    ) {
        if (player == null || !player.isOnline() || !hasCompletedHello(player.getUniqueId())) {
            return;
        }
        List<Map<String, Object>> serialized = new ArrayList<>();
        if (items != null) {
            for (CatalogSearchModels.CatalogSearchItem item : items) {
                serialized.add(JukeboxProtocol.catalogSearchItemToMap(item));
            }
        }
        // Ensure frame never exceeds MAX_FRAME_BYTES by trimming tail results if needed
        while (true) {
            Map<String, Object> fields = new LinkedHashMap<>();
            fields.put("requestId", requestId == null ? "" : requestId);
            fields.put("source", (source == null ? CatalogSearchModels.SearchSource.APPLE : source).name());
            fields.put("query", query == null ? "" : query);
            fields.put("items", serialized);
            fields.put("error", error == null ? "" : error);
            try {
                byte[] encoded = JukeboxProtocol.encodeEnvelope(JukeboxProtocol.OP_SEARCH_RESULTS, fields);
                player.sendPluginMessage(plugin, JukeboxProtocol.CHANNEL_S2C, encoded);
                return;
            } catch (IllegalArgumentException tooLarge) {
                if (serialized.isEmpty()) {
                    return;
                }
                serialized.remove(serialized.size() - 1);
            }
        }
    }

    private void handleIngestSearch(Player player, Map<String, Object> p) {
        String title = StrictJson.requireString(p, "title");
        String artist = StrictJson.optString(p, "artist", "");
        String coverUrl = StrictJson.optString(p, "coverUrl", "");
        String sourceKey = StrictJson.optString(p, "sourceKey", "");
        boolean autoPlay = p.containsKey("autoPlay") && Boolean.TRUE.equals(p.get("autoPlay"));
        UUID instanceId = parseUuidOrNull(StrictJson.optString(p, "instanceId", ""));
        YtDlpIngestService.SubmitResult res = ingestService.submitSearchTrack(
                player.getUniqueId(), title, artist, coverUrl, sourceKey, autoPlay, instanceId
        );
        if (!res.accepted()) {
            sendToast(player, "error", res.error());
        } else {
            sendToast(player, "info", (autoPlay ? "取り込み後に即再生します (" : "取り込みを開始しました (") + res.jobId() + ")");
        }
    }

    private void handlePlayTrack(Player player, Map<String, Object> p) {
        String trackId = StrictJson.requireString(p, "trackId");
        UUID instanceId = parseUuidOrNull(StrictJson.optString(p, "instanceId", ""));
        String err = playbackManager.playTrack(player, instanceId, trackId);
        if (!err.isEmpty()) {
            sendToast(player, "warning", err);
        }
    }

    private void handlePlayAlbum(Player player, Map<String, Object> p) {
        String albumId = StrictJson.requireString(p, "albumId");
        int startIndex = (p.containsKey("startIndex") && p.get("startIndex") != null)
                ? StrictJson.requireInt(p, "startIndex")
                : 0;
        UUID instanceId = parseUuidOrNull(StrictJson.optString(p, "instanceId", ""));
        String err = playbackManager.playAlbum(player, instanceId, albumId, startIndex);
        if (!err.isEmpty()) {
            sendToast(player, "warning", err);
        }
    }

    private void handleControl(Player player, Map<String, Object> p) {
        String action = StrictJson.requireString(p, "action").trim().toUpperCase(Locale.ROOT);
        UUID instanceId = parseUuidOrNull(StrictJson.optString(p, "instanceId", ""));
        if ("TOGGLE_BACKPACK".equals(action)) {
            backpackService.toggleBackpack(player, instanceId);
            return;
        }
        long posMs = parseControlPositionMs(p);
        String err = playbackManager.control(player, instanceId, action, posMs);
        if (!err.isEmpty()) {
            sendToast(player, "warning", err);
        }
    }

    static long parseControlPositionMs(Map<String, Object> p) {
        if (p.containsKey("positionMs") && p.get("positionMs") != null) {
            return Math.max(0L, StrictJson.requireLong(p, "positionMs"));
        }
        if (p.containsKey("seekMs") && p.get("seekMs") != null) {
            return Math.max(0L, StrictJson.requireLong(p, "seekMs"));
        }
        return 0L;
    }

    void handleAlbumMutate(Player player, Map<String, Object> p) {
        String action = StrictJson.optString(p, "action", "").trim().toUpperCase(Locale.ROOT);
        String albumId = StrictJson.optString(p, "albumId", "");
        String name = StrictJson.optString(p, "name", "");
        String trackId = StrictJson.optString(p, "trackId", "");
        UUID uid = player.getUniqueId();
        try {
            applyAlbumMutate(libraryStore, uid, action, albumId, name, trackId, p);
            sendLibraryPage(player, 0);
        } catch (Exception e) {
            sendToast(player, "error", "アルバム編集失敗: " + e.getMessage());
        }
    }

    static void applyAlbumMutate(
            LibraryStore store,
            UUID uid,
            String action,
            String albumId,
            String name,
            String trackId,
            Map<String, Object> p
    ) throws IOException {
        switch (action) {
            case "CREATE" -> store.createAlbum(uid, name, trackId.isEmpty() ? List.of() : List.of(trackId));
            case "RENAME" -> store.renameAlbum(uid, albumId, name);
            case "DELETE" -> store.deleteAlbum(uid, albumId);
            case "ADD_TRACK" -> store.addTrackToAlbum(uid, albumId, trackId);
            case "REMOVE_TRACK" -> store.removeTrackFromAlbum(uid, albumId, trackId);
            case "REORDER" -> {
                int from = StrictJson.requireInt(p, "fromIndex");
                int to = StrictJson.requireInt(p, "toIndex");
                store.reorderAlbumTrack(uid, albumId, from, to);
            }
            default -> throw new IllegalArgumentException("Unknown album action: " + action);
        }
    }

    private void handleEqUpdate(Player player, Map<String, Object> p) {
        UUID uid = player.getUniqueId();
        PlayerJukeboxSettings cur = libraryStore.getSettings(uid);
        try {
            PlayerEqState nextEq = applyEqUpdatePayload(cur.eq(), p);
            PlayerJukeboxSettings updated = new PlayerJukeboxSettings(
                    cur.ownVolume(), cur.othersVolume(), cur.volumeRevision(), nextEq, cur.mobHeadbangEnabled(), cur.allowSyncListen()
            );
            libraryStore.updateSettings(uid, updated);
            sendSettingsSync(player, 0L);
            playbackManager.onOwnerEqChanged(uid, nextEq);
        } catch (Exception e) {
            sendToast(player, "error", "EQ更新エラー: " + e.getMessage());
        }
    }

    /**
     * Pure EQ_UPDATE payload applier supporting canonical and Fabric client aliases
     * plus sanitized client-supplied custom profileIds.
     */
    static PlayerEqState applyEqUpdatePayload(PlayerEqState eq, Map<String, Object> p) {
        String action = StrictJson.optString(p, "action", "").trim().toUpperCase(Locale.ROOT);
        return switch (action) {
            case "SELECT_OWN" -> EqPolicy.selectOwnProfile(eq, StrictJson.requireString(p, "profileId"));
            case "EDIT_OWN_BAND" -> {
                int idx = StrictJson.requireInt(p, "bandIndex");
                EqBand existing = eq.activeOwnProfile().bands().get(idx);
                double gain = (p.containsKey("gainDb") && p.get("gainDb") != null)
                        ? StrictJson.requireDouble(p, "gainDb") : existing.gainDb();
                double q = (p.containsKey("q") && p.get("q") != null)
                        ? StrictJson.requireDouble(p, "q") : existing.q();
                String ft = StrictJson.optString(p, "filterType", "").trim();
                EqBand.FilterType type = ft.isEmpty() ? existing.type() : EqBand.FilterType.valueOf(ft);
                yield EqPolicy.editOwnBand(eq, idx, gain, q, type);
            }
            case "EDIT_OWN_PREAMP" -> EqPolicy.editOwnPreamp(eq, StrictJson.requireDouble(p, "preampDb"));
            case "CREATE_PROFILE", "CREATE_CUSTOM" -> {
                String name = StrictJson.requireString(p, "name");
                String explicitBase = StrictJson.optString(p, "baseProfileId", "").trim();
                if (explicitBase.isEmpty()) {
                    explicitBase = StrictJson.optString(p, "sourceId", "").trim();
                }
                String pid = StrictJson.optString(p, "profileId", "").trim();
                String baseId;
                String requestedNewId;
                if (!explicitBase.isEmpty()) {
                    baseId = explicitBase;
                    requestedNewId = pid;
                } else if (!pid.isEmpty() && eq.findProfile(pid).isPresent()) {
                    // Legacy payload passed base profile ID in profileId
                    baseId = pid;
                    requestedNewId = "";
                } else {
                    baseId = "";
                    requestedNewId = pid;
                }
                String newId = resolveSafeCustomProfileId(eq, requestedNewId);
                yield EqPolicy.createCustomProfile(eq, newId, name, baseId.isEmpty() ? null : baseId);
            }
            case "DUPLICATE_PROFILE", "DUPLICATE" -> {
                String srcId = StrictJson.optString(p, "sourceId", "").trim();
                if (srcId.isEmpty()) {
                    srcId = StrictJson.optString(p, "baseProfileId", "").trim();
                }
                String requestedNewId = "";
                if (srcId.isEmpty()) {
                    srcId = StrictJson.requireString(p, "profileId").trim();
                } else {
                    requestedNewId = StrictJson.optString(p, "profileId", "").trim();
                }
                String newId = resolveSafeCustomProfileId(eq, requestedNewId);
                yield EqPolicy.duplicateProfile(eq, newId, srcId);
            }
            case "RENAME_PROFILE", "RENAME" -> EqPolicy.renameCustomProfile(
                    eq, StrictJson.requireString(p, "profileId"), StrictJson.requireString(p, "name")
            );
            case "DELETE_PROFILE", "DELETE" -> EqPolicy.deleteCustomProfile(
                    eq, StrictJson.requireString(p, "profileId")
            );
            case "SELECT_OTHERS" -> EqPolicy.selectOthersProfile(eq, StrictJson.requireString(p, "profileId"));
            case "EDIT_OTHERS_BAND" -> {
                int idx = StrictJson.requireInt(p, "bandIndex");
                EqBand existing = EqPolicy.resolveListenerEq(eq, false).bands().get(idx);
                double gain = (p.containsKey("gainDb") && p.get("gainDb") != null)
                        ? StrictJson.requireDouble(p, "gainDb") : existing.gainDb();
                double q = (p.containsKey("q") && p.get("q") != null)
                        ? StrictJson.requireDouble(p, "q") : existing.q();
                String ft = StrictJson.optString(p, "filterType", "").trim();
                EqBand.FilterType type = ft.isEmpty() ? existing.type() : EqBand.FilterType.valueOf(ft);
                yield EqPolicy.editOthersBand(eq, idx, gain, q, type);
            }
            case "EDIT_OTHERS_PREAMP" -> EqPolicy.editOthersPreamp(eq, StrictJson.requireDouble(p, "preampDb"));
            case "RESET_OTHERS" -> EqPolicy.resetOthersOverride(eq);
            case "SET_BYPASS", "SET_BYPASS_EMITTER" -> {
                boolean bypass = (p.containsKey("bypass") && p.get("bypass") != null)
                        ? StrictJson.requireBoolean(p, "bypass")
                        : StrictJson.requireBoolean(p, "bypassEmitterEq");
                yield EqPolicy.setBypassEmitterEq(eq, bypass);
            }
            default -> throw new IllegalArgumentException("Unknown EQ action: " + action);
        };
    }

    static String resolveSafeCustomProfileId(PlayerEqState eq, String candidate) {
        if (candidate != null) {
            String trimmed = candidate.trim().toLowerCase(Locale.ROOT);
            if (SAFE_CUSTOM_PROFILE_ID.matcher(trimmed).matches()
                    && !DefaultEqProfiles.isBuiltInId(trimmed)
                    && !eq.customProfiles().containsKey(trimmed)) {
                return trimmed;
            }
        }
        while (true) {
            String generated = "custom_" + UUID.randomUUID().toString().replace("-", "").substring(0, 8);
            if (!DefaultEqProfiles.isBuiltInId(generated) && !eq.customProfiles().containsKey(generated)) {
                return generated;
            }
        }
    }

    private void handleVolumeUpdate(Player player, Map<String, Object> p) {
        long seq = StrictJson.requireLong(p, "seq");
        double own = VolumeSyncModel.clamp01(StrictJson.requireDouble(p, "ownVolume"));
        double others = VolumeSyncModel.clamp01(StrictJson.requireDouble(p, "othersVolume"));
        PlayerJukeboxSettings cur = libraryStore.getSettings(player.getUniqueId());
        PlayerJukeboxSettings updated = new PlayerJukeboxSettings(
                own, others, cur.volumeRevision() + 1L, cur.eq(), cur.mobHeadbangEnabled(), cur.allowSyncListen()
        );
        libraryStore.updateSettings(player.getUniqueId(), updated);
        sendSettingsSync(player, seq);
    }

    private void handleHeadbangToggle(Player player, Map<String, Object> p) {
        boolean enabled = StrictJson.requireBoolean(p, "enabled");
        PlayerJukeboxSettings cur = libraryStore.getSettings(player.getUniqueId());
        PlayerJukeboxSettings updated = new PlayerJukeboxSettings(
                cur.ownVolume(), cur.othersVolume(), cur.volumeRevision(), cur.eq(), enabled, cur.allowSyncListen()
        );
        libraryStore.updateSettings(player.getUniqueId(), updated);
        sendSettingsSync(player, 0L);
    }

    private void handleSyncListen(Player player, Map<String, Object> p) {
        UUID hostUuid = parseUuidOrNull(StrictJson.requireString(p, "hostUuid"));
        var res = playbackManager.startSyncListen(player, hostUuid);
        if (!res.accepted()) {
            sendToast(player, "warning", res.errorMessage());
        }
    }

    private void handleSyncStop(Player player) {
        boolean stopped = playbackManager.stopSyncListen(player, "同期聴取を終了しました");
        if (!stopped) {
            playbackManager.sendCurrentSyncState(player);
        }
    }

    private void handleSyncAllowToggle(Player player, Map<String, Object> p) {
        boolean allow = StrictJson.requireBoolean(p, "allow");
        UUID uid = player.getUniqueId();
        PlayerJukeboxSettings cur = libraryStore.getSettings(uid);
        PlayerJukeboxSettings updated = cur.withAllowSyncListen(allow);
        libraryStore.updateSettings(uid, updated);
        sendSettingsSync(player, 0L);
        playbackManager.onAllowSyncListenChanged(uid, allow);
        sendToast(player, "info", allow ? "同期聴取の許可を ON にしました" : "同期聴取の許可を OFF にしました");
    }

    private void handleCoverRefetch(Player player, Map<String, Object> p) {
        String trackId = StrictJson.requireString(p, "trackId");
        String query = StrictJson.optString(p, "query", "");
        UUID uid = player.getUniqueId();
        Long submitEpoch = playerEpochs.get(uid);
        if (submitEpoch == null) {
            return;
        }
        Optional<TrackMeta> opt = libraryStore.getTrack(uid, trackId);
        if (opt.isEmpty()) {
            sendToast(player, "warning", "曲が見つかりません");
            return;
        }
        TrackMeta track = opt.get();
        AtomicBoolean cancelFlag = new AtomicBoolean(false);
        Set<AtomicBoolean> playerFlags = activeCoverRefetches.computeIfAbsent(uid, k -> ConcurrentHashMap.newKeySet());
        playerFlags.add(cancelFlag);
        long deadlineMs = System.currentTimeMillis() + COVER_REFETCH_TIMEOUT_MS;
        try {
            coverRefetchPool.execute(() -> {
                try {
                    if (cancelFlag.get() || !Objects.equals(submitEpoch, playerEpochs.get(uid))) {
                        return;
                    }
                    CoverArtService.CoverResult res = coverArtService.refetchWithQuery(
                            query, track.title(), track.artist(), track.durationMs(), deadlineMs, cancelFlag
                    );
                    if (cancelFlag.get() || !Objects.equals(submitEpoch, playerEpochs.get(uid))) {
                        return;
                    }
                    Bukkit.getScheduler().runTask(plugin, () -> {
                        if (cancelFlag.get() || !Objects.equals(submitEpoch, playerEpochs.get(uid))) {
                            return;
                        }
                        Player online = Bukkit.getPlayer(uid);
                        if (online == null || !online.isOnline()) {
                            return;
                        }
                        if (!res.present()) {
                            sendToast(online, "warning", "カバーアートが見つかりませんでした");
                            return;
                        }
                        try {
                            Optional<TrackMeta> updated = libraryStore.updateTrackCover(
                                    uid, trackId, res.coverHash(), res.coverSource()
                            );
                            updated.ifPresent(t -> playbackManager.onTrackCoverUpdated(uid, t));
                            sendLibraryPage(online, 0);
                            sendToast(online, "success", "カバーアートを更新しました");
                        } catch (IOException e) {
                            sendToast(online, "error", "カバー更新の保存に失敗しました");
                        }
                    });
                } finally {
                    playerFlags.remove(cancelFlag);
                }
            });
            sendToast(player, "info", "カバーアートを再検索中...");
        } catch (RejectedExecutionException overflow) {
            playerFlags.remove(cancelFlag);
            cancelFlag.set(true);
            sendToast(player, "warning", "カバー検索が混雑しています。少し待ってから再試行してください");
        }
    }

    private void handleGrabTrack(Player player, Map<String, Object> p) {
        String sessionId = StrictJson.optString(p, "sessionId", "");
        UUID ownerUuid = parseUuidOrNull(StrictJson.optString(p, "ownerUuid", ""));
        boolean autoPlay = parseGrabAutoPlay(p);
        String err = playbackManager.grabFromSession(player, sessionId, ownerUuid, autoPlay);
        if (!err.isEmpty()) {
            sendToast(player, "warning", err);
        }
    }

    static boolean parseGrabAutoPlay(Map<String, Object> p) {
        if (p.containsKey("autoPlay") && Boolean.TRUE.equals(p.get("autoPlay"))) {
            return true;
        }
        return p.containsKey("playNow") && Boolean.TRUE.equals(p.get("playNow"));
    }

    private void handleRequestLibrary(Player player, Map<String, Object> p) {
        int page = (p.containsKey("page") && p.get("page") != null) ? StrictJson.requireInt(p, "page") : 0;
        sendLibraryPage(player, Math.max(0, page));
    }

    private void handleRequestCoverToken(Player player, Map<String, Object> p) {
        String hash = StrictJson.requireString(p, "hash");
        long expSec = (System.currentTimeMillis() / 1000L) + config.tokenTtlSeconds();
        String token = JukeboxToken.mint(
                config.sharedSecret(),
                player.getUniqueId().toString(),
                config.deploymentId(),
                hash,
                JukeboxToken.KIND_COVER,
                expSec
        );
        Map<String, Object> fields = new LinkedHashMap<>();
        fields.put("hash", hash);
        fields.put("coverUrl", "/v1/jukebox/cover/" + hash);
        fields.put("coverToken", token);
        sendEnvelope(player, "COVER_TOKEN", fields);
    }

    @Override
    public void sendEnvelope(Player player, String op, Map<String, Object> fields) {
        if (player == null || !player.isOnline()) return;
        try {
            byte[] encoded = JukeboxProtocol.encodeEnvelope(op, fields);
            player.sendPluginMessage(plugin, JukeboxProtocol.CHANNEL_S2C, encoded);
        } catch (IllegalArgumentException e) {
            if (logger != null) {
                logger.warning("Failed to encode S2C op=" + op + ": " + e.getMessage());
            }
        }
    }

    @Override
    public void sendRawFrame(Player player, byte[] rawBytes) {
        if (player == null || !player.isOnline() || rawBytes == null || rawBytes.length > JukeboxProtocol.MAX_FRAME_BYTES) {
            return;
        }
        player.sendPluginMessage(plugin, JukeboxProtocol.CHANNEL_S2C, rawBytes);
    }

    @Override
    public void sendToast(Player player, String level, String message) {
        if (player == null || !player.isOnline() || !hasCompletedHello(player.getUniqueId())) return;
        Map<String, Object> fields = new LinkedHashMap<>();
        fields.put("level", level == null ? "info" : level);
        fields.put("message", message == null ? "" : message);
        sendEnvelope(player, "TOAST", fields);
    }

    @Override
    public void sendSettingsSync(Player player, long ackSeq) {
        if (player == null || !player.isOnline() || !hasCompletedHello(player.getUniqueId())) return;
        long epoch = playerEpochs.getOrDefault(player.getUniqueId(), 1L);
        PlayerJukeboxSettings settings = libraryStore.getSettings(player.getUniqueId());
        Map<String, Object> fields = new LinkedHashMap<>();
        fields.put("epoch", epoch);
        fields.put("ackSeq", ackSeq);
        fields.put("settings", JukeboxProtocol.settingsToMap(settings));
        sendEnvelope(player, "SETTINGS_SYNC", fields);
    }

    @Override
    public void sendOpenUi(Player player, UUID instanceId, UUID ownerUuid, boolean isOwner, String tab) {
        if (player == null || !player.isOnline() || !hasCompletedHello(player.getUniqueId())) return;
        Map<String, Object> fields = new LinkedHashMap<>();
        fields.put("instanceId", instanceId == null ? "" : instanceId.toString());
        fields.put("ownerUuid", ownerUuid == null ? "" : ownerUuid.toString());
        fields.put("isOwner", isOwner);
        fields.put("tab", tab == null ? "library" : tab);
        sendEnvelope(player, "OPEN_UI", fields);
    }

    @Override
    public void sendIngestStatus(UUID playerUuid, String jobId, String state, String message, String trackTitle) {
        Runnable task = () -> {
            Player p = Bukkit.getPlayer(playerUuid);
            if (p == null || !p.isOnline() || !hasCompletedHello(playerUuid)) return;
            Map<String, Object> fields = new LinkedHashMap<>();
            fields.put("jobId", jobId);
            fields.put("state", state);
            fields.put("message", message == null ? "" : message);
            fields.put("trackTitle", trackTitle == null ? "" : trackTitle);
            sendEnvelope(p, "INGEST_STATUS", fields);
        };
        if (Bukkit.isPrimaryThread()) {
            task.run();
        } else {
            Bukkit.getScheduler().runTask(plugin, task);
        }
    }

    @Override
    public void sendLibraryPage(Player player, int requestedPage) {
        if (player == null || !player.isOnline() || !hasCompletedHello(player.getUniqueId())) return;
        List<TrackMeta> allTracks = libraryStore.listTracks(player.getUniqueId());
        List<Album> allAlbums = libraryStore.listAlbums(player.getUniqueId());
        int totalPages = Math.max(1, (allTracks.size() + LIBRARY_PAGE_SIZE - 1) / LIBRARY_PAGE_SIZE);
        int page = Math.max(0, Math.min(totalPages - 1, requestedPage));
        int start = page * LIBRARY_PAGE_SIZE;
        int end = Math.min(allTracks.size(), start + LIBRARY_PAGE_SIZE);

        List<Map<String, Object>> trackMaps = new ArrayList<>();
        for (int i = start; i < end; i++) {
            trackMaps.add(JukeboxProtocol.trackMetaToMap(allTracks.get(i)));
        }
        List<Map<String, Object>> albumMaps = new ArrayList<>();
        if (page == 0) {
            for (int i = 0; i < Math.min(allAlbums.size(), 24); i++) {
                albumMaps.add(JukeboxProtocol.albumToMap(allAlbums.get(i)));
            }
        }

        // Dynamically shrink if titles make envelope approach MAX_FRAME_BYTES (28672)
        while (true) {
            Map<String, Object> fields = new LinkedHashMap<>();
            fields.put("page", page);
            fields.put("totalPages", totalPages);
            fields.put("tracks", trackMaps);
            fields.put("albums", albumMaps);
            try {
                byte[] encoded = JukeboxProtocol.encodeEnvelope("LIBRARY_PAGE", fields);
                player.sendPluginMessage(plugin, JukeboxProtocol.CHANNEL_S2C, encoded);
                return;
            } catch (IllegalArgumentException tooLarge) {
                if (!albumMaps.isEmpty()) {
                    albumMaps.remove(albumMaps.size() - 1);
                } else if (trackMaps.size() > 1) {
                    trackMaps.remove(trackMaps.size() - 1);
                } else {
                    return;
                }
            }
        }
    }

    /**
     * Resolves a wire world reference matching either player.getWorld().getKey().asString() (e.g. "minecraft:overworld")
     * or player.getWorld().getName() (e.g. "world"), with NamespacedKey / Bukkit.getWorld fallbacks.
     */
    static World resolveWorldForPlayer(Player player, String worldRef) {
        if (worldRef == null || worldRef.isBlank()) {
            return null;
        }
        String trimmed = worldRef.trim();
        if (player != null) {
            World pw = player.getWorld();
            if (pw != null && worldMatchesRef(pw, trimmed)) {
                return pw;
            }
        }
        if (Bukkit.getServer() == null) {
            return null;
        }
        NamespacedKey parsedKey = NamespacedKey.fromString(trimmed.toLowerCase(Locale.ROOT));
        if (parsedKey != null) {
            World byKey = Bukkit.getWorld(parsedKey);
            if (byKey != null) {
                return byKey;
            }
        }
        World byName = Bukkit.getWorld(trimmed);
        if (byName != null) {
            return byName;
        }
        for (World w : Bukkit.getWorlds()) {
            if (worldMatchesRef(w, trimmed)) {
                return w;
            }
        }
        return null;
    }

    static boolean worldMatchesRef(World world, String worldRef) {
        if (world == null || worldRef == null || worldRef.isBlank()) {
            return false;
        }
        String trimmed = worldRef.trim();
        NamespacedKey key = world.getKey();
        if (key != null && key.asString().equalsIgnoreCase(trimmed)) {
            return true;
        }
        String name = world.getName();
        return name != null && name.equalsIgnoreCase(trimmed);
    }

    private static boolean isLoopbackPlayer(Player player) {
        InetSocketAddress addr = player.getAddress();
        if (addr == null) return false;
        InetAddress ip = addr.getAddress();
        return ip != null && ip.isLoopbackAddress();
    }

    private static UUID parseUuidOrNull(String raw) {
        if (raw == null || raw.isBlank()) return null;
        try {
            return UUID.fromString(raw.trim());
        } catch (IllegalArgumentException e) {
            return null;
        }
    }

    private final class ServerAuthOracle implements ProtocolAuthRouter.AuthOracle {
        @Override
        public boolean canControlInstance(UUID actorUuid, boolean isAdmin, UUID instanceId) {
            Optional<JukeboxInstance> inst = registry.findById(instanceId);
            return inst.isPresent() && registry.canModify(inst.get(), actorUuid, isAdmin);
        }

        @Override
        public boolean canInteractBlock(UUID actorUuid, boolean isAdmin, String action, String worldName, int x, int y, int z) {
            Player player = playerLookup.apply(actorUuid);
            if (player == null || !player.isOnline()) {
                return false;
            }
            World w = resolveWorldForPlayer(player, worldName);
            if (w == null || !w.equals(player.getWorld())) {
                return false;
            }
            double distSq = player.getLocation().distanceSquared(new Location(w, x + 0.5, y + 0.5, z + 0.5));
            if (distSq > INTERACT_MAX_DIST_SQ) {
                return false;
            }
            if ("OPEN_UI".equals(action)) {
                // Any player in range may open read-only/Others-EQ/Grab UI (with isOwner=false for non-owners)
                return true;
            }
            // TOGGLE_BACKPACK restricted strictly to owner/admin
            Optional<JukeboxInstance> inst = registry.findByBlock(new BlockKey(w.getUID(), x, y, z));
            return inst.isEmpty() || registry.canModify(inst.get(), actorUuid, isAdmin);
        }

        @Override
        public boolean canViewCoverHash(UUID actorUuid, String coverHash) {
            return playbackManager.isCoverVisibleToPlayer(actorUuid, coverHash);
        }

        @Override
        public boolean canGrabTrack(UUID actorUuid, boolean isAdmin, String sessionId, UUID targetOwnerUuid) {
            return playbackManager.canPlayerGrab(actorUuid, sessionId, targetOwnerUuid);
        }
    }
}
