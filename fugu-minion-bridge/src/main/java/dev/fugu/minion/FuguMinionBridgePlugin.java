package dev.fugu.minion;

import dev.fugu.api.delivery.WorldChunkSaveVerifier;
import dev.fugu.api.economy.ItemTradeLogService;
import dev.fugu.api.entitlement.EntitlementClaimGuard;
import dev.fugu.api.operation.OperationAuthorizationService;
import dev.fugu.api.operation.OperationService;
import dev.fugu.api.operation.PrincipalHandle;
import dev.fugu.api.skill.LifeSkillService;
import java.nio.file.Path;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import org.bukkit.Bukkit;
import org.bukkit.entity.Player;
import org.bukkit.plugin.ServicePriority;
import org.bukkit.plugin.java.JavaPlugin;

public final class FuguMinionBridgePlugin extends JavaPlugin {
    private OwnerBook book = new OwnerBook();
    private Path bookFile;
    private MinionBatchRunner runner;
    private int taskId = -1;
    private int intervalMinutes = 5;
    private long capCoins;
    private String currencyIdConfig = "fugu_coin";
    // B-302 overhaul wiring (all features default OFF; see OverhaulFlags).
    private OverhaulFlags overhaulFlags = OverhaulFlags.allDisabled();
    private int overhaulScale = 2;
    private AxMinionPlatform axPlatform;
    private FailClosedEconomy failClosedEconomy;
    private UpgradeService upgradeService;
    private MilestoneService milestoneService;
    private MilestoneClaimGuard milestoneGuard;
    private LifeXpService lifeXpService;
    private RestoreCoordinator restoreCoordinator;
    private ExecutorService overhaulExecutor;
    private Runnable claimGuardCleanup;
    private int watchdogTaskId = -1;
    private int probeTaskId = -1;
    private int generationPollTaskId = -1;
    private final String overhaulRunEpoch = UUID.randomUUID().toString();
    private volatile Map<UUID, List<OverhaulPanelData.MinionSnap>> panelSnapshots = Map.of();
    private volatile Map<UUID, MilestoneService.Summary> milestoneSummaries = Map.of();
    private volatile String restoreHealthReason;
    private Runnable hubPanelCleanup;
    // B-238 Core wiring: obtained from ServicesManager in onEnable. The principal handle is
    // revoked by FuguCore on PluginDisableEvent; onDisable also drops our reference so no new
    // token can be issued from this plugin on the way down.
    private PrincipalHandle principal;
    private OperationAuthorizationService authorizationService;
    private OperationService operationService;
    private WorldChunkSaveVerifier chunkSaveVerifier;
    private ItemTradeLogService tradeLogService;

    @Override
    public void onEnable() {
        saveDefaultConfig();
        intervalMinutes = MinionSchedule.minutes(getConfig().getInt("interval-minutes", 5));
        capCoins = getConfig().getLong("daily-cap-coins", 0L);
        if (capCoins < 0L) {
            capCoins = 0L;
        }
        String currency = getConfig().getString("currency-id", "fugu_coin");
        if (currency == null || currency.isBlank()) {
            currency = "fugu_coin";
        }
        currencyIdConfig = currency;
        {
            MinionPriceMath.ShopRates initialRates = ShopRatesReader.rates(this);
            int configuredScale = getConfig().getInt("currency-scale", 2);
            if (initialRates != null) {
                overhaulScale = initialRates.scale();
            } else {
                overhaulScale = configuredScale >= 0 && configuredScale <= 9 ? configuredScale : -1;
            }
        }
        bookFile = getDataFolder().toPath().resolve("owners.txt");
        book = OwnerBook.load(bookFile);
        SellJournal journal = new SellJournal(getDataFolder().toPath().resolve("pending"), getLogger());
        authorizationService = loadCoreService(OperationAuthorizationService.class);
        if (authorizationService != null) {
            try {
                // Direct call site: Core verifies the StackWalker caller class loader against
                // this plugin instance (design §3.1) and issues the opaque principal handle.
                principal = authorizationService.registerPrincipal(this);
            } catch (RuntimeException | LinkageError ex) {
                principal = null;
                getLogger().warning("FuguCore principal registration refused: " + ex.getMessage());
            }
        }
        operationService = loadCoreService(OperationService.class);
        chunkSaveVerifier = loadCoreService(WorldChunkSaveVerifier.class);
        tradeLogService = loadCoreService(ItemTradeLogService.class);
        MinionTradeLog tradeLogWriter = new MinionTradeLog(this, tradeLogService);
        if (getCommand("minionsell") != null) {
            MinionSellCommand command = new MinionSellCommand(this);
            getCommand("minionsell").setExecutor(command);
            getCommand("minionsell").setTabCompleter(command);
        }
        if (getServer().getPluginManager().getPlugin("AxMinions") != null) {
            runner =
                    new MinionBatchRunner(
                            this,
                            book,
                            bookFile,
                            journal,
                            intervalMinutes,
                            capCoins,
                            currency,
                            this::principal,
                            authorizationService,
                            operationService,
                            chunkSaveVerifier,
                            tradeLogWriter);
            getServer().getScheduler().runTaskLater(this, runner::recover, 20L);
            long ticks = MinionSchedule.intervalTicks(intervalMinutes);
            taskId =
                    getServer()
                            .getScheduler()
                            .runTaskTimer(this, runner::runScheduled, ticks, ticks)
                            .getTaskId();
        } else {
            getLogger().warning("AxMinions is absent; minion autosell will not run");
        }
        initOverhaul();
        hubPanelCleanup = registerHubPanel();
        getLogger()
                .info(
                        "FuguMinionBridge enabled intervalMinutes="
                                + intervalMinutes
                                + " capCoins="
                                + capCoins);
    }

