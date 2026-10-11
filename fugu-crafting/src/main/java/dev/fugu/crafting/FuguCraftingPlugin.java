package dev.fugu.crafting;

import org.bukkit.plugin.java.JavaPlugin;

public final class FuguCraftingPlugin extends JavaPlugin {
    @Override
    public void onEnable() {
        saveDefaultConfig();
        CraftTables tables = CraftTablesLoader.load(getConfig());
        CraftKeys keys = new CraftKeys(this);
        AffixItems items = new AffixItems(this, keys);
        PlayerCraftProgress progress = new PlayerCraftProgress(keys);
        getServer().getPluginManager().registerEvents(new CraftListener(this, tables, items, progress), this);
        getServer().getPluginManager().registerEvents(new PreserveListener(items), this);
        getServer().getPluginManager().registerEvents(new EffectListener(items), this);
        getServer().getPluginManager().registerEvents(new LoreGuardListener(this, items), this);
        CraftLevelCommand command = new CraftLevelCommand(tables, progress);
        if (getCommand("craftlevel") != null) {
            getCommand("craftlevel").setExecutor(command);
            getCommand("craftlevel").setTabCompleter(command);
        }
        getLogger().info("FuguCrafting enabled");
    }
}
