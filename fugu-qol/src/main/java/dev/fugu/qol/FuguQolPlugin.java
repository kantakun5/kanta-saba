package dev.fugu.qol;

import dev.fugu.qol.command.BedsCommand;
import dev.fugu.qol.command.ChunkLoaderCommand;
import dev.fugu.qol.command.QolCommand;
import dev.fugu.qol.feature.b243c3.B243c3ExternalPluginGuards;
import dev.fugu.qol.feature.b243ce2.B243ce2ExternalPluginGuards;
import dev.fugu.qol.feature.concrete.ConcreteMixerListener;
import dev.fugu.qol.feature.concrete.ConcreteMixerPorts;
import dev.fugu.qol.feature.concrete.ConcreteMixerService;
import dev.fugu.qol.feature.concrete.ConcreteMixerStore;
import dev.fugu.qol.feature.concrete.frames.InvisibleFramesListener;
import dev.fugu.qol.feature.concrete.frames.InvisibleFramesStore;
import dev.fugu.qol.feature.creeper.ChunkSealTracker;
import dev.fugu.qol.feature.creeper.CreeperMetrics;
import dev.fugu.qol.feature.creeper.CreeperRecoverListener;
import dev.fugu.qol.feature.creeper.CreeperRecoverService;
import dev.fugu.qol.feature.creeper.CreeperStore;
import dev.fugu.qol.feature.dragon.CoreSqliteVerifier;
import dev.fugu.qol.feature.dragon.DragonCorePort;
import dev.fugu.qol.feature.dragon.DragonRewardsListener;
import dev.fugu.qol.feature.dragon.DragonRewardsService;
import dev.fugu.qol.feature.light.AnvilRepairFeature;
import dev.fugu.qol.feature.light.AttackThroughFeature;
import dev.fugu.qol.feature.light.AttolloElevatorFeature;
import dev.fugu.qol.feature.light.AutoToolFeature;
import dev.fugu.qol.feature.light.CatnipFeature;
import dev.fugu.qol.feature.light.DoubleDoorsFeature;
import dev.fugu.qol.feature.light.DurabilityAlertFeature;
import dev.fugu.qol.feature.light.FarmProtectFeature;
import dev.fugu.qol.feature.light.InspectStickBridgeFeature;
import dev.fugu.qol.feature.light.KnockOnDoorFeature;
import dev.fugu.qol.feature.light.LightningBoostFeature;
import dev.fugu.qol.feature.light.MultiBedRespawnFeature;
import dev.fugu.qol.feature.light.NoEndermanGriefFeature;
import dev.fugu.qol.feature.light.NoMoreAxolotlDespawnsFeature;
import dev.fugu.qol.feature.light.PeriodicAnnouncementsFeature;
import dev.fugu.qol.feature.light.SnowballFightFeature;
import dev.fugu.qol.feature.light.StopDropNRollFeature;
import dev.fugu.qol.feature.light.TotemReplacerFeature;
import dev.fugu.qol.feature.loader.FuelChunkLoaderListener;
import dev.fugu.qol.feature.loader.FuelChunkLoaderService;
import dev.fugu.qol.feature.loader.LoaderProtectionPort;
import dev.fugu.qol.feature.loader.LoaderWorldPort;
import dev.fugu.qol.recovery.ApplyStartedRegistry;
import dev.fugu.qol.recovery.QolStageARecovery;
import dev.fugu.qol.spi.QolSpiInstaller;
import dev.fugu.qol.spi.SpiPortHolder;
import dev.fugu.qol.store.PlayerBedStore;
import dev.fugu.qol.store.PlayerPrefsStore;
import java.lang.management.ManagementFactory;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Random;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.Executor;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.Supplier;
import java.util.logging.Level;
import org.bukkit.Bukkit;
import org.bukkit.Chunk;
import org.bukkit.Material;
import org.bukkit.World;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.player.PlayerJoinEvent;
import org.bukkit.event.player.PlayerQuitEvent;
import org.bukkit.event.server.PluginEnableEvent;
import org.bukkit.event.server.ServerLoadEvent;
import org.bukkit.persistence.PersistentDataType;
import org.bukkit.plugin.Plugin;
import org.bukkit.plugin.java.JavaPlugin;
import org.bukkit.scheduler.BukkitTask;

/**
 * FuguQoL entry point (Wave 1a foundation + Wave 2c final wiring).
 *
 * <p>Lifecycle invariants (unchanged from Wave 1a): {@link #onLoad()} is the Stage A entry
 * (strict disk config, {@code qol.db} open, boot-identity log, then {@link QolStageARecovery}
 * over the static disk while {@code Bukkit.getWorlds().isEmpty()}); {@link #onEnable()} is
 * Stage B preparation and safe-stops when Stage A failed or the DB is not HEALTHY;
 * {@code intakeOpen} flips only on {@code ServerLoadEvent(STARTUP)};
 * {@link #isIntakeOpen()} re-checks live health on every call; {@link #onDisable()} runs the
 * bounded 5,000&nbsp;ms database stop last. The QoL SPI types are never exposed by this class:
 * Stage B lazily installs the real SPI ports through {@link QolSpiInstaller} into the
 * {@link SpiPortHolder} every feature already delegates to (call-site
 * {@code try/catch (LinkageError)}), and Profile S (no {@code FuguCore}) keeps the holder's
 * fail-closed / vanilla-retreat defaults under {@code QolStandaloneGuard}; the reflective bag
 * adapter likewise needs no SPI types.
 */
public final class FuguQolPlugin extends JavaPlugin implements Listener {

    private static final String PLUGIN_NAME = "FuguQoL";

    private QolDatabase database;
    private PlayerDatVerifier datVerifier;
    private ChunkActivationGuard chunkGuard;
    private QolConfig qolConfig;
    private QolStandaloneGuard standaloneGuard;
    /** Dynamic SPI port holder (no QoL SPI type is ever exposed by this class; see {@link SpiPortHolder}). */
    private SpiPortHolder spiHolder;
    private final QolStandaloneInventoryScanner inventoryScanner = new QolStandaloneInventoryScanner();

    private QolStageARecovery stageARecovery;
    private PlayerPrefsStore prefsStore;
    private PlayerBedStore bedStore;
    private ConcreteMixerStore concreteStore;
    private InvisibleFramesStore invisibleFramesStore;
    private CreeperStore creeperStore;
    private ConcreteMixerService concreteService;
    private ConcreteMixerListener concreteListener;
    private InvisibleFramesListener invisibleFramesListener;
    private CreeperRecoverService creeperService;
    private CreeperRecoverListener creeperListener;
    private DragonRewardsService dragonService;
    private DragonRewardsListener dragonListener;
    private ExecutorService dragonVerifierExecutor;
    private FuelChunkLoaderService loaderService;
    private FuelChunkLoaderListener loaderListener;
    private LoaderWorldPort loaderWorldPort;
    private InspectStickBridgeFeature inspectStickFeature;
    private B243c3ExternalPluginGuards b243c3Guards;
    private B243ce2ExternalPluginGuards b243ce2Guards;
    private PeriodicAnnouncementsFeature announcementsFeature;
    private BukkitTask tickTaskEveryTick;
    private BukkitTask tickTaskEvery4Ticks;
    private BukkitTask tickTaskEvery20Ticks;

    private volatile boolean intakeOpen;
    private volatile boolean shuttingDown;
    private volatile boolean stageAComplete;
    /** True once Stage B (STARTUP ServerLoad) opened intake; survives a failed reload so a
     * later successful {@code /qol reload} can safely reopen intake (all other gates re-checked). */
    private volatile boolean stageBReached;
    private volatile boolean configValid = true;
    /** Whole-ledger apply-started registry; generated once, held for shutdown convergence. */
    private final ApplyStartedRegistry applyStartedRegistry = new ApplyStartedRegistry();
    /** Real login-session UUID per online player (issued on join, revoked on quit; never the player UUID). */
    private final ConcurrentHashMap<UUID, UUID> loginSessions = new ConcurrentHashMap<>();
    /** diag {@code spi_matrix} source (Wave 1b swaps this supplier at SPI registration). */
    private volatile Supplier<List<String>> spiMatrixSupplier = List::of;
    /** True when worlds were already loaded at plugin load, so static Stage A verification was skipped. */
    private volatile boolean staticVerificationSkipped;
    private final AtomicBoolean onLoadAttempted = new AtomicBoolean(false);
    private volatile String serverDirHash = "";

