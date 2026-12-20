package dev.fugu.lounge;

import dev.fugu.api.control.ControlPlaneService;
import dev.fugu.api.delivery.PlayerdataSnapshotReader;
import dev.fugu.api.entitlement.MailboxItemPayloadVerifier;
import dev.fugu.api.entitlement.VerifiedItemPayload;
import dev.fugu.api.operation.AuthorizedOperationToken;
import dev.fugu.api.operation.ExpectedOperationContract;
import dev.fugu.api.operation.OperationAuthScope;
import dev.fugu.api.operation.OperationAuthorizationService;
import dev.fugu.api.operation.OperationInspectionResult;
import dev.fugu.api.operation.OperationService;
import dev.fugu.api.operation.PrincipalHandle;
import dev.fugu.api.plaza.PlazaLoungeSeeder;
import dev.fugu.api.trader.TraderEquipmentProvider;
import dev.fugu.contracts.control.ControlContext;
import dev.fugu.contracts.error.FuguErrorCode;
import dev.fugu.contracts.state.CoreLocalState;
import dev.fugu.lounge.billiards.BilliardManager;
import dev.fugu.lounge.blackjack.BlackjackManager;
import dev.fugu.lounge.cards.CardGameManager;
import dev.fugu.lounge.chinchiro.ChinchiroCommand;
import dev.fugu.lounge.chinchiro.ChinchiroManager;
import dev.fugu.lounge.cointoss.CoinTossCommand;
import dev.fugu.lounge.cointoss.CoinTossManager;
import dev.fugu.lounge.companion.LoungeCompanionBridge;
import dev.fugu.lounge.core.LoungeConfig;
import dev.fugu.lounge.darts.DartManager;
import dev.fugu.lounge.db.LoungeDatabase;
import dev.fugu.lounge.economy.LoungeClaimService;
import dev.fugu.lounge.economy.LoungeEconomy;
import dev.fugu.lounge.economy.WagerEscrowCoordinator;
import dev.fugu.lounge.lifegame.LifeGameCompanionBridge;
import dev.fugu.lounge.lifegame.LifeGameManager;
import dev.fugu.lounge.pack.LoungeResourcePackService;
import dev.fugu.lounge.roulette.RouletteCompanionBridge;
import dev.fugu.lounge.roulette.RouletteManager;
import java.io.IOException;
import java.nio.file.Path;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.Executor;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.logging.Level;
import org.bukkit.Bukkit;
import org.bukkit.command.CommandSender;
import org.bukkit.command.PluginCommand;
import org.bukkit.event.EventHandler;
import org.bukkit.event.Listener;
import org.bukkit.event.server.PluginEnableEvent;
import org.bukkit.plugin.Plugin;
import org.bukkit.plugin.RegisteredServiceProvider;
import org.bukkit.plugin.ServicePriority;
import org.bukkit.plugin.java.JavaPlugin;
import org.bukkit.scheduler.BukkitTask;

/**
 * Paper entrypoint for FuguLounge (3D Billiards, Darts, Card Games &amp; Texas Hold'em).
 */
public final class FuguLoungePlugin extends JavaPlugin {
    private LoungeConfig loungeConfig;
    private LoungeDatabase database;
    private LoungeEconomy economy;
    private WagerEscrowCoordinator escrow;
    private LoungeClaimService claimService;
    private LoungeParticipationRegistry participationRegistry;
    private final AtomicBoolean startupRecoveryInFlight = new AtomicBoolean(false);
    private LoungeResourcePackService resourcePackService;
    private BilliardManager billiardManager;
    private DartManager dartManager;
    private CardGameManager cardGameManager;
    private RouletteManager rouletteManager;
    private BlackjackManager blackjackManager;
    private CoinTossManager coinTossManager;
    private CoinTossCommand coinTossCommand;
    private ChinchiroManager chinchiroManager;
    private ChinchiroCommand chinchiroCommand;
    private LoungeInstallationManager installationManager;
    private LoungeMenuGui menuGui;
    private LifeGameManager lifeGameManager;
    private LoungeCompanionBridge companionBridge;
    private RouletteCompanionBridge rouletteCompanionBridge;
    private LifeGameCompanionBridge lifeGameCompanionBridge;
    private LoungeCommand loungeCommand;
    private LoungeProtectionListener protectionListener;
    private PlazaLoungeSeederImpl plazaLoungeSeeder;
    private LoungeQolQueryBridge qolBridge;
    // B-238 wiring: equipment provider, Core principal, and the legacy PURCHASE gate flag.
    // The gate starts closed and opens only when the migration scan proves there is nothing
    // left to resolve (zero open PURCHASE rows and zero unresolved quarantine rows).
    private LoungeEquipmentProvider equipmentProvider;
    private PrincipalHandle principalHandle;
    private OperationAuthorizationService authorizationService;
    private final AtomicBoolean legacyGateEvaluationInFlight = new AtomicBoolean(false);
    private volatile boolean legacyPurchaseGateOpen;
    private volatile boolean legacyPurchaseGateDetermined;
    // Package-private test hook (null in production): when set, invoked instead of the
    // Bukkit ServicesManager re-registration so unit tests can verify gate-transition
    // refreshes without a running server.
    Runnable equipmentProviderRefreshHookForTest;
    private final LoungeClaimService.LegacyCorePort legacyCorePort = new PluginLegacyCorePort();

    private BukkitTask gameTickTask;
    private BukkitTask pendingOpsTask;

