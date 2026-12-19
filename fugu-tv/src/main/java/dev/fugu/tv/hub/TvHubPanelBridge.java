package dev.fugu.tv.hub;

import dev.fugu.api.hub.HubPanelProvider;
import org.bukkit.Bukkit;
import org.bukkit.plugin.Plugin;
import org.bukkit.plugin.ServicePriority;

/**
 * Constant-pool-isolated hub registration bridge (design section 6.2). Only
 * the {@code fugu-core-api} SPI type is referenced; the command-hub plugin
 * implementation type is never loaded. Absence of the API fails closed
 * (registration skipped, no exception escapes).
 */
public final class TvHubPanelBridge {

    private TvHubPanelBridge() {}

    /** @return an unregister action, or null when registration was skipped. */
    public static Runnable register(Plugin plugin, TvHubPanelProvider provider) {
        if (plugin == null || provider == null) {
            return null;
        }
        try {
            Bukkit.getServicesManager().register(HubPanelProvider.class, provider, plugin, ServicePriority.Normal);
            return () -> {
                try {
                    Bukkit.getServicesManager().unregister(HubPanelProvider.class, provider);
                } catch (Throwable ignored) {
                    // best-effort unregister during disable
                }
            };
        } catch (Throwable e) {
            return null;
        }
    }
}
