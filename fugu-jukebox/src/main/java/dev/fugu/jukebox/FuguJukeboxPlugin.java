package dev.fugu.jukebox;

import dev.fugu.api.guide.AdventureGuideSignals;
import dev.fugu.api.guide.AdventureGuideSteps;
import dev.fugu.jukebox.cmd.JukeboxCommand;
import dev.fugu.jukebox.cmd.JukeboxFallbackGui;
import dev.fugu.jukebox.config.JukeboxConfig;
import dev.fugu.jukebox.cover.CoverArtService;
import dev.fugu.jukebox.http.StandaloneMediaServer;
import dev.fugu.jukebox.hub.JukeboxHubPanelBridge;
import dev.fugu.jukebox.ingest.CatalogSearchService;
import dev.fugu.jukebox.ingest.YtDlpIngestService;
import dev.fugu.jukebox.net.JukeboxChannelHandler;
import dev.fugu.jukebox.service.BackpackProtectionListener;
import dev.fugu.jukebox.service.BackpackService;
import dev.fugu.jukebox.service.FrozenVillagerRecoveryListener;
import dev.fugu.jukebox.service.JukeboxMapSnapshotBridge;
import dev.fugu.jukebox.service.ListeningRosterService;
import dev.fugu.jukebox.service.MobHeadbangService;
import dev.fugu.jukebox.service.PlaybackManager;
import dev.fugu.jukebox.service.TabAndPlaceholderHook;
import dev.fugu.jukebox.service.VanillaDiscCoordinator;
import dev.fugu.jukebox.service.WorldHologramService;
import dev.fugu.jukebox.store.JukeboxRegistry;
import dev.fugu.jukebox.store.LibraryStore;
import dev.fugu.jukebox.store.QuotaManager;
import org.bukkit.Bukkit;
import org.bukkit.NamespacedKey;
import org.bukkit.World;
import org.bukkit.command.PluginCommand;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.Listener;
import org.bukkit.event.player.PlayerJoinEvent;
import org.bukkit.event.player.PlayerQuitEvent;
import org.bukkit.event.server.PluginEnableEvent;
import org.bukkit.plugin.java.JavaPlugin;
import org.bukkit.scheduler.BukkitTask;

import java.io.IOException;
import java.nio.file.Path;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;

/**
 * Main Paper 26.2 entrypoint for FuguJukebox (B-131 Music Jukebox).
 */
public final class FuguJukeboxPlugin extends JavaPlugin implements Listener {
    private volatile JukeboxConfig jukeboxConfig;
    private LibraryStore libraryStore;
    private JukeboxRegistry registry;
    private QuotaManager quotaManager;
    private CoverArtService coverArtService;
    private YtDlpIngestService ingestService;
    private CatalogSearchService catalogSearchService;
    private VanillaDiscCoordinator discCoordinator;
    private ListeningRosterService rosterService;
    private WorldHologramService hologramService;
    private MobHeadbangService headbangService;
    private PlaybackManager playbackManager;
    private BackpackService backpackService;
    private BackpackProtectionListener protectionListener;
    private JukeboxFallbackGui fallbackGui;
    private JukeboxChannelHandler channelHandler;
    private TabAndPlaceholderHook placeholderHook;
    private StandaloneMediaServer standaloneServer;
    private boolean enableCompleted = false;
    private JukeboxQolQueryBridge qolBridge;
    private boolean qolRegistered;
    private long qolRegistrationGeneration;

    private BukkitTask mainTickTask;
    private BukkitTask flushTask;
    private Runnable hubPanelCleanup;
    private Runnable mapSnapshotCleanup;

