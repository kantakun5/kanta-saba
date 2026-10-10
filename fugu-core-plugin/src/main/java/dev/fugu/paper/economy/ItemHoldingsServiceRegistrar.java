package dev.fugu.paper.economy;

import dev.fugu.api.economy.ItemHoldingsService;
import org.bukkit.Bukkit;
import org.bukkit.plugin.ServicePriority;
import org.bukkit.plugin.java.JavaPlugin;

public final class ItemHoldingsServiceRegistrar {
    private ItemHoldingsServiceRegistrar() {}

    public static void register(JavaPlugin plugin, ItemHoldingsService service) {
        Bukkit.getServicesManager()
                .register(ItemHoldingsService.class, service, plugin, ServicePriority.Highest);
        plugin.getLogger().info("Registered ItemHoldingsService");
    }

    public static void unregister(JavaPlugin plugin, ItemHoldingsService service) {
        if (service != null) {
            Bukkit.getServicesManager().unregister(ItemHoldingsService.class, service);
            plugin.getLogger().info("Unregistered ItemHoldingsService");
        }
    }
}