    @Override
    public void onEnable() {
        try {
            saveDefaultConfig();
            reloadConfig();
            loungeConfig = LoungeConfig.from(getConfig());

            Path dbFile = getDataFolder().toPath().resolve("lounge.db");
            // Financial gate starts closed; it opens only after recorded-state recovery confirms.
            database = new LoungeDatabase(dbFile);
            try {
                database.rotateStartupBackup(5);
            } catch (IOException ex) {
                getLogger().log(Level.WARNING, "Failed to rotate lounge db startup backup", ex);
            }

            economy = new LoungeEconomy(loungeConfig);
            escrow = new WagerEscrowCoordinator(economy.asLedger(), database, loungeConfig);
            Executor mainThreadDeliveryExecutor = r -> {
                if (Bukkit.isPrimaryThread()) {
                    r.run();
                } else if (isEnabled()) {
                    Bukkit.getScheduler().runTask(this, r);
                }
            };
            claimService = new LoungeClaimService(database, economy.asLedger(), mainThreadDeliveryExecutor);
            // B-238 §8.2: the legacy PURCHASE gate is closed before anything else starts —
            // provider registration, pending-ops retries, and startup recovery all come after.
            legacyPurchaseGateOpen = false;
            legacyPurchaseGateDetermined = false;
            legacyGateEvaluationInFlight.set(false);
            claimService.setLegacyCorePort(legacyCorePort);
            // Eager principal registration (revoked by FuguCore on disable; also dropped in
            // safeShutdown). If FuguCore enables after us, principalHandle() retries lazily.
            principalHandle();
            participationRegistry = new LoungeParticipationRegistry();

            resourcePackService = new LoungeResourcePackService(this);
            resourcePackService.start(loungeConfig);

            billiardManager = new BilliardManager(this, loungeConfig, database, escrow);
            dartManager = new DartManager(this, loungeConfig, database, escrow);
            cardGameManager = new CardGameManager(this, loungeConfig, database, escrow);
            rouletteManager = new RouletteManager(this, loungeConfig, database, economy);
            blackjackManager = new BlackjackManager(this, loungeConfig, database, economy);
            coinTossManager = new CoinTossManager(this, loungeConfig, database, escrow);
            coinTossCommand = new CoinTossCommand(coinTossManager);
            chinchiroManager = new ChinchiroManager(this, loungeConfig, database, escrow);
            chinchiroCommand = new ChinchiroCommand(chinchiroManager);
            lifeGameManager = new LifeGameManager(
                    this,
                    loungeConfig,
                    escrow,
                    participationRegistry,
                    (uuid, name, won, netWorth, deltaMinor) ->
                            database.recordLifeGameResultAsync(
                                    uuid, name, won, netWorth, deltaMinor, System.currentTimeMillis()));
            lifeGameManager.setLedger(economy.asLedger());
            billiardManager.setExternalMatchCheck(
                    id -> dartManager.isPlayerInMatch(id)
                            || cardGameManager.isPlayerInMatch(id)
                            || rouletteManager.isPlayerInMatch(id)
                            || blackjackManager.isPlayerInMatch(id)
                            || coinTossManager.isPlayerInMatch(id)
                            || chinchiroManager.isPlayerInMatch(id)
                            || lifeGameManager.isPlayerInMatch(id)
                            || escrow.isSettling(id)
                            || participationRegistry.isSettlementPending(id));
            dartManager.setExternalMatchCheck(
                    id -> billiardManager.isPlayerInMatch(id)
                            || cardGameManager.isPlayerInMatch(id)
                            || rouletteManager.isPlayerInMatch(id)
                            || blackjackManager.isPlayerInMatch(id)
                            || coinTossManager.isPlayerInMatch(id)
                            || chinchiroManager.isPlayerInMatch(id)
                            || lifeGameManager.isPlayerInMatch(id)
                            || escrow.isSettling(id)
                            || participationRegistry.isSettlementPending(id));
            cardGameManager.setExternalMatchCheck(
                    id -> billiardManager.isPlayerInMatch(id)
                            || dartManager.isPlayerInMatch(id)
                            || rouletteManager.isPlayerInMatch(id)
                            || blackjackManager.isPlayerInMatch(id)
                            || coinTossManager.isPlayerInMatch(id)
                            || chinchiroManager.isPlayerInMatch(id)
                            || lifeGameManager.isPlayerInMatch(id)
                            || escrow.isSettling(id)
                            || participationRegistry.isSettlementPending(id));
            rouletteManager.setExternalMatchCheck(
                    id -> billiardManager.isPlayerInMatch(id)
                            || dartManager.isPlayerInMatch(id)
                            || cardGameManager.isPlayerInMatch(id)
                            || blackjackManager.isPlayerInMatch(id)
                            || coinTossManager.isPlayerInMatch(id)
                            || chinchiroManager.isPlayerInMatch(id)
                            || lifeGameManager.isPlayerInMatch(id)
                            || escrow.isSettling(id)
                            || participationRegistry.isSettlementPending(id));
            blackjackManager.setExternalMatchCheck(
                    id -> billiardManager.isPlayerInMatch(id)
                            || dartManager.isPlayerInMatch(id)
                            || cardGameManager.isPlayerInMatch(id)
                            || rouletteManager.isPlayerInMatch(id)
                            || coinTossManager.isPlayerInMatch(id)
                            || chinchiroManager.isPlayerInMatch(id)
                            || lifeGameManager.isPlayerInMatch(id)
                            || escrow.isSettling(id)
                            || participationRegistry.isSettlementPending(id));
            coinTossManager.setExternalMatchCheck(
                    id -> billiardManager.isPlayerInMatch(id)
                            || dartManager.isPlayerInMatch(id)
                            || cardGameManager.isPlayerInMatch(id)
                            || rouletteManager.isPlayerInMatch(id)
                            || blackjackManager.isPlayerInMatch(id)
                            || chinchiroManager.isPlayerInMatch(id)
                            || lifeGameManager.isPlayerInMatch(id)
                            || escrow.isSettling(id)
                            || participationRegistry.isSettlementPending(id));
            chinchiroManager.setExternalMatchCheck(
                    id -> billiardManager.isPlayerInMatch(id)
                            || dartManager.isPlayerInMatch(id)
                            || cardGameManager.isPlayerInMatch(id)
                            || rouletteManager.isPlayerInMatch(id)
                            || blackjackManager.isPlayerInMatch(id)
                            || coinTossManager.isPlayerInMatch(id)
                            || lifeGameManager.isPlayerInMatch(id)
                            || escrow.isSettling(id)
                            || participationRegistry.isSettlementPending(id));
            lifeGameManager.setExternalMatchCheck(
                    id -> billiardManager.isPlayerInMatch(id)
                            || dartManager.isPlayerInMatch(id)
                            || cardGameManager.isPlayerInMatch(id)
                            || rouletteManager.isPlayerInMatch(id)
                            || blackjackManager.isPlayerInMatch(id)
                            || coinTossManager.isPlayerInMatch(id)
                            || chinchiroManager.isPlayerInMatch(id)
                            || escrow.isSettling(id)
                            || participationRegistry.isSettlementPending(id));
            installationManager = new LoungeInstallationManager(
                    this, loungeConfig, database, economy, billiardManager, dartManager, cardGameManager, rouletteManager, blackjackManager);
            installationManager.setPurchaseBlockedCheck(
                    id -> escrow.isSettling(id)
                            || participationRegistry.isSettlementPending(id)
                            || rouletteManager.isPlayerSettling(id)
                            || blackjackManager.isPlayerSettling(id));
            installationManager.setLegacyPurchaseGateOpenCheck(() -> legacyPurchaseGateOpen);
            equipmentProvider = new LoungeEquipmentProvider(() -> loungeConfig, () -> legacyPurchaseGateOpen);
            equipmentProvider.setPurchaseBlockedCheck(
                    id -> escrow.isSettling(id)
                            || participationRegistry.isSettlementPending(id)
                            || rouletteManager.isPlayerSettling(id)
                            || blackjackManager.isPlayerSettling(id));
            Bukkit.getServicesManager().register(
                    TraderEquipmentProvider.class, equipmentProvider, this, ServicePriority.Normal);
            menuGui = new LoungeMenuGui(
                    this, loungeConfig, database, installationManager, billiardManager, dartManager, cardGameManager, rouletteManager, blackjackManager, resourcePackService);
            companionBridge = new LoungeCompanionBridge(
                    this, loungeConfig, database, economy, installationManager, billiardManager, dartManager, cardGameManager, menuGui);
            rouletteCompanionBridge = new RouletteCompanionBridge(
                    this, installationManager, rouletteManager, menuGui, companionBridge);
            lifeGameCompanionBridge = new LifeGameCompanionBridge(
                    this, installationManager, lifeGameManager, companionBridge);
            companionBridge.setRouletteIntegration(rouletteManager, rouletteCompanionBridge);
            companionBridge.setLifeGameIntegration(lifeGameManager, lifeGameCompanionBridge);
            companionBridge.register();
            rouletteCompanionBridge.register();
            lifeGameCompanionBridge.register();
            protectionListener = new LoungeProtectionListener(
                    this, installationManager, billiardManager, dartManager, cardGameManager, rouletteManager, blackjackManager, menuGui, companionBridge, resourcePackService);
            protectionListener.setRouletteCompanionBridge(rouletteCompanionBridge);
            protectionListener.setLifeGameManager(lifeGameManager);
            protectionListener.setLifeGameCompanionBridge(lifeGameCompanionBridge);
            protectionListener.setCoinTossManager(coinTossManager);
            protectionListener.setChinchiroManager(chinchiroManager);
            loungeCommand = new LoungeCommand(
                    this, loungeConfig, database, installationManager, billiardManager, dartManager, cardGameManager, rouletteManager, blackjackManager, menuGui, companionBridge, resourcePackService);
            loungeCommand.setRouletteCompanionBridge(rouletteCompanionBridge);
            loungeCommand.setLifeGameManager(lifeGameManager);
            loungeCommand.setLifeGameCompanionBridge(lifeGameCompanionBridge);
            loungeCommand.setCoinTossCommand(coinTossCommand);
            loungeCommand.setChinchiroCommand(chinchiroCommand);

            // Single participation registry + claim service wiring (Lane 0B, [G8-M43-01/04/05/13]).
            billiardManager.setParticipationRegistry(participationRegistry);
            dartManager.setParticipationRegistry(participationRegistry);
            cardGameManager.setParticipationRegistry(participationRegistry);
            rouletteManager.setParticipationRegistry(participationRegistry);
            blackjackManager.setParticipationRegistry(participationRegistry);
            coinTossManager.setParticipationRegistry(participationRegistry);
            chinchiroManager.setParticipationRegistry(participationRegistry);
            lifeGameManager.setParticipationRegistry(participationRegistry);
            companionBridge.setParticipationRegistry(participationRegistry);
            rouletteCompanionBridge.setParticipationRegistry(participationRegistry);
            lifeGameCompanionBridge.setParticipationRegistry(participationRegistry);
            installationManager.setParticipationRegistry(participationRegistry);
            installationManager.setClaimService(claimService);
            installationManager.setLifeGameManager(lifeGameManager);
            menuGui.setLifeGameManager(lifeGameManager);
            protectionListener.setEscrow(escrow);
            loungeCommand.setCoinTossManager(coinTossManager);
            loungeCommand.setChinchiroManager(chinchiroManager);
            companionBridge.setBlackjackManager(blackjackManager);

            Bukkit.getPluginManager().registerEvents(protectionListener, this);
            Bukkit.getPluginManager().registerEvents(menuGui, this);
            Bukkit.getPluginManager().registerEvents(coinTossManager, this);
            Bukkit.getPluginManager().registerEvents(chinchiroManager, this);

            PluginCommand cmd = getCommand("lounge");
            if (cmd != null) {
                cmd.setExecutor(loungeCommand);
                cmd.setTabCompleter(loungeCommand);
            }
            PluginCommand ctCmd = getCommand("cointoss");
            if (ctCmd != null) {
                ctCmd.setExecutor(coinTossCommand);
                ctCmd.setTabCompleter(coinTossCommand);
            }
            PluginCommand ccrCmd = getCommand("chinchiro");
            if (ccrCmd != null) {
                ccrCmd.setExecutor(chinchiroCommand);
                ccrCmd.setTabCompleter(chinchiroCommand);
            }

            // B-238 §8.2: start the legacy PURCHASE cutover scan before the pending-ops task
            // and startup recovery below; sales stay closed until it reports the gate clear.
            startLegacyGateEvaluation();

            installationManager.loadAll();
            plazaLoungeSeeder = new PlazaLoungeSeederImpl(installationManager, getLogger());
            Bukkit.getServicesManager().register(
                    PlazaLoungeSeeder.class, plazaLoungeSeeder, this, ServicePriority.Normal);
            registerQolBridgeListener();
            registerQolBridges();

            gameTickTask = Bukkit.getScheduler().runTaskTimer(this, () -> {
                billiardManager.tick();
                dartManager.tick();
                cardGameManager.tick();
                rouletteManager.tick();
                blackjackManager.tick();
                coinTossManager.tick();
                chinchiroManager.tick();
                lifeGameManager.tick();
            }, 1L, 1L);

            pendingOpsTask = Bukkit.getScheduler().runTaskTimer(this, () -> {
                if (!legacyPurchaseGateOpen) {
                    // Keep re-evaluating until the legacy gate clears (Core-populated rows that
                    // were quarantined during a transient Core absence resolve here).
                    startLegacyGateEvaluation();
                }
                if (database != null && !database.isStartupRecoveryComplete()) {
                    // Financial gate closed: only drive startup recovery, never new retries.
                    triggerStartupRecoveryAsync();
                    return;
                }
                long now = System.currentTimeMillis();
                installationManager.processPendingPurchases(now);
                if (installationManager.tryBeginRefundRetry()) {
                    Bukkit.getScheduler().runTaskAsynchronously(this, () -> {
                        try {
                            escrow.retryDueWagerSettlements(System.currentTimeMillis());
                            escrow.retryPendingOps(System.currentTimeMillis());
                        } catch (IOException ex) {
                            getLogger().log(Level.WARNING, "Pending lounge op retry failed", ex);
                        } finally {
                            installationManager.endRefundRetry();
                        }
                    });
                }
            }, 40L, 40L);

            triggerStartupRecoveryAsync();
            getLogger().info("FuguLounge enabled.");
        } catch (Throwable ex) {
            getLogger().log(Level.SEVERE, "Failed to enable FuguLounge; disabling cleanly", ex);
            safeShutdown();
            Bukkit.getPluginManager().disablePlugin(this);
        }
    }