    @Override
    public void onDisable() {
        // B-302 stop barrier FIRST: close new acceptance, wait for any running apply task to finish
        // entirely, then close the gate + bump epoch. Only afterwards may teardown (and, via
        // softdepend order, AxMinions' own stop-save) proceed — never on a timeout.
        if (axPlatform != null) {
            try {
                axPlatform.closeGateAndAwait();
            } catch (Throwable ex) {
                // Never swallow a barrier failure as a clean teardown: park every held intent as
                // STOP_UNRESOLVED durably and keep A OFF until reconciliation on next boot.
                getLogger()
                        .log(
                                java.util.logging.Level.SEVERE,
                                "minion overhaul stop barrier failed; parking held intents as STOP_UNRESOLVED",
                                ex);
                if (upgradeService != null) {
                    try {
                        upgradeService.markAllHeldForStop();
                    } catch (Throwable markEx) {
                        getLogger().log(java.util.logging.Level.SEVERE, "STOP_UNRESOLVED parking failed", markEx);
                    }
                }
            }
        }
        if (claimGuardCleanup != null) {
            try {
                claimGuardCleanup.run();
            } catch (RuntimeException | LinkageError ignored) {
                // ServicesManager may already be mid-teardown.
            }
            claimGuardCleanup = null;
        }
        for (int scheduledId : new int[] {watchdogTaskId, probeTaskId, generationPollTaskId}) {
            if (scheduledId >= 0) {
                getServer().getScheduler().cancelTask(scheduledId);
            }
        }
        watchdogTaskId = probeTaskId = generationPollTaskId = -1;
        if (lifeXpService != null) {
            lifeXpService.shutdown();
        }
        if (overhaulExecutor != null) {
            overhaulExecutor.shutdownNow();
            overhaulExecutor = null;
        }
        // Drop the principal reference first so no abort token can be issued while shutting
        // down; FuguCore revokes the handle itself on PluginDisableEvent.
        principal = null;
        authorizationService = null;
        operationService = null;
        chunkSaveVerifier = null;
        tradeLogService = null;
        if (hubPanelCleanup != null) {
            try {
                hubPanelCleanup.run();
            } catch (LinkageError ignored) {
                // FuguCore hub panel API unavailable.
            }
            hubPanelCleanup = null;
        }
        if (taskId >= 0) {
            getServer().getScheduler().cancelTask(taskId);
            taskId = -1;
        }
        if (bookFile != null && !book.save(bookFile)) {
            getLogger().warning("minion owner book not saved");
        }
    }

    String toggle(UUID playerId, Boolean force) {
        boolean next = force != null ? force : !book.enabled(playerId);
        boolean previous = book.enabled(playerId);
        book.setEnabled(playerId, next);
        if (!book.save(bookFile)) {
            book.setEnabled(playerId, previous);
            return MinionTexts.saveFailed();
        }
        return MinionTexts.toggled(next);
    }

    String status(UUID playerId) {
        boolean on = book.enabled(playerId);
        MinionPriceMath.ShopRates rates = ShopRatesReader.rates(this);
        if (rates == null) {
            return MinionTexts.statusBare(on);
        }
        try {
            long spent = book.spent(playerId, MinionDay.dayKey(Instant.now()));
            String spentText = MinionPriceMath.formatMinor(spent, rates.scale());
            if (capCoins <= 0L) {
                return MinionTexts.statusOpen(on, spentText);
            }
            long cap = MinionPriceMath.capMinor(capCoins, rates.scale());
            return MinionTexts.status(on, spentText, MinionPriceMath.formatMinor(cap, rates.scale()));
        } catch (ArithmeticException ex) {
            return MinionTexts.statusBare(on);
        }
    }

    String runNow() {
        if (runner == null) {
            return MinionTexts.noMinions();
        }
        return runner.runNow();
    }

    OwnerBook book() {
        return book;
    }

    PrincipalHandle principal() {
        return principal;
    }

    OperationAuthorizationService authorizationService() {
        return authorizationService;
    }

