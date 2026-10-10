package dev.fugu.paper.difficulty;

import dev.fugu.api.difficulty.ServerDayQuery;
import org.bukkit.Bukkit;
import org.bukkit.plugin.ServicePriority;
import org.bukkit.plugin.java.JavaPlugin;

/** Registers {@link ServerDayQuery} for MobBridge / LevelledMobs consumers. */
public final class ServerDayQueryRegistrar {
    private ServerDayQueryRegistrar() {}

    public static void register(JavaPlugin plugin, ServerDayQuery query) {
        Bukkit.getServicesManager()
                .register(ServerDayQuery.class, query, plugin, ServicePriority.Highest);
        plugin.getLogger().info("Registered ServerDayQuery for bridges");
    }

    public static void unregister(JavaPlugin plugin, ServerDayQuery query) {
        if (query != null) {
            Bukkit.getServicesManager().unregister(ServerDayQuery.class, query);
            plugin.getLogger().info("Unregistered ServerDayQuery");
        }
    }
}
