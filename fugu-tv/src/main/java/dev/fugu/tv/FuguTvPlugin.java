package dev.fugu.tv;

import dev.fugu.api.control.ControlPlaneService;
import dev.fugu.api.currency.CurrencyService;
import dev.fugu.api.economy.ItemTradeLogService;
import dev.fugu.api.entitlement.EntitlementService;
import dev.fugu.api.operation.OperationAuthorizationService;
import dev.fugu.api.operation.OperationService;
import dev.fugu.api.trader.TraderEquipmentProvider;
import dev.fugu.api.trader.TraderEquipmentService;
import dev.fugu.api.trader.TraderStateService;
import dev.fugu.contracts.control.ControlContext;
import dev.fugu.tv.config.DbOpenMode;
import dev.fugu.tv.config.DispatchGate;
import dev.fugu.tv.config.EvidenceReceipts;
import dev.fugu.tv.config.LaunchIntentResolver;
import dev.fugu.tv.config.LifecycleState;
import dev.fugu.tv.config.RecoveryClassifier;
import dev.fugu.tv.config.ShutdownWinner;
import dev.fugu.tv.config.StartupRecoveryPhase;
import dev.fugu.tv.config.TvBuildMetadata;
import dev.fugu.tv.config.TvExecutorFactory;
import dev.fugu.tv.config.TvPluginConfig;
import dev.fugu.tv.catalog.TvCatalogService;
import dev.fugu.tv.catalog.TvPublicHistoryStore;
import dev.fugu.tv.cmd.TvCommand;
import dev.fugu.tv.cmd.TvVerifyDelegate;
import dev.fugu.tv.core.furniture.TvFacing;
import dev.fugu.tv.core.furniture.TvFurnitureGeometry;
import dev.fugu.tv.core.furniture.TvFurnitureSpec;
import dev.fugu.tv.core.furniture.TvMountType;
import dev.fugu.tv.core.furniture.TvSizeType;
import dev.fugu.tv.db.TvDatabase;
import dev.fugu.tv.db.TvDbWriter;
import dev.fugu.tv.furniture.PendingCellBarrier;
import dev.fugu.tv.furniture.TvFurnitureManager;
import dev.fugu.tv.furniture.TvItems;
import dev.fugu.tv.furniture.TvPlayerdataSaveVerifier;
import dev.fugu.tv.furniture.TvProtectionAuthSnapshot;
import dev.fugu.tv.furniture.TvSpatialLockIndex;
import dev.fugu.tv.hub.TvHubPanelBridge;
import dev.fugu.tv.hub.TvHubPanelProvider;
import dev.fugu.tv.net.TvChannelHandler;
import dev.fugu.tv.net.TvInteractionHandler;
import dev.fugu.tv.net.TvSubscriptionManager;
import dev.fugu.tv.pack.TvResourcePackBridge;
import dev.fugu.tv.playback.TvActorSessionRegistry;
import dev.fugu.tv.playback.TvPlaybackManager;
import dev.fugu.tv.purchase.TvEconomyBridge;
import dev.fugu.tv.purchase.TvEquipmentProvider;
import dev.fugu.tv.purchase.TvPurchaseService;
import dev.fugu.tv.purchase.TvTraderPurchaseBridge;
import dev.fugu.tv.purchase.TvTraderUnlockBridge;
import dev.fugu.tv.purchase.TvVerifyExtension;
import java.io.IOException;
import java.lang.reflect.Constructor;
import java.lang.reflect.Method;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Properties;
import java.util.ServiceLoader;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Future;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import java.util.concurrent.locks.ReentrantLock;
import java.util.jar.JarFile;
import java.util.function.BooleanSupplier;
import java.util.function.Supplier;
import org.bukkit.Bukkit;
import org.bukkit.command.PluginCommand;
import org.bukkit.entity.Player;
import org.bukkit.plugin.RegisteredServiceProvider;
import org.bukkit.plugin.ServicePriority;
import org.bukkit.plugin.java.JavaPlugin;
import org.bukkit.scheduler.BukkitTask;

/**
 * FuguTV Wave 2A plugin entry (Lane B2 + Lane B3-Code final wiring). Playback,
 * subscription, catalog, command, hub and resource-pack components are created
 * and interconnected in {@link #onEnable}; the verify-only components are
 * bound exclusively through reflection so this class carries no direct type
 * reference to them (constant-pool isolation between the general and verify
 * JARs). In the general JAR no verify delegate is bound and
 * {@code /tv verify ...} is refused immediately with no charge.
 */
public final class FuguTvPlugin extends JavaPlugin {

    public record AdminStatusSnapshot(
            String bootInstanceId, String launchNonce, String releaseChannel, boolean verifyHarnessCompiled,
            String dbMode, StartupRecoveryPhase startupRecoveryPhase, LifecycleState shutdownPhase,
            ShutdownWinner shutdownWinner, int unresolvedCoreCallsRemaining, int trackedActiveOpsRemaining,
            Map<String, Boolean> effectiveFeatures, Map<String, Long> persistedCasReservations,
            TvEconomyBridge.BootApiInvocations bootApiInvocations, DispatchGate.FrozenSnapshot frozen) {}

    private TvBuildMetadata metadata;
    private TvPluginConfig config;
    private String bootInstanceId;
    private DispatchGate gate;
    private LaunchIntentResolver.Resolution resolution;
    private TvDatabase database;
    private TvDbWriter dbWriter;
    private java.util.concurrent.ThreadPoolExecutor coreIo;
    private java.util.concurrent.ThreadPoolExecutor evidenceIo;
    private TvItems items;
    private TvSpatialLockIndex spatialIndex;
    private PendingCellBarrier pendingBarrier;
    private TvFurnitureManager furnitureManager;
    private TvEconomyBridge economyBridge;
    private TvTraderUnlockBridge traderBridge;
    private TvPurchaseService purchaseService;
    private TvVerifyExtension verifyExtension;
    private TvCatalogService catalogService;
    private TvPlaybackManager playbackManager;
    private TvActorSessionRegistry actorRegistry;
    private TvSubscriptionManager subscriptionManager;
    private TvChannelHandler channelHandler;
    private TvInteractionHandler interactionHandler;
    private TvCommand tvCommand;
    private TvHubPanelProvider hubPanelProvider;
    private Runnable hubUnregister;
    private TvEquipmentProvider equipmentProvider;
    private volatile boolean equipmentProviderRegistered;
    private TvTraderPurchaseBridge traderPurchaseBridge;
    private TvPublicHistoryStore publicHistoryStore;
    private final ConcurrentHashMap<UUID, Integer> activeTvCountCache = new ConcurrentHashMap<>();
    private final Set<UUID> activeTvCountRefreshInFlight = ConcurrentHashMap.newKeySet();
    private TvResourcePackBridge resourcePackBridge;
    /** Reflection-only handle to the verify gate; deliberately typed as Object (no direct verify type reference). */
    private Object verifyGate;
    private BukkitTask autoAdvanceTask;
    private final AtomicReference<StartupRecoveryPhase> startupPhase =
            new AtomicReference<>(StartupRecoveryPhase.BOOTING_LOCKED);
    private final CountDownLatch startupRecoveryDone = new CountDownLatch(1);
    private final ReentrantLock shutdownPublishLock = new ReentrantLock();
    private volatile Thread shutdownDrainThread;
    private volatile String receiptAPath = "";
    private volatile String receiptASha256 = "";
    private volatile boolean dbOpened;
    private final Map<String, String> approvedPluginDigests = new ConcurrentHashMap<>();
    private final Map<String, TvProtectionAuthSnapshot.RegionQuery> protectionProviders = new ConcurrentHashMap<>();
    private volatile Map<String, Long> cachedCasReservations = Map.of();
    private volatile List<RecoveryClassifier.TableCounts> cachedClassificationCounts = List.of();
    private volatile String cachedPipeToken = "";
    private volatile long cachedPipeTokenAtMs;
    private final AtomicBoolean pipeRefreshInFlight = new AtomicBoolean(false);
    private final AtomicInteger statusRefreshTicks = new AtomicInteger();

