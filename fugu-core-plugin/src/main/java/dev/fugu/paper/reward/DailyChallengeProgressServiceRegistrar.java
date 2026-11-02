package dev.fugu.paper.reward;

import dev.fugu.api.reward.DailyChallengeProgressService;
import org.bukkit.Bukkit;
import org.bukkit.plugin.ServicePriority;
import org.bukkit.plugin.java.JavaPlugin;

public final class DailyChallengeProgressServiceRegistrar {
    private DailyChallengeProgressServiceRegistrar() {}

    public static void register(JavaPlugin plugin, DailyChallengeProgressService service) {
        Bukkit.getServicesManager()
                .register(
                        DailyChallengeProgressService.class,
                        service,
                        plugin,
                        ServicePriority.Highest);
        plugin.getLogger().info("Registered DailyChallengeProgressService");
    }

    public static void unregister(JavaPlugin plugin, DailyChallengeProgressService service) {
        if (service != null) {
            Bukkit.getServicesManager()
                    .unregister(DailyChallengeProgressService.class, service);
            plugin.getLogger().info("Unregistered DailyChallengeProgressService");
        }
    }
}
