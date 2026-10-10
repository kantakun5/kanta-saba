package dev.fugu.paper.operation;

import dev.fugu.api.operation.OperationService;
import org.bukkit.Bukkit;
import org.bukkit.plugin.ServicePriority;
import org.bukkit.plugin.java.JavaPlugin;

/** Registers Core {@link OperationService} so hunt/rewards Bridges can grant mailbox items. */
public final class OperationServiceRegistrar {
    private OperationServiceRegistrar() {}

    public static void register(JavaPlugin plugin, OperationService operations) {
        Bukkit.getServicesManager()
                .register(OperationService.class, operations, plugin, ServicePriority.Highest);
        plugin.getLogger()
                .info("Registered OperationService (priority=Highest) for Bridge reward grants");
    }

    public static void unregister(JavaPlugin plugin, OperationService operations) {
        if (operations != null) {
            Bukkit.getServicesManager().unregister(OperationService.class, operations);
            plugin.getLogger().info("Unregistered OperationService");
        }
    }
}