    @Override
    public void onLoad() {
        if (!onLoadAttempted.compareAndSet(false, true)) {
            getLogger().warning("FuguQoL onLoad の再入を拒否しました (Stage A は 1 回のみ実行します)");
            return;
        }
        long jvmStartMs = ManagementFactory.getRuntimeMXBean().getStartTime();
        try {
            if (!Files.exists(configPath())) {
                saveDefaultConfig();
            }
            // Strict disk load ONLY: the raw config.yml is read and parsed with syntax errors
            // propagated (never the reloadable in-memory config, which would silently fall back
            // to bundled defaults = every feature ON). Any syntax break, I/O failure or semantic
            // error shrinks fail-closed to allDisabled + intake closed.
            try {
                qolConfig = QolConfig.loadStrict(configPath());
                configValid = true;
            } catch (Exception ex) {
                configValid = false;
                qolConfig = QolConfig.allDisabled();
                intakeOpen = false;
                getLogger()
                        .log(
                                Level.SEVERE,
                                "config.yml の厳密パースに失敗したため全機能 OFF (休止) で縮退します: " + ex.getMessage(),
                                ex);
            }
            // Stage A: with load: STARTUP no world is loaded yet, so the disk is 100% static.
            boolean worldsEmpty = Bukkit.getWorlds() == null || Bukkit.getWorlds().isEmpty();
            datVerifier = new PlayerDatVerifier();
            chunkGuard = new ChunkActivationGuard();
            standaloneGuard = new QolStandaloneGuard();
            database = new QolDatabase(getDataFolder().toPath().resolve(QolDatabase.DB_FILE_NAME), getLogger());
            database.open();
            getLogger()
                    .info(
                            "[FUGU-BOOT-IDENTITY] plugin="
                                    + PLUGIN_NAME
                                    + " boot_id="
                                    + database.bootId()
                                    + " boot_gen="
                                    + database.bootGen()
                                    + " pid="
                                    + database.jvmPid()
                                    + " start_ms="
                                    + jvmStartMs);
            // Stage A recovery over the static disk (blocking startup-only entry, exactly like
            // database.open()). When worlds are already loaded the recovery itself forbids every
            // static read, quarantines all non-terminal heads and reports
            // staticVerificationSkipped=true, which keeps Stage B intake closed forever.
            Path serverDir = serverDirPath();
            stageARecovery = new QolStageARecovery(
                    database,
                    serverDir,
                    datVerifier,
                    new CoreSqliteVerifier(resolveCoreDbPath(serverDir)),
                    () -> Bukkit.getWorlds() == null || Bukkit.getWorlds().isEmpty(),
                    () -> new DragonCorePort.JvmIdentity(ProcessHandle.current().pid(), jvmStartMs),
                    resolveBagsYml(serverDir));
            var report = stageARecovery.runStageA(System.currentTimeMillis());
            staticVerificationSkipped = report.staticVerificationSkipped();
            getLogger()
                    .info(
                            "FuguQoL Stage A 完了: heads="
                                    + report.headsEvaluated()
                                    + " committed="
                                    + report.committed()
                                    + " review_required="
                                    + report.reviewRequired()
                                    + " loaders_review_required="
                                    + report.loadersReviewRequired()
                                    + " claims_review_required="
                                    + report.claimsReviewRequired()
                                    + " payouts_unknown="
                                    + report.payoutsUnknown()
                                    + " static_verification_skipped="
                                    + report.staticVerificationSkipped()
                                    + " elapsed_ms="
                                    + report.elapsedMs());
            if (!worldsEmpty) {
                // Dynamic-reload style entry: static .mca reads are forbidden; pending world ops
                // are quarantined by the Stage A matrix instead of being guessed.
                // Stage B must never open intake in this state (see StageBListener).
                getLogger()
                        .warning("Stage A: worlds already loaded at plugin load; static .mca verification is skipped (fail-closed).");
            }
            stageAComplete = true;
        } catch (Exception ex) {
            getLogger().log(Level.SEVERE, "FuguQoL Stage A 初期化に失敗しました", ex);
            stageAComplete = false;
        }
    }

    @Override
    public void onEnable() {
        // Stage A runs exactly once in onLoad(); onEnable never creates a second QolDatabase.
        // A failed/absent Stage A or a non-HEALTHY database is a fail-closed safe stop.
        if (!onLoadAttempted.get() || !stageAComplete || database == null || database.dbHealth() != QolDatabase.DbHealth.HEALTHY) {
            getLogger()
                    .severe(
                            "FuguQoL Stage A が完了していないか DB が HEALTHY ではありません (stageAComplete="
                                    + stageAComplete
                                    + ", dbHealth="
                                    + (database == null ? "null" : database.dbHealth())
                                    + ")。安全停止します。");
            getServer().getPluginManager().disablePlugin(this);
            return;
        }
        try {
            serverDirHash = computeServerDirHash(getServer().getPluginsFolder().toPath().getParent());
        } catch (Exception ex) {
            serverDirHash = "";
            getLogger().log(Level.WARNING, "FuguQoL server_dir_hash の計算に失敗しました", ex);
        }
        try {
            wireFeatures();
        } catch (Throwable ex) {
            // Any construction failure is a fail-closed safe stop (never half-wired fail-open).
            getLogger().log(Level.SEVERE, "FuguQoL 機能の結線に失敗したため安全停止します", ex);
            getServer().getPluginManager().disablePlugin(this);
            return;
        }
        initializeLoginSessionsForOnlinePlayers();
        getServer().getPluginManager().registerEvents(this, this);
        getServer().getPluginManager().registerEvents(new StageBListener(), this);

        // Stage B preparation: deployed-inventory vs live manager standalone decision (logged only
        // in Wave 1a; SPI registration arrives with the QoL SPI package in Wave 1b). The inventory
        // scan always consumes the 3-route --add-plugin extraction result (never assumes known).
        try {
            var addPluginArgs = resolveAddPluginArgs();
            var inventory =
                    inventoryScanner.scan(getServer().getPluginsFolder().toPath(), addPluginArgs.paths(), addPluginArgs.known());
            List<String> loaded = new ArrayList<>();
            for (var plugin : getServer().getPluginManager().getPlugins()) {
                loaded.add(plugin.getName());
            }
            var decision = standaloneGuard.evaluate(inventory, loaded);
            getLogger().info("FuguQoL standalone 判定: safe=" + decision.standaloneSafe() + " (" + decision.reason() + ")");
            if (spiHolder != null) {
                spiHolder.setStandaloneVanilla(decision.standaloneSafe());
            }
        } catch (RuntimeException ex) {
            getLogger().log(Level.WARNING, "FuguQoL 配備インベントリ走査に失敗しました (UNKNOWN として扱います)", ex);
        }
    }