    @Override
    public void onEnable() {
        metadata = TvBuildMetadata.load();
        saveDefaultConfig();
        config = TvPluginConfig.fromFileConfiguration(getConfig());
        bootInstanceId = UUID.randomUUID().toString();
        gate = new DispatchGate(bootInstanceId);
        items = new TvItems();
        spatialIndex = new TvSpatialLockIndex();
        pendingBarrier = new PendingCellBarrier();
        dbWriter = new TvDbWriter();
        coreIo = TvExecutorFactory.createCoreIo();
        evidenceIo = TvExecutorFactory.createEvidenceIo();

        Path stageDir = resolveStageDir();
        Path dataDir = getDataFolder().toPath();
        resolution = LaunchIntentResolver.resolve(stageDir, dataDir, metadata,
                config.verifyHarnessConfigEnabled(), mapEnv());
        DbOpenMode mode = resolution.mode();
        getLogger().info("FuguTv boot channel=" + metadata.releaseChannel()
                + " verifyCompiled=" + metadata.verifyHarnessCompiled()
                + " dbMode=" + mode.dbMode() + " reason=" + resolution.reason());

        loadVerifyExtension();
        economyBridge = new TvEconomyBridge(this::coreServices,
                () -> Bukkit.getPluginManager().getPlugin("FuguCore"));
        traderBridge = TvTraderUnlockBridge.fromBukkit(() -> {
            TvEconomyBridge.Services s = coreServices();
            return s == null ? null : s.trader();
        });
        // Wave 2B (B-234b-2 §2.5/§2.2): B-238 purchase delegation and the
        // equipment catalog provider. Both resolve their collaborators lazily
        // through suppliers, so a missing TraderEquipmentService /
        // OperationAuthorizationService stays fail-closed inside the bridge
        // instead of breaking startup.
        traderPurchaseBridge = new TvTraderPurchaseBridge(
                () -> config,
                this::verifyHarnessCompiledFailClosed,
                this::purchaseOperationalGate,
                economyBridge::adoptedContextIfActive,
                () -> service(TraderEquipmentService.class),
                () -> service(OperationAuthorizationService.class),
                System::currentTimeMillis);
        equipmentProvider = new TvEquipmentProvider(
                () -> config,
                this::verifyHarnessCompiledFailClosed,
                this::purchaseOperationalGate);
        // Not published yet: purchase surfaces are only exposed once startup
        // recovery reaches READY_NORMAL (see finishStartup), so the registry
        // never caches an empty pre-ready catalog snapshot.
        computeApprovedPluginDigestsAsync();

        furnitureManager = new TvFurnitureManager(this, items, spatialIndex, pendingBarrier,
                () -> database, dbWriter, evidenceIo, coreIo, gate,
                startupPhase::get, () -> config, bootInstanceId, this::captureProtection);
        furnitureManager.setVerifyCompiledSupplier(() -> metadata.verifyHarnessCompiled());

        // ---- Lane B3-Code final wiring (playback/net/catalog/cmd/hub/pack) ----
        // Wave 2B (§2.7): shared public-history store. The catalog reads only
        // the store's writer-warmed in-memory snapshot (no database supplier);
        // the snapshot is warmed on tv-db-writer after the DB opens below.
        publicHistoryStore = new TvPublicHistoryStore();
        catalogService = new TvCatalogService(
                TvCatalogService.APPROVED_LOCAL_PRESETS,
                publicHistoryStore,
                () -> config != null && metadata != null
                        && config.effectiveEnabled(TvPluginConfig.Feature.PUBLIC_HISTORY,
                                metadata.verifyHarnessCompiled()),
                () -> config == null ? TvPublicHistoryStore.DEFAULT_MAX_ENTRIES
                        : config.publicHistoryMaxEntries(),
                () -> config == null ? TvPublicHistoryStore.DEFAULT_RETENTION_DAYS
                        : config.publicHistoryRetentionDays(),
                System::currentTimeMillis);
        actorRegistry = new TvActorSessionRegistry();
        playbackManager = new TvPlaybackManager(() -> database, dbWriter,
                config.queueMaxTotal(), config.queueMaxPerNonOwner(),
                () -> resolution != null && resolution.mode().isReadOnly());
        actorRegistry.setInvalidationSink(playbackManager);
        playbackManager.setDispatchGate(gate);
        playbackManager.setPublicHistory(publicHistoryStore, () -> config,
                this::verifyHarnessCompiledFailClosed);
        actorRegistry.setControlRadiusBlocks(config.interactionMaxControlRadiusBlocks());
        furnitureManager.setLeaseInvalidator(uuid -> actorRegistry.invalidateLease(uuid));
        subscriptionManager = new TvSubscriptionManager(playbackManager, actorRegistry, catalogService,
                TvChannelHandler.outgoingSender(this),
                uuid -> {
                    Player online = Bukkit.getPlayer(uuid);
                    return online == null ? null : new TvChannelHandler.BukkitPlayerView(online);
                },
                (uuid, message) -> {
                    Player online = Bukkit.getPlayer(uuid);
                    if (online != null && online.isOnline()) {
                        online.sendMessage(message);
                    }
                },
                System::currentTimeMillis,
                this::runOnMainTask);
        subscriptionManager.setDispatchGate(gate);
        subscriptionManager.setQuitCleanup(this::clearPlayerCachesOnQuit);
        // The purchase bridge is attached only at READY_NORMAL (in finishStartup).
        subscriptionManager.setRadii(config.nearbyRadiusBlocks(),
                config.interactionMaxControlRadiusBlocks());
        subscriptionManager.setCommandWatchClearedListener(uuid -> {
            if (furnitureManager != null) {
                furnitureManager.clearWatchTarget(uuid);
            }
        });
        channelHandler = new TvChannelHandler(this, subscriptionManager);
        // B-280: right-click TV interaction channels (separate from the 7 TvChannelHandler channels).
        interactionHandler = new TvInteractionHandler(this, playbackManager, subscriptionManager, gate,
                () -> startupPhase.get() == StartupRecoveryPhase.READY_NORMAL);
        tvCommand = TvCommand.fromPlugin(this, playbackManager, subscriptionManager, actorRegistry, catalogService);
        bindVerifyComponentsReflectively();
        resourcePackBridge = TvResourcePackBridge.fromBukkit();
        hubPanelProvider = new TvHubPanelProvider(
                () -> config,
                this::verifyHarnessCompiledFailClosed,
                this::purchaseOperationalGate,
                traderPurchaseBridge,
                traderBridge::isBlocksUnlockedAsync,
                this::activeTvCount);
        // Registered only at READY_NORMAL (in finishStartup, below).
        Bukkit.getPluginManager().registerEvents(subscriptionManager, this);
        channelHandler.registerChannels();
        interactionHandler.registerChannels();
        PluginCommand tv = getCommand("tv");
        if (tv != null) {
            tv.setExecutor(tvCommand);
            // TvCommand implements CommandExecutor only; supply the tab-completion
            // side through a small adapter delegating to the subcommand table.
            tv.setTabCompleter((sender, command, label, args) -> completeTvArgs(args));
        }
        if (mode != DbOpenMode.FAIL_CLOSED_DO_NOT_OPEN && !mode.isReadOnly()) {
            // Known-duration auto-advance driver (design trigger 13). Never scheduled
            // in the read-only restart-check mode (no writes, no auto-advance there).
            autoAdvanceTask = Bukkit.getScheduler().runTaskTimer(this, () -> {
                if (startupPhase.get() == StartupRecoveryPhase.READY_NORMAL && subscriptionManager != null) {
                    subscriptionManager.tickAutoAdvance(System.currentTimeMillis());
                }
                // Periodic async status-cache refresh (never a synchronous DB query on main).
                if (statusRefreshTicks.incrementAndGet() % 100 == 0) {
                    refreshStatusCacheAsync();
                }
            }, 20L, 20L);
        }

        if (mode == DbOpenMode.FAIL_CLOSED_DO_NOT_OPEN) {
            gate.setMutationsPaused(true);
            startupPhase.set(StartupRecoveryPhase.FAILED_CLOSED);
            Bukkit.getPluginManager().registerEvents(furnitureManager, this);
            submitBootIdentity(StartupRecoveryPhase.FAILED_CLOSED);
            startupRecoveryDone.countDown();
            getLogger().severe("FuguTv FAIL_CLOSED_DO_NOT_OPEN: " + resolution.reason());
            return;
        }

        try {
            Path dbFile = dataDir.resolve("tv.db");
            database = mode.isReadOnly()
                    ? TvDatabase.openReadOnlyImmutable(dbFile, metadata.verifyHarnessCompiled())
                    : TvDatabase.openRw(dbFile, metadata.verifyHarnessCompiled());
            dbOpened = true;
        } catch (Exception e) {
            gate.setMutationsPaused(true);
            startupPhase.set(StartupRecoveryPhase.FAILED_CLOSED);
            Bukkit.getPluginManager().registerEvents(furnitureManager, this);
            submitBootIdentity(StartupRecoveryPhase.FAILED_CLOSED);
            startupRecoveryDone.countDown();
            getLogger().severe("FuguTv DB open failed: " + e.getMessage());
            return;
        }

        // No external purchase surface is published here: the B-238 equipment
        // provider, the FTC1 purchase bridge and the /menu panel are only
        // exposed from finishStartup once recovery reaches READY_NORMAL
        // (patrol P0/P1). Publishing at BOOTING_LOCKED would let the trader
        // registry cache an empty catalog snapshot forever, and publishing
        // before recovery would leak surfaces on READY_READONLY /
        // FAILED_CLOSED exits. Only the internal public-history snapshot is
        // warmed here (writer thread, not an external publication).
        refreshPublicHistoryCacheAsync();

        if (!mode.isReadOnly()) {
            purchaseService = new TvPurchaseService(database, dbWriter, gate, economyBridge,
                    this::verifyGateValidMainBounded);
            furnitureManager.setPickupDispatcher(
                    opId -> purchaseService.deliverPickupMail(opId, buildPickupAuth(opId), false,
                            economyBridge.adoptedContextIfActive().orElse(null)),
                    () -> buildPickupAuth(null),
                    () -> economyBridge.adoptedContextIfActive().orElse(null));
        }
        Bukkit.getPluginManager().registerEvents(furnitureManager, this);
        dbWriter.submit((Runnable) this::runStartupRecovery);
    }

    private TvEconomyBridge.Services coreServices() {
        return new TvEconomyBridge.Services(
                service(CurrencyService.class), service(OperationService.class),
                service(EntitlementService.class), service(ControlPlaneService.class),
                service(TraderStateService.class), service(ItemTradeLogService.class));
    }

    private <T> T service(Class<T> type) {
        try {
            RegisteredServiceProvider<T> reg = Bukkit.getServicesManager().getRegistration(type);
            return reg == null ? null : reg.getProvider();
        } catch (Throwable e) {
            return null;
        }
    }

    /**
     * Wave 2B operational (purchase) gate: true only in READY_NORMAL with a
     * RUNNING, unpaused, non-emergency dispatch gate, a writable (non
     * read-only, non fail-closed) launch mode, and an opened database.
     * Every other state — including any thrown exception — is fail-closed.
     * Supplied to the equipment provider, purchase bridge and hub panel.
     */
    private boolean purchaseOperationalGate() {
        try {
            return isPurchaseOperational(startupPhase.get(), gate, resolution, database);
        } catch (Throwable e) {
            return false;
        }
    }

    /**
     * Static core of {@link #purchaseOperationalGate()}, package-private for
     * the shutdown test. All conditions must hold; nulls fail closed.
     */
    static boolean isPurchaseOperational(StartupRecoveryPhase phase, DispatchGate gate,
            LaunchIntentResolver.Resolution resolution, TvDatabase database) {
        if (phase != StartupRecoveryPhase.READY_NORMAL) {
            return false;
        }
        if (gate == null || database == null || resolution == null) {
            return false;
        }
        DbOpenMode mode = resolution.mode();
        if (mode == null || mode.isReadOnly() || mode == DbOpenMode.FAIL_CLOSED_DO_NOT_OPEN) {
            return false;
        }
        return gate.lifecycleState() == LifecycleState.RUNNING
                && !gate.mutationsPaused()
                && !gate.isEmergencyDisableTriggered();
    }

    /**
     * Verify-compiled flag for the Wave 2B components with fail-closed
     * unknown handling: a null metadata is reported as verify-compiled
     * ({@code true}), so purchase/public-history {@code effectiveEnabled}
     * checks stay OFF instead of falling back to general-JAR treatment.
     */
    private boolean verifyHarnessCompiledFailClosed() {
        return verifyCompiledOrFailClosed(metadata);
    }

    /** Static core of {@link #verifyHarnessCompiledFailClosed()}, package-private for tests. */
    static boolean verifyCompiledOrFailClosed(TvBuildMetadata meta) {
        return meta == null || meta.verifyHarnessCompiled();
    }

    /**
     * Quit cleanup wired into {@code TvSubscriptionManager.setQuitCleanup}:
     * drops the hub panel's pending quote state and this player's cached
     * ACTIVE-TV count. Null-safe and exception-safe (quit processing in the
     * manager also guards throwables, but the caches must not leak on throw).
     */
    private void clearPlayerCachesOnQuit(UUID playerId) {
        if (playerId == null) {
            return;
        }
        try {
            if (hubPanelProvider != null) {
                hubPanelProvider.clearPlayer(playerId);
            }
        } catch (Throwable ignored) {
            // best-effort quit cleanup
        }
        activeTvCountCache.remove(playerId);
        activeTvCountRefreshInFlight.remove(playerId);
    }

    /**
     * Warms the public-history in-memory snapshot on tv-db-writer after the
     * DB opened, so pre-existing history rows appear in {@code homeViews}
     * from the first read instead of only after the next playback record.
     * Submitted ahead of startup recovery; a rejection or DB failure leaves
     * the previous (empty) snapshot intact.
     */
    private void refreshPublicHistoryCacheAsync() {
        TvPublicHistoryStore store = publicHistoryStore;
        TvDatabase db = database;
        TvDbWriter writer = dbWriter;
        if (store == null || db == null || writer == null || !writer.isAccepting()) {
            return;
        }
        int maxEntries = config == null ? TvPublicHistoryStore.DEFAULT_MAX_ENTRIES
                : config.publicHistoryMaxEntries();
        try {
            writer.submit(() -> {
                warmPublicHistoryCache(store, db, maxEntries);
                return null;
            });
        } catch (RejectedExecutionException ignored) {
            // writer already stopping: snapshot stays cold, shelf shows presets only
        }
    }

    /** Static core of the cache warm-up, package-private for the shutdown test. Null-safe, never throws. */
    static void warmPublicHistoryCache(TvPublicHistoryStore store, TvDatabase db, int maxEntries) {
        if (store == null || db == null) {
            return;
        }
        try {
            store.refreshCache(db, maxEntries);
        } catch (Throwable ignored) {
            // previous snapshot stays intact (refreshCache swaps only on success)
        }
    }

    /**
     * Registers the B-238 equipment provider with the same normal-priority
     * ServicesManager pattern as the hub panel bridge. A registration failure
     * is logged and leaves the provider unregistered (fail-closed: no catalog
     * snapshot can appear) without breaking the rest of startup.
     */
    private void registerEquipmentProvider() {
        TvEquipmentProvider provider = equipmentProvider;
        if (provider == null || equipmentProviderRegistered) {
            return;
        }
        try {
            Bukkit.getServicesManager().register(TraderEquipmentProvider.class, provider, this, ServicePriority.Normal);
            equipmentProviderRegistered = true;
        } catch (Throwable e) {
            equipmentProviderRegistered = false;
            getLogger().warning("FuguTv TraderEquipmentProvider registration unavailable (fail-closed): "
                    + e.getClass().getSimpleName());
        }
    }

    /**
     * Unregisters the equipment provider exactly once and only when it was
     * actually registered, so enable-failure and partial-startup paths stay
     * double-unregister safe. Called from {@link #shutdownLaneB3Components()},
     * which {@code onDisable} invokes first.
     */
    private void shutdownEquipmentProviderRegistration() {
        TvEquipmentProvider provider = equipmentProvider;
        if (provider == null || !equipmentProviderRegistered) {
            equipmentProviderRegistered = false;
            return;
        }
        equipmentProviderRegistered = false;
        unregisterEquipmentProvider(provider);
    }

    /**
     * Static core of the equipment-provider unregister, package-private for
     * the shutdown test ({@code FuguTvPlugin} itself cannot be constructed
     * outside a Paper classloader). Null-safe and exception-safe: any
     * ServicesManager failure during shutdown is swallowed best-effort.
     */
    static void unregisterEquipmentProvider(TraderEquipmentProvider provider) {
        if (provider == null) {
            return;
        }
        try {
            Bukkit.getServicesManager().unregister(TraderEquipmentProvider.class, provider);
        } catch (Throwable ignored) {
            // best-effort unregister during disable
        }
    }

    /**
     * ACTIVE TV count for the {@code /menu} panel (Wave 2B §2.6). The hub
     * handler invokes providers from a main-thread task and {@link TvDatabase}
     * reads are synchronized against the single tv-db-writer, so this never
     * queries synchronously on the calling thread: it serves the last
     * writer-refreshed value (0 until the first refresh lands) and schedules
     * a stale-while-revalidate refresh on tv-db-writer, mirroring
     * {@link #refreshStatusCacheAsync()}. The count is display-only; the
     * authoritative 3-TV limit is still enforced at placement time on the
     * writer thread inside {@code TvFurnitureManager}.
     */
    private int activeTvCount(UUID playerId) {
        if (playerId == null) {
            return 0;
        }
        Integer cached = activeTvCountCache.get(playerId);
        refreshActiveTvCountAsync(playerId);
        return cached == null ? 0 : cached;
    }

