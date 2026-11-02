package dev.fugu.paper.trader;

import dev.fugu.api.trader.TraderStateService;
import org.bukkit.Bukkit;
import org.bukkit.plugin.ServicePriority;
import org.bukkit.plugin.java.JavaPlugin;

public final class TraderStateServiceRegistrar {
    private TraderStateServiceRegistrar() {}

    public static void register(JavaPlugin plugin, TraderStateService service) {
        Bukkit.getServicesManager()
                .register(TraderStateService.class, service, plugin, ServicePriority.Highest);
        plugin.getLogger().info("Registered TraderStateService");
    }

    public static void unregister(JavaPlugin plugin, TraderStateService service) {
        if (service != null) {
            Bukkit.getServicesManager().unregister(TraderStateService.class, service);
            plugin.getLogger().info("Unregistered TraderStateService");
        }
    }
}
