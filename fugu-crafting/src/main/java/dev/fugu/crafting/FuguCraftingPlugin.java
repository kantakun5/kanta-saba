package dev.fugu.crafting;

import dev.fugu.api.hub.HubPanelProvider;
import org.bukkit.plugin.ServicePriority;
import org.bukkit.plugin.java.JavaPlugin;

public final class FuguCraftingPlugin extends JavaPlugin {
    private CraftingHubPanelProvider hubPanelProvider;

    @Override
    public void onEnable() {
        saveDefaultConfig();
        CraftTables tables = CraftTablesLoader.load(getConfig());
        CraftKeys keys = new CraftKeys(this);
        AffixItems items = new AffixItems(this, keys);
        PlayerCraftProgress progress = new PlayerCraftProgress(keys);
        CraftLevelGui gui = new CraftLevelGui(this, tables, progress);
        getServer().getPluginManager().registerEvents(new CraftListener(this, tables, items, progress), this);
        getServer().getPluginManager().registerEvents(new PreserveListener(items), this);
        getServer().getPluginManager().registerEvents(new EffectListener(items), this);
        getServer().getPluginManager().registerEvents(new LoreGuardListener(this, items), this);
        getServer().getPluginManager().registerEvents(gui, this);
        try {
            hubPanelProvider = new CraftingHubPanelProvider(this, tables, progress);
            getServer().getPluginManager().registerEvents(hubPanelProvider, this);
            getServer()
                    .getServicesManager()
                    .register(HubPanelProvider.class, hubPanelProvider, this, ServicePriority.Normal);
        } catch (LinkageError ignored) {
            hubPanelProvider = null;
        }
        CraftLevelCommand command = new CraftLevelCommand(tables, progress, gui);
        if (getCommand("craftlevel") != null) {
            getCommand("craftlevel").setExecutor(command);
            getCommand("craftlevel").setTabCompleter(command);
        }
        getLogger().info("FuguCrafting enabled");
    }

    @Override
    public void onDisable() {
        if (hubPanelProvider != null) {
            try {
                getServer().getServicesManager().unregister(HubPanelProvider.class, hubPanelProvider);
            } catch (LinkageError ignored) {
                // Ignore when FuguCore is unavailable.
            }
            hubPanelProvider.clearState();
            hubPanelProvider = null;
        }
    }
}
