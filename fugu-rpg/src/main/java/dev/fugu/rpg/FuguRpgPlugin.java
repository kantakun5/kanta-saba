package dev.fugu.rpg;

import dev.fugu.rpg.catchup.CatchUpActivity;
import dev.fugu.rpg.catchup.CatchUpBonus;
import dev.fugu.rpg.catchup.CatchUpLedger;
import dev.fugu.rpg.catchup.CatchUpListener;
import dev.fugu.rpg.catchup.CatchUpSettings;
import dev.fugu.rpg.catchup.ServerDayCatchUp;
import dev.fugu.rpg.hunt.AshvaldCompanionBridge;
import dev.fugu.rpg.hunt.HuntCommand;
import dev.fugu.rpg.hunt.HuntGuardListener;
import dev.fugu.rpg.hunt.HuntGui;
import dev.fugu.rpg.hunt.HuntListener;
import dev.fugu.rpg.hunt.HuntLobbyCompanionBridge;
import dev.fugu.rpg.hunt.HuntModelPack;
import dev.fugu.rpg.hunt.HuntService;
import dev.fugu.rpg.jobskill.EncounterGate;
import dev.fugu.rpg.jobskill.JobSkillAuraListener;
import dev.fugu.rpg.jobskill.JobSkillBindStore;
import dev.fugu.rpg.jobskill.JobSkillCommand;
import dev.fugu.rpg.jobskill.JobSkillCooldownStore;
import dev.fugu.rpg.jobskill.JobSkillEffects;
import dev.fugu.rpg.jobskill.JobSkillGui;
import dev.fugu.rpg.jobskill.JobSkillHitListener;
import dev.fugu.rpg.jobskill.JobSkillModes;
import dev.fugu.rpg.jobskill.JobSkillPlaceListener;
import dev.fugu.rpg.jobskill.JobSkillService;
import dev.fugu.rpg.jobskill.JobSkillVeinListener;
import dev.fugu.rpg.jobskill.JobSkillWeakPointListener;
import dev.fugu.rpg.jobskill.JobsMembership;
import java.util.function.Predicate;
import org.bukkit.entity.Player;
import org.bukkit.plugin.java.JavaPlugin;

public final class FuguRpgPlugin extends JavaPlugin {
    private LifetimeXpStore xpStore;
    private SkillPointService skillPoints;
    private AttackTreeService attackTree;
    private AttackReachService attackReach;
    private AttackDirectionalReach directionalReach;
    private JobSkillService jobSkills;
    private JobSkillCooldownStore jobSkillCd;
    private JobSkillModes jobSkillModes;
    private HuntService hunt;
    private HuntModelPack huntPack;
    private HuntLobbyCompanionBridge huntLobbyBridge;
    private CatchUpBonus catchUp;
    private RpgQolQueryBridge qolBridge;
    private Runnable hubPanelCleanup;
    private volatile boolean attackDelegatedToCombat;
    private volatile Predicate<Player> combatModeChecker = p -> false;

