package dev.fugu.jukebox.hub;

import dev.fugu.api.hub.HubPanelProvider;
import dev.fugu.jukebox.FuguJukeboxPlugin;
import org.bukkit.Bukkit;
import org.bukkit.plugin.ServicePriority;

/**
 * Isolates optional {@link HubPanelProvider} references so {@link FuguJukeboxPlugin} loads cleanly
 * when {@code FuguCore} is absent or predates the hub panel API.
 */
public final class JukeboxHubPanelBridge {
    private JukeboxHubPanelBridge() {}

    public static Runnable register(FuguJukeboxPlugin plugin) {
        JukeboxHubPanelProvider provider = new JukeboxHubPanelProvider(plugin);
        plugin.getServer().getPluginManager().registerEvents(provider, plugin);
        Bukkit.getServicesManager()
                .register(HubPanelProvider.class, provider, plugin, ServicePriority.Normal);
        return () -> {
            try {
                Bukkit.getServicesManager().unregister(HubPanelProvider.class, provider);
            } catch (LinkageError ignored) {
                // FuguCore API unavailable during shutdown.
            }
            provider.clearState();
        };
    }
}