    OperationService operationService() {
        return operationService;
    }

    WorldChunkSaveVerifier chunkSaveVerifier() {
        return chunkSaveVerifier;
    }

    ItemTradeLogService tradeLogService() {
        return tradeLogService;
    }

    private <T> T loadCoreService(Class<T> type) {
        try {
            return getServer().getServicesManager().load(type);
        } catch (RuntimeException | LinkageError ex) {
            getLogger().warning("FuguCore service unavailable: " + type.getSimpleName());
            return null;
        }
    }

    long capCoins() {
        return capCoins;
    }

    int intervalMinutes() {
        return intervalMinutes;
    }

    // ---------------------------------------------------------------------------------------------
    // B-302 overhaul wiring (feature-flagged OFF by default)
    // ---------------------------------------------------------------------------------------------

    OverhaulFlags overhaulFlags() {
        return overhaulFlags;
    }

    java.util.concurrent.Executor overhaulExecutorOrDirect() {
        ExecutorService executor = overhaulExecutor;
        if (executor != null) {
            return executor;
        }
        return Runnable::run;
    }

    FailClosedEconomy failClosedEconomy() {
        return failClosedEconomy;
    }

    String currencyIdValue() {
        return currencyIdConfig == null || currencyIdConfig.isBlank() ? "fugu_coin" : currencyIdConfig;
    }

    private CoreServiceAccess coreAccess;

    long companionSessionGeneration(UUID playerId) {
        try {
            var sessions = coreAccess == null ? null : coreAccess.companions();
            if (sessions == null || playerId == null) {
                return -1L;
            }
            return sessions.current(playerId).map(s -> s.generation()).orElse(-1L);
        } catch (RuntimeException | LinkageError ex) {
            return -1L;
        }
    }

    boolean companionVerified(UUID playerId) {
        try {
            var sessions = coreAccess == null ? null : coreAccess.companions();
            return sessions != null && playerId != null && sessions.verifyCurrent(playerId);
        } catch (RuntimeException | LinkageError ex) {
            return false;
        }
    }