    @Override
    public void onDisable() {
        safeShutdown();
        getLogger().info("FuguLounge disabled.");
    }

    /**
     * Drives recorded-state recovery off the main thread until the DB financial gate opens.
     * {@code recoverAllRecordedStates} calls {@code completeStartupRecovery()} only when every
     * scanned player's open holds were confirmed; until then calls are no-ops and the periodic
     * task retries.
     */
    private void triggerStartupRecoveryAsync() {
        LoungeDatabase dbRef = database;
        WagerEscrowCoordinator escrowRef = escrow;
        if (dbRef == null || escrowRef == null || dbRef.isStartupRecoveryComplete()) {
            return;
        }
        if (!startupRecoveryInFlight.compareAndSet(false, true)) {
            return;
        }
        try {
            Bukkit.getScheduler().runTaskAsynchronously(this, () -> {
                try {
                    WagerEscrowCoordinator.StartupRecoveryReport report =
                            escrowRef.recoverAllRecordedStates(System.currentTimeMillis());
                    getLogger().info("Lounge startup recovery: players=" + report.playersScanned()
                            + " released=" + report.released()
                            + " quarantined=" + report.quarantined()
                            + " resumed=" + report.settlementsResumed()
                            + " pending=" + report.pending()
                            + " financialGateOpened=" + report.financialGateOpened());
                } catch (RuntimeException ex) {
                    getLogger().log(Level.WARNING, "Lounge startup recovery failed; will retry", ex);
                } finally {
                    startupRecoveryInFlight.set(false);
                }
            });
        } catch (RuntimeException ex) {
            startupRecoveryInFlight.set(false);
            getLogger().log(Level.WARNING, "Failed to schedule lounge startup recovery", ex);
        }
    }

