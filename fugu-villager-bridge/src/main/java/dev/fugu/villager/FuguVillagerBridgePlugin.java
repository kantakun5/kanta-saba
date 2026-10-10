package dev.fugu.villager;

import org.bukkit.plugin.java.JavaPlugin;

public final class FuguVillagerBridgePlugin extends JavaPlugin {
    private VillagerPurchaseService purchaseService;
    private VillagerTradeGui tradeGui;

    @Override
    public void onEnable() {
        saveDefaultConfig();
        tradeGui = new VillagerTradeGui(this);
        purchaseService = new VillagerPurchaseService(this);
        getServer().getPluginManager().registerEvents(new VillagerInteractListener(this), this);
        getServer().getPluginManager().registerEvents(new VillagerTradeGuiListener(this), this);
        if (getCommand("fuguvillager") != null) {
            var cmd = new FuguVillagerCommand(this);
            getCommand("fuguvillager").setExecutor(cmd);
            getCommand("fuguvillager").setTabCompleter(cmd);
        }
        getLogger().info("FuguVillagerBridge enabled (Oracle-priced emerald buys + barter)");
    }

    public VillagerPurchaseService purchaseService() {
        return purchaseService;
    }

    public VillagerTradeGui tradeGui() {
        return tradeGui;
    }
}
