package dev.fugu.paper.economy;

import dev.fugu.api.economy.CashTopService;
import org.bukkit.Bukkit;
import org.bukkit.plugin.ServicePriority;
import org.bukkit.plugin.java.JavaPlugin;

public final class CashTopServiceRegistrar {
    private CashTopServiceRegistrar() {}

    public static void register(JavaPlugin plugin, CashTopService service) {
        Bukkit.getServicesManager().register(CashTopService.class, service, plugin, ServicePriority.Highest);
        plugin.getLogger().info("Registered CashTopService");
    }

    public static void unregister(JavaPlugin plugin, CashTopService service) {
        if (service != null) {
            Bukkit.getServicesManager().unregister(CashTopService.class, service);
            plugin.getLogger().info("Unregistered CashTopService");
        }
    }
}
