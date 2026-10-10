package dev.fugu.paper.economy;

import dev.fugu.api.economy.AnonymousAggregateService;
import org.bukkit.Bukkit;
import org.bukkit.plugin.ServicePriority;
import org.bukkit.plugin.java.JavaPlugin;

public final class AnonymousAggregateServiceRegistrar {
    private AnonymousAggregateServiceRegistrar() {}

    public static void register(JavaPlugin plugin, AnonymousAggregateService service) {
        Bukkit.getServicesManager()
                .register(AnonymousAggregateService.class, service, plugin, ServicePriority.Highest);
        plugin.getLogger().info("Registered AnonymousAggregateService");
    }

    public static void unregister(JavaPlugin plugin, AnonymousAggregateService service) {
        if (service != null) {
            Bukkit.getServicesManager().unregister(AnonymousAggregateService.class, service);
            plugin.getLogger().info("Unregistered AnonymousAggregateService");
        }
    }
}