    /** Writer-thread refresh behind {@link #activeTvCount(UUID)}; deduped per player while in flight. */
    private void refreshActiveTvCountAsync(UUID playerId) {
        TvDatabase db = database;
        TvDbWriter writer = dbWriter;
        if (db == null || writer == null || playerId == null || !writer.isAccepting()) {
            return;
        }
        if (gate != null && gate.dbClosingOrClosed()) {
            return;
        }
        if (!activeTvCountRefreshInFlight.add(playerId)) {
            return;
        }
        try {
            writer.submit(() -> {
                try {
                    activeTvCountCache.put(playerId, queryActiveTvCount(db, playerId));
                } finally {
                    activeTvCountRefreshInFlight.remove(playerId);
                }
                return null;
            });
        } catch (RejectedExecutionException ignored) {
            activeTvCountRefreshInFlight.remove(playerId);
        }
    }

    /**
     * Direct ACTIVE-count query for one owner. Runs only on the tv-db-writer
     * (via {@link #refreshActiveTvCountAsync(UUID)}); package-private static
     * for the shutdown test. Null database/player and any DB failure fail
     * closed to 0 instead of throwing onto the hub read path.
     */
    static int queryActiveTvCount(TvDatabase db, UUID playerId) {
        if (db == null || playerId == null) {
            return 0;
        }
        try {
            long count = db.queryLong(
                    "SELECT COUNT(DISTINCT tv_id) FROM tv_installations WHERE owner_uuid=? AND state='ACTIVE'",
                    playerId.toString());
            if (count <= 0L) {
                return 0;
            }
            return count > Integer.MAX_VALUE ? Integer.MAX_VALUE : (int) count;
        } catch (Exception e) {
            return 0;
        }
    }

    private void loadVerifyExtension() {
        try {
            for (TvVerifyExtension ext : ServiceLoader.load(TvVerifyExtension.class, getClass().getClassLoader())) {
                verifyExtension = ext;
                break;
            }
        } catch (Throwable ignored) {
            verifyExtension = null;
        }
    }

    /**
     * Production verify-gate check unified on the bounded async path: the Impl's
     * {@code gateValidForPhaseAsync} runs on tv-evidence-io (pipe read on a disposable
     * daemon inside the gate, 2,000ms-bounded) and the future carries an explicit
     * {@code orTimeout(EVIDENCE_IO_DEADLINE_MS)}. Invoked reflectively so this class
     * keeps zero constant-pool reference to verify-package types; any failure is
     * fail-closed false. Callers run on tv-core-io / writer threads, never main.
     */
    private boolean verifyGateValidMainBounded() {
        TvVerifyExtension ext = verifyExtension;
        if (ext == null || evidenceIo == null) {
            return false;
        }
        try {
            Method async = ext.getClass().getMethod("gateValidForPhaseAsync",
                    ExecutorService.class, String.class);
            Object future = async.invoke(ext, evidenceIo, "main");
            if (future instanceof CompletableFuture<?> cf) {
                Object result = cf.orTimeout(TvExecutorFactory.EVIDENCE_IO_DEADLINE_MS, TimeUnit.MILLISECONDS)
                        .get(TvExecutorFactory.EVIDENCE_IO_DEADLINE_MS, TimeUnit.MILLISECONDS);
                return Boolean.TRUE.equals(result);
            }
        } catch (Throwable ignored) {
            // fail-closed: no synchronous fallback gate check on any production path
        }
        return false;
    }

    // ---------------- verify-JAR reflective binding (constant-pool isolated) ----------------

    /**
     * Binds the verify-only gate and command handler through reflection only.
     * This class (shipped in the general JAR) must never import or directly
     * reference a verify-package type in bytecode; every touch goes through
     * {@code Class.forName} / {@code Method} / {@code Constructor}. When no
     * {@link TvVerifyExtension} implementation was detected (general JAR) this
     * is a no-op and the verify delegate stays null, so {@code /tv verify ...}
     * is refused immediately with no charge and no DB write. Any reflective
     * failure also leaves the delegate unbound (fail-closed).
     */
    private void bindVerifyComponentsReflectively() {
        if (verifyExtension == null || tvCommand == null) {
            return;
        }
        try {
            ClassLoader loader = getClass().getClassLoader();
            Class<?> gateClass = Class.forName(
                    "dev.fugu.tv.verify.gate.VerifyEphemeralPurchaseGate", true, loader);
            Constructor<?> gateCtor = gateClass.getConstructor(TvBuildMetadata.class, BooleanSupplier.class);
            Object gate = gateCtor.newInstance(metadata,
                    (BooleanSupplier) () -> config != null && config.verifyHarnessConfigEnabled());
            verifyGate = gate;
            // Warm the own-JAR SHA-256 exactly once on tv-evidence-io at startup so no
            // later validation (least of all on the main thread) re-reads the JAR.
            try {
                if (evidenceIo != null) {
                    evidenceIo.submit(() -> {
                        try {
                            gateClass.getMethod("precomputeOwnJarSha").invoke(gate);
                        } catch (Throwable ignored) {
                            // lazy once-only computation remains as fallback
                        }
                        return null;
                    });
                }
            } catch (RejectedExecutionException ignored) {
                // lazy once-only computation remains as fallback
            }
            Class<?> inputsClass = Class.forName(gateClass.getName() + "$Inputs", true, loader);
            Class<?> portsClass = Class.forName(gateClass.getName() + "$Ports", true, loader);
            Constructor<?> inputsCtor = inputsClass.getConstructor(String.class, String.class, Path.class,
                    Path.class, Path.class, portsClass, String.class, byte[].class, String.class, boolean.class,
                    String.class, String.class, boolean.class, boolean.class);
            Constructor<?> portsCtor = portsClass.getConstructor(int.class, int.class);
            int serverPort = verifyServerPort();
            int rconPort = verifyRconPort();
            Supplier<Object> inputsSupplier = () -> buildVerifyGateInputs(
                    gateClass, inputsCtor, portsCtor, serverPort, rconPort);
            Method bindGate = verifyExtension.getClass().getMethod("bindGate", gateClass, Supplier.class);
            bindGate.invoke(verifyExtension, gate, inputsSupplier);
            Class<?> handlerClass = Class.forName(
                    "dev.fugu.tv.verify.cmd.TvVerifyCommandHandler", true, loader);
            Object handler = handlerClass.getConstructor(FuguTvPlugin.class).newInstance(this);
            if (handler instanceof TvVerifyDelegate delegate) {
                tvCommand.setVerifyDelegate(delegate);
            }
        } catch (Throwable e) {
            getLogger().warning("FuguTv verify wiring unavailable (fail-closed): "
                    + e.getClass().getSimpleName());
        }
    }

    /** Builds one fresh gate-inputs record reflectively; any failure yields null (gate then fails closed). */
    private Object buildVerifyGateInputs(Class<?> gateClass, Constructor<?> inputsCtor,
            Constructor<?> portsCtor, int serverPort, int rconPort) {
        try {
            String outerRunId = verifyIntentOuterRunId();
            String intentPhase = verifyIntentPhase();
            String envPhase = System.getenv("FUGU_TV_VERIFY_PHASE");
            Path stageDir = resolveStageDir();
            Path dataDir = getDataFolder().toPath();
            Object ports = portsCtor.newInstance(serverPort, rconPort);
            String token = cachedPipeToken(gateClass, outerRunId);
            boolean stageLockVerified = resolution != null && resolution.harnessEvidence()
                    && resolution.intent() != null;
            boolean restartEvidenceOk = !"restart-check".equals(intentPhase)
                    || (resolution != null && resolution.mode() == DbOpenMode.OPEN_RO_IMMUTABLE_RESTART_CHECK);
            return inputsCtor.newInstance(outerRunId, intentPhase, stageDir, dataDir, stageDir, ports,
                    intentOrEnv("expectedJarSha256", "FUGU_TV_VERIFY_EXPECTED_JAR_SHA256"),
                    verifyPipeSecret(), token, verifyHarnessAlive(token),
                    envPhase, intentPhase, stageLockVerified, restartEvidenceOk);
        } catch (Throwable e) {
            return null;
        }
    }

    /** Intent value first, environment fallback (uniform secret/SHA/PID handoff). */
    private String intentOrEnv(String intentKey, String envName) {
        String value = verifyIntentRaw(intentKey);
        if (value != null && !value.isBlank()) {
            return value;
        }
        String env = System.getenv(envName);
        return env != null && !env.isBlank() ? env : value;
    }

    private String verifyIntentOuterRunId() {
        try {
            var intent = resolution == null ? null : resolution.intent();
            return intent == null || intent.outerRunId() == null ? "" : intent.outerRunId();
        } catch (Throwable e) {
            return "";
        }
    }

    private String verifyIntentPhase() {
        try {
            var intent = resolution == null ? null : resolution.intent();
            if (intent != null && intent.phase() != null && !intent.phase().isBlank()) {
                return intent.phase();
            }
        } catch (Throwable ignored) {
            // fall through to the environment phase below
        }
        String env = System.getenv("FUGU_TV_VERIFY_PHASE");
        return env == null ? "" : env;
    }

    private String verifyIntentRaw(String key) {
        try {
            var intent = resolution == null ? null : resolution.intent();
            if (intent == null || intent.rawStrings() == null) {
                return null;
            }
            return intent.rawStrings().get(key);
        } catch (Throwable e) {
            return null;
        }
    }

    /** Pipe secret from the launch intent ("pipeSecretHex" preferred, else raw "pipeSecret"); absent stays null (fail-closed). */
    private byte[] verifyPipeSecret() {
        String hex = intentOrEnv("pipeSecretHex", "FUGU_TV_VERIFY_PIPE_SECRET_HEX");
        if (hex != null && !hex.isBlank()) {
            try {
                return HexFormat.of().parseHex(hex.trim());
            } catch (Throwable e) {
                return null;
            }
        }
        String raw = verifyIntentRaw("pipeSecret");
        return raw == null || raw.isBlank() ? null : raw.getBytes(StandardCharsets.UTF_8);
    }

    /**
     * Returns the last asynchronously-read pipe token (never performs pipe I/O on
     * the calling/main thread). A refresh is submitted to tv-evidence-io when the
     * cached token is stale; the gate fails closed on the empty/stale token until
     * the refresh lands. The bounded fresh-read API is
     * {@code VerifyEphemeralPurchaseGate.validateFreshAsync} (tv-evidence-io).
     */
    private String cachedPipeToken(Class<?> gateClass, String outerRunId) {
        String cached = cachedPipeToken;
        long ageMs = System.currentTimeMillis() - cachedPipeTokenAtMs;
        if ((cached == null || cached.isBlank() || ageMs > 4_000L)
                && pipeRefreshInFlight.compareAndSet(false, true)) {
            try {
                evidenceIo.submit(() -> {
                    try {
                        Method namedPipePath = gateClass.getMethod("namedPipePath", String.class);
                        Path pipePath = (Path) namedPipePath.invoke(null, outerRunId);
                        // Bounded read only: never call the unbounded token supplier
                        // here, or a stuck pipe would pin this tv-evidence-io thread forever.
                        // readPipeTokenBounded runs the read on a disposable daemon thread
                        // and waits at most EVIDENCE_IO_DEADLINE_MS.
                        Method readPipeTokenBounded = gateClass.getMethod("readPipeTokenBounded",
                                Path.class, long.class, ExecutorService.class);
                        Object token = readPipeTokenBounded.invoke(null, pipePath,
                                TvExecutorFactory.EVIDENCE_IO_DEADLINE_MS, null);
                        cachedPipeToken = token == null ? "" : String.valueOf(token);
                        cachedPipeTokenAtMs = System.currentTimeMillis();
                    } catch (Throwable ignored) {
                        // token stays stale/empty: gate fails closed
                    } finally {
                        pipeRefreshInFlight.set(false);
                    }
                    return null;
                });
            } catch (RejectedExecutionException e) {
                pipeRefreshInFlight.set(false);
            }
        }
        return cached == null || cached.isBlank() ? null : cached;
    }

    private boolean verifyHarnessAlive(String token) {
        String pidRaw = intentOrEnv("harnessPid", "FUGU_TV_VERIFY_HARNESS_PID");
        if (pidRaw != null && !pidRaw.isBlank()) {
            try {
                return ProcessHandle.of(Long.parseLong(pidRaw.trim()))
                        .map(ProcessHandle::isAlive).orElse(false);
            } catch (Throwable ignored) {
                return false;
            }
        }
        return token != null && !token.isBlank();
    }

    private int verifyServerPort() {
        try {
            int port = Bukkit.getServer().getPort();
            if (port > 0) {
                return port;
            }
        } catch (Throwable ignored) {
            // fall through to the dedicated verify port below
        }
        return 1126;
    }

