package dev.fugu.cooking.hub;

import dev.fugu.api.hub.HubPanelProvider;
import dev.fugu.cooking.companion.CookingCompanionBridge;
import dev.fugu.cooking.db.CookingDatabase;
import dev.fugu.cooking.gui.CookingGui;
import org.bukkit.Bukkit;
import org.bukkit.plugin.Plugin;
import org.bukkit.plugin.ServicePriority;

/**
 * Isolates optional {@link HubPanelProvider} references so {@code FuguCookingPlugin}
 * loads cleanly when {@code FuguCore} is absent or predates the hub panel API.
 */
public final class CookingHubPanelBridge {
    private CookingHubPanelBridge() {}

    public static Runnable register(
            Plugin plugin,
            CookingDatabase database,
            CookingGui cookingGui,
            CookingCompanionBridge companionBridge) {
        CookingHubPanelProvider provider =
                new CookingHubPanelProvider(plugin, database, cookingGui, companionBridge);
        plugin.getServer().getPluginManager().registerEvents(provider, plugin);
        Bukkit.getServicesManager()
                .register(HubPanelProvider.class, provider, plugin, ServicePriority.Normal);
        return () -> {
            try {
                Bukkit.getServicesManager().unregister(HubPanelProvider.class, provider);
            } catch (LinkageError ignored) {
            }
            provider.clearState();
        };
    }
}
