package dev.fugu.combat;

import dev.fugu.api.combat.BossPrepService;
import dev.fugu.api.combat.CombatOnboardingQuerySpi;
import dev.fugu.api.combat.LifeRuneXpSpi;
import dev.fugu.api.trader.TraderEquipmentProvider;
import dev.fugu.api.trader.TrainingDummyLedgerService;
import dev.fugu.combat.core.CombatMode;
import dev.fugu.combat.core.CombatPlayer;
import dev.fugu.combat.onboarding.CombatOnboardingQueryProvider;
import dev.fugu.combat.prep.BossPrepListener;
import dev.fugu.combat.prep.BossPrepServiceImpl;
import dev.fugu.combat.prep.HuntBossPrepBridgeListener;
import dev.fugu.combat.tab.CombatTabServiceRegistrar;
import dev.fugu.combat.tab.CombatTabSource;
import java.util.List;
import java.util.UUID;
import org.bukkit.Bukkit;
import org.bukkit.command.PluginCommand;
import org.bukkit.entity.Player;
import org.bukkit.plugin.ServicePriority;
import org.bukkit.plugin.java.JavaPlugin;
import dev.fugu.api.qol.PlayerActionGuardSpi;
import dev.fugu.api.qol.ProtectedBlockQuerySpi;

/** FuguCombat: job-linked Hunter skills, virtual storage, modes, training dummies, and Companion HUD bridge. */
public final class FuguCombatPlugin extends JavaPlugin {
    private boolean enabled;
    private CombatConfig config;
    private PlayerCombatStore store;
    private SkillItemFactory itemFactory;
    private CombatStatsService stats;
    private CooldownService cooldowns;
    private SoulService souls;
    private PassiveService passives;
    private SkillService skills;
    private CombatDamageListener damage;
    private CombatModeService modeService;
    private TrainingDummyService dummyService;
    private TrainingDummyPlacementStore placementStore;
    private CombatEquipmentProvider equipmentProvider;
    private CombatOnboardingQueryProvider onboardingQueryProvider;
    private CombatHud hud;
    private CrazyEliteService crazy;
    private CombatParticipationService participation;
    private CombatCompanionBridge companionBridge;
    private RpgTreeBridge rpgBridge;
    private CombatTreeService treeService;
    private ElementalReactionService elementalReactions;
    private ComboMacroService macroService;
    private CombatStudioService studioService;
    private CombatMotionBroadcaster motionBroadcaster;
    private NecroMinionManager minionManager;
    private RuneTreeBridge runeTreeBridge;
    private LifeRuneListener lifeRuneListener;
    private CombatTargetTracker targetTracker;
    private CombatQolQueryBridge qolBridge;
    private BossPrepServiceImpl bossPrepService;
    private BossPrepListener bossPrepListener;
    private CombatTabSource tabSource;