    /**
     * Wave 2c final wiring: every store/service/listener/command/periodic task. External ports
     * are dynamic delegating views over the {@link SpiPortHolder}: until the Stage B SPI install
     * they answer fail-closed (Profile S vanilla retreat when standalone-safe), and the install
     * swaps in the real SPI adapters without re-registering any feature. The concrete bag port
     * uses the reflection-isolated {@code BagQueryService} adapter and the concrete dat port is
     * backed by the real {@link PlayerDatVerifier}. Light features read the live config through
     * {@link #currentConfig()} so {@code /qol reload} takes effect without re-registering them.
     */
    private void wireFeatures() {
        spiHolder = new SpiPortHolder(new ConcreteMixerPorts.ReflectiveBagContentsAdapter());
        var lightPorts = spiHolder.lightPorts();
        var concretePorts = spiHolder.concretePorts();
        var creeperPorts = spiHolder.creeperPorts();
        LoaderProtectionPort loaderProtection = spiHolder.loaderProtectionPort();
        long bootGen = database.bootGen();

        prefsStore = new PlayerPrefsStore(database);
        bedStore = new PlayerBedStore(database);
        concreteStore = new ConcreteMixerStore(database);
        invisibleFramesStore = new InvisibleFramesStore(database);
        creeperStore = new CreeperStore(database);

        concreteService = new ConcreteMixerService(
                concreteStore, concretePorts, this::qolConfig, this::isIntakeOpen, () -> bootGen);
        var concreteListener0 = new ConcreteMixerListener(
                this,
                concreteService,
                concretePorts,
                createDatVerificationPort(datVerifier),
                this::sessionIdOf,
                applyStartedRegistry);
        concreteListener = concreteListener0;
        invisibleFramesListener = new InvisibleFramesListener(
                this,
                invisibleFramesStore,
                concretePorts,
                () -> currentConfig().featureEnabled(QolConfig.Feature.Q11_INVISIBLE_FRAMES),
                this::isIntakeOpen,
                () -> currentConfig().featureEnabled(QolConfig.Feature.Q11_INVISIBLE_FRAMES),
                createFrameDatVerificationPort(datVerifier),
                () -> shuttingDown,
                () -> bootGen,
                this::sessionIdOf,
                applyStartedRegistry);

        var creeperTracker = new ChunkSealTracker(bootGen);
        creeperService = new CreeperRecoverService(
                creeperStore, creeperPorts, this::qolConfig, creeperTracker, new CreeperMetrics(), applyStartedRegistry);
        creeperListener = new CreeperRecoverListener(
                this,
                creeperService,
                creeperStore,
                this::qolConfig,
                creeperPorts,
                this::isIntakeOpen,
                () -> shuttingDown,
                () -> database != null && database.dbHealth() == QolDatabase.DbHealth.HEALTHY);

        dragonVerifierExecutor = Executors.newFixedThreadPool(
                2,
                runnable -> {
                    Thread thread = new Thread(runnable, "fuguqol-dragon-verifier");
                    thread.setDaemon(true);
                    return thread;
                });
        dragonService = new DragonRewardsService(
                database,
                spiHolder.dragonCorePort(),
                new CoreSqliteVerifier(resolveCoreDbPath(serverDirPath())),
                dragonVerifierExecutor);
        dragonListener = new DragonRewardsListener(
                this,
                dragonService,
                this::qolConfig,
                () -> currentConfig().featureEnabled(QolConfig.Feature.Q16_DRAGON_DMG),
                this::isIntakeOpen,
                () -> bootGen);

        loaderWorldPort = createPaperLoaderWorldPort(this);
        Executor mainThreadExecutor = r -> {
            if (Bukkit.isPrimaryThread()) {
                r.run();
            } else {
                Bukkit.getScheduler().runTask(this, r);
            }
        };
        loaderService = new FuelChunkLoaderService(
                database, this::qolConfig, chunkGuard, loaderProtection, mainThreadExecutor, applyStartedRegistry);
        loaderListener = new FuelChunkLoaderListener(
                this,
                loaderService,
                loaderWorldPort,
                loaderProtection,
                this::qolConfig,
                this::isIntakeOpen,
                () -> shuttingDown,
                datVerifier,
                mainThreadExecutor,
                () -> Bukkit.getOnlinePlayers().size(),
                applyStartedRegistry);

        inspectStickFeature = new InspectStickBridgeFeature(this, this::currentConfig, lightPorts, this::isIntakeOpen);
        try {
            b243c3Guards = B243c3ExternalPluginGuards.register(this);
        } catch (LinkageError | RuntimeException ex) {
            // Profile S isolation: SPI classes may be absent; guards must never break wiring.
            b243c3Guards = null;
            getLogger().log(Level.WARNING, "B-243c-3 外部プラグインガードの結線をスキップしました", ex);
        }
        try {
            b243ce2Guards = B243ce2ExternalPluginGuards.register(this);
        } catch (LinkageError | RuntimeException ex) {
            // Profile S isolation: SPI classes may be absent; guards must never break wiring.
            b243ce2Guards = null;
            getLogger().log(Level.WARNING, "B-243c-e2 外部プラグインガードの結線をスキップしました", ex);
        }
        announcementsFeature = new PeriodicAnnouncementsFeature(this, this::currentConfig, this::isIntakeOpen);

        var manager = getServer().getPluginManager();
        manager.registerEvents(concreteListener0, this);
        manager.registerEvents(invisibleFramesListener, this);
        manager.registerEvents(creeperListener, this);
        manager.registerEvents(dragonListener, this);
        manager.registerEvents(loaderListener, this);
        manager.registerEvents(inspectStickFeature, this);
        manager.registerEvents(new PrefsLifecycleListener(), this);
        // Light features (Q-01..Q-23 minus the heavy services above and Q-18 announcements):
        // every feature gets the explicit this::isIntakeOpen-supplying constructor.
        manager.registerEvents(
                new AnvilRepairFeature(
                        this,
                        this::currentConfig,
                        lightPorts,
                        database,
                        AnvilRepairFeature.datVerificationPort(datVerifier),
                        this::isIntakeOpen,
                        applyStartedRegistry),
                this);
        manager.registerEvents(
                new AttackThroughFeature(this::currentConfig, prefsStore, lightPorts, this::isIntakeOpen), this);
        manager.registerEvents(
                new AttolloElevatorFeature(this::currentConfig, prefsStore, lightPorts, this::isIntakeOpen), this);
        manager.registerEvents(
                new AutoToolFeature(this::currentConfig, prefsStore, lightPorts, this::isIntakeOpen), this);
        manager.registerEvents(new CatnipFeature(this::currentConfig, this::isIntakeOpen), this);
        manager.registerEvents(
                new DoubleDoorsFeature(this, this::currentConfig, prefsStore, lightPorts, this::isIntakeOpen), this);
        manager.registerEvents(
                new DurabilityAlertFeature(
                        this, this::currentConfig, prefsStore, lightPorts.durability(), this::isIntakeOpen),
                this);
        manager.registerEvents(new FarmProtectFeature(this::currentConfig, this::isIntakeOpen), this);
        manager.registerEvents(new KnockOnDoorFeature(this::currentConfig, prefsStore, this::isIntakeOpen), this);
        manager.registerEvents(
                new LightningBoostFeature(this::currentConfig, lightPorts, new Random(), this::isIntakeOpen), this);
        manager.registerEvents(
                new MultiBedRespawnFeature(this, this::currentConfig, bedStore, lightPorts, this::isIntakeOpen), this);
        manager.registerEvents(new NoEndermanGriefFeature(this::currentConfig, this::isIntakeOpen), this);
        manager.registerEvents(new NoMoreAxolotlDespawnsFeature(this::currentConfig, this::isIntakeOpen), this);
        manager.registerEvents(
                new SnowballFightFeature(this::currentConfig, lightPorts, this::isIntakeOpen), this);
        manager.registerEvents(new StopDropNRollFeature(this::currentConfig, prefsStore, this::isIntakeOpen), this);
        manager.registerEvents(
                new TotemReplacerFeature(this, this::currentConfig, prefsStore, lightPorts, this::isIntakeOpen), this);

        var qolCmd = new QolCommand(
                prefsStore,
                this::currentConfig,
                () -> database,
                () -> datVerifier,
                () -> chunkGuard,
                () -> creeperService == null ? null : creeperService.metrics(),
                inspectStickFeature,
                this::reloadConfigStrict,
                () -> serverDirHash,
                () -> standaloneGuard != null && standaloneGuard.isStandaloneSafe(),
                () -> spiMatrixJson(spiMatrixSupplier),
                () -> dragonService,
                this,
                () -> spiHolder == null ? "" : spiHolder.mendingFragment());
        var qolCommand = getCommand("qol");
        if (qolCommand != null) {
            qolCommand.setExecutor(qolCmd);
            qolCommand.setTabCompleter(qolCmd);
        }
        var chunkLoaderCmd = new ChunkLoaderCommand(loaderService, database, this, datVerifier, applyStartedRegistry);
        var chunkloaderCommand = getCommand("chunkloader");
        if (chunkloaderCommand != null) {
            chunkloaderCommand.setExecutor(chunkLoaderCmd);
            chunkloaderCommand.setTabCompleter(chunkLoaderCmd);
        }
        var bedsCmd = new BedsCommand(bedStore, this);
        var bedsCommand = getCommand("beds");
        if (bedsCommand != null) {
            bedsCommand.setExecutor(bedsCmd);
            bedsCommand.setTabCompleter(bedsCmd);
        }

        var scheduler = getServer().getScheduler();
        tickTaskEveryTick = scheduler.runTaskTimer(
                this,
                () -> {
                    if (concreteListener != null) {
                        safeTick("concrete 1tick", concreteListener::tickTrackedLanding);
                    }
                    if (dragonListener != null) {
                        safeTick("dragon 1tick", dragonListener::tickEnd);
                    }
                    if (loaderListener != null) {
                        safeTick("loader resume 1tick", () -> loaderListener.tickResumePump());
                    }
                },
                1L,
                1L);
        tickTaskEvery4Ticks = scheduler.runTaskTimer(
                this,
                () -> {
                    if (creeperListener != null) {
                        safeTick("creeper restore 4tick", creeperListener::restoreTick);
                    }
                },
                4L,
                4L);
        tickTaskEvery20Ticks = scheduler.runTaskTimer(
                this,
                () -> {
                    if (creeperListener != null) {
                        safeTick("creeper seal gc 20tick", creeperListener::pruneExpiredSeals);
                    }
                    if (loaderListener != null) {
                        safeTick("loader fuel/checkpoint 20tick", () -> loaderListener.tickFuelAndCheckpoint());
                    }
                },
                20L,
                20L);
        getLogger().info("FuguQoL 機能の結線が完了しました (全ストア・全サービス・全リスナー・周期タスク)");
    }

    private void safeTick(String label, Runnable tick) {
        try {
            tick.run();
        } catch (Throwable ex) {
            getLogger().log(Level.WARNING, "FuguQoL 周期処理に失敗しました (" + label + "): " + ex.getMessage(), ex);
        }
    }

    /**
     * Q-12 Stage B preload: hands every currently loaded world's name to
     * {@link CreeperRecoverListener#preloadWorldEpochs} so the DB-backed
     * {@code world_provenance_epoch} cache is filled before intake work begins (the listener's
     * {@code WorldLoadEvent} handler refreshes worlds loaded later). Failures are logged only.
     */
    private void preloadCreeperWorldEpochsOnStageB() {
        if (creeperListener == null) {
            return;
        }
        try {
            List<String> worldNames = new ArrayList<>();
            var worlds = Bukkit.getWorlds();
            if (worlds != null) {
                for (World world : worlds) {
                    if (world != null && world.getName() != null) {
                        worldNames.add(world.getName());
                    }
                }
            }
            var preloaded = creeperListener.preloadWorldEpochs(worldNames);
            getLogger().info("FuguQoL Stage B: Q-12 world_provenance_epoch プリロード対象 " + worldNames.size() + " 件");
            if (preloaded != null) {
                preloaded.whenComplete(
                        (ignored, ex) -> {
                            if (ex != null) {
                                getLogger().log(Level.WARNING, "FuguQoL Stage B: Q-12 epoch プリロードに失敗しました", ex);
                            }
                        });
            }
        } catch (Throwable ex) {
            getLogger().log(Level.WARNING, "FuguQoL Stage B: Q-12 epoch プリロードに失敗しました", ex);
        }
    }

