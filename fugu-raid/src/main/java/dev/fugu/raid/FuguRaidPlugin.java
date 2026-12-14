package dev.fugu.raid;

import java.util.UUID;
import org.bukkit.World;
import org.bukkit.command.PluginCommand;
import org.bukkit.event.EventHandler;
import org.bukkit.event.Listener;
import org.bukkit.event.player.PlayerQuitEvent;
import org.bukkit.event.server.PluginEnableEvent;
import org.bukkit.plugin.java.JavaPlugin;

/** B-149: Fugu Raid Reborn (modular multi-floor extraction raid). */
public final class FuguRaidPlugin extends JavaPlugin implements Listener {
    private boolean enabled;
    private RaidWorldService world;
    private RaidLiftService liftService;
    private RaidMobService mobService;
    private RaidBossService bossService;
    private RaidGimmickService gimmickService;
    private RaidDecorDisplayService decorService;
    private RaidEncounterService encounterService;
    private RaidMvpTracker mvpTracker;
    private RaidDownedService downedService;
    private RaidHudBridge hudBridge;
    private RaidStatsStore statsStore;
    private RaidEntryBillingService entryBillingService;
    private RaidCombatSoftDep combatSoftDep;
    private RaidArtifactExchangeService exchangeService;
    private RaidRunService runService;
    private RaidLobbyService lobbyService;
    private RaidLobbyGui lobbyGui;
    private RaidStatsGui statsGui;
    private RaidTacticalListener tacticalListener;
    private RaidCompanionBridge companionBridge;
    private RaidHubPanelProvider hubPanelProvider;
    private boolean hubPanelRegistered;
    private RaidMapEventProvider mapEventProvider;
    private boolean mapEventRegistered;
    private RaidQolQueryBridge qolBridge;
    private boolean qolRegistered;
    private long qolRegistrationGeneration;

