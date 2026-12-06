package dev.fugu.servershop;

import dev.fugu.api.hub.HubPanelProvider;
import org.bukkit.plugin.ServicePriority;
import org.bukkit.plugin.java.JavaPlugin;

public final class FuguServerShopPlugin extends JavaPlugin {
    private ShopCatalog catalog;
    private ShopPricing pricing;
    private ShopGui gui;
    private ShopPurchaseService purchases;
    private ServerShopHubPanelProvider hubPanelProvider;

    @Override
    public void onEnable() {
        saveDefaultConfig();
        catalog = new ShopCatalog(this);
        ShopBagCatalog bags = new ShopBagCatalog(this);
        ShopTicketCatalog tickets = new ShopTicketCatalog(this);
        pricing = new ShopPricing(this);
        gui = new ShopGui(this, catalog, bags, tickets, pricing);
        purchases = new ShopPurchaseService(this, pricing, gui, bags);
        getServer().getPluginManager().registerEvents(new ShopGuiListener(gui, purchases), this);
        hubPanelProvider = new ServerShopHubPanelProvider(this, catalog, pricing, gui);
        getServer().getPluginManager().registerEvents(hubPanelProvider, this);
        getServer()
                .getServicesManager()
                .register(HubPanelProvider.class, hubPanelProvider, this, ServicePriority.Normal);
        if (getCommand("shop") != null) {
            ShopCommand cmd = new ShopCommand(gui, purchases, catalog);
            getCommand("shop").setExecutor(cmd);
            getCommand("shop").setTabCompleter(cmd);
        }
        if (getCommand("fuguprice") != null) {
            FuguPriceCommand prices = new FuguPriceCommand();
            getCommand("fuguprice").setExecutor(prices);
            getCommand("fuguprice").setTabCompleter(prices);
        }
        getLogger()
                .info(
                        "FuguServerShop enabled categories="
                                + catalog.categories().size()
                                + " buyBps="
                                + getConfig().getInt("buy-bps")
                                + " sellBps="
                                + getConfig().getInt("sell-bps")
                                + " enchantBonusBase="
                                + getConfig().getInt("enchant-bonus-base")
                                + " enchantBonusCap="
                                + getConfig().getInt("enchant-bonus-cap-major")
                                + " bags="
                                + bags.listings().size()
                                + " tickets="
                                + tickets.enabled()
                                + " potions="
                                + PotionSoftDep.pricedKinds().size());
    }

    @Override
    public void onDisable() {
        if (hubPanelProvider != null) {
            getServer().getServicesManager().unregister(HubPanelProvider.class, hubPanelProvider);
            hubPanelProvider.clearState();
            hubPanelProvider = null;
        }
    }
}