    private int verifyRconPort() {
        try {
            Path props = resolveStageDir().resolve("server.properties");
            if (Files.isRegularFile(props)) {
                Properties p = new Properties();
                try (var in = Files.newInputStream(props)) {
                    p.load(in);
                }
                String value = p.getProperty("rcon.port");
                if (value != null && !value.isBlank()) {
                    return Integer.parseInt(value.trim());
                }
            }
        } catch (Throwable ignored) {
            // fall through to the dedicated verify RCON port below
        }
        return 25578;
    }

    private void invalidateVerifyGateReflectively() {
        Object gate = verifyGate;
        if (gate == null) {
            return;
        }
        try {
            Method invalidate = gate.getClass().getMethod("invalidate");
            invalidate.invoke(gate);
        } catch (Throwable ignored) {
            // best-effort: the dispatch gate invalidation below still closes new sends
        }
    }

    /**
     * Stops the auto-advance timer, unregisters channels/hub/equipment
     * provider, detaches the Wave 2B purchase bridge, quit cleanup and
     * public-history recording, and invalidates the verify gate. Idempotent; called first
     * from {@code onDisable} and from the clean-drain preparation.
     */
    private void shutdownLaneB3Components() {
        try {
            if (autoAdvanceTask != null) {
                autoAdvanceTask.cancel();
                autoAdvanceTask = null;
            }
        } catch (Throwable ignored) {
            // best-effort during shutdown
        }
        try {
            if (channelHandler != null) {
                channelHandler.unregisterChannels();
            }
        } catch (Throwable ignored) {
            // best-effort during shutdown
        }
        try {
            if (interactionHandler != null) {
                interactionHandler.unregisterChannels();
            }
        } catch (Throwable ignored) {
            // best-effort during shutdown
        }
        try {
            if (subscriptionManager != null) {
                subscriptionManager.setTraderPurchaseBridge(null);
                subscriptionManager.setQuitCleanup(null);
            }
        } catch (Throwable ignored) {
            // best-effort during shutdown
        }
        try {
            if (playbackManager != null) {
                playbackManager.setPublicHistory(null, null, null);
            }
        } catch (Throwable ignored) {
            // best-effort during shutdown
        }
        shutdownEquipmentProviderRegistration();
        invalidateVerifyGateReflectively();
        try {
            if (gate != null) {
                gate.invalidateVerifyGate();
            }
        } catch (Throwable ignored) {
            // best-effort during shutdown
        }
        try {
            if (hubUnregister != null) {
                Runnable unregister = hubUnregister;
                hubUnregister = null;
                unregister.run();
            }
        } catch (Throwable ignored) {
            // best-effort during shutdown
        }
    }

    private void runOnMainTask(Runnable task) {
        if (task == null) {
            return;
        }
        try {
            if (Bukkit.isPrimaryThread()) {
                task.run();
            } else {
                Bukkit.getScheduler().runTask(this, task);
            }
        } catch (Throwable e) {
            task.run();
        }
    }

    private List<String> completeTvArgs(String[] args) {
        if (args == null || args.length != 1) {
            return List.of();
        }
        String prefix = args[0] == null ? "" : args[0].toLowerCase(java.util.Locale.ROOT);
        List<String> out = new ArrayList<>();
        for (String sub : List.of("watch", "unwatch", "list", "info", "play", "pause", "resume",
                "stop", "seek", "skip", "rate", "mode", "queue", "pickup", "admin", "verify", "help")) {
            if (sub.startsWith(prefix)) {
                out.add(sub);
            }
        }
        return out;
    }

    private Map<String, String> mapEnv() {
        Map<String, String> env = new HashMap<>();
        for (String key : new String[] {"FUGU_TV_VERIFY_PHASE"}) {
            String v = System.getenv(key);
            if (v != null) {
                env.put(key, v);
            }
        }
        // Any other FUGU_TV_VERIFY_* presence must also fail general-JAR intent checks:
        // detect via a sentinel key when the environment iterators are available.
        try {
            for (Map.Entry<String, String> e : System.getenv().entrySet()) {
                if (e.getKey().startsWith("FUGU_TV_VERIFY_")) {
                    env.put(e.getKey(), e.getValue());
                }
            }
        } catch (Throwable ignored) {
            // fall back to the explicit phase key above
        }
        return env;
    }

    private Path resolveStageDir() {
        try {
            return Bukkit.getWorldContainer().toPath().toRealPath();
        } catch (Exception e) {
            return Bukkit.getWorldContainer().toPath().toAbsolutePath();
        }
    }

    /**
     * Approved-plugin verification runs off the main thread (jar reads are cached
     * into {@link #approvedPluginDigests}); until it lands, captures fail closed.
     */
    private void computeApprovedPluginDigestsAsync() {
        if (config == null || coreIo == null) {
            return;
        }
        try {
            coreIo.submit(() -> {
                computeApprovedPluginDigests();
                return null;
            });
        } catch (RejectedExecutionException ignored) {
            // digests stay empty: protection captures fail closed
        }
    }

    /**
     * Exact {name, version, jarSha256} match against every jar in plugins/:
     * name/version come from the jar's plugin.yml, the digest from the jar bytes.
     * Only an exact triple match is registered (anything else fails closed).
     */
    private void computeApprovedPluginDigests() {
        if (config == null) {
            return;
        }
        Path pluginsDir = Bukkit.getWorldContainer().toPath().resolve("plugins");
        List<Path> jars = new ArrayList<>();
        try (var stream = Files.list(pluginsDir)) {
            stream.filter(p -> p.getFileName().toString().toLowerCase().endsWith(".jar")).forEach(jars::add);
        } catch (IOException ignored) {
            return;
        }
        for (TvPluginConfig.ApprovedPlugin approved : config.approvedNonRegionPlugins()) {
            for (Path jar : jars) {
                String[] nameVersion = readPluginYmlNameVersion(jar);
                if (nameVersion == null || !approved.name().equals(nameVersion[0])) {
                    continue;
                }
                String sha = sha256Of(jar);
                if (approved.version().equals(nameVersion[1]) && approved.jarSha256().equals(sha)) {
                    approvedPluginDigests.put(approved.name(), sha);
                }
                break;
            }
        }
    }

    private static String[] readPluginYmlNameVersion(Path jar) {
        try (JarFile jarFile = new JarFile(jar.toFile())) {
            var entry = jarFile.getEntry("plugin.yml");
            if (entry == null) {
                entry = jarFile.getEntry("paper-plugin.yml");
            }
            if (entry == null) {
                return null;
            }
            String text = new String(jarFile.getInputStream(entry).readAllBytes(), StandardCharsets.UTF_8);
            String name = null;
            String version = null;
            for (String line : text.split("\\R")) {
                String trimmed = line.trim();
                if (name == null && trimmed.startsWith("name:")) {
                    name = trimmed.substring("name:".length()).trim().replace("'", "").replace("\"", "");
                } else if (version == null && trimmed.startsWith("version:")) {
                    version = trimmed.substring("version:".length()).trim().replace("'", "").replace("\"", "");
                }
                if (name != null && version != null) {
                    break;
                }
            }
            return name == null || version == null ? null : new String[] {name, version};
        } catch (IOException e) {
            return null;
        }
    }

    /**
     * Protection-provider registry wiring: a provider is registered only when it
     * exactly matches an approved-non-region entry ({name, version, jarSha256})
     * whenever the approved list is non-empty; captures consult the registry.
     * Returns whether the provider was registered (fail-closed refusal otherwise).
     */
    public boolean registerProtectionProvider(TvProtectionAuthSnapshot.RegionQuery provider) {
        if (provider == null || provider.providerName() == null || provider.providerName().isBlank()) {
            return false;
        }
        if (config != null && !config.approvedNonRegionPlugins().isEmpty()) {
            boolean approved = false;
            for (TvPluginConfig.ApprovedPlugin entry : config.approvedNonRegionPlugins()) {
                if (entry.name().equals(provider.providerName())
                        && entry.version().equals(provider.providerVersion())
                        && entry.jarSha256().equals(provider.jarSha256())) {
                    approved = true;
                    break;
                }
            }
            if (!approved) {
                return false;
            }
        }
        protectionProviders.put(provider.providerName(), provider);
        return true;
    }

    public List<TvProtectionAuthSnapshot.RegionQuery> protectionProviders() {
        return List.copyOf(protectionProviders.values());
    }

    private String sha256Of(Path file) {
        try {
            return EvidenceReceipts.sha256Hex(Files.readAllBytes(file));
        } catch (IOException e) {
            return "";
        }
    }

    private TvProtectionAuthSnapshot.CaptureResult captureProtection(
            org.bukkit.entity.Player actor, org.bukkit.block.Block block) {
        return TvProtectionAuthSnapshot.capture(config, block.getWorld().getName(), block.getWorld().getUID(),
                block.getX(), block.getY(), block.getZ(), actor.getUniqueId(), protectionProviders(),
                Map.copyOf(approvedPluginDigests), System.nanoTime() / 1_000_000L);
    }

    private TvPurchaseService.AuthContext buildPickupAuth(String pickupOpId) {
        // Fresh per-dispatch snapshot; reserved/recipient/amount are re-read from the pickup row.
        Optional<ControlContext> adopted = economyBridge.adoptedContextIfActive();
        TvPurchaseService.AuthContext.Builder b = TvPurchaseService.AuthContext.builder()
                .gateValidMain(verifyGateValidMainBounded())
                .controlActive(adopted.isPresent())
                .currencyMatches(economyBridge.fuguCoreCurrencyMatches())
                .deliveryAmountMinor(0L)
                .payloadPreverified(true);
        if (adopted.isPresent()) {
            b.adopted(adopted.get().deploymentId().value(), adopted.get().controlEpoch());
            b.reserved(adopted.get().deploymentId().value(), adopted.get().controlEpoch());
        }
        if (pickupOpId != null && database != null) {
            try {
                var rows = database.query("SELECT reserved_deployment_id, reserved_control_epoch, "
                        + "return_recipient_uuid, return_amount_minor, return_payload_json, issued_token, size_type "
                        + "FROM tv_furniture_ops WHERE op_id=?", pickupOpId);
                if (!rows.isEmpty()) {
                    var row = rows.get(0);
                    b.reserved(String.valueOf(row.get("reserved_deployment_id")),
                            ((Number) row.get("reserved_control_epoch")).longValue());
                    try {
                        b.recipientUuid(UUID.fromString(String.valueOf(row.get("return_recipient_uuid"))));
                    } catch (RuntimeException ignored) {
                        // recipient stays builder default; mail precheck in service compares exact row value
                    }
                    b.deliveryAmountMinor(((Number) row.get("return_amount_minor")).longValue());
                    var spec = TvSizeType.valueOf(String.valueOf(row.get("size_type"))).spec();
                    b.payloadPreverified(TvPurchaseService.preverifyPayload(
                            String.valueOf(row.get("return_payload_json")), spec,
                            String.valueOf(row.get("issued_token"))));
                }
            } catch (Exception ignored) {
                // fail-closed: defaults keep the mail prechecks from passing on missing row data
                b.payloadPreverified(false);
            }
        }
        return b.build();
    }

    // ---------------- startup recovery ----------------

