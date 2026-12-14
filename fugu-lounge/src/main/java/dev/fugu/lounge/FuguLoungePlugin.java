package dev.fugu.lounge;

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
import java.util.concurrent.Executor;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.logging.Level;
import org.bukkit.Bukkit;
import org.bukkit.command.PluginCommand;
import org.bukkit.event.EventHandler;
import org.bukkit.event.Listener;
import org.bukkit.event.server.PluginEnableEvent;
import org.bukkit.plugin.Plugin;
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
    private LoungeQolQueryBridge qolBridge;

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

            installationManager.loadAll();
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
        unregisterQolBridges();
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
