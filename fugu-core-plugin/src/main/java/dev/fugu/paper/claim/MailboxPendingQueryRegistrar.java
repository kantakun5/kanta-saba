package dev.fugu.paper.claim;

import dev.fugu.api.entitlement.MailboxPendingQuery;
import org.bukkit.Bukkit;
import org.bukkit.plugin.ServicePriority;
import org.bukkit.plugin.java.JavaPlugin;

public final class MailboxPendingQueryRegistrar {
    private MailboxPendingQueryRegistrar() {}

    public static void register(JavaPlugin plugin, MailboxPendingQuery query) {
        Bukkit.getServicesManager()
                .register(MailboxPendingQuery.class, query, plugin, ServicePriority.Normal);
    }

    public static void unregister(JavaPlugin plugin, MailboxPendingQuery query) {
        if (query != null) {
            Bukkit.getServicesManager().unregister(MailboxPendingQuery.class, query);
        }
    }
}
