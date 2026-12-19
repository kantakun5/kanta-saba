package dev.fugu.crafting;

import java.util.List;
import org.bukkit.NamespacedKey;
import org.bukkit.plugin.java.JavaPlugin;

public final class FuguCraftingPlugin extends JavaPlugin {
    private RerollService rerollService;
    private WorkbenchLevelDisplay workbenchDisplay;
    private WorkbenchCompanionSync workbenchSync;
    private Runnable hubPanelCleanup;
    private List<NamespacedKey> bossRecipeKeys = List.of();
    private List<NamespacedKey> bossRefineRecipeKeys = List.of();

    @Override
    public void onEnable() {
        saveDefaultConfig();
        CraftTables tables = CraftTablesLoader.load(getConfig());
        RerollConfig rerollConfig = RerollConfig.load(getConfig());
        BossToolConfig bossTools = BossToolConfig.load(getConfig());
        CraftKeys keys = new CraftKeys(this);
        AffixItems items = new AffixItems(this, keys);
        PlayerCraftProgress progress = new PlayerCraftProgress(keys);
        CraftEconomy economy = createEconomy(rerollConfig);
        AffixRoller roller = new AffixRoller();
        this.rerollService = new RerollService(this, tables, rerollConfig, items, progress, economy, roller);
        this.workbenchDisplay = new WorkbenchLevelDisplay(this, tables, progress);
        this.workbenchSync = new WorkbenchCompanionSync(this, tables, progress);
        CraftGui craftGui =
                new CraftGui(
                        this, tables, rerollConfig, items, progress, economy, rerollService, bossTools.enabled());

        getServer().getMessenger().registerOutgoingPluginChannel(this, WorkbenchSyncProtocol.CHANNEL);
        getServer()
                .getPluginManager()
                .registerEvents(new CraftListener(this, tables, items, progress, workbenchDisplay, workbenchSync), this);
        getServer().getPluginManager().registerEvents(workbenchDisplay, this);
        getServer().getPluginManager().registerEvents(workbenchSync, this);
        getServer().getPluginManager().registerEvents(new PreserveListener(items), this);
        getServer().getPluginManager().registerEvents(new EffectListener(items, tables, keys), this);
        getServer().getPluginManager().registerEvents(new LoreGuardListener(this, items), this);
        getServer().getPluginManager().registerEvents(new CraftGuiListener(items, rerollService, craftGui), this);
        getServer().getPluginManager().registerEvents(new BossToolCraftListener(this, bossTools), this);
        getServer().getPluginManager().registerEvents(new BossToolUseListener(this, bossTools), this);
        getServer().getPluginManager().registerEvents(new BossRefineCraftListener(this), this);
        bossRecipeKeys = BossToolRecipes.register(this, bossTools);
        // 精錬は config ゲートなしで常時登録（MINER Lv1 から利用可能）。
        bossRefineRecipeKeys = BossRefineRecipes.register(this);
        hubPanelCleanup =
                registerHubPanel(
                        tables, rerollConfig, items, progress, economy, rerollService, craftGui, bossTools.enabled());

        CraftLevelCommand command = new CraftLevelCommand(tables, progress, craftGui);
        if (getCommand("craftlevel") != null) {
            getCommand("craftlevel").setExecutor(command);
            getCommand("craftlevel").setTabCompleter(command);
        }
        getLogger().info("FuguCrafting enabled");
    }

    @Override
    public void onDisable() {
        BossToolRecipes.unregister(bossRecipeKeys);
        bossRecipeKeys = List.of();
        BossRefineRecipes.unregister(bossRefineRecipeKeys);
        bossRefineRecipeKeys = List.of();
        if (hubPanelCleanup != null) {
            try {
                hubPanelCleanup.run();
            } catch (LinkageError ignored) {
                // FuguCore API unavailable.
            }
            hubPanelCleanup = null;
        }
        try {
            getServer().getMessenger().unregisterOutgoingPluginChannel(this, WorkbenchSyncProtocol.CHANNEL);
        } catch (RuntimeException ignored) {
            // Messenger may already be torn down on shutdown.
        }
        workbenchSync = null;
        if (workbenchDisplay != null) {
            workbenchDisplay.shutdown();
            workbenchDisplay = null;
        }
        if (rerollService != null) {
            rerollService.shutdown();
        }
    }

    private Runnable registerHubPanel(
            CraftTables tables,
            RerollConfig rerollConfig,
            AffixItems items,
            PlayerCraftProgress progress,
            CraftEconomy economy,
            RerollService rerollService,
            CraftGui craftGui,
            boolean bossToolsEnabled) {
        if (getServer().getPluginManager().getPlugin("FuguCore") == null
                || !isHubPanelApiPresent()) {
            getLogger().info("FuguCore HubPanelProvider not available; skipping craftlevel companion panel");
            return null;
        }
        try {
            return CraftingHubPanelBridge.register(
                    this,
                    tables,
                    rerollConfig,
                    items,
                    progress,
                    economy,
                    rerollService,
                    craftGui,
                    bossToolsEnabled);
        } catch (LinkageError ex) {
            getLogger().info("FuguCore HubPanelProvider linkage unavailable; skipping craftlevel companion panel");
            return null;
        }
    }

    private static boolean isHubPanelApiPresent() {
        ClassLoader loader = FuguCraftingPlugin.class.getClassLoader();
        try {
            Class.forName("dev.fugu.api.hub.HubPanelProvider", false, loader);
            Class.forName("dev.fugu.api.hub.HubPanelRequest", false, loader);
            Class.forName("dev.fugu.api.hub.HubPanelView", false, loader);
            return true;
        } catch (ClassNotFoundException | LinkageError ex) {
            return false;
        }
    }

    private CraftEconomy createEconomy(RerollConfig rerollConfig) {
        if (getServer().getPluginManager().getPlugin("FuguCore") == null || !isCoreApiPresent()) {
            getLogger().info("FuguCore not installed; reroll economy is disabled");
            return CraftEconomy.noop();
        }
        return CoreEconomyBridge.create(this, rerollConfig);
    }

    private static boolean isCoreApiPresent() {
        ClassLoader loader = FuguCraftingPlugin.class.getClassLoader();
        try {
            Class.forName("dev.fugu.api.currency.CurrencyService", false, loader);
            Class.forName("dev.fugu.api.control.ControlPlaneService", false, loader);
            Class.forName("dev.fugu.contracts.ids.CurrencyId", false, loader);
            return true;
        } catch (ClassNotFoundException | LinkageError ex) {
            return false;
        }
    }

    private static final class CoreEconomyBridge {
        private CoreEconomyBridge() {}

        static CraftEconomy create(JavaPlugin plugin, RerollConfig rerollConfig) {
            return new CraftEconomyClient(plugin, rerollConfig);
        }
    }
}