    /**
     * Stage B activation calls, each isolated so one failure never blocks the others.
     *
     * @return the loader-index priming future from {@code primeAllNonRemovedLoaders()} (every
     *     non-{@code REMOVED} row indexed; or {@code null} when the loader listener is absent)
     *     so the own QoL SPI can be marked ready exactly when the priming completes. The
     *     paused-resume queue ({@code enqueueAllPausedLoaders()}) is driven separately.
     */
    private CompletableFuture<Void> activateAfterStageB() {
        CompletableFuture<Void> priming = null;
        if (concreteListener != null) {
            try {
                int reapplied = concreteListener.reapplyAllLoadedHolds();
                getLogger().info("FuguQoL Stage B: 保持フラグ再適用 " + reapplied + " 件");
            } catch (Throwable ex) {
                getLogger().log(Level.WARNING, "FuguQoL Stage B: concrete 保持再適用に失敗しました", ex);
            }
        }
        if (dragonListener != null) {
            try {
                dragonListener.adoptExistingDragons();
            } catch (Throwable ex) {
                getLogger().log(Level.WARNING, "FuguQoL Stage B: 既存ドラゴン拾い上げに失敗しました", ex);
            }
        }
        if (loaderListener != null) {
            try {
                // Priming first: every non-REMOVED loader (incl. OUT_OF_FUEL / REVIEW_REQUIRED)
                // enters the synchronous protection index before the own QoL SPI may go ready.
                priming = loaderListener.primeAllNonRemovedLoaders();
            } catch (Throwable ex) {
                getLogger().log(Level.WARNING, "FuguQoL Stage B: ローダー索引 priming に失敗しました", ex);
            }
            try {
                loaderListener.enqueueAllPausedLoaders()
                        .whenComplete(
                                (ignored, ex) -> {
                                    if (ex != null) {
                                        getLogger().log(Level.WARNING, "FuguQoL Stage B: ローダー再開キュー投入に失敗しました", ex);
                                    }
                                });
            } catch (Throwable ex) {
                getLogger().log(Level.WARNING, "FuguQoL Stage B: ローダー再開キュー投入に失敗しました", ex);
            }
        }
        if (announcementsFeature != null) {
            try {
                announcementsFeature.restart();
            } catch (Throwable ex) {
                getLogger().log(Level.WARNING, "FuguQoL Stage B: 定期連絡の開始に失敗しました", ex);
            }
        }
        return priming;
    }

    /**
     * Real {@link ConcreteMixerService.DatVerificationPort} backed by {@link PlayerDatVerifier}
     * with ABSOLUTE-count verification (no previous-verified baseline map is consulted):
     * same-tick {@code saveAndReadSnapshot} + snapshot verify, then
     * {@code verifyQolOpStamp(verification, opId, opGen)} for the mix contract plus exact
     * {@code datCountIncludingOffhand} absolute counts against the expected totals. Any
     * failure (offline player, unreadable dat, verification/stamp/count mismatch, throwable)
     * fails closed. The legacy 7-arg {@code verifyDelta} is intentionally NOT overridden, so
     * the interface default (fail-closed) applies; the legacy 2-arg check remains only as a
     * stamp-presence probe with no baseline delta.
     */
    static ConcreteMixerService.DatVerificationPort createDatVerificationPort(PlayerDatVerifier verifier) {
        var failed = new ConcreteMixerService.DatResult(false, 0L, false);
        return new ConcreteMixerService.DatVerificationPort() {
            @Override
            public ConcreteMixerService.DatResult verifyDelta(UUID playerUuid, String materialId) {
                try {
                    if (verifier == null || playerUuid == null || materialId == null || materialId.isBlank()) {
                        return failed;
                    }
                    Player player = Bukkit.getPlayer(playerUuid);
                    if (player == null || !player.isOnline()) {
                        return failed;
                    }
                    byte[] snapshot = verifier.saveAndReadSnapshot(player);
                    var verification = verifier.verify(snapshot);
                    if (verification == null || !verification.ok()) {
                        return failed;
                    }
                    Object stampId = verification.bukkitValues().get(
                            PlayerDatVerifier.QOL_BUKKIT_VALUES_PREFIX + PlayerDatVerifier.OP_ID_KEY_SUFFIX);
                    Object stampGen = verification.bukkitValues().get(
                            PlayerDatVerifier.QOL_BUKKIT_VALUES_PREFIX + PlayerDatVerifier.OP_GEN_KEY_SUFFIX);
                    boolean stampOk = stampId instanceof String id && !id.isBlank() && stampGen instanceof Long;
                    // Legacy compatibility only: no Q-10 path calls this overload and no
                    // baseline is retained, so the delta is always 0.
                    return new ConcreteMixerService.DatResult(stampOk, 0L, stampOk);
                } catch (Throwable ex) {
                    return failed;
                }
            }

            @Override
            public ConcreteMixerService.DatResult verifyMixAbsolute(
                    UUID playerUuid,
                    String resultMaterialId,
                    String opId,
                    long opGen,
                    String powderMaterialId,
                    long powderBefore,
                    long resultBefore,
                    long expectedPowderCount,
                    long expectedResultCount) {
                try {
                    if (verifier == null
                            || playerUuid == null
                            || resultMaterialId == null
                            || resultMaterialId.isBlank()
                            || powderMaterialId == null
                            || powderMaterialId.isBlank()
                            || opId == null
                            || opId.isBlank()
                            || powderBefore < 0L
                            || resultBefore < 0L
                            || expectedPowderCount < 0L
                            || expectedResultCount < 0L) {
                        return failed;
                    }
                    Player player = Bukkit.getPlayer(playerUuid);
                    if (player == null || !player.isOnline()) {
                        return failed;
                    }
                    byte[] snapshot = verifier.saveAndReadSnapshot(player);
                    var verification = verifier.verify(snapshot);
                    return verifyMixAbsoluteFromVerification(
                            verifier,
                            verification,
                            resultMaterialId,
                            opId,
                            opGen,
                            powderMaterialId,
                            resultBefore,
                            expectedPowderCount,
                            expectedResultCount);
                } catch (Throwable ex) {
                    return failed;
                }
            }

            @Override
            public ConcreteMixerService.DatResult verifyPickupAbsolute(
                    UUID playerUuid, String materialId, String opId, long resultBefore, long expectedAfterCount) {
                try {
                    if (verifier == null
                            || playerUuid == null
                            || materialId == null
                            || materialId.isBlank()
                            || opId == null
                            || opId.isBlank()
                            || resultBefore < 0L
                            || expectedAfterCount < 0L) {
                        return failed;
                    }
                    Player player = Bukkit.getPlayer(playerUuid);
                    if (player == null || !player.isOnline()) {
                        return failed;
                    }
                    byte[] snapshot = verifier.saveAndReadSnapshot(player);
                    var verification = verifier.verify(snapshot);
                    return verifyPickupAbsoluteFromVerification(
                            verification, materialId, resultBefore, expectedAfterCount);
                } catch (Throwable ex) {
                    return failed;
                }
            }
        };
    }

    /**
     * Absolute mix check against an already-read snapshot (unit-test seam for
     * {@code verifyMixAbsolute}): strict op stamp AND both absolute counts
     * (powder == {@code expectedPowderCount}, result == {@code expectedResultCount}) must
     * match exactly; {@code delta} is the observed result increase over {@code resultBefore}.
     */
    static ConcreteMixerService.DatResult verifyMixAbsoluteFromVerification(
            PlayerDatVerifier verifier,
            PlayerDatVerifier.Verification verification,
            String resultMaterialId,
            String opId,
            long opGen,
            String powderMaterialId,
            long resultBefore,
            long expectedPowderCount,
            long expectedResultCount) {
        var failed = new ConcreteMixerService.DatResult(false, 0L, false);
        try {
            if (verifier == null
                    || verification == null
                    || !verification.ok()
                    || resultMaterialId == null
                    || resultMaterialId.isBlank()
                    || powderMaterialId == null
                    || powderMaterialId.isBlank()
                    || opId == null
                    || opId.isBlank()) {
                return failed;
            }
            boolean stampOk = verifier.verifyQolOpStamp(verification, opId, opGen);
            long powderCount = ConcreteMixerService.datCountIncludingOffhand(verification, powderMaterialId);
            long resultCount = ConcreteMixerService.datCountIncludingOffhand(verification, resultMaterialId);
            boolean ok = stampOk
                    && ConcreteMixerService.absoluteCountsMatch(
                            powderCount, expectedPowderCount, resultCount, expectedResultCount);
            return new ConcreteMixerService.DatResult(stampOk, resultCount - resultBefore, ok);
        } catch (Throwable ex) {
            return failed;
        }
    }

    /**
     * Absolute pickup check against an already-read snapshot (unit-test seam for
     * {@code verifyPickupAbsolute}): the absolute count must equal
     * {@code expectedAfterCount} exactly; {@code delta} is the observed increase over
     * {@code resultBefore}. Per the {@link ConcreteMixerService.DatVerificationPort} contract
     * the pickup signature carries no {@code opGen} and the recipient may differ from the
     * mixer, so no exact mix op-stamp is bound here — {@code stampOk} mirrors a successfully
     * parsed {@code .dat} and {@code ok} is the absolute-count equality.
     */
    static ConcreteMixerService.DatResult verifyPickupAbsoluteFromVerification(
            PlayerDatVerifier.Verification verification,
            String materialId,
            long resultBefore,
            long expectedAfterCount) {
        var failed = new ConcreteMixerService.DatResult(false, 0L, false);
        try {
            if (verification == null || !verification.ok() || materialId == null || materialId.isBlank()) {
                return failed;
            }
            long count = ConcreteMixerService.datCountIncludingOffhand(verification, materialId);
            boolean ok = count == expectedAfterCount;
            return new ConcreteMixerService.DatResult(true, count - resultBefore, ok);
        } catch (Throwable ex) {
            return failed;
        }
    }