    private void runStartupRecovery() {
        DbOpenMode mode = resolution.mode();
        try {
            // Step 1: restore spatial index first (reads only), then switch phase.
            List<TvFurnitureManager.ActiveTv> actives = loadActiveInstallations();
            Map<String, List<TvSpatialLockIndex.CellKey>> occByTv = new HashMap<>();
            Map<String, List<TvSpatialLockIndex.CellKey>> supByTv = new HashMap<>();
            loadSpatialLocks(occByTv, supByTv);
            runOnMain(() -> {
                if (startupPhase.get() == StartupRecoveryPhase.BOOTING_LOCKED) {
                    startupPhase.set(StartupRecoveryPhase.RECOVERY_RECLASSIFYING);
                }
                spatialIndex.clear();
                occByTv.forEach((tv, cells) -> spatialIndex.register(tv, cells,
                        supByTv.getOrDefault(tv, List.of())));
                supByTv.forEach((tv, cells) -> {
                    if (!occByTv.containsKey(tv)) {
                        spatialIndex.register(tv, List.of(), cells);
                    }
                });
                furnitureManager.setActiveInstallations(actives);
            });

            if (mode.isReadOnly()) {
                // Read-only restart-check: three-set scan + .dat criteria A/B (no DB writes).
                var counts = database.classifyCounts(bootInstanceId);
                DatCriteriaOutcome criteria = evaluateDatCriteria();
                boolean pass = RecoveryClassifier.restartCheckPass(counts) && criteria.pass()
                        && gate.lifecycleState() == LifecycleState.RUNNING && !gate.isEmergencyDisableTriggered();
                refreshStatusCacheFromDb(counts);
                finishStartup(pass ? StartupRecoveryPhase.READY_READONLY : StartupRecoveryPhase.FAILED_CLOSED,
                        !pass);
                return;
            }

            // rw: backup rotation (10 generations) before any reclassification write.
            // A failed VACUUM INTO generation backup fails closed WITHOUT any reclassification write.
            try {
                database.rotateBackup(getDataFolder().toPath().resolve("backups"));
            } catch (Exception e) {
                getLogger().severe("FuguTv generation backup failed; failing closed without reclassification: "
                        + e.getMessage());
                finishStartup(StartupRecoveryPhase.FAILED_CLOSED, true);
                return;
            }
            if (isStopRequested()) {
                finishStartup(StartupRecoveryPhase.FAILED_CLOSED, true);
                return;
            }
            // Step 2: RESERVED positive-evidence evaluation on tv-evidence-io (bounded chunks).
            Map<String, Boolean> reservedEvidence = evaluateReservedEvidence();
            if (isStopRequested()) {
                finishStartup(StartupRecoveryPhase.FAILED_CLOSED, true);
                return;
            }
            // Step 3: reclassify all U_old rows (writer), reset ACTIVE playback to IDLE.
            if (purchaseService != null) {
                purchaseService.reclassifyOldRowsSynchronously(bootInstanceId,
                        row -> reservedEvidence.getOrDefault(String.valueOf(row.get("op_id")), false),
                        this::isStopRequested);
            }
            if (!isStopRequested() && playbackManager != null) {
                // Design trigger 1 (normal restart): reset every ACTIVE TV to IDLE
                // through the playback manager's writer-FIFO path (queue preserved).
                // This recovery task itself runs on the single writer thread, so the
                // reset is submitted without blocking; FIFO ordering still places it
                // ahead of any post-recovery playback mutation. The read-only
                // restart-check branch above returns earlier and never reaches here.
                playbackManager.resetActiveForNormalRestart(System.currentTimeMillis());
            }
            // Step 3b: .dat criteria A/B over every confirmed-consumed row; violating
            // COMPLETED rows become CONFLICT_TERMINAL_RECONCILE_REQUIRED + installation ISOLATED.
            if (isStopRequested()) {
                finishStartup(StartupRecoveryPhase.FAILED_CLOSED, true);
                return;
            }
            DatCriteriaOutcome criteria = evaluateDatCriteria();
            applyDatCriteriaViolations(criteria);
            // Step 4: confirm U_old==0 and not stop-preempted, resync index, then READY_NORMAL.
            if (isStopRequested()) {
                finishStartup(StartupRecoveryPhase.FAILED_CLOSED, true);
                return;
            }
            var counts = database.classifyCounts(bootInstanceId);
            refreshStatusCacheFromDb(counts);
            boolean ready = dev.fugu.tv.config.RecoveryClassifier.readyNormalEligible(
                    counts, gate.lifecycleState(), gate.isEmergencyDisableTriggered());
            if (ready) {
                List<TvFurnitureManager.ActiveTv> actives2 = loadActiveInstallations();
                Map<String, List<TvSpatialLockIndex.CellKey>> occ2 = new HashMap<>();
                Map<String, List<TvSpatialLockIndex.CellKey>> sup2 = new HashMap<>();
                loadSpatialLocks(occ2, sup2);
                runOnMain(() -> {
                    spatialIndex.clear();
                    occ2.forEach((tv, cells) -> spatialIndex.register(tv, cells, sup2.getOrDefault(tv, List.of())));
                    sup2.forEach((tv, cells) -> {
                        if (!occ2.containsKey(tv)) {
                            spatialIndex.register(tv, List.of(), cells);
                        }
                    });
                    furnitureManager.setActiveInstallations(actives2);
                });
            }
            finishStartup(ready ? StartupRecoveryPhase.READY_NORMAL : StartupRecoveryPhase.FAILED_CLOSED, !ready);
        } catch (Exception e) {
            getLogger().severe("FuguTv startup recovery failed: " + e.getMessage());
            finishStartup(StartupRecoveryPhase.FAILED_CLOSED, true);
        }
    }

    private boolean isStopRequested() {
        return gate.isEmergencyDisableTriggered() || gate.lifecycleState() != LifecycleState.RUNNING;
    }

    private void finishStartup(StartupRecoveryPhase terminal, boolean failed) {
        if (failed) {
            gate.setMutationsPaused(true);
        }
        // Warm the playback cache before the READY transition becomes visible. This
        // runs on the startup-recovery writer task (finishStartup's only call sites
        // are inside runStartupRecovery on tv-db-writer), which is the thread
        // refreshCacheFromDb requires; main-thread readers then never hit cold cache.
        if ((terminal == StartupRecoveryPhase.READY_NORMAL
                || terminal == StartupRecoveryPhase.READY_READONLY) && playbackManager != null) {
            try {
                playbackManager.refreshCacheFromDb();
            } catch (Throwable ignored) {
                // cache stays cold-but-safe; next writer-side refresh retries
            }
        }
        runOnMain(() -> {
            startupPhase.set(terminal);
            // Wave 2B publication point (patrol P0/P1): purchase surfaces are
            // exposed only here, on the main thread, after the phase update
            // above, and only on the READY_NORMAL path whose operational gate
            // now passes. READY_READONLY / FAILED_CLOSED never publish, so
            // nothing is registered on those exits. If shutdown already ran,
            // the gate (RUNNING / unpaused / not emergency-disabled) is false
            // and this stays a no-op. Registering any earlier (BOOTING_LOCKED)
            // would freeze an empty catalog snapshot in the trader registry.
            if (terminal == StartupRecoveryPhase.READY_NORMAL && purchaseOperationalGate()) {
                registerEquipmentProvider();
                if (subscriptionManager != null) {
                    subscriptionManager.setTraderPurchaseBridge(traderPurchaseBridge);
                }
                if (hubPanelProvider != null && hubUnregister == null) {
                    hubUnregister = TvHubPanelBridge.register(this, hubPanelProvider);
                }
            }
            if (terminal == StartupRecoveryPhase.READY_NORMAL || terminal == StartupRecoveryPhase.READY_READONLY) {
                furnitureManager.respawnMissing();
            }
            submitBootIdentity(terminal);
            startupRecoveryDone.countDown();
        });
    }

    private Map<String, Boolean> evaluateReservedEvidence() {
        Map<String, Boolean> out = new HashMap<>();
        List<Map<String, Object>> rows;
        try {
            rows = database.query("SELECT op_id, actor_uuid, tv_id, placement_token FROM tv_furniture_ops "
                    + "WHERE process_boot_id<>? AND state='RESERVED'", bootInstanceId);
        } catch (Exception e) {
            return out;
        }
        TvPlayerdataSaveVerifier verifier = new TvPlayerdataSaveVerifier();
        // Bounded chunking (max 4 concurrent submissions): the evidence queue (cap 8)
        // can never overflow; a rejected submission isolates only that row (evidence=false).
        for (int chunkStart = 0; chunkStart < rows.size();
                chunkStart += TvExecutorFactory.DAT_VERIFY_CHUNK) {
            List<Future<?>> futures = new ArrayList<>();
            for (Map<String, Object> row : rows.subList(chunkStart,
                    Math.min(rows.size(), chunkStart + TvExecutorFactory.DAT_VERIFY_CHUNK))) {
            String opId = String.valueOf(row.get("op_id"));
            String actor = String.valueOf(row.get("actor_uuid"));
            String tvId = String.valueOf(row.get("tv_id"));
            String token = String.valueOf(row.get("placement_token"));
            try {
                futures.add(evidenceIo.submit(() -> {
                boolean ok = false;
                try {
                    // (1) other unconfirmed/isolated excluding self == 0 for this person
                    List<Map<String, Object>> others = database.query(
                            "SELECT state, process_boot_id, op_id FROM tv_furniture_ops "
                                    + "WHERE (owner_uuid=? OR actor_uuid=?) AND op_id<>?", actor, actor, opId);
                    boolean otherZero = others.stream().allMatch(r -> {
                        var c = dev.fugu.tv.config.RecoveryClassifier.classify(
                                dev.fugu.tv.config.RecoveryClassifier.TABLE_FURNITURE,
                                String.valueOf(r.get("state")), String.valueOf(r.get("process_boot_id")), bootInstanceId);
                        return c == dev.fugu.tv.config.RecoveryClassifier.Classification.T_CLEAN;
                    });
                    long instCount = database.queryLong(
                            "SELECT COUNT(*) FROM tv_installations WHERE tv_id=?", tvId);
                    boolean instAbsent = instCount == 0;
                    Path worldFolder = Bukkit.getWorlds().isEmpty() ? null
                            : Bukkit.getWorlds().getFirst().getWorldFolder().toPath();
                    boolean datOk = false;
                    boolean phaseOk = false;
                    if (worldFolder != null) {
                        UUID uuid = UUID.fromString(actor);
                        Path dat = TvPlayerdataSaveVerifier.resolvePrimaryDat(worldFolder, uuid);
                        var snapshot = verifier.readDat(dat, token);
                        datOk = snapshot.readable();
                        if (datOk) {
                            List<Map<String, Object>> confirmed = database.query(
                                    "SELECT op_id, placement_token, installation_generation, consume_seq, save_nonce "
                                            + "FROM tv_furniture_ops WHERE actor_uuid=? AND op_type='PLACE' "
                                            + "AND consume_evidence_json IS NOT NULL ORDER BY consume_seq DESC LIMIT 1",
                                    actor);
                            if (confirmed.isEmpty()) {
                                phaseOk = snapshot.markerValue() == null && snapshot.targetTokenCount() == 1;
                            } else {
                                var r = confirmed.get(0);
                                String marker = TvPlayerdataSaveVerifier.formatMarker(
                                        String.valueOf(r.get("op_id")), String.valueOf(r.get("placement_token")),
                                        ((Number) r.get("installation_generation")).longValue(),
                                        ((Number) r.get("consume_seq")).longValue(),
                                        String.valueOf(r.get("save_nonce")));
                                phaseOk = TvPlayerdataSaveVerifier.criterionB(marker, snapshot.markerValue(), false)
                                        && snapshot.targetTokenCount() == 1;
                            }
                        }
                    }
                    ok = dev.fugu.tv.config.RecoveryClassifier.reservedPositiveEvidenceOk(
                            otherZero, instAbsent, datOk, phaseOk);
                } catch (Exception ignored) {
                    ok = false;
                }
                synchronized (out) {
                    out.put(opId, ok);
                }
                return null;
                }));
            } catch (RejectedExecutionException e) {
                synchronized (out) {
                    out.put(opId, false);
                }
            }
            }
            for (Future<?> f : futures) {
                try {
                    f.get(5, TimeUnit.SECONDS);
                } catch (Exception ignored) {
                    // missing evidence stays false (isolate)
                }
            }
            for (Map<String, Object> row : rows.subList(chunkStart,
                    Math.min(rows.size(), chunkStart + TvExecutorFactory.DAT_VERIFY_CHUNK))) {
                synchronized (out) {
                    out.putIfAbsent(String.valueOf(row.get("op_id")), false);
                }
            }
        }
        return out;
    }

    // ---------------- startup .dat criteria A/B over all confirmed-consumed rows ----------------

    private record ConfirmedDatRow(String opId, String tvId, String actorUuid, String placementToken,
            long generation, long consumeSeq, String saveNonce, String state) {
        String marker() {
            return TvPlayerdataSaveVerifier.formatMarker(opId, placementToken, generation, consumeSeq, saveNonce);
        }
    }

    private record DatCriteriaOutcome(boolean pass, List<ConfirmedDatRow> violatingCompletedRows,
            List<ConfirmedDatRow> bViolatedLatestRows) {}