    private void initOverhaul() {
        overhaulFlags = OverhaulFlags.read(key -> getConfig().getBoolean(key, false));
        coreAccess = new CoreServiceAccess(this);
        if (getServer().getPluginManager().getPlugin("AxMinions") == null) {
            return;
        }
        try {
            Path dataDir = getDataFolder().toPath();
            axPlatform =
                    new AxMinionPlatform(
                            getLogger(),
                            this::isEnabled,
                            () -> {
                                var ax = Bukkit.getPluginManager().getPlugin("AxMinions");
                                return ax != null && ax.isEnabled();
                            });
            failClosedEconomy =
                    new FailClosedEconomy(
                            getLogger(), dataDir.resolve("fail-closed-economy-audit.jsonl"));
            // P1-1 (rerun C): register the fail-closed provider + watchdog BEFORE any anchor /
            // manifest / generation validation, so no early return below can skip it. AxMinions
            // present + hooks.economy=custom must never reach the null-provider free-upgrade path.
            boolean economyRegistered =
                    EarlyEconomyGuard.start(
                            new EarlyEconomyGuard.Registration() {
                                @Override
                                public boolean registerEconomy() {
                                    return axPlatform.registerEconomy(failClosedEconomy);
                                }

                                @Override
                                public void startWatchdog() {
                                    if (watchdogTaskId < 0) {
                                        watchdogTaskId =
                                                Bukkit.getScheduler()
                                                        .runTaskTimer(
                                                                FuguMinionBridgePlugin.this,
                                                                FuguMinionBridgePlugin.this::verifyEconomyAndMoney,
                                                                20L,
                                                                20L)
                                                        .getTaskId();
                                    }
                                }
                            });
            if (!economyRegistered) {
                getLogger()
                        .warning(
                                "fail-closed economy provider not effective at startup; native upgrades are NOT claimed stopped");
            }
            getServer()
                    .getPluginManager()
                    .registerEvents(new AxPlacementListener(axPlatform), this);
            getServer()
                    .getPluginManager()
                    .registerEvents(new AxDisableListener(axPlatform), this);
            getServer()
                    .getPluginManager()
                    .registerEvents(new AxReloadListener(this::onAxReloadCommand), this);
            Optional<Path> anchorFileOpt = resolveAnchorFile(dataDir);
            if (anchorFileOpt.isEmpty()) {
                getLogger()
                        .severe(
                                "minion overhaul restore anchor configured inside the plugins folder; overhaul OFF (anchor must stay outside the restore scope)");
                return;
            }
            Path anchorFile = anchorFileOpt.get();
            restoreCoordinator = new RestoreCoordinator(dataDir, anchorFile, externalProbes());
            restoreCoordinator.init();
            if (!restoreCoordinator.manifestOk()) {
                getLogger().warning("minion overhaul restore manifest invalid; new operations OFF");
                return;
            }
            String generationId = restoreCoordinator.generationId();
            PlacementGenerations generations =
                    new PlacementGenerations(dataDir.resolve("placement-generations.jsonl"), generationId);
            generations.load();
            axPlatform.setGenerations(generations);
            restoreCoordinator.registerStore("placement-generations", generations.ledger());
            restoreCoordinator.registerRecordDir("upgrade-intents", dataDir.resolve("upgrades"));
            restoreCoordinator.registerRecordDir("milestone-claims", dataDir.resolve("milestones"));
            overhaulExecutor =
                    Executors.newSingleThreadExecutor(
                            runnable -> {
                                Thread thread = new Thread(runnable, "b302-overhaul-io");
                                thread.setDaemon(true);
                                return thread;
                            });
            overhaulExecutor.execute(() -> restoreCoordinator.refreshExternalGenerations());
            ChainedLedger evidenceLedger =
                    new ChainedLedger(dataDir.resolve("upgrades/apply-evidence.jsonl"), generationId);
            evidenceLedger.reload();
            restoreCoordinator.registerStore("upgrade-evidence", evidenceLedger);
            OverhaulPorts ports =
                    new OverhaulPorts(
                            this, coreAccess, axPlatform, evidenceLedger, restoreCoordinator.gate());
            if (overhaulFlags.upgradesEnabled()) {
                UpgradeIntentStore intentStore = new UpgradeIntentStore(dataDir.resolve("upgrades"), generationId);
                upgradeService = new UpgradeService(ports.upgradePorts(), intentStore, generationId, overhaulScale);
                Bukkit.getScheduler().runTaskLater(this, () -> upgradeService.recoverAll(), 60L);
            }
            if (overhaulFlags.milestoneRewardsEnabled()) {
                MilestoneStore milestoneStore = new MilestoneStore(dataDir.resolve("milestones"), generationId);
                milestoneService = new MilestoneService(ports.milestonePorts(overhaulExecutor), milestoneStore, generationId);
                milestoneService.loadAll();
                milestoneGuard = new MilestoneClaimGuard(ports.guardPorts());
                Bukkit.getServicesManager()
                        .register(EntitlementClaimGuard.class, milestoneGuard, this, ServicePriority.Normal);
                EntitlementClaimGuard registeredGuard = milestoneGuard;
                claimGuardCleanup =
                        () -> {
                            try {
                                Bukkit.getServicesManager().unregister(EntitlementClaimGuard.class, registeredGuard);
                            } catch (RuntimeException | LinkageError ignored) {
                                // Already gone during shutdown.
                            }
                        };
                ports.pregenerateMilestoneItems();
            }
            if (overhaulFlags.lifeXpEnabled()) {
                ChainedLedger lifeLedger = new ChainedLedger(dataDir.resolve("life-xp-journal.jsonl"), generationId);
                lifeLedger.reload();
                restoreCoordinator.registerStore("life-xp-journal", lifeLedger);
                lifeXpService = new LifeXpService(ports.lifeXpPorts(), new LifeXpJournal(lifeLedger));
                // Recovery does file IO + blocking Life queries: always off the main thread.
                overhaulExecutor.execute(
                        () -> {
                            if (lifeXpService != null) {
                                lifeXpService.recover();
                            }
                        });
            }
            if (overhaulFlags.upgradesEnabled()
                    || overhaulFlags.milestoneRewardsEnabled()
                    || overhaulFlags.lifeXpEnabled()
                    || overhaulFlags.panelActionsEnabled()) {
                generationPollTaskId =
                        Bukkit.getScheduler().runTaskTimer(this, this::pollGenerations, 200L, 200L).getTaskId();
                probeTaskId =
                        Bukkit.getScheduler()
                                .runTaskTimer(this, this::probeCycle, 100L, 5L * 60L * 20L)
                                .getTaskId();
            }
        } catch (Throwable ex) {
            getLogger().warning("minion overhaul init failed; overhaul features OFF: " + ex.getMessage());
            upgradeService = null;
            milestoneService = null;
            lifeXpService = null;
        }
    }