    @Override
    public void onEnable() {
        saveDefaultConfig();
        RaidConfig config = new RaidConfig(this);
        enabled = config.enabled();
        if (!enabled) {
            // B-243a section 1.4 row 8: register an explicit-disabled SPI so callers can
            // distinguish a normal non-owner from a not-ready provider.
            registerQolSpi();
            getServer().getPluginManager().registerEvents(this, this);
            getLogger().info("FuguRaid disabled by config.");
            return;
        }
        liftService = new RaidLiftService(config.worldName(), config.elevatorCooldownMillis());
        mobService = new RaidMobService(this, config);
        bossService = new RaidBossService(this, config);
        world = new RaidWorldService(this, config, liftService, mobService);
        world.bindBossService(bossService);
        RaidMailboxFallback mailboxFallback = new RaidMailboxFallback(this);
        runService = new RaidRunService(this, config, world, mailboxFallback, mobService);
        runService.bindBossService(bossService);
        gimmickService = new RaidGimmickService(this, config, world, mobService);
        decorService = new RaidDecorDisplayService(this, config);
        world.bindDecorService(decorService);
        runService.bindDecorService(decorService);
        gimmickService.bindDecorService(decorService);
        mvpTracker = new RaidMvpTracker();
        downedService = new RaidDownedService(this, world);
        downedService.setReviveCallback(
                (rescuerId, downedId) ->
                        mvpTracker.recordRevive(
                                rescuerId, RaidLobbyService.resolvePlayerName(rescuerId)));
        encounterService = new RaidEncounterService(this, config, world, mobService);
        world.bindEncounterService(encounterService);
        encounterService.bindRunService(runService);
        encounterService.bindDownedService(downedService);
        encounterService.bindDecorService(decorService);
        encounterService.bindMvpTracker(mvpTracker);
        mobService.bindDownedService(downedService);
        mobService.bindMvpTracker(mvpTracker);
        bossService.bindDownedService(downedService);
        bossService.bindMvpTracker(mvpTracker);
        gimmickService.bindDownedService(downedService);
        gimmickService.bindEncounterService(encounterService);
        runService.bindGimmickService(gimmickService);
        runService.bindDownedService(downedService);
        runService.bindEncounterService(encounterService);
        runService.bindMvpTracker(mvpTracker);
        hudBridge = new RaidHudBridge(this, world, runService, mobService, bossService);
        hudBridge.bindWave3Services(gimmickService, downedService);
        hudBridge.registerChannel();
        runService.bindHudBridge(hudBridge);
        statsStore = new RaidStatsStore(getDataFolder().toPath().resolve("raid-stats.yml"), getLogger());
        statsStore.load();
        entryBillingService = new RaidEntryBillingService(this, config, statsStore);
        combatSoftDep = new RaidCombatSoftDep(this);
        runService.bindStatsStore(statsStore);
        runService.bindEntryBillingService(entryBillingService);
        runService.bindCombatSoftDep(combatSoftDep);
        bossService.bindBossDefeatRewardHook(runService::onBossDefeated);
        exchangeService = new RaidArtifactExchangeService(this, config, world, runService, mailboxFallback);
        statsGui = new RaidStatsGui(statsStore);
        lobbyService = new RaidLobbyService();
        lobbyGui = new RaidLobbyGui(lobbyService, runService);
        lobbyGui.bindWave4Services(statsStore, exchangeService);
        lobbyService.bindGuiRefreshHook(lobbyGui::refreshIfViewing);
        RaidLobbyGuiListener lobbyGuiListener = new RaidLobbyGuiListener(lobbyService, lobbyGui, runService);
        lobbyGuiListener.bindWave4Services(statsGui, exchangeService);

        liftService.startTickTask(this);
        getServer().getPluginManager().registerEvents(liftService, this);
        getServer().getPluginManager().registerEvents(mobService, this);
        getServer().getPluginManager().registerEvents(bossService, this);
        getServer().getPluginManager().registerEvents(gimmickService, this);
        getServer().getPluginManager().registerEvents(decorService, this);
        getServer().getPluginManager().registerEvents(encounterService, this);
        getServer().getPluginManager().registerEvents(downedService, this);
        getServer().getPluginManager().registerEvents(new RaidProtectionListener(config.worldName()), this);
        getServer().getPluginManager().registerEvents(new RaidBuildGuardListener(world), this);
        getServer()
                .getPluginManager()
                .registerEvents(new RaidSessionGuardListener(config, world, runService), this);
        getServer()
                .getPluginManager()
                .registerEvents(new RaidDeathListener(world, runService, downedService), this);
        getServer().getPluginManager().registerEvents(lobbyGuiListener, this);
        getServer()
                .getPluginManager()
                .registerEvents(new RaidTomeListener(world, combatSoftDep), this);
        tacticalListener = new RaidTacticalListener(world, runService, gimmickService, downedService);
        tacticalListener.bindCombatServices(mobService, bossService, encounterService);
        mobService.bindSmokeStealthPredicate(tacticalListener::isSmokeStealthed);
        bossService.bindSmokeStealthPredicate(tacticalListener::isSmokeStealthed);
        encounterService.bindSmokeStealthPredicate(tacticalListener::isSmokeStealthed);
        runService.bindTacticalCooldownClearHook(tacticalListener::clearCooldowns);
        runService.bindTacticalPlayerClearHook(tacticalListener::clearPlayerStealth);
        getServer().getPluginManager().registerEvents(tacticalListener, this);
        getServer().getPluginManager().registerEvents(this, this);

        companionBridge =
                new RaidCompanionBridge(
                        this,
                        config,
                        world,
                        runService,
                        mobService,
                        lobbyService,
                        lobbyGui,
                        statsStore,
                        exchangeService,
                        entryBillingService);
        companionBridge.registerChannels();
        getServer().getPluginManager().registerEvents(companionBridge, this);
        lobbyService.addGuiRefreshHook(companionBridge::refreshIfOpen);

        RaidCommand command = new RaidCommand(world, runService, mobService, lobbyService, lobbyGui);
        command.bindStatsStore(statsStore);
        command.bindEncounterService(encounterService);
        command.bindCompanionBridge(companionBridge);
        PluginCommand raid = getCommand("raid");
        if (raid == null) {
            getLogger().warning("command missing: raid");
        } else {
            raid.setExecutor(command);
            raid.setTabCompleter(command);
        }
        registerQolSpi();
        registerHubPanel();
        registerMapEventProvider();
        int swept = sweepResidualOnEnable();
        if (bossService != null && world != null && world.raidWorldOrNull() != null) {
            swept += bossService.purgeOwnedEntities(world.raidWorldOrNull());
        }
        if (encounterService != null && world != null && world.raidWorldOrNull() != null) {
            swept += encounterService.purgeOwnedEntities(world.raidWorldOrNull());
        }
        if (swept > 0) {
            getLogger().info("FuguRaid startup sweep removed " + swept + " residual owned entities.");
        }
        getLogger()
                .info(
                        "FuguRaid enabled (B-149 Wave 1, world="
                                + config.worldName()
                                + ", grid="
                                + config.layoutWidth()
                                + "x"
                                + config.layoutDepth()
                                + ", floors="
                                + config.layoutFloors()
                                + ", floorSepX="
                                + config.floorSeparationX()
                                + ", sizeRange="
                                + config.minRoomSize()
                                + "-"
                                + config.maxRoomSize()
                                + ", maxHeight="
                                + config.interiorHeight()
                                + ", workers="
                                + config.workerThreads()
                                + ", budgetMs="
                                + config.batchBudgetMillis()
                                + ", maxBlocksPerTick="
                                + config.maxBlocksPerTick()
                                + ", customTreasure="
                                + config.customTreasureEnabled()
                                + ", rollsMultiplier="
                                + config.lootRollsMultiplier()
                                + ", mobsEnabled="
                                + config.mobsEnabled()
                                + ", maxMobsPerFloor="
                                + config.maxMobsPerFloor()
                                + ")");
    }