    @Override
    public void onEnable() {
        saveDefaultConfig();
        getDataFolder().mkdirs();
        xpStore = new LifetimeXpStore(getDataFolder().toPath().resolve("lifetime-xp.yml"), getLogger());
        xpStore.load();
        skillPoints = new SkillPointService(xpStore);
        attackTree = new AttackTreeService(getDataFolder().toPath().resolve("attack-tree.yml"), getLogger());
        attackTree.load();
        attackReach = new AttackReachService(this, attackTree);
        directionalReach = new AttackDirectionalReach(this, attackTree);
        CatchUpSettings catchUpSettings = CatchUpSettings.from(getConfig());
        CatchUpLedger catchUpLedger =
                new CatchUpLedger(getDataFolder().toPath().resolve("catch-up.yml"), getLogger());
        catchUpLedger.load();
        catchUp =
                new CatchUpBonus(
                        catchUpSettings,
                        ServerDayCatchUp::currentDay,
                        xpStore,
                        catchUpLedger,
                        new CatchUpActivity(catchUpSettings.afkSeconds()),
                        System::currentTimeMillis);
        long catchUpNow = System.currentTimeMillis();
        getServer()
                .getOnlinePlayers()
                .forEach(player -> catchUp.markActive(player.getUniqueId(), catchUpNow));
        getServer().getPluginManager().registerEvents(new CatchUpListener(catchUp), this);
        getServer().getPluginManager().registerEvents(new LifetimeXpListener(xpStore, skillPoints), this);
        getServer().getPluginManager().registerEvents(new AttackEffectListener(attackTree, this::isAttackDelegatedToCombat), this);
        getServer().getPluginManager().registerEvents(new AttackReachListener(this, attackReach, this::isAttackDelegatedToCombat), this);
        getServer()
                .getPluginManager()
                .registerEvents(new AttackDirectionalReachListener(directionalReach, this::isAttackDelegatedToCombat), this);
        RunesGui runesGui =
                new RunesGui(
                        this,
                        xpStore,
                        skillPoints,
                        attackTree,
                        attackReach,
                        directionalReach,
                        this::isAttackDelegatedToCombat);
        if (getCommand("progress") != null) {
            getCommand("progress").setExecutor(new ProgressCommand(xpStore, skillPoints, attackTree, catchUp));
        }
        if (getCommand("runes") != null) {
            getCommand("runes")
                    .setExecutor(
                            new RunesCommand(
                                    skillPoints, attackTree, attackReach, directionalReach, runesGui, this::isAttackDelegatedToCombat));
        }
        EncounterGate encounter = new EncounterGate();
        JobsMembership jobs = new JobsMembership();
        jobSkillCd = new JobSkillCooldownStore(getDataFolder(), getLogger());
        JobSkillBindStore binds = new JobSkillBindStore(getDataFolder(), getLogger());
        jobSkillModes = new JobSkillModes(this);
        jobSkillModes.startTicker();
        JobSkillHitListener hits = new JobSkillHitListener();
        JobSkillWeakPointListener weakPoints = new JobSkillWeakPointListener();
        jobSkills =
                new JobSkillService(
                        encounter,
                        jobs,
                        jobSkillCd,
                        new JobSkillEffects(this, jobSkillModes, hits, weakPoints),
                        binds);
        jobSkills.setCombatModeChecker(combatModeChecker);
        jobSkills.setCombatDelegated(this::isAttackDelegatedToCombat);
        hunt = new HuntService(this, encounter, jobSkillModes);
        getServer().getMessenger().registerOutgoingPluginChannel(this, AshvaldCompanionBridge.CHANNEL);
        huntPack = new HuntModelPack(this);
        huntPack.start();
        jobSkills.setHuntHook((player, skill) -> hunt.onSkill(player, skill));
        getServer().getPluginManager().registerEvents(new HuntListener(hunt), this);
        getServer().getPluginManager().registerEvents(new HuntGuardListener(hunt), this);
        hunt.ensureTicker();
        getServer().getScheduler().runTask(this, hunt::ensureStage);
        getServer().getPluginManager().registerEvents(new JobSkillVeinListener(jobSkillModes, encounter), this);
        getServer().getPluginManager().registerEvents(new JobSkillPlaceListener(jobSkillModes, encounter), this);
        getServer().getPluginManager().registerEvents(hits, this);
        getServer().getPluginManager().registerEvents(weakPoints, this);
        getServer()
                .getPluginManager()
                .registerEvents(new JobSkillAuraListener(this, jobSkillModes, encounter), this);
        JobSkillGui jobSkillGui = new JobSkillGui(this, jobSkills);
        HuntGui huntGui = new HuntGui(this, hunt);
        huntLobbyBridge = new HuntLobbyCompanionBridge(this, hunt);
        getServer()
                .getMessenger()
                .registerOutgoingPluginChannel(this, HuntLobbyCompanionBridge.CHANNEL_S2C);
        getServer()
                .getMessenger()
                .registerIncomingPluginChannel(
                        this, HuntLobbyCompanionBridge.CHANNEL_C2S, huntLobbyBridge);
        huntGui.setCompanionBridge(huntLobbyBridge);
        hubPanelCleanup = registerHubPanel(runesGui);
        getServer().getPluginManager().registerEvents(new RpgMenusListener(runesGui, jobSkillGui, huntGui), this);
        JobSkillCommand jobCmd = new JobSkillCommand(jobSkills, jobSkillGui);
        if (getCommand("jobskill") != null) {
            getCommand("jobskill").setExecutor(jobCmd);
            getCommand("jobskill").setTabCompleter(jobCmd);
        }
        if (getCommand("js1") != null) {
            getCommand("js1").setExecutor(jobCmd);
        }
        if (getCommand("js2") != null) {
            getCommand("js2").setExecutor(jobCmd);
        }
        if (getCommand("hunt") != null) {
            HuntCommand huntCmd = new HuntCommand(hunt, huntGui);
            getCommand("hunt").setExecutor(huntCmd);
            getCommand("hunt").setTabCompleter(huntCmd);
        }
        getServer()
                .getOnlinePlayers()
                .forEach(attackReach::apply);
        getLogger()
                .info(
                        "FuguRpg enabled (ATK + job skills daily-work + hunt minPlayers="
                                + hunt.minPlayers()
                                + "; Jobs="
                                + jobs.jobsPresent()
                                + ")");
        getLogger()
                .info(
                        "catch-up "
                                + (catchUpSettings.enabled() ? "on" : "off")
                                + " max="
                                + catchUpSettings.maxBonusPercent()
                                + "% perDay="
                                + catchUpSettings.xpPerServerDay()
                                + " grace="
                                + catchUpSettings.graceDays()
                                + " mobCut="
                                + (catchUpSettings.mobDamageReduction() ? "on" : "off"));
        registerMapEventProvider();
        registerQolBridges();
    }