    @Override
    public void onEnable() {
        saveDefaultConfig();
        Path dataRoot = getDataFolder().toPath().toAbsolutePath().normalize();
        try {
            this.jukeboxConfig = JukeboxConfig.fromBukkit(getConfig(), dataRoot);
        } catch (IllegalStateException ex) {
            getLogger().severe("FuguJukebox disabled due to invalid configuration: " + ex.getMessage());
            Bukkit.getPluginManager().disablePlugin(this);
            return;
        }

        this.libraryStore = new LibraryStore(
                dataRoot.resolve("data"),
                jukeboxConfig.mediaRoot(),
                jukeboxConfig.mobHeadbangDefault()
        );
        this.registry = new JukeboxRegistry(dataRoot.resolve("data").resolve("jukebox-registry.ndjson"));
        this.quotaManager = new QuotaManager(
                jukeboxConfig.maxJobBytes(),
                jukeboxConfig.maxUserBytes(),
                jukeboxConfig.maxTotalBytes()
        );

        try {
            libraryStore.load();
            registry.load();
        } catch (IOException ex) {
            getLogger().severe("FuguJukebox failed to load persistent stores: " + ex.getMessage());
            Bukkit.getPluginManager().disablePlugin(this);
            return;
        }

        long diskBytes = QuotaManager.measureDirectoryBytesNoFollow(jukeboxConfig.mediaRoot());
        quotaManager.setTotalDiskUsageBaseline(diskBytes, libraryStore.estimatePerUserBytes());

        this.coverArtService = new CoverArtService(libraryStore, getLogger());
        this.discCoordinator = new VanillaDiscCoordinator();
        this.rosterService = new ListeningRosterService();
        this.hologramService = new WorldHologramService(this, jukeboxConfig.hologramEnabled());
        this.headbangService = new MobHeadbangService(
                jukeboxConfig, libraryStore,
                new NamespacedKey(this, MobHeadbangService.PDC_FROZEN_NOAI_KEY));
        this.playbackManager = new PlaybackManager(
                jukeboxConfig,
                libraryStore,
                registry,
                discCoordinator,
                rosterService,
                hologramService,
                headbangService,
                getLogger()
        );
        this.backpackService = new BackpackService(
                this, registry, playbackManager, discCoordinator, hologramService, getLogger()
        );
        this.fallbackGui = new JukeboxFallbackGui(libraryStore, playbackManager, registry, backpackService);
        this.protectionListener = new BackpackProtectionListener(
                this, registry, backpackService, playbackManager, discCoordinator, hologramService
        );
        this.protectionListener.setFallbackGui(fallbackGui);

        try {
            this.ingestService = new YtDlpIngestService(
                    jukeboxConfig,
                    libraryStore,
                    quotaManager,
                    coverArtService,
                    dataRoot.resolve("tmp"),
                    getLogger(),
                    (uid, jobId, state, message, title) -> {
                        if (channelHandler != null) {
                            channelHandler.sendIngestStatus(uid, jobId, state, message, title);
                        }
                    },
                    (uid, tracks, album) -> Bukkit.getScheduler().runTask(this, () -> {
                        Player p = Bukkit.getPlayer(uid);
                        if (p != null && p.isOnline() && channelHandler != null) {
                            channelHandler.sendLibraryPage(p, 0);
                        }
                    })
            );
        } catch (IOException | RuntimeException ex) {
            handleEgressBindFailure(ex);
            return;
        }
        getLogger().info(
                "egressProxy bound host=127.0.0.1 port=" + this.ingestService.egressProxyPort());
        this.ingestService.setDetailedCompletionCallback((uid, tracks, album, autoPlay, instId) -> {
            if (!isEnabled()) {
                return;
            }
            try {
                Bukkit.getScheduler().runTask(this, () -> {
                    Player p = Bukkit.getPlayer(uid);
                    if (p == null || !p.isOnline()) {
                        return;
                    }
                    if (channelHandler != null) {
                        channelHandler.sendLibraryPage(p, 0);
                    }
                    if (autoPlay && playbackManager != null && tracks != null && !tracks.isEmpty()) {
                        if (!p.hasPermission("fugujukebox.use")) {
                            return;
                        }
                        String err = (album != null)
                                ? playbackManager.playAlbum(p, instId, album.albumId(), 0)
                                : playbackManager.playTrack(p, instId, tracks.get(0).trackId());
                        if (!err.isEmpty() && channelHandler != null) {
                            channelHandler.sendToast(p, "warning", err);
                        }
                    }
                });
            } catch (org.bukkit.plugin.IllegalPluginAccessException ignored) {
            }
        });
        this.catalogSearchService = new CatalogSearchService(
                jukeboxConfig,
                ingestService.metadataResolver(),
                ingestService.egressProxy(),
                dataRoot.resolve("tmp").resolve("search"),
                getLogger()
        );
        this.coverArtService.setLoopbackEgressProxyPort(this.ingestService.egressProxyPort());

        if (jukeboxConfig.mediaMode() == JukeboxConfig.MediaMode.STANDALONE) {
            try {
                this.standaloneServer = new StandaloneMediaServer(
                        jukeboxConfig.standaloneBindHost(),
                        jukeboxConfig.standaloneHttpPort(),
                        jukeboxConfig.mediaRoot(),
                        jukeboxConfig.sharedSecret(),
                        jukeboxConfig.deploymentId()
                );
                getLogger().info("FuguJukebox standalone HTTP server listening on port " + standaloneServer.port());
            } catch (IOException ex) {
                getLogger().severe("Failed to start standalone HTTP media server: " + ex.getMessage());
            }
        }

        this.channelHandler = new JukeboxChannelHandler(
                this,
                jukeboxConfig,
                libraryStore,
                registry,
                playbackManager,
                backpackService,
                ingestService,
                coverArtService,
                catalogSearchService,
                () -> standaloneServer != null ? standaloneServer.port() : 0,
                getLogger()
        );
        this.playbackManager.setPacketSender(channelHandler);
        this.backpackService.setPacketSender(channelHandler);
        this.protectionListener.setPacketSender(channelHandler);
        this.fallbackGui.setPacketSender(channelHandler);
        this.channelHandler.register();

        // Sweep any orphaned displays from prior crash
        hologramService.sweepOrphans(Set.of());

        Bukkit.getPluginManager().registerEvents(protectionListener, this);
        Bukkit.getPluginManager().registerEvents(fallbackGui, this);
        Bukkit.getPluginManager().registerEvents(this, this);
        Bukkit.getPluginManager().registerEvents(new FrozenVillagerRecoveryListener(headbangService), this);
        // B-260b: recover marked frozen villagers already loaded at enable time (crash leftovers).
        recoverFrozenVillagersOnEnable();
        Bukkit.getPluginManager().registerEvents(new Listener() {
            @EventHandler
            public void onJoin(PlayerJoinEvent e) {
                if (playbackManager != null) {
                    playbackManager.onPlayerJoin(e.getPlayer());
                }
            }

            @EventHandler
            public void onQuit(PlayerQuitEvent e) {
                if (channelHandler != null) {
                    channelHandler.onPlayerDisconnect(e.getPlayer().getUniqueId());
                }
                if (playbackManager != null) {
                    playbackManager.onPlayerQuit(e.getPlayer().getUniqueId());
                }
            }
        }, this);

        PluginCommand cmd = getCommand("jukebox");
        if (cmd != null) {
            JukeboxCommand executor = new JukeboxCommand(this);
            cmd.setExecutor(executor);
            cmd.setTabCompleter(executor);
        }

        this.placeholderHook = new TabAndPlaceholderHook(this, rosterService, getLogger());
        this.placeholderHook.registerIfAvailable();
        this.hubPanelCleanup = registerHubPanel();
        this.mapSnapshotCleanup = registerMapSnapshotSpi();
        registerQolSpi();

        // 20Hz smooth mob headbang + 10Hz visualizer/hologram/backpack tick on main thread
        final long[] serverTicks = {0L};
        this.mainTickTask = Bukkit.getScheduler().runTaskTimer(this, () -> {
            serverTicks[0]++;
            playbackManager.tickHeadbang20Hz();
            if ((serverTicks[0] & 1L) == 0L) {
                playbackManager.tick10Hz();
                backpackService.tickBackDisplays();
            }
        }, 1L, 1L);

        // Debounced settings flush every 5 seconds
        this.flushTask = Bukkit.getScheduler().runTaskTimerAsynchronously(
                this, () -> libraryStore.flushDirtySettings(), 100L, 100L
        );

        this.enableCompleted = true;
        getLogger().info("FuguJukebox enabled mode=" + jukeboxConfig.mediaMode()
                + " mediaRoot=" + jukeboxConfig.mediaRoot()
                + " deployment=" + jukeboxConfig.deploymentId());
    }