    /** Returns true if {@code playerId} is currently an active participant in a raid run. */
    public boolean isActiveRaidParticipant(UUID playerId) {
        if (playerId == null || !enabled) {
            return false;
        }
        RaidRunService run = this.runService;
        return run != null && run.isActiveParticipant(playerId);
    }

    int sweepResidualOnEnable() {
        int swept = sweepResidualOnEnable(world, mobService);
        if (decorService != null && world != null && world.raidWorldOrNull() != null) {
            swept += decorService.purgeOwnedEntities(world.raidWorldOrNull());
        }
        return swept;
    }

    static int sweepResidualOnEnable(RaidWorldService worldService, RaidMobService mobService) {
        if (worldService == null || mobService == null) {
            return 0;
        }
        World existingWorld = worldService.raidWorldOrNull();
        if (existingWorld == null) {
            return 0;
        }
        mobService.stopNewDrops();
        return mobService.purgeOwnedEntities(existingWorld, false);
    }

    @EventHandler
    public void onPlayerQuit(PlayerQuitEvent event) {
        UUID uuid = event.getPlayer().getUniqueId();
        if (lobbyService != null) {
            lobbyService.onPlayerQuit(uuid);
        }
        if (runService != null) {
            runService.onPlayerQuit(event.getPlayer());
        }
        if (world != null) {
            world.onPlayerQuit(uuid);
        }
    }

