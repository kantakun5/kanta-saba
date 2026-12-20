package dev.fugu.raid;

import dev.fugu.api.combat.BossStanceSignals;
import java.util.UUID;
import org.bukkit.World;
import org.bukkit.command.PluginCommand;
import org.bukkit.event.EventHandler;
import org.bukkit.event.Listener;
import org.bukkit.event.player.PlayerJoinEvent;
import org.bukkit.event.player.PlayerQuitEvent;
import org.bukkit.event.server.PluginEnableEvent;
import org.bukkit.plugin.java.JavaPlugin;

/** B-149: Fugu Raid Reborn (modular multi-floor extraction raid). */
public final class FuguRaidPlugin extends JavaPlugin implements Listener {
    private boolean enabled;
    /** B-271 §8.1: true only when both ledgers loaded completely and are not degraded at enable. */
    private volatile boolean publicationReady;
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
    private RaidResidueService residueService;
    private RaidLobbyService lobbyService;
    private RaidLobbyGui lobbyGui;
    private RaidStatsGui statsGui;
    private RaidTacticalListener tacticalListener;
    private RaidCompanionBridge companionBridge;
    private RaidHubPanelProvider hubPanelProvider;
    private BossStanceSignals.Listener bossStanceListener;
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
        // B-271 §8.1 (all-lane publication gate): load both ledgers and apply retained holds
        // BEFORE any ledger-dependent surface is published. The stats load and the billing
        // journal load (inside the billing constructor) happen here; the billing retry
        // scheduler stays deferred until isPublicationReady() passes below.
        statsStore = new RaidStatsStore(getDataFolder().toPath().resolve("raid-stats.yml"), getLogger());
        statsStore.load();
        entryBillingService = new RaidEntryBillingService(this, config, statsStore, false);
        publicationReady = publicationGateOpen(entryBillingService);
        liftService = new RaidLiftService(config.worldName(), config.elevatorCooldownMillis());
        mobService = new RaidMobService(this, config);
        bossService = new RaidBossService(this, config);
        // B-275 §3.3-8: ジャスト回避／カウンターをレイド体勢ゲージへ橋渡しする。
        bossStanceListener =
                new BossStanceSignals.Listener() {
                    @Override
                    public void onJustDodge(UUID playerId, UUID sourceEntityId) {
                        RaidBossService service = bossService;
                        if (service != null) {
                            service.onBossStanceJustDodge(playerId, sourceEntityId);
                        }
                    }

                    @Override
                    public void onCounter(UUID playerId, UUID sourceEntityId) {
                        RaidBossService service = bossService;
                        if (service != null) {
                            service.onBossStanceCounter(playerId, sourceEntityId);
                        }
                    }
                };
        BossStanceSignals.register(bossStanceListener);
        world = new RaidWorldService(this, config, liftService, mobService);
        world.bindBossService(bossService);
        // B-230 §3.3: write-ahead mail WAL (intent persisted before any gateway send).
        RaidMailboxFallback mailboxFallback =
                new RaidMailboxFallback(
                        this,
                        new RaidMailboxFallback.FileMailWal(
                                getDataFolder().toPath().resolve("raid-mail-wal.yml"), getLogger()));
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
        // B-271 §8.1: hudBridge.registerChannel() is deferred to the publication phase below,
        // after the stats/billing publication gate passes.
        runService.bindHudBridge(hudBridge);
        combatSoftDep = new RaidCombatSoftDep(this);
        runService.bindStatsStore(statsStore);
        runService.bindEntryBillingService(entryBillingService);
        runService.bindCombatSoftDep(combatSoftDep);
        RaidResidueStore residueStore =
                new RaidResidueStore(
                        getDataFolder().toPath().resolve("raid-residue.yml"), getLogger());
        residueStore.load();
        residueService = new RaidResidueService(this, residueStore, mailboxFallback);
        runService.bindResidueService(residueService);
        bossService.bindBossDefeatRewardHook(runService::onBossDefeated);
        exchangeService = new RaidArtifactExchangeService(this, config, world, runService, mailboxFallback);
        // B-271 §8.1: recoverPendingOnEnable() is a ledger-dependent replay effect; it is
        // deferred to the publication phase below (after the gate passes).
        statsGui = new RaidStatsGui(statsStore);
        lobbyService = new RaidLobbyService();
        // B-230 G7-M40-05: /raid join validates live lobby party membership.
        runService.bindPartyProvider(lobbyService::partyOf);
        lobbyGui = new RaidLobbyGui(lobbyService, runService);
        lobbyGui.bindWave4Services(statsStore, exchangeService);
        lobbyService.bindGuiRefreshHook(lobbyGui::refreshIfViewing);
        RaidLobbyGuiListener lobbyGuiListener = new RaidLobbyGuiListener(lobbyService, lobbyGui, runService);
        lobbyGuiListener.bindWave4Services(statsGui, exchangeService);

