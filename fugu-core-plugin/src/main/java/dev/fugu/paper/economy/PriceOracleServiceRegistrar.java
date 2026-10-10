package dev.fugu.paper.economy;

import dev.fugu.api.economy.PriceOracleService;
import org.bukkit.Bukkit;
import org.bukkit.plugin.ServicePriority;
import org.bukkit.plugin.java.JavaPlugin;

public final class PriceOracleServiceRegistrar {
    private PriceOracleServiceRegistrar() {}

    public static void register(JavaPlugin plugin, PriceOracleService service) {
        Bukkit.getServicesManager()
                .register(PriceOracleService.class, service, plugin, ServicePriority.Highest);
        plugin.getLogger().info("Registered PriceOracleService");
    }

    public static void unregister(JavaPlugin plugin, PriceOracleService service) {
        if (service != null) {
            Bukkit.getServicesManager().unregister(PriceOracleService.class, service);
            plugin.getLogger().info("Unregistered PriceOracleService");
        }
    }
}