    /**
     * B-243a softdepend QoL SPI registration with {@code Class.forName}/{@code LinkageError}
     * isolation: any previously registered bridge is unregistered first so re-registration
     * (initial enable and {@link PluginEnableEvent} follow-up) always leaves exactly one
     * registration per contract. With {@code enabled: false} an explicit-disabled bridge is
     * registered instead of nothing.
     */
    private void registerQolSpi() {
        unregisterQolSpi();
        try {
            ClassLoader loader = FuguRaidPlugin.class.getClassLoader();
            Class.forName("dev.fugu.api.qol.ProtectedBlockQuerySpi", false, loader);
            Class.forName("dev.fugu.api.qol.PlayerActionGuardSpi", false, loader);
            Class.forName("dev.fugu.api.qol.RespawnContext", false, loader);
        } catch (ClassNotFoundException | LinkageError ex) {
            getLogger().info("FuguCore QoL SPI not available; skipping raid QoL registration");
            return;
        }
        if (getServer().getPluginManager().getPlugin("FuguCore") == null) {
            // Class visibility without a loaded owner is not a trustworthy registration.
            return;
        }
        try {
            qolBridge =
                    new RaidQolQueryBridge(world, runService, !enabled, ++qolRegistrationGeneration);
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
            qolRegistered = true;
        } catch (LinkageError ex) {
            qolBridge = null;
            qolRegistered = false;
            getLogger().info("FuguCore QoL SPI linkage unavailable; skipping raid QoL registration");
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
        }
        try {
            getServer()
                    .getServicesManager()
                    .unregister(dev.fugu.api.qol.PlayerActionGuardSpi.class, qolBridge);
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

    private void registerHubPanel() {
        try {
            ClassLoader loader = FuguRaidPlugin.class.getClassLoader();
            Class.forName("dev.fugu.api.hub.HubPanelProvider", false, loader);
            Class.forName("dev.fugu.api.hub.HubPanelRequest", false, loader);
            Class.forName("dev.fugu.api.hub.HubPanelView", false, loader);
        } catch (ClassNotFoundException | LinkageError ex) {
            getLogger().info("FuguCore HubPanelProvider not available; skipping raid companion panel");
            return;
        }
        if (getServer().getPluginManager().getPlugin("FuguCore") == null) {
            getLogger().info("FuguCore not present; skipping raid companion panel");
            return;
        }
        try {
            hubPanelProvider =
                    new RaidHubPanelProvider(
                            this,
                            world,
                            runService,
                            mobService,
                            lobbyService,
                            statsStore,
                            exchangeService,
                            companionBridge);
            getServer()
                    .getServicesManager()
                    .register(
                            dev.fugu.api.hub.HubPanelProvider.class,
                            hubPanelProvider,
                            this,
                            org.bukkit.plugin.ServicePriority.Normal);
            hubPanelRegistered = true;
        } catch (LinkageError ex) {
            getLogger().info("FuguCore HubPanelProvider linkage unavailable; skipping raid companion panel");
        }
    }

    private void registerMapEventProvider() {
        try {
            Class.forName("dev.fugu.api.map.MapEventProvider", false, FuguRaidPlugin.class.getClassLoader());
        } catch (ClassNotFoundException | LinkageError ex) {
            getLogger().info("FuguCore MapEventProvider not available; skipping raid map events");
            return;
        }
        if (getServer().getPluginManager().getPlugin("FuguCore") == null) {
            getLogger().info("FuguCore not present; skipping raid map events");
            return;
        }
        try {
            mapEventProvider = new RaidMapEventProvider(runService);
            getServer()
                    .getServicesManager()
                    .register(
                            dev.fugu.api.map.MapEventProvider.class,
                            mapEventProvider,
                            this,
                            org.bukkit.plugin.ServicePriority.Normal);
            mapEventRegistered = true;
        } catch (LinkageError ex) {
            getLogger().info("FuguCore MapEventProvider linkage unavailable; skipping raid map events");
        }
    }

    @Override
    public void onDisable() {
        unregisterQolSpi();
        if (hubPanelRegistered && hubPanelProvider != null) {
            try {
                getServer()
                        .getServicesManager()
                        .unregister(dev.fugu.api.hub.HubPanelProvider.class, hubPanelProvider);
            } catch (LinkageError ignored) {
            }
            hubPanelRegistered = false;
            hubPanelProvider = null;
        }
        if (mapEventRegistered && mapEventProvider != null) {
            try {
                getServer()
                        .getServicesManager()
                        .unregister(dev.fugu.api.map.MapEventProvider.class, mapEventProvider);
            } catch (LinkageError ignored) {
            }
            mapEventRegistered = false;
            mapEventProvider = null;
        }
        if (companionBridge != null) {
            companionBridge.shutdown();
            companionBridge = null;
        }
        World raidWorld = world != null ? world.raidWorldOrNull() : null;
        if (runService != null) {
            runService.shutdown();
        }
        if (downedService != null) {
            downedService.shutdown();
        }
        if (gimmickService != null) {
            gimmickService.resetAndClearWorldBlocks();
        }
        if (hudBridge != null) {
            hudBridge.shutdown();
        }
        if (encounterService != null) {
            encounterService.shutdown(raidWorld);
        }
        if (decorService != null) {
            decorService.shutdown(raidWorld);
        }
        if (bossService != null) {
            bossService.shutdown(raidWorld);
        }
        RaidGroundAoE.clearAll();
        RaidBossFx.clearAll();
        if (mobService != null) {
            mobService.shutdown(raidWorld);
        }
        if (liftService != null) {
            liftService.shutdown();
        }
        if (lobbyService != null) {
            lobbyService.clear();
        }
        if (tacticalListener != null) {
            tacticalListener.clearCooldowns();
        }
        if (world != null) {
            world.shutdown();
        }
        if (statsStore != null) {
            statsStore.save();
        }
    }
}