    public PlazaLoungeSeeder plazaLoungeSeeder() {
        return plazaLoungeSeeder;
    }

    /** Whether the legacy PURCHASE migration gate has cleared (sales may open). */
    public boolean legacyPurchaseGateOpen() {
        return legacyPurchaseGateOpen;
    }

    /**
     * Pure transition decision: refresh when the value changed, or when the gate is first
     * determined open (the villager registry may have snapshotted the closed-gate catalog).
     */
    static boolean shouldRefreshEquipmentProviderOnGateUpdate(
            boolean previousOpen, boolean open, boolean previouslyDetermined) {
        if (previousOpen != open) {
            return true;
        }
        return open && !previouslyDetermined;
    }

    /**
     * Records a new legacy gate value and, on a relevant transition, re-registers the
     * equipment provider on the main thread so the villager registry re-snapshots the
     * catalog (empty while closed, 6/7 SKUs once open). Returns whether a refresh was
     * required (and scheduled, unless disabled or the test hook intercepted it).
     */
    synchronized boolean updateLegacyPurchaseGate(boolean open) {
        boolean shouldRefresh = shouldRefreshEquipmentProviderOnGateUpdate(
                legacyPurchaseGateOpen, open, legacyPurchaseGateDetermined);
        legacyPurchaseGateOpen = open;
        legacyPurchaseGateDetermined = true;
        if (shouldRefresh) {
            scheduleEquipmentProviderRefresh();
        }
        return shouldRefresh;
    }