        tacticalListener = new RaidTacticalListener(world, runService, gimmickService, downedService);
        tacticalListener.bindCombatServices(mobService, bossService, encounterService);
        mobService.bindSmokeStealthPredicate(tacticalListener::isSmokeStealthed);
        bossService.bindSmokeStealthPredicate(tacticalListener::isSmokeStealthed);
        encounterService.bindSmokeStealthPredicate(tacticalListener::isSmokeStealthed);
        runService.bindTacticalCooldownClearHook(tacticalListener::clearCooldowns);
        runService.bindTacticalPlayerClearHook(tacticalListener::clearPlayerStealth);

        // Ledger-independent world protection stays published even while the publication
        // gate is closed, so degraded ledgers never leave the raid world unguarded.
        // B-230 G7-M40-01: guard extracted artifacts/keys/tacticals/tomes on the ground world.
        getServer()
                .getPluginManager()
                .registerEvents(new RaidExtractedItemGuardListener(config.worldName()), this);
        getServer().getPluginManager().registerEvents(new RaidProtectionListener(config.worldName()), this);
        getServer().getPluginManager().registerEvents(new RaidBuildGuardListener(world), this);
        // B-271 gate-closed rescue: the session guard's join handler only delegates to
        // RaidRunService.onPlayerJoin, whose rescue work (pending-residue redelivery, raid-item
        // stripping, pending-recovery reconciliation to a safe location) touches neither the
        // stats ledger nor billing and starts no charge/entry/success notification. It is
        // therefore registered in both gate states; every other guard handler is protective.
        if (shouldRegisterSessionGuardListener(publicationReady)) {
            getServer()
                    .getPluginManager()
                    .registerEvents(new RaidSessionGuardListener(config, world, runService), this);
        }

        if (!publicationReady) {
            getLogger()
                    .log(
                            java.util.logging.Level.SEVERE,
                            "FuguRaid publication held (fixed reason: PUBLICATION_NOT_READY): stats/billing"
                                    + " ledgers incomplete or degraded; dependent listeners, periodic tasks,"
                                    + " channels, commands and hub surfaces were not registered. Safe"
                                    + " read-only diagnostics, world protection and ledger-independent"
                                    + " login rescue (session guard) remain active.");
            sweepResidualEntitiesOnEnable();
            return;
        }

        // Publication phase (B-271 §8.1/§8.7-2 P1-1): both ledgers loaded completely and not
        // degraded, so retained-obligation effects and dependent surfaces may now start.
        // Billing construction above was read-only (no sweep/dispatch/scheduler); the first
        // deferred-refund sweep and the periodic retry scheduler begin only here, after the
        // gate passed. Companion channels, the raid command, and hub/map providers follow.
        hudBridge.registerChannel();
        entryBillingService.startRetryScheduler();
        // B-230 G7-M40-02: replay/reconcile retained exchange journal entries on enable.
        int recoveredExchanges = exchangeService.recoverPendingOnEnable();
        if (recoveredExchanges > 0) {
            getLogger().info("FuguRaid recovered " + recoveredExchanges + " pending artifact exchange(s).");
        }

