package dev.fugu.fishing;

import java.io.IOException;
import java.nio.file.Path;
import org.bukkit.command.PluginCommand;
import org.bukkit.plugin.PluginManager;
import org.bukkit.plugin.java.JavaPlugin;

/**
 * Paper plugin entrypoint for FuguFishing.
 */
public final class FuguFishingPlugin extends JavaPlugin {
    private FishingConfig fishingConfig;
    private FishingDatabase database;
    private FishingEconomy economy;
    private AfkFishingGuard afkGuard;
    private NaburaService naburaService;
    private LavaFishingService lavaFishingService;
    private PullMinigameService pullMinigameService;
    private FishingTournamentService tourneyService;
    private FishingLifeBridge lifeBridge;
    private FishDisplayManager displayManager;
    private FishingGameplayService gameplayService;
    private FishingChestGui chestGui;
    private FishingCompanionBridge companionBridge;
    private FishingListener fishingListener;
    private FishingEquipmentProvider equipmentProvider;
    private Runnable hubPanelCleanup;
    private Runnable mapEventCleanup;
    private FishingQolQueryBridge qolBridge;
    private long qolRegistrationGeneration;

    @Override
    public void onEnable() {
        saveDefaultConfig();
        this.fishingConfig = FishingConfig.fromConfig(getConfig());
        Path dbPath = getDataFolder().toPath().resolve("fishing.db");
        try {
            this.database = new FishingDatabase(dbPath);
        } catch (IOException ex) {
            getLogger().severe("Failed to initialize fishing.db: " + ex.getMessage());
            getServer().getPluginManager().disablePlugin(this);
            return;
        }
        this.economy = new FishingEconomy(fishingConfig);
        this.afkGuard = new AfkFishingGuard(fishingConfig.afkStreakLimit());
        this.naburaService = new NaburaService(this, fishingConfig);
        this.lavaFishingService = new LavaFishingService(this, fishingConfig, naburaService);
        this.pullMinigameService = new PullMinigameService(this, fishingConfig);
        this.tourneyService = new FishingTournamentService(this, fishingConfig, database, economy);
        this.displayManager = new FishDisplayManager(this, fishingConfig, database);
        this.lifeBridge = new FishingLifeBridge(this);
        this.gameplayService =
                new FishingGameplayService(this, fishingConfig, database, economy, tourneyService, lifeBridge);
        this.chestGui =
                new FishingChestGui(
                        this,
                        fishingConfig,
                        database,
                        economy,
                        gameplayService,
                        tourneyService,
                        displayManager);
        this.companionBridge =
                new FishingCompanionBridge(
                        this,
                        fishingConfig,
                        database,
                        economy,
                        gameplayService,
                        tourneyService,
                        displayManager,
                        naburaService,
                        chestGui);
        this.chestGui.setCompanionBridge(companionBridge);
        this.gameplayService.setPlayerUpdateHook(companionBridge::notifyAllOpenSessions);
        this.displayManager.setChangeHook(companionBridge::notifyAllOpenSessions);
        this.displayManager.setInteractSuppressed(pullMinigameService::isActive);
        this.fishingListener =
                new FishingListener(
                        this,
                        fishingConfig,
                        afkGuard,
                        naburaService,
                        lavaFishingService,
                        pullMinigameService,
                        gameplayService);

        PluginManager pm = getServer().getPluginManager();
        pm.registerEvents(fishingListener, this);
        pm.registerEvents(lavaFishingService, this);
        pm.registerEvents(pullMinigameService, this);
        pm.registerEvents(tourneyService, this);
        pm.registerEvents(displayManager, this);
        pm.registerEvents(chestGui, this);
        pm.registerEvents(companionBridge, this);

        naburaService.start();
        lavaFishingService.start();
        pullMinigameService.start();
        tourneyService.start();
        displayManager.start();
        companionBridge.start();

        this.hubPanelCleanup = registerHubPanel();
        this.mapEventCleanup = registerMapEventProvider();
        registerQolSpi();
        registerEquipmentProvider();

        FishCommand fishCmd =
                new FishCommand(
                        fishingConfig,
                        database,
                        gameplayService,
                        tourneyService,
                        displayManager,
                        naburaService,
                        companionBridge,
                        chestGui);
        PluginCommand cmd = getCommand("fish");
        if (cmd != null) {
            cmd.setExecutor(fishCmd);
            cmd.setTabCompleter(fishCmd);
        }

        getLogger().info("FuguFishing enabled (species=" + FishCatalog.TOTAL_SPECIES + ", displays=" + displayManager.activeRecordCount() + ", lifeSpi=" + lifeBridge.isConnected() + ")");
    }

    private void registerEquipmentProvider() {
        if (getServer().getPluginManager().getPlugin("FuguCore") == null
                || !isEquipmentApiPresent()) {
            getLogger().info("FuguCore TraderEquipmentProvider API not available; skipping fishing equipment provider");
            return;
        }
        try {
            this.equipmentProvider = new FishingEquipmentProvider();
            getServer()
                    .getServicesManager()
                    .register(
                            dev.fugu.api.trader.TraderEquipmentProvider.class,
                            equipmentProvider,
                            this,
                            org.bukkit.plugin.ServicePriority.Normal);
        } catch (LinkageError ex) {
            getLogger().info("TraderEquipmentProvider linkage unavailable; skipping fishing equipment provider");
            this.equipmentProvider = null;
        }
    }