    private void scheduleEquipmentProviderRefresh() {
        if (!isEnabled()) {
            return;
        }
        Runnable hook = equipmentProviderRefreshHookForTest;
        if (hook != null) {
            hook.run();
            return;
        }
        try {
            if (Bukkit.isPrimaryThread()) {
                refreshEquipmentProviderRegistration();
            } else {
                Bukkit.getScheduler().runTask(this, this::refreshEquipmentProviderRegistration);
            }
        } catch (RuntimeException | LinkageError ignored) {
            // Server shutting down / scheduler unavailable: safe to skip.
        }
    }

    private void refreshEquipmentProviderRegistration() {
        if (!isEnabled() || equipmentProvider == null) {
            return;
        }
        // Re-register so the villager registry re-snapshots the catalog (prices / lifegame gate).
        try {
            Bukkit.getServicesManager().unregister(TraderEquipmentProvider.class, equipmentProvider);
            Bukkit.getServicesManager().register(
                    TraderEquipmentProvider.class, equipmentProvider, this, ServicePriority.Normal);
        } catch (RuntimeException | LinkageError ex) {
            getLogger().log(Level.WARNING, "Failed to refresh lounge equipment provider registration", ex);
        }
    }

    OperationAuthorizationService authorizationService() {
        OperationAuthorizationService auth = authorizationService;
        if (auth != null) {
            return auth;
        }
        auth = loadCoreService(OperationAuthorizationService.class);
        authorizationService = auth;
        return auth;
    }

    /**
     * Lazily registers this plugin as a Core principal (design §3.1). The direct call site is in
     * this class so Core's StackWalker caller-classloader check sees the plugin class itself.
     * FuguCore revokes the handle on {@code PluginDisableEvent}; {@link #onDisable} also drops
     * our reference. Returns {@code null} (fail closed) while Core is absent or refuses.
     */
    PrincipalHandle principalHandle() {
        PrincipalHandle principal = principalHandle;
        if (principal != null) {
            return principal;
        }
        OperationAuthorizationService auth = authorizationService();
        if (auth == null) {
            return null;
        }
        try {
            principal = auth.registerPrincipal(this);
        } catch (RuntimeException | LinkageError ex) {
            getLogger().warning("FuguCore principal registration refused: " + ex.getMessage());
            return null;
        }
        principalHandle = principal;
        return principal;
    }

    private <T> T loadCoreService(Class<T> type) {
        try {
            RegisteredServiceProvider<T> rsp = Bukkit.getServicesManager().getRegistration(type);
            return rsp == null ? null : rsp.getProvider();
        } catch (RuntimeException | LinkageError ex) {
            return null;
        }
    }

    private Optional<ControlContext> controlContext() {
        ControlPlaneService control = loadCoreService(ControlPlaneService.class);
        if (control == null) {
            return Optional.empty();
        }
        try {
            ControlPlaneService.StatusResult status = control.status();
            if (status == null
                    || status.errorCode() != FuguErrorCode.OK
                    || status.localState() != CoreLocalState.ACTIVE
                    || status.adoptedContext().isEmpty()) {
                return Optional.empty();
            }
            return status.adoptedContext();
        } catch (RuntimeException | LinkageError ex) {
            return Optional.empty();
        }
    }

    /** Starts one legacy gate scan unless one is already running; completion updates the flag. */
    void startLegacyGateEvaluation() {
        LoungeClaimService svc = claimService;
        if (svc == null || !legacyGateEvaluationInFlight.compareAndSet(false, true)) {
            return;
        }
        svc.setLegacyCorePort(legacyCorePort);
        try {
            svc.evaluateLegacyPurchaseGateAsync(System.currentTimeMillis())
                    .whenComplete((report, err) -> {
                        legacyGateEvaluationInFlight.set(false);
                        if (err != null || report == null) {
                            getLogger().warning("Lounge legacy gate evaluation failed; sales remain closed");
                            return;
                        }
                        updateLegacyPurchaseGate(report.gateOpen());
                        getLogger().info("Lounge legacy purchase gate: scanned=" + report.scanned()
                                + " deliveredArchived=" + report.archivedDelivered()
                                + " refundedArchived=" + report.archivedRefunded()
                                + " intentTombstoned=" + report.tombstonedIntent()
                                + " quarantined=" + report.quarantined()
                                + " gateOpen=" + report.gateOpen());
                    });
        } catch (RuntimeException ex) {
            legacyGateEvaluationInFlight.set(false);
            getLogger().log(Level.WARNING, "Failed to start lounge legacy gate evaluation", ex);
        }
    }