    /**
     * Anchor default lives outside the plugins folder (restore scope): {@code <serverRoot>/fugu-restore-anchor/}.
     * A configured path inside the plugins folder is rejected (empty) so the anchor can never be rolled
     * back together with the ledgers it is meant to outlive.
     */
    /** External generation probes for the restore coordinator (Core baseline / Life tuple / Ax probe). */
    private RestoreCoordinator.ExternalProbes externalProbes() {
        return new RestoreCoordinator.ExternalProbes() {
            @Override
            public CoreSnap core() {
                try {
                    var entitlements = coreAccess.entitlements();
                    var context = coreAccess.controlContext();
                    if (entitlements == null || context == null) {
                        return new CoreSnap(false, 0L, 0L, null);
                    }
                    var result =
                            entitlements.restoreLedgerBaseline(
                                    new dev.fugu.api.entitlement.RestoreLedgerBaselineRequest(context));
                    return result == null
                            ? new CoreSnap(false, 0L, 0L, null)
                            : new CoreSnap(
                                    result.ok(),
                                    result.restoreLedgerGeneration(),
                                    result.minCoreOperationsCount(),
                                    result.restoreCheckpointId());
                } catch (Throwable ex) {
                    return new CoreSnap(false, 0L, 0L, null);
                }
            }

            @Override
            public LifeSnap life() {
                try {
                    var result = coreAccess.lifeGeneration().query();
                    return result != null && result.ok()
                            ? new LifeSnap(
                                    true,
                                    result.maxActivitySeq(),
                                    result.clockWatermarkMaxAcceptedAtMs(),
                                    result.activityParentCount())
                            : new LifeSnap(false, 0L, 0L, 0L);
                } catch (Throwable ex) {
                    return new LifeSnap(false, 0L, 0L, 0L);
                }
            }

            @Override
            public boolean axProbeAvailable() {
                return axPlatform != null && axPlatform.probeAvailable();
            }
        };
    }

    private Optional<Path> resolveAnchorFile(Path dataDir) {
        Path pluginsDir = dataDir.toAbsolutePath().getParent();
        Path serverRoot = pluginsDir == null ? null : pluginsDir.getParent();
        String configured = getConfig().getString("minion-overhaul.restore-anchor-file", null);
        Path resolved;
        if (configured == null || configured.isBlank()) {
            resolved =
                    serverRoot == null
                            ? dataDir.getParent().resolve("fugu-restore-anchor/restore-anchor.jsonl")
                            : serverRoot.resolve("fugu-restore-anchor/restore-anchor.jsonl");
        } else {
            Path path = Path.of(configured.trim());
            resolved =
                    path.isAbsolute()
                            ? path
                            : (serverRoot == null ? dataDir.resolve(path) : serverRoot.resolve(path));
        }
        Path normalized = resolved.toAbsolutePath().normalize();
        if (pluginsDir != null && normalized.startsWith(pluginsDir.toAbsolutePath().normalize())) {
            return Optional.empty();
        }
        return Optional.of(normalized);
    }

    private Boolean lastMoneyOk;

    // Auxiliary only (never a gate): re-verify the fail-closed provider shortly after /axminions reload.
    /**
     * {@code /axminions reload} barrier (runs on the main thread from command preprocess, before the
     * reload executes): close the apply gate and wait for any in-flight apply to finish, then on the
     * next tick re-verify the fail-closed economy provider + money schedule before reopening.
     * If verification fails the gate stays closed (A OFF) until a later reload/watchdog cycle proves it.
     */
    private void onAxReloadCommand() {
        if (axPlatform == null) {
            return;
        }
        try {
            axPlatform.closeGateAndAwait();
        } catch (Throwable ex) {
            getLogger().log(java.util.logging.Level.SEVERE, "axminions reload barrier failed; apply gate stays closed", ex);
            return;
        }
        try {
            Bukkit.getScheduler()
                    .runTaskLater(
                            this,
                            () -> {
                                verifyEconomyAndMoney();
                                boolean verified =
                                        failClosedEconomy != null
                                                && axPlatform.economyMatches(failClosedEconomy)
                                                && axPlatform.moneyScheduleOk();
                                if (verified) {
                                    axPlatform.reopenGate();
                                } else {
                                    getLogger()
                                            .warning(
                                                    "axminions reload: economy/money not verified; apply gate stays closed (A OFF)");
                                }
                            },
                            1L);
        } catch (RuntimeException ex) {
            getLogger().warning("axminions reload reopen scheduling failed; apply gate stays closed");
        }
    }

    private void verifyEconomyAndMoney() {
        if (axPlatform == null || failClosedEconomy == null) {
            return;
        }
        try {
            axPlatform.invalidateCachesIfReloaded();
            if (!axPlatform.economyMatches(failClosedEconomy)) {
                boolean ok = axPlatform.registerEconomy(failClosedEconomy);
                if (!ok) {
                    getLogger()
                            .warning(
                                    "fail-closed economy provider drift; native upgrades are NOT claimed stopped");
                }
            }
            boolean moneyOk = axPlatform.moneyScheduleOk();
            if (lastMoneyOk == null || lastMoneyOk.booleanValue() != moneyOk) {
                if (!moneyOk) {
                    getLogger().warning("AxMinions money schedule drift detected; upgrade charging OFF until restored");
                } else {
                    getLogger().info("AxMinions money schedule verified");
                }
                lastMoneyOk = moneyOk;
            }
        } catch (RuntimeException | LinkageError ex) {
            getLogger().warning("economy/money verification failed; upgrade charging OFF");
        }
    }