    /** Package-private for tests: logs the bind failure and disables this plugin. */
    void handleEgressBindFailure(Exception ex) {
        getLogger().severe("Failed to start ingest service: " + ex.getMessage());
        String bindReason =
                ex.getMessage() == null || ex.getMessage().isBlank()
                        ? "unknown"
                        : ex.getMessage().replace('\n', ' ').replace('\r', ' ');
        getLogger().severe("egressProxy bind_failed reason=" + bindReason);
        Bukkit.getPluginManager().disablePlugin(this);
    }

    @Override
    public void onDisable() {
        String egressPort = "unavailable";
        String egressCloseReason = enableCompleted ? "plugin_disable" : "enable_abort";
        try {
            unregisterQolSpi();
            if (ingestService != null) {
                try {
                    int capturedPort = ingestService.egressProxyPort();
                    if (capturedPort > 0) {
                        egressPort = String.valueOf(capturedPort);
                    }
                } catch (RuntimeException | LinkageError ignored) {
                    egressPort = "unavailable";
                }
            }
            if (mapSnapshotCleanup != null) {
                try {
                    mapSnapshotCleanup.run();
                } catch (LinkageError | RuntimeException ignored) {
                    // FuguCore API unavailable or cleanup failed; continue disabling.
                } finally {
                    mapSnapshotCleanup = null;
                }
            }
            if (hubPanelCleanup != null) {
                try {
                    hubPanelCleanup.run();
                } catch (LinkageError | RuntimeException ignored) {
                    // FuguCore API unavailable or cleanup failed; continue disabling.
                } finally {
                    hubPanelCleanup = null;
                }
            }
            if (mainTickTask != null) {
                try { mainTickTask.cancel(); } catch (RuntimeException | LinkageError ignored) {
                } finally { mainTickTask = null; }
            }
            if (flushTask != null) {
                try { flushTask.cancel(); } catch (RuntimeException | LinkageError ignored) {
                } finally { flushTask = null; }
            }
            if (placeholderHook != null) {
                try { placeholderHook.unregister(); } catch (RuntimeException | LinkageError ignored) {
                } finally { placeholderHook = null; }
            }
            if (backpackService != null) {
                try { backpackService.shutdown(); } catch (RuntimeException | LinkageError ignored) {
                }
            }
            if (playbackManager != null) {
                try { playbackManager.shutdown(); } catch (RuntimeException | LinkageError ignored) {
                }
            }
            if (headbangService != null) {
                try { headbangService.close(); } catch (RuntimeException | LinkageError ignored) {
                }
            }
            if (hologramService != null) {
                try { hologramService.forceCleanupAllTaggedDisplays(); } catch (RuntimeException | LinkageError ignored) {
                }
            }
            if (channelHandler != null) {
                try { channelHandler.unregister(); } catch (RuntimeException | LinkageError ignored) {
                }
            }
            if (catalogSearchService != null) {
                try { catalogSearchService.close(); } catch (RuntimeException | LinkageError ignored) {
                } finally { catalogSearchService = null; }
            }
            try {
                if (ingestService != null) {
                    ingestService.close();
                }
            } catch (RuntimeException | LinkageError ex) {
                egressCloseReason = "close_error";
                try {
                    getLogger().warning("Failed to close ingest service: " + ex.getMessage());
                } catch (RuntimeException | LinkageError ignored) {
                }
            }
            if (standaloneServer != null) {
                try { standaloneServer.close(); } catch (RuntimeException | LinkageError ignored) {
                } finally { standaloneServer = null; }
            }
            if (libraryStore != null) {
                try { libraryStore.flushAll(); } catch (RuntimeException | LinkageError ignored) {
                }
            }
        } finally {
            ingestService = null;
            enableCompleted = false;
            try {
                java.util.logging.Logger log = getLogger();
                if (log != null) {
                    log.info("egressProxy closed reason=" + egressCloseReason + " port=" + egressPort);
                }
            } catch (RuntimeException | LinkageError ignored) {
            }
        }
    }