    /** Recomputes the gate flag from the DB (used after an explicit admin migration). */
    void refreshLegacyPurchaseGateAsync() {
        LoungeDatabase dbRef = database;
        if (dbRef == null) {
            return;
        }
        dbRef.callAsync(() -> dbRef.isLegacyPurchaseGateClear())
                .whenComplete((clear, err) -> {
                    if (err == null && clear != null) {
                        updateLegacyPurchaseGate(clear);
                    }
                });
    }

    /**
     * Administrator-only explicit migration entry point for {@code /lounge admin
     * legacy-migrate-entitlement}. The evidence id has already been validated as mandatory by
     * the command parser and is re-validated in {@link LoungeClaimService}; migration runs under
     * the {@code LEGACY_MIGRATION_ENTITLEMENT} scope and archives the row only on Core commit.
     */
    public void migrateLegacyPurchaseEntitlement(CommandSender sender, UUID opId, String evidenceId) {
        LoungeClaimService svc = claimService;
        if (svc == null) {
            LoungeTexts.sendError(sender, "ラウンジが起動していないため移行できません。");
            return;
        }
        svc.setLegacyCorePort(legacyCorePort);
        svc.migrateLegacyPurchaseEntitlementAsync(opId, evidenceId, true, System.currentTimeMillis())
                .whenComplete((outcome, err) -> {
                    Runnable report = () -> {
                        if (!isEnabled()) {
                            return;
                        }
                        if (err != null || outcome == null || !outcome.ok()) {
                            String detail = outcome == null ? "UNKNOWN" : outcome.detail();
                            LoungeTexts.sendError(sender,
                                    "旧購入データの移行に失敗しました (op=" + opId + ", " + detail + ")。行はそのまま隔離保持されています。");
                            return;
                        }
                        LoungeTexts.sendSuccess(sender,
                                "旧購入データを郵便へ移行しました (op=" + opId
                                        + ", operation=" + outcome.operationIdOrNull()
                                        + ", entitlement=" + outcome.entitlementIdOrNull() + ")。");
                        refreshLegacyPurchaseGateAsync();
                    };
                    try {
                        if (Bukkit.isPrimaryThread()) {
                            report.run();
                        } else {
                            Bukkit.getScheduler().runTask(this, report);
                        }
                    } catch (RuntimeException ignored) {
                        // Server shutting down: the durable outcome is already recorded.
                    }
                });
    }

    /** {@code fugu-core-api} backed {@link LoungeClaimService.LegacyCorePort} (fail-closed). */
    private final class PluginLegacyCorePort implements LoungeClaimService.LegacyCorePort {
        private static final long TOKEN_TTL_MS = 120_000L;

        @Override
        public CompletableFuture<OperationInspectionResult> inspect(ExpectedOperationContract contract) {
            OperationService operations = loadCoreService(OperationService.class);
            Optional<ControlContext> ctx = controlContext();
            if (operations == null || ctx.isEmpty()) {
                return CompletableFuture.failedFuture(new IllegalStateException("core-unavailable"));
            }
            try {
                return operations.inspectOperationByIdempotencyKeyAsync(
                        new OperationService.OperationInspectionRequest(contract, ctx.get()));
            } catch (RuntimeException ex) {
                return CompletableFuture.failedFuture(ex);
            }
        }

        @Override
        public CompletableFuture<OperationService.OperationExecutionResult> abort(
                ExpectedOperationContract contract, AuthorizedOperationToken token) {
            OperationService operations = loadCoreService(OperationService.class);
            Optional<ControlContext> ctx = controlContext();
            if (operations == null || ctx.isEmpty()) {
                return CompletableFuture.failedFuture(new IllegalStateException("core-unavailable"));
            }
            try {
                return operations.abortUncommittedOperationAsync(
                        new OperationService.AbortOperationRequest(contract, token, ctx.get()));
            } catch (RuntimeException ex) {
                return CompletableFuture.failedFuture(ex);
            }
        }

        @Override
        public CompletableFuture<OperationService.OperationExecutionResult> executeMigration(
                ExpectedOperationContract migrationContract,
                ExpectedOperationContract expectedSink,
                ExpectedOperationContract expectedRefund,
                VerifiedItemPayload verifiedItem,
                AuthorizedOperationToken token) {
            OperationService operations = loadCoreService(OperationService.class);
            Optional<ControlContext> ctx = controlContext();
            if (operations == null || ctx.isEmpty()) {
                return CompletableFuture.failedFuture(new IllegalStateException("core-unavailable"));
            }
            try {
                return operations.executeLegacyLoungeMigrationEntitlementAsync(
                        new OperationService.LegacyMigrationEntitlementRequest(
                                migrationContract, expectedSink, expectedRefund, verifiedItem, token, ctx.get()));
            } catch (RuntimeException ex) {
                return CompletableFuture.failedFuture(ex);
            }
        }

