package dev.fugu.paper.claim;

import dev.fugu.api.entitlement.EntitlementService;
import org.bukkit.Bukkit;
import org.bukkit.plugin.ServicePriority;
import org.bukkit.plugin.java.JavaPlugin;

/** Registers Core {@link EntitlementService} so Bridges can read mailbox rights. */
public final class EntitlementServiceRegistrar {
    private EntitlementServiceRegistrar() {}

    public static void register(JavaPlugin plugin, EntitlementService entitlements) {
        Bukkit.getServicesManager()
                .register(EntitlementService.class, entitlements, plugin, ServicePriority.Highest);
        plugin.getLogger()
                .info("Registered EntitlementService (priority=Highest) for mailbox access");
    }

    public static void unregister(JavaPlugin plugin, EntitlementService entitlements) {
        if (entitlements != null) {
            Bukkit.getServicesManager().unregister(EntitlementService.class, entitlements);
            plugin.getLogger().info("Unregistered EntitlementService");
        }
    }
}
