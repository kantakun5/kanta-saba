package dev.fugu.paper.claim;

import dev.fugu.api.companion.CompanionSessionService;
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

    /** Registers the Core-owned Companion session ledger (B-302) for hub/guard consumers. */
    public static void registerCompanionSessions(JavaPlugin plugin, CompanionSessionService sessions) {
        Bukkit.getServicesManager()
                .register(CompanionSessionService.class, sessions, plugin, ServicePriority.Highest);
        plugin.getLogger().info("Registered CompanionSessionService (priority=Highest)");
    }

    public static void unregisterCompanionSessions(JavaPlugin plugin, CompanionSessionService sessions) {
        if (sessions != null) {
            Bukkit.getServicesManager().unregister(CompanionSessionService.class, sessions);
            plugin.getLogger().info("Unregistered CompanionSessionService");
        }
    }
}
