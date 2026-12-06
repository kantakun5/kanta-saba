package dev.fugu.crafting;

import org.bukkit.plugin.java.JavaPlugin;

public final class FuguCraftingPlugin extends JavaPlugin {
    private RerollService rerollService;

    @Override
    public void onEnable() {
        saveDefaultConfig();
        CraftTables tables = CraftTablesLoader.load(getConfig());
        RerollConfig rerollConfig = RerollConfig.load(getConfig());
        CraftKeys keys = new CraftKeys(this);
        AffixItems items = new AffixItems(this, keys);
        PlayerCraftProgress progress = new PlayerCraftProgress(keys);
        CraftEconomy economy = createEconomy(rerollConfig);
        AffixRoller roller = new AffixRoller();
        this.rerollService = new RerollService(this, tables, rerollConfig, items, progress, economy, roller);
        CraftGui craftGui = new CraftGui(this, tables, rerollConfig, items, progress, economy, rerollService);

        getServer().getPluginManager().registerEvents(new CraftListener(this, tables, items, progress), this);
        getServer().getPluginManager().registerEvents(new PreserveListener(items), this);
        getServer().getPluginManager().registerEvents(new EffectListener(items, tables, keys), this);
        getServer().getPluginManager().registerEvents(new LoreGuardListener(this, items), this);
        getServer().getPluginManager().registerEvents(new CraftGuiListener(items, rerollService, craftGui), this);

        CraftLevelCommand command = new CraftLevelCommand(tables, progress, craftGui);
        if (getCommand("craftlevel") != null) {
            getCommand("craftlevel").setExecutor(command);
            getCommand("craftlevel").setTabCompleter(command);
        }
        getLogger().info("FuguCrafting enabled");
    }

    @Override
    public void onDisable() {
        if (rerollService != null) {
            rerollService.shutdown();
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