    @Override
    public void onEnable() {
        saveDefaultConfig();
        config = new CombatConfig(this);
        enabled = config.enabled();
        if (!enabled) {
            // B-243a: register an explicitly-disabled bridge so callers can distinguish a
            // deliberate config-off from a missing/broken registration.
            registerQolBridges(CombatQolQueryBridge.explicitlyDisabled());
            getLogger().info("FuguCombat disabled by config.");
            return;
        }
        store = new PlayerCombatStore(this);
        store.load();
        itemFactory = new SkillItemFactory(this);
        stats = new CombatStatsService(store, itemFactory);
        cooldowns = new CooldownService(config);
        souls = new SoulService(config, store, stats);
        passives = new PassiveService(this, store, stats);
        elementalReactions = new ElementalReactionService();
        skills =
                new SkillService(
                        this, config, store, itemFactory, stats, cooldowns, souls, passives);
        damage = new CombatDamageListener(config, store, stats, passives, skills);
        modeService = new CombatModeService(store, stats, souls, damage, skills);
        motionBroadcaster = new CombatMotionBroadcaster(this);
        targetTracker = new CombatTargetTracker();
        targetTracker.setSkillService(skills);
        targetTracker.setElementalReactions(elementalReactions);
        skills.setModeService(modeService);
        skills.setElementalReactions(elementalReactions);
        skills.setMotionBroadcaster(motionBroadcaster);
        skills.setTargetTracker(targetTracker);
        minionManager = new NecroMinionManager(this, store, stats, skills);
        skills.setMinionManager(minionManager);
        modeService.setMinionManager(minionManager);
        damage.setMinionManager(minionManager);
        damage.setModeService(modeService);
        damage.setElementalReactions(elementalReactions);
        damage.setMotionBroadcaster(motionBroadcaster);
        damage.setTargetTracker(targetTracker);
        bossPrepService = new BossPrepServiceImpl();
        bossPrepListener = new BossPrepListener(bossPrepService, skills);
        damage.setBossPrepService(bossPrepService);
        modeService.setMotionBroadcaster(motionBroadcaster);

        dummyService = new TrainingDummyService(this);
        placementStore =
                new TrainingDummyPlacementStore(
                        getDataFolder().toPath().resolve("training-dummies.db"));
        dummyService.setPlacementStore(placementStore);
        equipmentProvider = new CombatEquipmentProvider(this, config, dummyService, placementStore);
        Bukkit.getServicesManager()
                .register(TraderEquipmentProvider.class, equipmentProvider, this, ServicePriority.Normal);
        Bukkit.getServicesManager()
                .register(TrainingDummyLedgerService.class, placementStore, this, ServicePriority.Normal);
        onboardingQueryProvider = new CombatOnboardingQueryProvider(store, modeService);
        Bukkit.getServicesManager()
                .register(
                        CombatOnboardingQuerySpi.class,
                        onboardingQueryProvider,
                        this,
                        ServicePriority.Normal);
        skills.setDummyService(dummyService);
        hud = new CombatHud(this, store, souls, cooldowns);
        crazy = new CrazyEliteService(this, config);
        CombatRewards rewards = new CombatRewards(this, getLogger(), config);
        MailboxRewards mailbox = new MailboxRewards(this, config);
        participation =
                new CombatParticipationService(
                        this, config, store, rewards);
        participation.setMailbox(mailbox);
        participation.setItemFactory(itemFactory);
        ClassService classService = new ClassService(store, itemFactory, passives);
        classService.setSoulService(souls);
        tabSource = new CombatTabSource(store::jobOf, config.tabClassVisible());
        CombatTabServiceRegistrar.register(this, tabSource);
        CombatGui gui =
                new CombatGui(
                        store,
                        itemFactory,
                        stats,
                        classService,
                        passives,
                        cooldowns,
                        crazy,
                        souls,
                        modeService,
                        dummyService,
                        config);
        gui.setEquipmentProvider(equipmentProvider);
        SkillForgeService forgeService =
                new SkillForgeService(this, store, itemFactory, stats, passives);
        SkillForgeGui forgeGui = new SkillForgeGui(forgeService, itemFactory, store, stats);
        companionBridge =
                new CombatCompanionBridge(
                        this,
                        config,
                        store,
                        stats,
                        souls,
                        cooldowns,
                        damage,
                        passives,
                        modeService,
                        skills,
                        dummyService,
                        gui,
                        forgeGui);
        modeService.setBridge(companionBridge);
        dummyService.setBridge(companionBridge);
        companionBridge.setEquipmentProvider(equipmentProvider);
        companionBridge.setTargetTracker(targetTracker);

        CombatCommand command =
                new CombatCommand(
                        gui,
                        skills,
                        crazy,
                        classService,
                        itemFactory,
                        cooldowns,
                        souls,
                        forgeGui,
                        forgeService,
                        stats,
                        passives,
                        modeService,
                        dummyService,
                        store);

        macroService =
                new ComboMacroService(
                        this,
                        new ComboMacroService.MacroContext() {
                            @Override
                            public List<Integer> getSequence(UUID playerId) {
                                return store.getOrCreate(playerId).effectiveMacro();
                            }

                            @Override
                            public void setSequence(UUID playerId, List<Integer> sequence) {
                                CombatPlayer data = store.getOrCreate(playerId);
                                data.macro(sequence);
                                store.save(data);
                            }

                            @Override
                            public boolean isCombatMode(Player player) {
                                return modeService.mode(player) == CombatMode.COMBAT;
                            }

                            @Override
                            public boolean castSlot(Player player, int slot) {
                                return skills.castFromSlot(player, slot, false);
                            }
                        });
        gui.setMacroService(macroService);
        modeService.setMacroService(macroService);
        companionBridge.setMacroService(macroService);
        command.setMacroService(macroService);

        rpgBridge = new RpgTreeBridge();
        boolean rpgConnected =
                rpgBridge.connect(player -> modeService.mode(player) == CombatMode.COMBAT);
        treeService = new CombatTreeService(store, passives, rpgBridge);
        treeService.setSoulService(souls);
        treeService.setSkillService(skills);
        treeService.setMinionManager(minionManager);
        souls.setTreeService(treeService);
        passives.setTreeService(treeService);
        passives.setModeService(modeService);
        modeService.setTreeService(treeService);
        modeService.setPassives(passives);
        damage.setTreeService(treeService);
        damage.setSoulService(souls);
        skills.setTreeService(treeService);
        minionManager.setTreeService(treeService);
        participation.setTreeService(treeService);
        companionBridge.setTreeService(treeService);
        command.setTreeService(treeService);
        Bukkit.getServicesManager()
                .register(
                        LifeRuneXpSpi.class,
                        new LifeRuneXpProvider(treeService),
                        this,
                        ServicePriority.Normal);
        studioService = new CombatStudioService(this, modeService, souls, dummyService);
        command.setStudioService(studioService);
        gui.setTreeService(treeService);
        CombatTreeGui treeGui = new CombatTreeGui(store, treeService, modeService);
        gui.setTreeGui(treeGui);
        runeTreeBridge = new RuneTreeBridge(this, store, treeService, modeService, companionBridge);
        lifeRuneListener = new LifeRuneListener(this, store, treeService, modeService);
        command.setRuneTreeBridge(runeTreeBridge);
        command.setCompanionBridge(companionBridge);
        command.setEquipmentProvider(equipmentProvider);
        gui.setRuneTreeBridge(runeTreeBridge);
        companionBridge.setRuneTreeBridge(runeTreeBridge);
        classService.setOnJobChanged(p -> {
            skills.clear(p.getUniqueId());
            runeTreeBridge.pushSummarySilent(p);
            companionBridge.pushImmediate(p, "");
            companionBridge.pushNearbyPeersImmediate(p);
        });

        SoulListener soulListener =
                new SoulListener(config, store, souls, passives, cooldowns, damage);
        soulListener.setMailbox(mailbox);
        soulListener.setModeService(modeService);
        soulListener.setTreeService(treeService);
        soulListener.setMacroService(macroService);
        soulListener.setSkills(skills);

        getServer().getPluginManager().registerEvents(damage, this);
        getServer().getPluginManager().registerEvents(minionManager, this);
        getServer().getPluginManager().registerEvents(soulListener, this);
        getServer()
                .getPluginManager()
                .registerEvents(new CombatTreeListener(this, passives, treeService), this);
        getServer().getPluginManager().registerEvents(treeGui, this);
        getServer().getPluginManager().registerEvents(new SkillItemListener(skills, itemFactory), this);
        getServer().getPluginManager().registerEvents(crazy, this);
        getServer().getPluginManager().registerEvents(participation, this);
        if (rpgConnected) {
            try {
                getServer().getPluginManager().registerEvents(new HuntBossBridgeListener(participation), this);
                getServer()
                        .getPluginManager()
                        .registerEvents(new HuntBossPrepBridgeListener(bossPrepService), this);
            } catch (LinkageError | RuntimeException ignored) {
                // FuguRpg hunt event absent or incompatible; remain gracefully isolated.
            }
        }
        getServer().getPluginManager().registerEvents(dummyService, this);
        getServer().getPluginManager().registerEvents(new CombatGuiListener(gui, forgeGui), this);
        getServer().getPluginManager().registerEvents(companionBridge, this);
        getServer().getPluginManager().registerEvents(targetTracker, this);
        getServer().getPluginManager().registerEvents(motionBroadcaster, this);
        getServer().getPluginManager().registerEvents(runeTreeBridge, this);
        getServer().getPluginManager().registerEvents(lifeRuneListener, this);
        getServer().getPluginManager().registerEvents(studioService, this);
        getServer().getPluginManager().registerEvents(bossPrepListener, this);

        RaidCombatRewardService raidRewardService =
                new RaidCombatRewardServiceImpl(config, store, treeService, mailbox, itemFactory);
        Bukkit.getServicesManager()
                .register(
                        RaidCombatRewardService.class,
                        raidRewardService,
                        this,
                        ServicePriority.Normal);
        Bukkit.getServicesManager()
                .register(
                        BossPrepService.class,
                        bossPrepService,
                        this,
                        ServicePriority.Normal);

        getServer()
                .getOnlinePlayers()
                .forEach(
                        p -> {
                            treeService.syncAndMigrate(p);
                            passives.apply(p);
                        });

        register("combat", command);
        register("class", command);
        register("loadout", command);
        register("passives", command);
        register("elite", command);
        register("fuguskill", command);
        register("skillforge", command);

        skills.start();
        souls.start(this);
        minionManager.start();
        participation.start();
        dummyService.start();
        hud.start();
        companionBridge.start();
        runeTreeBridge.start();
        lifeRuneListener.start();
        studioService.start();
        motionBroadcaster.start();
        registerQolBridges(
                new CombatQolQueryBridge(store, skills, minionManager, damage, modeService, dummyService));
        getServer().getScheduler().runTaskTimer(this, store::flush, 400L, 400L);
        getServer().getScheduler().runTaskTimer(this, elementalReactions::cleanup, 1200L, 1200L);
        getServer()
                .getScheduler()
                .runTaskTimer(this, bossPrepService::pruneStaleBossContributors, 6000L, 6000L);
        getLogger()
                .info(
                        "FuguCombat enabled (Combat Reborn P4, souls="
                                + config.soulBaseCap()
                                + ", rpgBridge="
                                + rpgConnected
                                + "; "
                                + crazy.describe()
                                + ")");
    }