    /**
     * Evaluates criteria A (no residual consumed token in .dat) and B (strict latest
     * confirmed marker match, suppressed only when a later unconfirmed row exists)
     * for every actor with confirmed-consumed PLACE rows. Reads run on
     * tv-evidence-io in bounded chunks of at most 4 actors; a rejected submission
     * counts as an unreadable .dat for that actor.
     */
    private DatCriteriaOutcome evaluateDatCriteria() {
        Map<String, List<ConfirmedDatRow>> byActor = new LinkedHashMap<>();
        try {
            for (Map<String, Object> r : database.query(
                    "SELECT op_id, tv_id, actor_uuid, placement_token, installation_generation, "
                            + "consume_seq, save_nonce, state FROM tv_furniture_ops "
                            + "WHERE op_type='PLACE' AND consume_evidence_json IS NOT NULL ORDER BY actor_uuid, consume_seq")) {
                ConfirmedDatRow row = new ConfirmedDatRow(
                        String.valueOf(r.get("op_id")), String.valueOf(r.get("tv_id")),
                        String.valueOf(r.get("actor_uuid")), String.valueOf(r.get("placement_token")),
                        ((Number) r.get("installation_generation")).longValue(),
                        r.get("consume_seq") == null ? 0L : ((Number) r.get("consume_seq")).longValue(),
                        String.valueOf(r.get("save_nonce")), String.valueOf(r.get("state")));
                byActor.computeIfAbsent(row.actorUuid(), k -> new ArrayList<>()).add(row);
            }
        } catch (Exception e) {
            return new DatCriteriaOutcome(false, List.of(), List.of());
        }
        if (byActor.isEmpty()) {
            return new DatCriteriaOutcome(true, List.of(), List.of());
        }
        Path worldFolder = Bukkit.getWorlds().isEmpty() ? null
                : Bukkit.getWorlds().getFirst().getWorldFolder().toPath();
        TvPlayerdataSaveVerifier verifier = new TvPlayerdataSaveVerifier();
        Map<String, TvPlayerdataSaveVerifier.DatTokenCounts> results = new ConcurrentHashMap<>();
        List<String> actors = new ArrayList<>(byActor.keySet());
        for (int chunkStart = 0; chunkStart < actors.size(); chunkStart += TvExecutorFactory.DAT_VERIFY_CHUNK) {
            List<Future<?>> futures = new ArrayList<>();
            for (String actor : actors.subList(chunkStart,
                    Math.min(actors.size(), chunkStart + TvExecutorFactory.DAT_VERIFY_CHUNK))) {
                List<ConfirmedDatRow> rows = byActor.get(actor);
                try {
                    futures.add(evidenceIo.submit(() -> {
                        TvPlayerdataSaveVerifier.DatTokenCounts counts;
                        if (worldFolder == null) {
                            counts = new TvPlayerdataSaveVerifier.DatTokenCounts(
                                    TvPlayerdataSaveVerifier.DatSnapshot.unreadable(null, "no-world"), Map.of());
                        } else {
                            try {
                                UUID uuid = UUID.fromString(actor);
                                Path dat = TvPlayerdataSaveVerifier.resolvePrimaryDat(worldFolder, uuid);
                                List<String> tokens = rows.stream().map(ConfirmedDatRow::placementToken).toList();
                                counts = verifier.readDatForTokens(dat, tokens);
                            } catch (Exception e) {
                                counts = new TvPlayerdataSaveVerifier.DatTokenCounts(
                                        TvPlayerdataSaveVerifier.DatSnapshot.unreadable(null, "actor-parse"), Map.of());
                            }
                        }
                        results.put(actor, counts);
                        return null;
                    }));
                } catch (RejectedExecutionException e) {
                    results.put(actor, new TvPlayerdataSaveVerifier.DatTokenCounts(
                            TvPlayerdataSaveVerifier.DatSnapshot.unreadable(null, "evidence-rejected"), Map.of()));
                }
            }
            for (Future<?> f : futures) {
                try {
                    f.get(5, TimeUnit.SECONDS);
                } catch (Exception ignored) {
                    // missing result below is treated as unreadable (fail)
                }
            }
        }
        boolean pass = true;
        List<ConfirmedDatRow> violatingCompleted = new ArrayList<>();
        List<ConfirmedDatRow> bViolatedLatest = new ArrayList<>();
        for (Map.Entry<String, List<ConfirmedDatRow>> entry : byActor.entrySet()) {
            String actor = entry.getKey();
            List<ConfirmedDatRow> rows = entry.getValue();
            TvPlayerdataSaveVerifier.DatTokenCounts counts = results.get(actor);
            boolean readable = counts != null && counts.snapshot().readable();
            // Criterion A: every confirmed-consumed token must be absent from the .dat tree.
            for (ConfirmedDatRow row : rows) {
                int residual = readable ? counts.countsByToken().getOrDefault(row.placementToken(), 0) : 0;
                if (residual > 0) {
                    pass = false;
                    if ("COMPLETED".equals(row.state())) {
                        violatingCompleted.add(row);
                    }
                }
            }
            ConfirmedDatRow latest = rows.stream()
                    .max(java.util.Comparator.comparingLong(ConfirmedDatRow::consumeSeq)).orElse(null);
            if (latest != null) {
                boolean hasLaterUnconfirmed = false;
                try {
                    long n = database.queryLong(
                            "SELECT COUNT(*) FROM tv_furniture_ops WHERE actor_uuid=? AND op_type='PLACE' "
                                    + "AND state IN ('CONSUME_INTENT','CONSUME_UNCONFIRMED') AND consume_seq>?",
                            actor, latest.consumeSeq());
                    hasLaterUnconfirmed = n > 0;
                } catch (Exception ignored) {
                    hasLaterUnconfirmed = false;
                }
                boolean criterionBok = TvPlayerdataSaveVerifier.criterionB(
                        latest.marker(), readable ? counts.snapshot().markerValue() : null, hasLaterUnconfirmed);
                if (!readable || !criterionBok) {
                    pass = false;
                    bViolatedLatest.add(latest);
                    if ("COMPLETED".equals(latest.state()) && !hasLaterUnconfirmed
                            && !violatingCompleted.contains(latest)) {
                        violatingCompleted.add(latest);
                    }
                }
            }
            if (!readable) {
                pass = false;
            }
        }
        return new DatCriteriaOutcome(pass, violatingCompleted, bViolatedLatest);
    }

    /**
     * RW application of criteria violations: violating COMPLETED rows move to
     * CONFLICT_TERMINAL_RECONCILE_REQUIRED with their installation ISOLATED (one
     * transaction per row); a B-violated non-COMPLETED latest row only gets its
     * conflict detail appended (healthy COMPLETED rows are never destroyed).
     */
    private void applyDatCriteriaViolations(DatCriteriaOutcome outcome) {
        if (database.isReadOnly()) {
            return;
        }
        Set<String> transitioned = new HashSet<>();
        for (ConfirmedDatRow row : outcome.violatingCompletedRows()) {
            if (!transitioned.add(row.opId())) {
                continue;
            }
            try {
                database.inTransaction(() -> {
                    database.execute("UPDATE tv_furniture_ops SET state='CONFLICT_TERMINAL_RECONCILE_REQUIRED', "
                            + "conflict_detail_json='DAT_CRITERION_VIOLATION', row_version=row_version+1, "
                            + "updated_at_ms=? WHERE op_id=? AND state='COMPLETED' "
                            + "AND confirmed_terminal_state='COMPLETED'",
                            System.currentTimeMillis(), row.opId());
                    database.execute("UPDATE tv_installations SET state='ISOLATED', row_version=row_version+1, "
                            + "updated_at_ms=? WHERE tv_id=? AND source_place_op_id=?",
                            System.currentTimeMillis(), row.tvId(), row.opId());
                    return null;
                });
            } catch (Exception e) {
                getLogger().warning("TV dat-criterion transition failed op=" + row.opId());
            }
        }
        for (ConfirmedDatRow row : outcome.bViolatedLatestRows()) {
            if (transitioned.contains(row.opId()) || "COMPLETED".equals(row.state())) {
                continue;
            }
            try {
                database.execute("UPDATE tv_furniture_ops SET conflict_detail_json="
                        + "COALESCE(conflict_detail_json || ';', '') || 'DAT_CRITERION_B_MISMATCH', "
                        + "row_version=row_version+1, updated_at_ms=? WHERE op_id=? "
                        + "AND COALESCE(conflict_detail_json,'') NOT LIKE '%DAT_CRITERION_B_MISMATCH%'",
                        System.currentTimeMillis(), row.opId());
            } catch (Exception ignored) {
                // detail append is best-effort; fence A already persists via the isolated row
            }
        }
    }

    private List<TvFurnitureManager.ActiveTv> loadActiveInstallations() {
        List<TvFurnitureManager.ActiveTv> out = new ArrayList<>();
        try {
            for (Map<String, Object> r : database.query(
                    "SELECT tv_id, owner_uuid, world_uuid, x, y, z, size_type, mount_type, facing, "
                            + "installation_generation, placement_token, state FROM tv_installations WHERE state='ACTIVE'")) {
                try {
                    out.add(new TvFurnitureManager.ActiveTv(
                            String.valueOf(r.get("tv_id")), String.valueOf(r.get("owner_uuid")),
                            UUID.fromString(String.valueOf(r.get("world_uuid"))),
                            new TvFurnitureGeometry.BlockPos(((Number) r.get("x")).intValue(),
                                    ((Number) r.get("y")).intValue(), ((Number) r.get("z")).intValue()),
                            TvSizeType.valueOf(String.valueOf(r.get("size_type"))),
                            TvMountType.valueOf(String.valueOf(r.get("mount_type"))),
                            TvFacing.valueOf(String.valueOf(r.get("facing"))),
                            ((Number) r.get("installation_generation")).longValue(),
                            String.valueOf(r.get("placement_token")),
                            String.valueOf(r.get("state"))));
                } catch (RuntimeException ignored) {
                    // skip malformed row; DB CHECKs should prevent this
                }
            }
        } catch (Exception ignored) {
            // empty index on failure paths that end FAILED_CLOSED
        }
        return out;
    }

    private void loadSpatialLocks(Map<String, List<TvSpatialLockIndex.CellKey>> occByTv,
            Map<String, List<TvSpatialLockIndex.CellKey>> supByTv) {
        try {
            for (Map<String, Object> r : database.query("SELECT * FROM tv_spatial_locks")) {
                UUID world = UUID.fromString(String.valueOf(r.get("world_uuid")));
                int x = ((Number) r.get("x")).intValue();
                int y = ((Number) r.get("y")).intValue();
                int z = ((Number) r.get("z")).intValue();
                String kind = String.valueOf(r.get("lock_kind"));
                String tv = String.valueOf(r.get("tv_id"));
                TvSpatialLockIndex.CellKey cell = "SUPPORT".equals(kind)
                        ? TvSpatialLockIndex.CellKey.support(world, x, y, z)
                        : TvSpatialLockIndex.CellKey.occupied(world, x, y, z);
                ("SUPPORT".equals(kind) ? supByTv : occByTv)
                        .computeIfAbsent(tv, k -> new ArrayList<>()).add(cell);
            }
        } catch (Exception ignored) {
            // index stays partial; FAILED_CLOSED paths do not respawn
        }
    }

    private void submitBootIdentity(StartupRecoveryPhase phase) {
        Path dir = evidenceDir();
        String label = resolution == null ? "general" : resolution.evidenceLabel();
        String nonce = resolution == null ? "standalone" : resolution.launchNonce();
        try {
            evidenceIo.submit(() -> {
            try {
                Optional<ControlContext> adopted = economyBridge == null
                        ? Optional.empty() : economyBridge.adoptedContextIfActive();
                Map<String, Object> fields = new LinkedHashMap<>();
                fields.put("bootInstanceId", bootInstanceId);
                fields.put("launchNonce", nonce);
                fields.put("outerRunId", resolution == null || resolution.intent() == null
                        ? "" : nullToEmpty(resolution.intent().outerRunId()));
                fields.put("stage", resolution == null || resolution.intent() == null
                        ? resolveStageDir().toString() : nullToEmpty(resolution.intent().stage()));
                fields.put("intentKind", resolution == null || resolution.intent() == null
                        ? "standalone" : nullToEmpty(resolution.intent().intentKind()));
                fields.put("bootLabelOrPhase", label);
                fields.put("paperPid", ProcessHandle.current().pid());
                fields.put("stageRealPath", resolveStageDir().toString());
                fields.put("releaseChannel", metadata.releaseChannel());
                fields.put("verifyCompiled", metadata.verifyHarnessCompiled());
                fields.put("dbMode", resolution == null ? "closed" : resolution.dbMode());
                fields.put("deploymentId", resolution != null && resolution.intent() != null
                        && resolution.intent().expectedDeploymentId() != null
                        ? resolution.intent().expectedDeploymentId()
                        : adopted.map(c -> c.deploymentId().value()).orElse(""));
                fields.put("controlEpoch", adopted.map(ControlContext::controlEpoch).orElse(0L));
                fields.put("startupRecoveryPhase", phase.name());
                fields.put("writtenAtEpochMs", System.currentTimeMillis());
                Path target = EvidenceReceipts.bootIdentityPath(dir, label, nonce);
                EvidenceReceipts.writeAtomicJson(target, EvidenceReceipts.toJson(fields));
            } catch (IOException e) {
                getLogger().warning("boot-identity write failed: " + e.getMessage());
            }
            return null;
            });
        } catch (RejectedExecutionException e) {
            getLogger().warning("boot-identity submission rejected (fail-closed evidence): " + e.getMessage());
        }
    }

    private Path evidenceDir() {
        if (resolution != null && resolution.evidenceDir() != null) {
            return resolution.evidenceDir();
        }
        return getDataFolder().toPath().resolve("runtime-receipts");
    }

    private String nullToEmpty(String s) {
        return s == null ? "" : s;
    }

    private void runOnMain(Runnable task) {
        if (Bukkit.isPrimaryThread()) {
            task.run();
        } else {
            Bukkit.getScheduler().runTask(this, task);
        }
    }

