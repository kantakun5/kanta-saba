package dev.fugu.potions;

import org.bukkit.plugin.ServicePriority;
import org.bukkit.plugin.java.JavaPlugin;

public final class FuguPotionsPlugin extends JavaPlugin {
    private PotionService service;
    private PotionCatalog catalog;
    private PotionBrews brews;

    @Override
    public void onEnable() {
        saveDefaultConfig();
        PotionItems items = new PotionItems(this);
        catalog = PotionCatalog.load(this, items);
        service = new PotionService(this, items);
        getServer()
                .getServicesManager()
                .register(PotionItemService.class, catalog, this, ServicePriority.Normal);
        getServer().getPluginManager().registerEvents(new PotionListener(service), this);
        getServer().getPluginManager().registerEvents(new PotionBrewListener(this, items), this);
        brews = new PotionBrews(this, catalog, items);
        brews.register();
        PotionCommand command = new PotionCommand(service);
        if (getCommand("fugupotion") != null) {
            getCommand("fugupotion").setExecutor(command);
            getCommand("fugupotion").setTabCompleter(command);
        }
        getServer().getScheduler().runTaskTimer(this, service::tick, 10L, 10L);
        getLogger().info("FuguPotions enabled mixes=" + brews.registered() + " kinds=" + catalog.kinds().size());
    }

    @Override
    public void onDisable() {
        if (brews != null) {
            brews.clear();
            brews = null;
        }
        if (catalog != null) {
            getServer().getServicesManager().unregister(PotionItemService.class, catalog);
            catalog = null;
        }
        if (service != null) {
            service.shutdown();
            service = null;
        }
    }
}