    private void pollGenerations() {
        if (axPlatform == null || axPlatform.generations() == null || !axPlatform.generations().ok()) {
            return;
        }
        if (!overhaulFlags.upgradesEnabled() && !overhaulFlags.lifeXpEnabled()) {
            return;
        }
        List<AxMinionPlatform.LiveRef> live;
        try {
            live = axPlatform.liveRefs();
        } catch (RuntimeException ex) {
            return;
        }
        List<AxMinionPlatform.RemovedRef> removed = axPlatform.detectRemovals(live);
        if (removed.isEmpty() || overhaulExecutor == null) {
            return;
        }
        PlacementGenerations generations = axPlatform.generations();
        for (AxMinionPlatform.RemovedRef ref : removed) {
            overhaulExecutor.execute(
                    () -> {
                        boolean bump;
                        try {
                            bump = axPlatform.dbPort().selectByLocationId(ref.previousLocationId()).isEmpty();
                        } catch (Exception ex) {
                            bump = true; // DB unreadable: invalidation is the safe direction.
                        }
                        if (bump) {
                            generations.bump(ref.locKey());
                            return;
                        }
                        // DB row still present: do not bump on a possibly unloaded-chunk snapshot.
                        // Re-arm detection so a later poll re-evaluates with the row truly absent.
                        axPlatform.restoreKnown(ref.locKey(), ref.previousLocationId());
                    });
        }
    }

    /**
     * Ops invocation point for authority-proof XP reservation release (no new command or permission:
     * internal wiring on the existing overhaul executor, proof re-checked inside the service).
     */
    java.util.concurrent.CompletableFuture<Boolean> tryReleaseLifeXpReservation(String eventId, String reason) {
        if (lifeXpService == null) {
            return java.util.concurrent.CompletableFuture.completedFuture(false);
        }
        return lifeXpService.releaseReservationAsync(eventId, reason, overhaulExecutorOrDirect());
    }

    private void probeCycle() {
        if (axPlatform == null || overhaulExecutor == null || !isEnabled()) {
            return;
        }
        List<AxMinionPlatform.LiveRef> live;
        try {
            live = axPlatform.liveRefs();
        } catch (RuntimeException ex) {
            return;
        }
        String dayKey = MinionDay.dayKey(Instant.now());
        ArrayList<UUID> onlinePlayers = new ArrayList<>();
        try {
            for (Player player : Bukkit.getOnlinePlayers()) {
                onlinePlayers.add(player.getUniqueId());
            }
        } catch (RuntimeException ignored) {
            // Panel caches simply stay stale this cycle.
        }
        overhaulExecutor.execute(() -> harvestProbe(live, dayKey, onlinePlayers));
    }