    // ---------------- shutdown (design section 3.2) ----------------

    /** Layer-1 (console/RCON only) entry used by Lane B3 TvCommand. Non-blocking on main thread. */
    public boolean prepareShutdown(long timeoutMs) {
        long bounded = Math.max(1L, Math.min(timeoutMs, 30_000L));
        if (!gate.beginDrain()) {
            return false;
        }
        // Draining has begun: revoke every actor lease in memory only (zero DB
        // writes, no epoch-invalidation sink submission) so no in-flight lease
        // can authorize a new mutation while the drain proceeds.
        if (actorRegistry != null) {
            actorRegistry.invalidateAllLeasesMemoryOnly();
        }
        shutdownLaneB3Components();
        Thread drain = TvExecutorFactory.newShutdownDrainThread(() -> drainToClean(bounded));
        shutdownDrainThread = drain;
        drain.start();
        return true;
    }

    private void drainToClean(long timeoutMs) {
        long deadline = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(timeoutMs);
        try {
            long remaining = millisRemaining(deadline);
            boolean recovered = startupRecoveryDone.await(Math.max(0L, remaining), TimeUnit.MILLISECONDS);
            if (!recovered || gate.isEmergencyDisableTriggered()) {
                writeFailedReceiptA(deadline);
                return;
            }
            while (System.nanoTime() < deadline) {
                if (gate.isEmergencyDisableTriggered()) {
                    return;
                }
                if (gate.activeOpsEmpty() && gate.unresolvedEmpty()
                        && dbWriter.pendingTasks() == 0
                        && coreIo.getQueue().isEmpty() && coreIo.getActiveCount() == 0
                        && evidenceIo.getQueue().isEmpty() && evidenceIo.getActiveCount() == 0) {
                    break;
                }
                Thread.sleep(10L);
            }
            if (System.nanoTime() >= deadline || gate.isEmergencyDisableTriggered()) {
                writeFailedReceiptA(deadline);
                return;
            }
            long rem = millisRemaining(deadline);
            boolean locked = false;
            try {
                locked = shutdownPublishLock.tryLock(Math.max(0L, rem), TimeUnit.MILLISECONDS);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                return;
            }
            if (!locked || gate.isEmergencyDisableTriggered()) {
                return;
            }
            try {
                if (gate.shutdownWinner() != ShutdownWinner.NONE || !gate.tryBeginCleanCommit()) {
                    return;
                }
                // Step 4a: freeze BEFORE DB close begins; status afterwards never re-queries DB.
                gate.markDbClosingOrClosed();
                boolean executorsTerminated = shutdownBoundedExecutors(deadline);
                DbCloseOutcome closeOutcome = closeDatabaseBounded(deadline);
                if (!executorsTerminated || !closeOutcome.closed() || System.nanoTime() >= deadline) {
                    // Unfinished executor/DB termination: no normal receipt is written.
                    gate.finishDrainFailedWinner();
                    gate.transitionLifecycle(LifecycleState.DRAINING, LifecycleState.DRAIN_FAILED);
                    freezeFromMemory("DRAIN_FAILED");
                    return;
                }
                // Step 4b/4c: receipt A tmp+force+readback, then single-memory-state commit.
                String sha = writeReceiptA(true, false, closeOutcome.checkpoint());
                if (sha == null) {
                    gate.finishDrainFailedWinner();
                    gate.transitionLifecycle(LifecycleState.DRAINING, LifecycleState.DRAIN_FAILED);
                    freezeFromMemory("DRAIN_FAILED");
                    return;
                }
                receiptASha256 = sha;
                boolean cleanWon = gate.finishCleanDrain();
                if (cleanWon && gate.transitionLifecycle(LifecycleState.DRAINING, LifecycleState.DRAINED)
                        && !gate.isEmergencyDisableTriggered()) {
                    freezeFromMemory(null);
                } else {
                    freezeFromMemory("DRAIN_FAILED");
                }
            } finally {
                shutdownPublishLock.unlock();
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }

    private void writeFailedReceiptA(long deadlineNanos) {
        if (gate.isEmergencyDisableTriggered() || System.nanoTime() >= deadlineNanos) {
            return;
        }
        boolean locked = false;
        try {
            locked = shutdownPublishLock.tryLock(Math.max(0L, millisRemaining(deadlineNanos)), TimeUnit.MILLISECONDS);
            if (!locked || gate.isEmergencyDisableTriggered() || gate.shutdownWinner() != ShutdownWinner.NONE) {
                return;
            }
            writeReceiptA(false, true, null);
            gate.transitionLifecycle(LifecycleState.DRAINING, LifecycleState.DRAIN_TIMEOUT);
            freezeFromMemory("DRAIN_TIMEOUT");
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        } finally {
            if (locked) {
                shutdownPublishLock.unlock();
            }
        }
    }

    private String writeReceiptA(boolean clean, boolean timedOut, TvDatabase.CheckpointResult checkpoint) {
        try {
            Path dir = evidenceDir();
            Files.createDirectories(dir);
            String label = resolution == null ? "general" : resolution.evidenceLabel();
            Path target = EvidenceReceipts.shutdownPreparePath(dir, label, bootInstanceId);
            receiptAPath = target.toString();
            Map<String, Object> f = new LinkedHashMap<>();
            f.put("bootInstanceId", bootInstanceId);
            f.put("launchNonce", resolution == null ? "standalone" : resolution.launchNonce());
            f.put("outerRunId", resolution == null || resolution.intent() == null
                    ? "" : nullToEmpty(resolution.intent().outerRunId()));
            f.put("stage", resolveStageDir().toString());
            f.put("bootLabelOrPhase", label);
            f.put("paperPid", ProcessHandle.current().pid());
            f.put("dbMode", resolution == null ? "closed" : resolution.dbMode());
            f.put("winner", clean ? "CLEAN_DRAIN" : "NONE");
            f.put("ingressClosed", true);
            f.put("trackedActiveOpsRemaining", gate.activeOpsRemaining());
            f.put("unresolvedCoreCallsRemaining", gate.unresolvedCoreCallsRemaining());
            f.put("inFlightCoreIoRemaining", coreIo == null ? 0 : activeCount(coreIo));
            f.put("inFlightEvidenceIoRemaining", evidenceIo == null ? 0 : activeCount(evidenceIo));
            f.put("pendingCallbacksRemaining", measuredPendingCallbacks());
            f.put("writerPendingTasks", dbWriter == null ? 0 : dbWriter.pendingTasks());
            f.put("walCheckpointBusy", checkpoint == null ? 0L : checkpoint.busy());
            f.put("walCheckpointed", checkpoint == null ? 0L : checkpoint.checkpointed());
            f.put("walCheckpointSkippedReadonly", checkpoint != null
                    ? checkpoint.skippedReadonly() : database != null && database.isReadOnly());
            f.put("connectionClosed", clean);
            f.put("drainTimedOut", timedOut);
            f.put("preparedBeforeDisable", clean);
            f.put("unexpectedStop", false);
            f.put("cleanPrepare", clean);
            f.put("closedAtEpochMs", System.currentTimeMillis());
            return EvidenceReceipts.writeAtomicJson(target, EvidenceReceipts.toJson(f));
        } catch (IOException e) {
            return null;
        }
    }

    private int activeCount(ExecutorService exec) {
        return exec instanceof java.util.concurrent.ThreadPoolExecutor tpe ? tpe.getActiveCount() : 0;
    }

    /** Measured queued-callback depth across all three executors (never a hardcoded 0). */
    private int measuredPendingCallbacks() {
        int total = 0;
        if (coreIo != null) {
            total += coreIo.getQueue().size();
        }
        if (evidenceIo != null) {
            total += evidenceIo.getQueue().size();
        }
        if (dbWriter != null) {
            total += dbWriter.pendingTasks();
        }
        return total;
    }

    /**
     * Step 4a bounded termination confirmation for tv-core-io and tv-evidence-io
     * (tv-db-writer follows after the JDBC close inside {@link #closeDatabaseBounded}).
     * Returns false when any pool fails to terminate within the overall deadline.
     */
    private boolean shutdownBoundedExecutors(long overallDeadlineNanos) {
        boolean coreOk = coreIo == null || TvExecutorFactory.shutdownBounded(coreIo,
                Math.max(0L, Math.min(millisRemaining(overallDeadlineNanos), 1_000L)));
        boolean evidenceOk = evidenceIo == null || evidenceIo == coreIo
                || TvExecutorFactory.shutdownBounded(evidenceIo,
                        Math.max(0L, Math.min(millisRemaining(overallDeadlineNanos), 1_000L)));
        return coreOk && evidenceOk;
    }

    private record DbCloseOutcome(boolean closed, TvDatabase.CheckpointResult checkpoint) {}

    private DbCloseOutcome closeDatabaseBounded(long overallDeadlineNanos) {
        if (database == null) {
            boolean writerOk = dbWriter == null || dbWriter.shutdownBounded(
                    Math.max(0L, Math.min(millisRemaining(overallDeadlineNanos), 1_000L)));
            return new DbCloseOutcome(writerOk, null);
        }
        TvDatabase.CheckpointResult cp = null;
        try {
            Future<TvDatabase.CheckpointResult> checkpoint = dbWriter.submit(
                    (java.util.concurrent.Callable<TvDatabase.CheckpointResult>) database::walCheckpointTruncate);
            long rem = millisRemaining(overallDeadlineNanos);
            cp = checkpoint.get(Math.max(1L, rem), TimeUnit.MILLISECONDS);
            if (!cp.skippedReadonly() && (cp.busy() != 0L || cp.log() != 0L || cp.checkpointed() != cp.log())) {
                return new DbCloseOutcome(false, cp);
            }
            Future<?> closeFuture = dbWriter.submit((Runnable) () -> {
                try {
                    database.close();
                } catch (Exception ignored) {}
            });
            rem = millisRemaining(overallDeadlineNanos);
            closeFuture.get(Math.max(1L, Math.min(rem, 1_000L)), TimeUnit.MILLISECONDS);
            dbOpened = false;
            boolean writerOk = dbWriter.shutdownBounded(
                    Math.max(0L, Math.min(millisRemaining(overallDeadlineNanos), 1_000L)));
            return new DbCloseOutcome(writerOk, cp);
        } catch (Exception e) {
            return new DbCloseOutcome(false, cp);
        }
    }

    private void freezeFromMemory(String failureReason) {
        gate.freezeSnapshot(new DispatchGate.FrozenSnapshot(
                bootInstanceId, gate.shutdownWinner(), receiptAPath, receiptASha256,
                gate.lifecycleState(), failureReason,
                gate.unresolvedCoreCallsRemaining(), gate.activeOpsRemaining()));
    }

    private static long millisRemaining(long deadlineNanos) {
        return TimeUnit.NANOSECONDS.toMillis(deadlineNanos - System.nanoTime());
    }

    private static void awaitQuiet(ExecutorService exec, long ms) {
        try {
            exec.awaitTermination(Math.max(0L, ms), TimeUnit.MILLISECONDS);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }

    @Override
    public void onDisable() {
        shutdownLaneB3Components();
        long deadline = System.nanoTime() + 3_000_000_000L;
        if (gate == null) {
            return;
        }
        LifecycleState state = gate.lifecycleState();
        if (state == LifecycleState.STOPPED) {
            return;
        }
        if (state == LifecycleState.RUNNING || state == LifecycleState.DRAINING) {
            gate.triggerEmergencyDisable();
            Thread drain = shutdownDrainThread;
            if (drain != null && drain.isAlive()) {
                drain.interrupt();
                try {
                    drain.join(Math.max(0L, Math.min(1_000L, millisRemaining(deadline))));
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                }
            }
        }
        boolean locked = false;
        try {
            locked = shutdownPublishLock.tryLock(Math.max(0L, millisRemaining(deadline)), TimeUnit.MILLISECONDS);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
        if (!locked) {
            // Lock-out fallback: single CAS attempt only, never overwrite a clean winner.
            boolean won = gate.tryEmergencyWinner();
            if (won) {
                freezeFromMemory("EMERGENCY_DISABLE_LOCK_TIMEOUT");
            } else {
                gate.freezeSnapshot(new DispatchGate.FrozenSnapshot(
                        bootInstanceId, gate.shutdownWinner(), receiptAPath, receiptASha256,
                        gate.lifecycleState(), "DISABLE_LOCK_TIMEOUT",
                        gate.unresolvedCoreCallsRemaining(), gate.activeOpsRemaining()));
            }
            gate.transitionLifecycle(gate.lifecycleState(), LifecycleState.STOPPED);
            if (gate.lifecycleState() != LifecycleState.STOPPED) {
                forceStopped();
            }
            return;
        }
        try {
            LifecycleState current = gate.lifecycleState();
            ShutdownWinner winner = gate.shutdownWinner();
            if (current == LifecycleState.DRAINED && winner == ShutdownWinner.CLEAN_DRAIN) {
                // Branch 1 (clean drain complete): executors + JDBC were already
                // terminated/closed in Step 4a, so this branch waits 0ms and
                // leaves receipt A untouched.
                forceStopped();
            } else if (current == LifecycleState.DRAIN_TIMEOUT || current == LifecycleState.DRAIN_FAILED) {
                // Branch 2 (design section 3.2 stage B): executor (core/evidence)
                // stop first (shutdownRemainingQuiet), then the bounded JDBC
                // close on the still-accepting writer (closeDatabaseQuiet,
                // which stops the writer only after the close attempt);
                // receipt A never overwritten.
                if (winner == ShutdownWinner.NONE) {
                    gate.tryEmergencyWinner();
                }
                shutdownRemainingQuiet(deadline);
                closeDatabaseQuiet(deadline);
                forceStopped();
            } else if (current == LifecycleState.RUNNING || current == LifecycleState.DRAINING) {
                // Branch 3 (EMERGENCY_DISABLE): main thread performs NO synchronous
                // file I/O (no force/read-back/rename) and no worker/JDBC waiting;
                // only the CAS winner, the in-memory freeze and reference release.
                gate.tryEmergencyWinner();
                freezeFromMemory("EMERGENCY_DISABLE");
                forceStopped();
            } else if (current == LifecycleState.STOPPED) {
                // Branch 4: idempotent no-op.
            }
        } finally {
            shutdownPublishLock.unlock();
        }
    }

    private void forceStopped() {
        // Lifecycle STOPPED has no defined predecessor CAS pair for every path; use CAS loops.
        while (gate.lifecycleState() != LifecycleState.STOPPED) {
            LifecycleState cur = gate.lifecycleState();
            if (!gate.transitionLifecycle(cur, LifecycleState.STOPPED)) {
                // concurrent transition: retry observation
                if (gate.lifecycleState() == LifecycleState.STOPPED) {
                    break;
                }
            }
        }
    }

    /**
     * Branch-2 first step: stops only {@code tv-core-io} / {@code tv-evidence-io}.
     * The writer is deliberately NOT stopped here: the following
     * {@link #closeDatabaseQuiet(long)} must still be able to submit the bounded
     * JDBC close to the writer (an early writer shutdown would make that submit
     * fail with {@link RejectedExecutionException} and leak the connection).
     * Package-private for the branch-2 ordering test ({@code FuguTvPlugin}
     * itself cannot be constructed outside a Paper classloader).
     */
    void shutdownRemainingQuiet(long deadline) {
        shutdownRemainingQuiet(coreIo, evidenceIo, deadline);
    }

    /** Static core of {@link #shutdownRemainingQuiet(long)} on explicit executors. */
    static void shutdownRemainingQuiet(ExecutorService coreIo, ExecutorService evidenceIo, long deadline) {
        long budget = Math.max(0L, Math.min(1_000L, millisRemaining(deadline)));
        if (coreIo != null) {
            coreIo.shutdown();
            awaitQuiet(coreIo, budget);
        }
        if (evidenceIo != null) {
            evidenceIo.shutdown();
            awaitQuiet(evidenceIo, budget);
        }
    }

    /**
     * Bounded JDBC close from onDisable's abnormal branches: the close itself runs on
     * tv-db-writer and the main thread waits at most the remaining 3,000ms budget via
     * {@code get(remaining)}; on timeout it proceeds to STOPPED without blocking
     * (never a direct synchronized {@code database.close()} on the main thread).
     * The writer's own bounded shutdown runs last, on every exit path (success,
     * timeout, rejection or failure), so the writer always terminates after the
     * close attempt. Package-private for the branch-2 ordering test.
     */
    void closeDatabaseQuiet(long deadline) {
        if (closeDatabaseQuiet(database, dbWriter, dbOpened, deadline)) {
            dbOpened = false;
        }
    }

    /**
     * Static core of {@link #closeDatabaseQuiet(long)}. Returns {@code true} only
     * when the JDBC close completed on the writer within the deadline; the
     * writer's bounded shutdown (remaining time, at most 1,000ms) is attempted
     * in {@code finally} on every path, including a rejected submit.
     */
    static boolean closeDatabaseQuiet(TvDatabase database, TvDbWriter dbWriter, boolean opened, long deadline) {
        try {
            if (database == null || !opened || dbWriter == null) {
                return false;
            }
            long remaining = millisRemaining(deadline);
            if (remaining <= 0L) {
                return false;
            }
            Future<?> closeFuture;
            try {
                closeFuture = dbWriter.submit((Runnable) () -> {
                    try {
                        database.close();
                    } catch (Exception ignored) {
                        // close outcome is best-effort inside the overall deadline
                    }
                });
            } catch (RejectedExecutionException e) {
                return false;
            }
            try {
                closeFuture.get(Math.max(1L, remaining), TimeUnit.MILLISECONDS);
                return true;
            } catch (java.util.concurrent.TimeoutException e) {
                closeFuture.cancel(true);
                // proceed to STOPPED; the connection is abandoned non-reusable
                return false;
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                closeFuture.cancel(true);
                return false;
            } catch (Exception ignored) {
                // bounded best effort inside overall deadline; state stays STOPPED/non-reusable
                return false;
            }
        } finally {
            if (dbWriter != null) {
                try {
                    dbWriter.shutdownBounded(
                            Math.max(0L, Math.min(1_000L, millisRemaining(deadline))));
                } catch (Throwable ignored) {
                    // bounded shutdown was attempted; never block STOPPED on it
                }
            }
        }
    }

    // ---------------- public Lane-B3 wiring surface ----------------

    /**
     * Computes the status cache directly from the DB. Must run on the writer
     * thread (startup recovery) or inside a writer task ({@link #refreshStatusCacheAsync}).
     */
    private void refreshStatusCacheFromDb(List<RecoveryClassifier.TableCounts> counts) {
        if (database == null) {
            return;
        }
        try {
            Map<String, Long> cas = new LinkedHashMap<>();
            cas.put("charge", database.queryLong("SELECT COALESCE(SUM(cas_charge_reservations),0) FROM tv_orders"));
            cas.put("delivery", database.queryLong("SELECT COALESCE(SUM(cas_delivery_reservations),0) FROM tv_orders"));
            cas.put("pickupDelivery", database.queryLong(
                    "SELECT COALESCE(SUM(cas_delivery_reservations),0) FROM tv_furniture_ops"));
            cas.put("fund", database.verifyCompiled()
                    ? database.queryLong("SELECT COALESCE(SUM(cas_submit_reservations),0) FROM tv_verify_funding_ops")
                    : 0L);
            cachedCasReservations = Collections.unmodifiableMap(cas);
            if (counts != null) {
                cachedClassificationCounts = List.copyOf(counts);
            }
            // Same writer thread: republish playback snapshots/queues to the
            // main-thread cache so main-thread reads never block on the DB.
            if (playbackManager != null) {
                playbackManager.refreshCacheFromDb();
            }
        } catch (Exception ignored) {
            // keep the previous cache (status never performs a synchronous main-thread DB query)
        }
    }

    /** Async cache refresh on tv-db-writer; admin status reads only the cached values. */
    public void refreshStatusCacheAsync() {
        if (database == null || dbWriter == null || gate.dbClosingOrClosed()) {
            return;
        }
        try {
            dbWriter.submit(() -> {
                try {
                    refreshStatusCacheFromDb(database.classifyCounts(bootInstanceId));
                } catch (Exception ignored) {
                    // keep previous cache
                }
                return null;
            });
        } catch (RejectedExecutionException ignored) {
            // keep previous cache
        }
    }

    /** Cached CAS reservation totals (pre-aggregated off the main thread). */
    public Map<String, Long> cachedPersistedCasReservations() {
        return cachedCasReservations;
    }

    /** Cached U_old / I_classified / T_clean counts per target table. */
    public List<RecoveryClassifier.TableCounts> cachedClassificationCounts() {
        return cachedClassificationCounts;
    }

    public AdminStatusSnapshot adminStatusSnapshot() {
        DispatchGate.FrozenSnapshot frozen = null;
        // Never query the DB synchronously on the calling (main) thread: serve the
        // pre-aggregated cache (CAS totals + U_old/I_classified/T_clean counts).
        Map<String, Long> persisted = cachedCasReservations;
        if (gate.dbClosingOrClosed() || gate.lifecycleState() == LifecycleState.DRAINED
                || gate.lifecycleState() == LifecycleState.DRAIN_TIMEOUT
                || gate.lifecycleState() == LifecycleState.DRAIN_FAILED
                || gate.lifecycleState() == LifecycleState.STOPPED) {
            frozen = gate.frozenOrMemorySnapshot(receiptAPath, receiptASha256, null);
        }
        Map<String, Boolean> features = new LinkedHashMap<>();
        for (TvPluginConfig.Feature f : TvPluginConfig.Feature.values()) {
            features.put(f.key(), config.effectiveEnabled(f, metadata.verifyHarnessCompiled()));
        }
        return new AdminStatusSnapshot(
                bootInstanceId, resolution == null ? "standalone" : resolution.launchNonce(),
                metadata.releaseChannel(), metadata.verifyHarnessCompiled(),
                resolution == null ? "closed" : resolution.dbMode(),
                startupPhase.get(), gate.lifecycleState(), gate.shutdownWinner(),
                gate.unresolvedCoreCallsRemaining(), gate.activeOpsRemaining(),
                features, persisted,
                economyBridge == null ? new TvEconomyBridge.BootApiInvocations(0, 0, 0, 0)
                        : economyBridge.bootApiInvocations(),
                frozen);
    }

    public boolean awaitStartupRecovery(long timeoutMs) throws InterruptedException {
        return startupRecoveryDone.await(Math.max(0L, timeoutMs), TimeUnit.MILLISECONDS);
    }

    public String bootInstanceId() { return bootInstanceId; }
    public TvBuildMetadata buildMetadata() { return metadata; }
    public TvPluginConfig pluginConfig() { return config; }
    public DispatchGate dispatchGate() { return gate; }
    public LaunchIntentResolver.Resolution launchResolution() { return resolution; }
    public TvDatabase database() { return database; }
    public TvDbWriter dbWriter() { return dbWriter; }
    public ExecutorService coreIoExecutor() { return coreIo; }
    public ExecutorService evidenceIoExecutor() { return evidenceIo; }
    public TvFurnitureManager furnitureManager() { return furnitureManager; }
    /** TV item factory/identity helper, exposed for Lane B3-Code wiring. */
    public TvItems tvItems() { return items; }
    public TvSpatialLockIndex spatialIndex() { return spatialIndex; }
    public PendingCellBarrier pendingBarrier() { return pendingBarrier; }
    public TvEconomyBridge economyBridge() { return economyBridge; }
    public TvTraderUnlockBridge traderUnlockBridge() { return traderBridge; }
    public TvPurchaseService purchaseService() { return purchaseService; }
    public Optional<TvVerifyExtension> verifyExtension() { return Optional.ofNullable(verifyExtension); }
    public StartupRecoveryPhase startupRecoveryPhase() { return startupPhase.get(); }
    public boolean isDbOpened() { return dbOpened; }
    public Path receiptAPath() { return receiptAPath.isBlank() ? null : Path.of(receiptAPath); }
    public String receiptASha256() { return receiptASha256; }
    public ReentrantLock shutdownPublishLock() { return shutdownPublishLock; }
    public TvCatalogService catalogService() { return catalogService; }
    public TvPlaybackManager playbackManager() { return playbackManager; }
    public TvSubscriptionManager subscriptionManager() { return subscriptionManager; }
    public TvActorSessionRegistry actorSessionRegistry() { return actorRegistry; }
    /** Alias matching the {@code TvCommand.Context} naming. */
    public TvActorSessionRegistry actorRegistry() { return actorRegistry; }
    public TvChannelHandler channelHandler() { return channelHandler; }
    public TvCommand tvCommand() { return tvCommand; }
    public TvHubPanelProvider hubPanelProvider() { return hubPanelProvider; }
    /** Wave 2B B-238 equipment provider (registered only when {@link #equipmentProviderRegistered()}). */
    public TvEquipmentProvider equipmentProvider() { return equipmentProvider; }
    public boolean equipmentProviderRegistered() { return equipmentProviderRegistered; }
    /** Wave 2B FTC1/hub purchase delegation bridge (null-detached on shutdown). */
    public TvTraderPurchaseBridge traderPurchaseBridge() { return traderPurchaseBridge; }
    /** Wave 2B shared public-history store shared by catalog and playback recording. */
    public TvPublicHistoryStore publicHistoryStore() { return publicHistoryStore; }
    public TvResourcePackBridge resourcePackBridge() { return resourcePackBridge; }
    /** Reflection-only verify-gate handle (null in the general JAR); deliberately untyped. */
    public Object verifyGate() { return verifyGate; }
}
