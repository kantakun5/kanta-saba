package dev.fugu.jobs;

import dev.fugu.api.hub.HubPanelProvider;
import org.bukkit.Bukkit;
import org.bukkit.event.HandlerList;
import org.bukkit.plugin.ServicePriority;

/**
 * Isolates optional {@link HubPanelProvider} references so {@link JobsBridgePlugin} loads cleanly
 * when {@code FuguCore} predates or omits the hub panel API.
 */
final class JobsHubPanelBridge {
    private JobsHubPanelBridge() {}

    static Runnable register(
            JobsBridgePlugin plugin, JobsTaxSettings taxSettings, TreasuryService treasuryService) {
        JobsTaxHubPanelProvider taxProvider =
                new JobsTaxHubPanelProvider(plugin, taxSettings, treasuryService);
        JobsOpHubPanelProvider opProvider = new JobsOpHubPanelProvider(plugin);
        plugin.getServer().getPluginManager().registerEvents(opProvider, plugin);
        var services = Bukkit.getServicesManager();
        services.register(HubPanelProvider.class, taxProvider, plugin, ServicePriority.Normal);
        services.register(HubPanelProvider.class, opProvider, plugin, ServicePriority.Normal);
        return () -> {
            try {
                Bukkit.getServicesManager().unregister(HubPanelProvider.class, taxProvider);
            } catch (LinkageError ignored) {
                // FuguCore hub panel API unavailable during shutdown.
            }
            try {
                Bukkit.getServicesManager().unregister(HubPanelProvider.class, opProvider);
            } catch (LinkageError ignored) {
                // FuguCore hub panel API unavailable during shutdown.
            }
            HandlerList.unregisterAll(opProvider);
            opProvider.clearState();
        };
    }
}