    private static boolean isEquipmentApiPresent() {
        try {
            Class.forName(
                    "dev.fugu.api.trader.TraderEquipmentProvider",
                    false,
                    FuguFishingPlugin.class.getClassLoader());
            return true;
        } catch (ClassNotFoundException | LinkageError ex) {
            return false;
        }
    }

    private void registerQolSpi() {
        unregisterQolSpi();
        if (displayManager == null) {
            return;
        }
        try {
            qolBridge =
                    new FishingQolQueryBridge(
                            displayManager, pullMinigameService, ++qolRegistrationGeneration);
            getServer()
                    .getServicesManager()
                    .register(
                            dev.fugu.api.qol.ProtectedBlockQuerySpi.class,
                            qolBridge,
                            this,
                            org.bukkit.plugin.ServicePriority.Normal);
            getServer()
                    .getServicesManager()
                    .register(
                            dev.fugu.api.qol.PlayerActionGuardSpi.class,
                            qolBridge,
                            this,
                            org.bukkit.plugin.ServicePriority.Normal);
        } catch (LinkageError ex) {
            qolBridge = null;
            getLogger().warning("QoL SPI registration unavailable: " + ex.getMessage());
        }
    }

    private void unregisterQolSpi() {
        if (qolBridge == null) {
            return;
        }
        try {
            getServer()
                    .getServicesManager()
                    .unregister(dev.fugu.api.qol.ProtectedBlockQuerySpi.class, qolBridge);
        } catch (LinkageError | RuntimeException ignored) {
            // FuguCore API unavailable during shutdown; nothing left to unregister.
        }
        try {
            getServer()
                    .getServicesManager()
                    .unregister(dev.fugu.api.qol.PlayerActionGuardSpi.class, qolBridge);
        } catch (LinkageError | RuntimeException ignored) {
            // FuguCore API unavailable during shutdown; nothing left to unregister.
        } finally {
            qolBridge = null;
        }
    }

    @Override
    public void onDisable() {
        unregisterQolSpi();
        // Bukkit unregisters this plugin's services on disable; drop the reference explicitly.
        this.equipmentProvider = null;
        this.lifeBridge = null;
        if (mapEventCleanup != null) {
            try {
                mapEventCleanup.run();
            } catch (LinkageError ignored) {
            }
            mapEventCleanup = null;
        }
        if (hubPanelCleanup != null) {
            try {
                hubPanelCleanup.run();
            } catch (LinkageError ignored) {
            }
            hubPanelCleanup = null;
        }
        if (companionBridge != null) {
            companionBridge.stop();
        }
        if (chestGui != null) {
            chestGui.closeAll();
        }
        if (pullMinigameService != null) {
            pullMinigameService.stop();
        }
        if (lavaFishingService != null) {
            lavaFishingService.stop();
        }
        if (naburaService != null) {
            naburaService.stop();
        }
        if (tourneyService != null) {
            tourneyService.stop();
        }
        if (displayManager != null) {
            displayManager.stop();
        }
        if (database != null) {
            try {
                database.close();
            } catch (IOException ex) {
                getLogger().warning("Failed to close fishing.db: " + ex.getMessage());
            } finally {
                database = null;
            }
        }
    }

    private Runnable registerHubPanel() {
        if (getServer().getPluginManager().getPlugin("FuguCore") == null
                || !isHubPanelApiPresent()) {
            getLogger().info("FuguCore HubPanelProvider not available; skipping fishing companion panel");
            return null;
        }
        try {
            return FishingHubPanelBridge.register(
                    this,
                    fishingConfig,
                    database,
                    gameplayService,
                    tourneyService,
                    displayManager,
                    companionBridge,
                    chestGui);
        } catch (LinkageError ex) {
            getLogger().info("FuguCore HubPanelProvider linkage unavailable; skipping fishing companion panel");
            return null;
        }
    }

    private Runnable registerMapEventProvider() {
        if (getServer().getPluginManager().getPlugin("FuguCore") == null
                || !isMapEventApiPresent()) {
            return null;
        }
        try {
            FishingMapEventProvider provider =
                    new FishingMapEventProvider(tourneyService, naburaService);
            getServer()
                    .getServicesManager()
                    .register(
                            dev.fugu.api.map.MapEventProvider.class,
                            provider,
                            this,
                            org.bukkit.plugin.ServicePriority.Normal);
            return () -> getServer()
                    .getServicesManager()
                    .unregister(dev.fugu.api.map.MapEventProvider.class, provider);
        } catch (LinkageError ex) {
            getLogger().info("FuguCore MapEventProvider linkage unavailable; skipping fishing map events");
            return null;
        }
    }

    private static boolean isMapEventApiPresent() {
        try {
            Class.forName("dev.fugu.api.map.MapEventProvider", false, FuguFishingPlugin.class.getClassLoader());
            return true;
        } catch (ClassNotFoundException | LinkageError ex) {
            return false;
        }
    }

    private static boolean isHubPanelApiPresent() {
        ClassLoader loader = FuguFishingPlugin.class.getClassLoader();
        try {
            Class.forName("dev.fugu.api.hub.HubPanelProvider", false, loader);
            Class.forName("dev.fugu.api.hub.HubPanelRequest", false, loader);
            Class.forName("dev.fugu.api.hub.HubPanelView", false, loader);
            return true;
        } catch (ClassNotFoundException | LinkageError ex) {
            return false;
        }
    }

    public FishingConfig fishingConfig() {
        return fishingConfig;
    }

    public FishingDatabase database() {
        return database;
    }

    public FishingEconomy economy() {
        return economy;
    }
}