    /**
     * Real {@link InvisibleFramesListener.FrameDatVerificationPort} backed by
     * {@link PlayerDatVerifier}: same-tick {@code saveData()} + snapshot verify + strict QoL
     * op-stamp check ({@code verifyQolOpStamp(verification, opId, opGen)}); any failure fails closed.
     */
    static InvisibleFramesListener.FrameDatVerificationPort createFrameDatVerificationPort(PlayerDatVerifier verifier) {
        if (verifier == null) {
            return InvisibleFramesListener.FrameDatVerificationPort.FAIL_CLOSED;
        }
        return (playerUuid, opId, opGen) -> {
            try {
                if (playerUuid == null || opId == null || opId.isBlank()) {
                    return false;
                }
                Player player = Bukkit.getPlayer(playerUuid);
                if (player == null || !player.isOnline()) {
                    return false;
                }
                var verification = verifier.verify(verifier.saveAndReadSnapshot(player));
                return verification != null
                        && verification.ok()
                        && verifier.verifyQolOpStamp(verification, opId, opGen);
            } catch (Throwable ex) {
                return false;
            }
        };
    }

    /** Reload outcome of the shared strict-load helper (failure already shrunk to allDisabled). */
    record ReloadOutcome(QolConfig config, boolean valid, String errorDetail) {}

    /** Single strict-load shrink used by {@code /qol reload}: success keeps the loaded config, any failure becomes allDisabled. */
    static ReloadOutcome loadConfigStrictOrAllDisabled(Path configFile) {
        try {
            return new ReloadOutcome(QolConfig.loadStrict(configFile), true, null);
        } catch (Exception ex) {
            String detail = ex.getMessage() != null ? ex.getMessage() : ex.getClass().getSimpleName();
            return new ReloadOutcome(QolConfig.allDisabled(), false, detail);
        }
    }

    /**
     * {@code /qol reload} callback: strict disk reload; on success the live config is swapped and
     * the announcements timer restarted, on failure everything shrinks fail-closed
     * ({@code allDisabled} + intake closed + announcements stopped via restart).
     */
    private boolean reloadConfigStrict() {
        ReloadOutcome outcome = loadConfigStrictOrAllDisabled(configPath());
        qolConfig = outcome.config();
        configValid = outcome.valid();
        if (!outcome.valid()) {
            intakeOpen = false;
            getLogger()
                    .log(
                            Level.WARNING,
                            "config.yml の再読込に失敗したため全機能 OFF (休止) へ縮退します: " + outcome.errorDetail());
        } else if (shouldReopenIntakeAfterReload(stageBReached, shuttingDown, stageAComplete, staticVerificationSkipped, database)) {
            // A failed reload closed intake; a later successful reload safely reopens it only
            // when Stage B was reached and every live health gate still passes.
            intakeOpen = true;
            getLogger().info("FuguQoL config 再読込成功: 受付を再開放しました");
        }
        if (announcementsFeature != null) {
            try {
                announcementsFeature.restart();
            } catch (Throwable ex) {
                getLogger().log(Level.WARNING, "FuguQoL 再読込後の定期連絡再起動に失敗しました", ex);
            }
        }
        return outcome.valid();
    }

    @Override
    public void onDisable() {
        // Single shared 5,000ms deadline for EVERY step below (executor stop, hold
        // release/convergence wait, and database.onDisable): no step may mint a fresh
        // 5,000ms budget, so total waiting stays <= 5,000ms.
        long disableDeadlineNanos = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(5_000L);
        // ① intake/shutdown fences first.
        shuttingDown = true;
        intakeOpen = false;
        loginSessions.clear();
        if (b243c3Guards != null) {
            try {
                b243c3Guards.cleanup();
            } catch (Throwable ignored) {
                // Guard cleanup is best-effort during shutdown.
            }
            b243c3Guards = null;
        }
        if (b243ce2Guards != null) {
            try {
                b243ce2Guards.cleanup();
            } catch (Throwable ignored) {
                // Guard cleanup is best-effort during shutdown.
            }
            b243ce2Guards = null;
        }
        // Unregister the own QoL SPI first (lazy adapter; LinkageError when FuguCore absent).
        if (spiHolder != null) {
            try {
                QolSpiInstaller.tryUninstall(spiHolder, this);
            } catch (LinkageError ex) {
                try {
                    spiHolder.clearInstalled();
                } catch (Throwable ignored) {
                    // Holder cleanup is best-effort during shutdown.
                }
                getLogger().warning("FuguQoL SPI 解除をスキップしました (FuguCore 不在): " + ex.getMessage());
            }
        }
        // ② periodic tasks + announcements cancel, plugin chunk tickets released immediately,
        //    verifier executor bounded-stopped — all before convergence spends the budget.
        cancelQuietly(tickTaskEveryTick);
        tickTaskEveryTick = null;
        cancelQuietly(tickTaskEvery4Ticks);
        tickTaskEvery4Ticks = null;
        cancelQuietly(tickTaskEvery20Ticks);
        tickTaskEvery20Ticks = null;
        if (announcementsFeature != null) {
            try {
                announcementsFeature.stop();
            } catch (Throwable ignored) {
                // Timer already gone; shutdown continues fail-closed.
            }
        }
        if (loaderService != null) {
            try {
                loaderService.setShuttingDown(true);
            } catch (Throwable ignored) {
                // Shutdown convergence below is the authoritative stop.
            }
        }
        releaseLoaderTickets();
        if (dragonVerifierExecutor != null) {
            dragonVerifierExecutor.shutdown();
            try {
                long executorBudgetMs =
                        executorWaitBudgetMs(disableDeadlineNanos, System.nanoTime());
                if (executorBudgetMs <= 0L
                        || !dragonVerifierExecutor.awaitTermination(executorBudgetMs, TimeUnit.MILLISECONDS)) {
                    dragonVerifierExecutor.shutdownNow();
                }
            } catch (InterruptedException interrupted) {
                Thread.currentThread().interrupt();
                dragonVerifierExecutor.shutdownNow();
            }
            dragonVerifierExecutor = null;
        }
        // Step 2c ① (main thread, before convergence): release Q-10 holds whose ops are
        // durably LIVE_APPLIED/terminal in this session so they do not stay unpickable
        // across the restart; unconfirmed HOLDING_UNPERSISTED drops keep their hold.
        if (concreteListener != null) {
            try {
                int releasedHolds = concreteListener.reconcileAndReleaseHoldsOnShutdown();
                getLogger().info("FuguQoL 停止時 Q-10 保持ドロップ解禁: " + releasedHolds + " 件");
            } catch (Throwable ex) {
                getLogger().log(Level.WARNING, "FuguQoL 停止時 Q-10 保持ドロップ解禁に失敗しました", ex);
            }
        }
        // ③ shutdown convergence: registry snapshot ∪ loader-side apply-started op ids.
        //    The wait shares the single 5,000ms onDisable deadline (max 2,000ms, never beyond remaining).
        long nowMs = System.currentTimeMillis();
        if (database != null
                && database.dbHealth() == QolDatabase.DbHealth.HEALTHY
                && stageARecovery != null) {
            try {
                Set<String> loaderApplyStartedOpIds = new HashSet<>();
                Map<String, Long> remainingAfterElapsedByLoader = new HashMap<>();
                if (loaderListener != null && loaderService != null) {
                    Map<String, Long> lastCheckpoint = loaderListener.lastCheckpointMsByLoaderSnapshot();
                    for (FuelChunkLoaderService.LoaderRow row : loaderListener.indexedLoaders()) {
                        if (row == null || row.loaderId() == null) {
                            continue;
                        }
                        if (loaderService.hasApplyStarted(row.loaderId()) && row.lastOpId() != null) {
                            loaderApplyStartedOpIds.add(row.lastOpId());
                        }
                        long last = lastCheckpoint.getOrDefault(row.loaderId(), nowMs);
                        long elapsed = Math.max(0L, nowMs - last);
                        remainingAfterElapsedByLoader.put(
                                row.loaderId(), Math.max(0L, row.remainingMs() - elapsed));
                    }
                }
                Set<String> applyStartedOpIds =
                        unionApplyStarted(applyStartedRegistry.snapshot(), loaderApplyStartedOpIds);
                // Submitted to the single writer before database.onDisable: even if the bounded
                // wait below times out, FIFO ordering runs this convergence ahead of the
                // shutdown barrier inside the same 5,000ms drain.
                var convergence = stageARecovery.convergeOnShutdown(
                        nowMs, applyStartedOpIds, remainingAfterElapsedByLoader);
                long convergeWaitMs =
                        convergeWaitBudgetMsForDeadline(disableDeadlineNanos, System.nanoTime());
                if (convergeWaitMs <= 0L) {
                    getLogger().warning("FuguQoL 停止収束の待機予算が尽きました (qol.db ドレインに委ねます)");
                } else {
                    try {
                        var report = convergence.get(convergeWaitMs, TimeUnit.MILLISECONDS);
                        getLogger()
                                .info(
                                        "FuguQoL 停止収束: paused_shutdown="
                                                + report.loadersPausedShutdown()
                                                + " out_of_fuel="
                                                + report.loadersOutOfFuel()
                                                + " rolled_back="
                                                + report.applyingRolledBack()
                                                + " returns_voided="
                                                + report.returnsVoidedManual()
                                                + " returns_restored="
                                                + report.returnsRestoredPendingClaim()
                                                + " creeper_skipped="
                                                + report.creeperCellsSkipped());
                    } catch (java.util.concurrent.TimeoutException timeout) {
                        getLogger()
                                .warning("FuguQoL 停止収束が待機予算内で完了しませんでした (qol.db ドレインに委ねます)");
                    } catch (InterruptedException interrupted) {
                        Thread.currentThread().interrupt();
                        getLogger().warning("FuguQoL 停止収束の待機が中断されました (qol.db ドレインに委ねます)");
                    } catch (Exception ex) {
                        getLogger().log(Level.WARNING, "FuguQoL 停止収束に失敗しました", ex);
                    }
                }
            } catch (Throwable ex) {
                getLogger().log(Level.WARNING, "FuguQoL 停止収束の準備に失敗しました", ex);
            }
        }
        // ④ database stop last, with the Stage-A-inclusive clean eligibility.
        if (database != null) {
            boolean cleanEligible =
                    isCleanEligible(stageAComplete, configValid, staticVerificationSkipped, database);
            // Same shared deadline: QolDatabase must not mint a fresh 5,000ms here.
            database.onDisable(cleanEligible, disableDeadlineNanos);
        }
    }

