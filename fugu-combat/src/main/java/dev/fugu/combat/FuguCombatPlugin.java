package dev.fugu.combat;

import dev.fugu.api.hub.HubPanelProvider;
import org.bukkit.command.PluginCommand;
import org.bukkit.plugin.ServicePriority;
import org.bukkit.plugin.java.JavaPlugin;

/** FuguCombat P1: job-linked Hunter skills, souls, passives and buffed crazy mobs. */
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
    private CombatHud hud;
    private CombatDamageListener damage;
    private CrazyEliteService crazy;
    private CombatParticipationService participation;
    private CombatOpHubPanelProvider opHubPanelProvider;

    @Override
    public void onEnable() {
        saveDefaultConfig();
        config = new CombatConfig(this);
        enabled = config.enabled();
        if (!enabled) {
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
        skills =
                new SkillService(
                        this, config, store, itemFactory, stats, cooldowns, souls, passives);
        damage = new CombatDamageListener(config, store, stats, passives, skills);
        hud = new CombatHud(this, store, souls, cooldowns);
        crazy = new CrazyEliteService(this, config);
        CombatRewards rewards = new CombatRewards(getLogger(), config);
        MailboxRewards mailbox = new MailboxRewards(this, config);
        participation =
                new CombatParticipationService(
                        this, config, store, itemFactory, mailbox, rewards);
        ClassService classService = new ClassService(store, itemFactory, passives);
        CombatGui gui =
                new CombatGui(this, store, itemFactory, stats, classService, passives, cooldowns, crazy);
        SkillForgeService forgeService = new SkillForgeService(this, store, itemFactory);
        SkillForgeGui forgeGui = new SkillForgeGui(forgeService, itemFactory);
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
                        forgeService);

        opHubPanelProvider =
                new CombatOpHubPanelProvider(
                        this, crazy, souls, forgeService, cooldowns, itemFactory);
        getServer().getPluginManager().registerEvents(opHubPanelProvider, this);
        getServer()
                .getServicesManager()
                .register(
                        HubPanelProvider.class,
                        opHubPanelProvider,
                        this,
                        ServicePriority.Normal);

        getServer().getPluginManager().registerEvents(damage, this);
        getServer()
                .getPluginManager()
                .registerEvents(
                        new SoulListener(
                                config, store, souls, passives, cooldowns, damage, skills, mailbox),
                        this);
        getServer().getPluginManager().registerEvents(new SkillItemListener(skills, itemFactory), this);
        getServer().getPluginManager().registerEvents(crazy, this);
        getServer().getPluginManager().registerEvents(participation, this);
        getServer().getPluginManager().registerEvents(new CombatGuiListener(gui, forgeGui), this);

        register("class", command);
        register("loadout", command);
        register("passives", command);
        register("elite", command);
        register("fuguskill", command);
        register("skillforge", command);

        skills.start();
        participation.start();
        hud.start();
        getServer().getScheduler().runTaskTimer(this, store::flush, 400L, 400L);
        getLogger()
                .info(
                        "FuguCombat enabled (Hunter P1 + B-121a/b/c, souls="
                                + config.soulBaseCap()
                                + "; "
                                + crazy.describe()
                                + ")");
    }

    @Override
    public void onDisable() {
        if (!enabled) {
            return;
        }
        if (opHubPanelProvider != null) {
            getServer()
                    .getServicesManager()
                    .unregister(HubPanelProvider.class, opHubPanelProvider);
            opHubPanelProvider.clearAll();
            opHubPanelProvider = null;
        }
        if (skills != null) {
            skills.stop();
        }
        if (participation != null) {
            participation.stop();
        }
        if (hud != null) {
            hud.stop();
        }
        if (store != null) {
            store.saveAll();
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