        @Override
        public AuthorizedOperationToken issueToken(
                OperationAuthScope scope, ExpectedOperationContract contract) {
            OperationAuthorizationService auth = authorizationService();
            PrincipalHandle principal = principalHandle();
            if (auth == null || principal == null) {
                throw new SecurityException("core principal unavailable");
            }
            return auth.issueAuthorizedOperationToken(principal, scope, contract, null, 0L, 0L, TOKEN_TTL_MS);
        }

        @Override
        public VerifiedItemPayload verifyMigrationItem(dev.fugu.lounge.core.LoungeType type) {
            MailboxItemPayloadVerifier verifier = loadCoreService(MailboxItemPayloadVerifier.class);
            LoungeEquipmentProvider provider = equipmentProvider;
            if (verifier == null || provider == null || type == null) {
                throw new IllegalStateException("item verifier unavailable");
            }
            String stableKey = LoungeEquipmentProvider.stableKeyFor(type);
            byte[] bytes = provider.buildUnitItemBytes(
                    new TraderEquipmentProvider.BuildUnitItemRequest(stableKey, ""));
            return verifier.verifyItem(
                    new MailboxItemPayloadVerifier.ItemVerifyRequest(stableKey, "", bytes));
        }

        @Override
        public CompletableFuture<Boolean> snapshotProvesDelivered(UUID playerUuid, UUID opId) {
            PlayerdataSnapshotReader reader = loadCoreService(PlayerdataSnapshotReader.class);
            if (reader == null || playerUuid == null || opId == null) {
                return CompletableFuture.completedFuture(false);
            }
            try {
                // Design §8.2: only an offline player's authoritative .dat can prove delivery.
                if (Bukkit.getPlayer(playerUuid) != null) {
                    return CompletableFuture.completedFuture(false);
                }
            } catch (RuntimeException | LinkageError ignored) {
                // No server handle (tests): fall through to the snapshot read.
            }
            CompletableFuture<PlayerdataSnapshotReader.PlayerdataSnapshot> snapshot;
            try {
                snapshot = reader.readAuthoritativeSnapshotAsync(playerUuid);
            } catch (RuntimeException ex) {
                return CompletableFuture.completedFuture(false);
            }
            if (snapshot == null) {
                return CompletableFuture.completedFuture(false);
            }
            return snapshot.handle((snap, err) -> {
                if (err != null || snap == null || !snap.isReadable()) {
                    return false;
                }
                String wanted = opId.toString();
                for (var entry : snap.inventoryStringPdcBySlotKey().entrySet()) {
                    if (entry.getKey() != null
                            && entry.getKey().endsWith("|fugu_lounge:claim_op_id")
                            && wanted.equals(entry.getValue())) {
                        return true;
                    }
                }
                return false;
            });
        }
    }

    public LoungeConfig reloadLoungeConfig() {
        reloadConfig();
        LoungeConfig updated = LoungeConfig.from(getConfig());
        this.loungeConfig = updated;
        if (economy != null) {
            economy.setCurrencyId(updated.currency());
        }
        if (billiardManager != null) {
            billiardManager.setConfig(updated);
        }
        if (dartManager != null) {
            dartManager.setConfig(updated);
        }
        if (cardGameManager != null) {
            cardGameManager.setConfig(updated);
        }
        if (rouletteManager != null) {
            rouletteManager.setConfig(updated);
        }
        if (blackjackManager != null) {
            blackjackManager.setConfig(updated);
        }
        if (coinTossManager != null) {
            coinTossManager.setConfig(updated);
        }
        if (chinchiroManager != null) {
            chinchiroManager.setConfig(updated);
        }
        if (lifeGameManager != null) {
            lifeGameManager.setConfig(updated);
        }
        if (installationManager != null) {
            installationManager.setConfig(updated);
        }
        if (menuGui != null) {
            menuGui.setConfig(updated);
        }
        if (companionBridge != null) {
            companionBridge.setConfig(updated);
        }
        if (loungeCommand != null) {
            loungeCommand.setConfig(updated);
        }
        if (resourcePackService != null) {
            resourcePackService.start(updated);
        }
        // Re-register so the villager registry re-snapshots the catalog (prices / lifegame gate).
        refreshEquipmentProviderRegistration();
        return updated;
    }

    /**
     * Delayed QoL SPI registration (B-243a, {@code softdepend} on FuguCore): registers when
     * FuguCore is already enabled, otherwise on its later {@code PluginEnableEvent}.
     * Caller-side {@link LinkageError} isolation keeps {@code dev.fugu.api.qol.*} unreachable
     * while FuguCore / fugu-core-api is absent; re-registration always unregisters the old
     * bridge first.
     */
    private void registerQolBridgeListener() {
        Bukkit.getPluginManager()
                .registerEvents(
                        new Listener() {
                            @EventHandler
                            public void onPluginEnable(PluginEnableEvent event) {
                                if ("FuguCore".equals(event.getPlugin().getName())) {
                                    registerQolBridges();
                                }
                            }
                        },
                        this);
    }

    private void registerQolBridges() {
        try {
            Plugin core = Bukkit.getPluginManager().getPlugin("FuguCore");
            if (core == null || !core.isEnabled()) {
                return;
            }
            unregisterQolBridges();
            qolBridge = new LoungeQolQueryBridge(installationManager, participationRegistry);
            qolBridge.markRegistered();
            Bukkit.getServicesManager()
                    .register(
                            dev.fugu.api.qol.ProtectedBlockQuerySpi.class,
                            qolBridge,
                            this,
                            ServicePriority.Normal);
            Bukkit.getServicesManager()
                    .register(
                            dev.fugu.api.qol.PlayerActionGuardSpi.class,
                            qolBridge,
                            this,
                            ServicePriority.Normal);
        } catch (LinkageError | RuntimeException ex) {
            qolBridge = null;
            getLogger().fine("FuguLounge QoL SPI registration skipped: " + ex);
        }
    }