    public void reloadJukeboxConfig() {
        reloadConfig();
        Path dataRoot = getDataFolder().toPath().toAbsolutePath().normalize();
        this.jukeboxConfig = JukeboxConfig.fromBukkit(getConfig(), dataRoot);
        if (headbangService != null) { headbangService.reloadConfig(this.jukeboxConfig); }
        if (hologramService != null) {
            hologramService.setEnabled(jukeboxConfig.hologramEnabled());
        }
        if (libraryStore != null) {
            try {
                libraryStore.flushDirtySettings();
                libraryStore.load();
                if (quotaManager != null) {
                    long diskBytes = QuotaManager.measureDirectoryBytesNoFollow(jukeboxConfig.mediaRoot());
                    quotaManager.setTotalDiskUsageBaseline(diskBytes, libraryStore.estimatePerUserBytes());
                }
            } catch (IOException ex) {
                getLogger().warning("Failed to reload jukebox library store: " + ex.getMessage());
            }
        }
    }

    /**
     * B-260b enable-time scan: hands every already-loaded entity of every world to the
     * headbang service's marker recovery. Per-world failures are absorbed so they can
     * never fail plugin enable; the load listener retries on the next chunk load.
     */
    private void recoverFrozenVillagersOnEnable() {
        if (headbangService == null) {
            return;
        }
        try {
            for (World world : Bukkit.getWorlds()) {
                if (world == null) {
                    continue;
                }
                try {
                    headbangService.recoverLoadedEntities(world.getEntities());
                } catch (RuntimeException ignored) {
                    // per-world scan failure: enable continues, load events retry recovery
                }
            }
        } catch (RuntimeException ignored) {
            // world enumeration failure must not fail enable
        }
    }

