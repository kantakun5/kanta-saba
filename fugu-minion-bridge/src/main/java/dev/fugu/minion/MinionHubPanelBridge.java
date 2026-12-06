package dev.fugu.minion;

import dev.fugu.api.hub.HubPanelProvider;
import org.bukkit.Bukkit;
import org.bukkit.event.HandlerList;
import org.bukkit.plugin.ServicePriority;

/**
 * Isolates optional {@link HubPanelProvider} references so {@link FuguMinionBridgePlugin} loads
 * cleanly when {@code FuguCore} predates or omits the hub panel API.
 */
final class MinionHubPanelBridge {
    private MinionHubPanelBridge() {}

    static Runnable register(FuguMinionBridgePlugin plugin) {
        MinionHubPanelProvider provider = new MinionHubPanelProvider(plugin);
        plugin.getServer().getPluginManager().registerEvents(provider, plugin);
        Bukkit.getServicesManager()
                .register(HubPanelProvider.class, provider, plugin, ServicePriority.Normal);
        return () -> {
            try {
                Bukkit.getServicesManager().unregister(HubPanelProvider.class, provider);
            } catch (LinkageError ignored) {
                // FuguCore hub panel API unavailable during shutdown.
            }
            HandlerList.unregisterAll(provider);
            provider.clearState();
        };
    }
}
