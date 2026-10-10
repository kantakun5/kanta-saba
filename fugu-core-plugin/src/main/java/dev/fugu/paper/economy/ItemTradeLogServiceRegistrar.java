package dev.fugu.paper.economy;

import dev.fugu.api.economy.ItemTradeLogService;
import org.bukkit.Bukkit;
import org.bukkit.plugin.ServicePriority;
import org.bukkit.plugin.java.JavaPlugin;

public final class ItemTradeLogServiceRegistrar {
    private ItemTradeLogServiceRegistrar() {}

    public static void register(JavaPlugin plugin, ItemTradeLogService service) {
        Bukkit.getServicesManager()
                .register(ItemTradeLogService.class, service, plugin, ServicePriority.Highest);
        plugin.getLogger().info("Registered ItemTradeLogService");
    }

    public static void unregister(JavaPlugin plugin, ItemTradeLogService service) {
        if (service != null) {
            Bukkit.getServicesManager().unregister(ItemTradeLogService.class, service);
            plugin.getLogger().info("Unregistered ItemTradeLogService");
        }
    }
}