    /** Async DB probe (never on main): panel snapshots + life-XP observations + recovery passes. */
    private void harvestProbe(
            List<AxMinionPlatform.LiveRef> live, String dayKey, List<UUID> onlinePlayers) {
        try {
            Map<UUID, List<OverhaulPanelData.MinionSnap>> byOwner = new HashMap<>();
            ArrayList<LifeXpService.Observation> observations = new ArrayList<>();
            AxMinionPlatform.DbPort db = axPlatform.dbPort();
            PlacementGenerations generations = axPlatform.generations();
            boolean anySelectOk = false;
            for (AxMinionPlatform.LiveRef ref : live) {
                String typeId = ref.typeId() == null ? null : ref.typeId().toLowerCase(Locale.ROOT);
                if (typeId == null || "seller".equals(typeId)) {
                    continue;
                }
                AxMinionPlatform.DbRow row = null;
                try {
                    row = db.selectByLocationId(ref.locationId()).orElse(null);
                    anySelectOk = true;
                } catch (Exception ex) {
                    row = null; // Unknown individual: panel shows stale/unknown, XP skips (fail-closed).
                }
                long individualId = row == null ? -1L : row.id();
                long actions = row == null ? ref.actions() : row.actions();
                long generation = generations == null ? -1L : generations.current(ref.locKey());
                // Panel price/requirement probe (in-memory Ax config only).
                boolean priceKnown = false;
                long priceMinor = 0L;
                long requiredActions = 0L;
                int nextLevel = ref.level() + 1;
                try {
                    var type = com.artillexstudios.axminions.api.minions.miniontype.MinionTypes.valueOf(typeId);
                    if (type != null && nextLevel >= 2 && nextLevel <= 10) {
                        double required = type.getDouble("requirements.actions", nextLevel);
                        double money = type.getDouble("requirements.money", nextLevel);
                        if (required == Math.rint(required) && required >= 0.0) {
                            requiredActions = (long) required;
                        }
                        if (overhaulScale >= 0) {
                            var minor = UpgradeMoney.majorToMinor(money, overhaulScale);
                            if (minor.isPresent()) {
                                priceKnown = true;
                                priceMinor = minor.getAsLong();
                            }
                        }
                    }
                } catch (Throwable ignored) {
                    priceKnown = false;
                }
                if (ref.owner() != null) {
                    byOwner
                            .computeIfAbsent(ref.owner(), k -> new ArrayList<>())
                            .add(
                                    new OverhaulPanelData.MinionSnap(
                                            ref.locKey(),
                                            ref.locationId(),
                                            individualId,
                                            generation,
                                            typeId,
                                            ref.level(),
                                            nextLevel,
                                            actions,
                                            requiredActions,
                                            priceKnown,
                                            priceMinor,
                                            currencyIdValue()));
                }
                if (lifeXpService != null && row != null && ref.owner() != null && generation >= 0L) {
                    LifeJobAction mapping = lifeActionFor(typeId);
                    if (mapping != null) {
                        observations.add(
                                new LifeXpService.Observation(
                                        Long.toString(row.id()),
                                        generation,
                                        ref.owner(),
                                        typeId,
                                        mapping.actionKey(),
                                        mapping.job(),
                                        row.actions(),
                                        dayKey,
                                        Instant.now()));
                    }
                }
            }
            Map<UUID, List<OverhaulPanelData.MinionSnap>> snapshotCopy = new ConcurrentHashMap<>();
            byOwner.forEach((owner, snaps) -> snapshotCopy.put(owner, List.copyOf(snaps)));
            panelSnapshots = snapshotCopy;
            if (anySelectOk) {
                axPlatform.noteProbeSuccess();
            }
            if (restoreCoordinator != null) {
                restoreCoordinator.refreshExternalGenerations();
                restoreHealthReason = restoreCoordinator.healthReason().orElse(null);
            }
            if (milestoneService != null) {
                for (UUID online : onlinePlayers) {
                    milestoneService.confirmDeliveredAsync(online);
                }
                Map<UUID, MilestoneService.Summary> summaries = new ConcurrentHashMap<>();
                for (UUID online : onlinePlayers) {
                    summaries.put(online, milestoneService.summary(online));
                }
                milestoneSummaries = summaries;
            }
            if (lifeXpService != null && !observations.isEmpty()) {
                lifeXpService.processBatch(observations, overhaulRunEpoch);
            }
            if (upgradeService != null) {
                upgradeService.recoverActive();
            }
        } catch (Throwable ex) {
            getLogger().warning("minion overhaul probe cycle failed: " + ex.getMessage());
        }
    }

    private record LifeJobAction(String actionKey, LifeSkillService.LifeJobKey job) {}

    private static LifeJobAction lifeActionFor(String typeId) {
        return switch (typeId == null ? "" : typeId) {
            case "miner" -> new LifeJobAction("minion_action_miner", LifeSkillService.LifeJobKey.MINER);
            case "lumber" -> new LifeJobAction("minion_action_lumber", LifeSkillService.LifeJobKey.HARVESTER_CHEF);
            case "farmer" -> new LifeJobAction("minion_action_farmer", LifeSkillService.LifeJobKey.HARVESTER_CHEF);
            case "fisher" -> new LifeJobAction("minion_action_fisher", LifeSkillService.LifeJobKey.ANGLER);
            case "crafter" -> new LifeJobAction("minion_action_crafter", LifeSkillService.LifeJobKey.BLACKSMITH);
            case "slayer" -> new LifeJobAction("minion_action_slayer", LifeSkillService.LifeJobKey.EXPLORER);
            default -> null;
        };
    }

    OverhaulPanelData overhaulPanelData(UUID playerId) {
        boolean economyOk =
                axPlatform != null
                        && failClosedEconomy != null
                        && axPlatform.economyMatches(failClosedEconomy);
        boolean moneyOk = axPlatform != null && axPlatform.moneyScheduleOk();
        String health = restoreHealthReason;
        MilestoneService.Summary summary = milestoneSummaries.get(playerId);
        List<OverhaulPanelData.MinionSnap> snaps =
                panelSnapshots.getOrDefault(playerId, List.of());
        return new OverhaulPanelData(
                economyOk,
                moneyOk,
                health == null && restoreCoordinator != null,
                health,
                snaps,
                summary != null && summary.achievementKnown(),
                summary == null ? 0 : summary.achievement(),
                summary == null ? 0 : summary.deliveredCount(),
                summary == null ? 0 : summary.awaitingCount(),
                summary == null ? 0 : summary.quarantinedCount(),
                summary == null ? -1 : summary.nextStageOrMinusOne());
    }

    MinionHubPanelProvider.TokenDispatch dispatchOverhaulToken(
            UUID playerId, PanelTokens.TokenEntry entry) {
        if (entry == null) {
            return MinionHubPanelProvider.TokenDispatch.rejected("操作が無効です");
        }
        return switch (entry.opType()) {
            case "up" -> dispatchUpgrade(playerId, entry);
            case "mt" -> dispatchMilestone(playerId, entry);
            default -> MinionHubPanelProvider.TokenDispatch.rejected("操作が無効です");
        };
    }