    @Override
    public void onDisable() {
        unregisterQolBridges();
        if (hubPanelCleanup != null) {
            try {
                hubPanelCleanup.run();
            } catch (LinkageError ignored) {
                // FuguCore hub panel API unavailable.
            }
            hubPanelCleanup = null;
        }
        unregisterMapEventProvider();
        if (huntPack != null) {
            huntPack.stop();
        }
        if (hunt != null) {
            hunt.shutdown();
        }
        getServer().getMessenger().unregisterOutgoingPluginChannel(this, AshvaldCompanionBridge.CHANNEL);
        getServer()
                .getMessenger()
                .unregisterOutgoingPluginChannel(this, HuntLobbyCompanionBridge.CHANNEL_S2C);
        if (huntLobbyBridge != null) {
            getServer()
                    .getMessenger()
                    .unregisterIncomingPluginChannel(
                            this, HuntLobbyCompanionBridge.CHANNEL_C2S, huntLobbyBridge);
            huntLobbyBridge = null;
        }
        if (jobSkillModes != null) {
            jobSkillModes.shutdown();
        }
        if (attackReach != null) {
            getServer().getOnlinePlayers().forEach(attackReach::clear);
        }
        if (catchUp != null) {
            catchUp.save();
        }
        if (xpStore != null) {
            xpStore.save();
        }
        if (attackTree != null) {
            attackTree.save();
        }
        if (jobSkillCd != null) {
            jobSkillCd.save();
        }
    }

    public AttackTreeService attackTree() {
        return attackTree;
    }

    public AttackReachService attackReach() {
        return attackReach;
    }

    public JobSkillService jobSkills() {
        return jobSkills;
    }

    public LifetimeXpStore lifetimeXpStore() {
        return xpStore;
    }

    public SkillPointService skillPoints() {
        return skillPoints;
    }