    @Override
    public void onDisable() {
        // B-243a: explicit QoL bridge removal must happen before the disabled early return.
        unregisterQolBridges();
        if (!enabled) {
            return;
        }
        if (onboardingQueryProvider != null) {
            onboardingQueryProvider.invalidate();
            onboardingQueryProvider = null;
        }
        Bukkit.getServicesManager().unregisterAll(this);
        if (passives != null) {
            getServer().getOnlinePlayers().forEach(passives::clear);
        }
        if (rpgBridge != null) {
            rpgBridge.disconnect();
        }
        if (motionBroadcaster != null) {
            motionBroadcaster.stop();
        }
        if (studioService != null) {
            studioService.stop();
        }
        if (companionBridge != null) {
            companionBridge.stop();
        }
        if (runeTreeBridge != null) {
            runeTreeBridge.stop();
        }
        if (lifeRuneListener != null) {
            lifeRuneListener.stop();
        }
        if (souls != null) {
            souls.stop();
        }
        if (skills != null) {
            skills.stop();
        }
        if (minionManager != null) {
            minionManager.stop();
        }
        if (participation != null) {
            participation.stop();
        }
        if (dummyService != null) {
            dummyService.stop();
        }
        if (placementStore != null) {
            placementStore.close();
            placementStore = null;
        }
        if (macroService != null) {
            macroService.stopAll();
        }
        if (targetTracker != null) {
            targetTracker.clearAll();
        }
        if (elementalReactions != null) {
            elementalReactions.clear();
        }
        if (bossPrepService != null) {
            bossPrepService.clearAll();
        }
        if (hud != null) {
            hud.stop();
        }
        CombatTabServiceRegistrar.unregister(this, tabSource);
        tabSource = null;
        if (store != null) {
            store.saveAll();
        }
    }

    private void registerQolBridges(CombatQolQueryBridge bridge) {
        unregisterQolBridges();
        qolBridge = bridge;
        qolBridge.markRegistered();
        Bukkit.getServicesManager()
                .register(ProtectedBlockQuerySpi.class, qolBridge, this, ServicePriority.Normal);
        Bukkit.getServicesManager()
                .register(PlayerActionGuardSpi.class, qolBridge, this, ServicePriority.Normal);
    }

    private void unregisterQolBridges() {
        if (qolBridge == null) {
            return;
        }
        try {
            Bukkit.getServicesManager().unregister(ProtectedBlockQuerySpi.class, qolBridge);
            Bukkit.getServicesManager().unregister(PlayerActionGuardSpi.class, qolBridge);
        } catch (RuntimeException ignored) {
            // Services may already be gone during shutdown.
        } finally {
            qolBridge = null;
        }
    }

    private void register(String name, CombatCommand command) {
        PluginCommand pluginCommand = getCommand(name);
        if (pluginCommand == null) {
            getLogger().warning("command missing: " + name);
            return;
        }
        pluginCommand.setExecutor(command);
        pluginCommand.setTabCompleter(command);
    }
}