    private MinionHubPanelProvider.TokenDispatch dispatchUpgrade(
            UUID playerId, PanelTokens.TokenEntry entry) {
        if (upgradeService == null) {
            return MinionHubPanelProvider.TokenDispatch.rejected("アップグレードは現在無効です");
        }
        if (entry.priceMinorOrNull() == null) {
            return MinionHubPanelProvider.TokenDispatch.rejected("金額が確認できません");
        }
        String locKey = entry.targetKey() != null && entry.targetKey().startsWith("loc=")
                ? entry.targetKey().substring(4)
                : entry.targetKey();
        OverhaulPanelData.MinionSnap snap = null;
        for (OverhaulPanelData.MinionSnap candidate : panelSnapshots.getOrDefault(playerId, List.of())) {
            if (candidate.locKey().equals(locKey)) {
                snap = candidate;
                break;
            }
        }
        if (snap == null || snap.individualId() < 0L) {
            return MinionHubPanelProvider.TokenDispatch.rejected("対象が見つかりません");
        }
        // Live recheck on main: presence only (full identity/generation proof happens in the apply task).
        boolean livePresent =
                axPlatform != null
                        && axPlatform.liveRefs().stream().anyMatch(r -> r.locKey().equals(locKey));
        if (!livePresent) {
            return MinionHubPanelProvider.TokenDispatch.rejected("対象が見つかりません");
        }
        UpgradeService.StartOutcome outcome =
                upgradeService.start(
                        new UpgradeService.StartRequest(
                                playerId,
                                entry.sessionGeneration(),
                                snap.individualId(),
                                snap.generation(),
                                snap.locKey(),
                                snap.locationId(),
                                snap.typeId(),
                                snap.level(),
                                snap.nextLevel(),
                                entry.priceMinorOrNull(),
                                entry.currencyIdOrNull() == null ? currencyIdValue() : entry.currencyIdOrNull(),
                                overhaulScale,
                                snap.requiredActions(),
                                snap.actions()));
        return switch (outcome) {
            case STARTED -> MinionHubPanelProvider.TokenDispatch.accepted("強化を受け付けました");
            case REJECTED_DUPLICATE_ACTIVE -> MinionHubPanelProvider.TokenDispatch.rejected("処理中です");
            case REJECTED_FEATURE_OFF -> MinionHubPanelProvider.TokenDispatch.rejected("アップグレードは現在無効です");
            case REJECTED_PRECHECK -> MinionHubPanelProvider.TokenDispatch.rejected("強化できません（条件を確認してください）");
        };
    }

    private MinionHubPanelProvider.TokenDispatch dispatchMilestone(
            UUID playerId, PanelTokens.TokenEntry entry) {
        if (milestoneService == null) {
            return MinionHubPanelProvider.TokenDispatch.rejected("マイルストーン報酬は現在無効です");
        }
        String typeId = null;
        if (entry.targetKey() != null) {
            for (String part : entry.targetKey().split(";")) {
                if (part.startsWith("type:")) {
                    typeId = part.substring(5);
                }
            }
        }
        Optional<String> display = MilestoneSupport.displayForId(typeId);
        if (display.isEmpty()) {
            return MinionHubPanelProvider.TokenDispatch.rejected("種類が不正です");
        }
        var future = milestoneService.issue(playerId, display.get());
        future.whenComplete(
                (notice, error) -> {
                    String text = error != null || notice == null ? "保留しています（要確認）" : notice;
                    Bukkit.getScheduler()
                            .runTask(
                                    this,
                                    () -> {
                                        Player player = Bukkit.getPlayer(playerId);
                                        if (player != null && player.isOnline()) {
                                            player.sendMessage(text);
                                        }
                                    });
                });
        return MinionHubPanelProvider.TokenDispatch.accepted("受取を準備しています…");
    }

    private Runnable registerHubPanel() {
        if (getServer().getPluginManager().getPlugin("FuguCore") == null
                || !isHubPanelApiPresent()) {
            getLogger()
                    .info(
                            "FuguCore HubPanelProvider not available; skipping minionsell companion panel");
            return null;
        }
        try {
            return MinionHubPanelBridge.register(this);
        } catch (LinkageError ex) {
            getLogger()
                    .info(
                            "FuguCore HubPanelProvider linkage unavailable; skipping minionsell companion panel");
            return null;
        }
    }

    private static boolean isHubPanelApiPresent() {
        ClassLoader loader = FuguMinionBridgePlugin.class.getClassLoader();
        try {
            Class.forName("dev.fugu.api.hub.HubPanelProvider", false, loader);
            Class.forName("dev.fugu.api.hub.HubPanelRequest", false, loader);
            Class.forName("dev.fugu.api.hub.HubPanelView", false, loader);
            return true;
        } catch (ClassNotFoundException | LinkageError ex) {
            return false;
        }
    }
}