    private void cancelQuietly(BukkitTask task) {
        if (task != null) {
            try {
                task.cancel();
            } catch (Throwable ignored) {
                // Already gone; shutdown continues.
            }
        }
    }

    /** Releases every indexed loader's guard reference and actual Paper plugin chunk ticket. */
    private void releaseLoaderTickets() {
        if (loaderListener == null) {
            return;
        }
        try {
            for (FuelChunkLoaderService.LoaderRow row : loaderListener.indexedLoaders()) {
                if (row == null || row.loaderId() == null) {
                    continue;
                }
                try {
                    if (chunkGuard != null) {
                        chunkGuard.retire(row.loaderId());
                    }
                    if (loaderWorldPort != null
                            && loaderWorldPort.pluginTicketHeld(row.worldUuid(), row.chunkX(), row.chunkZ())) {
                        loaderWorldPort.removePluginChunkTicket(row.worldUuid(), row.chunkX(), row.chunkZ());
                    }
                } catch (Throwable ex) {
                    getLogger()
                            .log(
                                    Level.WARNING,
                                    "FuguQoL チャンクチケット解放に失敗しました (loader=" + row.loaderId() + ")",
                                    ex);
                }
            }
        } catch (Throwable ex) {
            getLogger().log(Level.WARNING, "FuguQoL チャンクチケットの一括解放に失敗しました", ex);
        }
    }

    public boolean isIntakeOpen() {
        // Live health gate: even after Stage B opened intake, a database that later degrades
        // (or an invalid config / skipped static verification / shutdown) closes intake at once.
        return intakeOpen
                && !shuttingDown
                && configValid
                && !staticVerificationSkipped
                && database != null
                && database.dbHealth() == QolDatabase.DbHealth.HEALTHY;
    }

    public boolean isStaticVerificationSkipped() {
        return staticVerificationSkipped;
    }

    public boolean isConfigValid() {
        return configValid;
    }

    private QolConfig currentConfig() {
        QolConfig current = qolConfig;
        return current == null ? QolConfig.allDisabled() : current;
    }

    /** Held apply-started registry (shutdown convergence unions its snapshot with loader ops). */
    public ApplyStartedRegistry applyStartedRegistry() {
        return applyStartedRegistry;
    }

    /** Real login-session UUID for {@code playerId}, or {@code null} when not logged in. */
    public UUID sessionIdOf(UUID playerId) {
        return lookupLoginSession(loginSessions, playerId);
    }

    /** Issues a fresh login session for {@code playerId} (join / already-online at enable). */
    UUID registerLoginSession(UUID playerId) {
        return issueLoginSession(loginSessions, playerId);
    }

    /** Revokes the login session for {@code playerId} (quit). */
    void revokeLoginSession(UUID playerId) {
        revokeLoginSession(loginSessions, playerId);
    }

    @EventHandler(priority = EventPriority.MONITOR)
    public void onPlayerJoin(PlayerJoinEvent event) {
        if (event != null && event.getPlayer() != null) {
            registerLoginSession(event.getPlayer().getUniqueId());
        }
    }

    @EventHandler(priority = EventPriority.MONITOR)
    public void onPlayerQuit(PlayerQuitEvent event) {
        if (event != null && event.getPlayer() != null) {
            UUID playerId = event.getPlayer().getUniqueId();
            revokeLoginSession(playerId);
            // Shared input-claim cleanup (Q-11 same-tick double-fire record, lazy SPI holder).
            if (spiHolder != null) {
                try {
                    spiHolder.clearPlayerClaims(playerId);
                } catch (Throwable ignored) {
                    // Best-effort: claims expire by tick retention regardless.
                }
            }
        }
    }

    /** {@code FuguCore} enable is a Stage B SPI sync trigger (softdepend late registration). */
    @EventHandler(priority = EventPriority.MONITOR)
    public void onPluginEnable(PluginEnableEvent event) {
        if (event != null && event.getPlugin() != null && "FuguCore".equals(event.getPlugin().getName())) {
            syncSpiBridge("PluginEnableEvent");
        }
    }

    /**
     * Stage B SPI sync: when {@code FuguCore} is enabled, lazily install the real SPI port
     * bundle through {@link QolSpiInstaller} (call-site {@code LinkageError} isolation); when
     * absent (or the install fails), clear the holder and re-evaluate the Profile S standalone
     * retreat under {@link QolStandaloneGuard}. Never exposes any QoL SPI type from this class.
     */
    private void syncSpiBridge(String trigger) {
        if (spiHolder == null) {
            return;
        }
        boolean installed = false;
        try {
            Plugin core = getServer().getPluginManager().getPlugin("FuguCore");
            if (core != null && core.isEnabled()) {
                installed = QolSpiInstaller.tryInstall(
                        spiHolder,
                        this,
                        () -> loaderListener == null ? List.of() : loaderListener.indexedLoaders(),
                        resolveCoreDbPath(serverDirPath()));
            }
        } catch (LinkageError ex) {
            installed = false;
            getLogger()
                    .warning(
                            "FuguQoL SPI 結線をスキップしました (" + trigger + "): FuguCore/QoL SPI 不在のため Profile S 退避します: "
                                    + ex.getMessage());
        } catch (Throwable ex) {
            installed = false;
            getLogger().log(Level.WARNING, "FuguQoL SPI 結線に失敗しました (" + trigger + "): Profile S 退避します", ex);
        }
        if (installed) {
            spiMatrixSupplier(() -> spiHolder.spiMatrixEntries());
            getLogger().info("FuguQoL Stage B SPI 同期完了 (" + trigger + ")");
        } else {
            // Always unregister the previously installed own SPI before clearing the holder.
            try {
                QolSpiInstaller.tryUninstall(spiHolder, this);
            } catch (LinkageError ex) {
                spiHolder.clearInstalled();
            }
            spiMatrixSupplier(List::of);
            refreshStandaloneVanillaFlag(trigger);
        }
    }

    /** Re-evaluates the standalone decision (scanner x loaded plugins) and updates the holder retreat. */
    private void refreshStandaloneVanillaFlag(String trigger) {
        boolean safe = false;
        try {
            var addPluginArgs = resolveAddPluginArgs();
            var inventory =
                    inventoryScanner.scan(getServer().getPluginsFolder().toPath(), addPluginArgs.paths(), addPluginArgs.known());
            List<String> loaded = new ArrayList<>();
            for (var plugin : getServer().getPluginManager().getPlugins()) {
                loaded.add(plugin.getName());
            }
            var decision = standaloneGuard.evaluate(inventory, loaded);
            safe = decision.standaloneSafe();
            getLogger()
                    .info(
                            "FuguQoL SPI 未結線 (" + trigger + "): standaloneSafe=" + safe + " (" + decision.reason() + ")");
        } catch (Throwable ex) {
            getLogger().log(Level.WARNING, "FuguQoL standalone 再判定に失敗しました (fail-closed)", ex);
            safe = false;
        }
        if (spiHolder != null) {
            spiHolder.setStandaloneVanilla(safe);
        }
    }

    /** Read-only access to the dynamic SPI holder (never an SPI-typed bridge). */
    public SpiPortHolder spiPortHolder() {
        return spiHolder;
    }

    /** Seeds a login session for every player already online when the plugin enables. */
    private void initializeLoginSessionsForOnlinePlayers() {
        try {
            var online = Bukkit.getOnlinePlayers();
            if (online != null) {
                for (Player player : online) {
                    if (player != null) {
                        registerLoginSession(player.getUniqueId());
                    }
                }
            }
        } catch (Throwable ex) {
            getLogger().log(Level.WARNING, "FuguQoL 既ログイン中プレイヤーのセッション初期化に失敗しました", ex);
        }
    }

    /** Pure session issue on an explicit map (unit-test seam; the plugin delegates here). */
    static UUID issueLoginSession(Map<UUID, UUID> sessions, UUID playerId) {
        if (sessions == null || playerId == null) {
            return null;
        }
        UUID sessionId = UUID.randomUUID();
        sessions.put(playerId, sessionId);
        return sessionId;
    }

    /** Pure session lookup on an explicit map (unit-test seam; {@link #sessionIdOf} delegates here). */
    static UUID lookupLoginSession(Map<UUID, UUID> sessions, UUID playerId) {
        if (sessions == null || playerId == null) {
            return null;
        }
        return sessions.get(playerId);
    }

    /** Pure session revoke on an explicit map (unit-test seam; the plugin delegates here). */
    static void revokeLoginSession(Map<UUID, UUID> sessions, UUID playerId) {
        if (sessions != null && playerId != null) {
            sessions.remove(playerId);
        }
    }