    public AttackDirectionalReach directionalReach() {
        return directionalReach;
    }

    public boolean isAttackDelegatedToCombat() {
        return attackDelegatedToCombat;
    }

    public void setAttackDelegatedToCombat(boolean delegated) {
        this.attackDelegatedToCombat = delegated;
        if (attackReach == null) {
            return;
        }
        if (delegated) {
            getServer().getOnlinePlayers().forEach(attackReach::clear);
        } else {
            getServer().getOnlinePlayers().forEach(attackReach::apply);
        }
    }

    public void setCombatModeChecker(Predicate<Player> checker) {
        this.combatModeChecker = checker == null ? p -> false : checker;
        if (jobSkills != null) {
            jobSkills.setCombatModeChecker(this.combatModeChecker);
        }
    }

    /** B-243a QoL SPI registration (depend on FuguCore): old bridge is unregistered first. */
    private void registerQolBridges() {
        unregisterQolBridges();
        qolBridge = new RpgQolQueryBridge(attackTree, hunt);
        qolBridge.markRegistered();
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
    }

    private void unregisterQolBridges() {
        if (qolBridge == null) {
            return;
        }
        try {
            getServer()
                    .getServicesManager()
                    .unregister(dev.fugu.api.qol.ProtectedBlockQuerySpi.class, qolBridge);
            getServer()
                    .getServicesManager()
                    .unregister(dev.fugu.api.qol.PlayerActionGuardSpi.class, qolBridge);
        } catch (RuntimeException ignored) {
            // Services may already be gone during shutdown.
        } finally {
            qolBridge = null;
        }
    }

    private Runnable registerHubPanel(RunesGui runesGui) {
        if (getServer().getPluginManager().getPlugin("FuguCore") == null
                || !isHubPanelApiPresent()) {
            getLogger()
                    .info(
                            "FuguCore HubPanelProvider not available; skipping RPG companion panels");
            return null;
        }
        try {
            return RpgHubPanelBridge.register(
                    this, xpStore, skillPoints, attackTree, catchUp, runesGui, hunt);
        } catch (LinkageError ex) {
            getLogger()
                    .info(
                            "FuguCore HubPanelProvider linkage unavailable; skipping RPG companion panels");
            return null;
        }
    }

    private static boolean isHubPanelApiPresent() {
        ClassLoader loader = FuguRpgPlugin.class.getClassLoader();
        try {
            Class.forName("dev.fugu.api.hub.HubPanelProvider", false, loader);
            Class.forName("dev.fugu.api.hub.HubPanelRequest", false, loader);
            Class.forName("dev.fugu.api.hub.HubPanelView", false, loader);
            return true;
        } catch (ClassNotFoundException | LinkageError ex) {
            return false;
        }
    }

    private dev.fugu.rpg.hunt.HuntMapEventProvider mapEventProvider;

    private void registerMapEventProvider() {
        if (getServer().getPluginManager().getPlugin("FuguCore") == null) {
            return;
        }
        try {
            Class.forName("dev.fugu.api.map.MapEventProvider", false, FuguRpgPlugin.class.getClassLoader());
            mapEventProvider = new dev.fugu.rpg.hunt.HuntMapEventProvider(hunt);
            getServer()
                    .getServicesManager()
                    .register(
                            dev.fugu.api.map.MapEventProvider.class,
                            mapEventProvider,
                            this,
                            org.bukkit.plugin.ServicePriority.Normal);
        } catch (ClassNotFoundException | LinkageError ex) {
            getLogger().info("FuguCore MapEventProvider unavailable; skipping hunt map events");
        }
    }

    private void unregisterMapEventProvider() {
        if (mapEventProvider != null) {
            try {
                getServer()
                        .getServicesManager()
                        .unregister(dev.fugu.api.map.MapEventProvider.class, mapEventProvider);
            } catch (LinkageError ignored) {
            }
            mapEventProvider = null;
        }
    }
}
