package dev.fugu.paper.currency;

import dev.fugu.api.currency.CurrencyService;
import org.bukkit.Bukkit;
import org.bukkit.plugin.ServicePriority;
import org.bukkit.plugin.java.JavaPlugin;

/** Registers Core {@link CurrencyService} for Bridge discovery (S5-2). */
public final class CurrencyServiceRegistrar {
    private CurrencyServiceRegistrar() {}

    public static void register(JavaPlugin plugin, CurrencyService currencyService) {
        Bukkit.getServicesManager()
                .register(CurrencyService.class, currencyService, plugin, ServicePriority.Highest);
        plugin.getLogger()
                .info("Registered CurrencyService (priority=Highest) for Bridge async posting");
    }

    public static void unregister(JavaPlugin plugin, CurrencyService currencyService) {
        if (currencyService != null) {
            Bukkit.getServicesManager().unregister(CurrencyService.class, currencyService);
            plugin.getLogger().info("Unregistered CurrencyService");
        }
    }
}