    /** Current {@code spi_matrix} supplier (Wave 1b replaces it when SPI registration lands). */
    Supplier<List<String>> spiMatrixSupplier() {
        return spiMatrixSupplier;
    }

    /** Swap point for Wave 1b SPI registration; {@code null} restores the empty matrix. */
    void spiMatrixSupplier(Supplier<List<String>> supplier) {
        this.spiMatrixSupplier = supplier == null ? List::of : supplier;
    }

    /** Renders the {@code spi_matrix} JSON array from a supplier; any failure yields {@code []}. */
    static String spiMatrixJson(Supplier<List<String>> supplier) {
        List<String> entries = null;
        try {
            entries = supplier == null ? null : supplier.get();
        } catch (Throwable ignored) {
            entries = null;
        }
        if (entries == null || entries.isEmpty()) {
            return "[]";
        }
        StringBuilder json = new StringBuilder("[");
        boolean first = true;
        for (String entry : entries) {
            if (entry == null) {
                continue;
            }
            if (!first) {
                json.append(',');
            }
            first = false;
            String trimmed = entry.strip();
            if (trimmed.startsWith("{") && trimmed.endsWith("}")) {
                // Already a spi_matrix JSON object (shared diag schema): embed verbatim.
                json.append(trimmed);
            } else {
                json.append('"').append(entry.replace("\\", "\\\\").replace("\"", "\\\"")).append('"');
            }
        }
        return first ? "[]" : json.append(']').toString();
    }

    /**
     * Clean-shutdown eligibility (Patrol 4 P2-2): Stage A must have completed, the config must
     * be valid, static verification must not have been skipped, and the DB must be HEALTHY.
     */
    static boolean isCleanEligible(
            boolean stageAComplete, boolean configValid, boolean staticVerificationSkipped, QolDatabase database) {
        return stageAComplete
                && configValid
                && !staticVerificationSkipped
                && database != null
                && database.dbHealth() == QolDatabase.DbHealth.HEALTHY;
    }

    /**
     * Intake reopen gate after a successful {@code /qol reload} (Patrol 4 P2-4): Stage B must
     * have been reached once, no shutdown, Stage A complete, static verification not skipped,
     * and the DB HEALTHY. Callers gate this on the reload itself having succeeded.
     */
    static boolean shouldReopenIntakeAfterReload(
            boolean stageBReached,
            boolean shuttingDown,
            boolean stageAComplete,
            boolean staticVerificationSkipped,
            QolDatabase database) {
        return stageBReached
                && !shuttingDown
                && stageAComplete
                && !staticVerificationSkipped
                && database != null
                && database.dbHealth() == QolDatabase.DbHealth.HEALTHY;
    }

    /** Shutdown convergence wait budget: at most 2,000ms and never beyond the shared 5,000ms onDisable budget. */
    static long convergeWaitBudgetMs(long disableStartMs, long nowMs) {
        long elapsedMs = Math.max(0L, nowMs - disableStartMs);
        long remainingMs = Math.max(0L, 5_000L - elapsedMs);
        return Math.min(2_000L, remainingMs);
    }

    /**
     * Remaining milliseconds until {@code deadlineNanos}, clamped at 0 (never negative):
     * every {@code onDisable} wait derives its budget from this single shared deadline.
     */
    static long remainingMsUntilDeadline(long deadlineNanos, long nowNanos) {
        long remainingNanos = deadlineNanos - nowNanos;
        if (remainingNanos <= 0L) {
            return 0L;
        }
        return Math.max(0L, TimeUnit.NANOSECONDS.toMillis(remainingNanos));
    }

    /** Verifier-executor wait budget: at most 500ms and never beyond the shared deadline. */
    static long executorWaitBudgetMs(long deadlineNanos, long nowNanos) {
        return Math.min(500L, remainingMsUntilDeadline(deadlineNanos, nowNanos));
    }

    /** Convergence wait budget against the shared deadline: at most 2,000ms, clamped at 0. */
    static long convergeWaitBudgetMsForDeadline(long deadlineNanos, long nowNanos) {
        return Math.min(2_000L, remainingMsUntilDeadline(deadlineNanos, nowNanos));
    }

    /** Union of the registry snapshot and loader-side apply-started op ids (null-tolerant). */
    static Set<String> unionApplyStarted(Set<String> registrySnapshot, Set<String> loaderOpIds) {
        Set<String> union = new HashSet<>();
        if (registrySnapshot != null) {
            for (String opId : registrySnapshot) {
                if (opId != null) {
                    union.add(opId);
                }
            }
        }
        if (loaderOpIds != null) {
            for (String opId : loaderOpIds) {
                if (opId != null) {
                    union.add(opId);
                }
            }
        }
        return union;
    }

    /** Raw {@code config.yml} on disk — the only config source (see {@link QolConfig#loadStrict(Path)}). */
    private Path configPath() {
        return getDataFolder().toPath().resolve("config.yml");
    }

    /** Server directory derived from the plugins folder (same source as {@code server_dir_hash}). */
    private Path serverDirPath() {
        try {
            Path pluginsFolder = getServer().getPluginsFolder().toPath();
            return serverDirOf(pluginsFolder);
        } catch (Throwable ex) {
            return serverDirOf(null);
        }
    }

    static Path serverDirOf(Path pluginsFolder) {
        if (pluginsFolder != null && pluginsFolder.getParent() != null) {
            return pluginsFolder.toAbsolutePath().normalize().getParent();
        }
        return Path.of(System.getProperty("user.dir")).toAbsolutePath().normalize();
    }

    /**
     * Real FuguCore SQLite location: {@code FuguCorePlugin} opens
     * {@code getDataFolder()/fugu-core.db}, whose standard data folder is
     * {@code plugins/FuguCore}. The Stage B SPI installer cross-checks the same file through
     * the live {@code FuguCore} plugin data folder; the verifier fails closed when absent.
     */
    static Path resolveCoreDbPath(Path serverDir) {
        return Objects.requireNonNull(serverDir, "serverDir")
                .resolve("plugins")
                .resolve("FuguCore")
                .resolve("fugu-core.db");
    }

    /** Static {@code plugins/FuguBags/bags.yml}, or {@code null} when absent (Stage A then quarantines BAG rows). */
    static Path resolveBagsYml(Path serverDir) {
        Path bags = Objects.requireNonNull(serverDir, "serverDir")
                .resolve("plugins")
                .resolve("FuguBags")
                .resolve("bags.yml");
        return Files.isRegularFile(bags) ? bags : null;
    }

    public QolDatabase database() {
        return database;
    }

    public PlayerDatVerifier datVerifier() {
        return datVerifier;
    }

    public ChunkActivationGuard chunkGuard() {
        return chunkGuard;
    }

    public QolConfig qolConfig() {
        return qolConfig;
    }

    public QolStandaloneGuard standaloneGuard() {
        return standaloneGuard;
    }

    /**
     * 3-route {@code --add-plugin} extraction (§0/§1.6 layer 1): process arguments, then the raw
     * command line (Windows tokenization), then {@code sun.java.command}. Any route failure or
     * unclosed quote yields {@code known=false} so inventory callers fail closed to UNKNOWN.
     */
    static QolStandaloneInventoryScanner.AddPluginArgs resolveAddPluginArgs() {
        try {
            Optional<String[]> arguments = ProcessHandle.current().info().arguments();
            if (arguments.isPresent()) {
                return QolStandaloneInventoryScanner.extractAddPluginArgs(Arrays.asList(arguments.get()));
            }
            Optional<String> commandLine = ProcessHandle.current().info().commandLine();
            if (commandLine.isPresent()) {
                Optional<List<String>> tokens = QolStandaloneInventoryScanner.tokenizeCommandLine(commandLine.get());
                if (tokens.isEmpty()) {
                    return new QolStandaloneInventoryScanner.AddPluginArgs(false, List.of());
                }
                return QolStandaloneInventoryScanner.extractAddPluginArgs(tokens.get());
            }
            String sunJavaCommand = System.getProperty("sun.java.command");
            if (sunJavaCommand != null && !sunJavaCommand.isBlank()) {
                Optional<List<String>> tokens = QolStandaloneInventoryScanner.tokenizeCommandLine(sunJavaCommand);
                if (tokens.isEmpty()) {
                    return new QolStandaloneInventoryScanner.AddPluginArgs(false, List.of());
                }
                return QolStandaloneInventoryScanner.extractAddPluginArgs(tokens.get());
            }
        } catch (RuntimeException ex) {
            // Fall through to unknown: never assert NOT_INSTALLED from a failed extraction.
        }
        return new QolStandaloneInventoryScanner.AddPluginArgs(false, List.of());
    }

