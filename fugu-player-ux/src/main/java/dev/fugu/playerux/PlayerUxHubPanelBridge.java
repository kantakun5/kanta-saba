package dev.fugu.playerux;

import dev.fugu.api.hub.HubPanelProvider;
import java.util.Set;
import org.bukkit.Bukkit;
import org.bukkit.plugin.ServicePriority;

/**
 * Isolates optional {@link HubPanelProvider} references so {@link FuguPlayerUxPlugin} loads
 * cleanly when {@code FuguCore} predates or omits the hub panel API.
 */
final class PlayerUxHubPanelBridge {
    private PlayerUxHubPanelBridge() {}

    static Runnable register(
            FuguPlayerUxPlugin plugin,
            MoneyTopCache moneyTopCache,
            Set<String> moneyTopExcludeIds,
            DeathLocationStore deathLocations,
            DeathEscrowStore deathEscrowStore,
            DeathKeepGui deathKeepGui) {
        BaltopHubPanelProvider baltopProvider =
                new BaltopHubPanelProvider(plugin, moneyTopCache, moneyTopExcludeIds);
        PlayerUxHubPanelProvider uxProvider =
                new PlayerUxHubPanelProvider(plugin, deathLocations, deathEscrowStore, deathKeepGui);
        var services = Bukkit.getServicesManager();
        services.register(HubPanelProvider.class, baltopProvider, plugin, ServicePriority.Normal);
        services.register(HubPanelProvider.class, uxProvider, plugin, ServicePriority.Normal);
        return () -> {
            try {
                Bukkit.getServicesManager().unregister(HubPanelProvider.class, uxProvider);
            } catch (LinkageError ignored) {
                // FuguCore hub panel API unavailable during shutdown.
            }
            try {
                Bukkit.getServicesManager().unregister(HubPanelProvider.class, baltopProvider);
            } catch (LinkageError ignored) {
                // FuguCore hub panel API unavailable during shutdown.
            }
        };
    }
}
