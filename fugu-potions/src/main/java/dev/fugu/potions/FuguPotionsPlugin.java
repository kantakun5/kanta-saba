package dev.fugu.potions;

import org.bukkit.plugin.java.JavaPlugin;

public final class FuguPotionsPlugin extends JavaPlugin {
    private PotionService service;

    @Override
    public void onEnable() {
        service = new PotionService(this);
        getServer().getPluginManager().registerEvents(new PotionListener(service), this);
        PotionCommand command = new PotionCommand(service);
        if (getCommand("fugupotion") != null) {
            getCommand("fugupotion").setExecutor(command);
            getCommand("fugupotion").setTabCompleter(command);
        }
        getServer().getScheduler().runTaskTimer(this, service::tick, 10L, 10L);
        getLogger().info("FuguPotions enabled");
    }

    @Override
    public void onDisable() {
        if (service != null) {
            service.shutdown();
        }
    }
}