    private void unregisterQolBridges() {
        if (qolBridge == null) {
            return;
        }
        try {
            Bukkit.getServicesManager()
                    .unregister(dev.fugu.api.qol.ProtectedBlockQuerySpi.class, qolBridge);
            Bukkit.getServicesManager()
                    .unregister(dev.fugu.api.qol.PlayerActionGuardSpi.class, qolBridge);
        } catch (LinkageError | RuntimeException ignored) {
            // Services may already be gone during shutdown.
        } finally {
            qolBridge = null;
        }
    }

    private void safeShutdown() {
        if (plazaLoungeSeeder != null) {
            try {
                Bukkit.getServicesManager().unregister(PlazaLoungeSeeder.class, plazaLoungeSeeder);
            } catch (RuntimeException | LinkageError ignored) {
                // Services may already be gone during shutdown.
            }
            plazaLoungeSeeder = null;
        }
        unregisterQolBridges();
        // Drop the Core principal first (FuguCore also revokes it on PluginDisableEvent) and
        // unregister the equipment provider so no quote can be issued while shutting down.
        principalHandle = null;
        authorizationService = null;
        legacyPurchaseGateOpen = false;
        legacyPurchaseGateDetermined = false;
        legacyGateEvaluationInFlight.set(false);
        if (equipmentProvider != null) {
            try {
                Bukkit.getServicesManager().unregister(TraderEquipmentProvider.class, equipmentProvider);
            } catch (RuntimeException | LinkageError ignored) {
                // Services may already be gone during shutdown.
            }
            equipmentProvider = null;
        }
        if (gameTickTask != null) {
            try {
                gameTickTask.cancel();
            } catch (Exception ignored) {
            }
            gameTickTask = null;
        }
        if (pendingOpsTask != null) {
            try {
                pendingOpsTask.cancel();
            } catch (Exception ignored) {
            }
            pendingOpsTask = null;
        }
        // Close new acceptance + the DB financial gate first. Recorded/in-flight rows are kept
        // durable for restart recovery; there is deliberately no blanket cancel/refund here.
        if (escrow != null) {
            try {
                escrow.shutdown();
            } catch (Exception ex) {
                getLogger().log(Level.WARNING, "Error shutting down escrow", ex);
            }
        }
        if (rouletteCompanionBridge != null) {
            try {
                rouletteCompanionBridge.unregister();
            } catch (Exception ex) {
                getLogger().log(Level.WARNING, "Error unregistering rouletteCompanionBridge", ex);
            }
        }
        if (lifeGameCompanionBridge != null) {
            try {
                lifeGameCompanionBridge.unregister();
            } catch (Exception ex) {
                getLogger().log(Level.WARNING, "Error unregistering lifeGameCompanionBridge", ex);
            }
        }
        if (companionBridge != null) {
            try {
                companionBridge.unregister();
            } catch (Exception ex) {
                getLogger().log(Level.WARNING, "Error unregistering companionBridge", ex);
            }
        }
        if (installationManager != null) {
            try {
                installationManager.shutdown();
            } catch (Exception ex) {
                getLogger().log(Level.WARNING, "Error shutting down installationManager", ex);
            }
        }
        if (billiardManager != null) {
            try {
                billiardManager.shutdown();
            } catch (Exception ex) {
                getLogger().log(Level.WARNING, "Error shutting down billiardManager", ex);
            }
        }
        if (dartManager != null) {
            try {
                dartManager.shutdown();
            } catch (Exception ex) {
                getLogger().log(Level.WARNING, "Error shutting down dartManager", ex);
            }
        }
        if (cardGameManager != null) {
            try {
                cardGameManager.shutdown();
            } catch (Exception ex) {
                getLogger().log(Level.WARNING, "Error shutting down cardGameManager", ex);
            }
        }
        if (rouletteManager != null) {
            try {
                rouletteManager.shutdown();
            } catch (Exception ex) {
                getLogger().log(Level.WARNING, "Error shutting down rouletteManager", ex);
            }
        }
        if (blackjackManager != null) {
            try {
                blackjackManager.shutdown();
            } catch (Exception ex) {
                getLogger().log(Level.WARNING, "Error shutting down blackjackManager", ex);
            }
        }
        if (coinTossManager != null) {
            try {
                coinTossManager.shutdown();
            } catch (Exception ex) {
                getLogger().log(Level.WARNING, "Error shutting down coinTossManager", ex);
            }
        }
        if (chinchiroManager != null) {
            try {
                chinchiroManager.shutdown();
            } catch (Exception ex) {
                getLogger().log(Level.WARNING, "Error shutting down chinchiroManager", ex);
            }
        }
        if (lifeGameManager != null) {
            try {
                lifeGameManager.shutdown();
            } catch (Exception ex) {
                getLogger().log(Level.WARNING, "Error shutting down lifeGameManager", ex);
            }
        }
        if (resourcePackService != null) {
            try {
                resourcePackService.stop();
            } catch (Exception ignored) {
            }
        }
        if (database != null) {
            try {
                database.close();
            } catch (IOException ex) {
                getLogger().log(Level.WARNING, "Error closing lounge.db", ex);
            }
            database = null;
        }
    }
}