    /**
     * Frozen-set {@code server_dir_hash} (§2.3 normative definition): SHA-256 over the lower-cased
     * real server-dir path plus, for each {@code plugins/*.jar} sorted by lower-cased filename,
     * {@code "<filename>:<sizeBytes>:<sha256HexLower>\n"}.
     */
    static String computeServerDirHash(Path serverDir) throws Exception {
        Path realDir =
                serverDir == null
                        ? Path.of(System.getProperty("user.dir")).toRealPath()
                        : serverDir.toAbsolutePath().normalize().toRealPath();
        StringBuilder canonical =
                new StringBuilder(realDir.toString().toLowerCase(Locale.ROOT).replace('\\', '/')).append('\n');
        Path pluginsDir = realDir.resolve("plugins");
        List<Path> jars = new ArrayList<>();
        if (Files.isDirectory(pluginsDir)) {
            try (var stream = Files.list(pluginsDir)) {
                stream.filter(
                                path ->
                                        Files.isRegularFile(path)
                                                && path.getFileName() != null
                                                && path.getFileName().toString().toLowerCase(Locale.ROOT).endsWith(".jar"))
                        .forEach(jars::add);
            }
        }
        jars.sort(
                Comparator.comparing((Path path) -> path.getFileName().toString().toLowerCase(Locale.ROOT))
                        .thenComparing(path -> path.getFileName().toString()));
        for (Path jar : jars) {
            canonical
                    .append(jar.getFileName())
                    .append(':')
                    .append(Files.size(jar))
                    .append(':')
                    .append(QolDatabase.sha256Hex(jar))
                    .append('\n');
        }
        java.security.MessageDigest digest = java.security.MessageDigest.getInstance("SHA-256");
        byte[] hash = digest.digest(canonical.toString().getBytes(java.nio.charset.StandardCharsets.UTF_8));
        StringBuilder hex = new StringBuilder(hash.length * 2);
        for (byte b : hash) {
            hex.append(String.format(Locale.ROOT, "%02x", b));
        }
        return hex.toString();
    }

    static LoaderWorldPort createPaperLoaderWorldPort(Plugin plugin) {
        return new PaperLoaderWorldPort(plugin);
    }

    /**
     * Paper-backed {@link LoaderWorldPort} (main thread): loaded-chunk / lodestone / chunk-PDC
     * reads, ticket-free async chunk load ({@code gen=false}) and plugin chunk ticket issue/remove
     * are delegated to the live world; every failure (unknown world, no server, throwing Paper
     * call) collapses to the fail-closed answer so activation never proceeds on guesswork.
     */
    static final class PaperLoaderWorldPort implements LoaderWorldPort {

        private final Plugin plugin;

        PaperLoaderWorldPort(Plugin plugin) {
            this.plugin = plugin;
        }

        private static World worldOf(UUID worldUuid) {
            try {
                return worldUuid == null ? null : Bukkit.getWorld(worldUuid);
            } catch (Throwable ex) {
                return null;
            }
        }

        @Override
        public boolean isChunkLoaded(UUID worldUuid, int chunkX, int chunkZ) {
            World world = worldOf(worldUuid);
            if (world == null) {
                return false;
            }
            try {
                return world.isChunkLoaded(chunkX, chunkZ);
            } catch (Throwable ex) {
                return false;
            }
        }

        @Override
        public boolean isBlockLodestone(UUID worldUuid, int blockX, int blockY, int blockZ) {
            World world = worldOf(worldUuid);
            if (world == null) {
                return false;
            }
            try {
                return world.getBlockAt(blockX, blockY, blockZ).getType() == Material.LODESTONE;
            } catch (Throwable ex) {
                return false;
            }
        }

        @Override
        public ChunkPdc readChunkPdc(UUID worldUuid, int chunkX, int chunkZ) {
            World world = worldOf(worldUuid);
            if (world == null) {
                return ChunkPdc.empty();
            }
            try {
                if (!world.isChunkLoaded(chunkX, chunkZ)) {
                    return ChunkPdc.empty();
                }
                Chunk chunk = world.getChunkAt(chunkX, chunkZ);
                var pdc = chunk.getPersistentDataContainer();
                String loaderId = pdc.get(FuelChunkLoaderListener.LOADER_ID_KEY, PersistentDataType.STRING);
                String loaderPos = pdc.get(FuelChunkLoaderListener.LOADER_POS_KEY, PersistentDataType.STRING);
                return new ChunkPdc(loaderId, loaderPos);
            } catch (Throwable ex) {
                return ChunkPdc.empty();
            }
        }

        @Override
        public long gameTime(UUID worldUuid) {
            World world = worldOf(worldUuid);
            if (world == null) {
                return 0L;
            }
            try {
                return world.getGameTime();
            } catch (Throwable ex) {
                return 0L;
            }
        }

        @Override
        public java.util.concurrent.CompletableFuture<Void> loadChunkAsyncNoTicket(
                UUID worldUuid, int chunkX, int chunkZ) {
            World world = worldOf(worldUuid);
            if (world == null) {
                return java.util.concurrent.CompletableFuture.failedFuture(
                        new IllegalStateException("LoaderWorldPort: world not available (fail-closed)"));
            }
            try {
                return world.getChunkAtAsync(chunkX, chunkZ, false).thenApply(chunk -> null);
            } catch (Throwable ex) {
                return java.util.concurrent.CompletableFuture.failedFuture(ex);
            }
        }

        @Override
        public void addPluginChunkTicket(UUID worldUuid, int chunkX, int chunkZ) {
            World world = worldOf(worldUuid);
            if (world == null || plugin == null) {
                return;
            }
            try {
                world.addPluginChunkTicket(chunkX, chunkZ, plugin);
            } catch (Throwable ignored) {
                // Ticket state is re-verified through pluginTicketHeld by the caller.
            }
        }

        @Override
        public void removePluginChunkTicket(UUID worldUuid, int chunkX, int chunkZ) {
            World world = worldOf(worldUuid);
            if (world == null || plugin == null) {
                return;
            }
            try {
                world.removePluginChunkTicket(chunkX, chunkZ, plugin);
            } catch (Throwable ignored) {
                // Best-effort release; shutdown convergence owns the durable state.
            }
        }

        @Override
        public boolean pluginTicketHeld(UUID worldUuid, int chunkX, int chunkZ) {
            World world = worldOf(worldUuid);
            if (world == null || plugin == null) {
                return false;
            }
            try {
                return world.getPluginChunkTickets(chunkX, chunkZ).contains(plugin);
            } catch (Throwable ex) {
                return false;
            }
        }
    }

    /** Async prefs preload on join / cache release on quit (never a main-thread SQL read). */
    private final class PrefsLifecycleListener implements Listener {

        @EventHandler(priority = EventPriority.MONITOR)
        public void onPlayerJoin(PlayerJoinEvent event) {
            PlayerPrefsStore store = prefsStore;
            if (store == null || event == null || event.getPlayer() == null) {
                return;
            }
            try {
                store.loadAndCache(event.getPlayer().getUniqueId())
                        .whenComplete(
                                (rows, ex) -> {
                                    if (ex != null) {
                                        getLogger()
                                                .log(
                                                        Level.WARNING,
                                                        "FuguQoL 個人設定の事前読込に失敗しました (デフォルト ON のまま)",
                                                        ex);
                                    }
                                });
            } catch (Throwable ex) {
                getLogger().log(Level.WARNING, "FuguQoL 個人設定の事前読込に失敗しました (デフォルト ON のまま)", ex);
            }
        }

        @EventHandler(priority = EventPriority.MONITOR)
        public void onPlayerQuit(PlayerQuitEvent event) {
            PlayerPrefsStore store = prefsStore;
            if (store == null || event == null || event.getPlayer() == null) {
                return;
            }
            try {
                store.forget(event.getPlayer().getUniqueId());
            } catch (Throwable ignored) {
                // Cache release is best-effort; shutdown clears everything anyway.
            }
        }
    }

    private final class StageBListener implements Listener {
        @EventHandler
        public void onServerLoad(ServerLoadEvent event) {
            // Only the initial STARTUP load may open intake; a RELOAD-type load (dynamic
            // re-enable) never does, and neither does a load where static Stage A verification
            // was skipped because worlds were already present.
            if (event == null || event.getType() != ServerLoadEvent.LoadType.STARTUP) {
                intakeOpen = false;
                getLogger()
                        .warning(
                                "FuguQoL Stage B: ServerLoadEvent type="
                                        + (event == null ? "null-event" : String.valueOf(event.getType()))
                                        + " のため受付を開放しません (STARTUP のみ対象)");
                return;
            }
            boolean healthy = database != null && database.dbHealth() == QolDatabase.DbHealth.HEALTHY;
            if (shuttingDown || !stageAComplete || !configValid || staticVerificationSkipped || !healthy) {
                intakeOpen = false;
                getLogger()
                        .warning(
                                "FuguQoL Stage B: 受付開放条件を満たさないため休止を継続します (stageAComplete="
                                        + stageAComplete
                                        + ", configValid="
                                        + configValid
                                        + ", staticVerificationSkipped="
                                        + staticVerificationSkipped
                                        + ", dbHealth="
                                        + (database == null ? "null" : database.dbHealth())
                                        + ")");
                return;
            }
            // Stage B SPI registration/sync completes before intake opens (section 1.6);
            // FuguCore absent (or LinkageError) keeps the Profile S standalone retreat.
            syncSpiBridge("ServerLoadEvent");
            intakeOpen = true;
            stageBReached = true;
            getLogger().info("FuguQoL Stage B 完了: 受付を開始しました (boot_gen=" + database.bootGen() + ")");
            // Q-12: preload every already-loaded world's DB provenance epoch before any
            // capture/restore can compare against an unloaded 0 (WorldLoadEvent refreshes
            // later loads in parallel). Async DB reads; failures are logged, never blocking.
            preloadCreeperWorldEpochsOnStageB();
            CompletableFuture<Void> priming = activateAfterStageB();
            if (spiHolder != null) {
                try {
                    QolSpiInstaller.markOwnSpiPrimed(spiHolder, priming);
                } catch (LinkageError ex) {
                    getLogger().warning("FuguQoL own SPI ready 通知をスキップしました (FuguCore 不在): " + ex.getMessage());
                }
            }
        }
    }
}
