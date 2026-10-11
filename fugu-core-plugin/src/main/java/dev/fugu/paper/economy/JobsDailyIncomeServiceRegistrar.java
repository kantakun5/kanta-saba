package dev.fugu.paper.economy;

import dev.fugu.api.economy.JobsDailyIncomeService;
import org.bukkit.Bukkit;
import org.bukkit.plugin.ServicePriority;
import org.bukkit.plugin.java.JavaPlugin;

public final class JobsDailyIncomeServiceRegistrar {
    private JobsDailyIncomeServiceRegistrar() {}

    public static void register(JavaPlugin plugin, JobsDailyIncomeService service) {
        Bukkit.getServicesManager()
                .register(JobsDailyIncomeService.class, service, plugin, ServicePriority.Highest);
        plugin.getLogger().info("Registered JobsDailyIncomeService");
    }

    public static void unregister(JavaPlugin plugin, JobsDailyIncomeService service) {
        if (service != null) {
            Bukkit.getServicesManager().unregister(JobsDailyIncomeService.class, service);
            plugin.getLogger().info("Unregistered JobsDailyIncomeService");
        }
    }
}