        liftService.startTickTask(this);
        getServer().getPluginManager().registerEvents(liftService, this);
        getServer().getPluginManager().registerEvents(mobService, this);
        getServer().getPluginManager().registerEvents(bossService, this);
        getServer().getPluginManager().registerEvents(gimmickService, this);
        getServer().getPluginManager().registerEvents(decorService, this);
        getServer().getPluginManager().registerEvents(encounterService, this);
        getServer().getPluginManager().registerEvents(downedService, this);
        // RaidSessionGuardListener is already registered above (both gate states, rescue-safe).
        getServer()
                .getPluginManager()
                .registerEvents(new RaidDeathListener(world, runService, downedService), this);
        getServer().getPluginManager().registerEvents(lobbyGuiListener, this);
        getServer()
                .getPluginManager()
                .registerEvents(new RaidTomeListener(world, combatSoftDep), this);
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
        sweepResidualEntitiesOnEnable();
        getLogger()
                .info(
                        "FuguRaid enabled (B-149 Wave 1, world="
                                + config.worldName()
                                + ", grid="
                                + config.layoutWidth()
                                + "x"
                                + config.layoutDepth()
                                + ", floorsByTier="
                                + RaidTier.TIER_1.floors()
                                + "-"
                                + RaidTier.TIER_4.floors()
                                + ", floorSepX="
                                + config.floorSeparationX()
                                + ", sizeRange="
                                + config.minRoomSize()
                                + "-"
                                + config.maxRoomSize()
                                + ", interiorHeightRange="
                                + RaidRoomHeight.MIN_INTERIOR_HEIGHT
                                + "-"
                                + RaidRoomHeight.MAX_INTERIOR_HEIGHT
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

    /**
     * B-271 §8.1 publication gate over both ledgers: true only when the billing journal and
     * the stats ledger both loaded completely and are not degraded (see {@link
     * RaidEntryBillingService#isPublicationReady()}).
     */
    static boolean publicationGateOpen(RaidEntryBillingService billing) {
        return billing != null && billing.isPublicationReady();
    }

    /**
     * B-271 gate-closed rescue: the session guard is ledger-independent (protective handlers
     * plus the {@code RaidRunService.onPlayerJoin} rescue delegation), so it is registered in
     * both gate states. Ledger-dependent surfaces (billing sweep, exchange reconciliation,
     * commands, channels, entry) stay gated by {@link #shouldRegisterLedgerDependentSurfaces}.
     */
    static boolean shouldRegisterSessionGuardListener(boolean publicationReady) {
        return true;
    }

    /** Ledger-dependent surfaces are published only after the publication gate passes. */
    static boolean shouldRegisterLedgerDependentSurfaces(boolean publicationReady) {
        return publicationReady;
    }

    /** Startup residual-entity sweep (ledger-independent cleanup; runs in both gate states). */
    private void sweepResidualEntitiesOnEnable() {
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
    public void onPlayerJoin(PlayerJoinEvent event) {
        // B-271 §8.1: retained-exchange reconciliation is a ledger-dependent effect. This
        // listener is only registered after the publication gate passed at enable, and this
        // guard keeps the effect off even if registration ever changes.
        if (!publicationReady) {
            return;
        }
        // B-230 G7-M40-02: reconcile this player's retained exchange journal entries.
        if (exchangeService != null && event.getPlayer() != null) {
            try {
                exchangeService.reconcilePendingForPlayer(event.getPlayer());
            } catch (RuntimeException ex) {
                getLogger()
                        .log(
                                java.util.logging.Level.WARNING,
                                "Raid exchange reconcile on join failed for "
                                        + event.getPlayer().getUniqueId(),
                                ex);
            }
        }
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
        // B-230 patrol P2-3: stop the billing retry background thread and retain the exchange
        // journal BEFORE run settlement, so no background retry fires during disable.
        // Refund obligations recorded afterwards stay journaled for the next enable.
        if (entryBillingService != null) {
            entryBillingService.shutdown();
        }
        if (exchangeService != null) {
            exchangeService.flushJournalOnDisable();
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
        if (bossStanceListener != null) {
            BossStanceSignals.unregister(bossStanceListener);
            bossStanceListener = null;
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
        if (residueService != null) {
            residueService.flush();
        }
    }
}