    /**
     * B-243a softdepend QoL SPI registration with {@code Class.forName}/{@code LinkageError}
     * isolation: any previously registered bridge is unregistered first so re-registration
     * (initial enable and {@link PluginEnableEvent} follow-up) always leaves exactly one
     * registration. The R12 egress-proxy logs in {@code onEnable}/{@code onDisable} are
     * unchanged by this registration.
     */
    private void registerQolSpi() {
        unregisterQolSpi();
        try {
            ClassLoader loader = FuguJukeboxPlugin.class.getClassLoader();
            Class.forName("dev.fugu.api.qol.ProtectedBlockQuerySpi", false, loader);
        } catch (ClassNotFoundException | LinkageError ex) {
            getLogger().info("FuguCore QoL SPI not available; skipping jukebox QoL registration");
            return;
        }
        if (Bukkit.getPluginManager().getPlugin("FuguCore") == null) {
            return;
        }
        try {
            qolBridge = new JukeboxQolQueryBridge(registry, ++qolRegistrationGeneration);
            getServer()
                    .getServicesManager()
                    .register(
                            dev.fugu.api.qol.ProtectedBlockQuerySpi.class,
                            qolBridge,
                            this,
                            org.bukkit.plugin.ServicePriority.Normal);
            qolRegistered = true;
        } catch (LinkageError ex) {
            qolBridge = null;
            qolRegistered = false;
            getLogger().info(
                    "FuguCore QoL SPI linkage unavailable; skipping jukebox QoL registration");
        }
    }

    private void unregisterQolSpi() {
        if (!qolRegistered || qolBridge == null) {
            qolBridge = null;
            qolRegistered = false;
            return;
        }
        try {
            getServer()
                    .getServicesManager()
                    .unregister(dev.fugu.api.qol.ProtectedBlockQuerySpi.class, qolBridge);
        } catch (LinkageError | RuntimeException ignored) {
            // FuguCore API unavailable during shutdown; continue disabling.
        } finally {
            qolBridge = null;
            qolRegistered = false;
        }
    }

    /** Softdepend follow-up: FuguCore enabling after this plugin re-registers the QoL bridge. */
    @EventHandler
    public void onPluginEnable(PluginEnableEvent event) {
        if (event.getPlugin() != null && "FuguCore".equals(event.getPlugin().getName())) {
            registerQolSpi();
        }
    }

    private Runnable registerHubPanel() {
        if (Bukkit.getPluginManager().getPlugin("FuguCore") == null || !isHubPanelApiPresent()) {
            getLogger().info("FuguCore HubPanelProvider not available; skipping jukebox companion panel");
            return null;
        }
        try {
            return JukeboxHubPanelBridge.register(this);
        } catch (LinkageError ex) {
            getLogger().info("FuguCore HubPanelProvider linkage unavailable; skipping jukebox companion panel");
            return null;
        }
    }

    private static boolean isHubPanelApiPresent() {
        ClassLoader loader = FuguJukeboxPlugin.class.getClassLoader();
        try {
            Class.forName("dev.fugu.api.hub.HubPanelProvider", false, loader);
            Class.forName("dev.fugu.api.hub.HubPanelRequest", false, loader);
            Class.forName("dev.fugu.api.hub.HubPanelView", false, loader);
            return true;
        } catch (ClassNotFoundException | LinkageError ex) {
            return false;
        }
    }

    private Runnable registerMapSnapshotSpi() {
        if (Bukkit.getPluginManager().getPlugin("FuguCore") == null || !isMapSnapshotSpiPresent()) {
            getLogger().info("FuguCore JukeboxMapSnapshotSpi not available; skipping map snapshot SPI");
            return null;
        }
        try {
            return JukeboxMapSnapshotBridge.register(
                    this, playbackManager, libraryStore, this::jukeboxConfig
            );
        } catch (LinkageError ex) {
            getLogger().info("FuguCore JukeboxMapSnapshotSpi linkage unavailable; skipping map snapshot SPI");
            return null;
        }
    }

    private static boolean isMapSnapshotSpiPresent() {
        ClassLoader loader = FuguJukeboxPlugin.class.getClassLoader();
        try {
            Class.forName("dev.fugu.api.map.JukeboxMapSnapshotSpi", false, loader);
            return true;
        } catch (ClassNotFoundException | LinkageError ex) {
            return false;
        }
    }

    public boolean openUiForPlayer(Player player, String tab) {
        if (player == null || !player.isOnline()) {
            return false;
        }
        String normalizedTab = JukeboxCommand.normalizeUiTab(tab);
        Optional<JukeboxRegistry.JukeboxInstance> carried = registry != null
                ? registry.findCarriedByOwner(player.getUniqueId())
                : Optional.empty();
        UUID instId = carried.map(JukeboxRegistry.JukeboxInstance::instanceId).orElse(null);
        if (channelHandler != null && channelHandler.hasCompletedHello(player.getUniqueId())) {
            channelHandler.sendOpenUi(player, instId, player.getUniqueId(), true, normalizedTab);
            channelHandler.sendLibraryPage(player, 0);
            if (playbackManager != null) {
                playbackManager.sendNearbyPlaying(player);
                playbackManager.sendSyncTargets(player);
                playbackManager.sendCurrentSyncState(player);
            }
            try {
                AdventureGuideSignals.markStep(player, AdventureGuideSteps.CH6_JUKEBOX);
            } catch (Throwable ignored) {
                // guide is optional; never affect the primary action
            }
            return true;
        }
        if (fallbackGui != null) {
            fallbackGui.openMain(player, instId);
            try {
                AdventureGuideSignals.markStep(player, AdventureGuideSteps.CH6_JUKEBOX);
            } catch (Throwable ignored) {
                // guide is optional; never affect the primary action
            }
            return true;
        }
        return false;
    }

    public JukeboxConfig jukeboxConfig() { return jukeboxConfig; }
    public LibraryStore libraryStore() { return libraryStore; }
    public JukeboxRegistry registry() { return registry; }
    public QuotaManager quotaManager() { return quotaManager; }
    public CoverArtService coverArtService() { return coverArtService; }
    public YtDlpIngestService ingestService() { return ingestService; }
    public boolean isEnableCompleted() { return enableCompleted; }
    public CatalogSearchService catalogSearchService() { return catalogSearchService; }
    public VanillaDiscCoordinator discCoordinator() { return discCoordinator; }
    public ListeningRosterService rosterService() { return rosterService; }
    public WorldHologramService hologramService() { return hologramService; }
    public MobHeadbangService headbangService() { return headbangService; }
    public PlaybackManager playbackManager() { return playbackManager; }
    public BackpackService backpackService() { return backpackService; }
    public JukeboxFallbackGui fallbackGui() { return fallbackGui; }
    public JukeboxChannelHandler channelHandler() { return channelHandler; }
}
